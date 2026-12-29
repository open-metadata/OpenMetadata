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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;

/**
 * A rename rewrites the FQNs and FQN hashes of everything under the renamed name. Only the leading
 * prefix may change: a later segment that repeats the renamed name, or contains it, keeps its text.
 * A {@code REPLACE} over the whole value rewrote those segments too, so a term or tag under a
 * repeated name could no longer be found by name, and assets showed a tag that does not exist.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class FqnPrefixRenameIT {

  @Test
  void renamingAGlossary_keepsATermUnderARepeatedNameReachableAndTagged(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String name = ns.shortPrefix("sales");
    Glossary glossary = createGlossary(client, name);
    GlossaryTerm sameName = createTerm(client, glossary, null, name);
    GlossaryTerm leads = createTerm(client, glossary, sameName, "leads");
    Table table =
        createTableTaggedWith(
            client, ns, leads.getFullyQualifiedName(), TagLabel.TagSource.GLOSSARY);

    String renamed = ns.shortPrefix("revenue");
    glossary.setName(renamed);
    client.glossaries().update(glossary.getId().toString(), glossary);

    String expected = renamed + "." + name + ".leads";
    assertEquals(leads.getId(), client.glossaryTerms().getByName(expected).getId());
    assertEquals(List.of(expected), tagsOf(client, table));
  }

  @Test
  void renamingAGlossary_leavesALaterSegmentThatContainsTheNameAlone(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String name = ns.shortPrefix("sales");
    Glossary glossary = createGlossary(client, name);
    GlossaryTerm preSales = createTerm(client, glossary, null, "pre" + name);
    GlossaryTerm leads = createTerm(client, glossary, preSales, "leads");
    Table table =
        createTableTaggedWith(
            client, ns, leads.getFullyQualifiedName(), TagLabel.TagSource.GLOSSARY);

    String renamed = ns.shortPrefix("revenue");
    glossary.setName(renamed);
    client.glossaries().update(glossary.getId().toString(), glossary);

    String expected = renamed + ".pre" + name + ".leads";
    assertEquals(leads.getId(), client.glossaryTerms().getByName(expected).getId());
    assertEquals(List.of(expected), tagsOf(client, table));
  }

  @Test
  void renamingAClassification_keepsANestedTagUnderARepeatedNameReachableAndApplied(
      TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String name = ns.shortPrefix("pii");
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(name)
                    .withDescription("Classification whose tag repeats its name"));
    Tag sameName =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName(name)
                    .withClassification(name)
                    .withDescription("Tag named like its classification"));
    Tag nested =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName("email")
                    .withClassification(name)
                    .withParent(sameName.getFullyQualifiedName())
                    .withDescription("Tag under the repeated name"));
    Table table =
        createTableTaggedWith(
            client, ns, nested.getFullyQualifiedName(), TagLabel.TagSource.CLASSIFICATION);

    String renamed = ns.shortPrefix("sensitive");
    classification.setName(renamed);
    client.classifications().update(classification.getId().toString(), classification);

    String expected = renamed + "." + name + ".email";
    assertEquals(nested.getId(), client.tags().getByName(expected).getId());
    assertEquals(List.of(expected), tagsOf(client, table));
  }

  @Test
  void renamingADomain_keepsASubdomainUnderARepeatedNameReachable(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String name = ns.shortPrefix("finance");
    Domain root = createDomain(client, name, null);
    Domain sameName = createDomain(client, name, root.getFullyQualifiedName());
    Domain leaf = createDomain(client, "payroll", sameName.getFullyQualifiedName());

    String renamed = ns.shortPrefix("treasury");
    root.setName(renamed);
    client.domains().update(root.getId().toString(), root);

    assertEquals(
        leaf.getId(), client.domains().getByName(renamed + "." + name + ".payroll").getId());
  }

  private static Glossary createGlossary(OpenMetadataClient client, String name) {
    return client
        .glossaries()
        .create(new CreateGlossary().withName(name).withDescription("Glossary renamed in a test"));
  }

  private static GlossaryTerm createTerm(
      OpenMetadataClient client, Glossary glossary, GlossaryTerm parent, String name) {
    return client
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName(name)
                .withGlossary(glossary.getFullyQualifiedName())
                .withParent(parent == null ? null : parent.getFullyQualifiedName())
                .withDescription("Term under a renamed glossary"));
  }

  private static Domain createDomain(OpenMetadataClient client, String name, String parent) {
    return client
        .domains()
        .create(
            new CreateDomain()
                .withName(name)
                .withParent(parent)
                .withDomainType(DomainType.AGGREGATE)
                .withDescription("Domain renamed in a test"));
  }

  private static Table createTableTaggedWith(
      OpenMetadataClient client, TestNamespace ns, String tagFqn, TagLabel.TagSource source) {
    DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimple(ns, DatabaseServiceTestFactory.createPostgres(ns));
    CreateTable request = new CreateTable();
    request.setName(ns.prefix("renamed_tag_table"));
    request.setDatabaseSchema(schema.getFullyQualifiedName());
    request.setColumns(List.of(ColumnBuilder.of("id", "BIGINT").primaryKey().notNull().build()));
    request.setTags(
        List.of(
            new TagLabel()
                .withTagFQN(tagFqn)
                .withSource(source)
                .withLabelType(TagLabel.LabelType.MANUAL)));
    return client.tables().create(request);
  }

  private static List<String> tagsOf(OpenMetadataClient client, Table table) {
    return client.tables().get(table.getId().toString(), "tags").getTags().stream()
        .map(TagLabel::getTagFQN)
        .toList();
  }
}
