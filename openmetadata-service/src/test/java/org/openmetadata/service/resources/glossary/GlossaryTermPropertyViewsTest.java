package org.openmetadata.service.resources.glossary;

import static org.junit.jupiter.api.Assertions.assertEquals;

import jakarta.json.Json;
import jakarta.json.JsonPatch;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.utils.JsonUtils;

class GlossaryTermPropertyViewsTest {
  private static final UUID HIDDEN = UUID.randomUUID();
  private static final UUID SHOWN = UUID.randomUUID();
  private static final UUID OTHER = UUID.randomUUID();

  private static GlossaryTerm stored(final String key, final UUID... ids) {
    final List<String> values = new ArrayList<>();
    for (final UUID id : ids) {
      values.add(id.toString());
    }
    return new GlossaryTerm()
        .withId(UUID.randomUUID())
        .withName("t")
        .withPropertyValues(new LinkedHashMap<>(Map.of(key, values)));
  }

  private static JsonPatch patch(final String json) {
    return Json.createPatch(Json.createReader(new StringReader(json)).readArray());
  }

  private static Map<String, List<String>> patched(
      final GlossaryTerm stored, final JsonPatch patch, final Set<String> singleValued) {
    final JsonPatch kept =
        GlossaryTermPropertyViews.keepHidden(stored, patch, Set.of(HIDDEN), singleValued);
    return JsonUtils.applyPatch(stored, kept, GlossaryTerm.class).getPropertyValues();
  }

  @Test
  void aWholeDocumentReplaceKeepsTheHiddenIds() {
    final GlossaryTerm stored = stored("steward", HIDDEN, SHOWN);
    final String document =
        "{\"id\":\"%s\",\"name\":\"t\",\"propertyValues\":{\"steward\":[\"%s\"]}}"
            .formatted(stored.getId(), SHOWN);

    final Map<String, List<String>> values =
        patched(
            stored,
            patch("[{\"op\":\"replace\",\"path\":\"\",\"value\":" + document + "}]"),
            Set.of());

    assertEquals(Set.of(HIDDEN.toString(), SHOWN.toString()), Set.copyOf(values.get("steward")));
  }

  @Test
  void aSingleValuedValueTheCallerSetsReplacesTheHiddenOne() {
    final GlossaryTerm stored = stored("owner", HIDDEN);

    final Map<String, List<String>> values =
        patched(
            stored,
            patch(
                "[{\"op\":\"add\",\"path\":\"/propertyValues/owner\",\"value\":[\""
                    + OTHER
                    + "\"]}]"),
            Set.of("owner"));

    assertEquals(List.of(OTHER.toString()), values.get("owner"));
  }

  @Test
  void aSingleValuedPropertyTheCallerLeavesEmptyKeepsTheHiddenOne() {
    final GlossaryTerm stored = stored("owner", HIDDEN);

    final Map<String, List<String>> values =
        patched(
            stored,
            patch("[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"d\"}]"),
            Set.of("owner"));

    assertEquals(List.of(HIDDEN.toString()), values.get("owner"));
  }

  @Test
  void aMultiValuedListKeepsTheHiddenIdNextToTheNewOne() {
    final GlossaryTerm stored = stored("steward", HIDDEN);

    final Map<String, List<String>> values =
        patched(
            stored,
            patch(
                "[{\"op\":\"add\",\"path\":\"/propertyValues/steward\",\"value\":[\""
                    + OTHER
                    + "\"]}]"),
            Set.of());

    assertEquals(Set.of(HIDDEN.toString(), OTHER.toString()), Set.copyOf(values.get("steward")));
  }

  @Test
  void aPutOfASingleValuedPropertyReplacesTheHiddenId() {
    final GlossaryTerm sent = stored("owner", OTHER);

    GlossaryTermPropertyViews.addBackHidden(
        sent,
        stored("owner", HIDDEN),
        Map.of("owner", List.of(HIDDEN.toString())),
        Set.of("owner"));

    assertEquals(List.of(OTHER.toString()), sent.getPropertyValues().get("owner"));
  }

  @Test
  void aPutThatReturnsWhatTheCallerWasShownRestoresTheStoredOrder() {
    final GlossaryTerm stored = stored("steward", HIDDEN, SHOWN);
    final GlossaryTerm sent = stored("steward", SHOWN);

    GlossaryTermPropertyViews.addBackHidden(
        sent, stored, Map.of("steward", List.of(HIDDEN.toString())), Set.of());

    assertEquals(
        List.of(HIDDEN.toString(), SHOWN.toString()), sent.getPropertyValues().get("steward"));
  }
}
