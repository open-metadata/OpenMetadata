package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.json.Json;
import jakarta.json.JsonException;
import jakarta.json.JsonObject;
import jakarta.json.JsonPatch;
import java.io.StringReader;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.PredefinedRecognizer;
import org.openmetadata.schema.utils.JsonUtils;

class TagPersonalDateUpgradeTest {
  @Test
  void convertsBothReleasedPairsWithoutChangingFeedbackOrRawFields() {
    for (String variant : List.of("B", "C")) {
      ObjectNode tag = tag(variant);
      ObjectNode before = tag.deepCopy();
      TagPersonalDateUpgrade.Result result = TagPersonalDateUpgrade.apply(tag);
      assertEquals("converted", result.reason());
      ObjectNode expected = before.deepCopy();
      ObjectNode date = (ObjectNode) expected.path("recognizers").get(0);
      date.put("name", "PersonalDateRecognizer");
      date.put("displayName", "Personal Date Recognizer");
      date.put("description", "Recognize actual dates with personal-date context.");
      ((ObjectNode) date.path("recognizerConfig")).put("name", "PersonalDateRecognizer");
      ((ArrayNode)
              expected
                  .path("recognizers")
                  .get(1)
                  .path("recognizerConfig")
                  .path("supportedEntities"))
          .remove(0);
      assertEquals(expected, result.tag());
      assertEquals(before, tag, "The locked snapshot must remain the CAS predicate");
      assertEquals("already_current", TagPersonalDateUpgrade.apply(result.tag()).reason());
    }
  }

  @Test
  void preservesAbsentAndNullIdsFromHistoricalMigrationMaterialization() {
    ObjectNode tag = tag("B");
    ((ObjectNode) tag.path("recognizers").get(0)).remove("id");
    ((ObjectNode) tag.path("recognizers").get(1)).putNull("id");
    ObjectNode converted = TagPersonalDateUpgrade.apply(tag).tag();
    assertFalse(converted.path("recognizers").get(0).has("id"));
    assertTrue(converted.path("recognizers").get(1).path("id").isNull());
  }

  @Test
  void preservesEveryEditedPolicyPresentationOwnershipAndAmbiguousState() {
    for (String change :
        List.of(
            "\"confidenceThreshold\":0.9",
            "\"enabled\":false",
            "\"isSystemDefault\":false",
            "\"displayName\":\"My dates\"",
            "\"description\":\"Custom\"",
            "\"target\":\"column_name\"")) {
      ObjectNode tag = tag("C");
      ObjectNode patch = (ObjectNode) JsonUtils.readTree("{" + change + "}");
      ((ObjectNode) tag.path("recognizers").get(0)).setAll(patch);
      assertUnchanged(tag);
    }
    for (String change :
        List.of(
            "\"context\":[\"dob\"]",
            "\"supportedLanguage\":\"de\"",
            "\"supportedEntities\":[\"DATE_TIME\"]")) {
      ObjectNode tag = tag("B");
      ((ObjectNode) tag.path("recognizers").get(0).path("recognizerConfig"))
          .setAll((ObjectNode) JsonUtils.readTree("{" + change + "}"));
      assertUnchanged(tag);
    }
    ObjectNode markerless = tag("B");
    ((ObjectNode) markerless.path("recognizers").get(0)).remove("isSystemDefault");
    assertUnchanged(markerless);
    for (int slot : List.of(0, 1)) {
      ObjectNode missing = tag("C");
      ((ArrayNode) missing.path("recognizers")).remove(slot);
      assertUnchanged(missing);
    }
    ObjectNode empty = tag("C");
    empty.set("recognizers", JsonUtils.readTree("[]"));
    assertUnchanged(empty);
    ObjectNode duplicate = tag("C");
    ((ArrayNode) duplicate.path("recognizers"))
        .add(duplicate.path("recognizers").get(0).deepCopy());
    assertUnchanged(duplicate);
    ObjectNode renamed = tag("C");
    ((ObjectNode) renamed.path("recognizers").get(0)).put("name", "My dates");
    assertUnchanged(renamed);
  }

  @Test
  void acceptsOnlyDocumentedSchemaDefaultsAndPreservesRuntimeMetadata() {
    ObjectNode tag = tag("B");
    for (JsonNode entry : tag.path("recognizers")) {
      ObjectNode config = (ObjectNode) entry.path("recognizerConfig");
      config.put("supportedLanguage", "en");
      config.putArray("context");
      ObjectNode recognizer = (ObjectNode) entry;
      recognizer.remove(List.of("enabled", "confidenceThreshold", "target"));
      recognizer.put("version", 0.1);
      recognizer.put("updatedBy", "admin");
      recognizer.put("updatedAt", 12345);
    }
    assertEquals("converted", TagPersonalDateUpgrade.apply(tag).reason());
    ((ObjectNode) tag.path("recognizers").get(0)).put("unknownPolicy", true);
    assertUnchanged(tag);
  }

  @Test
  void typedGeneratedEnumRetainsGenericDateAndAcceptsPersonalDate() {
    for (String name : List.of("DateRecognizer", "PersonalDateRecognizer")) {
      PredefinedRecognizer config =
          JsonUtils.readValue(
              "{\"type\":\"predefined\",\"name\":\"" + name + "\"}", PredefinedRecognizer.class);
      assertEquals(name, config.getName().value());
    }
  }

