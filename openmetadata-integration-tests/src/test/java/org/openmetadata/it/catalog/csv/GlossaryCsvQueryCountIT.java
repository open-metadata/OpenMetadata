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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.catalog.csv.GlossaryCsvTestSupport.createTerm;
import static org.openmetadata.it.catalog.csv.GlossaryCsvTestSupport.importCsv;
import static org.openmetadata.it.catalog.csv.GlossaryCsvTestSupport.post;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.util.SqlQueryCounter;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;

/**
 * How many queries the rows of a glossary CSV run.
 *
 * <p>Serial because the count depends on every approval workflow on the server: while one gates
 * glossary terms, the server reads the stored term of each row to decide whether the workflow holds
 * it, whichever glossary the workflow is meant for. Other tests deploy such workflows.
 */
@Tag(TestLane.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class GlossaryCsvQueryCountIT {
  private static final int ROWS_IN_A_BATCH = 100;
  private static final int ROWS_TO_COUNT = 20;
  private static final String READ_OF_ONE_TERMS_RELATIONS =
      "SELECT fromId, fromEntity, json FROM entity_relationship WHERE toId = :toId";
  private static final String HEADER =
      "parent,name*,displayName,description,synonyms,relatedTerms,references,tags,reviewers,owner,"
          + "glossaryStatus,color,iconURL,domains,extension\n";

  private String glossary;
  private String scope;

  @BeforeEach
  void createGlossary(final TestNamespace ns) throws IOException {
    final String suffix = ns.shortPrefix().toLowerCase().replaceAll("[^a-z0-9]", "");
    glossary = "counts" + suffix;
    scope = "/v1/glossaries/name/" + glossary;
    post("/v1/domains", "{'name':'home%s','description':'d','domainType':'Aggregate'}", suffix);
    post(
        "/v1/glossaries",
        "{'name':'%s','displayName':'g','description':'d','domains':['home%s']}",
        glossary,
        suffix);
    createTerm(glossary, "", "oldParent");
    createTerm(glossary, "", "newParent");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        READ_OF_ONE_TERMS_RELATIONS,
        "SELECT json FROM glossary_term_entity WHERE fqnHash LIKE :glossaryHash"
      })
  void rowsOfStoredTermsDoNotEachRunTheQuery(final String query) throws IOException {
    final String rows = rowsUnder("newParent", "term", ROWS_TO_COUNT);
    importFile(rows);

    try (SqlQueryCounter queries = SqlQueryCounter.forRequests(query)) {
      importCsv(scope, HEADER + rows, true);
      assertTrue(queries.count() < ROWS_TO_COUNT, "queries: " + queries.count());
    }
  }

  @Test
  void rowsNamingTheOldPathReadNoMoreThanRowsNamingTheNewOne() throws IOException {
    final int byNewPath = relationReadsOfAMove("first", "newParent");
    final int byOldPath = relationReadsOfAMove("second", "oldParent");

    assertTrue(
        byOldPath - byNewPath < ROWS_TO_COUNT / 2, "old: " + byOldPath + " new: " + byNewPath);
  }

  private int relationReadsOfAMove(final String term, final String parentInRowsOfChildren)
      throws IOException {
    createTerm(glossary, "'parent':'" + glossary + ".oldParent',", term);
    importFile(rowsUnder("oldParent." + term, term, ROWS_TO_COUNT));
    try (SqlQueryCounter queries = SqlQueryCounter.forRequests(READ_OF_ONE_TERMS_RELATIONS)) {
      // Data products are read ahead for a fixed number of rows, whether or not they are stored.
      final String rows =
          row("newParent", term)
              + rowsUnder("missing", "refused", ROWS_IN_A_BATCH)
              + rowsUnder(parentInRowsOfChildren + "." + term, term, ROWS_TO_COUNT);
      importCsv(scope, HEADER + rows, false);
      return queries.count();
    }
  }

  private void importFile(final String rows) throws IOException {
    final JsonNode result = importCsv(scope, HEADER + rows, false);
    assertEquals("success", result.path("status").asText(), result.toString());
  }

  private String row(final String parent, final String name) {
    return glossary + "." + parent + "," + name + ",,d,,,,,,,Approved,,,,\n";
  }

  private String rowsUnder(final String parent, final String name, final int count) {
    return IntStream.range(0, count)
        .mapToObj(i -> row(parent, name + i))
        .collect(Collectors.joining());
  }
}
