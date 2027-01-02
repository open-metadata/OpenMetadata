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

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Assumptions;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;

/**
 * Contracts, callers and searches shared by the data contract search ITs
 * ({@code DataContractSearchDomain*IT}).
 */
final class DataContractSearchFixtures {
  static final String CONTRACT_INDEX = "dataContract";
  static final Duration INDEXED_WITHIN = Duration.ofSeconds(60);
  static final Duration POLL_INTERVAL = Duration.ofSeconds(1);
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final RequestOptions JSON_PATCH =
      RequestOptions.builder().header("Content-Type", "application/json-patch+json").build();

  private DataContractSearchFixtures() {}

  static void requireHarnessSignedTokens() {
    Assumptions.assumeTrue(
        !OssTestServer.isExternalMode(),
        "Signs test user tokens with the harness key, which a deployed cluster rejects");
  }

  /** The caller of #39191: a member of a Group team in {@code domain}, confined by its roles. */
  static OpenMetadataClient domainOnlyMember(final TestNamespace ns, final Domain domain) {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final List<UUID> roles =
        List.of(
            admin.roles().getByName("DataConsumer").getId(),
            admin.roles().getByName("DomainOnlyAccessRole").getId());
    final Team team =
        ns.trackRoot(
            Entity.TEAM,
            admin
                .teams()
                .create(
                    new CreateTeam()
                        .withName(ns.shortPrefix("team_" + ns.uniqueShortId()))
                        .withTeamType(CreateTeam.TeamType.GROUP)
                        .withDomains(List.of(domain.getFullyQualifiedName()))
                        .withDefaultRoles(roles)));
    final String name = ns.shortPrefix("member_" + ns.uniqueShortId());
    final String email = name + "@test.openmetadata.org";
    final User member =
        admin
            .users()
            .create(
                new CreateUser().withName(name).withEmail(email).withTeams(List.of(team.getId())));
    ns.trackRoot(Entity.USER, member.getId());
    return SdkClients.createClient(email, email, new String[] {});
  }

  static DatabaseSchema schemaIn(
      final TestNamespace ns, final DatabaseSchema sibling, final Domain domain) {
    return SdkClients.adminClient()
        .databaseSchemas()
        .create(
            new CreateDatabaseSchema()
                .withName(ns.shortPrefix("schema"))
                .withDatabase(sibling.getDatabase().getFullyQualifiedName())
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  /** A table in {@code domains}, or with none of its own. */
  static Table table(
      final TestNamespace ns,
      final DatabaseSchema schema,
      final String name,
      final Domain... domains) {
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(ns.shortPrefix(name))
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.INT)))
                .withDomains(Arrays.stream(domains).map(Domain::getFullyQualifiedName).toList()));
  }

  static DataContract contractFor(final TestNamespace ns, final Table table, final String name) {
    final CreateDataContract request =
        new CreateDataContract()
            .withName(ns.shortPrefix("dc_" + name))
            .withDescription("Domain-scoped search contract")
            .withEntity(table.getEntityReference());
    return read(
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.POST, "/v1/dataContracts", json(request)),
        DataContract.class);
  }

  /** Deletes {@code contract} softly, which leaves it searchable among the deleted. */
  static void softDelete(final DataContract contract) {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.DELETE, "/v1/dataContracts/" + contract.getId() + "?hardDelete=false", null);
  }

  /** A data product in {@code domain} with {@code table} among its assets. */
  static DataProduct productWith(final TestNamespace ns, final Domain domain, final Table table) {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final DataProduct product =
        ns.trackRoot(
            Entity.DATA_PRODUCT,
            admin
                .dataProducts()
                .create(
                    new CreateDataProduct()
                        .withName(ns.shortPrefix("product"))
                        .withDescription("Moves its tables between domains")
                        .withDomains(List.of(domain.getFullyQualifiedName()))));
    admin
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/dataProducts/" + product.getFullyQualifiedName() + "/assets/add",
            new BulkAssets().withAssets(List.of(table.getEntityReference())),
            Void.class);
    return product;
  }

  /** Replaces the domains of the {@code collection} entity {@code id}; none clears them. */
  static void moveTo(final String collection, final UUID id, final Domain... domains) {
    final List<EntityReference> references =
        Arrays.stream(domains).map(Domain::getEntityReference).toList();
    patch(
        collection, id, List.of(Map.of("op", "replace", "path", "/domains", "value", references)));
  }

  static void patch(
      final String collection, final UUID id, final List<Map<String, Object>> operations) {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH, "/v1/" + collection + "/" + id, json(operations), JSON_PATCH);
  }

  /** Waits until {@code caller} finds exactly {@code expected} among this test's contracts. */
  static void awaitFound(
      final OpenMetadataClient caller, final TestNamespace ns, final DataContract... expected) {
    awaitFound(caller, ns, false, expected);
  }

  /** As {@link #awaitFound}, among the soft-deleted contracts. */
  static void awaitFoundDeleted(
      final OpenMetadataClient caller, final TestNamespace ns, final DataContract... expected) {
    awaitFound(caller, ns, true, expected);
  }

  private static void awaitFound(
      final OpenMetadataClient caller,
      final TestNamespace ns,
      final boolean deleted,
      final DataContract... expected) {
    final RequestOptions options =
        RequestOptions.builder()
            .queryParam("q", contractsOf(ns))
            .queryParam("index", CONTRACT_INDEX)
            .queryParam("size", "50")
            .queryParam("deleted", String.valueOf(deleted))
            .build();
    Awaitility.await("search finds exactly the contracts " + namesOf(expected))
        .atMost(INDEXED_WITHIN)
        .pollInterval(POLL_INTERVAL)
        .untilAsserted(() -> assertFound(search(caller, "/v1/search/query", options), expected));
  }

  /** The hits and the total, which must not count a contract the caller may not find. */
  static void assertFound(final JsonNode response, final DataContract... expected) {
    assertEquals(namesOf(expected), hitNames(response), response::toString);
    assertEquals(
        expected.length, response.at("/hits/total/value").asInt(), () -> "Total of " + response);
  }

  /** The query matching every contract of this test. */
  static String contractsOf(final TestNamespace ns) {
    return "*" + ns.shortPrefix("dc") + "*";
  }

  static Set<String> namesOf(final DataContract... contracts) {
    return Arrays.stream(contracts).map(DataContract::getName).collect(Collectors.toSet());
  }

  static Set<String> hitNames(final JsonNode response) {
    final Set<String> names = new HashSet<>();
    response.at("/hits/hits").forEach(hit -> names.add(hit.at("/_source/name").asText()));
    return names;
  }

  static JsonNode search(
      final OpenMetadataClient caller, final String path, final RequestOptions options) {
    return tree(caller.getHttpClient().executeForString(HttpMethod.GET, path, null, options));
  }

  static JsonNode search(final OpenMetadataClient caller, final String path, final Object body) {
    return tree(caller.getHttpClient().executeForString(HttpMethod.POST, path, json(body)));
  }

  static JsonNode tree(final String json) {
    return read(json, JsonNode.class);
  }

  private static <T> T read(final String json, final Class<T> type) {
    try {
      return MAPPER.readValue(json, type);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Not a " + type.getSimpleName() + ": " + json, e);
    }
  }

  private static String json(final Object value) {
    try {
      return MAPPER.writeValueAsString(value);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Could not write " + value, e);
    }
  }
}
