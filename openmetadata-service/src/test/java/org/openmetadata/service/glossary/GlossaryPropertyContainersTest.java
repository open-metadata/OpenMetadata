package org.openmetadata.service.glossary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.glossary;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.property;
import static org.openmetadata.service.glossary.GlossaryTermPropertyTestFixtures.term;

import jakarta.json.Json;
import jakarta.json.JsonPatch;
import java.io.StringReader;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.GlossaryTermProperty;
import org.openmetadata.schema.type.GlossaryTermPropertyDatatype;
import org.openmetadata.schema.utils.JsonUtils;

/** Two editors who both read a term or glossary with no properties save in turn. */
class GlossaryPropertyContainersTest {
  private static final GlossaryTermProperty OWNER_TEAM =
      property("ownerTeam", GlossaryTermPropertyDatatype.STRING);
  private static final GlossaryTermProperty RETENTION =
      property("retentionDays", GlossaryTermPropertyDatatype.INTEGER);

  @Test
  void definitionsAddedFromTwoStaleEmptyTermsBothSurvive() {
    GlossaryTerm stored = term("Data.Customer", null, null);
    stored = saveTerm(stored, appendDefinition(OWNER_TEAM));
    stored = saveTerm(stored, appendDefinition(RETENTION));

    assertEquals(
        List.of("ownerTeam", "retentionDays"),
        stored.getPropertyDefinitions().stream().map(GlossaryTermProperty::getName).toList());
  }

  @Test
  void valuesSetFromTwoStaleTermsWithoutValuesBothSurvive() {
    GlossaryTerm stored = term("Data.Customer", List.of(OWNER_TEAM, RETENTION), null);
    stored = saveTerm(stored, addValue("ownerTeam", "\"Finance\""));
    stored = saveTerm(stored, addValue("retentionDays", "\"365\""));

    assertEquals(
        Map.of("ownerTeam", List.of("Finance"), "retentionDays", List.of("365")),
        stored.getPropertyValues());
  }

  @Test
  void definitionsAddedFromTwoStaleEmptyGlossariesBothSurvive() {
    Glossary stored = glossary("Data", null);
    stored = saveGlossary(stored, appendDefinition(OWNER_TEAM));
    stored = saveGlossary(stored, appendDefinition(RETENTION));

    assertEquals(
        List.of("ownerTeam", "retentionDays"),
        stored.getPropertyDefinitions().stream().map(GlossaryTermProperty::getName).toList());
  }

  @Test
  void aPatchThatWritesNoPropertyIsAppliedAsSent() {
    final JsonPatch description =
        patch("[{\"op\": \"replace\", \"path\": \"/description\", \"value\": \"x\"}]");

    assertSame(
        description, GlossaryPropertyContainers.forTerm(term("Data.A", null, null), description));
  }

  @Test
  void anExistingContainerIsNotReplaced() {
    final GlossaryTerm stored =
        term("Data.Customer", List.of(OWNER_TEAM), Map.of("ownerTeam", List.of("Finance")));
    final JsonPatch append = appendDefinition(RETENTION);

    assertSame(append, GlossaryPropertyContainers.forTerm(stored, append));
  }

  private static GlossaryTerm saveTerm(final GlossaryTerm stored, final JsonPatch sent) {
    return JsonUtils.applyPatch(
        stored, GlossaryPropertyContainers.forTerm(stored, sent), GlossaryTerm.class);
  }

  private static Glossary saveGlossary(final Glossary stored, final JsonPatch sent) {
    return JsonUtils.applyPatch(
        stored, GlossaryPropertyContainers.forGlossary(stored, sent), Glossary.class);
  }

  private static JsonPatch appendDefinition(final GlossaryTermProperty definition) {
    return patch(
        "[{\"op\": \"add\", \"path\": \"/propertyDefinitions/-\", \"value\": %s}]"
            .formatted(JsonUtils.pojoToJson(definition)));
  }

  private static JsonPatch addValue(final String name, final String valueJson) {
    return patch(
        "[{\"op\": \"add\", \"path\": \"/propertyValues/%s\", \"value\": [%s]}]"
            .formatted(name, valueJson));
  }

  private static JsonPatch patch(final String json) {
    return Json.createPatch(Json.createReader(new StringReader(json)).readArray());
  }
}
