/*
 * Copyright (c) 2012-2026 Red Hat, Inc.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *   Red Hat, Inc. - initial API and implementation
 */
package org.eclipse.che.multiuser.api.distributed.subscription;

import static org.slf4j.LoggerFactory.getLogger;

import com.google.inject.Singleton;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import javax.inject.Inject;
import javax.inject.Named;
import org.eclipse.che.api.core.notification.RemoteSubscriptionContext;
import org.eclipse.che.api.core.notification.RemoteSubscriptionStorage;
import org.jgroups.JChannel;
import org.jgroups.blocks.ReplicatedHashMap;
import org.slf4j.Logger;

/**
 * Replicated map-based implementation of {@link RemoteSubscriptionStorage}
 *
 * <p>Each subscription is stored under its own key, composed of the method name and the endpoint
 * id. That way adding and removing a subscription is a single-key put/remove rather than a
 * read-modify-write of a shared set, so concurrent updates issued by different cluster members
 * cannot overwrite each other and no distributed lock is needed. JGroups removed its {@code
 * LockService} in 5.4, so a lock is no longer available here anyway.
 *
 * @author Max Shaposhnik (mshaposh@redhat.com)
 */
@Singleton
public class DistributedRemoteSubscriptionStorage implements RemoteSubscriptionStorage {

  private static final Logger LOG = getLogger(DistributedRemoteSubscriptionStorage.class);

  private static final String CHANNEL_NAME = "RemoteSubscriptionChannel";

  /** Separates the method name from the endpoint id in a subscription key. */
  private static final char KEY_SEPARATOR = '\u0000';

  private final ReplicatedHashMap<String, RemoteSubscriptionContext> subscriptions;
  private final JChannel channel;

  @Inject
  public DistributedRemoteSubscriptionStorage(@Named("jgroups.config.file") String confFile)
      throws Exception {
    try {
      channel = new JChannel(confFile);
      channel.connect(CHANNEL_NAME);
      subscriptions = new ReplicatedHashMap<>(channel);
      subscriptions.setBlockingUpdates(true);
      subscriptions.start(5000);
    } catch (Exception e) {
      LOG.error("Unable to create distributed event subscriptions map.", e);
      throw e;
    }
  }

  private static String key(String method, String endpointId) {
    return method + KEY_SEPARATOR + endpointId;
  }

  @Override
  public Set<RemoteSubscriptionContext> getByMethod(String method) {
    final String prefix = method + KEY_SEPARATOR;
    return subscriptions.entrySet().stream()
        .filter(entry -> entry.getKey().startsWith(prefix))
        .map(Map.Entry::getValue)
        .collect(Collectors.toSet());
  }

  @Override
  public void addSubscription(String method, RemoteSubscriptionContext remoteSubscriptionContext) {
    subscriptions.put(
        key(method, remoteSubscriptionContext.getEndpointId()), remoteSubscriptionContext);
  }

  @Override
  public void removeSubscription(String method, String endpointId) {
    subscriptions.remove(key(method, endpointId));
  }

  /** Stops remote subscription storage. */
  public void shutdown() {
    try {
      channel.close();
    } catch (RuntimeException ex) {
      LOG.error("Failed to stop remote subscription storage. Cause: " + ex.getMessage());
    }
  }
}
