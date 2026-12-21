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

package org.openmetadata.it.tests;

import static org.openmetadata.it.tests.NearestInheritedSearchAssertions.DOMAINS;
import static org.openmetadata.it.tests.NearestInheritedSearchAssertions.OWNERS;

import java.util.List;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;
import org.openmetadata.service.Entity;

/**
 * Entities and API reads shared by the nearest-inherited-value integration tests
 * ({@code NearestInherited*ValuePropagationIT}).
 */
final class NearestInheritedFixtures {

  private NearestInheritedFixtures() {}

  static EntityReference createOwner(final TestNamespace ns, final String name) {
    return UserTestFactory.createUser(ns, name).getEntityReference();
  }

  static Database createDatabase(
      final OpenMetadataClient client,
      final TestNamespace ns,
      final DatabaseService service,
      final String name,
      final List<String> domains) {
    return client
        .databases()
        .create(
            new CreateDatabase()
                .withName(ns.shortPrefix(name))
                .withService(service.getFullyQualifiedName())
                .withDomains(domains));
  }

  static DatabaseSchema createSchema(
      final OpenMetadataClient client,
      final TestNamespace ns,
      final Database database,
      final String name,
      final List<EntityReference> owners,
      final List<String> domains) {
    return client
        .databaseSchemas()
        .create(
            new CreateDatabaseSchema()
                .withName(ns.shortPrefix(name))
                .withDatabase(database.getFullyQualifiedName())
                .withOwners(owners)
                .withDomains(domains));
  }

  static Table createTable(
      final OpenMetadataClient client,
      final TestNamespace ns,
      final DatabaseSchema schema,
      final String name) {
    return client
        .tables()
        .create(
            new CreateTable()
                .withName(ns.shortPrefix(name))
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(List.of(ColumnBuilder.of("id", "BIGINT").build())));
  }

  static DataProduct createDataProduct(
      final OpenMetadataClient client,
      final TestNamespace ns,
      final String name,
      final Domain domain) {
    return client
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(ns.shortPrefix(name))
                .withDescription("Nearest inherited value propagation")
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  // A table that holds the domain itself and is an asset of the data product.
  static Table createTableInDataProduct(
      final OpenMetadataClient client,
      final TestNamespace ns,
      final DatabaseSchema schema,
      final String name,
      final Domain domain,
      final DataProduct dataProduct) {
    return client
        .tables()
        .create(
            new CreateTable()
                .withName(ns.shortPrefix(name))
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(List.of(ColumnBuilder.of("id", "BIGINT").build()))
                .withDomains(List.of(domain.getFullyQualifiedName()))
                .withDataProducts(List.of(dataProduct.getFullyQualifiedName())));
  }

  static TestCase createTestCase(
      final OpenMetadataClient client,
      final TestNamespace ns,
      final Table table,
      final String name) {
    final CreateTestCase request = new CreateTestCase();
    request.setName(ns.shortPrefix(name));
    request.setEntityLink("<#E::table::" + table.getFullyQualifiedName() + ">");
    request.setTestDefinition("tableRowCountToEqual");
    request.setParameterValues(
        List.of(new TestCaseParameterValue().withName("value").withValue("100")));
    return client.testCases().create(request);
  }

  static Domain createDomain(
      final OpenMetadataClient client, final TestNamespace ns, final String name) {
    return ns.trackRoot(
        Entity.DOMAIN,
        client
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.shortPrefix(name))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("Nearest inherited value propagation")));
  }

  static List<String> apiTableOwners(final OpenMetadataClient client, final Table table) {
    return refIds(client.tables().get(table.getId().toString(), OWNERS).getOwners());
  }

  static List<String> apiTableDomains(final OpenMetadataClient client, final Table table) {
    return refIds(client.tables().get(table.getId().toString(), DOMAINS).getDomains());
  }

  static List<String> apiTestCaseOwners(final OpenMetadataClient client, final TestCase testCase) {
    return refIds(client.testCases().get(testCase.getId().toString(), OWNERS).getOwners());
  }

  static List<String> refIds(final List<EntityReference> refs) {
    return refs == null ? List.of() : refs.stream().map(ref -> ref.getId().toString()).toList();
  }

  static List<String> ids(final EntityReference ref) {
    return List.of(ref.getId().toString());
  }

  static List<String> ids(final Domain domain) {
    return List.of(domain.getId().toString());
  }
}
