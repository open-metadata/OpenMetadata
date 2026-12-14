package org.openmetadata.service.alerting.matching;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.api.events.AlertFilteringInput;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.Argument;
import org.openmetadata.schema.entity.events.ArgumentsInput;
import org.openmetadata.schema.entity.events.EventFilterRule;
import org.openmetadata.schema.entity.events.FilteringRules;
import org.openmetadata.schema.entity.feed.Conversation;
import org.openmetadata.schema.entity.feed.Thread;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FilterResourceDescriptor;
import org.openmetadata.schema.type.ThreadType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.alerting.definition.AlertCatalog;
import org.openmetadata.service.alerting.definition.AlertConditions;
import org.openmetadata.service.alerting.definition.EventsSubscriptionRegistry;
import org.openmetadata.service.events.consumer.api.Interest;

/**
 * For every source the alert catalog defines, no event outside the interest an alert on that
 * source computes can pass the alert's source check: a reader that leaves those events unread
 * loses nothing.
 *
 * <p>The alert conditions read the catalog from the process-wide {@link EventsSubscriptionRegistry},
 * which only {@code initialize} writes, so the class writes that static and runs on one thread. It
 * writes the catalog the server ships, as every class that reads the registry does, and the
 * registry has no other state to put back after it.
 */
// TODO(issue): Give AlertConditions the alert catalog instead of the static
// EventsSubscriptionRegistry
@Execution(ExecutionMode.SAME_THREAD)
class AlertInterestCatalogTest {
  private static final Set<String> OTHER_TYPES =
      Set.of(
          Entity.CONVERSATION,
          Entity.THREAD,
          Entity.TASK,
          Entity.ANNOUNCEMENT,
          Entity.USER,
          Entity.BOT,
          Entity.EVENT_SUBSCRIPTION,
          Entity.WORKFLOW_DEFINITION);

  @BeforeAll
  static void loadCatalog() {
    EventsSubscriptionRegistry.initialize(AlertCatalog.load());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("notificationSources")
  void noNotificationSourceMatchesAnEventOutsideItsInterest(String source) {
    assertNothingOutsideTheInterestMatches(source, AlertType.NOTIFICATION, null);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("notificationSources")
  void everyNotificationSourceMatchesSomeEvent(String source) {
    assertSomeEventMatches(source, AlertType.NOTIFICATION, null);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("observabilitySources")
  void noObservabilitySourceMatchesAnEventOutsideItsInterest(FilterResourceDescriptor source) {
    assertNothingOutsideTheInterestMatches(source.getName(), AlertType.OBSERVABILITY, null);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("observabilitySources")
  void everyObservabilitySourceMatchesSomeEvent(FilterResourceDescriptor source) {
    assertSomeEventMatches(source.getName(), AlertType.OBSERVABILITY, null);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("observabilitySources")
  void noObservabilitySourceWithEveryTriggerMatchesAnEventOutsideItsInterest(
      FilterResourceDescriptor source) {
    assertNothingOutsideTheInterestMatches(
        source.getName(), AlertType.OBSERVABILITY, everyTriggerOf(source));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("observabilitySources")
  void everyObservabilitySourceWithEveryTriggerMatchesSomeEvent(FilterResourceDescriptor source) {
    assertSomeEventMatches(source.getName(), AlertType.OBSERVABILITY, everyTriggerOf(source));
  }

  static Stream<String> notificationSources() {
    return EventsSubscriptionRegistry.listEntityNotificationDescriptors().stream()
        .map(FilterResourceDescriptor::getName);
  }

  static Stream<FilterResourceDescriptor> observabilitySources() {
    return EventsSubscriptionRegistry.listObservabilityDescriptors().stream();
  }

  private static void assertNothingOutsideTheInterestMatches(
      String source, AlertType alertType, AlertFilteringInput input) {
    FilteringRules rules =
        AlertConditions.validateAndBuildFilteringConditions(List.of(source), alertType, input);
    Interest interest = AlertInterest.of(rules);
    List<String> outside =
        everyKindOfEvent().stream()
            .filter(event -> AlertMatching.shouldTriggerAlert(event, rules))
            .map(ChangeEvent::getEntityType)
            .filter(entityType -> !admits(interest, entityType))
            .toList();
    assertEquals(
        List.of(),
        outside,
        alertType + " alert on " + source + " matches events outside its interest " + interest);
  }

  // An alert that matches nothing would pass the check above without showing anything.
  private static void assertSomeEventMatches(
      String source, AlertType alertType, AlertFilteringInput input) {
    FilteringRules rules =
        AlertConditions.validateAndBuildFilteringConditions(List.of(source), alertType, input);
    assertTrue(
        everyKindOfEvent().stream()
            .anyMatch(event -> AlertMatching.shouldTriggerAlert(event, rules)),
        alertType + " alert on " + source + " matched no event at all");
  }

  private static AlertFilteringInput everyTriggerOf(FilterResourceDescriptor source) {
    List<ArgumentsInput> triggers = new ArrayList<>();
    for (EventFilterRule trigger : source.getSupportedActions()) {
      triggers.add(
          new ArgumentsInput()
              .withName(trigger.getName())
              .withEffect(trigger.getEffect())
              .withArguments(placeholdersFor(trigger)));
    }
    return new AlertFilteringInput().withActions(triggers);
  }

  // The type check never reads a trigger's arguments, but the builder refuses one left out.
  private static List<Argument> placeholdersFor(EventFilterRule trigger) {
    return trigger.getArguments().stream()
        .map(name -> new Argument().withName(name).withInput(List.of("placeholder")))
        .toList();
  }

  private static boolean admits(Interest interest, String entityType) {
    return switch (interest) {
      case Interest.All all -> true;
      case Interest.Types types -> types.entityTypes().contains(entityType);
      case Interest.Nothing nothing -> false;
    };
  }

  // An event of every type any source names, plus a conversation and a thread about each of them.
  private static List<ChangeEvent> everyKindOfEvent() {
    Set<String> types = new TreeSet<>(OTHER_TYPES);
    EventsSubscriptionRegistry.listEntityNotificationDescriptors()
        .forEach(source -> types.add(source.getName()));
    EventsSubscriptionRegistry.listObservabilityDescriptors()
        .forEach(source -> types.add(source.getName()));
    List<ChangeEvent> events = new ArrayList<>();
    for (String type : types) {
      events.add(event(type, null));
      events.add(event(Entity.CONVERSATION, conversationAbout(type)));
      events.add(event(Entity.THREAD, threadAbout(type)));
    }
    return events;
  }

  private static ChangeEvent event(String entityType, Object entity) {
    return new ChangeEvent()
        .withId(UUID.randomUUID())
        .withEventType(EventType.ENTITY_UPDATED)
        .withEntityType(entityType)
        .withEntityId(UUID.randomUUID())
        .withEntity(entity == null ? null : JsonUtils.pojoToJson(entity));
  }

  private static Conversation conversationAbout(String type) {
    return new Conversation().withId(UUID.randomUUID()).withEntityRef(about(type));
  }

  private static Thread threadAbout(String type) {
    return new Thread()
        .withId(UUID.randomUUID())
        .withType(ThreadType.Conversation)
        .withEntityRef(about(type));
  }

  private static EntityReference about(String type) {
    return new EntityReference().withId(UUID.randomUUID()).withType(type);
  }
}
