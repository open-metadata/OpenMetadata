package org.openmetadata.service.glossary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import jakarta.json.Json;
import jakarta.json.JsonException;
import jakarta.json.JsonPatch;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EffectiveGlossaryTermProperty;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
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
    return written(stored, patch, singleValued).getPropertyValues();
  }

  /** The patch the repository applies to the stored term for a caller who is not shown HIDDEN. */
  private static JsonPatch asShown(
      final GlossaryTerm stored, final JsonPatch patch, final Set<String> singleValued) {
    return GlossaryTermPropertyViews.patchOfShown(stored, patch, Set.of(HIDDEN), singleValued);
  }

  private static GlossaryTerm written(
      final GlossaryTerm stored, final JsonPatch patch, final Set<String> singleValued) {
    return JsonUtils.applyPatch(stored, asShown(stored, patch, singleValued), GlossaryTerm.class);
  }

  private static List<String> ids(final UUID... ids) {
    return Arrays.stream(ids).map(UUID::toString).toList();
  }

  /** A change of the values under {@code key} as the updater records it. */
  private static ChangeDescription valueChange(
      final String key, final List<String> before, final List<String> after) {
    return new ChangeDescription()
        .withFieldsUpdated(
            List.of(
                new FieldChange()
                    .withName("propertyValues." + key)
                    .withOldValue(JsonUtils.pojoToJson(before))
                    .withNewValue(JsonUtils.pojoToJson(after))));
  }

  private static JsonPatch unappliable() {
    return patch("[{\"op\":\"remove\",\"path\":\"/missing/child\"}]");
  }

  @Test
  void aPatchOfAnotherFieldWritesNoValues() {
    final GlossaryTerm stored = stored("steward", HIDDEN, SHOWN);
    final JsonPatch describe =
        patch("[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"d\"}]");

    assertEquals(
        Set.of("description"), JsonUtils.extractPatchedFields(asShown(stored, describe, Set.of())));
    assertEquals(ids(HIDDEN, SHOWN), patched(stored, describe, Set.of()).get("steward"));
  }

  @Test
  void anAppendLeavesTheHiddenIdWhereItIsStored() {
    final GlossaryTerm stored = stored("steward", HIDDEN, SHOWN);

    final Map<String, List<String>> values =
        patched(
            stored,
            patch(
                "[{\"op\":\"add\",\"path\":\"/propertyValues/steward/-\",\"value\":\""
                    + OTHER
                    + "\"}]"),
            Set.of());

    assertEquals(ids(HIDDEN, SHOWN, OTHER), values.get("steward"));
  }

  @Test
  void theCallerOrderIsKeptAroundTheHiddenId() {
    final GlossaryTerm stored = stored("steward", SHOWN, HIDDEN, OTHER);

    final Map<String, List<String>> values =
        patched(
            stored,
            patch(
                "[{\"op\":\"add\",\"path\":\"/propertyValues/steward\",\"value\":[\""
                    + OTHER
                    + "\",\""
                    + SHOWN
                    + "\"]}]"),
            Set.of());

    assertEquals(ids(OTHER, HIDDEN, SHOWN), values.get("steward"));
  }

  @Test
  void anIndexMeansWhatTheCallerWasShown() {
    final GlossaryTerm stored = stored("steward", HIDDEN, SHOWN, OTHER);

    final Map<String, List<String>> values =
        patched(
            stored,
            patch("[{\"op\":\"remove\",\"path\":\"/propertyValues/steward/0\"}]"),
            Set.of());

    assertEquals(ids(HIDDEN, OTHER), values.get("steward"));
  }

  @Test
  void removingTheListTheCallerWasShownKeepsTheHiddenId() {
    final GlossaryTerm stored = stored("steward", HIDDEN, SHOWN);

    final Map<String, List<String>> values =
        patched(
            stored, patch("[{\"op\":\"remove\",\"path\":\"/propertyValues/steward\"}]"), Set.of());

    assertEquals(ids(HIDDEN), values.get("steward"));
  }

  @Test
  void aCopyOutOfTheValuesReadsWhatTheCallerWasShown() {
    final GlossaryTerm stored = stored("steward", HIDDEN, SHOWN);
    final String copy =
        "{\"op\":\"copy\",\"from\":\"/propertyValues/steward/0\",\"path\":\"/description\"}";

    assertEquals(
        SHOWN.toString(), written(stored, patch("[" + copy + "]"), Set.of()).getDescription());
    assertEquals(
        SHOWN.toString(),
        written(stored, patch("[{\"op\":\"add\",\"value\":1}," + copy + "]"), Set.of())
            .getDescription());
  }

  @Test
  void aTestOfAValueReadsWhatTheCallerWasShown() {
    final GlossaryTerm stored = stored("steward", HIDDEN, SHOWN);
    final JsonPatch guessHidden =
        patch(
            "[{\"op\":\"test\",\"path\":\"/propertyValues/steward/0\",\"value\":\""
                + HIDDEN
                + "\"}]");

    assertThrows(JsonException.class, () -> asShown(stored, guessHidden, Set.of()));
  }

  @Test
  void aValueThatIsNotAListIsRefusedAsABadRequest() {
    final GlossaryTerm stored = stored("steward", HIDDEN, SHOWN);
    final JsonPatch notAList =
        patch("[{\"op\":\"add\",\"path\":\"/propertyValues/steward\",\"value\":\"x\"}]");

    assertThrows(IllegalArgumentException.class, () -> asShown(stored, notAList, Set.of()));
  }

  @Test
  void aCallerShownEveryValueKeepsThePatchItSent() {
    final GlossaryTerm stored = stored("steward", SHOWN, OTHER);
    final JsonPatch sent = patch("[{\"op\":\"remove\",\"path\":\"/propertyValues/steward/0\"}]");

    assertSame(sent, asShown(stored, sent, Set.of()));
  }

  @Test
  void aChangeDescriptionThatNamesOnlyStoredValuesLeavesThePatchAsSent() {
    final GlossaryTerm stored = stored("steward", SHOWN, OTHER);
    stored.setChangeDescription(valueChange("steward", ids(SHOWN), ids(SHOWN, OTHER)));
    final JsonPatch sent = patch("[{\"op\":\"remove\",\"path\":\"/propertyValues/steward/0\"}]");

    assertSame(sent, asShown(stored, sent, Set.of()));
  }

  @Test
  void aPatchThatCannotBeAppliedDoesNotQuoteWhatTheCallerIsNotShown() {
    final GlossaryTerm stored = stored("steward", HIDDEN, SHOWN);
    stored.setChangeDescription(valueChange("steward", ids(OTHER), ids(HIDDEN, SHOWN)));

    final JsonException refused =
        assertThrows(JsonException.class, () -> asShown(stored, unappliable(), Set.of()));

    assertFalse(refused.getMessage().contains(HIDDEN.toString()), refused.getMessage());
    assertFalse(refused.getMessage().contains(OTHER.toString()), refused.getMessage());
  }

  @Test
  void aPatchThatCannotBeAppliedDoesNotQuoteAValueTheTermNoLongerHolds() {
    final GlossaryTerm stored = stored("steward", SHOWN);
    stored.setChangeDescription(valueChange("steward", ids(OTHER, SHOWN), ids(SHOWN)));

    final JsonException refused =
        assertThrows(JsonException.class, () -> asShown(stored, unappliable(), Set.of()));

    assertFalse(refused.getMessage().contains(OTHER.toString()), refused.getMessage());
  }

  @Test
  void theChangeDescriptionsStayAsStored() {
    final GlossaryTerm stored = stored("steward", HIDDEN, SHOWN);
    stored.setChangeDescription(valueChange("steward", ids(OTHER), ids(HIDDEN, SHOWN)));
    final JsonPatch describe =
        patch("[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"d\"}]");

    assertEquals(
        Set.of("description"), JsonUtils.extractPatchedFields(asShown(stored, describe, Set.of())));
    assertEquals(
        stored.getChangeDescription(), written(stored, describe, Set.of()).getChangeDescription());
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
  void aPutThatSendsNoValuesIsLeftWithoutThem() {
    final GlossaryTerm sent = new GlossaryTerm().withName("t");

    GlossaryTermPropertyViews.addBackHidden(
        sent, stored("steward", HIDDEN, SHOWN), Set.of(HIDDEN), Set.of());

    assertNull(sent.getPropertyValues());
  }

  @Test
  void theHiddenIdsAreRemovedFromTheValuesAndTheEffectiveProperties() {
    final GlossaryTerm term = stored("steward", HIDDEN, SHOWN);
    term.getPropertyValues().put("owner", new ArrayList<>(ids(HIDDEN)));
    term.setEffectiveProperties(
        List.of(
            new EffectiveGlossaryTermProperty()
                .withValues(new ArrayList<>(ids(HIDDEN, SHOWN)))
                .withReferences(
                    List.of(
                        new EntityReference().withId(HIDDEN),
                        new EntityReference().withId(SHOWN)))));

    GlossaryTermPropertyViews.removeHidden(term, Set.of(HIDDEN));

    assertEquals(Map.of("steward", ids(SHOWN)), term.getPropertyValues());
    assertEquals(ids(SHOWN), term.getEffectiveProperties().getFirst().getValues());
    assertEquals(
        List.of(new EntityReference().withId(SHOWN)),
        term.getEffectiveProperties().getFirst().getReferences());
  }

  @Test
  void aPutOfASingleValuedPropertyReplacesTheHiddenId() {
    final GlossaryTerm sent = stored("owner", OTHER);

    GlossaryTermPropertyViews.addBackHidden(
        sent, stored("owner", HIDDEN), Set.of(HIDDEN), Set.of("owner"));

    assertEquals(List.of(OTHER.toString()), sent.getPropertyValues().get("owner"));
  }

  @Test
  void aPutThatReturnsWhatTheCallerWasShownRestoresTheStoredOrder() {
    final GlossaryTerm stored = stored("steward", HIDDEN, SHOWN);
    final GlossaryTerm sent = stored("steward", SHOWN);

    GlossaryTermPropertyViews.addBackHidden(sent, stored, Set.of(HIDDEN), Set.of());

    assertEquals(
        List.of(HIDDEN.toString(), SHOWN.toString()), sent.getPropertyValues().get("steward"));
  }
}
