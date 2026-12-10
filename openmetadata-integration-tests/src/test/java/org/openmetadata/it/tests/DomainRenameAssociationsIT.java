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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.sdk.client.OpenMetadataClient;

/**
 * What a domain rename keeps: its assets, data products and subdomains point at
 * the new name, and its owners and experts stay, across consecutive renames.
 * Renaming a subdomain leaves its parent alone and moves its own children.
 * The Domains page's rename (DomainDetailsHeader.browser.test.tsx) relies on
 * these.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class DomainRenameAssociationsIT {

  private static final String OWNERS_AND_EXPERTS = "owners,experts";

  @Test
  void aRenamedDomainKeepsItsAssetsOwnersExpertsSubdomainsAndDataProducts(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final User owner = SharedEntities.get().USER1;
    final User expert = SharedEntities.get().USER2;
    final Domain domain =
        client
            .domains()
            .create(
                createDomain("rename_all_" + ns.shortPrefix(), null)
                    .withOwners(List.of(userRef(owner)))
                    .withExperts(List.of(expert.getName())));
    final Table table = createTableIn(client, ns, domain);
    final Domain sub = client.domains().create(createDomain("sub", domain.getFullyQualifiedName()));
    final DataProduct dataProduct = createDataProductIn(client, ns, domain);

    for (final String newName :
        List.of("renamed_once_" + ns.shortPrefix(), "renamed_twice_" + ns.shortPrefix())) {
      final Domain renamed = rename(client, domain.getId(), newName);

      assertEquals(newName, renamed.getFullyQualifiedName());
      assertEquals(List.of(owner.getId()), ids(renamed.getOwners()));
      assertEquals(List.of(expert.getId()), ids(renamed.getExperts()));
      assertEquals(
          List.of(newName),
          fqns(client.tables().get(table.getId().toString(), "domains").getDomains()));
      assertEquals(
          List.of(newName),
          fqns(client.dataProducts().get(dataProduct.getId().toString(), "domains").getDomains()));
      assertEquals(
          newName + ".sub", client.domains().get(sub.getId().toString()).getFullyQualifiedName());
    }
  }

  @Test
  void aRenamedSubdomainLeavesItsParentAndMovesItsChildren(TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final Domain parent = client.domains().create(createDomain("parent_" + ns.shortPrefix(), null));
    final Domain sub = client.domains().create(createDomain("sub", parent.getFullyQualifiedName()));
    final Domain nested =
        client.domains().create(createDomain("nested", sub.getFullyQualifiedName()));

    rename(client, sub.getId(), "sub_renamed");

    final Domain parentAfter = client.domains().get(parent.getId().toString());
    final Domain nestedAfter = client.domains().get(nested.getId().toString(), "parent");
    final String renamedFqn = parent.getFullyQualifiedName() + ".sub_renamed";
    assertEquals(parent.getFullyQualifiedName(), parentAfter.getFullyQualifiedName());
    assertEquals(renamedFqn + ".nested", nestedAfter.getFullyQualifiedName());
    assertEquals(renamedFqn, nestedAfter.getParent().getFullyQualifiedName());
  }

  private static CreateDomain createDomain(final String name, final String parent) {
    return new CreateDomain()
        .withName(name)
        .withDomainType(DomainType.AGGREGATE)
        .withDescription("Domain kept across renames")
        .withParent(parent);
  }

  private static Domain rename(final OpenMetadataClient client, final UUID id, final String name) {
    final Domain domain = client.domains().get(id.toString(), OWNERS_AND_EXPERTS);
    domain.setName(name);
    client.domains().update(id.toString(), domain);

    return client.domains().get(id.toString(), OWNERS_AND_EXPERTS);
  }

  private static Table createTableIn(
      final OpenMetadataClient client, final TestNamespace ns, final Domain domain) {
    final DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));

    return client
        .tables()
        .create(
            new CreateTable()
                .withName("renamed_domain_asset")
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.INT)))
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private static DataProduct createDataProductIn(
      final OpenMetadataClient client, final TestNamespace ns, final Domain domain) {
    return client
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName("dp_" + ns.shortPrefix())
                .withDescription("Data product kept across renames")
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private static EntityReference userRef(final User user) {
    return new EntityReference().withId(user.getId()).withType("user");
  }

  private static List<UUID> ids(final List<EntityReference> refs) {
    return refs.stream().map(EntityReference::getId).toList();
  }

  private static List<String> fqns(final List<EntityReference> refs) {
    return refs.stream().map(EntityReference::getFullyQualifiedName).toList();
  }
}
