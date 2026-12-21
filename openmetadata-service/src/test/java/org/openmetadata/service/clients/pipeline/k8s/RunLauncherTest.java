/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.clients.pipeline.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.apis.BatchV1Api;
import io.kubernetes.client.openapi.apis.CustomObjectsApi;
import io.kubernetes.client.openapi.models.V1Job;
import io.kubernetes.client.openapi.models.V1JobSpec;
import io.kubernetes.client.openapi.models.V1ObjectMeta;
import io.kubernetes.client.openapi.models.V1OwnerReference;
import io.kubernetes.client.openapi.models.V1Status;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

/**
 * Every one-off run starts the same way whatever its kind: Secret, run, adopt. Each test runs once
 * per kind, against that kind's API calls.
 */
class RunLauncherTest {
  private static final String NAMESPACE = "pipelines";
  private static final String RUN_NAME = "om-job-orders-1a2b3c4d";
  private static final Map<String, String> RUN_LABELS =
      Map.of("app.kubernetes.io/pipeline", "orders");
  private static final String CONFIG = "workflow-config";
  private static final String RUN_UID = "run-uid";
  private static final K8sCalls DIRECT =
      new K8sCalls() {
        @Override
        public <T> T withRetry(Call<T> call) throws ApiException {
          return call.execute();
        }
      };

  static Stream<Arguments> kinds() {
    return Stream.of(Arguments.of(new JobKind()), Arguments.of(new OMJobKind()));
  }

  static Stream<Arguments> kindsAndUnfinishedCreates() {
    return Stream.of(409, 0)
        .flatMap(
            code ->
                Stream.of(Arguments.of(new JobKind(), code), Arguments.of(new OMJobKind(), code)));
  }

  @ParameterizedTest
  @MethodSource("kinds")
  void theSecretIsWrittenBeforeTheRunWhichThenAdoptsIt(KindUnderTest kind) throws Exception {
    RunSecrets secrets = mock(RunSecrets.class);
    kind.createAnswers(RUN_UID);

    kind.start(new RunLauncher(secrets));

    InOrder order = inOrder(secrets, kind.api());
    order.verify(secrets).createUnowned(RUN_NAME, RUN_LABELS, CONFIG);
    kind.verifyCreated(order);
    ArgumentCaptor<V1OwnerReference> owner = ArgumentCaptor.forClass(V1OwnerReference.class);
    order.verify(secrets).adopt(eq(RUN_NAME), owner.capture());
    kind.assertOwner(owner.getValue(), RUN_UID);
    kind.verifyNeverDeleted();
    verify(secrets, never()).delete(anyString());
  }

  @ParameterizedTest
  @MethodSource("kinds")
  void aRunWhoseSecretCannotBeWrittenIsNeverCreated(KindUnderTest kind) throws Exception {
    RunSecrets secrets = mock(RunSecrets.class);
    ApiException refused = new ApiException(403, "Forbidden");
    when(secrets.createUnowned(any(), any(), any())).thenThrow(refused);

    assertSame(
        refused, assertThrows(ApiException.class, () -> kind.start(new RunLauncher(secrets))));

    kind.verifyNeverCreated();
    verify(secrets, never()).delete(anyString());
  }

  @ParameterizedTest
  @MethodSource("kinds")
  void aRunThatCannotBeCreatedTakesItsSecretWithIt(KindUnderTest kind) throws Exception {
    RunSecrets secrets = mock(RunSecrets.class);
    kind.createFails(new ApiException(403, "Forbidden"));

    ApiException failure =
        assertThrows(ApiException.class, () -> kind.start(new RunLauncher(secrets)));

    assertEquals(403, failure.getCode());
    verify(secrets).delete(RUN_NAME);
    verify(secrets, never()).adopt(any(), any());
    kind.verifyNeverDeleted();
  }

