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

package org.openmetadata.service.migration.utils.v220;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.utils.JsonUtils;

class PersonalDateRecognizerMigrationTest {
  private static final String SHIPPED_SPACY_CONTEXT =
      """
      ["city","county","region","province","state_name","stateName","state",
       "street_address","street","address","birthday","birth_date","date","datetime"]
      """;

  @Test
  void replacesTheDateImplementationAndSpaCyDateEntityInPlace() {
    final ObjectNode stored = tag();
    final ObjectNode expected = stored.deepCopy();
    final ObjectNode date = entry(expected, 0);
    date.put("displayName", "Personal Date Recognizer");
    date.put("description", "Recognize actual dates with personal-date context.");
    config(expected, 0).put("name", "PersonalDateRecognizer");
    config(expected, 1).set("supportedEntities", JsonUtils.readTree("[\"NRP\",\"LOCATION\"]"));

    assertTrue(PersonalDateRecognizerMigration.updateRecognizers(stored));
    assertEquals(expected, stored);
    assertFalse(PersonalDateRecognizerMigration.updateRecognizers(stored));
  }

  @Test
  void updatesEachDefaultIndependentlyAndPreservesCurrentSettings() {
    final ObjectNode stored = tag();
    entry(stored, 0).put("enabled", false).put("confidenceThreshold", 0.9);
    entry(stored, 0).put("displayName", "Our dates").put("description", "Our description");
    stored.put("disabled", true).put("autoClassificationEnabled", false);
    config(stored, 1).set("supportedEntities", JsonUtils.readTree("[\"DATE_TIME\"]"));
    final ObjectNode expected = stored.deepCopy();
    config(expected, 0).put("name", "PersonalDateRecognizer");

    assertTrue(PersonalDateRecognizerMigration.updateRecognizers(stored));
    assertEquals(expected, stored);

    final ObjectNode customDate = tag();
    config(customDate, 0).set("context", JsonUtils.readTree("[\"appointment\"]"));
    final ObjectNode expectedSpaCy = customDate.deepCopy();
    config(expectedSpaCy, 1).set("supportedEntities", JsonUtils.readTree("[\"NRP\",\"LOCATION\"]"));
    assertTrue(PersonalDateRecognizerMigration.updateRecognizers(customDate));
    assertEquals(expectedSpaCy, customDate);
  }

  @Test
  void correctsTheStockDateRuleSavedWithAnEmptyEntityList() {
    final ObjectNode stored = tag();
    config(stored, 0).put("supportedLanguage", "en").putArray("context");
    config(stored, 0).putArray("supportedEntities");
    entry(stored, 0).put("confidenceThreshold", 0.9);
    final ObjectNode expected = stored.deepCopy();
    entry(expected, 0).put("displayName", "Personal Date Recognizer");
    entry(expected, 0).put("description", "Recognize actual dates with personal-date context.");
    config(expected, 0).put("name", "PersonalDateRecognizer");

    assertTrue(PersonalDateRecognizerMigration.updateDateRecognizerWithEmptyEntities(stored));
    assertEquals(expected, stored);
    assertFalse(PersonalDateRecognizerMigration.updateDateRecognizerWithEmptyEntities(stored));
  }

  @Test
  void correctionSkipsAbsentNonemptyAndMalformedEntityLists() {
    assertCorrectionLeavesTagUnchanged(tag());
    for (final String entities : List.of("[\"DATE_TIME\"]", "null", "{}", "\"\"", "false", "0")) {
      final ObjectNode stored = tag();
      config(stored, 0).set("supportedEntities", JsonUtils.readTree(entities));
      assertCorrectionLeavesTagUnchanged(stored);
    }
  }

  @Test
  void correctionSkipsCustomizedDateRulesEvenWithEmptyEntities() {
    for (final String change :
        List.of(
            "\"context\":[\"dob\"]",
            "\"supportedLanguage\":\"de\"",
            "\"customSetting\":true",
            "\"type\":\"custom\"",
            "\"name\":\"OtherDateRecognizer\"")) {
      final ObjectNode stored = tag();
      config(stored, 0).putArray("supportedEntities");
      config(stored, 0).setAll((ObjectNode) JsonUtils.readTree("{" + change + "}"));
      assertCorrectionLeavesTagUnchanged(stored);
    }
  }

  @Test
  void acceptsBothReleasedSpaCyContextsAndMaterializedDefaults() {
    for (final String context : List.of("[]", SHIPPED_SPACY_CONTEXT)) {
      final ObjectNode stored = tag();
      config(stored, 0).put("supportedLanguage", "en").putArray("context");
      entry(stored, 0).remove("id");
      entry(stored, 1).putNull("id");
      config(stored, 1).put("supportedLanguage", "en");
      config(stored, 1).set("context", JsonUtils.readTree(context));
      final ObjectNode expected = stored.deepCopy();
      entry(expected, 0).put("displayName", "Personal Date Recognizer");
      entry(expected, 0).put("description", "Recognize actual dates with personal-date context.");
      config(expected, 0).put("name", "PersonalDateRecognizer");
      config(expected, 1).set("supportedEntities", JsonUtils.readTree("[\"NRP\",\"LOCATION\"]"));

      assertTrue(PersonalDateRecognizerMigration.updateRecognizers(stored));
      assertEquals(expected, stored);
    }
  }

