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
package org.eclipse.che.workspace.infrastructure.kubernetes.namespace;

import static io.fabric8.kubernetes.api.model.DeletionPropagation.BACKGROUND;
import static java.util.Collections.emptyMap;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

import io.fabric8.kubernetes.api.model.Namespace;
import io.fabric8.kubernetes.api.model.NamespaceBuilder;
import io.fabric8.kubernetes.api.model.ServiceAccount;
import io.fabric8.kubernetes.api.model.Status;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.Watch;
import io.fabric8.kubernetes.client.Watcher;
import io.fabric8.kubernetes.client.Watcher.Action;
import io.fabric8.kubernetes.client.WatcherException;
import io.fabric8.kubernetes.client.dsl.MixedOperation;
import io.fabric8.kubernetes.client.dsl.NonNamespaceOperation;
import io.fabric8.kubernetes.client.dsl.Resource;
import io.fabric8.kubernetes.client.dsl.base.PatchContext;
import io.fabric8.kubernetes.client.dsl.base.PatchType;
import java.util.Map;
import java.util.concurrent.Executor;
import org.eclipse.che.api.workspace.server.spi.InfrastructureException;
import org.eclipse.che.workspace.infrastructure.kubernetes.CheServerKubernetesClientFactory;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.stubbing.Answer;
import org.mockito.testng.MockitoTestNGListener;
import org.testng.Assert;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Listeners;
import org.testng.annotations.Test;

/**
 * Tests {@link KubernetesNamespace}
 *
 * @author Sergii Leshchenko
 */
@Listeners(MockitoTestNGListener.class)
public class KubernetesNamespaceTest {

  public static final String NAMESPACE = "testNamespace";
  public static final String WORKSPACE_ID = "workspace123";

  @Mock private KubernetesDeployments deployments;
  @Mock private KubernetesServices services;
  @Mock private KubernetesIngresses ingresses;
  @Mock private KubernetesPersistentVolumeClaims pvcs;
  @Mock private KubernetesSecrets secrets;
  @Mock private KubernetesConfigsMaps configMaps;
  @Mock private CheServerKubernetesClientFactory cheClientFactory;
  @Mock private Executor executor;
  @Mock private KubernetesClient kubernetesClient;
  @Mock private NonNamespaceOperation namespaceOperation;
  @Mock private Resource<ServiceAccount> serviceAccountResource;

  private KubernetesNamespace k8sNamespace;

  @BeforeMethod
  public void setUp() throws Exception {
    lenient().when(cheClientFactory.create(anyString())).thenReturn(kubernetesClient);

    lenient().doReturn(namespaceOperation).when(kubernetesClient).namespaces();

    final MixedOperation mixedOperation = mock(MixedOperation.class);
    final NonNamespaceOperation namespaceOperation = mock(NonNamespaceOperation.class);
    lenient().doReturn(mixedOperation).when(kubernetesClient).serviceAccounts();
    lenient().when(mixedOperation.inNamespace(anyString())).thenReturn(namespaceOperation);
    lenient().when(namespaceOperation.withName(anyString())).thenReturn(serviceAccountResource);
    lenient().when(serviceAccountResource.get()).thenReturn(mock(ServiceAccount.class));

    k8sNamespace =
        new KubernetesNamespace(
            cheClientFactory,
            WORKSPACE_ID,
            NAMESPACE,
            deployments,
            services,
            pvcs,
            ingresses,
            secrets,
            configMaps);
  }

  @Test
  public void testKubernetesNamespacePreparingWhenNamespaceExists() throws Exception {
    // given
    prepareNamespace(NAMESPACE);
    KubernetesNamespace namespace =
        new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID);

    // when
    namespace.prepare(true, Map.of(), Map.of());

