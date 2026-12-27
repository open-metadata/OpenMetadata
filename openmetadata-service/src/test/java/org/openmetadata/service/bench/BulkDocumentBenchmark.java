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

package org.openmetadata.service.bench;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.core.type.TypeReference;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchIndexUtils;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.opensearch.OsUtils;
import os.org.opensearch.client.json.JsonData;
import os.org.opensearch.client.json.jackson.JacksonJsonpMapper;

/**
 * OpenSearch document preparation only, from already serialized table JSON to the queued payload.
 * The class name falls outside the service Surefire includes. Run on demand with {@code mvn -pl openmetadata-service test -Dtest=BulkDocumentBenchmark}.
 */
@Tag("benchmark")
class BulkDocumentBenchmark {
  private static final BenchSession.Config CONFIG = new BenchSession.Config(10, 20, 1);
  private final JacksonJsonpMapper mapper = new JacksonJsonpMapper();
  private final Table table = new Table().withName("orders");
  private final List<String> documents =
      IntStream.range(0, 1000)
          .mapToObj(
              id ->
                  JsonUtils.pojoToJson(
                      Map.of(
                          "id",
                          id,
                          "name",
                          "orders",
                          "description",
                          "東京".repeat(100),
                          "columns",
                          List.of(Map.of("name", "id", "dataType", "INT")))))
          .toList();
  private final JsonData[] batch = new JsonData[documents.size()];

  @Test
  void measureAllocationsPerBatch() {
    final BenchSession session = new BenchSession("bulk-document");
    final long bytes = prepare(true);
    final String first = batch[0].toJson().toString();
    assertEquals(bytes, prepare(false));
    assertEquals(first, batch[0].toJson().toString());
    final var before = session.run("two parses", 1, CONFIG, ignored -> prepare(true) == bytes);
    final var after = session.run("raw JSON", 1, CONFIG, ignored -> prepare(false) == bytes);
    System.out.println(BenchSession.markdown(List.of(before, after)));
  }

  private long prepare(boolean baseline) {
    long bytes = 0;
    for (int i = 0; i < documents.size(); i++) {
      final String json = documents.get(i);
      final Supplier<Map<String, Object>> document;
      if (baseline) {
        bytes += json.getBytes(StandardCharsets.UTF_8).length;
        final Map<String, Object> parsed = JsonUtils.readValue(json, new TypeReference<>() {});
        document = () -> parsed;
        batch[i] = OsUtils.toJsonData(json);
      } else {
        final var measured = SearchIndexUtils.measureUtf8(json);
        bytes += measured.bytes();
        document = () -> JsonUtils.getMapFromJson(json);
        batch[i] = JsonData.of(measured.jsonValue(), mapper);
      }
      if (SearchRepository.buildBulkRelationshipDocumentUpdate(table, Entity.TABLE, document)
          != null) {
        throw new AssertionError("Table unexpectedly produced a relationship update");
      }
    }
    return bytes;
  }
}
