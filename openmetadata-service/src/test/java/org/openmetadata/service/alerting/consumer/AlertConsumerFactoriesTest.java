package org.openmetadata.service.alerting.consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.FilteringRules;
import org.openmetadata.service.events.consumer.api.ConsumerDefinition;
import org.openmetadata.service.events.consumer.api.ConsumerKey;
import org.openmetadata.service.events.consumer.api.Priority;
import org.openmetadata.service.events.consumer.bootstrap.ServerContext;

/** Every registered alert consumer builds the kind it declares, and names are never shared. */
class AlertConsumerFactoriesTest {

  // Which consumer each kind of factory is built as, written out rather than derived.
  private static final Map<AlertConsumerKind, Class<?>> BUILT_AS =
      Map.of(
          AlertConsumerKind.EVENTS, AlertLogConsumer.class,
          AlertConsumerKind.BATCHES, AlertLogConsumer.class,
          AlertConsumerKind.TIMED, AlertTimedConsumer.class);

  @ParameterizedTest(name = "{0}")
  @MethodSource("registeredFactories")
  void everyFactoryBuildsTheKindItDeclares(String name) {
    AlertConsumerFactory factory = AlertConsumerFactories.find(name).orElseThrow();
    EventSubscription alert =
        new EventSubscription()
            .withId(UUID.randomUUID())
            .withClassName(name)
            .withFilteringRules(new FilteringRules().withResources(List.of("table")));
    AlertParts parts =
        new AlertParts(id -> alert, a -> null, (a, l, h, f) -> null, Clock.systemUTC());

    Object built =
        new AlertConsumerSource(new ServerContext(null, null), parts)
            .build(
                new ConsumerDefinition(
                    new ConsumerKey(alert.getId().toString()), "1", Priority.STANDARD));

    assertInstanceOf(BUILT_AS.get(factory.kind()), built, name + " is a " + factory.kind());
  }

  static Stream<String> registeredFactories() {
    return AlertConsumerFactories.names().stream();
  }

  // A distribution's factory is built with no arguments; the server it runs on comes through on.
  @Test
  void aFactoryRunsOnTheServerItWasGiven() {
    ServerContext server = new ServerContext(null, null);

    AlertConsumerFactory onTheServer =
        AlertConsumerFactories.on(server).apply(ServerBoundConsumers.ID).orElseThrow();

    assertSame(server, ((ServerBoundConsumers) onTheServer).server(), "the server it was given");
  }

  @Test
  void anAlertThatNamesNoConsumerGetsTheNotifications() {
    assertEquals(
        AlertConsumerFactories.DEFAULT, AlertConsumerFactories.find(null).orElseThrow().id());
  }

  // Alerts stored before consumers had ids name the class they were stored under.
  @Test
  void theClassNameAConsumerWasStoredUnderStillNamesItsId() {
    assertEquals(
        Optional.of(AlertConsumerFactories.DEFAULT),
        AlertConsumerFactories.idOf(
            "org.openmetadata.service.apps.bundles.changeEvent.AlertPublisher"));
  }

  @Test
  void aNameNothingAnswersToNamesNoConsumer() {
    assertEquals(Optional.empty(), AlertConsumerFactories.idOf("no.such.Consumer"));
    assertEquals(Optional.empty(), AlertConsumerFactories.find("no.such.Consumer"));
  }

  @Test
  void anAlertThatNamesNoConsumerReadsChangeEvents() {
    assertTrue(
        AlertConsumerFactories.readsChangeEvents(new EventSubscription()),
        "the default consumer sends the alert's change events");
  }

  @Test
  void anAlertNamingAnUnknownConsumerCountsAsReadingChangeEvents() {
    assertTrue(
        AlertConsumerFactories.readsChangeEvents(
            new EventSubscription().withClassName("no.such.Consumer")),
        "as it always was");
  }

  @Test
  void twoFactoriesAnsweringToOneNameAreRefused() {
    assertThrows(
        IllegalStateException.class,
        () ->
            AlertConsumerFactories.index(
                List.of(new NotificationConsumers(), new NotificationConsumers())));
  }
}
