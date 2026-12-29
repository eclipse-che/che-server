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
package org.eclipse.che.api.deploy;

import com.google.inject.AbstractModule;
import com.google.inject.name.Names;
import java.util.Map;
import org.eclipse.che.api.core.notification.RemoteSubscriptionStorage;
import org.eclipse.che.api.workspace.server.DefaultWorkspaceLockService;
import org.eclipse.che.api.workspace.server.WorkspaceLockService;
import org.eclipse.che.api.workspace.server.WorkspaceStatusCache;
import org.eclipse.che.multiuser.api.distributed.WorkspaceStopPropagator;
import org.eclipse.che.multiuser.api.distributed.subscription.DistributedRemoteSubscriptionStorage;
import org.eclipse.persistence.config.CacheCoordinationProtocol;
import org.eclipse.persistence.config.PersistenceUnitProperties;

/**
 * @author Max Shaposhnik (mshaposh@redhat.com)
 */
public class ReplicationModule extends AbstractModule {

  private static final String JGROUPS_CONF_FILE = "jgroups/che-tcp.xml";

  private Map<String, String> persistenceProperties;

  public ReplicationModule(Map<String, String> persistenceProperties) {
    this.persistenceProperties = persistenceProperties;
  }

  @Override
  protected void configure() {
    // Replication stuff
    persistenceProperties.put(
        PersistenceUnitProperties.COORDINATION_PROTOCOL, CacheCoordinationProtocol.JGROUPS);
    persistenceProperties.put(
        PersistenceUnitProperties.COORDINATION_JGROUPS_CONFIG, JGROUPS_CONF_FILE);
    bindConstant().annotatedWith(Names.named("jgroups.config.file")).to(JGROUPS_CONF_FILE);

    bind(RemoteSubscriptionStorage.class).to(DistributedRemoteSubscriptionStorage.class);

    // JGroups dropped its LockService (CENTRAL_LOCK) in 5.4, so there is no cluster-wide lock to
    // delegate to any more. Nothing injects WorkspaceLockService today, so the striped in-JVM
    // implementation is equivalent in practice; a consumer that needs cross-pod mutual exclusion
    // would have to introduce a different lock provider.
    bind(WorkspaceLockService.class).to(DefaultWorkspaceLockService.class);
    bind(WorkspaceStatusCache.class)
        .to(org.eclipse.che.multiuser.api.distributed.cache.JGroupsWorkspaceStatusCache.class);

    bind(WorkspaceStopPropagator.class).asEagerSingleton();
  }
}