  @Test
  void customizedSpacyAndNewNameCollisionsPreserveBothEntries() {
    for (String property : List.of("context", "supportedLanguage", "supportedEntities")) {
      ObjectNode tag = tag("C");
      ObjectNode config = (ObjectNode) tag.path("recognizers").get(1).path("recognizerConfig");
      config.set(
          property,
          JsonUtils.readTree("supportedLanguage".equals(property) ? "\"de\"" : "[\"custom\"]"));
      assertUnchanged(tag);
    }
    ObjectNode collision = tag("B");
    ObjectNode personal = collision.path("recognizers").get(0).deepCopy();
    personal.put("name", "PersonalDateRecognizer");
    ((ArrayNode) collision.path("recognizers")).add(personal);
    assertUnchanged(collision);
    ObjectNode duplicateSpacy = tag("C");
    ((ArrayNode) duplicateSpacy.path("recognizers"))
        .add(duplicateSpacy.path("recognizers").get(1).deepCopy());
    assertUnchanged(duplicateSpacy);
  }

  @Test
  void detectsOldServerPollutionAndNeverAutomaticallyRepairsIt() {
    ObjectNode old = tag("C");
    ObjectNode upgraded = TagPersonalDateUpgrade.apply(old).tag();
    ((ArrayNode) upgraded.path("recognizers")).add(old.path("recognizers").get(0));
    assertEquals(
        "mixed_version_default_collision", TagPersonalDateUpgrade.apply(upgraded).reason());
    assertUnchanged(upgraded);
  }

  @Test
  void guardedRunbookPatchPreservesCurrentFeedbackAuditsAndTagFlags() {
    for (String variant : List.of("B", "C")) {
      ObjectNode before = tag(variant);
      ObjectNode current = TagPersonalDateUpgrade.apply(before).tag();
      ObjectNode date = (ObjectNode) current.path("recognizers").get(0);
      ((ArrayNode) date.path("exceptionList"))
          .add(
              JsonUtils.readTree(
                  "{\"entityLink\":\"<#E::table::new.feedback>\",\"reason\":\"after upgrade\"}"));
      date.put("updatedAt", 99999);
      date.put("updatedBy", "feedback-author");
      current.put("disabled", true);
      JsonObject snapshot = jsonObject(current);
      JsonPatch inverse =
          Json.createPatchBuilder()
              .test("", snapshot)
              .replace("/recognizers/0/name", "DateRecognizer")
              .replace("/recognizers/0/displayName", "Date Recognizer")
              .replace("/recognizers/0/description", "Recognize date using regex.")
              .replace("/recognizers/0/recognizerConfig/name", "DateRecognizer")
              .replace(
                  "/recognizers/1/recognizerConfig/supportedEntities",
                  Json.createArrayBuilder().add("DATE_TIME").add("NRP").add("LOCATION").build())
              .build();
      ObjectNode restored = (ObjectNode) JsonUtils.readTree(inverse.apply(snapshot).toString());
      assertEquals(
          current.path("recognizers").get(0).path("exceptionList"),
          restored.path("recognizers").get(0).path("exceptionList"));
      assertEquals(
          current.path("recognizers").get(0).path("updatedAt"),
          restored.path("recognizers").get(0).path("updatedAt"));
      assertEquals(
          current.path("recognizers").get(0).path("updatedBy"),
          restored.path("recognizers").get(0).path("updatedBy"));
      assertEquals(current.path("disabled"), restored.path("disabled"));
      assertEquals(before.path("recognizers").get(1), restored.path("recognizers").get(1));
      ObjectNode edited = current.deepCopy();
      ((ObjectNode) edited.path("recognizers").get(0)).put("confidenceThreshold", 0.9);
      assertThrows(JsonException.class, () -> inverse.apply(jsonObject(edited)));
      ObjectNode deleted = current.deepCopy();
      ((ArrayNode) deleted.path("recognizers")).remove(0);
      assertThrows(JsonException.class, () -> inverse.apply(jsonObject(deleted)));
    }
  }

  private JsonObject jsonObject(ObjectNode node) {
    return Json.createReader(new StringReader(node.toString())).readObject();
  }

  private void assertUnchanged(ObjectNode tag) {
    TagPersonalDateUpgrade.Result result = TagPersonalDateUpgrade.apply(tag);
    assertFalse(result.changed());
    assertEquals(tag, result.tag());
  }

  private ObjectNode tag(String variant) {
    ObjectNode tag =
        (ObjectNode)
            JsonUtils.readTree(
                "{\"autoClassificationEnabled\":false,\"disabled\":true,\"opaque\":{\"preserve\":1}}");
    ArrayNode pair = TagPersonalDateUpgrade.historicalPair(variant);
    for (JsonNode entry : pair) {
      ObjectNode recognizer = (ObjectNode) entry;
      recognizer.put("id", UUID.randomUUID().toString());
      recognizer.set(
          "exceptionList",
          JsonUtils.readTree(
              "[{\"entityLink\":\"<#E::table::synthetic>\",\"reason\":\"feedback\",\"addedAt\":123,\"feedbackId\":\"12345678-1234-1234-1234-123456789abc\"}]"));
    }
    tag.set("recognizers", pair);
    assertTrue(pair.size() == 2);
    return tag;
  }
}