  @ParameterizedTest
  @MethodSource("kinds")
  void aRunThatCannotAdoptItsSecretIsDeletedWithIt(KindUnderTest kind) throws Exception {
    RunSecrets secrets = mock(RunSecrets.class);
    kind.createAnswers(RUN_UID);
    when(secrets.adopt(eq(RUN_NAME), any())).thenThrow(new ApiException(403, "Forbidden"));
    kind.deleteAnswers();

    ApiException failure =
        assertThrows(ApiException.class, () -> kind.start(new RunLauncher(secrets)));

    assertEquals(403, failure.getCode());
    kind.verifyDeletedInTheBackground();
    verify(secrets).delete(RUN_NAME);
  }

  @ParameterizedTest
  @MethodSource("kinds")
  void aFailedCleanupStillDeletesTheRestAndReportsTheStartFailure(KindUnderTest kind)
      throws Exception {
    RunSecrets secrets = mock(RunSecrets.class);
    kind.createAnswers(RUN_UID);
    when(secrets.adopt(eq(RUN_NAME), any())).thenThrow(new ApiException(403, "Forbidden"));
    kind.deleteFails(new ApiException(500, "Internal Server Error"));
    doThrow(new ApiException(500, "Internal Server Error")).when(secrets).delete(RUN_NAME);

    ApiException failure =
        assertThrows(ApiException.class, () -> kind.start(new RunLauncher(secrets)));

    assertEquals(403, failure.getCode());
    kind.verifyDeletedInTheBackground();
    verify(secrets).delete(RUN_NAME);
  }

  /** A create that finds the run written (409), or got no answer (0), reads it back and goes on. */
  @ParameterizedTest
  @MethodSource("kindsAndUnfinishedCreates")
  void aRunACreateMayHaveWrittenIsReadBackAndAdoptsItsSecret(KindUnderTest kind, int code)
      throws Exception {
    RunSecrets secrets = mock(RunSecrets.class);
    kind.createFails(
        code == 0 ? new ApiException(new IOException("reset")) : new ApiException(code, "x"));
    kind.readAnswers(RUN_UID);

    kind.start(new RunLauncher(secrets));

    ArgumentCaptor<V1OwnerReference> owner = ArgumentCaptor.forClass(V1OwnerReference.class);
    verify(secrets).adopt(eq(RUN_NAME), owner.capture());
    kind.assertOwner(owner.getValue(), RUN_UID);
    verify(secrets, never()).delete(anyString());
  }

  @ParameterizedTest
  @MethodSource("kinds")
  void aRunNeitherCreatedNorFoundTakesItsSecretWithIt(KindUnderTest kind) throws Exception {
    RunSecrets secrets = mock(RunSecrets.class);
    kind.createFails(new ApiException(new IOException("reset")));
    kind.readFails(new ApiException(404, "Not Found"));

    ApiException failure =
        assertThrows(ApiException.class, () -> kind.start(new RunLauncher(secrets)));

    assertEquals(0, failure.getCode(), "the create's failure, with the read's suppressed");
    assertEquals(404, ((ApiException) failure.getSuppressed()[0]).getCode());
    verify(secrets).delete(RUN_NAME);
  }

  /** One kind of run, its mocked API, and the run object the launcher starts. */
  interface KindUnderTest {
    Object api();

    void start(RunLauncher launcher) throws ApiException;

    void createAnswers(String uid) throws ApiException;

    void createFails(ApiException failure) throws ApiException;

    void readAnswers(String uid) throws ApiException;

    void readFails(ApiException failure) throws ApiException;

    void deleteAnswers() throws ApiException;

    void deleteFails(ApiException failure) throws ApiException;

    void verifyCreated(InOrder order) throws ApiException;

    void verifyNeverCreated() throws ApiException;

    void verifyDeletedInTheBackground() throws ApiException;

    void verifyNeverDeleted() throws ApiException;

    void assertOwner(V1OwnerReference owner, String uid);
  }

