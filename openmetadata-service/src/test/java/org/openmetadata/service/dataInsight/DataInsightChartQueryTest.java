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
package org.openmetadata.service.dataInsight;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchRepository;

/** A chart request goes to the index its policy was chosen for. */
class DataInsightChartQueryTest {
  private SearchRepository previousSearchRepository;

  @BeforeEach
  void setUp() {
    previousSearchRepository = Entity.getSearchRepository();
    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.getClusterAlias()).thenReturn("");
    when(searchRepository.getIndexOrAliasName(anyString())).thenAnswer(call -> call.getArgument(0));
    Entity.setSearchRepository(searchRepository);
  }

  @AfterEach
  void tearDown() {
    Entity.setSearchRepository(previousSearchRepository);
  }

  @Test
  void aRequestToAnotherIndexThanTheAuthorizedOneIsRefused() {
    DataInsightChartQuery snapshot =
        DataInsightChartQuery.of(new DataInsightCustomChart().withName("chart"), 0, 1, false);

    assertDoesNotThrow(() -> snapshot.requireRequestIndex(List.of(snapshot.index())));
    assertThrows(
        IllegalStateException.class,
        () -> snapshot.requireRequestIndex(List.of("table_search_index")));
    assertThrows(
        IllegalStateException.class,
        () -> snapshot.requireRequestIndex(List.of(snapshot.index(), "table_search_index")));
  }
}
