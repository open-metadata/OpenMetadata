/*
 *  Copyright 2026 Collate.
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

package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.util.FullyQualifiedName;

class GlossaryTermAssetLookupTest {

  private static final int BATCH = GlossaryTermRepository.ASSET_LOOKUP_BATCH_SIZE;

  @Test
  void looksAssetsUpByTheirFqnHashesNotByTheTag() {
    String tableHash = FullyQualifiedName.buildHash("svc.db.schema.orders");

    List<SearchRequest> requests =
        GlossaryTermRepository.assetLookupRequests(Set.of(tableHash), true);

    assertEquals(1, requests.size());
    SearchRequest request = requests.getFirst();
    assertEquals("*", request.getQuery());
    assertEquals(Set.of(tableHash), hashesIn(request));
    assertEquals(1, request.getSize());
    assertTrue(request.getDeleted());
  }

  @Test
  void splitsTheHashesIntoBatchesSizedToTheirHashes() {
    Set<String> hashes = tableHashes(BATCH * 2 + 1);

    List<SearchRequest> requests = GlossaryTermRepository.assetLookupRequests(hashes, false);

    assertEquals(List.of(BATCH, BATCH, 1), requests.stream().map(SearchRequest::getSize).toList());
    requests.forEach(request -> assertEquals(request.getSize(), hashesIn(request).size()));
    Set<String> looked = new HashSet<>();
    requests.forEach(request -> looked.addAll(hashesIn(request)));
    assertEquals(hashes, looked);
  }

  @Test
  void sendsNoSearchWhenNoAssetCarriesTheTerm() {
    assertTrue(GlossaryTermRepository.assetLookupRequests(Set.of(), false).isEmpty());
  }

  private static Set<String> tableHashes(int count) {
    Set<String> hashes = new HashSet<>();
    IntStream.range(0, count)
        .forEach(i -> hashes.add(FullyQualifiedName.buildHash("svc.db.schema.table_" + i)));
    return hashes;
  }

  private static Set<String> hashesIn(SearchRequest request) {
    JsonNode terms =
        JsonUtils.readTree(request.getQueryFilter())
            .path("query")
            .path("terms")
            .path("fqnHash.keyword");
    Set<String> hashes = new HashSet<>();
    terms.forEach(hash -> hashes.add(hash.asText()));
    return hashes;
  }
}