  @Test
  void preservesCustomSpaCyContextLanguageAndFieldsWithTheStockEntityList() {
    for (final String change :
        List.of(
            "\"context\":[\"city\"]", "\"supportedLanguage\":\"de\"", "\"customSetting\":true")) {
      final ObjectNode stored = tag();
      config(stored, 1).setAll((ObjectNode) JsonUtils.readTree("{" + change + "}"));
      final ObjectNode expected = stored.deepCopy();
      entry(expected, 0).put("displayName", "Personal Date Recognizer");
      entry(expected, 0).put("description", "Recognize actual dates with personal-date context.");
      config(expected, 0).put("name", "PersonalDateRecognizer");

      assertTrue(PersonalDateRecognizerMigration.updateRecognizers(stored));
      assertEquals(expected, stored);
    }
  }

  @Test
  void leavesCustomDetectionPoliciesAndUnownedRulesAlone() {
    for (final String change :
        List.of(
            "\"context\":[\"dob\"]",
            "\"supportedLanguage\":\"de\"",
            "\"supportedEntities\":[\"DATE_TIME\"]",
            "\"type\":\"custom\"",
            "\"name\":\"OtherDateRecognizer\"")) {
      final ObjectNode stored = tag();
      config(stored, 0).setAll((ObjectNode) JsonUtils.readTree("{" + change + "}"));
      config(stored, 1).set("supportedEntities", JsonUtils.readTree("[\"DATE_TIME\"]"));
      assertUnchanged(stored);
    }
    for (final int slot : List.of(0, 1)) {
      final ObjectNode stored = tag();
      entry(stored, slot).remove("isSystemDefault");
      ((ArrayNode) stored.path("recognizers")).remove(1 - slot);
      assertUnchanged(stored);
    }
  }

  @Test
  void leavesMissingMalformedAndDuplicateSlotsAlone() {
    for (final String recognizers : List.of("null", "{}", "[]", "[null,42,{}]")) {
      final ObjectNode stored = tag();
      stored.set("recognizers", JsonUtils.readTree(recognizers));
      assertUnchanged(stored);
    }
    for (final int slot : List.of(0, 1)) {
      final ObjectNode stored = tag();
      final ArrayNode entries = (ArrayNode) stored.path("recognizers");
      entries.remove(1 - slot);
      entries.add(entries.get(0).deepCopy());
      assertUnchanged(stored);
    }
    final ObjectNode deleted = tag();
    deleted.put("deleted", true);
    assertUnchanged(deleted);
  }

  private static void assertCorrectionLeavesTagUnchanged(final ObjectNode stored) {
    final ObjectNode before = stored.deepCopy();
    assertFalse(PersonalDateRecognizerMigration.updateDateRecognizerWithEmptyEntities(stored));
    assertEquals(before, stored);
  }

  private static void assertUnchanged(final ObjectNode stored) {
    final ObjectNode before = stored.deepCopy();
    assertFalse(PersonalDateRecognizerMigration.updateRecognizers(stored));
    assertEquals(before, stored);
  }

  private static ObjectNode entry(final ObjectNode tag, final int index) {
    return (ObjectNode) tag.path("recognizers").get(index);
  }

  private static ObjectNode config(final ObjectNode tag, final int index) {
    return (ObjectNode) entry(tag, index).path("recognizerConfig");
  }

  private static ObjectNode tag() {
    return (ObjectNode)
        JsonUtils.readTree(
            """
            {"fullyQualifiedName":"PII.NonSensitive","disabled":false,
             "autoClassificationEnabled":true,"version":1.2,"updatedAt":1234,
             "recognizers":[
               {"id":"date-id","name":"DateRecognizer","displayName":"Date Recognizer",
                "description":"Recognize date using regex.","enabled":true,"isSystemDefault":true,
                "confidenceThreshold":0.6,"target":"content",
                "exceptionList":[{"entityLink":"table.column","reason":"keep feedback"}],
                "recognizerConfig":{"type":"predefined","name":"DateRecognizer"}},
               {"id":"spacy-id","name":"SpacyRecognizer","isSystemDefault":true,
                "recognizerConfig":{"type":"predefined","name":"SpacyRecognizer",
                  "supportedEntities":["DATE_TIME","NRP","LOCATION"]}},
               {"name":"custom","recognizerConfig":{"type":"custom","name":"custom"}}
             ]}
            """);
  }
}