  static final class JobKind implements KindUnderTest {
    private final BatchV1Api batch = mock(BatchV1Api.class);
    private final BatchV1Api.APIcreateNamespacedJobRequest create =
        mock(BatchV1Api.APIcreateNamespacedJobRequest.class);
    private final BatchV1Api.APIreadNamespacedJobRequest read =
        mock(BatchV1Api.APIreadNamespacedJobRequest.class);
    private final BatchV1Api.APIdeleteNamespacedJobRequest delete =
        mock(BatchV1Api.APIdeleteNamespacedJobRequest.class);
    private final JobRunKind kind =
        new JobRunKind(
            () -> batch, NAMESPACE, DIRECT, new RunKind.Builders<>(null, null, null), null);
    private final V1Job run =
        new V1Job()
            .metadata(new V1ObjectMeta().name(RUN_NAME).labels(RUN_LABELS))
            .spec(new V1JobSpec());

    @Override
    public Object api() {
      return batch;
    }

    @Override
    public void start(RunLauncher launcher) throws ApiException {
      launcher.start(kind, run, CONFIG);
    }

    @Override
    public void createAnswers(String uid) throws ApiException {
      when(batch.createNamespacedJob(NAMESPACE, run)).thenReturn(create);
      when(create.execute()).thenReturn(job(uid));
    }

    @Override
    public void createFails(ApiException failure) throws ApiException {
      when(batch.createNamespacedJob(NAMESPACE, run)).thenReturn(create);
      when(create.execute()).thenThrow(failure);
    }

    @Override
    public void readAnswers(String uid) throws ApiException {
      when(batch.readNamespacedJob(RUN_NAME, NAMESPACE)).thenReturn(read);
      when(read.execute()).thenReturn(job(uid));
    }

    @Override
    public void readFails(ApiException failure) throws ApiException {
      when(batch.readNamespacedJob(RUN_NAME, NAMESPACE)).thenReturn(read);
      when(read.execute()).thenThrow(failure);
    }

    @Override
    public void deleteAnswers() throws ApiException {
      when(batch.deleteNamespacedJob(RUN_NAME, NAMESPACE)).thenReturn(delete);
      when(delete.propagationPolicy("Background")).thenReturn(delete);
      when(delete.execute()).thenReturn(new V1Status());
    }

    @Override
    public void deleteFails(ApiException failure) throws ApiException {
      when(batch.deleteNamespacedJob(RUN_NAME, NAMESPACE)).thenReturn(delete);
      when(delete.propagationPolicy("Background")).thenReturn(delete);
      when(delete.execute()).thenThrow(failure);
    }

    @Override
    public void verifyCreated(InOrder order) {
      order.verify(batch).createNamespacedJob(NAMESPACE, run);
      assertNull(run.getSpec().getSuspend(), "the Job starts once created: its Secret exists");
    }

    @Override
    public void verifyNeverCreated() {
      verify(batch, never()).createNamespacedJob(any(), any());
    }

    @Override
    public void verifyDeletedInTheBackground() throws ApiException {
      verify(batch).deleteNamespacedJob(RUN_NAME, NAMESPACE);
      verify(delete).propagationPolicy("Background");
    }

    @Override
    public void verifyNeverDeleted() {
      verify(batch, never()).deleteNamespacedJob(any(), any());
    }

    @Override
    public void assertOwner(V1OwnerReference owner, String uid) {
      assertEquals(
          new V1OwnerReference().apiVersion("batch/v1").kind("Job").name(RUN_NAME).uid(uid), owner);
    }

    @Override
    public String toString() {
      return "Job";
    }

    private static V1Job job(String uid) {
      return new V1Job().metadata(new V1ObjectMeta().name(RUN_NAME).uid(uid));
    }
  }

  static final class OMJobKind implements KindUnderTest {
    private static final String GROUP = "pipelines.openmetadata.org";
    private final CustomObjectsApi customObjects = mock(CustomObjectsApi.class);
    private final CustomObjectsApi.APIcreateNamespacedCustomObjectRequest create =
        mock(CustomObjectsApi.APIcreateNamespacedCustomObjectRequest.class);
    private final CustomObjectsApi.APIgetNamespacedCustomObjectRequest read =
        mock(CustomObjectsApi.APIgetNamespacedCustomObjectRequest.class);
    private final CustomObjectsApi.APIdeleteNamespacedCustomObjectRequest delete =
        mock(CustomObjectsApi.APIdeleteNamespacedCustomObjectRequest.class);
    private final OMJobRunKind kind =
        new OMJobRunKind(
            () -> customObjects, NAMESPACE, DIRECT, new RunKind.Builders<>(null, null, null));
    private final OMJob run =
        OMJob.builder()
            .apiVersion(GROUP + "/v1")
            .kind("OMJob")
            .metadata(OMJob.OMJobMetadata.builder().name(RUN_NAME).labels(RUN_LABELS).build())
            .spec(
                OMJob.OMJobSpec.builder()
                    .mainPodSpec(OMJob.OMJobPodSpec.builder().env(List.of()).build())
                    .exitHandlerSpec(OMJob.OMJobPodSpec.builder().env(List.of()).build())
                    .build())
            .build();

