package org.openmetadata.service.glossary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.glossary.GlossaryTermPropertyHistory.ShownValues;

class GlossaryTermPropertyHistoryTest {
  private static final String STEWARD = "propertyValues.steward";
  private static final BiPredicate<String, String> ALL_BUT_HIDDEN =
      (key, value) -> !value.startsWith("hidden");

  @Test
  void aChangeShowsOnlyTheValuesTheCallerIsShown() {
    final GlossaryTerm term =
        changed(
            new ChangeDescription()
                .withFieldsUpdated(
                    entries(
                        change(
                            STEWARD,
                            List.of("hidden-1", "kept", "old"),
                            List.of("kept", "new", "hidden-2")))));

    GlossaryTermPropertyHistory.retainShown(term, ALL_BUT_HIDDEN);

    assertEquals(
        List.of(change(STEWARD, List.of("kept", "old"), List.of("kept", "new"))),
        term.getChangeDescription().getFieldsUpdated());
  }

  @Test
  void aChangeWhoseShownValuesAreTheSameOnBothSidesLeavesNoEntry() {
    final GlossaryTerm term =
        changed(
            new ChangeDescription()
                .withFieldsUpdated(
                    entries(
                        change(
                            STEWARD, List.of("hidden-1", "kept"), List.of("kept", "hidden-2")))));

    GlossaryTermPropertyHistory.retainShown(term, ALL_BUT_HIDDEN);

    assertTrue(term.getChangeDescription().getFieldsUpdated().isEmpty());
    assertTrue(term.getChangeDescription().getFieldsAdded().isEmpty());
    assertTrue(term.getChangeDescription().getFieldsDeleted().isEmpty());
  }

  @Test
  void aChangeFromHiddenValuesToShownOnesReadsAsAnAddition() {
    final GlossaryTerm term =
        changed(
            new ChangeDescription()
                .withFieldsUpdated(entries(change(STEWARD, List.of("hidden-1"), List.of("new")))));

    GlossaryTermPropertyHistory.retainShown(term, ALL_BUT_HIDDEN);

    assertTrue(term.getChangeDescription().getFieldsUpdated().isEmpty());
    assertEquals(
        List.of(change(STEWARD, null, List.of("new"))),
        term.getChangeDescription().getFieldsAdded());
  }

  @Test
  void aChangeFromShownValuesToHiddenOnesReadsAsADeletion() {
    final GlossaryTerm term =
        changed(
            new ChangeDescription()
                .withFieldsUpdated(entries(change(STEWARD, List.of("old"), List.of("hidden-1")))));

    GlossaryTermPropertyHistory.retainShown(term, ALL_BUT_HIDDEN);

    assertTrue(term.getChangeDescription().getFieldsUpdated().isEmpty());
    assertEquals(
        List.of(change(STEWARD, List.of("old"), null)),
        term.getChangeDescription().getFieldsDeleted());
  }

  @Test
  void anAddedOrDeletedListKeepsItsShownValuesAndIsDroppedWhenNoneIsLeft() {
    final GlossaryTerm term =
        changed(
            new ChangeDescription()
                .withFieldsAdded(
                    entries(
                        change(STEWARD, null, List.of("hidden-1", "new")),
                        change("propertyValues.owner", null, List.of("hidden-2"))))
                .withFieldsDeleted(
                    entries(
                        change(STEWARD, List.of("old", "hidden-3"), null),
                        change("propertyValues.owner", List.of("hidden-4"), null))));

    GlossaryTermPropertyHistory.retainShown(term, ALL_BUT_HIDDEN);

    assertEquals(
        List.of(change(STEWARD, null, List.of("new"))),
        term.getChangeDescription().getFieldsAdded());
    assertEquals(
        List.of(change(STEWARD, List.of("old"), null)),
        term.getChangeDescription().getFieldsDeleted());
  }

  @Test
  void theChangesOfOtherFieldsAndOfFullyShownValuesStayAsRecorded() {
    final FieldChange description =
        new FieldChange().withName("description").withOldValue("hidden-1").withNewValue("d");
    final FieldChange shownValues = change(STEWARD, List.of("old"), List.of("new"));
    final GlossaryTerm term =
        changed(new ChangeDescription().withFieldsUpdated(entries(description, shownValues)));

    GlossaryTermPropertyHistory.retainShown(term, ALL_BUT_HIDDEN);

    assertEquals(List.of(description, shownValues), term.getChangeDescription().getFieldsUpdated());
  }

  @Test
  void theIncrementalChangeDescriptionIsFilteredAsWell() {
    final GlossaryTerm term =
        new GlossaryTerm()
            .withIncrementalChangeDescription(
                new ChangeDescription()
                    .withFieldsAdded(entries(change(STEWARD, null, List.of("hidden-1")))));

    GlossaryTermPropertyHistory.retainShown(term, ALL_BUT_HIDDEN);

    assertTrue(term.getIncrementalChangeDescription().getFieldsAdded().isEmpty());
  }

