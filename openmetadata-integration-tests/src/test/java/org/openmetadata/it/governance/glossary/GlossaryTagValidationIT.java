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

package org.openmetadata.it.governance.glossary;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.ValidateGlossaryTagsRequest;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.api.tests.CreateTestCase;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * Validating a term's tags names every asset that carries the term (issue #41415). Each test waits
 * for the rows to name exactly its own assets, because search follows a write asynchronously.
 */
@ExtendWith(TestNamespaceExtension.class)
class GlossaryTagValidationIT {

  private static final Duration SEARCH_CATCHES_UP = Duration.ofSeconds(30);
  private static final Duration POLL = Duration.ofMillis(500);

  /** An FQN hash has 33 characters a level and most indexes keep at most 256 of them. */
  private static final int LEVELS_PAST_THE_INDEXED_HASH = 8;

  private final OpenMetadataClient client = SdkClients.adminClient();

  @Test
  void namesTheTaggedAssetAndNotOneThatSharesItsName(TestNamespace ns) {
    GlossaryTerm term = createTerm(ns);
    String name = ns.shortPrefix("finance");
    Domain owner = createDomain(ns, ns.shortPrefix("owner"), null, null);
    ns.trackRoot(
        Entity.GLOSSARY,
        client.glossaries().create(new CreateGlossary().withName(name).withDescription(name)));
    client
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(name)
                .withDescription(name)
                .withDomains(List.of(owner.getFullyQualifiedName())));
    Domain domain = createDomain(ns, name, null, term);

