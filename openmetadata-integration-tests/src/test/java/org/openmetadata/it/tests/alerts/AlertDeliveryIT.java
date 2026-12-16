package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionCategory.EXTERNAL;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;
import static org.openmetadata.service.Entity.ADMIN_USER_NAME;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DatabaseTestFactory;
import org.openmetadata.it.util.ImpersonatingClients;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.ai.CreateMcpServer;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.events.AlertFilteringInput;
import org.openmetadata.schema.api.events.AlertSchedulingInfo;
import org.openmetadata.schema.api.events.CreateEventSubscription;
import org.openmetadata.schema.api.events.EventSubscriptionDiagnosticInfo;
import org.openmetadata.schema.api.events.EventsRecord;
import org.openmetadata.schema.api.services.CreateMcpService;
import org.openmetadata.schema.entity.ai.McpConnectionConfig;
import org.openmetadata.schema.entity.ai.McpServer;
import org.openmetadata.schema.entity.ai.McpServerType;
import org.openmetadata.schema.entity.ai.McpTransportType;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.events.AlertMetrics;
import org.openmetadata.schema.entity.events.AlertType;
import org.openmetadata.schema.entity.events.Argument;
import org.openmetadata.schema.entity.events.ArgumentsInput;
import org.openmetadata.schema.entity.events.Effect;
import org.openmetadata.schema.entity.events.EventSubscription;
import org.openmetadata.schema.entity.events.EventSubscriptionOffset;
import org.openmetadata.schema.entity.events.SubscriptionDestination;
import org.openmetadata.schema.entity.feed.Conversation;
import org.openmetadata.schema.type.ActivityEventType;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Webhook;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.network.HttpClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.sdk.services.events.EventSubscriptionService;
import org.openmetadata.service.Entity;
import org.openmetadata.service.alerting.channel.feed.ActivityStreamPublisher;
import org.openmetadata.service.events.consumer.ledger.LedgerKeys;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;

/** Isolated for the same reason as the dispatch scenarios: it drives a tick over inserted events. */
@Isolated
@ExtendWith(TestNamespaceExtension.class)
class AlertDeliveryIT {

  private static final String LIVE_USER = "admin";
  private static final String ALERTS_PATH = "/v1/events/subscriptions";
  private static final int ONE_DAY_SECONDS = 86400;
  private static final String SWITCH_OFF =
      "[{\"op\":\"replace\",\"path\":\"/enabled\",\"value\":false}]";
  private static final String SWITCH_ON =
      "[{\"op\":\"replace\",\"path\":\"/enabled\",\"value\":true}]";
  private static final String DESCRIBE =
      "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"edited\"}]";

