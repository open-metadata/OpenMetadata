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
import static org.openmetadata.it.catalog.csv.GlossaryCsvTestSupport.createTable;
import static org.openmetadata.it.catalog.csv.GlossaryCsvTestSupport.createTerm;
import static org.openmetadata.it.catalog.csv.GlossaryCsvTestSupport.get;
import static org.openmetadata.it.catalog.csv.GlossaryCsvTestSupport.id;
import static org.openmetadata.it.catalog.csv.GlossaryCsvTestSupport.importCsv;
import static org.openmetadata.it.catalog.csv.GlossaryCsvTestSupport.label;
import static org.openmetadata.it.catalog.csv.GlossaryCsvTestSupport.patch;
import static org.openmetadata.it.catalog.csv.GlossaryCsvTestSupport.post;
import static org.openmetadata.it.catalog.csv.GlossaryCsvTestSupport.send;
import static org.openmetadata.it.util.SearchDocs.awaitDocAsserted;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.util.CustomPropertyTestSupport;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SqlQueryCounter;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.exception.CatalogExceptionMessage;

/** What a glossary CSV that moves a term does to the other rows of the file and to its assets. */
@ExtendWith(TestNamespaceExtension.class)
class GlossaryCsvMoveIT {
  private static final int ROWS_IN_A_BATCH = 100;
  private static final String HEADER =
      "parent,name*,displayName,description,synonyms,relatedTerms,references,tags,reviewers,owner,"
          + "glossaryStatus,color,iconURL,domains,extension\n";

  private String suffix;
  private String glossary;
  private String scope;
  private String property;

  @BeforeEach
  void createGlossary(final TestNamespace ns) throws IOException {
    suffix = ns.shortPrefix().toLowerCase().replaceAll("[^a-z0-9]", "");
    glossary = "moves" + suffix;
    scope = "/v1/glossaries/name/" + glossary;
    createDomainWithProduct("home");
    post(
        "/v1/glossaries",
        "{'name':'%s','displayName':'g','description':'d','domains':['%s']}",
        glossary,
        "home" + suffix);
    createTerm(glossary, "", "oldParent");
    createTerm(glossary, "", "newParent");
  }

  @AfterEach
  void removeCustomProperty() {
    if (property != null) {
      CustomPropertyTestSupport.removeProperty(SdkClients.adminClient(), "glossaryTerm", property);
    }
  }

  @Test
  void childRowMayStillNameTheOldPathOfAMovedParent() throws IOException {
    createTermUnder("oldParent", "term");
    final String child = createTermUnder("oldParent.term", "child");
    final String table = id(createTable(suffix, label(fqn("oldParent.term"), "Glossary")));

    importFile(row("newParent", "term") + batchOfNewTerms() + row("oldParent.term", "child"));

    assertEquals(fqn("newParent.term.child"), fqnOf(child));
    final JsonNode tagged = get("/v1/tables/" + table + "?fields=tags,columns");
    assertEquals(fqn("newParent.term"), tagged.at("/tags/0/tagFQN").asText());
    assertEquals(fqn("newParent.term"), tagged.at("/columns/0/tags/0/tagFQN").asText());
    // The Assets tab of a term reads search.
    awaitDocAsserted(
        "table_search_index",
        UUID.fromString(table),
        doc -> {
          assertEquals(fqn("newParent.term"), doc.at("/tags/0/tagFQN").asText());
          assertEquals(fqn("newParent.term"), doc.at("/columns/0/tags/0/tagFQN").asText());
        });
  }

  @Test
  void childRowMayNameTheOldPathWhenTwoOfItsAncestorsMoved() throws IOException {
    createTermUnder("oldParent", "term");
    final String child = createTermUnder("oldParent.term", "child");

    importFile(
        row("newParent", "oldParent")
            + row("", "term")
            + batchOfNewTerms()
            + row("oldParent.term", "child"));

    assertEquals(fqn("term.child"), fqnOf(child));
  }

