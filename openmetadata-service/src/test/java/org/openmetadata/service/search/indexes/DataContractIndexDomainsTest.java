/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.search.indexes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jdbi.v3.core.ConnectionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.search.SearchRepository;

/**
 * A data contract has no domains of its own; its search document takes those of the entity it
 * governs, and a contract whose governed entity cannot be read is not indexed: a document without
 * domains is one every domain-only user can find (#39191).
 */
class DataContractIndexDomainsTest {
  private static final EntityReference FINANCE =
      new EntityReference()
          .withId(UUID.randomUUID())
          .withType(Entity.DOMAIN)
          .withName("finance")
          .withDisplayName("Finance")
          .withFullyQualifiedName("finance");

  private final Table orders =
      new Table().withId(UUID.randomUUID()).withName("orders").withDomains(List.of(FINANCE));
  private final Topic events = new Topic().withId(UUID.randomUUID()).withName("events");
  private final DataContract ordersContract = contractOf(Entity.TABLE, orders.getId());
  private final DataContract eventsContract = contractOf(Entity.TOPIC, events.getId());

  private EntityRepository<Table> tables;

  @BeforeEach
  void setUp() {
    Entity.setSearchRepository(mock(SearchRepository.class));
    tables = registered(Table.class, Entity.TABLE);
    final EntityRepository<Topic> topics = registered(Topic.class, Entity.TOPIC);
    doReturn(List.of(events)).when(topics).get(any(), anyList(), any(), eq(Include.ALL));
  }

  @AfterEach
  void tearDown() {
    Entity.cleanup();
  }

  @Test
  void theDocumentHoldsTheDomainsOfTheGovernedEntity() {
    doReturn(orders).when(tables).get(any(), eq(orders.getId()), any(), eq(Include.ALL), eq(true));

    assertEquals(
        List.of(FINANCE),
        new DataContractIndex(ordersContract).buildSearchIndexDoc().get(Entity.FIELD_DOMAINS));
  }

  @Test
  void theDocumentHoldsThePrefetchedDomainsWithoutReadingTheGovernedEntity() {
    doThrow(new AssertionError("The governed entity was read"))
        .when(tables)
        .get(any(), eq(orders.getId()), any(), eq(Include.ALL), eq(true));

    assertEquals(
        List.of(FINANCE),
        new DataContractIndex(ordersContract)
            .buildSearchIndexDoc(DocBuildContext.withDomains(List.of(FINANCE)))
            .get(Entity.FIELD_DOMAINS));
  }

  @Test
  void aContractWhoseGovernedEntityIsGoneIsNotIndexed() {
    doThrow(EntityNotFoundException.byId(orders.getId().toString()))
        .when(tables)
        .get(any(), eq(orders.getId()), any(), eq(Include.ALL), eq(true));
    final DataContractIndex index = new DataContractIndex(ordersContract);

    assertThrows(EntityNotFoundException.class, index::buildSearchIndexDoc);
  }

  @Test
  void aContractOnATypeContractsCannotGovernIsNotIndexed() {
    final DataContractIndex index =
        new DataContractIndex(contractOf(Entity.USER, UUID.randomUUID()));

    assertThrows(EntityNotFoundException.class, index::buildSearchIndexDoc);
  }

  @Test
  void thePrefetchLeavesOutAContractWhoseGovernedEntityIsGone() {
    final DataContract orphan = contractOf(Entity.TABLE, UUID.randomUUID());
    doReturn(List.of(orders)).when(tables).get(any(), anyList(), any(), eq(Include.ALL));

    assertEquals(
        Map.of(ordersContract.getId(), List.of(FINANCE), eventsContract.getId(), List.of()),
        DataContractIndex.prefetchGovernedEntityDomains(
            List.of(ordersContract, orphan, eventsContract)));
  }

  @Test
  void aTypeThePrefetchCouldNotReadDoesNotStopTheOthers() {
    doThrow(new ConnectionException(new SQLException("connection refused")))
        .when(tables)
        .get(any(), anyList(), any(), eq(Include.ALL));

    assertEquals(
        Map.of(eventsContract.getId(), List.of()),
        DataContractIndex.prefetchGovernedEntityDomains(List.of(ordersContract, eventsContract)));
  }

  private static DataContract contractOf(final String governedType, final UUID governedId) {
    return new DataContract()
        .withId(UUID.randomUUID())
        .withName("contract")
        .withFullyQualifiedName("service.asset.dataContract_contract")
        .withEntity(
            new EntityReference().withId(governedId).withType(governedType).withName("asset"));
  }

  @SuppressWarnings("unchecked")
  private static <T extends EntityInterface<?>> EntityRepository<T> registered(
      final Class<T> clazz, final String type) {
    final EntityRepository<T> repository = mock(EntityRepository.class);
    Entity.registerEntity(clazz, type, repository);
    return repository;
  }
}
