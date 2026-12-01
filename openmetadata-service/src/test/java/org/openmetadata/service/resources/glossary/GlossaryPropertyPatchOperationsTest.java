package org.openmetadata.service.resources.glossary;

import static org.junit.jupiter.api.Assertions.assertEquals;

import jakarta.json.Json;
import jakarta.json.JsonPatch;
import java.io.StringReader;
import org.junit.jupiter.api.Test;

class GlossaryPropertyPatchOperationsTest {
  private static JsonPatch patch(final String json) {
    return Json.createPatch(Json.createReader(new StringReader(json)).readArray());
  }

  private static String kept(final String json) {
    return GlossaryPropertyPatchOperations.withoutDefinitionEdits(patch(json))
        .toJsonArray()
        .toString();
  }

  @Test
  void anEditOfADefinitionIsLeftToTheDefinitionDiff() {
    assertEquals(
        "[]",
        kept("[{\"op\":\"add\",\"path\":\"/propertyDefinitions/0\",\"value\":{\"name\":\"a\"}}]"));
  }

  @Test
  void aCopyOutOfADefinitionStillWritesItsPath() {
    final String copy =
        "[{\"op\":\"copy\",\"from\":\"/propertyDefinitions/0/name\",\"path\":\"/name\"}]";
    assertEquals(patch(copy).toJsonArray().toString(), kept(copy));
  }

  @Test
  void aMoveOutOfADefinitionStillWritesItsPath() {
    final String move =
        "[{\"op\":\"move\",\"from\":\"/propertyDefinitions/0/description\",\"path\":\"/description\"}]";
    assertEquals(patch(move).toJsonArray().toString(), kept(move));
  }

  @Test
  void aCopyIntoADefinitionNeedsNothingForItsSource() {
    assertEquals(
        "[]",
        kept(
            "[{\"op\":\"copy\",\"from\":\"/description\",\"path\":\"/propertyDefinitions/0/description\"}]"));
  }

  @Test
  void aMoveIntoADefinitionRemovesItsSource() {
    assertEquals(
        "[{\"op\":\"remove\",\"path\":\"/description\"}]",
        kept(
            "[{\"op\":\"move\",\"from\":\"/description\",\"path\":\"/propertyDefinitions/0/description\"}]"));
  }

  @Test
  void aMoveBetweenDefinitionsLeavesNothingOutside() {
    assertEquals(
        "[]",
        kept(
            "[{\"op\":\"move\",\"from\":\"/propertyDefinitions/0\",\"path\":\"/propertyDefinitions/1\"}]"));
  }

  @Test
  void aRootReplaceStays() {
    final String root = "[{\"op\":\"replace\",\"path\":\"\",\"value\":{}}]";
    assertEquals(patch(root).toJsonArray().toString(), kept(root));
  }
}