  @Test
  void aValueEntryThatIsNotAListOfStringsIsDropped() {
    final GlossaryTerm term =
        changed(
            new ChangeDescription()
                .withFieldsAdded(
                    entries(new FieldChange().withName(STEWARD).withNewValue("hidden-1"))));

    GlossaryTermPropertyHistory.retainShown(term, ALL_BUT_HIDDEN);

    assertTrue(term.getChangeDescription().getFieldsAdded().isEmpty());
  }

  @Test
  void theValuesOfAStoredVersionAreFilteredByKey() {
    final Map<String, List<String>> values = new LinkedHashMap<>();
    values.put("steward", new ArrayList<>(List.of("hidden-1", "kept")));
    values.put("owner", new ArrayList<>(List.of("hidden-2")));
    values.put("tier", new ArrayList<>(List.of("Gold")));
    final GlossaryTerm version = new GlossaryTerm().withPropertyValues(values);

    GlossaryTermPropertyHistory.retainShown(version, ALL_BUT_HIDDEN);

    assertEquals(
        Map.of("steward", List.of("kept"), "tier", List.of("Gold")), version.getPropertyValues());
  }

  @Test
  void aTermWithoutValuesOrChangesIsLeftAsItIs() {
    final GlossaryTerm term = new GlossaryTerm();

    GlossaryTermPropertyHistory.retainShown(term, ALL_BUT_HIDDEN);

    assertNull(term.getPropertyValues());
    assertNull(term.getChangeDescription());
  }

  @Test
  void theNamedValuesAreThoseOfTheTermAndOfBothSidesOfEveryValueChange() {
    final GlossaryTerm term =
        new GlossaryTerm()
            .withPropertyValues(Map.of("steward", List.of("current")))
            .withChangeDescription(
                new ChangeDescription()
                    .withFieldsAdded(entries(change("propertyValues.owner", null, List.of("a"))))
                    .withFieldsUpdated(
                        entries(
                            change(STEWARD, List.of("old"), List.of("current")),
                            new FieldChange().withName("description").withNewValue("d")))
                    .withFieldsDeleted(entries(change("propertyValues.tier", List.of("b"), null))))
            .withIncrementalChangeDescription(
                new ChangeDescription()
                    .withFieldsDeleted(entries(change(STEWARD, List.of("older"), null))));

    assertEquals(
        Map.of(
            "steward",
            Set.of("current", "old", "older"),
            "owner",
            Set.of("a"),
            "tier",
            Set.of("b")),
        GlossaryTermPropertyHistory.namedValues(term));
  }

  @Test
  void aValueThatIsNotAnIdIsShown() {
    assertTrue(shownValues().test("anything", "Gold"));
  }

  @Test
  void anIdTheTermHoldsIsShownUnlessTheCallerMayNotViewIt() {
    final UUID viewable = UUID.randomUUID();
    final UUID hidden = UUID.randomUUID();
    final ShownValues shown =
        new ShownValues(
            Set.of(viewable, hidden), Set.of(hidden), Set.of("steward"), Set.of(), Set.of());

    assertTrue(shown.test("steward", viewable.toString()));
    assertFalse(shown.test("steward", hidden.toString()));
  }

  @Test
  void anIdTheTermNoLongerHoldsIsShownOnlyWhenTheViewIsConfirmed() {
    final UUID confirmed = UUID.randomUUID();
    final UUID unconfirmed = UUID.randomUUID();
    final ShownValues shown =
        new ShownValues(Set.of(), Set.of(), Set.of("steward"), Set.of(), Set.of(confirmed));

    assertTrue(shown.test("steward", confirmed.toString()));
    assertFalse(shown.test("steward", unconfirmed.toString()));
  }

  @Test
  void anIdUnderAPropertyThatIsNotAReferenceIsAPlainString() {
    final ShownValues shown =
        new ShownValues(Set.of(), Set.of(), Set.of(), Set.of("code"), Set.of());

    assertTrue(shown.test("code", UUID.randomUUID().toString()));
  }

  @Test
  void anIdUnderAPropertyThatNoLongerExistsIsNotShown() {
    assertFalse(shownValues().test("gone", UUID.randomUUID().toString()));
  }

  private static ShownValues shownValues() {
    return new ShownValues(Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
  }

  private static GlossaryTerm changed(final ChangeDescription description) {
    return new GlossaryTerm().withChangeDescription(description);
  }

  private static List<FieldChange> entries(final FieldChange... changes) {
    return new ArrayList<>(List.of(changes));
  }

  /** A value change as the updater records it: each side is the JSON text of the list. */
  private static FieldChange change(
      final String name, final List<String> oldValues, final List<String> newValues) {
    return new FieldChange()
        .withName(name)
        .withOldValue(oldValues == null ? null : JsonUtils.pojoToJson(oldValues))
        .withNewValue(newValues == null ? null : JsonUtils.pojoToJson(newValues));
  }
}
