/*
 *  Copyright 2026 Collate.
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

package org.openmetadata.service.resources.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * A domain-scoped bot must only get the change events of entities it could read directly
 * (#40424). Domain lookups are passed in, so no entity registry is needed.
 */
class ChangeEventDomainFilterTest {

  private static final String OWN = "domain-a";
  private static final String SUB = "domain-a.sub";
  private static final String FOREIGN = "domain-b";

  private final Map<UUID, EntityReference> domainsById = new HashMap<>();
  private final Map<UUID, List<EntityReference>> storedDomains = new HashMap<>();
  private final AtomicInteger domainLookups = new AtomicInteger();

  @Test
  @DisplayName("#40424: events of another domain's entities are dropped, own and sub-domain kept")
  void testFiltersEventsByEntityDomain() {
    ChangeEvent own = eventWithBody("own", OWN);
    ChangeEvent sub = eventWithBody("sub", SUB);
    ChangeEvent foreign = eventWithBody("foreign", FOREIGN);
    ChangeEvent domainless = eventWithBody("domainless");

    List<ChangeEvent> visible =
        filter(scopedBot(OWN)).retain(List.of(own, sub, foreign, domainless));

    assertEquals(List.of(own, sub, domainless), visible);
  }

  @Test
  @DisplayName("Event domain ids are resolved when the body has no domains")
  void testUsesEventDomainIdsWhenBodyHasNone() {
    UUID ownId = domain(OWN);
    UUID foreignId = domain(FOREIGN);
    ChangeEvent own = eventWithoutBody().withDomains(List.of(ownId));
    ChangeEvent foreign = eventWithoutBody().withDomains(List.of(foreignId));
    ChangeEvent ownAgain = eventWithoutBody().withDomains(List.of(ownId));

    List<ChangeEvent> visible = filter(scopedBot(OWN)).retain(List.of(own, foreign, ownAgain));

    assertEquals(List.of(own, ownAgain), visible);
    assertEquals(2, domainLookups.get(), "each domain is looked up once per page");
  }

  @Test
  @DisplayName("An event whose domain can't be resolved is dropped")
  void testDropsEventWithUnknownDomainId() {
    ChangeEvent unknown = eventWithoutBody().withDomains(List.of(UUID.randomUUID()));

    assertEquals(List.of(), filter(scopedBot(OWN)).retain(List.of(unknown)));
  }

  @Test
  @DisplayName(
      "With no domains on the event, the stored entity decides, and a missing one hides it")
  void testFallsBackToStoredEntity() {
    ChangeEvent foreign = eventWithoutBody();
    storedDomains.put(foreign.getEntityId(), List.of(ref(FOREIGN)));
    ChangeEvent own = eventWithoutBody();
    storedDomains.put(own.getEntityId(), List.of(ref(OWN)));
    ChangeEvent gone = eventWithoutBody();

    List<ChangeEvent> visible = filter(scopedBot(OWN)).retain(List.of(foreign, own, gone));

    assertEquals(List.of(own), visible);
  }

  @Test
  @DisplayName("Callers that are not domain-scoped get the page unchanged")
  void testLeavesUnscopedCallersAlone() {
    List<ChangeEvent> page = List.of(eventWithBody("foreign", FOREIGN));
    User admin = scopedUser(OWN).withIsAdmin(true);
    User plainBot = new User().withName("ingestion-bot").withIsBot(true).withDomains(List.of());

    assertSame(
        page, ChangeEventDomainFilter.retainAccessible(page, new SubjectContext(admin, null)));
    assertSame(
        page, ChangeEventDomainFilter.retainAccessible(page, new SubjectContext(plainBot, null)));
  }

  @Test
  @DisplayName("Events recorded before a domain was renamed still match the domain's new name")
  void testResolvesRecordedDomainsToCurrentNames() {
    UUID renamedId = domain(OWN);
    Table table =
        new Table()
            .withId(UUID.randomUUID())
            .withName("renamed")
            .withDomains(List.of(ref("domain-a-old").withId(renamedId)));
    ChangeEvent beforeRename =
        eventWithoutBody()
            .withEntityId(table.getId())
            .withDomains(List.of(renamedId))
            .withEntity(JsonUtils.readValue(JsonUtils.pojoToJson(table), Map.class));

    assertEquals(List.of(beforeRename), filter(scopedBot(OWN)).retain(List.of(beforeRename)));
  }

