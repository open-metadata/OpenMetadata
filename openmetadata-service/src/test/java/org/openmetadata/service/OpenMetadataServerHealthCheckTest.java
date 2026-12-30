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

package org.openmetadata.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.codahale.metrics.health.HealthCheck.Result;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchRepository;

class OpenMetadataServerHealthCheckTest {

  @Test
  void healthyBeforeSearchIsInitialized() {
    assertTrue(new OpenMetadataServerHealthCheck(() -> null).check().isHealthy());
  }

  @Test
  void healthyWhileSearchClientThreadsAreAlive() {
    assertTrue(checkWith(false).isHealthy());
  }

  @Test
  void unhealthyOnceASearchClientIoThreadHasDied() {
    final Result result = checkWith(true);

    assertFalse(result.isHealthy());
    assertEquals(OpenMetadataServerHealthCheck.SEARCH_CLIENT_DEAD, result.getMessage());
  }

  @Test
  void neverAsksTheSearchClusterWhetherItIsReachable() {
    final SearchClient searchClient = mock(SearchClient.class);
    final SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.getSearchClient()).thenReturn(searchClient);

    new OpenMetadataServerHealthCheck(() -> searchRepository).check();

    verify(searchClient, never()).isClientAvailable();
  }

  private static Result checkWith(final boolean hasDeadIoThread) {
    final SearchClient searchClient = mock(SearchClient.class);
    when(searchClient.hasDeadIoThread()).thenReturn(hasDeadIoThread);
    final SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.getSearchClient()).thenReturn(searchClient);
    return new OpenMetadataServerHealthCheck(() -> searchRepository).check();
  }
}
