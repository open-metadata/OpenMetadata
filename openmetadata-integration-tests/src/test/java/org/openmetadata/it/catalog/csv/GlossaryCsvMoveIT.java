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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.util.CustomPropertyTestSupport;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SqlQueryCounter;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.sdk.network.HttpMethod;

/** What a glossary CSV that moves a term does to the other rows of the file and to its assets. */
@ExtendWith(TestNamespaceExtension.class)
class GlossaryCsvMoveIT {
  private static final int ROWS_IN_A_BATCH = 100;
  private static final int ROWS_TO_COUNT = 20;
  private static final String READ_OF_ONE_TERMS_RELATIONS =
      "SELECT fromId, fromEntity, json FROM entity_relationship WHERE toId = :toId";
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

    importFile(row("newParent", "term") + rowsThatEndTheBatch() + row("oldParent.term", "child"));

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
            + rowsThatEndTheBatch()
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
            + rowsThatEndTheBatch()
            + row("oldParent", "child")
            + row("oldParent", "newParent")
            + rowsThatEndTheBatch()
            + row("oldParent.term.child", "leaf"));

    assertEquals(fqn("oldParent.child"), fqnOf(child));
    assertEquals(fqn("oldParent.child.leaf"), fqnOf(leaf));
  }

  @ParameterizedTest
  @ValueSource(strings = {"term", "term.child"})
  void relatedTermMayBeNamedByTheOldPath(final String target) throws IOException {
    createTermUnder("oldParent", "term");
    createTermUnder("oldParent.term", "child");
    final String user = id(createTerm(glossary, "", "user"));

    importFile(
        row("newParent", "term")
            + rowsThatEndTheBatch()
            + ",user,,d,,"
            + fqn("oldParent." + target)
            + ",,,,,Approved,,,,\n");

    final JsonNode related = get("/v1/glossaryTerms/" + user + "?fields=relatedTerms");
    assertEquals(
        fqn("newParent." + target),
        related.at("/relatedTerms/0/term/fullyQualifiedName").asText(),
        related.toString());
  }

  // Rows of one batch are one edit: the other term's row, which leaves the cell empty, does not
  // take the relation away.
  @ParameterizedTest
  @CsvSource({"true, false", "false, false", "true, true", "false, true"})
  void relatedTermNamedByAMovedRowIsKept(
      final boolean isMovedRowLast, final boolean isARowRefusedByTheWrite) throws IOException {
    final String moved = createTermUnder("oldParent", "term");
    createTerm(glossary, "", "other");
    final String movedRow = fqn("newParent") + ",term,,d,," + fqn("other") + ",,,,,Approved,,,,\n";
    final String otherRow = row("", "other");

    createSystemTerm();
    final String refusedRow = isARowRefusedByTheWrite ? row("newParent", "system") : "";

    final JsonNode result =
        importRows((isMovedRowLast ? otherRow + movedRow : movedRow + otherRow) + refusedRow);

    assertEquals(
        isARowRefusedByTheWrite ? 1 : 0,
        result.path("numberOfRowsFailed").asInt(),
        result.toString());
    final JsonNode stored = get("/v1/glossaryTerms/" + moved + "?fields=relatedTerms");
    assertEquals(
        fqn("other"),
        stored.at("/relatedTerms/0/term/fullyQualifiedName").asText(),
        stored.toString());
  }

  @ParameterizedTest
  @ValueSource(strings = {"term", "term.child"})
  void propertyMayNameATermByTheOldPath(final String target) throws IOException {
    patch(
        "/v1/glossaries/" + id(get(scope)),
        "propertyDefinitions",
        "[{'name':'uses','datatype':'entityReference','entityTypes':['glossaryTerm']}]");
    createTermUnder("oldParent", "term");
    createTermUnder("oldParent.term", "child");
    final String used = id(get("/v1/glossaryTerms/name/" + fqn("oldParent." + target)));
    final String user = id(createTerm(glossary, "", "user"));
    final String rows =
        withProperties(row("newParent", "term") + rowsThatEndTheBatch(), "")
            + withProperties(row("", "user"), "uses:glossaryTerm:" + fqn("oldParent." + target));

    final JsonNode result = importCsv(scope, withProperties(HEADER, "properties") + rows, false);

    assertEquals("success", result.path("status").asText(), result.toString());
    final JsonNode stored = get("/v1/glossaryTerms/" + user + "?fields=propertyValues");
    assertEquals(used, stored.at("/propertyValues/uses/0").asText(), stored.toString());
  }

  @Test
  void customPropertyMayNameATermByTheOldPath() throws IOException {
    property = "movesRef" + suffix;
    CustomPropertyTestSupport.registerProperty(
        SdkClients.adminClient(),
        "glossaryTerm",
        property,
        "entityReference",
        List.of("glossaryTerm"));
    final String used = createTermUnder("oldParent", "term");
    final String user = id(createTerm(glossary, "", "user"));

    importFile(
        row("newParent", "term")
            + rowsThatEndTheBatch()
            + ",user,,d,,,,,,,Approved,,,,"
            + property
            + ":glossaryTerm:"
            + fqn("oldParent.term")
            + "\n");

    final JsonNode stored = get("/v1/glossaryTerms/" + user + "?fields=extension");
    assertEquals(used, stored.at("/extension/" + property + "/id").asText(), stored.toString());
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
    createTermUnder("oldParent", term);
    importFile(rowsUnder("oldParent." + term, term, ROWS_TO_COUNT));
    try (SqlQueryCounter queries = SqlQueryCounter.forRequests(READ_OF_ONE_TERMS_RELATIONS)) {
      importRows(
          row("newParent", term)
              + batchOfRefusedRows()
              + rowsUnder(parentInRowsOfChildren + "." + term, term, ROWS_TO_COUNT));
      return queries.count();
    }
  }

  @Test
  void lastRowOfARepeatedTermWins() throws IOException {
    final String term = createTermUnder("oldParent", "term");

    importFile(row("newParent", "term") + row("newParent", "term").replace(",d,", ",last,"));

    assertEquals(fqn("newParent.term"), fqnOf(term));
    assertEquals("last", get("/v1/glossaryTerms/" + term).path("description").asText());
  }

  @ParameterizedTest
  @CsvSource({
    "oldParent, newParent, oldParent",
    "newParent, oldParent, oldParent",
    "newParent, otherParent, newParent"
  })
  void rowThatGivesATermASecondPathFails(
      final String firstParent, final String secondParent, final String kept) throws IOException {
    createTerm(glossary, "", "otherParent");
    final String term = createTermUnder("oldParent", "term");

    importFile(row(firstParent, "term") + row(secondParent, "term"), 1);

    assertEquals(fqn(kept + ".term"), fqnOf(term));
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
    final String system = createSystemTerm();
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
            .contains("System entity [system] of type glossaryTerm can not be renamed."),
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

  @ParameterizedTest
  @CsvSource({
    "first under first, false",
    "first under first.child, false",
    "first under first.child.leaf, false",
    "first under second; second under first, false",
    "first under second; second under first, true",
    "first under second.inner; second under first, false",
    "first under second; second under third; third under first, false",
    "first under second; second under third; third under first, true"
  })
  void rowThatWouldPutItsTermBelowItselfFails(final String moves, final boolean inOwnBatches)
      throws IOException {
    for (final String name : List.of("first", "second", "third")) {
      createTerm(glossary, "", name);
    }
    createTermUnder("first", "child");
    createTermUnder("first.child", "leaf");
    createTermUnder("second", "inner");
    final List<String[]> termAndParent =
        Arrays.stream(moves.split("; ")).map(move -> move.split(" under ")).toList();
    final String rows =
        termAndParent.stream()
            .map(move -> row(move[1], move[0]))
            .collect(Collectors.joining(inOwnBatches ? rowsThatEndTheBatch() : ""));
    final String refused = termAndParent.getLast()[0];
    final String term = id(get("/v1/glossaryTerms/name/" + fqn(refused)));

    for (final boolean isDryRun : List.of(true, false)) {
      final JsonNode result = importCsv(scope, HEADER + rows, isDryRun);
      final String details = result.path("importResultsCsv").asText();
      assertEquals(1, result.path("numberOfRowsFailed").asInt(), details);
      assertTrue(
          details.contains("cannot be its own parent") || details.contains("to its child"),
          details);
    }

    assertEquals(fqn(refused), fqnOf(term));
  }

  @ParameterizedTest
  @ValueSource(strings = {"second", "second.inner"})
  void termsCannotBePutUnderEachOther(final String newParentOfFirst) throws IOException {
    final String first = id(createTerm(glossary, "", "first"));
    final String second = id(createTerm(glossary, "", "second"));
    createTermUnder("second", "inner");
    final String below = createTermUnder("first", "below");
    patch("/v1/glossaryTerms/" + below, "dataProducts", "[%s]", product("home"));
    final String rows =
        row(newParentOfFirst, "first") + row("first", "second") + row("first", "below");

    for (final boolean isDryRun : List.of(true, false)) {
      final JsonNode result = importCsv(scope, HEADER + rows, isDryRun);
      assertEquals(1, result.path("numberOfRowsFailed").asInt(), result.toString());
      assertEquals(2, result.path("numberOfRowsPassed").asInt(), result.toString());
    }

    assertEquals(fqn("second"), fqnOf(second));
    assertEquals(fqn(newParentOfFirst + ".first"), fqnOf(first));
    assertEquals(fqn(newParentOfFirst + ".first.below"), fqnOf(below));
    assertInheritsDomainWithProduct(below, "home");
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
                + rowsThatEndTheBatch()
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

  // Data products are read ahead for the paths a batch names, and one by one for the other terms.
  @Test
  void dataProductsAreKeptHoweverARowNamesItsTerm() throws IOException {
    final String moved = createTermUnder("oldParent", "term");
    final Map<String, String> termsByNewPath =
        Map.of(
            "newParent.term", moved,
            "newParent.term.sameBatch", createTermUnder("oldParent.term", "sameBatch"),
            "newParent.term.laterBatch", createTermUnder("oldParent.term", "laterBatch"),
            "newParent.term.newPath", createTermUnder("oldParent.term", "newPath"),
            "newParent.term.deleted", createTermUnder("oldParent.term", "deleted"),
            "newParent.term.notInFile", createTermUnder("oldParent.term", "notInFile"),
            "oldParent.stays", createTermUnder("oldParent", "stays"));
    for (final String term : termsByNewPath.values()) {
      patch("/v1/glossaryTerms/" + term, "dataProducts", "[%s]", product("home"));
    }
    send(
        HttpMethod.DELETE,
        "/v1/glossaryTerms/" + termsByNewPath.get("newParent.term.deleted"),
        null);

    importFile(
        row("newParent", "term")
            + row("oldParent.term", "sameBatch")
            + row("oldParent", "stays")
            + batchOfRefusedRows()
            + row("oldParent.term", "laterBatch")
            + row("oldParent.term", "deleted")
            + row("newParent.term", "newPath"),
        ROWS_IN_A_BATCH);

    for (final Map.Entry<String, String> term : termsByNewPath.entrySet()) {
      assertEquals(fqn(term.getKey()), fqnOf(term.getValue()));
      assertInheritsDomainWithProduct(term.getValue(), "home");
    }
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
    importFile(rows, 0);
  }

  private void importFile(final String rows, final int refused) throws IOException {
    for (final boolean isDryRun : List.of(true, false)) {
      final JsonNode result = importCsv(scope, HEADER + rows, isDryRun);
      assertEquals(
          refused == 0 ? "success" : "partialSuccess",
          result.path("status").asText(),
          result.toString());
      assertEquals(refused, result.path("numberOfRowsFailed").asInt(), result.toString());
    }
  }

  private JsonNode importRows(final String rows) throws IOException {
    return importCsv(scope, HEADER + rows, false);
  }

  private String row(final String parent, final String name) {
    return (parent.isEmpty() ? "" : fqn(parent)) + "," + name + ",,d,,,,,,,Approved,,,,\n";
  }

  private static String withProperties(final String rows, final String cell) {
    return rows.replace("\n", "," + cell + "\n");
  }

  // A repeated term writes the rows before it, as the end of a batch does, without a hundred new
  // terms: each one is an event that holds up the approval tasks other tests wait for.
  private String rowsThatEndTheBatch() {
    return row("", "filler").repeat(2);
  }

  // Data products are read ahead for a fixed number of rows, whether or not they are stored.
  private String batchOfRefusedRows() {
    return rowsUnder("missing", "refused", ROWS_IN_A_BATCH);
  }

  private String rowsUnder(final String parent, final String name, final int count) {
    return IntStream.range(0, count)
        .mapToObj(i -> row(parent, name + i))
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

  private String createSystemTerm() throws IOException {
    return id(
        post(
            "/v1/glossaryTerms",
            "{'name':'system','description':'d','glossary':'%s','provider':'system'}",
            glossary));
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