    @Override
    public Object api() {
      return customObjects;
    }

    @Override
    public void start(RunLauncher launcher) throws ApiException {
      launcher.start(kind, run, CONFIG);
    }

    @Override
    public void createAnswers(String uid) throws ApiException {
      when(customObjects.createNamespacedCustomObject(
              eq(GROUP), eq("v1"), eq(NAMESPACE), eq("omjobs"), any()))
          .thenReturn(create);
      when(create.execute()).thenReturn(omJob(uid));
    }

    @Override
    public void createFails(ApiException failure) throws ApiException {
      when(customObjects.createNamespacedCustomObject(
              eq(GROUP), eq("v1"), eq(NAMESPACE), eq("omjobs"), any()))
          .thenReturn(create);
      when(create.execute()).thenThrow(failure);
    }

    @Override
    public void readAnswers(String uid) throws ApiException {
      when(customObjects.getNamespacedCustomObject(GROUP, "v1", NAMESPACE, "omjobs", RUN_NAME))
          .thenReturn(read);
      when(read.execute()).thenReturn(omJob(uid));
    }

    @Override
    public void readFails(ApiException failure) throws ApiException {
      when(customObjects.getNamespacedCustomObject(GROUP, "v1", NAMESPACE, "omjobs", RUN_NAME))
          .thenReturn(read);
      when(read.execute()).thenThrow(failure);
    }

    @Override
    public void deleteAnswers() throws ApiException {
      when(customObjects.deleteNamespacedCustomObject(GROUP, "v1", NAMESPACE, "omjobs", RUN_NAME))
          .thenReturn(delete);
      when(delete.propagationPolicy("Background")).thenReturn(delete);
      when(delete.execute()).thenReturn(Map.of());
    }

    @Override
    public void deleteFails(ApiException failure) throws ApiException {
      when(customObjects.deleteNamespacedCustomObject(GROUP, "v1", NAMESPACE, "omjobs", RUN_NAME))
          .thenReturn(delete);
      when(delete.propagationPolicy("Background")).thenReturn(delete);
      when(delete.execute()).thenThrow(failure);
    }

    @Override
    public void verifyCreated(InOrder order) {
      order
          .verify(customObjects)
          .createNamespacedCustomObject(eq(GROUP), eq("v1"), eq(NAMESPACE), eq("omjobs"), any());
    }

    @Override
    public void verifyNeverCreated() {
      verify(customObjects, never())
          .createNamespacedCustomObject(any(), any(), any(), any(), any());
    }

    @Override
    public void verifyDeletedInTheBackground() {
      verify(customObjects)
          .deleteNamespacedCustomObject(GROUP, "v1", NAMESPACE, "omjobs", RUN_NAME);
      verify(delete).propagationPolicy("Background");
    }

    @Override
    public void verifyNeverDeleted() {
      verify(customObjects, never())
          .deleteNamespacedCustomObject(any(), any(), any(), any(), any());
    }

    @Override
    public void assertOwner(V1OwnerReference owner, String uid) {
      assertEquals(
          new V1OwnerReference().apiVersion(GROUP + "/v1").kind("OMJob").name(RUN_NAME).uid(uid),
          owner);
    }

    @Override
    public String toString() {
      return "OMJob";
    }

    private static Map<String, Object> omJob(String uid) {
      return Map.of("metadata", Map.of("name", RUN_NAME, "uid", uid));
    }
  }
}
