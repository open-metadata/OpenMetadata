/*
 *  Copyright 2021 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.type.TypeReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.CreateBot;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.Bot;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.fluent.Databases;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * Verifies that domain-scoped bots polling {@code GET /v1/events} only receive events for entities
 * they can read via {@code VIEW_BASIC}, including entities inheriting domains from a service and
 * hard-deleted entities.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class ChangeEventDomainAccessIT {

  private static final String EVENTS_PATH = "/v1/events";

  @Test
  void domainScopedBotReceivesOnlyOwnDomainEvents(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Domain domainA = createDomain(admin, ns, "domain_a");
    Domain domainB = createDomain(admin, ns, "domain_b");

    Table tableA = createDomainTable(admin, ns, "a", domainA);
    Table tableB = createDomainTable(admin, ns, "b", domainB);

    BotHolder botA = createDomainBot(admin, ns, domainA);
    try {
      assertEquals(tableA.getId(), botA.client().tables().get(tableA.getId()).getId());
      assertThrows(ForbiddenException.class, () -> botA.client().tables().get(tableB.getId()));

      long updateSince = System.currentTimeMillis();
      admin.tables().update(tableA.getId(), tableA.withDescription("updated in domain A"));
      admin.tables().update(tableB.getId(), tableB.withDescription("updated in domain B"));

      awaitEventIds(
          admin, null, "table", null, updateSince, Set.of(tableA.getId(), tableB.getId()));

      List<ChangeEvent> botUpdateEvents =
          collectAllPages(botA.client(), "table", "table", null, updateSince);
      Set<UUID> botUpdateIds =
          botUpdateEvents.stream().map(ChangeEvent::getEntityId).collect(Collectors.toSet());
      assertTrue(botUpdateIds.contains(tableA.getId()), "bot-a should see domain-a update event");
      assertFalse(botUpdateIds.contains(tableB.getId()), "bot-a must not see domain-b event");

      long deleteSince = System.currentTimeMillis();
      Map<String, String> hardDelete = Map.of("hardDelete", "true", "recursive", "true");
      admin.tables().delete(tableA.getId().toString(), hardDelete);
      admin.tables().delete(tableB.getId().toString(), hardDelete);

      awaitEventIds(
          admin, null, null, "table", deleteSince, Set.of(tableA.getId(), tableB.getId()));

      List<ChangeEvent> botDeleteEvents =
          collectAllPages(botA.client(), null, null, "table", deleteSince);
      Set<UUID> botDeleteIds =
          botDeleteEvents.stream().map(ChangeEvent::getEntityId).collect(Collectors.toSet());
      assertTrue(botDeleteIds.contains(tableA.getId()), "bot-a should see domain-a delete event");
      assertFalse(botDeleteIds.contains(tableB.getId()), "bot-a must not see domain-b delete");
    } finally {
      admin.bots().delete(botA.bot().getId().toString());
    }
  }

  @Test
  void unscopedBotKeepsEveryEventOfAHardDeletedEntity(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Domain domain = createDomain(admin, ns, "unscoped");
    long since = System.currentTimeMillis();
    Table table = createDomainTable(admin, ns, "unscoped", domain);
    admin.tables().update(table.getId(), table.withDescription("updated before delete"));
    admin
        .tables()
        .delete(table.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
    awaitEventIds(admin, "table", "table", "table", since, Set.of(table.getId()));

    Set<EventType> seen =
        eventTypesOf(
            collectAllPages(SdkClients.ingestionBotClient(), "table", "table", "table", since),
            table.getId());

    assertEquals(
        Set.of(EventType.ENTITY_CREATED, EventType.ENTITY_UPDATED, EventType.ENTITY_DELETED),
        seen,
        "a bot no rule can refuse reads the stream as it is");
  }

  @Test
  void domainScopedBotSeesOnlyTheDeleteEventOfItsOwnHardDeletedEntity(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Domain domainA = createDomain(admin, ns, "hist_a");
    Domain domainB = createDomain(admin, ns, "hist_b");
    long since = System.currentTimeMillis();
    Table tableA = createDomainTable(admin, ns, "hist_a", domainA);
    Table tableB = createDomainTable(admin, ns, "hist_b", domainB);
    BotHolder botA = createDomainBot(admin, ns, domainA);
    try {
      // A follow event stores the table without its domains.
      admin
          .getHttpClient()
          .execute(
              HttpMethod.PUT,
              "/v1/tables/" + tableB.getId() + "/followers",
              botA.bot().getBotUser().getId(),
              ChangeEvent.class);
      Map<String, String> hardDelete = Map.of("hardDelete", "true", "recursive", "true");
      admin.tables().delete(tableA.getId().toString(), hardDelete);
      admin.tables().delete(tableB.getId().toString(), hardDelete);
      awaitEventIds(admin, "table", null, "table", since, Set.of(tableA.getId(), tableB.getId()));

      List<ChangeEvent> events = collectAllPages(botA.client(), "table", null, "table", since);

      assertEquals(
          Set.of(EventType.ENTITY_DELETED),
          eventTypesOf(events, tableA.getId()),
          "only the delete event carries a full copy to judge a deleted entity on");
      assertTrue(
          eventTypesOf(events, tableB.getId()).isEmpty(), "bot-a must not see domain-b history");
    } finally {
      admin.bots().delete(botA.bot().getId().toString());
    }
  }

  private static Set<EventType> eventTypesOf(List<ChangeEvent> events, UUID entityId) {
    return events.stream()
        .filter(event -> entityId.equals(event.getEntityId()))
        .map(ChangeEvent::getEventType)
        .collect(Collectors.toSet());
  }

  private record BotHolder(Bot bot, OpenMetadataClient client) {}

  private static Domain createDomain(OpenMetadataClient admin, TestNamespace ns, String suffix) {
    return ns.trackRoot(
        Entity.DOMAIN,
        admin
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix(suffix))
                    .withDomainType(DomainType.AGGREGATE)
                    .withDescription("Event visibility test domain " + suffix)));
  }

  private static Table createDomainTable(
      OpenMetadataClient admin, TestNamespace ns, String suffix, Domain domain) {
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    admin
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/domains/" + domain.getFullyQualifiedName() + "/assets/add",
            new BulkAssets().withAssets(List.of(service.getEntityReference())),
            Void.class);

    Database database =
        Databases.create()
            .name(ns.prefix("db_" + suffix))
            .in(service.getFullyQualifiedName())
            .execute();
    DatabaseSchema schema = DatabaseSchemaTestFactory.create(ns, database.getFullyQualifiedName());
    return admin
        .tables()
        .create(
            new CreateTable()
                .withName(ns.prefix("tbl_" + suffix))
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(
                    List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT))));
  }

  private static BotHolder createDomainBot(
      OpenMetadataClient admin, TestNamespace ns, Domain domain) {
    Role domainOnlyRole = admin.roles().getByName("DomainOnlyAccessRole");
    String name = ns.shortPrefix("evt_bot_" + UUID.randomUUID().toString().substring(0, 6));
    AuthenticationMechanism auth =
        new AuthenticationMechanism()
            .withAuthType(AuthenticationMechanism.AuthType.JWT)
            .withConfig(new JWTAuthMechanism().withJWTTokenExpiry(JWTTokenExpiry.Unlimited));
    User botUser =
        ns.trackRoot(
            Entity.USER,
            admin
                .users()
                .create(
                    new CreateUser()
                        .withName(name + "_user")
                        .withEmail(name + "@example.com")
                        .withIsBot(true)
                        .withRoles(List.of(domainOnlyRole.getId()))
                        .withDomains(List.of(domain.getFullyQualifiedName()))
                        .withAuthenticationMechanism(auth)));
    Bot bot =
        admin
            .bots()
            .create(
                new CreateBot()
                    .withName(name)
                    .withDescription("Domain-scoped bot for event feed IT")
                    .withBotUser(botUser.getName()));
    JWTAuthMechanism token = admin.users().generateToken(botUser.getId(), JWTTokenExpiry.Seven);
    OpenMetadataClient botClient =
        new OpenMetadataClient(
            OpenMetadataConfig.builder()
                .serverUrl(SdkClients.baseUrl())
                .accessToken(token.getJWTToken())
                .build());
    return new BotHolder(bot, botClient);
  }

  private static void awaitEventIds(
      OpenMetadataClient admin,
      String entityCreated,
      String entityUpdated,
      String entityDeleted,
      long since,
      Set<UUID> expectedIds) {
    Awaitility.await("Wait for expected change events")
        .pollDelay(Duration.ofMillis(100))
        .pollInterval(Duration.ofMillis(500))
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(
            () -> {
              Set<UUID> seen =
                  collectAllPages(admin, entityCreated, entityUpdated, entityDeleted, since)
                      .stream()
                      .map(ChangeEvent::getEntityId)
                      .collect(Collectors.toSet());
              assertTrue(seen.containsAll(expectedIds), "Expected events were not recorded yet");
            });
  }

  private static List<ChangeEvent> collectAllPages(
      OpenMetadataClient client,
      String entityCreated,
      String entityUpdated,
      String entityDeleted,
      long since) {
    List<ChangeEvent> all = new ArrayList<>();
    String after = null;
    for (int page = 0; page < 20; page++) {
      Map<String, String> params = new HashMap<>();
      if (entityCreated != null) {
        params.put("entityCreated", entityCreated);
      }
      if (entityUpdated != null) {
        params.put("entityUpdated", entityUpdated);
      }
      if (entityDeleted != null) {
        params.put("entityDeleted", entityDeleted);
      }
      params.put("timestamp", Long.toString(since));
      params.put("limit", "200");
      if (after != null) {
        params.put("after", after);
      }
      String json =
          client
              .getHttpClient()
              .executeForString(
                  HttpMethod.GET,
                  EVENTS_PATH,
                  null,
                  RequestOptions.builder().queryParams(params).build());
      ListResponse<ChangeEvent> response =
          JsonUtils.readValue(json, new TypeReference<ListResponse<ChangeEvent>>() {});
      if (response != null && response.getData() != null) {
        all.addAll(response.getData());
      }
      after =
          response != null && response.getPaging() != null ? response.getPaging().getAfter() : null;
      if (after == null) {
        break;
      }
    }
    return all;
  }
}