  @Test
  void mentionOfDeletedUserStillNotifiesOthers(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert = createMentionAlert(ns, receiver.url("/mentions"));
      QuietAlert.settle(alert);
      String ghost = ns.prefix("ghost_user");
      ChangeEvent comment =
          conversationSaying("ping <#E::user::" + ghost + "> and <#E::user::" + LIVE_USER + ">");

      Entity.getCollectionDAO().changeEventDAO().insert(JsonUtils.pojoToJson(comment));
      DirectTick.run(alert);

      List<RecordingReceiver.Received> received = receiver.received();
      assertEquals(1, received.size(), "the live mention must still be notified");
      assertTrue(received.getFirst().body().contains(comment.getId().toString()));
    }
  }

  // Tables and topics whose schema changed and pipelines whose run failed, in one alert. Each
  // event meets only the trigger of its own type, and a conversation meets none.
  @Test
  void multiSourceWorkedExample(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert = createWorkedExample(ns, receiver.url("/webhook"));
      QuietAlert.settle(alert);
      int deliveredBefore = counters(alert).getSuccessEvents();
      Map<String, ChangeEvent> events = SampleEvents.events();
      List<String> sent =
          List.of(
              "table created",
              "table columns changed",
              "topic schema changed",
              "pipeline run failed",
              "conversation about the table");

      FixtureEvents.insert(
          sent.stream().map(label -> JsonUtils.pojoToJson(events.get(label))).toList());
      DirectTick.run(alert);

      List<String> received =
          receiver.received().stream()
              .map(request -> JsonUtils.readTree(request.body()).get("entityType").asText())
              .sorted()
              .toList();
      assertEquals(List.of("pipeline", "table", "topic"), received);
      assertEquals(3, counters(alert).getSuccessEvents() - deliveredBefore, "counters that agree");
    }
  }

  @Test
  void domainMoveNotifiesOnlyTheProductThatLostTheSharedAsset(TestNamespace ns) throws Exception {
    var client = SdkClients.adminClient();
    Domain finance = createDomain(ns, "finance");
    Domain hr = createDomain(ns, "hr");
    DataProduct moving = createProduct(ns, "moving", finance);
    DataProduct staying = createProduct(ns, "staying", finance);
    var service = DatabaseServiceTestFactory.createPostgres(ns);
    var database = DatabaseTestFactory.create(ns, service.getFullyQualifiedName());
    var schema =
        client
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.prefix("shared_schema"))
                    .withDatabase(database.getFullyQualifiedName())
                    .withDomains(List.of(finance.getFullyQualifiedName())));
    var assets = new BulkAssets().withAssets(List.of(schema.getEntityReference()));
    for (DataProduct product : List.of(moving, staying)) {
      client
          .getHttpClient()
          .execute(
              HttpMethod.PUT,
              "/v1/dataProducts/" + product.getName() + "/assets/add",
              assets,
              Void.class);
    }
    assertEquals(
        2,
        client
            .databaseSchemas()
            .get(schema.getId().toString(), "dataProducts")
            .getDataProducts()
            .size());

    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription lost = watchProduct(staying, receiver.url("/lost"));
      EventSubscription kept = watchProduct(moving, receiver.url("/kept"));
      QuietAlert.settle(lost);
      QuietAlert.settle(kept);

      long since = System.currentTimeMillis();
      moving.setDomains(List.of(hr.getEntityReference()));
      client.dataProducts().update(moving.getId().toString(), moving);
      DirectTick.run(lost);
      DirectTick.run(kept);

      List<UUID> remaining =
          client
              .databaseSchemas()
              .get(schema.getId().toString(), "dataProducts")
              .getDataProducts()
              .stream()
              .map(EntityReference::getId)
              .toList();
      assertEquals(List.of(moving.getId()), remaining);
      assertEquals(1, receiver.received().size());
      var request = receiver.received().getFirst();
      assertEquals("/lost", request.path());
      var payload = JsonUtils.readTree(request.body());
      assertEquals(EventType.ENTITY_UPDATED.value(), payload.path("eventType").asText());
      assertEquals(Entity.DATABASE_SCHEMA, payload.path("entityType").asText());
      assertEquals(schema.getId().toString(), payload.path("entityId").asText());
      assertTrue(payload.path("entity").isTextual(), "entity uses the standard JSON-string format");
      assertTrue(payload.path("timestamp").asLong() >= since, "timestamp is the detachment time");
      assertEquals(payload.path("currentVersion"), payload.path("previousVersion"));
      var removed = payload.path("changeDescription").path("fieldsDeleted");
      assertEquals(1, removed.size());
      assertEquals("dataProducts", removed.get(0).path("name").asText());
      var oldValue = removed.get(0).path("oldValue");
      var refs = oldValue.isTextual() ? JsonUtils.readTree(oldValue.asText()) : oldValue;
      assertEquals(1, refs.size());
      assertEquals(staying.getId().toString(), refs.get(0).path("id").asText());
      assertVisibleInDomainActivity(
          lost, JsonUtils.readValue(request.body(), ChangeEvent.class), hr);
    }
  }

  @Test
  void impersonatedDomainDeleteNotifiesWithStandardRedactionAndBothActors(TestNamespace ns)
      throws Exception {
    var admin = SdkClients.adminClient();
    Domain sales = createDomain(ns, "sales");
    Domain emea =
        admin
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("emea"))
                    .withDescription("EMEA")
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withParent(sales.getFullyQualifiedName()));
    DataProduct product = createProduct(ns, "survives", sales);
    McpServer server = createMcpAsset(ns, emea);

    editMembership(product, server, "add");
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert = watchProduct(product, receiver.url("/membership"));
      QuietAlert.settle(alert);
      editMembership(product, server, "remove");
      DirectTick.run(alert);
      assertEquals(1, receiver.received().size());
      var direct = JsonUtils.readTree(receiver.received().getFirst().body());
      assertTrue(direct.path("entity").isTextual());
      editMembership(product, server, "add");
      DirectTick.run(alert);
      assertEquals(2, receiver.received().size());

      String fakeSecret = "synthetic-webhook-redaction-test-value";
      seedLegacyMcpArgument(server, fakeSecret);
      var actingAsAdmin = ImpersonatingClients.actingAs(ns, ADMIN_USER_NAME);
      long since = System.currentTimeMillis();
      actingAsAdmin
          .domains()
          .delete(emea.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
      DirectTick.run(alert);

      assertEquals(3, receiver.received().size());
      var payload = JsonUtils.readTree(receiver.received().getLast().body());
      assertEquals(server.getId().toString(), payload.path("entityId").asText());
      assertEquals(Entity.MCP_SERVER, payload.path("entityType").asText());
      assertEquals(EventType.ENTITY_UPDATED.value(), payload.path("eventType").asText());
      assertEquals(ADMIN_USER_NAME, payload.path("userName").asText());
      assertEquals("impbot" + ns.shortPrefix(), payload.path("impersonatedBy").asText());
      assertTrue(payload.path("timestamp").asLong() >= since);
      assertTrue(payload.path("entity").isTextual());
      assertFalse(payload.path("entity").asText().contains(fakeSecret));
      var entity = JsonUtils.readTree(payload.path("entity").asText());
      assertEquals(server.getId().toString(), entity.path("id").asText());
      assertTrue(entity.path("dataProducts").isEmpty());
      var directConfig =
          JsonUtils.readTree(direct.path("entity").asText()).path("connectionConfig");
      assertEquals(directConfig, entity.path("connectionConfig"));
      assertEquals(
          PasswordEntityMasker.PASSWORD_MASK,
          entity.path("connectionConfig").path("args").path(0).asText());
      var removed = payload.path("changeDescription").path("fieldsDeleted").get(0);
      assertEquals("dataProducts", removed.path("name").asText());
      var refs = JsonUtils.readTree(removed.path("oldValue").asText());
      assertEquals(product.getId().toString(), refs.path(0).path("id").asText());
      assertEquals(product.getId(), admin.dataProducts().get(product.getId().toString()).getId());
    }
  }

  private static McpServer createMcpAsset(TestNamespace ns, Domain domain) {
    var admin = SdkClients.adminClient();
    String serviceName = ns.prefix("mcp");
    admin
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/services/mcpServices",
            new CreateMcpService()
                .withName(serviceName)
                .withServiceType(CreateMcpService.McpServiceType.Mcp));
    return admin
        .mcpServers()
        .create(
            new CreateMcpServer()
                .withName(ns.prefix("mcp_asset"))
                .withService(serviceName)
                .withServerType(McpServerType.Database)
                .withTransportType(McpTransportType.Stdio)
                .withDomains(List.of(domain.getFullyQualifiedName()))
                .withConnectionConfig(
                    new McpConnectionConfig()
                        .withCommand("demo")
                        .withArgs(List.of("sample-argument"))));
  }

  private static void seedLegacyMcpArgument(McpServer server, String fakeSecret) {
    var dao = Entity.getCollectionDAO().mcpServerDAO();
    McpServer stored = dao.findEntityById(server.getId());
    stored.getConnectionConfig().setArgs(List.of(fakeSecret));
    dao.update(stored);
    assertEquals(
        List.of(fakeSecret), dao.findEntityById(server.getId()).getConnectionConfig().getArgs());
    EntityRepository.invalidateCacheForEntity(
        Entity.MCP_SERVER, server.getId(), server.getFullyQualifiedName());
  }

  private static void editMembership(DataProduct product, McpServer server, String operation) {
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/dataProducts/" + product.getName() + "/assets/" + operation,
            new BulkAssets().withAssets(List.of(server.getEntityReference())),
            Void.class);
  }

  @Test
  void csvProductReplacementNotifiesBothProducts(TestNamespace ns) throws Exception {
    var client = SdkClients.adminClient();
    Domain domain = createDomain(ns, "csv_domain");
    DataProduct first = createProduct(ns, "csv_first", domain);
    DataProduct second = createProduct(ns, "csv_second", domain);
    Metric metric =
        ns.trackRoot(
            Entity.METRIC,
            client
                .metrics()
                .create(
                    new CreateMetric()
                        .withName(ns.prefix("csv_metric"))
                        .withDescription("Existing metric to update by CSV")
                        .withDomains(List.of(domain.getFullyQualifiedName()))
                        .withDataProducts(List.of(first.getFullyQualifiedName()))));
    assertEquals(List.of(first.getId()), metricProductIds(metric));

    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription firstAlert = watchProduct(first, receiver.url("/first"));
      EventSubscription secondAlert = watchProduct(second, receiver.url("/second"));
      QuietAlert.settle(firstAlert);
      QuietAlert.settle(secondAlert);

      var result =
          JsonUtils.readTree(
              client.metrics().importCsv("*", metricCsv(metric, domain, second), false));
      assertEquals(0, result.path("numberOfRowsFailed").asInt(), result.toString());
      assertEquals(1, result.path("numberOfRowsPassed").asInt(), result.toString());
      assertEquals(List.of(second.getId()), metricProductIds(metric));

      DirectTick.run(firstAlert);
      DirectTick.run(secondAlert);
      assertEquals(
          List.of("/first", "/second"),
          receiver.received().stream().map(RecordingReceiver.Received::path).sorted().toList());
      var event = JsonUtils.readTree(receiver.received().getFirst().body());
      assertEquals(
          event.path("id"), JsonUtils.readTree(receiver.received().getLast().body()).path("id"));
      assertEquals(EventType.ENTITY_UPDATED.value(), event.path("eventType").asText());
      assertEquals(metric.getId().toString(), event.path("entityId").asText());
      var change = event.path("changeDescription");
      assertProductDelta(change.path("fieldsAdded").path(0), "newValue", second.getId());
      assertProductDelta(change.path("fieldsDeleted").path(0), "oldValue", first.getId());

      var repeated =
          JsonUtils.readTree(
              client.metrics().importCsv("*", metricCsv(metric, domain, second), false));
      assertEquals(0, repeated.path("numberOfRowsFailed").asInt(), repeated.toString());
      assertEquals(List.of(second.getId()), metricProductIds(metric));
      DirectTick.run(firstAlert);
      DirectTick.run(secondAlert);
      assertEquals(
          2, receiver.received().size(), "Reimporting unchanged membership must not notify");
    }
  }

  private static void assertProductDelta(JsonNode field, String value, UUID productId) {
    assertEquals("dataProducts", field.path("name").asText());
    var refs = JsonUtils.readTree(field.path(value).asText());
    assertEquals(1, refs.size());
    assertEquals(productId.toString(), refs.path(0).path("id").asText());
  }

  private static List<UUID> metricProductIds(Metric metric) {
    return SdkClients.adminClient()
        .metrics()
        .get(metric.getId().toString(), "dataProducts")
        .getDataProducts()
        .stream()
        .map(EntityReference::getId)
        .toList();
  }

  private static String metricCsv(Metric metric, Domain domain, DataProduct product) {
    String header =
        "name*,displayName,description,metricType,unitOfMeasurement,"
            + "customUnitOfMeasurement,granularity,expressionLanguage,expressionCode,relatedMetrics,"
            + "tags,glossaryTerms,tiers,owners,reviewers,domains,dataProducts,entityStatus,"
            + "extension,parent,experts,metricGroup";
    List<String> fields = List.of(header.split(","));
    List<String> row = new ArrayList<>(Collections.nCopies(fields.size(), ""));
    row.set(fields.indexOf("name*"), metric.getName());
    row.set(fields.indexOf("domains"), domain.getFullyQualifiedName());
    row.set(fields.indexOf("dataProducts"), product.getFullyQualifiedName());
    return header + "\n" + String.join(",", row);
  }

  private static void assertVisibleInDomainActivity(
      EventSubscription alert, ChangeEvent event, Domain domain) throws Exception {
    // Drive the real publisher without waiting for the background activity-feed subscription.
    new ActivityStreamPublisher(
            alert,
            new SubscriptionDestination()
                .withType(SubscriptionDestination.SubscriptionType.ACTIVITY_FEED))
        .sendMessage(event, Set.of());
    var options =
        RequestOptions.builder()
            .queryParam("domains", domain.getId().toString())
            .queryParam("entityType", event.getEntityType())
            .queryParam("entityId", event.getEntityId().toString())
            .build();
    String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/activity", null, options);
    var events = JsonUtils.readTree(response).path("data");
    boolean found = false;
    for (var entry : events) {
      found |=
          entry.path("timestamp").asLong() == event.getTimestamp()
              && ActivityEventType.ENTITY_UPDATED.value().equals(entry.path("eventType").asText());
    }
    assertTrue(found, "the removal activity must be visible in the asset's new domain");
  }

  private static Domain createDomain(TestNamespace ns, String name) {
    return SdkClients.adminClient()
        .domains()
        .create(
            new CreateDomain()
                .withName(ns.prefix(name))
                .withDescription(name)
                .withDomainType(CreateDomain.DomainType.AGGREGATE));
  }

  private static DataProduct createProduct(TestNamespace ns, String name, Domain domain) {
    return SdkClients.adminClient()
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(ns.prefix(name))
                .withDescription(name)
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private static EventSubscription watchProduct(DataProduct product, String endpoint) {
    ArgumentsInput filter =
        new ArgumentsInput()
            .withName("filterBySelectedDataProductMembershipChange")
            .withEffect(Effect.INCLUDE)
            .withArguments(
                List.of(
                    new Argument()
                        .withName("dataProductIdList")
                        .withInput(List.of(product.getId().toString()))));
    return AlertFixtures.stored(
        SdkClients.adminClient()
            .eventSubscriptions()
            .create(
                new CreateEventSubscription()
                    .withName(product.getName())
                    .withAlertType(AlertType.NOTIFICATION)
                    .withResources(List.of("all"))
                    .withInput(new AlertFilteringInput().withFilters(List.of(filter)))
                    .withEnabled(true)
                    .withBatchSize(100)
                    .withPollInterval(ONE_DAY_SECONDS)
                    .withDestinations(List.of(AlertFixtures.external(WEBHOOK, endpoint))))
            .getId());
  }

  // Endpoints that route by query parameter are different addresses, and one address reached
  // through two destinations is still one.
  @Test
  void endpointsThatRouteByQueryParameterEachReceiveTheEvent(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert =
          AlertFixtures.tableAlert(
              ns,
              "routes_by_query",
              null,
              List.of(routedTo(receiver, "a"), routedTo(receiver, "b"), routedTo(receiver, "a")));
      QuietAlert.settle(alert);

      FixtureEvents.insert(
          List.of(JsonUtils.pojoToJson(SampleEvents.events().get("table created"))));
      DirectTick.run(alert);

      List<String> routes =
          receiver.received().stream().map(RecordingReceiver.Received::query).sorted().toList();
      assertEquals(List.of("route=a", "route=b"), routes);
    }
  }

  // The second patch is merged into the first one's session, so the save compares the alert with
  // the version from before it was switched off. While it is off its position row stays where it
  // stopped, and no read reports what came after it as a backlog.
  @Test
  void alertSwitchedBackOnSendsOnlyWhatHappensFromThen(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert = webhookTableAlert(ns, "switched_back_on", receiver);
      QuietAlert.settle(alert);
      EventSubscriptionService alerts = SdkClients.adminClient().eventSubscriptions();
      alerts.patch(alert.getId(), JsonUtils.readTree(SWITCH_OFF));
      FixtureEvents.insert(List.of(sampleEvent("table created")));

      assertTrue(
          AlertFixtures.offsetOf(alert.getId())
              < Entity.getCollectionDAO().changeEventDAO().getLatestOffset(),
          "the position row stays behind the events written while the alert is off");
      assertNothingPending(alert);

      alerts.patch(alert.getId(), JsonUtils.readTree(SWITCH_ON));
      QuietAlert.awaitScheduledTickIsOver(alert);
      DirectTick.run(alert);
      assertEquals(0, receiver.received().size(), "nothing from while it was off");

      FixtureEvents.insert(List.of(sampleEvent("table columns changed")));
      DirectTick.run(alert);
      assertEquals(1, receiver.received().size(), "and what happens once it is on");
      assertRunning(alert);
    }
  }

  // An alert created switched off never runs, and reading it writes no position. Releases 2.0.2
  // to 2.0.x wrote one the first time its page was read, and an upgrade carries that row over.
  @Test
  void alertCreatedOffWithAPositionAnOlderReleaseWroteHasNothingPending(TestNamespace ns)
      throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert = createdSwitchedOff(ns, "created_off", receiver);
      assertNothingPending(alert);
      assertNull(AlertFixtures.position(alert.getId()), "a read writes no position");

      writePositionAtTheLatestOffset(alert);
      FixtureEvents.insert(List.of(sampleEvent("table created")));
      assertNothingPending(alert);

      SdkClients.adminClient()
          .eventSubscriptions()
          .patch(alert.getId(), JsonUtils.readTree(SWITCH_ON));
      QuietAlert.awaitScheduledTickIsOver(alert);
      DirectTick.run(alert);
      assertEquals(0, receiver.received().size(), "nothing from before it was switched on");

      FixtureEvents.insert(List.of(sampleEvent("table columns changed")));
      DirectTick.run(alert);
      assertEquals(1, receiver.received().size(), "and what happens once it is on");
      assertRunning(alert);
    }
  }

  @Test
  void editOfAnAlertThatStaysOnKeepsWhatItHasNotSentYet(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      EventSubscription alert = webhookTableAlert(ns, "edited_while_on", receiver);
      QuietAlert.settle(alert);
      FixtureEvents.insert(List.of(sampleEvent("table created")));

      SdkClients.adminClient()
          .eventSubscriptions()
          .patch(alert.getId(), JsonUtils.readTree(DESCRIBE));
      QuietAlert.awaitScheduledTickIsOver(alert);
      DirectTick.run(alert);

      assertEquals(1, receiver.received().size());
    }
  }

  // The calls the alert's page, its diagnostics and its scheduling view make: not running, nothing
  // it will still process, and its position as stored.
  private static void assertNothingPending(EventSubscription alert) {
    HttpClient rest = SdkClients.adminClient().getHttpClient();
    String byId = ALERTS_PATH + "/id/" + alert.getId();

    EventsRecord record =
        rest.execute(HttpMethod.GET, byId + "/eventsRecord", null, EventsRecord.class);
    assertEquals(0L, record.getPendingEventsCount());
    assertFalse(record.getEnabled());

    EventSubscriptionDiagnosticInfo diagnostics = diagnosticsOf(alert);
    assertFalse(diagnostics.getEnabled());
    assertStoredPositionReported(alert, diagnostics);
    assertEquals(0L, diagnostics.getRelevantUnprocessedEventsCount());
    assertEquals(0L, diagnostics.getTotalUnprocessedEventsCount());
    assertTrue(diagnostics.getRelevantUnprocessedEventsList().isEmpty());
    assertTrue(diagnostics.getTotalUnprocessedEventsList().isEmpty());
    assertTrue(diagnostics.getHasProcessedAllEvents());

    AlertSchedulingInfo scheduling =
        rest.execute(HttpMethod.GET, byId + "/scheduling", null, AlertSchedulingInfo.class);
    assertEquals(0L, scheduling.getLag());

    assertTrue(
        rest.execute(
            HttpMethod.GET,
            ALERTS_PATH + "/" + alert.getId() + "/processedEvents",
            null,
            Boolean.class));
  }

  private static void assertRunning(EventSubscription alert) {
    EventsRecord record =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.GET,
                ALERTS_PATH + "/id/" + alert.getId() + "/eventsRecord",
                null,
                EventsRecord.class);
    assertTrue(record.getEnabled());
    EventSubscriptionDiagnosticInfo diagnostics = diagnosticsOf(alert);
    assertTrue(diagnostics.getEnabled());
    assertStoredPositionReported(alert, diagnostics);
  }

  // An alert with no position row reads as standing at the latest offset of that moment, which the
  // response's own latest offset, read just after it, can only have passed.
  private static void assertStoredPositionReported(
      EventSubscription alert, EventSubscriptionDiagnosticInfo diagnostics) {
    String stored = AlertFixtures.position(alert.getId());
    if (stored == null) {
      assertEquals(diagnostics.getStartingOffset(), diagnostics.getCurrentOffset());
      assertTrue(diagnostics.getCurrentOffset() <= diagnostics.getLatestOffset());
    } else {
      EventSubscriptionOffset position = JsonUtils.readValue(stored, EventSubscriptionOffset.class);
      assertEquals(position.getCurrentOffset(), diagnostics.getCurrentOffset());
      assertEquals(position.getStartingOffset(), diagnostics.getStartingOffset());
    }
  }

  private static EventSubscriptionDiagnosticInfo diagnosticsOf(EventSubscription alert) {
    return SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            ALERTS_PATH + "/id/" + alert.getId() + "/diagnosticInfo",
            null,
            EventSubscriptionDiagnosticInfo.class);
  }

  private static EventSubscription createdSwitchedOff(
      TestNamespace ns, String name, RecordingReceiver receiver) {
    CreateEventSubscription request =
        new CreateEventSubscription()
            .withName(ns.prefix(name))
            .withAlertType(AlertType.NOTIFICATION)
            .withResources(List.of(Entity.TABLE))
            .withEnabled(false)
            .withBatchSize(100)
            .withPollInterval(ONE_DAY_SECONDS)
            .withDestinations(List.of(AlertFixtures.external(WEBHOOK, receiver.url("/webhook"))));
    return AlertFixtures.stored(
        SdkClients.adminClient().eventSubscriptions().create(request).getId());
  }

  private static void writePositionAtTheLatestOffset(EventSubscription alert) {
    long latest = Entity.getCollectionDAO().changeEventDAO().getLatestOffset();
    long now = System.currentTimeMillis();
    EventSubscriptionOffset position =
        new EventSubscriptionOffset()
            .withCurrentOffset(latest)
            .withStartingOffset(latest)
            .withStartingTimestamp(now)
            .withTimestamp(now);
    AlertFixtures.dao()
        .upsertSubscriberExtension(
            alert.getId().toString(),
            LedgerKeys.POSITION,
            "eventSubscriptionOffset",
            JsonUtils.pojoToJson(position));
  }

  private static EventSubscription webhookTableAlert(
      TestNamespace ns, String name, RecordingReceiver receiver) {
    return AlertFixtures.tableAlert(
        ns, name, null, List.of(AlertFixtures.external(WEBHOOK, receiver.url("/webhook"))));
  }

  private static String sampleEvent(String label) {
    return JsonUtils.pojoToJson(SampleEvents.events().get(label));
  }

  private static SubscriptionDestination routedTo(RecordingReceiver receiver, String route) {
    return new SubscriptionDestination()
        .withType(SubscriptionDestination.SubscriptionType.WEBHOOK)
        .withCategory(SubscriptionDestination.SubscriptionCategory.EXTERNAL)
        .withConfig(
            new Webhook()
                .withEndpoint(URI.create(receiver.url("/routed")))
                .withQueryParams(Map.of("route", route)));
  }

  private static EventSubscription createWorkedExample(TestNamespace ns, String endpoint) {
    AlertFilteringInput triggers =
        new AlertFilteringInput()
            .withActions(
                List.of(
                    new ArgumentsInput().withName("GetTableSchemaChanges"),
                    new ArgumentsInput().withName("GetTopicSchemaChanges"),
                    new ArgumentsInput()
                        .withName("GetPipelineStatusUpdates")
                        .withArguments(
                            List.of(
                                new Argument()
                                    .withName("pipelineStateList")
                                    .withInput(List.of("failed"))))));
    CreateEventSubscription request =
        new CreateEventSubscription()
            .withName(ns.prefix("worked_example"))
            .withAlertType(AlertType.OBSERVABILITY)
            .withResources(List.of("table", "topic", "pipeline"))
            .withInput(triggers)
            .withEnabled(true)
            .withBatchSize(100)
            .withPollInterval(ONE_DAY_SECONDS)
            .withDestinations(
                List.of(
                    AlertFixtures.external(
                        SubscriptionDestination.SubscriptionType.WEBHOOK, endpoint)));
    return AlertFixtures.stored(
        SdkClients.adminClient().eventSubscriptions().create(request).getId());
  }

  private static AlertMetrics counters(EventSubscription alert) {
    String stored =
        AlertFixtures.dao().getSubscriberExtension(alert.getId().toString(), LedgerKeys.COUNTERS);
    return stored == null
        ? new AlertMetrics().withSuccessEvents(0)
        : JsonUtils.readValue(stored, AlertMetrics.class);
  }

  private static EventSubscription createMentionAlert(TestNamespace ns, String endpoint) {
    ArgumentsInput mentionsTheLiveUser =
        new ArgumentsInput()
            .withName("filterByMentionedName")
            .withEffect(Effect.INCLUDE)
            .withArguments(
                List.of(new Argument().withName("userList").withInput(List.of(LIVE_USER))));
    CreateEventSubscription request =
        new CreateEventSubscription()
            .withName(ns.prefix("mention_alert"))
            .withAlertType(AlertType.NOTIFICATION)
            .withResources(List.of(Entity.CONVERSATION))
            .withInput(new AlertFilteringInput().withFilters(List.of(mentionsTheLiveUser)))
            .withEnabled(true)
            .withBatchSize(100)
            .withPollInterval(ONE_DAY_SECONDS)
            .withDestinations(
                List.of(
                    new SubscriptionDestination()
                        .withType(WEBHOOK)
                        .withCategory(EXTERNAL)
                        .withConfig(new Webhook().withEndpoint(URI.create(endpoint)))));
    UUID id = SdkClients.adminClient().eventSubscriptions().create(request).getId();
    return Entity.getEntity(Entity.EVENT_SUBSCRIPTION, id, "*", Include.NON_DELETED);
  }

  private static ChangeEvent conversationSaying(String message) {
    UUID conversationId = UUID.randomUUID();
    Conversation conversation =
        new Conversation()
            .withId(conversationId)
            .withAbout("<#E::table::golden_service.golden_db.golden_schema.orders>")
            .withEntityRef(new EntityReference().withId(UUID.randomUUID()).withType(Entity.TABLE))
            .withMessage(message);
    return new ChangeEvent()
        .withId(UUID.randomUUID())
        .withEventType(EventType.ENTITY_CREATED)
        .withEntityType(Entity.CONVERSATION)
        .withEntityId(conversationId)
        .withUserName(LIVE_USER)
        .withTimestamp(System.currentTimeMillis())
        .withEntity(JsonUtils.pojoToJson(conversation));
  }
}
