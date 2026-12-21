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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.apis.CoreV1Api;
import io.kubernetes.client.openapi.models.V1ConfigMap;
import io.kubernetes.client.openapi.models.V1Status;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The deploy's cleanup of the ConfigMap earlier releases kept a pipeline's config in. */
class LegacyConfigMapCleanupTest {
  private static final String NAMESPACE = "test-ns";
  private static final String NAME = "om-config-test-pipeline";
  private static final String LABEL = "app.kubernetes.io/pipeline=test-pipeline";
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final CoreV1Api coreApi = mock(CoreV1Api.class);
  private final CoreV1Api.APIreadNamespacedConfigMapRequest read =
      mock(CoreV1Api.APIreadNamespacedConfigMapRequest.class);
  private final CoreV1Api.APIdeleteNamespacedConfigMapRequest delete =
      mock(CoreV1Api.APIdeleteNamespacedConfigMapRequest.class);
  private final RunKind<?> ownKind = mock(RunKind.class);
  private final RunKind<?> otherKind = mock(RunKind.class);
  private final LegacyConfigMapCleanup cleanup =
      new LegacyConfigMapCleanup(() -> coreApi, NAMESPACE, ownKind, otherKind);

  @BeforeEach
  void setUp() throws ApiException {
    when(coreApi.readNamespacedConfigMap(NAME, NAMESPACE)).thenReturn(read);
    when(coreApi.deleteNamespacedConfigMap(NAME, NAMESPACE)).thenReturn(delete);
    when(delete.execute()).thenReturn(new V1Status());
  }

  @Test
  void withoutTheConfigMapNoRunIsListed() throws Exception {
    when(read.execute()).thenThrow(new ApiException(404, "Not Found"));

    cleanup.deleteUnlessRead(NAME, LABEL);

    verify(ownKind, never()).unfinished(any());
    verify(otherKind, never()).unfinishedIfServed(any());
    verify(delete, never()).execute();
  }

  @Test
  void keepsItWhileAnUnfinishedRunOfTheServersKindReadsIt() throws Exception {
    when(read.execute()).thenReturn(new V1ConfigMap());
    when(ownKind.unfinished(LABEL)).thenReturn(List.of(run(NAME)));

    cleanup.deleteUnlessRead(NAME, LABEL);

    verify(delete, never()).execute();
  }

  @Test
  void keepsItWhileAnUnfinishedRunOfTheOtherKindReadsIt() throws Exception {
    when(read.execute()).thenReturn(new V1ConfigMap());
    when(ownKind.unfinished(LABEL)).thenReturn(List.of(run("om-secret-test-pipeline")));
    when(otherKind.unfinishedIfServed(LABEL)).thenReturn(List.of(run(NAME)));

    cleanup.deleteUnlessRead(NAME, LABEL);

    verify(delete, never()).execute();
  }

  @Test
  void deletesItOnceNoUnfinishedRunReadsIt() throws Exception {
    when(read.execute()).thenReturn(new V1ConfigMap());
    when(ownKind.unfinished(LABEL)).thenReturn(List.of(run("om-secret-test-pipeline")));
    when(otherKind.unfinishedIfServed(LABEL)).thenReturn(List.of());

    cleanup.deleteUnlessRead(NAME, LABEL);

    verify(delete).execute();
  }

  @Test
  void keepsItWhenTheRunsOfTheServersKindCannotBeRead() throws Exception {
    when(read.execute()).thenReturn(new V1ConfigMap());
    when(ownKind.unfinished(LABEL)).thenThrow(new IOException("unreadable"));
    when(otherKind.unfinishedIfServed(LABEL)).thenReturn(List.of());

    cleanup.deleteUnlessRead(NAME, LABEL);

    verify(delete, never()).execute();
  }

  @Test
  void keepsItWithoutFailingWhenTheServersKindRefusesTheListing() throws Exception {
    when(read.execute()).thenReturn(new V1ConfigMap());
    when(ownKind.unfinished(LABEL)).thenThrow(new ApiException(403, "Forbidden"));

    cleanup.deleteUnlessRead(NAME, LABEL);

    verify(delete, never()).execute();
  }

  @Test
  void keepsItWhenTheRunsOfTheOtherKindCannotBeRead() throws Exception {
    when(read.execute()).thenReturn(new V1ConfigMap());
    when(ownKind.unfinished(LABEL)).thenReturn(List.of());
    when(otherKind.unfinishedIfServed(LABEL)).thenThrow(new ApiException(500, "Server Error"));

    cleanup.deleteUnlessRead(NAME, LABEL);

    verify(delete, never()).execute();
  }

  @Test
  void aDeleteThatFailsDoesNotFailTheDeploy() throws Exception {
    when(read.execute()).thenReturn(new V1ConfigMap());
    when(ownKind.unfinished(LABEL)).thenReturn(List.of());
    when(otherKind.unfinishedIfServed(LABEL)).thenReturn(List.of());
    when(delete.execute()).thenThrow(new ApiException(403, "Forbidden"));

    cleanup.deleteUnlessRead(NAME, LABEL);

    verify(delete).execute();
  }

  /** A run whose pod reads its config env from the ConfigMap named {@code configMapName}. */
  private static JsonNode run(String configMapName) {
    return MAPPER
        .createObjectNode()
        .set(
            "spec",
            MAPPER
                .createObjectNode()
                .set(
                    "env",
                    MAPPER
                        .createArrayNode()
                        .add(
                            MAPPER
                                .createObjectNode()
                                .set(
                                    "valueFrom",
                                    MAPPER
                                        .createObjectNode()
                                        .set(
                                            "configMapKeyRef",
                                            MAPPER
                                                .createObjectNode()
                                                .put("name", configMapName)
                                                .put("key", "config"))))));
  }
}
