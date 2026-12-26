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

package org.openmetadata.it.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.search.DataContractSearchFixtures.CONTRACT_INDEX;
import static org.openmetadata.it.search.DataContractSearchFixtures.INDEXED_WITHIN;
import static org.openmetadata.it.search.DataContractSearchFixtures.POLL_INTERVAL;
import static org.openmetadata.it.search.DataContractSearchFixtures.assertFound;
import static org.openmetadata.it.search.DataContractSearchFixtures.awaitFound;
import static org.openmetadata.it.search.DataContractSearchFixtures.contractFor;
import static org.openmetadata.it.search.DataContractSearchFixtures.contractsOf;
import static org.openmetadata.it.search.DataContractSearchFixtures.domainOnlyMember;
import static org.openmetadata.it.search.DataContractSearchFixtures.hitNames;
import static org.openmetadata.it.search.DataContractSearchFixtures.namesOf;
import static org.openmetadata.it.search.DataContractSearchFixtures.schemaIn;
import static org.openmetadata.it.search.DataContractSearchFixtures.search;
import static org.openmetadata.it.search.DataContractSearchFixtures.table;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.util.RbacPreferencesFixture;
import org.openmetadata.it.util.RestrictedCallers;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.search.TopHits;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * With search enforcement on, every search endpoint shows a domain-only user the data contracts of
 * their own domain and of no domain, and neither shows nor counts another domain's, whether the
 * governed table holds that domain itself or inherits it (#39191). How contracts keep up with
 * domain changes is in {@link DataContractSearchDomainMoveIT}.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
@ResourceLock(value = SharedResourceLocks.SEARCH_SETTINGS, mode = ResourceAccessMode.READ_WRITE)
class DataContractSearchDomainAccessIT {
  private static final String NAME_FIELD = "name.keyword";

  private Runnable restoreEnforcement;
  private Domain ownDomain;
  private Table ownTable;
  private DataContract own;
  private DataContract domainless;
  private DataContract foreign;
  private DataContract inherited;
  private OpenMetadataClient member;

  @BeforeAll
  static void requireHarnessSignedTokens() {
    DataContractSearchFixtures.requireHarnessSignedTokens();
  }

  @BeforeEach
  void createContractsInAndOutsideTheMembersDomain(final TestNamespace ns) {
    final OpenMetadataClient admin = SdkClients.adminClient();
    restoreEnforcement =
        RbacPreferencesFixture.enforceUntilRestored(admin, RbacPreferencesFixture.Surface.SEARCH);
    ownDomain = RestrictedCallers.domain(ns, "own");
    final Domain otherDomain = RestrictedCallers.domain(ns, "other");
    final DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    ownTable = table(ns, schema, "own", ownDomain);
    own = contractFor(ns, ownTable, "own");
    domainless = contractFor(ns, table(ns, schema, "domainless"), "domainless");
    foreign = contractFor(ns, table(ns, schema, "foreign", otherDomain), "foreign");
    inherited =
        contractFor(ns, table(ns, schemaIn(ns, schema, otherDomain), "inherited"), "inherited");
    member = domainOnlyMember(ns, ownDomain);
    // Every contract is searchable from here on, so one the member misses is hidden, not late.
    awaitFound(admin, ns, own, domainless, foreign, inherited);
  }

  @AfterEach
  void restoreEnforcement() {
    restoreEnforcement.run();
  }

  @Test
  void queriesFindOnlyOwnAndDomainlessContracts(final TestNamespace ns) {
    awaitFound(member, ns, own, domainless);

    final SearchRequest request =
        new SearchRequest()
            .withQuery(contractsOf(ns))
            .withIndex(CONTRACT_INDEX)
            .withFrom(0)
            .withSize(50)
            .withDeleted(false);
    assertFound(search(member, "/v1/search/query", request), own, domainless);
  }

  @Test
  void aggregationsHoldOnlyOwnAndDomainlessContracts(final TestNamespace ns) {
    awaitFound(member, ns, own, domainless);
    final Set<String> visible = namesOf(own, domainless);
    final String names = ns.shortPrefix("dc_.*");

    final RequestOptions options =
        RequestOptions.builder()
            .queryParam("index", CONTRACT_INDEX)
            .queryParam("field", NAME_FIELD)
            .queryParam("value", names)
            .queryParam("size", "50")
            .build();
    assertEquals(visible, bucketKeys(search(member, "/v1/search/aggregate", options)));

    final AggregationRequest request =
        new AggregationRequest()
            .withIndex(CONTRACT_INDEX)
            .withFieldName(NAME_FIELD)
            .withFieldValue(names)
            .withQuery("*")
            .withSize(50)
            .withTopHits(new TopHits().withSize(10));
    assertEquals(visible, bucketKeys(search(member, "/v1/search/aggregate", request)));
  }

  @Test
  void theCsvExportHoldsOnlyOwnAndDomainlessContracts(final TestNamespace ns) {
    awaitFound(member, ns, own, domainless);

    final String csv =
        member
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/search/export",
                null,
                RequestOptions.builder()
                    .queryParam("q", contractsOf(ns))
                    .queryParam("index", CONTRACT_INDEX)
                    .queryParam("size", "50")
                    .build());

    final Set<String> exported =
        Stream.of(own, domainless, foreign, inherited)
            .filter(contract -> csv.contains(contract.getFullyQualifiedName()))
            .map(DataContract::getName)
            .collect(Collectors.toSet());
    assertEquals(namesOf(own, domainless), exported, csv);
  }

  @Test
  void contractsStayOutOfTheirDomainsAssets() {
    final RequestOptions assetsOfOwnDomain =
        RequestOptions.builder()
            .queryParam("q", "*")
            .queryParam("index", "all")
            .queryParam("size", "50")
            .queryParam(
                "query_filter",
                "{\"query\":{\"term\":{\"domains.id\":\"" + ownDomain.getId() + "\"}}}")
            .build();

    Awaitility.await("the table is an asset of domain " + ownDomain.getId())
        .atMost(INDEXED_WITHIN)
        .pollInterval(POLL_INTERVAL)
        .untilAsserted(
            () -> {
              final Set<String> assets =
                  hitNames(search(SdkClients.adminClient(), "/v1/search/query", assetsOfOwnDomain));
              assertTrue(assets.contains(ownTable.getName()), assets::toString);
              assertFalse(assets.contains(own.getName()), assets::toString);
            });
  }

  private static Set<String> bucketKeys(final JsonNode response) {
    final Set<String> keys = new HashSet<>();
    response
        .path("aggregations")
        .forEach(
            aggregation ->
                aggregation
                    .path("buckets")
                    .forEach(bucket -> keys.add(bucket.path("key").asText())));
    return keys;
  }
}
