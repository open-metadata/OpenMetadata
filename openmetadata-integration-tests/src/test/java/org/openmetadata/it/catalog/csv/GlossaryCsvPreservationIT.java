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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.util.CustomPropertyTestSupport;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * Editing one cell of an exported glossary CSV and importing it back changes that cell and nothing
 * else: not another field of the term, its child, its glossary, or the tags on a table that uses it.
 *
 * <p>The fields come from the JSON schemas, so a new one fails the test until the fixture sets it or
 * a {@code NOT_SET} list says why it cannot.
 */
@ExtendWith(TestNamespaceExtension.class)
class GlossaryCsvPreservationIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String BEFORE = "description before the import";
  private static final String AFTER = "description after the import";

  private static final int ROWS_IN_A_BATCH = 100;

  /** Fields every write changes, and links built from the request. */
  private static final Set<String> WRITE_METADATA =
      Set.of(
          "version",
          "updatedAt",
          "updatedBy",
          "impersonatedBy",
          "changeDescription",
          "incrementalChangeDescription",
          "href",
          "appliedAt",
          "appliedBy");

  // Terms have no data contracts, and disabled is for system terms. Reviewers would send the edit
  // to an approval task.
  private static final Set<String> TERM_NOT_SET = Set.of("dataContract", "disabled", "reviewers");
  private static final Set<String> GLOSSARY_NOT_SET =
      Set.of("dataContract", "disabled", "reviewers");

  enum Edit {
    NOTHING("description", BEFORE, false),
    DESCRIPTION("description", AFTER, false),
    DESCRIPTION_FROM_THE_TERM_PAGE("description", AFTER, true),
    PARENT("parent", "newParent", false),
    NAME_CAPITALISATION("name", "Term", false);

    private final String column;
    private final String value;
    private final boolean isFromTermPage;

    Edit(final String column, final String value, final boolean isFromTermPage) {
      this.column = column;
      this.value = value;
      this.isFromTermPage = isFromTermPage;
    }
  }

  private record Fixture(
      String glossary,
      String glossaryId,
      String oldParentId,
      String newParentId,
      String termId,
      String childId,
      String tableId) {}

  private final Map<String, String> customProperties = new ConcurrentHashMap<>();

  @AfterEach
  void removeCustomProperties() {
    customProperties.forEach(
        (type, property) ->
            CustomPropertyTestSupport.removeProperty(SdkClients.adminClient(), type, property));
  }

  @ParameterizedTest
  @EnumSource(Edit.class)
  void importChangesOnlyTheEditedCell(final Edit edit, final TestNamespace ns) throws IOException {
    final Fixture fixture = createFixture(ns);
    final JsonNode before = read(fixture);
    assertEquals(
        new TreeSet<>(TERM_NOT_SET), fieldsNotSet("entity/data/glossaryTerm.json", before, "term"));
    assertEquals(
        new TreeSet<>(GLOSSARY_NOT_SET),
        fieldsNotSet("entity/data/glossary.json", before, "glossary"));
    final String scope =
        edit.isFromTermPage
            ? "/v1/glossaryTerms/name/" + fixture.glossary() + ".oldParent"
            : "/v1/glossaries/name/" + fixture.glossary();

    final String csv = editTermRow(send(HttpMethod.GET, scope + "/export", null), edit, fixture);
    final JsonNode result =
        MAPPER.readTree(send(HttpMethod.PUT, scope + "/import?dryRun=false", csv));

    assertEquals("success", result.path("status").asText(), result.toString());
    final Set<String> changed = new TreeSet<>();
    collectChanges("", expected(before, edit, fixture), comparable(read(fixture)), changed);
    assertEquals(Set.of(), changed, "fields that are not as expected");
  }

  /** The rows between the two put them in different write batches. */
  @Test
  void childRowMayStillNameTheOldPathOfAMovedParent(final TestNamespace ns) throws IOException {
    final Fixture fixture = createFixture(ns);
    final String glossary = fixture.glossary();
    final String scope = "/v1/glossaries/name/" + glossary;
    final StringWriter file = new StringWriter();
    try (CSVParser parser =
            CSVParser.parse(
                new StringReader(send(HttpMethod.GET, scope + "/export", null)),
                CSVFormat.DEFAULT);
        CSVPrinter printer = new CSVPrinter(file, CSVFormat.DEFAULT)) {
      final List<CSVRecord> rows = parser.getRecords();
      final List<String> term = new ArrayList<>(findRow(rows, "term").toList());
      term.set(0, glossary + ".newParent");
      printer.printRecord(rows.get(0));
      printer.printRecord(term);
      for (int i = 0; i < ROWS_IN_A_BATCH; i++) {
        final List<String> filler = new ArrayList<>(Collections.nCopies(term.size(), ""));
        filler.set(1, "filler" + i);
        filler.set(3, "d");
        printer.printRecord(filler);
      }
      printer.printRecord(findRow(rows, "child"));
    }

    final JsonNode result =
        MAPPER.readTree(send(HttpMethod.PUT, scope + "/import?dryRun=false", file.toString()));

    assertEquals("success", result.path("status").asText(), result.toString());
    final JsonNode state = read(fixture);
    final String newFqn = glossary + ".newParent.term";
    assertEquals(newFqn, state.at("/term/fullyQualifiedName").asText());
    assertEquals(newFqn + ".child", state.at("/child/fullyQualifiedName").asText());
    assertEquals(newFqn, state.at("/child/parent/fullyQualifiedName").asText());
    assertEquals(newFqn, state.at("/table/tags/0/tagFQN").asText());
    assertEquals(newFqn, state.at("/table/columns/0/tags/0/tagFQN").asText());
  }

  @Test
  void moveThatIsNotPossibleFailsOnlyItsOwnRow(final TestNamespace ns) throws IOException {
    final Fixture fixture = createFixture(ns);
    final String glossary = fixture.glossary();
    post("/v1/glossaryTerms", "{'name':'top','description':'d','glossary':'%s'}", glossary);
    post(
        "/v1/glossaryTerms",
        "{'name':'below','description':'d','glossary':'%s','parent':'%s.top'}",
        glossary,
        glossary);
    final String scope = "/v1/glossaries/name/" + glossary;
    final String file =
        editTermRow(send(HttpMethod.GET, scope + "/export", null), Edit.PARENT, fixture)
            + glossary
            + ".top.below,top,,d,,,,,,,Approved,,,,,\n";

    final JsonNode result =
        MAPPER.readTree(send(HttpMethod.PUT, scope + "/import?dryRun=false", file));

    assertEquals("partialSuccess", result.path("status").asText(), result.toString());
    assertEquals(1, result.path("numberOfRowsFailed").asInt(), result.toString());
    final JsonNode state = read(fixture);
    final String newFqn = glossary + ".newParent.term";
    assertEquals(newFqn, state.at("/term/fullyQualifiedName").asText());
    assertEquals(newFqn, state.at("/table/tags/0/tagFQN").asText());
    assertEquals(
        glossary + ".top",
        get("/v1/glossaryTerms/name/" + glossary + ".top").path("fullyQualifiedName").asText());
  }

  @Test
  void importRestoresADeletedTerm(final TestNamespace ns) throws IOException {
    final Fixture fixture = createFixture(ns);
    final String scope = "/v1/glossaries/name/" + fixture.glossary();
    final String csv =
        editTermRow(send(HttpMethod.GET, scope + "/export", null), Edit.DESCRIPTION, fixture);
    send(HttpMethod.DELETE, "/v1/glossaryTerms/" + fixture.termId() + "?recursive=true", null);

    final JsonNode result =
        MAPPER.readTree(send(HttpMethod.PUT, scope + "/import?dryRun=false", csv));

    assertEquals("success", result.path("status").asText(), result.toString());
    final JsonNode term = get("/v1/glossaryTerms/" + fixture.termId());
    assertEquals(AFTER, term.path("description").asText());
    assertEquals(false, term.path("deleted").asBoolean());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", ".addedParent"})
  void dataProductOfAnInheritedDomainIsKept(final String newParent, final TestNamespace ns)
      throws IOException {
    final Fixture fixture = createFixture(ns);
    final String glossary = fixture.glossary();
    final String suffix = glossary.substring("glossary".length());
    final String term =
        post("/v1/glossaryTerms", "{'name':'heir','description':'d','glossary':'%s'}", glossary)
            .path("id")
            .asText();
    final String product = get("/v1/dataProducts/name/product" + suffix).path("id").asText();
    patch(
        "/v1/glossaryTerms/" + term, "dataProducts", "[{'id':'%s','type':'dataProduct'}]", product);
    final String scope = "/v1/glossaries/name/" + glossary;
    final String header = send(HttpMethod.GET, scope + "/export", null).lines().findFirst().get();
    final String file =
        header
            + "\n,addedParent,,d,,,,,,,Approved,,,,,\n"
            + (newParent.isEmpty() ? "" : glossary + newParent)
            + ",heir,,d,,,,,,,Approved,,,,,\n";

    for (final boolean isDryRun : List.of(true, false)) {
      final JsonNode result =
          MAPPER.readTree(send(HttpMethod.PUT, scope + "/import?dryRun=" + isDryRun, file));
      assertEquals("success", result.path("status").asText(), result.toString());
    }

    final JsonNode stored = get("/v1/glossaryTerms/" + term + "?fields=domains,dataProducts");
    assertEquals(glossary + newParent + ".heir", stored.path("fullyQualifiedName").asText());
    assertEquals(product, stored.at("/dataProducts/0/id").asText());
    assertTrue(stored.at("/domains/0/inherited").asBoolean(), stored.toString());
  }

  private static CSVRecord findRow(final List<CSVRecord> rows, final String name) {
    return rows.stream()
        .filter(row -> row.get(1).equals(name))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no row for " + name + " in " + rows));
  }

  private static JsonNode read(final Fixture fixture) throws IOException {
    final ObjectNode state = MAPPER.createObjectNode();
    state.set("term", get("/v1/glossaryTerms/" + fixture.termId() + "?fields=*"));
    state.set("child", get("/v1/glossaryTerms/" + fixture.childId() + "?fields=*"));
    state.set("glossary", get("/v1/glossaries/" + fixture.glossaryId() + "?fields=*"));
    state.set("table", get("/v1/tables/" + fixture.tableId() + "?fields=tags,columns"));
    return state;
  }

  private static Set<String> fieldsNotSet(
      final String schemaPath, final JsonNode state, final String entity) throws IOException {
    final JsonNode schema =
        MAPPER.readTree(
            GlossaryCsvPreservationIT.class
                .getClassLoader()
                .getResource("json/schema/" + schemaPath));
    final Set<String> unset = new TreeSet<>();
    schema
        .path("properties")
        .fieldNames()
        .forEachRemaining(
            field -> {
              final JsonNode value = state.path(entity).path(field);
              final boolean isSet =
                  value.isContainerNode() ? !value.isEmpty() : !value.isMissingNode();
              if (!isSet && !WRITE_METADATA.contains(field)) {
                unset.add(field);
              }
            });
    return unset;
  }

  /** Keeps the header and the term's row, so the child is always a term the file does not list. */
  private static String editTermRow(final String csv, final Edit edit, final Fixture fixture)
      throws IOException {
    final StringWriter edited = new StringWriter();
    try (CSVParser parser = CSVParser.parse(new StringReader(csv), CSVFormat.DEFAULT);
        CSVPrinter printer = new CSVPrinter(edited, CSVFormat.DEFAULT)) {
      final List<CSVRecord> rows = parser.getRecords();
      final List<String> header = rows.get(0).toList();
      final List<String> columns = header.stream().map(name -> name.replace("*", "")).toList();
      final CSVRecord term = findRow(rows, "term");
      final List<String> cells = new ArrayList<>(term.toList());
      final String value = edit == Edit.PARENT ? fixture.glossary() + "." + edit.value : edit.value;
      cells.set(columns.indexOf(edit.column), value);
      printer.printRecord(header);
      printer.printRecord(cells);
    }
    return edited.toString();
  }

  /** The state before the import with only the edit applied, wherever its value is repeated. */
  private static JsonNode expected(final JsonNode before, final Edit edit, final Fixture fixture)
      throws IOException {
    final String oldParent = fixture.glossary() + ".oldParent";
    final ObjectNode state = before.deepCopy();
    String json = state.toString();
    if (edit == Edit.PARENT) {
      final String newParent = fixture.glossary() + "." + edit.value;
      final String parent =
          state
              .path("term")
              .path("parent")
              .toString()
              .replace(fixture.oldParentId(), fixture.newParentId())
              .replace("oldParent", "newParent");
      ((ObjectNode) state.path("term")).set("parent", MAPPER.readTree(parent));
      json = state.toString().replace(oldParent + ".term", newParent + ".term");
    } else if (edit == Edit.NAME_CAPITALISATION) {
      json =
          json.replace(oldParent + ".term", oldParent + ".Term")
              .replace("\"name\":\"term\"", "\"name\":\"Term\"");
    } else {
      json = json.replace(BEFORE, edit.value);
    }
    return comparable(MAPPER.readTree(json));
  }

  private static JsonNode comparable(final JsonNode node) {
    final JsonNode result;
    if (node.isObject()) {
      final ObjectNode copy = MAPPER.createObjectNode();
      final boolean isRelation = node.has("relationType");
      node.fields()
          .forEachRemaining(
              field -> {
                final boolean isRewritten =
                    WRITE_METADATA.contains(field.getKey())
                        || (isRelation && Set.of("id", "createdAt").contains(field.getKey()));
                if (!isRewritten) {
                  copy.set(field.getKey(), comparable(field.getValue()));
                }
              });
      result = copy;
    } else if (node.isArray()) {
      final List<JsonNode> items = new ArrayList<>();
      node.forEach(item -> items.add(comparable(item)));
      items.sort(Comparator.comparing(JsonNode::toString));
      result = MAPPER.createArrayNode().addAll(items);
    } else {
      result = node;
    }
    return result;
  }

  private static void collectChanges(
      final String path, final JsonNode before, final JsonNode after, final Set<String> changed) {
    if (path.chars().filter(character -> character == '.').count() < 1
        && before.isObject()
        && after.isObject()) {
      final Set<String> names = new TreeSet<>();
      before.fieldNames().forEachRemaining(names::add);
      after.fieldNames().forEachRemaining(names::add);
      for (final String name : names) {
        final String child = path.isEmpty() ? name : path + "." + name;
        collectChanges(child, before.path(name), after.path(name), changed);
      }
    } else if (!before.equals(after)) {
      changed.add(path);
    }
  }

  private Fixture createFixture(final TestNamespace ns) throws IOException {
    final String suffix = ns.shortPrefix().toLowerCase().replaceAll("[^a-z0-9]", "");
    final String glossary = "glossary" + suffix;
    final JsonNode owner =
        post("/v1/users", "{'name':'owner%s','email':'owner%s@test.com'}", suffix, suffix);
    final JsonNode domain =
        post(
            "/v1/domains",
            "{'name':'domain%s','description':'d','domainType':'Aggregate'}",
            suffix);
    final JsonNode product =
        post(
            "/v1/dataProducts",
            "{'name':'product%s','description':'d','domains':['domain%s']}",
            suffix,
            suffix);
    post("/v1/classifications", "{'name':'labels%s','description':'d'}", suffix);
    post("/v1/tags", "{'name':'label','description':'d','classification':'labels%s'}", suffix);
    final JsonNode created =
        post(
            "/v1/glossaries",
            """
            {'name':'%s','displayName':'g','description':'d','mutuallyExclusive':true,
             'propertyDefinitions':[{'name':'shared','datatype':'string'}]}""",
            glossary);
    createTerm(glossary, "", "related");
    final JsonNode oldParent = createTerm(glossary, "", "oldParent");
    final JsonNode newParent = createTerm(glossary, "", "newParent");
    final JsonNode term =
        post(
            "/v1/glossaryTerms",
            """
            {'name':'term','description':'%s','glossary':'%s','parent':'%s.oldParent',
             'synonyms':['a','b'],'references':[{'name':'r','endpoint':'http://r'}],
             'relatedTerms':['%s.related'],
             'propertyDefinitions':[{'name':'own','datatype':'string'}],
             'propertyValues':{'own':['value'],'shared':['value']},'style':{'color':'#fff000','iconURL':'http://i'},
             'mutuallyExclusive':true,'iri':'http://iri/%s',
             'conceptMappings':[{'mappingType':'EXACT_MATCH','conceptIri':'http://c'}]}""",
            BEFORE,
            glossary,
            glossary,
            glossary,
            suffix);
    final JsonNode child =
        createTerm(glossary, "'parent':'" + glossary + ".oldParent.term',", "child");
    for (final String path :
        List.of("/v1/glossaries/" + id(created), "/v1/glossaryTerms/" + id(term))) {
      final String type = path.startsWith("/v1/glossaries") ? "glossary" : "glossaryTerm";
      final String property = "property" + suffix;
      CustomPropertyTestSupport.registerStringProperty(SdkClients.adminClient(), type, property);
      customProperties.put(type, property);
      patch(path, "displayName", "'Display name'");
      patch(path, "owners", "[{'id':'%s','type':'user'}]", id(owner));
      patch(path, "domains", "[{'id':'%s','type':'domain'}]", id(domain));
      patch(path, "dataProducts", "[{'id':'%s','type':'dataProduct'}]", id(product));
      patch(path, "extension", "{'%s':'value'}", property);
      patch(path, "tags", "[%s]", label("labels" + suffix + ".label", "Classification"));
      send(HttpMethod.PUT, path + "/vote", json("{'updatedVoteType':'votedUp'}"));
    }
    patch(
        "/v1/glossaries/" + id(created),
        "namespaces",
        "[{'prefix':'p','namespace':'http://namespace'}]");
    final JsonNode table = createTable(suffix, label(glossary + ".oldParent.term", "Glossary"));
    return new Fixture(
        glossary, id(created), id(oldParent), id(newParent), id(term), id(child), id(table));
  }

  private static JsonNode createTerm(final String glossary, final String parent, final String name)
      throws IOException {
    return post(
        "/v1/glossaryTerms",
        "{'name':'%s',%s'description':'d','glossary':'%s'}",
        name,
        parent,
        glossary);
  }

  private static JsonNode createTable(final String suffix, final String label) throws IOException {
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

  private static String label(final String tagFqn, final String source) {
    return json(
        "{'tagFQN':'%s','source':'%s','labelType':'Manual','state':'Confirmed'}", tagFqn, source);
  }

  private static String id(final JsonNode entity) {
    return entity.path("id").asText();
  }

  /** Single quotes stand for double quotes, so the payloads above stay readable. */
  private static String json(final String template, final Object... values) {
    return template.formatted(values).replace('\'', '"');
  }

  private static JsonNode get(final String path) throws IOException {
    return MAPPER.readTree(send(HttpMethod.GET, path, null));
  }

  private static JsonNode post(final String path, final String template, final Object... values)
      throws IOException {
    return MAPPER.readTree(send(HttpMethod.POST, path, json(template, values)));
  }

  private static void patch(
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

  private static String send(final HttpMethod method, final String path, final Object body) {
    return SdkClients.adminClient().getHttpClient().executeForString(method, path, body);
  }
}
