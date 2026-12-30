package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.glossary;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.op;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.patch;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.storedJson;
import static org.openmetadata.it.tests.GlossaryTermPropertyFixtures.term;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.MoveGlossaryTermRequest;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * Glossaries and terms that never use properties behave and store as they did before properties
 * existed, and rows and files written before then still load and import.
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class GlossaryPropertiesBackwardCompatibilityIT {
  private static final List<String> PROPERTY_FIELDS =
      List.of("propertyDefinitions", "propertyValues", "effectiveProperties");
  private static final int COLUMNS = 16;
  private static final int PROPERTIES_COLUMN = 15;
  private static final int NAME_COLUMN = 1;
  private static final int DESCRIPTION_COLUMN = 3;

  private final OpenMetadataClient admin = SdkClients.adminClient();

  private String get(String path, String fields) {
    return admin
        .getHttpClient()
        .executeForString(
            HttpMethod.GET,
            path,
            null,
            RequestOptions.builder().queryParam("fields", fields).build());
  }

  private static void assertNoPropertyFields(String json) {
    JsonNode node = JsonUtils.readTree(json);
    for (String field : PROPERTY_FIELDS) {
      assertTrue(!node.has(field) || node.get(field).isNull(), field + " in " + json);
    }
  }

  @Test
  void aGlossaryAndATermThatNeverUsePropertiesReadWithoutAnyPropertyField(TestNamespace ns) {
    Glossary glossary = glossary(ns, "bcread", null);
    GlossaryTerm term = term(glossary, null, "Plain", null, null);
    String termFields = String.join(",", PROPERTY_FIELDS);

    assertNoPropertyFields(get("/v1/glossaries/" + glossary.getId(), "*"));
    assertNoPropertyFields(get("/v1/glossaries/" + glossary.getId(), "propertyDefinitions"));
    for (String fields : List.of("*", termFields)) {
      assertNoPropertyFields(get("/v1/glossaryTerms/" + term.getId(), fields));
      assertNoPropertyFields(get("/v1/glossaryTerms/name/" + term.getFullyQualifiedName(), fields));
    }
    assertNoPropertyFields(storedJson(term.getId()));
  }

  @Test
  void termsCreateUpdateRenameMoveDeleteAndRestoreAsBefore(TestNamespace ns) {
    Glossary glossary = glossary(ns, "bclife", null);
    GlossaryTerm parent = term(glossary, null, "Parent", null, null);
    GlossaryTerm child = term(glossary, null, "Child", null, null);

    patch(admin, child, op("replace", "/displayName", "\"Renamed child\""));
    patch(admin, child, op("replace", "/name", "\"Child2\""));
    String movedFqn = parent.getFullyQualifiedName() + ".Child2";
    admin
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/glossaryTerms/%s/moveAsync".formatted(child.getId()),
            new MoveGlossaryTermRequest().withParent(parent.getEntityReference()),
            RequestOptions.builder().build());
    Awaitility.await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () ->
                assertEquals(
                    movedFqn,
                    admin
                        .glossaryTerms()
                        .get(child.getId().toString(), "")
                        .getFullyQualifiedName()));
    admin.glossaryTerms().delete(child.getId().toString());
    admin.glossaryTerms().restore(child.getId().toString());

    GlossaryTerm restored = admin.glossaryTerms().get(child.getId().toString(), "");
    assertEquals("Child2", restored.getName());
    assertNoPropertyFields(storedJson(child.getId()));
  }

  @Test
  void anEditOfDescriptionAndTagsRecordsNoPropertyChangeInTheChangeOrTheVersions(TestNamespace ns) {
    Glossary glossary = glossary(ns, "bcver", null);
    GlossaryTerm term = term(glossary, null, "Versioned", null, null);

    GlossaryTerm edited =
        patch(admin, term, op("replace", "/description", "\"a new description\""));

    String changes = JsonUtils.pojoToJson(edited.getChangeDescription());
    PROPERTY_FIELDS.forEach(field -> assertFalse(changes.contains(field), changes));
    String versions =
        admin
            .getHttpClient()
            .executeForString(
                HttpMethod.GET, "/v1/glossaryTerms/" + term.getId() + "/versions", null);
    PROPERTY_FIELDS.forEach(field -> assertFalse(versions.contains(field), versions));
    assertEquals(2, JsonUtils.readTree(versions).get("versions").size());
  }

  @Test
  void anOldClientPutAndPatchThatOmitTheNewFieldsKeepNothingAndFailNothing(TestNamespace ns) {
    Glossary glossary = glossary(ns, "bcold", null);
    GlossaryTerm term = term(glossary, null, "Old", null, null);
    CreateGlossaryTerm oldPut =
        new CreateGlossaryTerm()
            .withName("Old")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("put from an old client");

    admin.getHttpClient().executeForString(HttpMethod.PUT, "/v1/glossaryTerms", oldPut);
    patch(admin, term, op("add", "/description", "\"patched from an old client\""));

    GlossaryTerm stored = admin.glossaryTerms().get(term.getId().toString(), "");
    assertEquals("patched from an old client", stored.getDescription());
    assertNull(stored.getPropertyDefinitions());
    assertNull(stored.getPropertyValues());
    assertNoPropertyFields(storedJson(term.getId()));
  }

  @Test
  void csvExportHasAnEmptyPropertiesColumnAndAFileWithoutTheColumnImports(TestNamespace ns)
      throws IOException {
    Glossary glossary = glossary(ns, "bccsv", null);
    GlossaryTerm term = term(glossary, null, "Csv", null, null);
    List<List<String>> rows = rowsOf(admin.glossaries().exportCsv(glossary.getName(), true));

    assertEquals(COLUMNS, rows.getFirst().size());
    assertEquals("properties", rows.getFirst().get(PROPERTIES_COLUMN));
    rows.stream().skip(1).forEach(row -> assertEquals("", row.get(PROPERTIES_COLUMN)));
    rows.forEach(row -> row.remove(PROPERTIES_COLUMN));
    rows.stream()
        .skip(1)
        .filter(row -> row.get(NAME_COLUMN).equals("Csv"))
        .forEach(row -> row.set(DESCRIPTION_COLUMN, "from an old file"));

    String result = admin.glossaries().importCsv(glossary.getName(), csvOf(rows), false, true);

    assertFalse(result.contains("failure"), result);
    assertEquals(
        "from an old file",
        admin.glossaryTerms().get(term.getId().toString(), "").getDescription());
  }

  @Test
  void aTermRowStoredBeforeTheUpgradeLoadsAndEdits(TestNamespace ns) {
    Glossary glossary = glossary(ns, "bcrow", null);
    UUID id = UUID.randomUUID();
    GlossaryTerm legacy =
        new GlossaryTerm()
            .withId(id)
            .withName("Legacy")
            .withFullyQualifiedName(glossary.getFullyQualifiedName() + ".Legacy")
            .withDescription("stored before properties existed")
            .withEntityStatus(EntityStatus.APPROVED)
            .withVersion(0.1)
            .withUpdatedAt(1L)
            .withUpdatedBy("admin");
    Entity.getCollectionDAO().glossaryTermDAO().insert(legacy, legacy.getFullyQualifiedName());
    Entity.getCollectionDAO()
        .relationshipDAO()
        .insert(
            glossary.getId(),
            id,
            Entity.GLOSSARY,
            Entity.GLOSSARY_TERM,
            Relationship.CONTAINS.ordinal());
    assertNoPropertyFields(storedJson(id));

    GlossaryTerm loaded =
        admin
            .glossaryTerms()
            .get(id.toString(), "propertyDefinitions,propertyValues,effectiveProperties");
    GlossaryTerm edited = patch(admin, loaded, op("replace", "/description", "\"edited after\""));

    assertNull(loaded.getPropertyDefinitions());
    assertNull(loaded.getPropertyValues());
    assertEquals("edited after", edited.getDescription());
    assertNotNull(edited.getChangeDescription());
    assertNoPropertyFields(storedJson(id));
  }

  private static List<List<String>> rowsOf(String csv) throws IOException {
    List<List<String>> rows = new ArrayList<>();
    CSVFormat.DEFAULT
        .parse(new StringReader(csv))
        .forEach(row -> rows.add(new ArrayList<>(row.toList())));
    return rows;
  }

  private static String csvOf(List<List<String>> rows) throws IOException {
    StringWriter writer = new StringWriter();
    try (CSVPrinter printer = new CSVPrinter(writer, CSVFormat.DEFAULT)) {
      for (List<String> row : rows) {
        printer.printRecord(row);
      }
    }
    return writer.toString();
  }
}