    // then
    verify(namespaceOperation, never()).create(any(Namespace.class));
  }

  @Test
  public void testKubernetesNamespacePreparingCreationWhenNamespaceDoesNotExist() throws Exception {
    // given
    doThrow(new KubernetesClientException("error", 403, null))
        .doReturn(namespaceOperation)
        .doReturn(namespaceOperation)
        .when(kubernetesClient)
        .namespaces();
    Resource namespaceResource = mock(Resource.class);
    doReturn(namespaceResource).when(namespaceOperation).withName(anyString());

    KubernetesNamespace namespace =
        new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID);

    // when
    namespace.prepare(true, Map.of(), Map.of());

    // then
    ArgumentCaptor<Namespace> captor = ArgumentCaptor.forClass(Namespace.class);
    verify(namespaceOperation).create(captor.capture());
    Assert.assertEquals(captor.getValue().getMetadata().getName(), NAMESPACE);
  }

  @Test(expectedExceptions = InfrastructureException.class)
  public void throwsExceptionIfNamespaceDoesntExistAndNotAllowedToCreateIt() throws Exception {
    // given
    Resource resource = prepareNamespaceResource(NAMESPACE);
    doThrow(new KubernetesClientException("error", 403, null)).when(resource).get();
    KubernetesNamespace namespace =
        new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID);

    // when
    namespace.prepare(false, Map.of(), Map.of());

    // then
    // exception is thrown
  }

  @Test
  public void testKubernetesNamespaceCleaningUp() throws Exception {
    // when
    k8sNamespace.cleanUp();

    verify(ingresses).delete();
    verify(services).delete();
    verify(deployments).delete();
    verify(secrets).delete();
    verify(configMaps).delete();
  }

  @Test
  public void testKubernetesNamespaceCleaningUpIfExceptionsOccurs() throws Exception {
    doThrow(new InfrastructureException("err1.")).when(services).delete();
    doThrow(new InfrastructureException("err2.")).when(deployments).delete();

    InfrastructureException error = null;
    // when
    try {
      k8sNamespace.cleanUp();

    } catch (InfrastructureException e) {
      error = e;
    }

    // then
    assertNotNull(error);
    String message = error.getMessage();
    assertEquals(message, "Error(s) occurs while cleaning up the namespace. err1. err2.");
    verify(ingresses).delete();
  }

  @Test(expectedExceptions = InfrastructureException.class)
  public void testThrowsInfrastructureExceptionWhenFailedToGetNamespaceServiceAccounts()
      throws Exception {
    final Resource resource = prepareNamespaceResource(NAMESPACE);
    doThrow(new KubernetesClientException("error", 403, null)).when(resource).get();
    doThrow(KubernetesClientException.class).when(kubernetesClient).serviceAccounts();

    new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID)
        .prepare(false, Map.of(), Map.of());
  }

  @Test(expectedExceptions = InfrastructureException.class)
  public void testThrowsInfrastructureExceptionWhenServiceAccountEventNotPublished()
      throws Exception {
    final Resource resource = prepareNamespaceResource(NAMESPACE);
    doThrow(new KubernetesClientException("error", 403, null)).when(resource).get();
    when(serviceAccountResource.get()).thenReturn(null);

    new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID)
        .prepare(false, Map.of(), Map.of());
  }

  @Test(expectedExceptions = InfrastructureException.class)
  public void testThrowsInfrastructureExceptionWhenWatcherClosed() throws Exception {
    final Resource resource = prepareNamespaceResource(NAMESPACE);
    doThrow(new KubernetesClientException("error", 403, null)).when(resource).get();
    when(serviceAccountResource.get()).thenReturn(null);
    doAnswer(
            (Answer<Watch>)
                invocation -> {
                  final Watcher<ServiceAccount> watcher = invocation.getArgument(0);
                  watcher.onClose(mock(WatcherException.class));
                  return mock(Watch.class);
                })
        .when(serviceAccountResource)
        .watch(any());

    new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID)
        .prepare(false, Map.of(), Map.of());
  }

  @Test
  public void testStopsWaitingServiceAccountEventJustAfterEventReceived() throws Exception {
    // given
    doThrow(new KubernetesClientException("error", 403, null))
        .doReturn(namespaceOperation)
        .doReturn(namespaceOperation)
        .when(kubernetesClient)
        .namespaces();
    Resource namespaceResource = mock(Resource.class);
    doReturn(namespaceResource).when(namespaceOperation).withName(anyString());

    when(serviceAccountResource.get()).thenReturn(null);
    doAnswer(
            invocation -> {
              final Watcher<ServiceAccount> watcher = invocation.getArgument(0);
              watcher.eventReceived(Action.ADDED, mock(ServiceAccount.class));
              return mock(Watch.class);
            })
        .when(serviceAccountResource)
        .watch(any());

    KubernetesNamespace namespace =
        new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID);

    // when
    namespace.prepare(true, Map.of(), Map.of());

    verify(serviceAccountResource).get();
    verify(serviceAccountResource).watch(any());
  }

  @Test
  public void testDeletesExistingNamespace() throws Exception {
    // given
    KubernetesNamespace namespace =
        new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID);
    Resource resource = prepareNamespaceResource(NAMESPACE);

    // when
    namespace.delete();

    // then
    verify(resource).delete();
  }

  @Test
  public void testDoesntFailIfDeletedNamespaceDoesntExist() throws Exception {
    // given
    KubernetesNamespace namespace =
        new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID);
    Resource resource = prepareNamespaceResource(NAMESPACE);
    when(resource.delete()).thenThrow(new KubernetesClientException("err", 404, null));

    // when
    namespace.delete();

    // then
    verify(resource).delete();
    // and no exception is thrown
  }

  @Test
  public void testDoesntFailIfDeletedNamespaceIsBeingDeleted() throws Exception {
    // given
    KubernetesNamespace namespace =
        new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID);
    Resource resource = prepareNamespaceResource(NAMESPACE);
    when(resource.delete()).thenThrow(new KubernetesClientException("err", 409, null));

    // when
    namespace.delete();

    // then
    verify(resource).delete();
    // and no exception is thrown
  }

  @Test
  public void testLabelNamespace() throws InfrastructureException {
    // given
    prepareNamespace(NAMESPACE);
    KubernetesNamespace kubernetesNamespace =
        new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID);

    NonNamespaceOperation cheNamespaces = prepareCheSaNamespaces();
    Resource cheNamespaceResource = prepareCheSaNamespaceResource(cheNamespaces, NAMESPACE);

    ArgumentCaptor<PatchContext> patchContextCaptor = ArgumentCaptor.forClass(PatchContext.class);
    ArgumentCaptor<Namespace> patchCaptor = ArgumentCaptor.forClass(Namespace.class);
    doAnswer(a -> a.getArgument(1))
        .when(cheNamespaceResource)
        .patch(patchContextCaptor.capture(), patchCaptor.capture());

    Map<String, String> labels = Map.of("label.with.this", "yes", "and.this", "of courese");

    // when
    kubernetesNamespace.prepare(true, labels, emptyMap());

    // then
    assertEquals(patchContextCaptor.getValue().getPatchType(), PatchType.STRATEGIC_MERGE);
    Namespace patch = patchCaptor.getValue();
    assertEquals(patch.getMetadata().getName(), NAMESPACE);
    // only the labels che manages are sent, so that the patch can't remove anybody else's
    assertEquals(patch.getMetadata().getLabels(), labels);
    assertTrue(isNullOrEmpty(patch.getMetadata().getAnnotations()));
    // a merge patch carries no resource version, so it can't conflict with a concurrent write
    assertNull(patch.getMetadata().getResourceVersion());
    verify(cheNamespaces, never()).resource(any(Namespace.class));
  }

  @Test
  public void testDontTryToLabelNamespaceIfAlreadyLabeled() throws InfrastructureException {
    // given
    Map<String, String> labels = Map.of("label.with.this", "yes", "and.this", "of courese");

    Namespace namespace = prepareNamespace(NAMESPACE);
    namespace.getMetadata().setLabels(labels);
    KubernetesNamespace kubernetesNamespace =
        new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID);

    NonNamespaceOperation cheNamespaces = prepareCheSaNamespaces();
    Resource cheNamespaceResource = prepareCheSaNamespaceResource(cheNamespaces, NAMESPACE);

    // when
    kubernetesNamespace.prepare(true, labels, emptyMap());

    // then
    assertTrue(namespace.getMetadata().getLabels().entrySet().containsAll(labels.entrySet()));
    verify(cheNamespaceResource, never()).patch(any(PatchContext.class), any(Namespace.class));
    verify(cheNamespaces, never()).resource(any(Namespace.class));
  }

  @Test
  public void testDontTryToLabelNamespaceIfNoNamespacesProvided() throws InfrastructureException {
    // given
    Map<String, String> existingLabels = Map.of("some", "labels");
    Namespace namespace = prepareNamespace(NAMESPACE);
    namespace.getMetadata().setLabels(existingLabels);
    KubernetesNamespace kubernetesNamespace =
        new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID);

    NonNamespaceOperation cheNamespaces = prepareCheSaNamespaces();
    Resource cheNamespaceResource = prepareCheSaNamespaceResource(cheNamespaces, NAMESPACE);

    // when
    kubernetesNamespace.prepare(true, emptyMap(), emptyMap());

    // then
    assertTrue(
        namespace.getMetadata().getLabels().entrySet().containsAll(existingLabels.entrySet()));
    verify(cheNamespaceResource, never()).patch(any(PatchContext.class), any(Namespace.class));
    verify(cheNamespaces, never()).resource(any(Namespace.class));
  }

  @Test
  public void testAnnotateNamespace() throws InfrastructureException {
    // given
    prepareNamespace(NAMESPACE);
    KubernetesNamespace kubernetesNamespace =
        new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID);

    NonNamespaceOperation cheNamespaces = prepareCheSaNamespaces();
    Resource cheNamespaceResource = prepareCheSaNamespaceResource(cheNamespaces, NAMESPACE);

    ArgumentCaptor<PatchContext> patchContextCaptor = ArgumentCaptor.forClass(PatchContext.class);
    ArgumentCaptor<Namespace> patchCaptor = ArgumentCaptor.forClass(Namespace.class);
    doAnswer(a -> a.getArgument(1))
        .when(cheNamespaceResource)
        .patch(patchContextCaptor.capture(), patchCaptor.capture());

    Map<String, String> annotations = Map.of("annotate.with.this", "yes", "and.this", "of courese");

    // when
    kubernetesNamespace.prepare(true, emptyMap(), annotations);

    // then
    assertEquals(patchContextCaptor.getValue().getPatchType(), PatchType.STRATEGIC_MERGE);
    Namespace patch = patchCaptor.getValue();
    assertEquals(patch.getMetadata().getName(), NAMESPACE);
    // only the annotations che manages are sent, so that the patch can't remove anybody else's
    assertEquals(patch.getMetadata().getAnnotations(), annotations);
    assertTrue(isNullOrEmpty(patch.getMetadata().getLabels()));
    // a merge patch carries no resource version, so it can't conflict with a concurrent write
    assertNull(patch.getMetadata().getResourceVersion());
  }

  @Test
  public void testDontTryToAnnotateNamespaceIfAlreadyAnnoted() throws InfrastructureException {
    // given
    Map<String, String> annotations =
        Map.of("annotation.with.this", "yes", "and.this", "of courese");

    Namespace namespace = prepareNamespace(NAMESPACE);
    namespace.getMetadata().setAnnotations(annotations);
    KubernetesNamespace kubernetesNamespace =
        new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID);

    // when
    kubernetesNamespace.prepare(true, emptyMap(), annotations);

    // then
    assertTrue(
        namespace.getMetadata().getAnnotations().entrySet().containsAll(annotations.entrySet()));
  }

  @Test
  public void testDontTryToAnnotateNamespaceIfNoNamespacesProvided()
      throws InfrastructureException {
    // given
    Map<String, String> existingAnnotations = Map.of("some", "annotations");
    Namespace namespace = prepareNamespace(NAMESPACE);
    namespace.getMetadata().setAnnotations(existingAnnotations);
    KubernetesNamespace kubernetesNamespace =
        new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID);

    // when
    kubernetesNamespace.prepare(true, emptyMap(), emptyMap());

    // then
    assertTrue(
        namespace
            .getMetadata()
            .getAnnotations()
            .entrySet()
            .containsAll(existingAnnotations.entrySet()));
  }

  @Test
  public void testFallBackToUpdateWhenPatchingIsForbidden() throws InfrastructureException {
    // given
    Map<String, String> labels = Map.of("label.with.this", "yes");

    prepareNamespace(NAMESPACE);
    KubernetesNamespace kubernetesNamespace =
        new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID);

    NonNamespaceOperation cheNamespaces = prepareCheSaNamespaces();
    Resource cheNamespaceResource = prepareCheSaNamespaceResource(cheNamespaces, NAMESPACE);
    doThrow(new KubernetesClientException("cannot patch", 403, new Status()))
        .when(cheNamespaceResource)
        .patch(any(PatchContext.class), any(Namespace.class));
    // the namespace carries a label set by somebody else after che has read it
    doReturn(namespaceWith("foreign.controller/label", "set-by-somebody-else", "42"))
        .when(cheNamespaceResource)
        .get();

    ArgumentCaptor<Namespace> updateCaptor = ArgumentCaptor.forClass(Namespace.class);
    Resource updatedResource = mock(Resource.class);
    doReturn(updatedResource).when(cheNamespaces).resource(updateCaptor.capture());
    doAnswer(a -> updateCaptor.getValue()).when(updatedResource).update();

    // when
    kubernetesNamespace.prepare(true, labels, emptyMap());

    // then
    Namespace updated = updateCaptor.getValue();
    assertTrue(updated.getMetadata().getLabels().entrySet().containsAll(labels.entrySet()));
    // the update is built from the namespace as it is now, so it can't remove the foreign label
    assertEquals(
        updated.getMetadata().getLabels().get("foreign.controller/label"), "set-by-somebody-else");
    // and it is sent with the resource version it was read with, so it can't overwrite a
    // concurrent write either
    assertEquals(updated.getMetadata().getResourceVersion(), "42");
  }

  @Test
  public void testRereadNamespaceAndRetryUpdateOnConflict() throws InfrastructureException {
    // given
    Map<String, String> labels = Map.of("label.with.this", "yes");

    prepareNamespace(NAMESPACE);
    KubernetesNamespace kubernetesNamespace =
        new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID);

    NonNamespaceOperation cheNamespaces = prepareCheSaNamespaces();
    Resource cheNamespaceResource = prepareCheSaNamespaceResource(cheNamespaces, NAMESPACE);
    doThrow(new KubernetesClientException("cannot patch", 403, new Status()))
        .when(cheNamespaceResource)
        .patch(any(PatchContext.class), any(Namespace.class));
    // somebody else labels the namespace in between the two reads
    when(cheNamespaceResource.get())
        .thenReturn(
            namespaceWith(null, null, "42"),
            namespaceWith("foreign.controller/label", "set-by-somebody-else", "43"));

    ArgumentCaptor<Namespace> updateCaptor = ArgumentCaptor.forClass(Namespace.class);
    Resource updatedResource = mock(Resource.class);
    doReturn(updatedResource).when(cheNamespaces).resource(updateCaptor.capture());
    when(updatedResource.update())
        .thenThrow(new KubernetesClientException("conflict", 409, new Status()))
        .thenAnswer(a -> updateCaptor.getValue());

    // when
    kubernetesNamespace.prepare(true, labels, emptyMap());

    // then
    verify(updatedResource, times(2)).update();
    Namespace updated = updateCaptor.getValue();
    assertTrue(updated.getMetadata().getLabels().entrySet().containsAll(labels.entrySet()));
    // the retry is built from the namespace as it is after the conflicting write
    assertEquals(
        updated.getMetadata().getLabels().get("foreign.controller/label"), "set-by-somebody-else");
    assertEquals(updated.getMetadata().getResourceVersion(), "43");
  }

  @Test
  public void testDoNotFailWhenNoPermissionsToUpdateNamespace() throws InfrastructureException {
    // given
    Map<String, String> labels = Map.of("label.with.this", "yes", "and.this", "of courese");

    prepareNamespace(NAMESPACE);
    KubernetesNamespace kubernetesNamespace =
        new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID);

    NonNamespaceOperation cheNamespaces = prepareCheSaNamespaces();
    Resource cheNamespaceResource = prepareCheSaNamespaceResource(cheNamespaces, NAMESPACE);
    doThrow(new KubernetesClientException("No permissions.", 403, new Status()))
        .when(cheNamespaceResource)
        .patch(any(PatchContext.class), any(Namespace.class));
    doReturn(namespaceWith(null, null, "42")).when(cheNamespaceResource).get();

    Resource updatedResource = mock(Resource.class);
    doReturn(updatedResource).when(cheNamespaces).resource(any(Namespace.class));
    doThrow(new KubernetesClientException("No permissions.", 403, new Status()))
        .when(updatedResource)
        .update();

    // when
    kubernetesNamespace.prepare(true, labels, emptyMap());

    // then
    verify(cheNamespaceResource).patch(any(PatchContext.class), any(Namespace.class));
    verify(updatedResource).update();
    // and no exception is thrown
  }

  @Test(expectedExceptions = InfrastructureException.class)
  public void testFailWhenFailToUpdateNamespace() throws InfrastructureException {
    // given
    Map<String, String> labels = Map.of("label.with.this", "yes", "and.this", "of courese");

    prepareNamespace(NAMESPACE);
    KubernetesNamespace kubernetesNamespace =
        new KubernetesNamespace(cheClientFactory, executor, NAMESPACE, WORKSPACE_ID);

    NonNamespaceOperation cheNamespaces = prepareCheSaNamespaces();
    Resource cheNamespaceResource = prepareCheSaNamespaceResource(cheNamespaces, NAMESPACE);
    doThrow(new KubernetesClientException("Some other error", 500, new Status()))
        .when(cheNamespaceResource)
        .patch(any(PatchContext.class), any(Namespace.class));

    // when
    kubernetesNamespace.prepare(true, labels, emptyMap());
  }

  private static boolean isNullOrEmpty(Map<String, String> entries) {
    return entries == null || entries.isEmpty();
  }

  private NonNamespaceOperation prepareCheSaNamespaces() throws InfrastructureException {
    KubernetesClient cheKubeClient = mock(KubernetesClient.class);
    lenient().doReturn(cheKubeClient).when(cheClientFactory).create();

    NonNamespaceOperation cheNamespaces = mock(NonNamespaceOperation.class);
    lenient().doReturn(cheNamespaces).when(cheKubeClient).namespaces();
    return cheNamespaces;
  }

  private Resource prepareCheSaNamespaceResource(
      NonNamespaceOperation cheNamespaces, String namespaceName) {
    Resource resource = mock(Resource.class);
    lenient().doReturn(resource).when(cheNamespaces).withName(namespaceName);
    return resource;
  }

  private Namespace namespaceWith(String labelKey, String labelValue, String resourceVersion) {
    NamespaceBuilder builder =
        new NamespaceBuilder()
            .withNewMetadata()
            .withName(NAMESPACE)
            .withResourceVersion(resourceVersion)
            .endMetadata();
    if (labelKey != null) {
      builder = builder.editMetadata().addToLabels(labelKey, labelValue).endMetadata();
    }
    return builder.build();
  }

  private Resource prepareNamespaceResource(String namespaceName) {
    Resource namespaceResource = mock(Resource.class);
    doReturn(namespaceResource).when(namespaceOperation).withName(namespaceName);
    lenient()
        .doReturn(namespaceResource)
        .when(namespaceResource)
        .withPropagationPolicy(eq(BACKGROUND));
    when(namespaceResource.get())
        .thenReturn(
            new NamespaceBuilder().withNewMetadata().withName(namespaceName).endMetadata().build());
    kubernetesClient.namespaces().withName(namespaceName).get();
    return namespaceResource;
  }

  private Namespace prepareNamespace(String namespaceName) {
    Namespace namespace =
        new NamespaceBuilder().withNewMetadata().withName(namespaceName).endMetadata().build();
    Resource namespaceResource = prepareNamespaceResource(namespaceName);
    doReturn(namespace).when(namespaceResource).get();
    return namespace;
  }
}
