package org.openmetadata.it.tests.alerts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionCategory.EXTERNAL;
import static org.openmetadata.schema.entity.events.SubscriptionDestination.SubscriptionType.WEBHOOK;
import static org.openmetadata.service.Entity.ADMIN_USER_NAME;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.DatabaseTestFactory;
import org.openmetadata.it.util.ImpersonatingClients;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.ai.CreateMcpServer;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateMetric;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.events.AlertCapabilities;
import org.openmetadata.schema.api.events.AlertCapabilitiesRequest;
import org.openmetadata.schema.api.events.AlertFilteringInput;
import org.openmetadata.schema.api.events.AlertSchedulingInfo;
import org.openmetadata.schema.api.events.CreateEventSubscription;
import org.openmetadata.schema.api.events.EventSubscriptionDiagnosticInfo;
import org.openmetadata.schema.api.events.EventsRecord;
import org.openmetadata.schema.api.services.CreateMcpService;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.api.tests.CreateTestCaseResult;
import org.openmetadata.schema.entity.ai.McpConnectionConfig;
import org.openmetadata.schema.entity.ai.McpServer;
import org.openmetadata.schema.entity.ai.McpServerType;
import org.openmetadata.schema.entity.ai.McpTransportType;
import org.openmetadata.schema.entity.data.DatabaseSchema;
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
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.tests.type.TestCaseStatus;
import org.openmetadata.schema.type.ActivityEventType;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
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

