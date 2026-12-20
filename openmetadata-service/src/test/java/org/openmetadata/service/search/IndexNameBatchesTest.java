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
package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class IndexNameBatchesTest {
  private static final List<String> EVERY_STAGED_INDEX =
      IntStream.range(0, 90)
          .mapToObj(
              "openmetadata_some_entity_type_%02d_search_index_rebuild_1797719224769"::formatted)
          .toList();

  @Test
  void aFewIndexesStayInOneRequest() throws IOException {
    final List<String> few = EVERY_STAGED_INDEX.subList(0, 3);

    assertEquals(List.of(few), IndexNameBatches.send(few, batch -> batch));
    assertEquals(List.of(List.of()), IndexNameBatches.of(List.of()));
  }

  @Test
  void theIndexesOfAFullRebuildAreSplitToFitTheUrlAndNoneIsLost() {
    final List<List<String>> batches = IndexNameBatches.of(EVERY_STAGED_INDEX);

    assertTrue(batches.size() > 1);
    batches.forEach(
        batch ->
            assertTrue(String.join("%2C", batch).length() <= IndexNameBatches.MAX_ENCODED_LENGTH));
    assertEquals(EVERY_STAGED_INDEX, batches.stream().flatMap(List::stream).toList());
  }

  @Test
  void aBatchThatFailsIsReportedAfterTheOthersWereSent() {
    final IOException refused = new IOException("refused");
    final List<String> reached = new ArrayList<>();

    final IOException thrown =
        assertThrows(
            IOException.class,
            () ->
                IndexNameBatches.send(
                    EVERY_STAGED_INDEX,
                    batch -> {
                      if (batch.contains(EVERY_STAGED_INDEX.getFirst())) {
                        throw refused;
                      }
                      reached.addAll(batch);
                      return batch;
                    }));

    assertSame(refused, thrown);
    assertTrue(reached.contains(EVERY_STAGED_INDEX.getLast()));
  }
}
