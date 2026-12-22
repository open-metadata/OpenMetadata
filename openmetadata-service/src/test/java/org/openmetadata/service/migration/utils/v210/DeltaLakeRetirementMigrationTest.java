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

package org.openmetadata.service.migration.utils.v210;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.function.Supplier;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.openmetadata.sdk.PipelineServiceClientInterface;
import org.openmetadata.service.jdbi3.IngestionPipelineRepository;

class DeltaLakeRetirementMigrationTest {
  private static final String PIPELINE = "00000000-0000-0000-0000-0000000000d2";

  @Test
  void aDatabaseWithoutDeltaLakePipelinesNeverBuildsTheClient() {
    final Handle handle = stubPipelines(List.of(), List.of());
    final IngestionPipelineRepository repository = mock(IngestionPipelineRepository.class);
    final Supplier<PipelineServiceClientInterface> unbuildable =
        () -> {
          throw new IllegalStateException("pipeline service client config is missing");
        };

    DeltaLakeRetirementMigration.connectPipelineServiceClient(handle, repository, unbuildable);

    verify(repository, never()).setPipelineServiceClient(any());
  }

  @Test
  void aDeltaLakePipelineGetsTheClientBuilt() {
    assertClientConnected(stubPipelines(List.of(PIPELINE), List.of()));
  }

  @Test
  void aPipelineLeftByAKilledRunGetsTheClientBuilt() {
    assertClientConnected(stubPipelines(List.of(), List.of(PIPELINE)));
  }

  private static void assertClientConnected(final Handle handle) {
    final IngestionPipelineRepository repository = mock(IngestionPipelineRepository.class);
    final PipelineServiceClientInterface client = mock(PipelineServiceClientInterface.class);

    DeltaLakeRetirementMigration.connectPipelineServiceClient(handle, repository, () -> client);

    verify(repository).setPipelineServiceClient(client);
  }

  private static Handle stubPipelines(final List<String> owned, final List<String> pending) {
    final Handle handle = mock(Handle.class, RETURNS_DEEP_STUBS);
    when(handle.createQuery(anyString()).mapTo(String.class).list()).thenReturn(owned);
    when(handle.createQuery(anyString()).bind(anyString(), anyString()).mapTo(String.class).list())
        .thenReturn(pending);
    return handle;
  }
}