/**
 * What an alert sends over the change events a test writes. Each alert matches only the test's own
 * entities, or the test counts only what was sent for its own event, so other tests' events change
 * nothing it checks.
 */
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
      QuietAlert.awaitScheduledTickIsOver(alert);
      String ghost = ns.prefix("ghost_user");
      ChangeEvent comment =
          conversationSaying("ping <#E::user::" + ghost + "> and <#E::user::" + LIVE_USER + ">");

      // Other tests mention the same user, so only what was sent for this comment is counted.
      DirectTick.runUntilPast(alert, FixtureEvents.insert(List.of(JsonUtils.pojoToJson(comment))));

      assertEquals(
          1,
          sendsOf(receiver, comment.getId().toString()),
          "the live mention must still be notified");
    }
  }

  // Tables and topics whose schema changed and pipelines whose run failed, in one alert. Each
  // event meets only the trigger of its own type, and a conversation meets none.
  @Test
  void multiSourceWorkedExample(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      String table = ns.prefix("orders");
      String topic = ns.prefix("orders_topic");
      String pipeline = ns.prefix("nightly");
      EventSubscription alert =
          createWorkedExample(ns, receiver.url("/webhook"), List.of(table, topic, pipeline));
      QuietAlert.awaitScheduledTickIsOver(alert);
      int deliveredBefore = counters(alert).getSuccessEvents();
      Map<String, ChangeEvent> events = SampleEvents.events();
      // The conversation is about the test's own table, so only its type keeps it from a trigger.
      List<String> sent =
          List.of(
              ownSample("table created", table),
              ownSample("table columns changed", table),
              ownSample("topic schema changed", topic),
              ownSample("pipeline run failed", pipeline),
              ownConversation(
                  JsonUtils.pojoToJson(events.get("conversation about the table")), table));

      DirectTick.runUntilPast(alert, FixtureEvents.insert(sent));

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
    var fixture = sharedSchemaFixture(ns);
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      var lost = watchSettledProduct(fixture.staying(), receiver.url("/lost"));
      var kept = watchSettledProduct(fixture.moving(), receiver.url("/kept"));

      long since = System.currentTimeMillis();
      moveProduct(fixture.moving(), fixture.destination());
      DirectTick.catchUp(lost);
      DirectTick.catchUp(kept);

      assertEquals(List.of(fixture.moving().getId()), schemaProductIds(fixture.schemaId()));
      var delivery = onlyDelivery(receiver, "/lost");
      assertDomainMoveRemoval(delivery.body(), fixture, since);
      assertVisibleInDomainActivity(
          lost, JsonUtils.readValue(delivery.body(), ChangeEvent.class), fixture.destination());
    }
  }

  @Test
  void marketplaceLifecycleAndMetadataNotifications(TestNamespace ns) throws Exception {
    var client = SdkClients.adminClient();
    assertMarketplaceCapabilities();
    var fixture = marketplaceFixture(ns);
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      var recorder = marketplaceRecorder(ns, fixture, receiver);
      var table = client.tables().create(fixture.member());
      assertTableProduct(table.getId(), fixture.product());
      recorder.expect(
          "CREATE_MEMBER", table.getId(), EventType.ENTITY_CREATED, "/global", "/raw", "/selected");

      client
          .tables()
          .createOrUpdate(
              fixture
                  .member()
                  .withColumns(
                      List.of(
                          new Column().withName("id").withDataType(ColumnDataType.BIGINT),
                          new Column()
                              .withName("personal_information")
                              .withDataType(ColumnDataType.STRING))));
      recorder.expect(
          "METADATA_UPDATE",
          table.getId(),
          EventType.ENTITY_UPDATED,
          "/raw",
          "/selected-updates",
          "/updates");

      var classified =
          client
              .tables()
              .patch(
                  table.getId(),
                  JsonUtils.readTree(
                      """
          [{"op":"add","path":"/columns/1/tags","value":[{"tagFQN":"PII.Sensitive",
          "source":"Classification","labelType":"Manual","state":"Confirmed"}]}]
          """));
      assertTrue(
          classified.getColumns().get(1).getTags().stream()
              .anyMatch(tag -> "PII.Sensitive".equals(tag.getTagFQN())));
      recorder.expect(
          "CLASSIFICATION_UPDATE",
          table.getId(),
          EventType.ENTITY_UPDATED,
          "/raw",
          "/selected-updates",
          "/updates");

      client.tables().delete(table.getId());
      recorder.expect(
          "SOFT_DELETE",
          table.getId(),
          EventType.ENTITY_SOFT_DELETED,
          "/global",
          "/raw",
          "/selected");
      client.tables().restore(table.getId());
      assertTableProduct(table.getId(), fixture.product());
      recorder.expect(
          "RESTORE", table.getId(), EventType.ENTITY_RESTORED, "/global", "/raw", "/selected");
      client.tables().delete(table.getId().toString(), Map.of("hardDelete", "true"));
      recorder.expect(
          "HARD_DELETE", table.getId(), EventType.ENTITY_DELETED, "/global", "/raw", "/selected");

      var unassigned = client.tables().create(fixture.unassigned());
      recorder.expect("CREATE_UNASSIGNED", unassigned.getId(), EventType.ENTITY_CREATED, "/raw");
      client
          .tables()
          .createOrUpdate(fixture.unassigned().withDescription("Edited outside any product"));
      recorder.expect("UPDATE_UNASSIGNED", unassigned.getId(), EventType.ENTITY_UPDATED, "/raw");
    }
  }

  @Test
  void marketplaceRestorationThroughPut(TestNamespace ns) throws Exception {
    var client = SdkClients.adminClient();
    var fixture = marketplaceFixture(ns);
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      var recorder = marketplaceRecorder(ns, fixture, receiver);
      var table = client.tables().create(fixture.member());
      recorder.expect(
          "CREATE_MEMBER", table.getId(), EventType.ENTITY_CREATED, "/global", "/raw", "/selected");
      client.tables().delete(table.getId());
      recorder.expect(
          "SOFT_DELETE",
          table.getId(),
          EventType.ENTITY_SOFT_DELETED,
          "/global",
          "/raw",
          "/selected");
      var restored = client.tables().createOrUpdate(fixture.member());
      assertEquals(table.getId(), restored.getId());
      assertFalse(Boolean.TRUE.equals(restored.getDeleted()));
      assertTableProduct(restored.getId(), fixture.product());
      recorder.expect(
          "RESTORE_BY_PUT",
          restored.getId(),
          EventType.ENTITY_UPDATED,
          "/global",
          "/raw",
          "/selected",
          "/selected-updates",
          "/updates");
    }
  }

  @Test
  void inheritedTestCaseEventsDoNotMatchMarketplaceFilters(TestNamespace ns) throws Exception {
    var client = SdkClients.adminClient();
    var fixture = marketplaceFixture(ns);
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      var recorder = marketplaceRecorder(ns, fixture, receiver);
      var table = client.tables().create(fixture.member());
      recorder.expect(
          "CREATE_DIRECT_MEMBER",
          table.getId(),
          EventType.ENTITY_CREATED,
          "/global",
          "/raw",
          "/selected");
      var testCase =
          client
              .testCases()
              .create(
                  new CreateTestCase()
                      .withName(ns.shortPrefix("inherited_case"))
                      .withEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">")
                      .withTestDefinition("tableRowCountToEqual")
                      .withParameterValues(
                          List.of(new TestCaseParameterValue().withName("value").withValue("1"))));
      ns.trackRoot(Entity.TEST_CASE, testCase.getId());
      var products =
          client.testCases().get(testCase.getId().toString(), "dataProducts").getDataProducts();
      assertEquals(
          List.of(fixture.product().getId()),
          products.stream().map(EntityReference::getId).toList());
      assertTrue(Boolean.TRUE.equals(products.getFirst().getInherited()));
      recorder.expect(
          "CREATE_INHERITED_TEST_CASE", testCase.getId(), EventType.ENTITY_CREATED, "/raw");
      long beforeResult = AlertFixtures.latestOffset();
      client
          .testCaseResults()
          .create(
              testCase.getFullyQualifiedName(),
              new CreateTestCaseResult()
                  .withTimestamp(System.currentTimeMillis())
                  .withTestCaseStatus(TestCaseStatus.Success));
      // Time-series results are recorded asynchronously. Wait for the real event before ticking.
      Awaitility.await("test case result change event")
          .atMost(Duration.ofSeconds(30))
          .untilAsserted(
              () -> {
                var events =
                    Entity.getChangeEventRepository()
                        .list(
                            0,
                            Long.MAX_VALUE,
                            List.of(),
                            List.of(Entity.TEST_CASE),
                            List.of(),
                            List.of(),
                            beforeResult,
                            1000)
                        .getData()
                        .stream()
                        .filter(event -> testCase.getId().equals(event.getEntityId()))
                        .filter(
                            event ->
                                event.getChangeDescription() != null
                                    && event.getChangeDescription().getFieldsUpdated().stream()
                                        .anyMatch(
                                            field -> "testCaseResult".equals(field.getName())))
                        .toList();
                assertEquals(1, events.size());
                var snapshot =
                    JsonUtils.readOrConvertValue(events.getFirst().getEntity(), JsonNode.class);
                assertTrue(snapshot.path("dataProducts").get(0).path("inherited").asBoolean());
                assertEquals(
                    fixture.product().getId().toString(),
                    snapshot.path("dataProducts").get(0).path("id").asText());
              });
      recorder.expect("INHERITED_TEST_RESULT", testCase.getId(), EventType.ENTITY_UPDATED, "/raw");
    }
  }

  private static void assertMarketplaceCapabilities() {
    var capabilities =
        SdkClients.adminClient()
            .getHttpClient()
            .execute(
                HttpMethod.POST,
                ALERTS_PATH + "/capabilities",
                new AlertCapabilitiesRequest()
                    .withAlertType(AlertType.NOTIFICATION)
                    .withSources(List.of("all")),
                AlertCapabilities.class);
    var names =
        capabilities.getFilters().stream().map(filter -> filter.getCondition().getName()).toList();
    assertTrue(
        names.containsAll(
            List.of(
                "filterByAnyDataProductMembershipChange",
                "filterBySelectedDataProductMembershipChange",
                "filterByAnyDataProductAssetUpdate",
                "filterBySelectedDataProductAssetUpdate")));
  }

  private record MarketplaceFixture(
      DataProduct product,
      DataProduct other,
      DatabaseSchema schema,
      CreateTable member,
      CreateTable unassigned) {}

  private static MarketplaceFixture marketplaceFixture(TestNamespace ns) {
    var domain = createDomain(ns, "marketplace");
    var product = createProduct(ns, "customer360", domain);
    var other = createProduct(ns, "other", domain);
    var service =
        DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("mp_service"), ns);
    var database =
        DatabaseTestFactory.createWithName(
            service.getFullyQualifiedName(), ns.shortPrefix("mp_db"));
    var schema =
        SdkClients.adminClient()
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName(ns.shortPrefix("mp_schema"))
                    .withDatabase(database.getFullyQualifiedName())
                    .withDomains(List.of(domain.getFullyQualifiedName())));
    var member =
        marketplaceTable(ns.shortPrefix("customer"), schema, domain)
            .withDataProducts(List.of(product.getFullyQualifiedName()));
    return new MarketplaceFixture(
        product,
        other,
        schema,
        member,
        marketplaceTable(ns.shortPrefix("unassigned"), schema, domain));
  }

  private static CreateTable marketplaceTable(String name, DatabaseSchema schema, Domain domain) {
    return new CreateTable()
        .withName(name)
        .withDatabaseSchema(schema.getFullyQualifiedName())
        .withDomains(List.of(domain.getFullyQualifiedName()))
        .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT)));
  }

  private static void assertTableProduct(UUID tableId, DataProduct product) {
    assertEquals(
        List.of(product.getId()),
        SdkClients.adminClient()
            .tables()
            .get(tableId.toString(), "dataProducts")
            .getDataProducts()
            .stream()
            .map(EntityReference::getId)
            .toList());
  }

  private static MarketplaceRecorder marketplaceRecorder(
      TestNamespace ns, MarketplaceFixture fixture, RecordingReceiver receiver) throws Exception {
    var selected = watchSettledProduct(fixture.product(), receiver.url("/selected"));
    var unrelated = watchSettledProduct(fixture.other(), receiver.url("/unrelated"));
    ns.trackRoot(Entity.EVENT_SUBSCRIPTION, selected.getId());
    ns.trackRoot(Entity.EVENT_SUBSCRIPTION, unrelated.getId());
    var global =
        marketplaceAlert(
            ns,
            "global",
            "all",
            List.of(
                new ArgumentsInput()
                    .withName("filterByAnyDataProductMembershipChange")
                    .withEffect(Effect.INCLUDE)),
            receiver.url("/global"));
    var updates =
        marketplaceAlert(
            ns,
            "updates",
            "all",
            List.of(
                new ArgumentsInput()
                    .withName("filterByAnyDataProductAssetUpdate")
                    .withEffect(Effect.INCLUDE)),
            receiver.url("/updates"));
    var selectedUpdates =
        marketplaceAlert(
            ns,
            "selected_updates",
            "all",
            List.of(productUpdateFilter(fixture.product())),
            receiver.url("/selected-updates"));
    var unrelatedUpdates =
        marketplaceAlert(
            ns,
            "unrelated_updates",
            "all",
            List.of(productUpdateFilter(fixture.other())),
            receiver.url("/unrelated-updates"));
    var raw =
        marketplaceAlert(
            ns,
            "raw",
            "all",
            List.of(
                AlertFixtures.onlyEntities(
                    List.of(
                        fixture.schema().getFullyQualifiedName() + "." + fixture.member().getName(),
                        fixture.schema().getFullyQualifiedName()
                            + "."
                            + fixture.unassigned().getName(),
                        fixture.schema().getFullyQualifiedName()
                            + "."
                            + fixture.member().getName()
                            + "."
                            + ns.shortPrefix("inherited_case")))),
            receiver.url("/raw"));
    return new MarketplaceRecorder(
        receiver,
        List.of(selected, unrelated, global, updates, selectedUpdates, unrelatedUpdates, raw));
  }

  private static final class MarketplaceRecorder {
    private final RecordingReceiver receiver;
    private final List<EventSubscription> alerts;
    private int cursor;

    MarketplaceRecorder(RecordingReceiver receiver, List<EventSubscription> alerts) {
      this.receiver = receiver;
      this.alerts = alerts;
      cursor = receiver.received().size();
    }

    void expect(String label, UUID id, EventType type, String... routes) {
      cursor = marketplaceStep(label, id, type, alerts, receiver, cursor, List.of(routes));
    }
  }

  private static ArgumentsInput productUpdateFilter(DataProduct product) {
    return new ArgumentsInput()
        .withName("filterBySelectedDataProductAssetUpdate")
        .withEffect(Effect.INCLUDE)
        .withArguments(
            List.of(
                new Argument()
                    .withName("dataProductIdList")
                    .withInput(List.of(product.getId().toString()))));
  }

  private static EventSubscription marketplaceAlert(
      TestNamespace ns, String name, String source, List<ArgumentsInput> filters, String endpoint)
      throws Exception {
    var alert =
        AlertFixtures.stored(
            SdkClients.adminClient()
                .eventSubscriptions()
                .create(
                    new CreateEventSubscription()
                        .withName(ns.prefix(name))
                        .withAlertType(AlertType.NOTIFICATION)
                        .withResources(List.of(source))
                        .withInput(new AlertFilteringInput().withFilters(filters))
                        .withEnabled(true)
                        .withBatchSize(100)
                        .withPollInterval(ONE_DAY_SECONDS)
                        .withDestinations(List.of(AlertFixtures.external(WEBHOOK, endpoint))))
                .getId());
    ns.trackRoot(Entity.EVENT_SUBSCRIPTION, alert.getId());
    QuietAlert.awaitScheduledTickIsOver(alert);
    return alert;
  }

  private static int marketplaceStep(
      String label,
      UUID id,
      EventType type,
      List<EventSubscription> alerts,
      RecordingReceiver receiver,
      int cursor,
      List<String> routes) {
    alerts.forEach(DirectTick::catchUp);
    var received = receiver.received();
    var step =
        received.subList(cursor, received.size()).stream()
            .filter(
                row ->
                    id.toString().equals(JsonUtils.readTree(row.body()).path("entityId").asText()))
            .toList();
    assertEquals(
        routes, step.stream().map(RecordingReceiver.Received::path).sorted().toList(), label);
    assertTrue(
        step.stream()
            .allMatch(
                row ->
                    type.value().equals(JsonUtils.readTree(row.body()).path("eventType").asText())),
        label);
    // Each subscription receives the same standard event (not a synthetic membership event).
    assertEquals(
        1,
        step.stream()
            .map(row -> JsonUtils.readTree(row.body()).path("id").asText())
            .distinct()
            .count(),
        label);
    return received.size();
  }

  private record SharedSchemaFixture(
      DataProduct moving, DataProduct staying, Domain destination, UUID schemaId) {}

  private static SharedSchemaFixture sharedSchemaFixture(TestNamespace ns) {
    var finance = createDomain(ns, "finance");
    var hr = createDomain(ns, "hr");
    var moving = createProduct(ns, "moving", finance);
    var staying = createProduct(ns, "staying", finance);
    var schema = createSharedSchema(ns, finance);
    editMembership(moving, schema.getEntityReference(), "add");
    editMembership(staying, schema.getEntityReference(), "add");
    assertEquals(2, schemaProductIds(schema.getId()).size());
    return new SharedSchemaFixture(moving, staying, hr, schema.getId());
  }

  private static DatabaseSchema createSharedSchema(TestNamespace ns, Domain domain) {
    var service = DatabaseServiceTestFactory.createPostgres(ns);
    var database = DatabaseTestFactory.create(ns, service.getFullyQualifiedName());
    return SdkClients.adminClient()
        .databaseSchemas()
        .create(
            new CreateDatabaseSchema()
                .withName(ns.prefix("shared_schema"))
                .withDatabase(database.getFullyQualifiedName())
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private static List<UUID> schemaProductIds(UUID schemaId) {
    return SdkClients.adminClient()
        .databaseSchemas()
        .get(schemaId.toString(), "dataProducts")
        .getDataProducts()
        .stream()
        .map(EntityReference::getId)
        .toList();
  }

  private static void moveProduct(DataProduct product, Domain destination) {
    product.setDomains(List.of(destination.getEntityReference()));
    SdkClients.adminClient().dataProducts().update(product.getId().toString(), product);
  }

  private static RecordingReceiver.Received onlyDelivery(RecordingReceiver receiver, String path) {
    assertEquals(1, receiver.received().size());
    var delivery = receiver.received().getFirst();
    assertEquals(path, delivery.path());
    return delivery;
  }

  private static void assertDomainMoveRemoval(
      String body, SharedSchemaFixture fixture, long since) {
    var payload = JsonUtils.readTree(body);
    assertEquals(EventType.ENTITY_UPDATED.value(), payload.path("eventType").asText());
    assertEquals(Entity.DATABASE_SCHEMA, payload.path("entityType").asText());
    assertEquals(fixture.schemaId().toString(), payload.path("entityId").asText());
    assertTrue(payload.path("entity").isTextual(), "entity uses the standard JSON-string format");
    assertTrue(payload.path("timestamp").asLong() >= since, "timestamp is the detachment time");
    assertEquals(payload.path("currentVersion"), payload.path("previousVersion"));
    var removed = payload.path("changeDescription").path("fieldsDeleted");
    assertEquals(1, removed.size());
    assertEquals("dataProducts", removed.get(0).path("name").asText());
    var oldValue = removed.get(0).path("oldValue");
    var refs = oldValue.isTextual() ? JsonUtils.readTree(oldValue.asText()) : oldValue;
    assertEquals(1, refs.size());
    assertEquals(fixture.staying().getId().toString(), refs.get(0).path("id").asText());
  }

  @Test
  void impersonatedDomainDeleteNotifiesWithStandardRedactionAndBothActors(TestNamespace ns)
      throws Exception {
    var fixture = domainDeletionFixture(ns);
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      var alert = watchSettledProduct(fixture.product(), receiver.url("/membership"));
      var direct = directRemovalBaseline(fixture, alert, receiver);
      String fakeSecret = "synthetic-webhook-redaction-test-value";
      seedLegacyMcpArgument(fixture.server(), fakeSecret);

      long since = deleteDomainAsBot(ns, fixture.subdomain());
      DirectTick.catchUp(alert);

      assertEquals(3, receiver.received().size());
      var payload = JsonUtils.readTree(receiver.received().getLast().body());
      assertImpersonatedRemoval(payload, ns, fixture, since);
      assertMcpRedactionMatchesDirectRemoval(payload, direct, fixture.server(), fakeSecret);
      assertProductSurvivesWithRemoval(payload, fixture.product());
    }
  }

  private record DomainDeletionFixture(DataProduct product, Domain subdomain, McpServer server) {}

  private static DomainDeletionFixture domainDeletionFixture(TestNamespace ns) {
    var sales = createDomain(ns, "sales");
    var emea =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("emea"))
                    .withDescription("EMEA")
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withParent(sales.getFullyQualifiedName()));
    var product = createProduct(ns, "survives", sales);
    var server = createMcpAsset(ns, emea);
    editMembership(product, server.getEntityReference(), "add");
    return new DomainDeletionFixture(product, emea, server);
  }

  private static JsonNode directRemovalBaseline(
      DomainDeletionFixture fixture, EventSubscription alert, RecordingReceiver receiver) {
    var ref = fixture.server().getEntityReference();
    editMembership(fixture.product(), ref, "remove");
    DirectTick.catchUp(alert);
    assertEquals(1, receiver.received().size());
    var direct = JsonUtils.readTree(receiver.received().getFirst().body());
    assertTrue(direct.path("entity").isTextual());
    editMembership(fixture.product(), ref, "add");
    DirectTick.catchUp(alert);
    assertEquals(2, receiver.received().size());
    return direct;
  }

  private static long deleteDomainAsBot(TestNamespace ns, Domain domain) {
    var actingAsAdmin = ImpersonatingClients.actingAs(ns, ADMIN_USER_NAME);
    long since = System.currentTimeMillis();
    actingAsAdmin
        .domains()
        .delete(domain.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    return since;
  }

  private static void assertImpersonatedRemoval(
      JsonNode payload, TestNamespace ns, DomainDeletionFixture fixture, long since) {
    assertEquals(fixture.server().getId().toString(), payload.path("entityId").asText());
    assertEquals(Entity.MCP_SERVER, payload.path("entityType").asText());
    assertEquals(EventType.ENTITY_UPDATED.value(), payload.path("eventType").asText());
    assertEquals(ADMIN_USER_NAME, payload.path("userName").asText());
    assertEquals("impbot" + ns.shortPrefix(), payload.path("impersonatedBy").asText());
    assertTrue(payload.path("timestamp").asLong() >= since);
  }

  private static void assertMcpRedactionMatchesDirectRemoval(
      JsonNode payload, JsonNode direct, McpServer server, String fakeSecret) {
    assertTrue(payload.path("entity").isTextual());
    assertFalse(payload.path("entity").asText().contains(fakeSecret));
    var entity = JsonUtils.readTree(payload.path("entity").asText());
    assertEquals(server.getId().toString(), entity.path("id").asText());
    assertTrue(entity.path("dataProducts").isEmpty());
    var directConfig = JsonUtils.readTree(direct.path("entity").asText()).path("connectionConfig");
    assertEquals(directConfig, entity.path("connectionConfig"));
    assertEquals(
        PasswordEntityMasker.PASSWORD_MASK,
        entity.path("connectionConfig").path("args").path(0).asText());
  }

  private static void assertProductSurvivesWithRemoval(JsonNode payload, DataProduct product) {
    var removed = payload.path("changeDescription").path("fieldsDeleted").get(0);
    assertEquals("dataProducts", removed.path("name").asText());
    var refs = JsonUtils.readTree(removed.path("oldValue").asText());
    assertEquals(product.getId().toString(), refs.path(0).path("id").asText());
    var surviving = SdkClients.adminClient().dataProducts().get(product.getId().toString());
    assertEquals(product.getId(), surviving.getId());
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

  private static void editMembership(DataProduct product, EntityReference asset, String operation) {
    SdkClients.adminClient()
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/dataProducts/" + product.getName() + "/assets/" + operation,
            new BulkAssets().withAssets(List.of(asset)),
            Void.class);
  }

  @Test
  void csvProductReplacementNotifiesBothProducts(TestNamespace ns) throws Exception {
    var fixture = csvReplacementFixture(ns);
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      var first = watchSettledProduct(fixture.first(), receiver.url("/first"));
      var second = watchSettledProduct(fixture.second(), receiver.url("/second"));

      var result = importReplacement(fixture);
      assertEquals(1, result.path("numberOfRowsPassed").asInt(), result.toString());
      DirectTick.catchUp(first);
      DirectTick.catchUp(second);
      assertCsvReplacementDeliveries(receiver, fixture);

      importReplacement(fixture);
      DirectTick.catchUp(first);
      DirectTick.catchUp(second);
      assertEquals(
          2, receiver.received().size(), "Reimporting unchanged membership must not notify");
    }
  }

  private record CsvReplacementFixture(
      Domain domain, DataProduct first, DataProduct second, Metric metric) {}

  private static CsvReplacementFixture csvReplacementFixture(TestNamespace ns) {
    var domain = createDomain(ns, "csv_domain");
    var first = createProduct(ns, "csv_first", domain);
    var second = createProduct(ns, "csv_second", domain);
    var metric = createCsvMetric(ns, domain, first);
    assertEquals(List.of(first.getId()), metricProductIds(metric));
    return new CsvReplacementFixture(domain, first, second, metric);
  }

  private static Metric createCsvMetric(TestNamespace ns, Domain domain, DataProduct product) {
    var request =
        new CreateMetric()
            .withName(ns.prefix("csv_metric"))
            .withDescription("Existing metric to update by CSV")
            .withDomains(List.of(domain.getFullyQualifiedName()))
            .withDataProducts(List.of(product.getFullyQualifiedName()));
    return ns.trackRoot(Entity.METRIC, SdkClients.adminClient().metrics().create(request));
  }

  private static JsonNode importReplacement(CsvReplacementFixture fixture) throws Exception {
    var csv = metricCsv(fixture.metric(), fixture.domain(), fixture.second());
    var client = SdkClients.adminClient();
    var result = JsonUtils.readTree(client.metrics().importCsv("*", csv, false));
    assertEquals(0, result.path("numberOfRowsFailed").asInt(), result.toString());
    assertEquals(List.of(fixture.second().getId()), metricProductIds(fixture.metric()));
    return result;
  }

  private static void assertCsvReplacementDeliveries(
      RecordingReceiver receiver, CsvReplacementFixture fixture) {
    assertEquals(
        List.of("/first", "/second"),
        receiver.received().stream().map(RecordingReceiver.Received::path).sorted().toList());
    var event = JsonUtils.readTree(receiver.received().getFirst().body());
    assertEquals(
        event.path("id"), JsonUtils.readTree(receiver.received().getLast().body()).path("id"));
    assertEquals(EventType.ENTITY_UPDATED.value(), event.path("eventType").asText());
    assertEquals(fixture.metric().getId().toString(), event.path("entityId").asText());
    var change = event.path("changeDescription");
    assertProductDelta(change.path("fieldsAdded").path(0), "newValue", fixture.second().getId());
    assertProductDelta(change.path("fieldsDeleted").path(0), "oldValue", fixture.first().getId());
  }

  // Other tests write change events throughout, so the server never goes quiet: the alert's own
  // first tick is waited out, and each check then catches up past the events written so far.
  private static EventSubscription watchSettledProduct(DataProduct product, String endpoint)
      throws Exception {
    var alert = watchProduct(product, endpoint);
    QuietAlert.awaitScheduledTickIsOver(alert);
    return alert;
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
      String table = ns.prefix("orders");
      EventSubscription alert =
          AlertFixtures.tableAlert(
              ns,
              "routes_by_query",
              null,
              List.of(routedTo(receiver, "a"), routedTo(receiver, "b"), routedTo(receiver, "a")),
              table);
      QuietAlert.awaitScheduledTickIsOver(alert);

      DirectTick.runUntilPast(
          alert, FixtureEvents.insert(List.of(ownSample("table created", table))));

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
      String table = ns.prefix("orders");
      EventSubscription alert = webhookTableAlert(ns, "switched_back_on", receiver, table);
      QuietAlert.awaitScheduledTickIsOver(alert);
      EventSubscriptionService alerts = SdkClients.adminClient().eventSubscriptions();
      alerts.patch(alert.getId(), JsonUtils.readTree(SWITCH_OFF));
      long writtenWhileOff = FixtureEvents.insert(List.of(ownSample("table created", table)));

      assertTrue(
          AlertFixtures.offsetOf(alert.getId())
              < Entity.getCollectionDAO().changeEventDAO().getLatestOffset(),
          "the position row stays behind the events written while the alert is off");
      assertNothingPending(alert);

      alerts.patch(alert.getId(), JsonUtils.readTree(SWITCH_ON));
      QuietAlert.awaitScheduledTickIsOver(alert);
      DirectTick.runUntilPast(alert, writtenWhileOff);
      assertEquals(0, receiver.received().size(), "nothing from while it was off");

      DirectTick.runUntilPast(
          alert, FixtureEvents.insert(List.of(ownSample("table columns changed", table))));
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
      String table = ns.prefix("orders");
      EventSubscription alert = createdSwitchedOff(ns, "created_off", receiver, table);
      assertNothingPending(alert);
      assertNull(AlertFixtures.position(alert.getId()), "a read writes no position");

      writePositionAtTheLatestOffset(alert);
      long writtenWhileOff = FixtureEvents.insert(List.of(ownSample("table created", table)));
      assertNothingPending(alert);

      SdkClients.adminClient()
          .eventSubscriptions()
          .patch(alert.getId(), JsonUtils.readTree(SWITCH_ON));
      QuietAlert.awaitScheduledTickIsOver(alert);
      DirectTick.runUntilPast(alert, writtenWhileOff);
      assertEquals(0, receiver.received().size(), "nothing from before it was switched on");

      DirectTick.runUntilPast(
          alert, FixtureEvents.insert(List.of(ownSample("table columns changed", table))));
      assertEquals(1, receiver.received().size(), "and what happens once it is on");
      assertRunning(alert);
    }
  }

  @Test
  void editOfAnAlertThatStaysOnKeepsWhatItHasNotSentYet(TestNamespace ns) throws Exception {
    try (RecordingReceiver receiver = new RecordingReceiver()) {
      String table = ns.prefix("orders");
      EventSubscription alert = webhookTableAlert(ns, "edited_while_on", receiver, table);
      QuietAlert.awaitScheduledTickIsOver(alert);
      long inserted = FixtureEvents.insert(List.of(ownSample("table created", table)));

      SdkClients.adminClient()
          .eventSubscriptions()
          .patch(alert.getId(), JsonUtils.readTree(DESCRIBE));
      QuietAlert.awaitScheduledTickIsOver(alert);
      DirectTick.runUntilPast(alert, inserted);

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
      TestNamespace ns, String name, RecordingReceiver receiver, String tableFqn) {
    CreateEventSubscription request =
        new CreateEventSubscription()
            .withName(ns.prefix(name))
            .withAlertType(AlertType.NOTIFICATION)
            .withResources(List.of(Entity.TABLE))
            .withInput(AlertFixtures.onlyTables(List.of(tableFqn)))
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
      TestNamespace ns, String name, RecordingReceiver receiver, String tableFqn) {
    return AlertFixtures.tableAlert(
        ns,
        name,
        null,
        List.of(AlertFixtures.external(WEBHOOK, receiver.url("/webhook"))),
        tableFqn);
  }

  private static String ownSample(String label, String fqn) {
    return FixtureEvents.ownEvent(JsonUtils.pojoToJson(SampleEvents.events().get(label)), fqn);
  }

  // A conversation event with an id of its own, about the table tableFqn.
  private static String ownConversation(String event, String tableFqn) {
    ObjectNode node = (ObjectNode) JsonUtils.readTree(event);
    ObjectNode conversation = (ObjectNode) JsonUtils.readTree(node.get("entity").asText());
    conversation.put("about", "<#E::table::" + tableFqn + ">");
    ((ObjectNode) conversation.get("entityRef")).put("fullyQualifiedName", tableFqn);
    node.put("id", UUID.randomUUID().toString());
    node.put("timestamp", System.currentTimeMillis());
    node.put("entity", conversation.toString());
    return node.toString();
  }

  private static long sendsOf(RecordingReceiver receiver, String eventId) {
    return receiver.received().stream().filter(sent -> sent.body().contains(eventId)).count();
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

  private static EventSubscription createWorkedExample(
      TestNamespace ns, String endpoint, List<String> ownEntities) {
    AlertFilteringInput triggers =
        new AlertFilteringInput()
            .withFilters(List.of(AlertFixtures.onlyEntities(ownEntities)))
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
