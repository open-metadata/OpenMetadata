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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.search.DataContractSearchFixtures.awaitFound;
import static org.openmetadata.it.search.DataContractSearchFixtures.awaitFoundDeleted;
import static org.openmetadata.it.search.DataContractSearchFixtures.contractFor;
import static org.openmetadata.it.search.DataContractSearchFixtures.domainOnlyMember;
import static org.openmetadata.it.search.DataContractSearchFixtures.moveTo;
import static org.openmetadata.it.search.DataContractSearchFixtures.patch;
import static org.openmetadata.it.search.DataContractSearchFixtures.productWith;
import static org.openmetadata.it.search.DataContractSearchFixtures.schemaIn;
import static org.openmetadata.it.search.DataContractSearchFixtures.softDelete;
import static org.openmetadata.it.search.DataContractSearchFixtures.table;
import static org.openmetadata.it.search.DataContractSearchFixtures.tree;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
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
import org.openmetadata.it.util.SearchDocs;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.SqlFailureProbe;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;

/**
 * A data contract is found by the domain of the table it governs, whichever way that domain
 * changes: on the table, on the schema it inherits from, through a data product or a CSV import, by
 * renaming or deleting the domain, or in the retry of a refresh that failed (#39191). Each test
 * starts from a contract the domain-only member cannot find.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
@ResourceLock(value = SharedResourceLocks.SEARCH_SETTINGS, mode = ResourceAccessMode.READ_WRITE)
class DataContractSearchDomainMoveIT {
  private static final String CONTRACT_DOCUMENTS = "data_contract_search_index";
  private static final String CONTRACT_LOOKUP = "from entity_relationship where fromid in";
  private static final String TABLES = "tables";

  private final OpenMetadataClient admin = SdkClients.adminClient();
  private Runnable restoreEnforcement;
  private Domain own;
  private Domain other;
  private DatabaseSchema schema;
  private OpenMetadataClient member;

  @BeforeAll
  static void requireHarnessSignedTokens() {
    DataContractSearchFixtures.requireHarnessSignedTokens();
  }

  @BeforeEach
  void createDomainsAndTheirMember(final TestNamespace ns) {
    restoreEnforcement =
        RbacPreferencesFixture.enforceUntilRestored(admin, RbacPreferencesFixture.Surface.SEARCH);
    own = RestrictedCallers.domain(ns, "own");
    other = RestrictedCallers.domain(ns, "other");
    schema = DatabaseSchemaTestFactory.createSimple(ns);
    member = domainOnlyMember(ns, own);
  }

  @AfterEach
  void restoreEnforcement() {
    restoreEnforcement.run();
  }

  @Test
  void aContractFollowsTheDomainOfItsTable(final TestNamespace ns) {
    final Table orders = table(ns, schema, "orders", other);
    final DataContract contract = contractFor(ns, orders, "orders");
    awaitHiddenFromMember(ns, contract);

    moveTo(TABLES, orders.getId(), own);
    awaitFound(member, ns, contract);

    moveTo(TABLES, orders.getId(), other);
    awaitFound(member, ns);

    moveTo(TABLES, orders.getId());
    awaitFound(member, ns, contract);
  }

  @Test
  void aContractFollowsTheDomainItsTableInherits(final TestNamespace ns) {
    final DatabaseSchema moving = schemaIn(ns, schema, other);
    final DataContract inheriting = contractFor(ns, table(ns, moving, "inheriting"), "inheriting");
    final DataContract overriding =
        contractFor(ns, table(ns, moving, "overriding", other), "overriding");
    awaitHiddenFromMember(ns, inheriting, overriding);

    moveTo("databaseSchemas", moving.getId(), own);

    awaitFound(member, ns, inheriting);
  }

  @Test
  void aSoftDeletedContractFollowsTheDomainOfItsTable(final TestNamespace ns) {
    final Table orders = table(ns, schema, "orders", other);
    final DataContract contract = contractFor(ns, orders, "orders");
    softDelete(contract);
    awaitFoundDeleted(admin, ns, contract);
    awaitFoundDeleted(member, ns);

    moveTo(TABLES, orders.getId(), own);

    awaitFoundDeleted(member, ns, contract);
  }

  @Test
  void aContractFollowsTheDataProductThatMovesItsTable(final TestNamespace ns) {
    final Table orders = table(ns, schema, "orders", other);
    final DataContract contract = contractFor(ns, orders, "orders");
    final DataProduct product = productWith(ns, other, orders);
    awaitHiddenFromMember(ns, contract);

    moveTo("dataProducts", product.getId(), own);

    awaitFound(member, ns, contract);
  }

  /**
   * The refresh of the first attempt cannot look up the table's contracts, which leaves the
   * contract with the old domain, so only the search retry worker can have moved it.
   */
  @Test
  void aSoftDeletedContractFollowsItsTableInTheRetryOfAFailedRefresh(final TestNamespace ns) {
    final Table orders = table(ns, schema, "orders", other);
    final DataContract contract = contractFor(ns, orders, "orders");
    final DataProduct product = productWith(ns, other, orders);
    final OpenMetadataClient formerMember = domainOnlyMember(ns, other);
    softDelete(contract);
    awaitFoundDeleted(formerMember, ns, contract);
    awaitFoundDeleted(member, ns);

    try (SqlFailureProbe contractLookup =
        SqlFailureProbe.forRequests(
            CONTRACT_LOOKUP,
            () -> new IllegalStateException("Injected failure of the contract lookup"),
            statement -> statement.getBinding().toString().contains(Entity.DATA_CONTRACT))) {
      moveTo("dataProducts", product.getId(), own);
      assertTrue(contractLookup.injected(), "The move did not look up the table's contracts");
    }

    awaitFoundDeleted(member, ns, contract);
    awaitFoundDeleted(formerMember, ns);
  }

  @Test
  void aContractFollowsTheCsvImportThatMovesItsTable(final TestNamespace ns) {
    final Table orders = table(ns, schema, "orders", other);
    final DataContract contract = contractFor(ns, orders, "orders");
    awaitHiddenFromMember(ns, contract);

    final String[] exported =
        admin.databaseSchemas().exportCsv(schema.getFullyQualifiedName()).split("\\R");
    final String row =
        Arrays.stream(exported)
            .filter(line -> line.startsWith(orders.getName() + ","))
            .findFirst()
            .orElseThrow(() -> new AssertionError("No row for the table in the export"));
    final String moved = row.replace(other.getFullyQualifiedName(), own.getFullyQualifiedName());
    final JsonNode result =
        tree(
            admin
                .databaseSchemas()
                .importCsv(schema.getFullyQualifiedName(), exported[0] + "\n" + moved, false));
    assertEquals("success", result.path("status").asText(), result::toString);

    awaitFound(member, ns, contract);
  }

  @Test
  void aContractFollowsTheNameOfItsDomain(final TestNamespace ns) {
    final Domain renamed = RestrictedCallers.domain(ns, "before");
    final DataContract contract = contractFor(ns, table(ns, schema, "renamed", renamed), "renamed");
    final DataContract unaffected =
        contractFor(ns, table(ns, schema, "unaffected", other), "unaffected");
    awaitHiddenFromMember(ns, contract, unaffected);
    final String newName = ns.shortPrefix("after");

    patch(
        "domains",
        renamed.getId(),
        List.of(
            Map.of("op", "replace", "path", "/name", "value", newName),
            Map.of("op", "add", "path", "/displayName", "value", "Renamed")));

    SearchDocs.awaitDoc(
        CONTRACT_DOCUMENTS,
        contract.getId(),
        doc ->
            SearchDocs.fieldValues(doc.path("domains"), "fullyQualifiedName").contains(newName)
                && SearchDocs.fieldValues(doc.path("domains"), "displayName").contains("Renamed"));
    final OpenMetadataClient deniedTheNewName =
        RestrictedCallers.of(
                RestrictedCallers.userDenied(
                    ns, "denied", Entity.DATA_CONTRACT, "matchAnyDomain('" + newName + "')"))
            .client();
    awaitFound(deniedTheNewName, ns, unaffected);
  }

  @Test
  void aContractIsLeftInTheDomainsOfItsTableWhenOneIsDeleted(final TestNamespace ns) {
    final Domain deleted = RestrictedCallers.domain(ns, "deleted");
    final DataContract domainless =
        contractFor(ns, table(ns, schema, "domainless", deleted), "domainless");
    final DataContract inheriting =
        contractFor(
            ns, table(ns, schemaIn(ns, schema, other), "inheriting", deleted), "inheriting");
    final OpenMetadataClient memberOfTheSchemasDomain = domainOnlyMember(ns, other);
    awaitHiddenFromMember(ns, domainless, inheriting);
    awaitFound(memberOfTheSchemasDomain, ns);

    admin
        .domains()
        .delete(deleted.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    awaitFound(member, ns, domainless);
    awaitFound(memberOfTheSchemasDomain, ns, domainless, inheriting);
  }

  /** The admin finds the contracts first, so the member's empty result is access, not lag. */
  private void awaitHiddenFromMember(final TestNamespace ns, final DataContract... contracts) {
    awaitFound(admin, ns, contracts);
    awaitFound(member, ns);
  }
}