  @Test
  void rowMayNameTheOldPathOfATermWhoseOldParentMovedAgain() throws IOException {
    createTermUnder("oldParent", "term");
    final String child = createTermUnder("oldParent.term", "child");
    final String leaf = id(createTerm(glossary, "", "leaf"));

    importFile(
        row("newParent", "term")
            + batchOfNewTerms()
            + row("oldParent", "child")
            + row("", "term")
            + batchOfNewTerms()
            + row("oldParent.term.child", "leaf"));

    assertEquals(fqn("oldParent.child"), fqnOf(child));
    assertEquals(fqn("oldParent.child.leaf"), fqnOf(leaf));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "SELECT fromId, fromEntity, json FROM entity_relationship WHERE toId = :toId",
        "SELECT json FROM glossary_term_entity WHERE fqnHash LIKE :glossaryHash"
      })
  void rowsOfStoredTermsDoNotEachRunTheQuery(final String query) throws IOException {
    final String rows = rowsUnder("newParent");
    importFile(rows);

    try (SqlQueryCounter queries = SqlQueryCounter.forRequests(query)) {
      importCsv(scope, HEADER + rows, true);
      assertTrue(queries.count() < ROWS_IN_A_BATCH, "queries: " + queries.count());
    }
  }

  @Test
  void lastRowOfARepeatedTermWins() throws IOException {
    final String term = createTermUnder("oldParent", "term");

    importFile(row("oldParent", "term") + row("newParent", "term"));

    assertEquals(fqn("newParent.term"), fqnOf(term));
  }

  @Test
  void emptiedCellsAreClearedOnEveryRow() throws IOException {
    property = "moves" + suffix;
    CustomPropertyTestSupport.registerStringProperty(
        SdkClients.adminClient(), "glossaryTerm", property);
    post("/v1/classifications", "{'name':'labels%s','description':'d'}", suffix);
    post("/v1/tags", "{'name':'label','description':'d','classification':'labels%s'}", suffix);
    final List<String> terms =
        List.of(createTermUnder("oldParent", "moved"), createTermUnder("oldParent", "stays"));
    for (final String term : terms) {
      final String path = "/v1/glossaryTerms/" + term;
      patch(path, "tags", "[%s]", label("labels" + suffix + ".label", "Classification"));
      patch(path, "style", "{'color':'#fff000','iconURL':'http://i'}");
      patch(path, "extension", "{'%s':'value'}", property);
    }

    importFile(row("newParent", "moved") + row("oldParent", "stays"));

    assertEquals(fqn("newParent.moved"), fqnOf(terms.get(0)));
    for (final String term : terms) {
      final JsonNode stored = get("/v1/glossaryTerms/" + term + "?fields=tags,extension");
      assertTrue(stored.path("tags").isEmpty(), stored.toString());
      assertTrue(stored.path("style").isMissingNode(), stored.toString());
      assertTrue(stored.path("extension").isMissingNode(), stored.toString());
    }
  }

  @Test
  void moveThatIsNotPossibleFailsOnlyItsOwnRow() throws IOException {
    final String term = createTermUnder("oldParent", "term");
    final String top = id(createTerm(glossary, "", "top"));
    createTermUnder("top", "below");

    final JsonNode result =
        importCsv(scope, HEADER + row("newParent", "term") + row("top.below", "top"), false);

    assertEquals("partialSuccess", result.path("status").asText(), result.toString());
    assertEquals(1, result.path("numberOfRowsFailed").asInt(), result.toString());
    assertEquals(fqn("newParent.term"), fqnOf(term));
    assertEquals(fqn("top"), fqnOf(top));
  }

  // Only the write refuses to move a system term, after the rows before it are stored.
  @Test
  void moveThatTheWriteRefusesFailsOnlyItsOwnRow() throws IOException {
    final String before = createTermUnder("oldParent", "before");
    final String child = createTermUnder("oldParent.before", "child");
    final String system =
        id(
            post(
                "/v1/glossaryTerms",
                "{'name':'system','description':'d','glossary':'%s','provider':'system'}",
                glossary));
    final String after = createTermUnder("oldParent", "after");
    final String table = id(createTable(suffix, label(fqn("oldParent.after"), "Glossary")));
    final String stays = createTermUnder("oldParent", "stays");
    patch("/v1/glossaryTerms/" + stays, "style", "{'color':'#fff000'}");

    final JsonNode result =
        importRows(
            row("newParent", "before")
                + row("oldParent.before", "child").replace(",d,", ",edited,")
                + row("oldParent.before", "added")
                + row("newParent", "system")
                + row("newParent", "after")
                + row("oldParent", "stays"));

    assertEquals(1, result.path("numberOfRowsFailed").asInt(), result.toString());
    assertTrue(
        result
            .path("importResultsCsv")
            .asText()
            .contains(
                CatalogExceptionMessage.systemEntityRenameNotAllowed("system", "glossaryTerm")),
        result.toString());
    assertEquals(fqn("system"), fqnOf(system));
    assertEquals(fqn("newParent.before"), fqnOf(before));
    assertEquals(fqn("newParent.before.child"), fqnOf(child));
    assertEquals("edited", get("/v1/glossaryTerms/" + child).path("description").asText());
    get("/v1/glossaryTerms/name/" + fqn("newParent.before.added"));
    assertEquals(fqn("newParent.after"), fqnOf(after));
    assertEquals(
        fqn("newParent.after"),
        get("/v1/tables/" + table + "?fields=tags").at("/tags/0/tagFQN").asText());
    assertTrue(get("/v1/glossaryTerms/" + stays).path("style").isMissingNode());
  }

  @Test
  void rejectedMoveDoesNotRedirectTheRowsOfItsChildren() throws IOException {
    createTermUnder("oldParent", "term");
    final String child = createTermUnder("oldParent.term", "child");
    final String rejected = fqn("newParent") + ",term,,d,,,,,,user:nobody" + suffix + ",,,,,\n";

    final JsonNode result =
        importCsv(
            scope,
            HEADER
                + rejected
                + row("newParent", "oldParent")
                + batchOfNewTerms()
                + row("oldParent.term", "child"),
            false);

    assertEquals(1, result.path("numberOfRowsFailed").asInt(), result.toString());
    assertEquals(fqn("newParent.oldParent.term.child"), fqnOf(child));
  }

  @ParameterizedTest
  @ValueSource(strings = {"oldParent", "newParent"})
  void importRestoresADeletedTerm(final String parent) throws IOException {
    final String term = createTermUnder("oldParent", "term");
    send(HttpMethod.DELETE, "/v1/glossaryTerms/" + term, null);

    importFile(row(parent, "term"));

    final JsonNode restored = get("/v1/glossaryTerms/" + term);
    assertEquals(fqn(parent + ".term"), restored.path("fullyQualifiedName").asText());
    assertEquals(false, restored.path("deleted").asBoolean());
  }

  @ParameterizedTest
  @ValueSource(strings = {"oldParent", "addedParent"})
  void dataProductOfAnInheritedDomainIsKept(final String parent) throws IOException {
    final String term = createTermUnder("oldParent", "term");
    patch("/v1/glossaryTerms/" + term, "dataProducts", "[%s]", product("home"));

    importFile(row("", "addedParent") + row(parent, "term"));

    assertEquals(fqn(parent + ".term"), fqnOf(term));
    assertInheritsDomainWithProduct(term, "home");
  }

  @ParameterizedTest
  @ValueSource(strings = {"term", "term.middle"})
  void childThatDropsItsDomainInheritsTheOneItsMovedAncestorGets(final String parent)
      throws IOException {
    createDomainWithProduct("away");
    final String newParent = id(get("/v1/glossaryTerms/name/" + fqn("newParent")));
    patch("/v1/glossaryTerms/" + newParent, "domains", "[%s]", domain("away"));
    createTermUnder("oldParent", "term");
    createTermUnder("oldParent.term", "middle");
    final String child = createTermUnder("oldParent." + parent, "child");
    patch("/v1/glossaryTerms/" + child, "domains", "[%s]", domain("away"));
    patch("/v1/glossaryTerms/" + child, "dataProducts", "[%s]", product("away"));

    importFile(row("newParent", "term") + row("oldParent." + parent, "child"));

    assertEquals(fqn("newParent." + parent + ".child"), fqnOf(child));
    assertInheritsDomainWithProduct(child, "away");
  }

  private void assertInheritsDomainWithProduct(final String term, final String domain)
      throws IOException {
    final JsonNode stored = get("/v1/glossaryTerms/" + term + "?fields=domains,dataProducts");
    assertEquals(domain + suffix, stored.at("/domains/0/name").asText(), stored.toString());
    assertTrue(stored.at("/domains/0/inherited").asBoolean(), stored.toString());
    assertEquals("product" + domain + suffix, stored.at("/dataProducts/0/name").asText());
  }

  private void importFile(final String rows) throws IOException {
    for (final boolean isDryRun : List.of(true, false)) {
      final JsonNode result = importCsv(scope, HEADER + rows, isDryRun);
      assertEquals("success", result.path("status").asText(), result.toString());
    }
  }

  private JsonNode importRows(final String rows) throws IOException {
    return importCsv(scope, HEADER + rows, false);
  }

  private String row(final String parent, final String name) {
    return (parent.isEmpty() ? "" : fqn(parent)) + "," + name + ",,d,,,,,,,Approved,,,,\n";
  }

  private String batchOfNewTerms() {
    return rowsUnder("");
  }

  private String rowsUnder(final String parent) {
    return IntStream.range(0, ROWS_IN_A_BATCH)
        .mapToObj(i -> row(parent, "filler" + i))
        .collect(Collectors.joining());
  }

  private String fqn(final String path) {
    return glossary + "." + path;
  }

  private static String fqnOf(final String term) throws IOException {
    return get("/v1/glossaryTerms/" + term).path("fullyQualifiedName").asText();
  }

  private String createTermUnder(final String parent, final String name) throws IOException {
    return id(createTerm(glossary, "'parent':'" + fqn(parent) + "',", name));
  }

  private void createDomainWithProduct(final String name) throws IOException {
    post("/v1/domains", "{'name':'%s','description':'d','domainType':'Aggregate'}", name + suffix);
    post(
        "/v1/dataProducts",
        "{'name':'product%s','description':'d','domains':['%s']}",
        name + suffix,
        name + suffix);
  }

  private String domain(final String name) throws IOException {
    return "{'id':'%s','type':'domain'}".formatted(id(get("/v1/domains/name/" + name + suffix)));
  }

  private String product(final String name) throws IOException {
    return "{'id':'%s','type':'dataProduct'}"
        .formatted(id(get("/v1/dataProducts/name/product" + name + suffix)));
  }
}
