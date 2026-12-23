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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Answers.CALLS_REAL_METHODS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO;
import org.openmetadata.service.jdbi3.SearchReindexDAOs.SearchIndexRetryQueueDAO.SearchIndexRetryRecord;

/**
 * A domain rename or delete rewrites the copies of the domain in place. Data contracts are indexed
 * outside the global alias, so each of those requests has to name their index too, and a delete the
 * engine did not take has to be stored for a retry. What the engine then holds is checked in {@code
 * DataContractSearchDomainMoveIT}.
 */
class SearchRepositoryDataContractDomainTest {
  private static final String CONTRACTS = "cluster_data_contract_search_index";
  private static final String STAGED_CONTRACTS = "cluster_data_contract_search_index_staged";

  private final Domain finance =
      new Domain()
          .withId(UUID.randomUUID())
          .withName("finance")
          .withDisplayName("Finance")
          .withFullyQualifiedName("finance");

  private SearchClient engine;
  private SearchIndexRetryQueueDAO queue;
  private SearchRepository search;
  private IndexMapping domainIndex;

  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() throws Exception {
    Entity.registerEntity(Domain.class, Entity.DOMAIN, mock(EntityRepository.class));
    engine = mock(SearchClient.class);
    when(engine.isClientAvailable()).thenReturn(true);
    queue = mock(SearchIndexRetryQueueDAO.class, CALLS_REAL_METHODS);
    when(queue.readLockedRecord(any(), any()))
        .thenReturn(new SearchIndexRetryRecord("", "", null, "PENDING", "", 0, null));
    final CollectionDAO collectionDAO = mock(CollectionDAO.class);
    when(collectionDAO.searchIndexRetryQueueDAO()).thenReturn(queue);
    Entity.setCollectionDAO(collectionDAO);
    search = RecordingSearchRepository.over(engine);
    domainIndex = search.getIndexMapping(Entity.DOMAIN);
  }

  @AfterEach
  void tearDown() {
    Entity.cleanup();
  }

  @Test
  void aDomainRenameReachesTheContractIndexAndItsStagedCopy() {
    search.registerStagedIndex(Entity.DATA_CONTRACT, STAGED_CONTRACTS);

    assertEquals(
        Set.of("cluster_all", CONTRACTS, STAGED_CONTRACTS),
        Set.copyOf(search.getDomainAssetWriteFanoutTargets()));
  }

  @Test
  void aDomainDeleteStripsTheDomainFromTheContractIndexAndItsStagedCopy() throws Exception {
    search.registerStagedIndex(Entity.DATA_CONTRACT, STAGED_CONTRACTS);

    search.deleteOrUpdateChildren(finance, domainIndex);

    verifyStripped(List.of(CONTRACTS, STAGED_CONTRACTS));
  }

  @Test
  void aStripTheEngineRefusedIsStoredForRetryAndTheDataProductsAreStillDeleted() throws Exception {
    doThrow(new IOException("engine unavailable"))
        .when(engine)
        .updateChildren(eq(List.of(CONTRACTS)), eq("domains.id"), anyList(), any(Pair.class));

    search.deleteOrUpdateChildren(finance, domainIndex);

    assertEquals("removeDomainFromDataContractIndex: engine unavailable", storedReasonOfTheStrip());
    verify(engine)
        .deleteEntityByFields(
            anyList(), eq(List.of(new ImmutablePair<>("domain.id", finance.getId().toString()))));
  }

  @Test
  void aStripWithoutASearchClientIsStoredForRetryWithoutBeingSent() throws Exception {
    when(engine.isClientAvailable()).thenReturn(false);

    search.deleteOrUpdateChildren(finance, domainIndex);

    assertEquals(
        "removeDomainFromDataContractIndex: Search client unavailable", storedReasonOfTheStrip());
    verify(engine, never())
        .updateChildren(eq(List.of(CONTRACTS)), anyString(), anyList(), any(Pair.class));
  }

  @Test
  void aFailedDataProductDeleteDoesNotKeepTheDomainOnTheContracts() throws Exception {
    doThrow(new IOException("data product delete failed"))
        .when(engine)
        .deleteEntityByFields(anyList(), anyList());

    assertThrows(IOException.class, () -> search.deleteOrUpdateChildren(finance, domainIndex));

    verifyStripped(List.of(CONTRACTS));
  }

  private void verifyStripped(final List<String> indexes) throws IOException {
    final String domainId = finance.getId().toString();
    verify(engine)
        .updateChildren(
            indexes,
            "domains.id",
            List.of(domainId),
            new ImmutablePair<>(
                SearchClient.REMOVE_DOMAINS_CHILDREN_SCRIPT, Map.of("id", domainId)));
  }

  // The row names the deleted domain in place of a contract, which is how the worker tells it
  // apart.
  private String storedReasonOfTheStrip() {
    final ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
    verify(queue)
        .saveEnqueuedReason(
            eq(""), eq(finance.getId().toString()), eq(Entity.DATA_CONTRACT), reason.capture());
    return reason.getValue();
  }
}
