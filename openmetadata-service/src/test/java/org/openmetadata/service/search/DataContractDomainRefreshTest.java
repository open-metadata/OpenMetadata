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

package org.openmetadata.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Answers.CALLS_REAL_METHODS;
import static org.mockito.Answers.RETURNS_MOCKS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.search.SearchIndexRetryQueue.STATUS_IN_PROGRESS;
import static org.openmetadata.service.search.SearchIndexRetryQueue.STATUS_PENDING;
import static org.openmetadata.service.search.SearchIndexRetryQueue.STATUS_PENDING_RETRY_1;

import java.sql.SQLException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jdbi.v3.core.ConnectionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.RestoreEntityStatics;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipDAO;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipObject;
import org.openmetadata.service.jdbi3.DataContractRepository;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.GovernanceDAOs.DataContractDAO;
import org.openmetadata.service.jdbi3.QueryRepository;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO.SearchIndexRetryRecord;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * A contract's search document holds the domains of the entity it governs. When those change, the
 * document of every contract that takes them has to be written again, at once or by a retry: one
 * left behind stays visible to the domain it left (#39191).
 */
@ExtendWith(RestoreEntityStatics.class)
class DataContractDomainRefreshTest {
  private static final String FINANCE = "finance";
  private static final String SALES = "sales";
  private static final String CLAIM = "claim";
  private static final int MORE_THAN_A_BATCH = QueryRepository.DOMAIN_REINDEX_BATCH_SIZE + 1;

  private final Topic orders = topic("orders");
  private final Map<UUID, DataContract> contracts = new HashMap<>();
  private final Map<String, SearchIndexRetryRecord> queue = new LinkedHashMap<>();
  private Predicate<List<String>> lookupFails = ids -> false;

  private DataContractDAO contractDAO;
  private RecordingSearchRepository search;
  private SearchIndexRetryWorker worker;

  @BeforeEach
  void setUp() throws Exception {
    final CollectionDAO collectionDAO = mock(CollectionDAO.class, RETURNS_MOCKS);
    contractDAO = contractDAO();
    final EntityRelationshipDAO relationshipDAO = relationshipDAO();
    final SearchIndexRetryQueueDAO queueDAO = queueDAO();
    when(collectionDAO.dataContractDAO()).thenReturn(contractDAO);
    when(collectionDAO.relationshipDAO()).thenReturn(relationshipDAO);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queueDAO);
    Entity.setCollectionDAO(collectionDAO);
    final SearchClient engine = mock(SearchClient.class);
    when(engine.isClientAvailable()).thenReturn(true);
    search = RecordingSearchRepository.over(engine);
    Entity.setSearchRepository(search);
    new DataContractRepository(new OpenMetadataApplicationConfig());
    registerTopics();
    worker = new SearchIndexRetryWorker(collectionDAO, search);
  }

  // The walk that every retry makes below an entity stops at 5,000; here it finds nothing below.
  @Test
  void theRetryMovesAContractThatItsWalkDoesNotReach() {
    final DataContract contract = contractOf(orders);
    search.reindexDataContractsForDomainSources(List.of(known(orders)));
    orders.setDomains(List.of(domain(SALES)));
    lookupFails = ids -> true;
    search.reindexDataContractsForDomainSources(List.of(known(orders)));
    assertEquals(Map.of(contract.getId(), List.of(FINANCE)), search.indexedDomains());
    lookupFails = ids -> false;

    worker.processRecord(claim(orders));

    assertEquals(Map.of(contract.getId(), List.of(SALES)), search.indexedDomains());
    assertEquals(Map.of(), queue);
  }

  @Test
  void anUpdateWhoseContractsWereNotReadIsRetriedWithItsDomainChange() {
    final DataContract contract = contractOf(orders);
    orders
        .withVersion(0.2)
        .withDomains(List.of(domain(SALES)))
        .withChangeDescription(
            new ChangeDescription()
                .withPreviousVersion(0.1)
                .withFieldsUpdated(List.of(new FieldChange().withName(Entity.FIELD_DOMAINS))));
    lookupFails = ids -> true;
    search.updateEntityIndex(orders);
    assertEquals(Map.of(), search.indexedDomains());
    lookupFails = ids -> false;

    worker.processRecord(claim(orders));

    assertEquals(Map.of(contract.getId(), List.of(SALES)), search.indexedDomains());
    assertEquals(Map.of(), queue);
  }

  @Test
  void anAssetReindexedWithItsNewDomainsTakesItsContractsAlong() {
    final DataContract contract = contractOf(orders);

    search.updateEntityAndPropagateInheritedDomainsToChildren(known(orders));

    assertEquals(Map.of(contract.getId(), List.of(FINANCE)), search.indexedDomains());
  }

  // Queueing itself again would start its attempts over, and it would never end.
  @Test
  void aRetryThatFailsAgainCountsAnAttemptAndKeepsTheDomainChange() {
    final DataContract contract = contractOf(orders);
    lookupFails = ids -> true;
    search.reindexDataContractsForDomainSources(List.of(known(orders)));

    worker.processRecord(claim(orders));

    final SearchIndexRetryRecord failed = queue.get(orders.getId().toString());
    assertEquals(STATUS_PENDING_RETRY_1, failed.getStatus());
    assertEquals(1, failed.getRetryCount());
    lookupFails = ids -> false;
    worker.processRecord(claim(orders));
    assertEquals(Map.of(contract.getId(), List.of(FINANCE)), search.indexedDomains());
  }

  @Test
  void aBatchThatFailsIsQueuedAndDoesNotStopTheNext() {
    final DataContract contract = contractOf(orders);
    final EntityReference unreadable = known(topic("unreadable"));
    final List<EntityReference> firstBatch =
        Stream.concat(
                Stream.of(unreadable),
                Stream.generate(() -> known(topic("other"))).limit(MORE_THAN_A_BATCH - 2))
            .toList();
    lookupFails = ids -> ids.contains(unreadable.getId().toString());

    search.reindexDataContractsForDomainSources(
        Stream.concat(firstBatch.stream(), Stream.of(known(orders))).toList());

    assertEquals(Map.of(contract.getId(), List.of(FINANCE)), search.indexedDomains());
    assertEquals(
        firstBatch.stream().map(source -> source.getId().toString()).toList(),
        List.copyOf(queue.keySet()));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        Entity.DATABASE_SERVICE,
        Entity.DATABASE,
        Entity.DATABASE_SCHEMA,
        Entity.DASHBOARD_SERVICE,
        Entity.PIPELINE_SERVICE,
        Entity.MESSAGING_SERVICE,
        Entity.SEARCH_SERVICE,
        Entity.MLMODEL_SERVICE,
        Entity.API_SERVICE,
        Entity.API_COLLECTION,
        Entity.STORAGE_SERVICE,
        Entity.DRIVE_SERVICE,
        Entity.DIRECTORY,
        Entity.SPREADSHEET
      })
  void aTypeThatPassesItsDomainsDownRefreshesTheContractsBelowIt(final String type) {
    final DataContract contract = contractOf(orders);
    storedBelow("source", contract);

    search.reindexDataContractsForDomainSources(
        List.of(
            new EntityReference()
                .withId(UUID.randomUUID())
                .withType(type)
                .withFullyQualifiedName("source")));

    assertEquals(Map.of(contract.getId(), List.of(FINANCE)), search.indexedDomains());
  }

  @Test
  void everyContractBelowASourceIsRefreshed() {
    final DataContract[] below =
        IntStream.range(0, MORE_THAN_A_BATCH)
            .mapToObj(ignored -> contractOf(orders))
            .toArray(DataContract[]::new);
    storedBelow("kafka", below);

    search.reindexDataContractsForDomainSources(
        List.of(
            new EntityReference()
                .withId(UUID.randomUUID())
                .withType(Entity.MESSAGING_SERVICE)
                .withFullyQualifiedName("kafka")));

    assertEquals(contracts.keySet(), search.indexedDomains().keySet());
  }

  @Test
  void aSourceKnownOnlyByItsIdIsLookedUpByItsName() {
    final DataContract contract = contractOf(orders);
    final EntityReference schema =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.DATABASE_SCHEMA);
    when(schemas().getReference(schema.getId(), Include.ALL))
        .thenReturn(new EntityReference().withFullyQualifiedName("warehouse.sales.public"));
    storedBelow("warehouse.sales.public", contract);

    search.reindexDataContractsForDomainSources(List.of(schema));

    assertEquals(Set.of(contract.getId()), search.indexedDomains().keySet());
  }

  @Test
  void aSourceDeletedSinceLeavesNothingToRefreshOrRetry() {
    final EntityReference schema =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.DATABASE_SCHEMA);
    when(schemas().getReference(schema.getId(), Include.ALL))
        .thenThrow(EntityNotFoundException.byId(schema.getId().toString()));

    search.reindexDataContractsForDomainSources(List.of(schema));

    assertEquals(Map.of(), search.indexedDomains());
    assertEquals(Map.of(), queue);
  }

  // Contracts are indexed outside the global alias, and a staged index is under no alias at all.
  @Test
  void aDomainRenameIsAlsoSentToTheContractIndexAndItsStagedCopy() {
    search.registerStagedIndex(Entity.DATA_CONTRACT, "cluster_data_contract_staged");

    assertEquals(
        Set.of("cluster_all", "cluster_data_contract_search_index", "cluster_data_contract_staged"),
        Set.copyOf(search.getDomainAssetWriteFanoutTargets()));
  }

  private SearchIndexRetryRecord claim(final Topic queued) {
    final SearchIndexRetryRecord row = queue.get(queued.getId().toString());
    return store(row, row.getFailureReason(), STATUS_IN_PROGRESS, row.getRetryCount(), CLAIM);
  }

  private SearchIndexRetryRecord store(
      final SearchIndexRetryRecord row,
      final String reason,
      final String status,
      final int retryCount,
      final String claimToken) {
    final SearchIndexRetryRecord stored =
        new SearchIndexRetryRecord(
            row.getEntityId(),
            row.getEntityFqn(),
            reason,
            status,
            row.getEntityType(),
            retryCount,
            null,
            claimToken);
    queue.put(row.getEntityId(), stored);
    return stored;
  }

  /** The queue's statements for storing, completing and failing a row, over {@link #queue}. */
  private SearchIndexRetryQueueDAO queueDAO() {
    final SearchIndexRetryQueueDAO dao = mock(SearchIndexRetryQueueDAO.class, CALLS_REAL_METHODS);
    doAnswer(
            call ->
                queue.putIfAbsent(
                    call.getArgument(0),
                    new SearchIndexRetryRecord(
                        call.getArgument(0),
                        call.getArgument(1),
                        null,
                        STATUS_PENDING,
                        call.getArgument(2),
                        0,
                        null)))
        .when(dao)
        .lockOrCreate(any(), any(), any(), any(), anyInt());
    when(dao.readLockedRecord(any(), any()))
        .thenAnswer(call -> queue.get(call.<String>getArgument(0)));
    doAnswer(
            call ->
                store(
                    queue.get(call.<String>getArgument(0)),
                    call.getArgument(3),
                    STATUS_PENDING,
                    0,
                    null))
        .when(dao)
        .saveEnqueuedReason(any(), any(), any(), any());
    when(dao.deleteClaimed(any(), any(), any()))
        .thenAnswer(
            call ->
                isClaimed(call.getArgument(0), call.getArgument(2))
                        && queue.remove(call.<String>getArgument(0)) != null
                    ? 1
                    : 0);
    when(dao.updateFailureAndRetryCount(any(), any(), any(), any(), any()))
        .thenAnswer(
            call -> {
              final SearchIndexRetryRecord row = queue.get(call.<String>getArgument(0));
              final boolean claimed = isClaimed(call.getArgument(0), call.getArgument(4));
              if (claimed) {
                store(row, call.getArgument(2), call.getArgument(3), row.getRetryCount() + 1, null);
              }
              return claimed ? 1 : 0;
            });
    return dao;
  }

  private boolean isClaimed(final String entityId, final String claimToken) {
    return claimToken.equals(queue.get(entityId).getClaimToken());
  }

  private EntityRelationshipDAO relationshipDAO() {
    final EntityRelationshipDAO dao = mock(EntityRelationshipDAO.class);
    when(dao.findToBatch(anyList(), eq(Relationship.CONTAINS.ordinal()), eq(Entity.DATA_CONTRACT)))
        .thenAnswer(
            call -> {
              final List<String> governed = call.getArgument(0);
              if (lookupFails.test(governed)) {
                throw new ConnectionException(new SQLException("connection refused"));
              }
              return contracts.values().stream()
                  .filter(contract -> governed.contains(contract.getEntity().getId().toString()))
                  .map(
                      contract ->
                          EntityRelationshipObject.builder()
                              .toId(contract.getId().toString())
                              .build())
                  .toList();
            });
    return dao;
  }

  private DataContractDAO contractDAO() {
    final DataContractDAO dao = mock(DataContractDAO.class);
    when(dao.findEntitiesByIds(anyList(), eq(Include.ALL)))
        .thenAnswer(
            call -> {
              final List<UUID> ids = call.getArgument(0);
              return ids.stream().map(contracts::get).toList();
            });
    return dao;
  }

  /** Answers the pages of the contracts stored below {@code fqn}. */
  private void storedBelow(final String fqn, final DataContract... below) {
    final List<String> ids =
        IntStream.range(0, below.length)
            .mapToObj(i -> below[i].getId().toString())
            .sorted()
            .toList();
    when(contractDAO.findContractIdsByFqnPrefixAfter(
            eq(FullyQualifiedName.buildHash(fqn) + ".%"), anyString(), anyInt()))
        .thenAnswer(
            call ->
                ids.stream()
                    .filter(id -> id.compareTo(call.getArgument(1)) > 0)
                    .limit(call.<Integer>getArgument(2))
                    .toList());
  }

  private DataContract contractOf(final Topic topic) {
    final UUID id = UUID.randomUUID();
    final DataContract contract =
        new DataContract()
            .withId(id)
            .withName("contract")
            .withFullyQualifiedName(topic.getFullyQualifiedName() + ".dataContract_" + id)
            .withEntity(topic.getEntityReference());
    contracts.put(id, contract);
    return contract;
  }

  /** As a relationship row names an asset: without its FQN. */
  private static EntityReference known(final Topic topic) {
    return new EntityReference().withId(topic.getId()).withType(Entity.TOPIC);
  }

  private static Topic topic(final String name) {
    return new Topic()
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName("kafka." + name)
        .withDomains(List.of(domain(FINANCE)));
  }

  private static EntityReference domain(final String name) {
    return new EntityReference()
        .withId(UUID.randomUUID())
        .withType(Entity.DOMAIN)
        .withName(name)
        .withFullyQualifiedName(name);
  }

  private void registerTopics() {
    final EntityRepository<Topic> topics = registered(Topic.class, Entity.TOPIC);
    when(topics.get(any(), eq(orders.getId()), any())).thenReturn(orders);
    when(topics.get(any(), eq(orders.getId()), any(), eq(Include.ALL), eq(true)))
        .thenReturn(orders);
    when(topics.get(any(), eq(orders.getId()), any(), eq(Include.ALL), eq(false)))
        .thenReturn(orders);
    when(topics.get(any(), anyList(), any(), eq(Include.ALL))).thenReturn(List.of(orders));
    when(topics.getReference(orders.getId(), Include.ALL)).thenReturn(orders.getEntityReference());
    when(topics.isSearchIndexable(any())).thenReturn(true);
    when(topics.getSearchPropagationDescriptors())
        .thenReturn(
            List.of(
                new PropagationDescriptor(
                    Entity.FIELD_DOMAINS,
                    PropagationDescriptor.PropagationType.ENTITY_REFERENCE_LIST,
                    null)));
    registered(Domain.class, Entity.DOMAIN);
  }

  private static EntityRepository<DatabaseSchema> schemas() {
    return registered(DatabaseSchema.class, Entity.DATABASE_SCHEMA);
  }

  @SuppressWarnings("unchecked")
  private static <T extends EntityInterface<?>> EntityRepository<T> registered(
      final Class<T> clazz, final String type) {
    final EntityRepository<T> repository = mock(EntityRepository.class);
    Entity.registerEntity(clazz, type, repository);
    return repository;
  }
}
