package org.openmetadata.service.glossary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeSummaryMap;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.change.ChangeSummary;
import org.openmetadata.service.glossary.GlossaryTermPropertyRemoval.Writer;

class GlossaryTermPropertyRemovalTest {
  private static final Writer WRITER = new Writer("alice", 1_700_000_000_000L);

  @Test
  void theRemovalItWritesTakesAwayOnlyValuesOfPropertiesTheTermNoLongerHas() {
    final GlossaryTerm written =
        GlossaryTermPropertyRemoval.without(
                storedTerm(Map.of("scope", List.of("GDPR"), "days", List.of("30"))),
                List.of("scope"),
                WRITER)
            .orElseThrow();

    assertTrue(
        GlossaryTermPropertyRemoval.removesOnlyUndeclared(
            written.getChangeDescription(), Set.of("days")));
  }

  @Test
  void aPersonRemovingAValueOfAPropertyTheTermStillHasIsAnEdit() {
    final ChangeDescription change =
        new ChangeDescription()
            .withFieldsDeleted(List.of(deleted("propertyValues.days", "[\"30\"]")));

    assertFalse(GlossaryTermPropertyRemoval.removesOnlyUndeclared(change, Set.of("days")));
  }

  @Test
  void aChangeThatAlsoEditsAnotherFieldIsAnEdit() {
    final ChangeDescription change =
        new ChangeDescription()
            .withFieldsDeleted(List.of(deleted("propertyValues.scope", "[\"GDPR\"]")))
            .withFieldsUpdated(
                List.of(
                    new FieldChange().withName("description").withOldValue("a").withNewValue("b")));

    assertFalse(GlossaryTermPropertyRemoval.removesOnlyUndeclared(change, Set.of()));
  }

  @Test
  void aChangeThatRemovesSomethingOtherThanAValueIsAnEdit() {
    final ChangeDescription change =
        new ChangeDescription().withFieldsDeleted(List.of(deleted("synonyms", "[\"x\"]")));

    assertFalse(GlossaryTermPropertyRemoval.removesOnlyUndeclared(change, Set.of()));
    assertFalse(GlossaryTermPropertyRemoval.removesOnlyUndeclared(null, Set.of()));
    assertFalse(
        GlossaryTermPropertyRemoval.removesOnlyUndeclared(new ChangeDescription(), Set.of()));
  }

  @Test
  void aTermLosesTheEntriesOfEveryNameInOneNewVersion() {
    final GlossaryTerm stored =
        storedTerm(
            Map.of(
                "scope", List.of("GDPR", "CCPA"), "region", List.of("EU"), "days", List.of("30")));

    final GlossaryTerm written =
        GlossaryTermPropertyRemoval.without(stored, List.of("scope", "region"), WRITER)
            .orElseThrow();

    assertEquals(0.4, written.getVersion());
    assertEquals(Map.of("days", List.of("30")), written.getPropertyValues());
    assertEquals(0.3, written.getChangeDescription().getPreviousVersion());
    assertEquals(
        List.of(
            deleted("propertyValues.region", "[\"EU\"]"),
            deleted("propertyValues.scope", "[\"GDPR\",\"CCPA\"]")),
        written.getChangeDescription().getFieldsDeleted());
    assertTrue(written.getChangeDescription().getFieldsAdded().isEmpty());
    assertTrue(written.getChangeDescription().getFieldsUpdated().isEmpty());
    assertEquals(written.getChangeDescription(), written.getIncrementalChangeDescription());
  }

  @Test
  void theNewVersionNamesWhoLeftThePropertyOutAndWhen() {
    final GlossaryTerm written =
        GlossaryTermPropertyRemoval.without(
                storedTerm(Map.of("scope", List.of("GDPR"))), List.of("scope"), WRITER)
            .orElseThrow();

    assertEquals("alice", written.getUpdatedBy());
    assertEquals(1_700_000_000_000L, written.getUpdatedAt());
  }

  @Test
  void aTermLeftWithNoEntryStoresNoValues() {
    final GlossaryTerm written =
        GlossaryTermPropertyRemoval.without(
                storedTerm(Map.of("scope", List.of("GDPR"))), List.of("scope"), WRITER)
            .orElseThrow();

    assertNull(written.getPropertyValues());
  }

  @Test
  void aTermThatHoldsNoneOfTheNamesIsNotWritten() {
    final GlossaryTerm stored = storedTerm(Map.of("days", List.of("30")));

    assertTrue(GlossaryTermPropertyRemoval.without(stored, List.of("scope"), WRITER).isEmpty());
    assertTrue(
        GlossaryTermPropertyRemoval.without(storedTerm(null), List.of("scope"), WRITER).isEmpty());
  }

  @Test
  void theTermHandedInStaysAsItWasStored() {
    final GlossaryTerm stored = storedTerm(Map.of("scope", List.of("GDPR")));

    GlossaryTermPropertyRemoval.without(stored, List.of("scope"), WRITER);

    assertEquals(0.3, stored.getVersion());
    assertEquals(Map.of("scope", List.of("GDPR")), stored.getPropertyValues());
    assertEquals("bob", stored.getUpdatedBy());
  }

  @Test
  void theSummaryOfWhoLastWroteEachFieldCarriesOver() {
    final ChangeSummaryMap summary =
        new ChangeSummaryMap()
            .withAdditionalProperty("description", new ChangeSummary().withChangedBy("bob"));
    final GlossaryTerm stored = storedTerm(Map.of("scope", List.of("GDPR")));
    stored.setChangeDescription(new ChangeDescription().withChangeSummary(summary));

    final GlossaryTerm written =
        GlossaryTermPropertyRemoval.without(stored, List.of("scope"), WRITER).orElseThrow();

    assertEquals(summary, written.getChangeDescription().getChangeSummary());
  }

  @Test
  void theWriterRecognizesTheRowItStored() {
    final GlossaryTerm written =
        GlossaryTermPropertyRemoval.without(
                storedTerm(Map.of("scope", List.of("GDPR"))), List.of("scope"), WRITER)
            .orElseThrow();

    assertTrue(WRITER.wrote(written));
  }

  @Test
  void aRowAnotherUserStoredAtTheSameTimeIsNotTheWriters() {
    final GlossaryTerm replaced =
        storedTerm(null).withVersion(0.4).withUpdatedBy("bob").withUpdatedAt(1_700_000_000_000L);

    assertFalse(WRITER.wrote(replaced));
  }

  @Test
  void aRowTheSameUserStoredLaterIsNotTheWriters() {
    final GlossaryTerm storedLater =
        storedTerm(null).withVersion(0.4).withUpdatedBy("alice").withUpdatedAt(1_700_000_000_001L);

    assertFalse(WRITER.wrote(storedLater));
  }

  private static FieldChange deleted(final String name, final String oldValue) {
    return new FieldChange().withName(name).withOldValue(oldValue);
  }

  private static GlossaryTerm storedTerm(final Map<String, List<String>> values) {
    return new GlossaryTerm()
        .withId(UUID.fromString("5f1c0c1e-0000-4000-8000-0000000000b1"))
        .withName("customer")
        .withFullyQualifiedName("sales.customer")
        .withVersion(0.3)
        .withUpdatedBy("bob")
        .withUpdatedAt(1_600_000_000_000L)
        .withPropertyValues(values == null ? null : new LinkedHashMap<>(values));
  }
}
