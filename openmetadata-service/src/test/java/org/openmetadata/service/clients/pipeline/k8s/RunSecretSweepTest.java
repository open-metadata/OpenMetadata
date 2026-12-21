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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.apis.CoreV1Api;
import io.kubernetes.client.openapi.models.V1ObjectMeta;
import io.kubernetes.client.openapi.models.V1OwnerReference;
import io.kubernetes.client.openapi.models.V1Secret;
import io.kubernetes.client.openapi.models.V1SecretList;
import io.kubernetes.client.openapi.models.V1Status;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** The sweep deletes the run Secrets a stopped server left without their run, and nothing else. */
class RunSecretSweepTest {
  private static final String NAMESPACE = "pipelines";
  private static final Instant NOW = Instant.parse("2026-12-21T12:00:00Z");
  private static final K8sCalls DIRECT =
      new K8sCalls() {
        @Override
        public <T> T withRetry(Call<T> call) throws ApiException {
          return call.execute();
        }
      };

  private final CoreV1Api coreApi = mock(CoreV1Api.class);
  private final CoreV1Api.APIlistNamespacedSecretRequest list =
      mock(CoreV1Api.APIlistNamespacedSecretRequest.class);
  private final CoreV1Api.APIdeleteNamespacedSecretRequest delete =
      mock(CoreV1Api.APIdeleteNamespacedSecretRequest.class);
  private final CoreV1Api.APIcreateNamespacedSecretRequest create =
      mock(CoreV1Api.APIcreateNamespacedSecretRequest.class);
  private RunSecrets secrets;

  @BeforeEach
  void setUp() throws ApiException {
    secrets =
        new RunSecrets(
            () -> coreApi, NAMESPACE, DIRECT, Map.of(), Clock.fixed(NOW, ZoneOffset.UTC));
    when(coreApi.listNamespacedSecret(NAMESPACE)).thenReturn(list);
    when(list.labelSelector(any())).thenReturn(list);
    when(coreApi.deleteNamespacedSecret(anyString(), eq(NAMESPACE))).thenReturn(delete);
    when(delete.execute()).thenReturn(new V1Status());
  }

  @Test
  void deletesOnlyUnownedRunSecretsOlderThanTheGracePeriod() throws ApiException {
    when(list.execute())
        .thenReturn(
            new V1SecretList()
                .items(
                    List.of(
                        secret("left-over", Duration.ofMinutes(11), false),
                        secret("starting", Duration.ofMinutes(1), false),
                        secret("running", Duration.ofHours(3), true))));

    secrets.sweep();

    verify(list).labelSelector("openmetadata.org/run-config=true");
    verify(coreApi).deleteNamespacedSecret("left-over", NAMESPACE);
    verify(coreApi, never()).deleteNamespacedSecret("starting", NAMESPACE);
    verify(coreApi, never()).deleteNamespacedSecret("running", NAMESPACE);
  }

  @Test
  void aSecretDeletedMeanwhileIsNotAFailure() throws ApiException {
    when(list.execute())
        .thenReturn(new V1SecretList().items(List.of(secret("gone", Duration.ofHours(1), false))));
    when(delete.execute()).thenThrow(new ApiException(404, "Not Found"));

    assertDoesNotThrow(() -> secrets.sweep());
  }

  @Test
  void aDueSweepIsTriedAtMostOncePerGracePeriodAndNeverFails() throws ApiException {
    when(list.execute()).thenThrow(new ApiException(403, "Forbidden"));

    assertDoesNotThrow(secrets::sweepIfDue);
    assertDoesNotThrow(secrets::sweepIfDue);

    verify(list, times(1)).execute();
  }

  @Test
  void aSweepIsDueAgainOnceTheGracePeriodHasPassed() throws ApiException {
    MutableClock clock = new MutableClock(NOW);
    RunSecrets swept = new RunSecrets(() -> coreApi, NAMESPACE, DIRECT, Map.of(), clock);
    when(list.execute()).thenReturn(new V1SecretList().items(List.of()));

    swept.sweepIfDue();
    clock.now = NOW.plus(Duration.ofMinutes(5));
    swept.sweepIfDue();
    clock.now = NOW.plus(Duration.ofMinutes(11));
    swept.sweepIfDue();

    verify(list, times(2)).execute();
  }

  private static final class MutableClock extends Clock {
    private Instant now;

    private MutableClock(Instant now) {
      this.now = now;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  /** Every run Secret carries the run label the sweep selects on, whatever the run is for. */
  @Test
  void aRunSecretIsLabelledForTheSweep() throws ApiException {
    when(coreApi.createNamespacedSecret(eq(NAMESPACE), any())).thenReturn(create);
    when(create.execute()).thenReturn(new V1Secret());

    secrets.createUnowned(
        "om-app-exporter-1a2b3c4d", Map.of("app.kubernetes.io/app-name", "x"), "c");

    ArgumentCaptor<V1Secret> written = ArgumentCaptor.forClass(V1Secret.class);
    verify(coreApi).createNamespacedSecret(eq(NAMESPACE), written.capture());
    assertEquals(
        Map.of("app.kubernetes.io/app-name", "x", "openmetadata.org/run-config", "true"),
        written.getValue().getMetadata().getLabels());
    assertEquals(List.of(), written.getValue().getMetadata().getOwnerReferences());
  }

  private static V1Secret secret(String name, Duration age, boolean owned) {
    V1ObjectMeta metadata =
        new V1ObjectMeta()
            .name(name)
            .creationTimestamp(OffsetDateTime.ofInstant(NOW.minus(age), ZoneOffset.UTC));
    if (owned) {
      metadata.ownerReferences(
          List.of(new V1OwnerReference().apiVersion("batch/v1").kind("Job").name(name).uid("u")));
    }
    return new V1Secret().metadata(metadata);
  }
}