  @Test
  @DisplayName("Domain and data contract events are decided by the stored entity, not the body")
  void testDecidesDomainAndContractEventsByStoredEntity() {
    UUID ownId = domain(OWN);
    ChangeEvent foreignDomain =
        eventWithoutBody().withEntityType(Entity.DOMAIN).withDomains(List.of(ownId));
    storedDomains.put(foreignDomain.getEntityId(), List.of(ref(FOREIGN)));
    ChangeEvent foreignContract = eventWithoutBody().withEntityType(Entity.DATA_CONTRACT);
    storedDomains.put(foreignContract.getEntityId(), List.of(ref(FOREIGN)));
    ChangeEvent ownContract = eventWithoutBody().withEntityType(Entity.DATA_CONTRACT);
    storedDomains.put(ownContract.getEntityId(), List.of(ref(OWN)));

    List<ChangeEvent> visible =
        filter(scopedBot(OWN)).retain(List.of(foreignDomain, foreignContract, ownContract));

    assertEquals(List.of(ownContract), visible);
  }

  @Test
  @DisplayName("A body with domains set to null falls back to the event's domain ids")
  void testNullBodyDomainsFallBackToEventIds() {
    UUID foreignId = domain(FOREIGN);
    ChangeEvent foreign =
        eventWithoutBody()
            .withDomains(List.of(foreignId))
            .withEntity(JsonUtils.readValue("{\"name\":\"t\",\"domains\":null}", Map.class));

    assertEquals(List.of(), filter(scopedBot(OWN)).retain(List.of(foreign)));
  }

  @Test
  @DisplayName("An event whose lookup fails is dropped and the rest of the page is kept")
  void testDropsEventWhoseLookupFails() {
    ChangeEvent broken = eventWithoutBody().withEntityType("noSuchType");
    ChangeEvent own = eventWithBody("own", OWN);
    ChangeEventDomainFilter filter =
        new ChangeEventDomainFilter(
            scopedBot(OWN),
            domainsById::get,
            (type, id) -> {
              throw new IllegalArgumentException("Entity type " + type + " is not registered");
            });

    assertEquals(List.of(own), filter.retain(List.of(broken, own)));
  }

  private ChangeEventDomainFilter filter(SubjectContext subject) {
    return new ChangeEventDomainFilter(
        subject,
        id -> {
          domainLookups.incrementAndGet();
          return domainsById.get(id);
        },
        (type, id) -> {
          List<EntityReference> domains = storedDomains.get(id);
          if (domains == null) {
            throw EntityNotFoundException.byId(id.toString());
          }
          return domains;
        });
  }

  private UUID domain(String fqn) {
    UUID id = UUID.randomUUID();
    domainsById.put(id, ref(fqn).withId(id));
    return id;
  }

  private static ChangeEvent eventWithBody(String tableName, String... domains) {
    Table table =
        new Table()
            .withId(UUID.randomUUID())
            .withName(tableName)
            .withDomains(List.of(domains).stream().map(ChangeEventDomainFilterTest::ref).toList());
    // as ChangeEvents writes it: domain ids on the event, the body as plain JSON once read back
    return eventWithoutBody()
        .withEntityId(table.getId())
        .withDomains(table.getDomains().stream().map(EntityReference::getId).toList())
        .withEntity(JsonUtils.readValue(JsonUtils.pojoToJson(table), Map.class));
  }

  private static ChangeEvent eventWithoutBody() {
    return new ChangeEvent()
        .withId(UUID.randomUUID())
        .withEventType(EventType.ENTITY_UPDATED)
        .withEntityType(Entity.TABLE)
        .withEntityId(UUID.randomUUID());
  }

  private static SubjectContext scopedBot(String... domains) {
    return new SubjectContext(scopedUser(domains).withIsBot(true), null);
  }

  private static User scopedUser(String... domains) {
    return new User()
        .withName("bot-a")
        .withRoles(
            List.of(new EntityReference().withName("DomainOnlyAccessRole").withType(Entity.ROLE)))
        .withDomains(List.of(domains).stream().map(ChangeEventDomainFilterTest::ref).toList());
  }

  private static EntityReference ref(String fqn) {
    return new EntityReference().withFullyQualifiedName(fqn).withType(Entity.DOMAIN);
  }
}
