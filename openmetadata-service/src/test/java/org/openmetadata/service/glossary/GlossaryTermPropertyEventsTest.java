package org.openmetadata.service.glossary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

class GlossaryTermPropertyEventsTest {
  private static final UUID TERM_ID = UUID.fromString("5f1c0c1e-0000-4000-8000-0000000000aa");
  private static final String STEWARD = "propertyValues.steward";
  private static final UnaryOperator<GlossaryTerm> HIDING_HIDDEN =
      term -> {
        GlossaryTermPropertyHistory.retainShown(term, (key, value) -> !hidden(value));
        return term;
      };
  private static final UnaryOperator<GlossaryTerm> SHOWING_ALL = term -> term;

  @Test
  void aStoredEventOfATermLeavesOutWhatItsReaderIsNotShown() {
    final ChangeEvent stored = storedEvent(added("kept", "hidden-1"));

    final ChangeEvent shown = GlossaryTermPropertyEvents.shown(stored, HIDING_HIDDEN);

    final GlossaryTerm entity = JsonUtils.readValue((String) shown.getEntity(), GlossaryTerm.class);
    assertEquals(Map.of("steward", List.of("kept")), entity.getPropertyValues());
    assertEquals(List.of(added("kept")), entity.getChangeDescription().getFieldsAdded());
    assertEquals(List.of(added("kept")), shown.getChangeDescription().getFieldsAdded());
    assertEquals(stored.getId(), shown.getId());
    assertEquals("alice", shown.getUserName());
  }

  @Test
  void theStoredEventKeepsWhatAReaderWasNotShown() {
    final ChangeEvent stored = storedEvent(added("kept", "hidden-1"));

    GlossaryTermPropertyEvents.shown(stored, HIDING_HIDDEN);

    assertEquals(
        List.of(added("kept", "hidden-1")), stored.getChangeDescription().getFieldsAdded());
    assertEquals(
        Map.of("steward", List.of("kept", "hidden-1")),
        JsonUtils.readValue((String) stored.getEntity(), GlossaryTerm.class).getPropertyValues());
  }

  @Test
  void anEventWhoseReaderIsShownAllOfItIsTheStoredEvent() {
    final ChangeEvent stored = storedEvent(added("kept", "hidden-1"));

    assertSame(stored, GlossaryTermPropertyEvents.shown(stored, SHOWING_ALL));
  }

  @Test
  void anEventOfAnotherEntityTypeIsTheStoredEvent() {
    final ChangeEvent stored = storedEvent(added("kept", "hidden-1")).withEntityType(Entity.TABLE);

    assertSame(stored, GlossaryTermPropertyEvents.shown(stored, HIDING_HIDDEN));
  }

  @Test
  void aChangeRecordedAboutTheTermIsFilteredBesideTheTermsOwn() {
    final FieldChange assets = new FieldChange().withName("assets").withNewValue("orders");
    final ChangeEvent stored =
        storedEvent(added("kept", "hidden-1"))
            .withChangeDescription(new ChangeDescription().withFieldsAdded(List.of(assets)));

    final ChangeEvent shown = GlossaryTermPropertyEvents.shown(stored, HIDING_HIDDEN);

    final GlossaryTerm entity = JsonUtils.readValue((String) shown.getEntity(), GlossaryTerm.class);
    assertEquals(List.of(assets), shown.getChangeDescription().getFieldsAdded());
    assertEquals(List.of(added("kept")), entity.getChangeDescription().getFieldsAdded());
  }

  @Test
  void anEntityThatDoesNotParseIsWithheldAndItsChangesFiltered() {
    final ChangeEvent stored = storedEvent(added("kept", "hidden-1")).withEntity("{not json");

    final ChangeEvent shown = GlossaryTermPropertyEvents.shown(stored, HIDING_HIDDEN);

    assertNull(shown.getEntity());
    assertEquals(List.of(added("kept")), shown.getChangeDescription().getFieldsAdded());
  }

  @Test
  void anEventBuiltInMemoryKeepsItsEntityAsATerm() {
    final ChangeEvent stored = storedEvent(added("kept", "hidden-1"));
    stored.setEntity(JsonUtils.readValue((String) stored.getEntity(), GlossaryTerm.class));

    final ChangeEvent shown = GlossaryTermPropertyEvents.shown(stored, HIDING_HIDDEN);

    assertEquals(
        Map.of("steward", List.of("kept")), ((GlossaryTerm) shown.getEntity()).getPropertyValues());
  }

  @Test
  void anEventThatNamesNoTermShowsNoChanges() {
    final ChangeEvent stored = storedEvent(added("kept", "hidden-1")).withEntityId(null);

    final ChangeEvent shown = GlossaryTermPropertyEvents.shown(stored, SHOWING_ALL);

    assertNull(shown.getEntity());
    assertNull(shown.getChangeDescription());
    assertEquals(stored.getId(), shown.getId());
  }

  private static boolean hidden(final String value) {
    return value.startsWith("hidden");
  }

  /** An event as the change event table holds it: the entity is JSON text. */
  private static ChangeEvent storedEvent(final FieldChange change) {
    final ChangeDescription description =
        new ChangeDescription().withPreviousVersion(0.1).withFieldsAdded(List.of(change));
    final Map<String, List<String>> values = new LinkedHashMap<>();
    values.put("steward", new ArrayList<>(List.of("kept", "hidden-1")));
    final GlossaryTerm term =
        new GlossaryTerm()
            .withId(TERM_ID)
            .withName("customer")
            .withFullyQualifiedName("sales.customer")
            .withVersion(0.2)
            .withPropertyValues(values)
            .withChangeDescription(description);
    return new ChangeEvent()
        .withId(UUID.fromString("5f1c0c1e-0000-4000-8000-0000000000e1"))
        .withEventType(EventType.ENTITY_UPDATED)
        .withEntityType(Entity.GLOSSARY_TERM)
        .withEntityId(TERM_ID)
        .withUserName("alice")
        .withEntity(JsonUtils.pojoToJson(term))
        .withChangeDescription(JsonUtils.deepCopy(description, ChangeDescription.class));
  }

  /** A value change as the updater records it: the new side is the JSON text of the list. */
  private static FieldChange added(final String... values) {
    return new FieldChange().withName(STEWARD).withNewValue(JsonUtils.pojoToJson(List.of(values)));
  }
}
