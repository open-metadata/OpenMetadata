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

package org.openmetadata.it.catalog.csv;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.io.IOException;
import java.util.List;
import org.apache.commons.csv.CSVRecord;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.sdk.network.HttpMethod;

/** Requests the glossary CSV tests share. */
final class GlossaryCsvTestSupport {
  static final ObjectMapper MAPPER = new ObjectMapper();

  private GlossaryCsvTestSupport() {}

  static JsonNode importCsv(final String scope, final String csv, final boolean isDryRun)
      throws IOException {
    return MAPPER.readTree(send(HttpMethod.PUT, scope + "/import?dryRun=" + isDryRun, csv));
  }

  static CSVRecord findRow(final List<CSVRecord> rows, final String name) {
    return rows.stream()
        .filter(row -> row.get(1).equals(name))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no row for " + name + " in " + rows));
  }

  static JsonNode createTerm(final String glossary, final String parent, final String name)
      throws IOException {
    return post(
        "/v1/glossaryTerms",
        "{'name':'%s',%s'description':'d','glossary':'%s'}",
        name,
        parent,
        glossary);
  }

  static JsonNode createTable(final String suffix, final String label) throws IOException {
    post(
        "/v1/services/databaseServices",
        """
        {'name':'service%s','serviceType':'Mysql','connection':{'config':{'type':'Mysql',
         'username':'u','hostPort':'h:1','authType':{'password':'p'}}}}""",
        suffix);
    post("/v1/databases", "{'name':'db','service':'service%s'}", suffix);
    post("/v1/databaseSchemas", "{'name':'schema','database':'service%s.db'}", suffix);
    return post(
        "/v1/tables",
        """
        {'name':'table','databaseSchema':'service%s.db.schema','tags':[%s],
         'columns':[{'name':'c1','dataType':'INT','tags':[%s]}]}""",
        suffix,
        label,
        label);
  }

  static String label(final String tagFqn, final String source) {
    return json(
        "{'tagFQN':'%s','source':'%s','labelType':'Manual','state':'Confirmed'}", tagFqn, source);
  }

  static String id(final JsonNode entity) {
    return entity.path("id").asText();
  }

  /** Single quotes stand for double quotes, so the payloads above stay readable. */
  static String json(final String template, final Object... values) {
    return template.formatted(values).replace('\'', '"');
  }

  static JsonNode get(final String path) throws IOException {
    return MAPPER.readTree(send(HttpMethod.GET, path, null));
  }

  static JsonNode post(final String path, final String template, final Object... values)
      throws IOException {
    return MAPPER.readTree(send(HttpMethod.POST, path, json(template, values)));
  }

  static void patch(
      final String path, final String field, final String template, final Object... values)
      throws IOException {
    final ArrayNode operations = MAPPER.createArrayNode();
    operations
        .addObject()
        .put("op", "add")
        .put("path", "/" + field)
        .set("value", MAPPER.readTree(json(template, values)));
    send(HttpMethod.PATCH, path, operations);
  }

  static String send(final HttpMethod method, final String path, final Object body) {
    return SdkClients.adminClient().getHttpClient().executeForString(method, path, body);
  }
}