    awaitRowsNaming(ns, term, Set.of(row(Entity.DOMAIN, domain.getFullyQualifiedName())));
  }

  @Test
  void namesASubdomainWhoseParentWasRenamed(TestNamespace ns) {
    GlossaryTerm term = createTerm(ns);
    Domain parent = createDomain(ns, ns.shortPrefix("parent"), null, null);
    String childName = ns.shortPrefix("child");
    createDomain(ns, childName, parent, term);

    String renamed = ns.shortPrefix("renamed");
    client.domains().update(parent.getId().toString(), parent.withName(renamed));

    awaitRowsNaming(ns, term, Set.of(row(Entity.DOMAIN, renamed + "." + childName)));
  }

  @Test
  void namesAnAssetNestedTooDeepForItsHashToBeIndexed(TestNamespace ns) {
    GlossaryTerm term = createTerm(ns);
    Domain domain = null;
    for (int level = 1; level <= LEVELS_PAST_THE_INDEXED_HASH; level++) {
      boolean isDeepest = level == LEVELS_PAST_THE_INDEXED_HASH;
      domain = createDomain(ns, ns.shortPrefix("l" + level), domain, isDeepest ? term : null);
    }

    awaitRowsNaming(ns, term, Set.of(row(Entity.DOMAIN, domain.getFullyQualifiedName())));
  }

  @Test
  void namesTaggedTablesColumnsAndTestCasesButNotColumnsThatInheritTheTerm(TestNamespace ns) {
    GlossaryTerm term = createTerm(ns);
    String schema =
        DatabaseSchemaTestFactory.createSimpleWithName(
                "schema",
                ns,
                DatabaseServiceTestFactory.createPostgresWithName(ns.shortPrefix("service"), ns))
            .getFullyQualifiedName();
    List<Column> columns =
        IntStream.range(0, 30)
            .mapToObj(i -> new Column().withName("c" + i).withDataType(ColumnDataType.BIGINT))
            .toList();
    Table wide =
        client
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.shortPrefix("wide"))
                    .withDatabaseSchema(schema)
                    .withColumns(columns)
                    .withTags(List.of(label(term))));
    Column taggedColumn =
        new Column()
            .withName("tagged")
            .withDataType(ColumnDataType.BIGINT)
            .withTags(List.of(label(term)));
    Column leaf = new Column().withName("c").withDataType(ColumnDataType.BIGINT);
    Table other =
        client
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.shortPrefix("other"))
                    .withDatabaseSchema(schema)
                    .withColumns(List.of(taggedColumn, struct("a", struct("b", leaf)))));
    TestCase testCase =
        client
            .testCases()
            .create(
                new CreateTestCase()
                    .withName(ns.shortPrefix("nested_column_test"))
                    .withEntityLink(
                        "<#E::table::" + other.getFullyQualifiedName() + "::columns::a.b.c>")
                    .withTestDefinition("columnValuesToBeNotNull")
                    .withTags(List.of(label(term))));
    Table deleted =
        client
            .tables()
            .create(
                new CreateTable()
                    .withName(ns.shortPrefix("deleted"))
                    .withDatabaseSchema(schema)
                    .withColumns(columns)
                    .withTags(List.of(label(term))));
    client.tables().delete(deleted.getId().toString());

    awaitRowsNaming(
        ns,
        term,
        Set.of(
            row(Entity.TABLE, wide.getFullyQualifiedName()),
            row(Entity.TABLE_COLUMN, other.getFullyQualifiedName() + ".tagged"),
            row(Entity.TEST_CASE, testCase.getFullyQualifiedName()),
            row(Entity.TABLE, deleted.getFullyQualifiedName())));
  }

  private void awaitRowsNaming(TestNamespace ns, GlossaryTerm term, Set<String> expected) {
    TagLabel tag = createTagLabel(ns);
    Awaitility.await("validation of " + term.getFullyQualifiedName() + " names " + expected)
        .atMost(SEARCH_CATCHES_UP)
        .pollInterval(POLL)
        .until(() -> rowsOfValidation(term, tag), expected::equals);
  }

  private Set<String> rowsOfValidation(GlossaryTerm term, TagLabel tag) {
    BulkOperationResult result =
        client
            .getHttpClient()
            .execute(
                HttpMethod.PUT,
                "/v1/glossaryTerms/" + term.getId() + "/tags/validate",
                new ValidateGlossaryTagsRequest().withGlossaryTags(List.of(tag)),
                BulkOperationResult.class);
    return listOrEmpty(result.getSuccessRequest()).stream()
        .map(row -> JsonUtils.convertValue(row.getRequest(), EntityReference.class))
        .map(asset -> row(asset.getType(), asset.getFullyQualifiedName()))
        .collect(Collectors.toSet());
  }

  private static String row(String type, String fqn) {
    return type + " " + fqn;
  }

  private GlossaryTerm createTerm(TestNamespace ns) {
    Glossary glossary =
        ns.trackRoot(
            Entity.GLOSSARY,
            client
                .glossaries()
                .create(
                    new CreateGlossary()
                        .withName(ns.shortPrefix("glossary"))
                        .withDescription("Glossary of the validated term")));
    return client
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName(ns.shortPrefix("term"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("The validated term"));
  }

  private Domain createDomain(TestNamespace ns, String name, Domain parent, GlossaryTerm term) {
    Domain domain =
        client
            .domains()
            .create(
                new CreateDomain()
                    .withName(name)
                    .withDescription(name)
                    .withDomainType(DomainType.AGGREGATE)
                    .withParent(parent == null ? null : parent.getFullyQualifiedName())
                    .withTags(term == null ? null : List.of(label(term))));
    return parent == null ? ns.trackRoot(Entity.DOMAIN, domain) : domain;
  }

  private TagLabel createTagLabel(TestNamespace ns) {
    Classification classification =
        ns.trackRoot(
            Entity.CLASSIFICATION,
            client
                .classifications()
                .create(
                    new CreateClassification()
                        .withName(ns.shortPrefix("classification"))
                        .withDescription("Classification of the tag being validated")));
    Tag tag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName(ns.shortPrefix("tag"))
                    .withClassification(classification.getName())
                    .withDescription("The tag being validated"));
    return new TagLabel()
        .withTagFQN(tag.getFullyQualifiedName())
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  private static Column struct(String name, Column child) {
    return new Column()
        .withName(name)
        .withDataType(ColumnDataType.STRUCT)
        .withChildren(List.of(child));
  }

  private static TagLabel label(GlossaryTerm term) {
    return new TagLabel()
        .withTagFQN(term.getFullyQualifiedName())
        .withSource(TagLabel.TagSource.GLOSSARY)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }
}
