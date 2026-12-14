package org.openmetadata.service.governance.workflows.trigger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.service.Entity;

/**
 * The filters judged on one read of the entity at its event, as the trigger process judges. Which
 * fields trigger, and what include and exclude let through, is {@code WorkflowTriggerFilters}'s and
 * tested there; the JSON logic match is {@code TriggerEntityFilter}'s.
 */
class TriggerFilterTest {
  private static final FieldTriggerFilter NOT_ON_STATUS =
      new FieldTriggerFilter(Entity.GLOSSARY_TERM, List.of(), List.of("entityStatus"));

  @ParameterizedTest(name = "{0}: passes {2}")
  @MethodSource("changes")
  void theFieldFilterJudgesTheChangeOfTheEventsVersion(
      String change, EntityAtEvent at, boolean passes) {
    assertEquals(passes, NOT_ON_STATUS.passes(at), change);
  }

  static Stream<Arguments> changes() {
    return Stream.of(
        Arguments.of("a create whose version carries no change", at(null, "entityCreated"), true),
        Arguments.of("an update whose version carries no change", at(null, "entityUpdated"), false),
        Arguments.of("a change of no field", at(new ChangeDescription(), "entityUpdated"), true),
        Arguments.of(
            "an excluded field updated", at(updated("entityStatus"), "entityUpdated"), false),
        Arguments.of(
            "a field no workflow triggers on", at(updated("followers"), "entityUpdated"), false),
        Arguments.of(
            "an excluded field and a trigger field updated",
            at(updated("entityStatus", "description"), "entityUpdated"),
            true),
        Arguments.of("an excluded field added", at(added("entityStatus"), "entityUpdated"), false),
        Arguments.of(
            "an excluded field deleted", at(deleted("entityStatus"), "entityUpdated"), false));
  }

  @Test
  void noFilterPassesEverything() {
    assertTrue(new AllOf(List.of()).passes(at(null, "entityCreated")), "an empty AllOf refused");
  }

  @ParameterizedTest(name = "filters passing {0} and {1}: all pass {2}")
  @CsvSource({"true, true, true", "true, false, false", "false, true, false"})
  void allOfPassesOnlyWhenEveryFilterPasses(boolean first, boolean second, boolean passes) {
    assertEquals(
        passes, new AllOf(List.of(at -> first, at -> second)).passes(at(null, "entityCreated")));
  }

  @ParameterizedTest(name = "a change by {0} where the workflow lists {1}: passes {2}")
  @MethodSource("botChanges")
  void aBotsChangePassesOnlyAWorkflowThatListsTheBot(
      String changedByBot, Set<String> listed, boolean passes) {
    assertEquals(
        passes,
        new BotTriggerFilter(listed)
            .passes(new EntityAtEvent(null, null, "entityCreated", changedByBot)));
  }

  static Stream<Arguments> botChanges() {
    return Stream.of(
        Arguments.of("sync-bot", Set.of("sync-bot"), true),
        Arguments.of("sync-bot", Set.of(), false),
        Arguments.of(null, Set.of(), true));
  }

  private static EntityAtEvent at(ChangeDescription change, String eventType) {
    return new EntityAtEvent(new GlossaryTerm().withName("t"), change, eventType, null);
  }

  private static ChangeDescription added(String... fields) {
    return new ChangeDescription().withFieldsAdded(fieldChanges(fields));
  }

  private static ChangeDescription deleted(String... fields) {
    return new ChangeDescription().withFieldsDeleted(fieldChanges(fields));
  }

  private static ChangeDescription updated(String... fields) {
    return new ChangeDescription().withFieldsUpdated(fieldChanges(fields));
  }

  private static List<FieldChange> fieldChanges(String... fields) {
    return Arrays.stream(fields).map(name -> new FieldChange().withName(name)).toList();
  }
}
