package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.it.util.SearchDocs.awaitDoc;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.TopicTestFactory;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SearchDocs;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.AddGlossaryToAssetsRequest;
import org.openmetadata.schema.api.ValidateGlossaryTagsRequest;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.cache.CachedTagUsageDao;
import org.openmetadata.service.resources.settings.SettingsCache;

/**
 * Glossary term ITs: Adding a term to assets and removing it in bulk: dry runs, partial failures,
 * permissions, the glossary tags merged into the term, and mutual exclusivity.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class GlossaryTermBulkAssetTaggingIT extends GlossaryTermITSupport {
  @Test
  void test_glossaryLevelMutualExclusivity(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);

    CreateTable tableRequest = new CreateTable();
    tableRequest.setName(ns.prefix("mutex_table"));
    tableRequest.setDatabaseSchema(schema.getFullyQualifiedName());
    tableRequest.setColumns(
        List.of(
            ColumnBuilder.of("id", "BIGINT").primaryKey().notNull().build(),
            ColumnBuilder.of("name", "VARCHAR").dataLength(255).build()));
    Table table = client.tables().create(tableRequest);

    CreateGlossary glossaryRequest =
        new CreateGlossary()
            .withName(ns.prefix("g1"))
            .withDescription("Mutually exclusive glossary")
            .withMutuallyExclusive(true);
    Glossary glossary = client.glossaries().create(glossaryRequest);
    assertTrue(glossary.getMutuallyExclusive());

    CreateGlossaryTerm term1Request =
        new CreateGlossaryTerm()
            .withName("t1")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("First top-level term");
    GlossaryTerm term1 = createEntity(term1Request);

    CreateGlossaryTerm term1_1Request =
        new CreateGlossaryTerm()
            .withName("t1_1")
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(term1.getFullyQualifiedName())
            .withDescription("Child of Term1");
    GlossaryTerm term1_1 = createEntity(term1_1Request);

    CreateGlossaryTerm term1_2Request =
        new CreateGlossaryTerm()
            .withName("t1_2")
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(term1.getFullyQualifiedName())
            .withDescription("Second child of Term1");
    GlossaryTerm term1_2 = createEntity(term1_2Request);

    CreateGlossaryTerm term2Request =
        new CreateGlossaryTerm()
            .withName("t2")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Second top-level term");
    GlossaryTerm term2 = createEntity(term2Request);

    CreateGlossaryTerm term2_1Request =
        new CreateGlossaryTerm()
            .withName("t2_1")
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(term2.getFullyQualifiedName())
            .withDescription("Child of Term2");
    GlossaryTerm term2_1 = createEntity(term2_1Request);

    CreateGlossaryTerm term2_2Request =
        new CreateGlossaryTerm()
            .withName("t2_2")
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(term2.getFullyQualifiedName())
            .withDescription("Second child of Term2");
    GlossaryTerm term2_2 = createEntity(term2_2Request);

    TagLabel term1Label =
        new TagLabel()
            .withTagFQN(term1.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);

    table.setTags(List.of(term1Label));
    Table updatedTable = client.tables().update(table.getId().toString(), table);
    assertNotNull(updatedTable.getTags());
    assertEquals(1, updatedTable.getTags().size());

    TagLabel term2Label =
        new TagLabel()
            .withTagFQN(term2.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);

    Table fetchedTable = client.tables().get(updatedTable.getId().toString(), "tags");
    fetchedTable.setTags(List.of(term1Label, term2Label));

    Exception exception =
        assertThrows(
            Exception.class,
            () -> client.tables().update(fetchedTable.getId().toString(), fetchedTable),
            "Should fail when applying two top-level terms from mutually exclusive glossary");

    String errorMessage = exception.getMessage();
    assertTrue(
        errorMessage.contains("Glossary terms") && errorMessage.contains("mutually exclusive"),
        "Error message should mention 'Glossary terms' and 'mutually exclusive', got: "
            + errorMessage);

    Table freshTable = client.tables().get(updatedTable.getId().toString(), "tags");
    TagLabel term1_1Label =
        new TagLabel()
            .withTagFQN(term1_1.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);
    TagLabel term1_2Label =
        new TagLabel()
            .withTagFQN(term1_2.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);

    freshTable.setTags(List.of(term1_1Label, term1_2Label));
    Table withChildTerms = client.tables().update(freshTable.getId().toString(), freshTable);
    assertNotNull(withChildTerms.getTags());
    assertEquals(2, withChildTerms.getTags().size());

    Table anotherFreshTable = client.tables().get(updatedTable.getId().toString(), "tags");
    TagLabel term2_1Label =
        new TagLabel()
            .withTagFQN(term2_1.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);

    anotherFreshTable.setTags(List.of(term1_1Label, term2_1Label));
    Table withCrossTerms =
        client.tables().update(anotherFreshTable.getId().toString(), anotherFreshTable);
    assertNotNull(withCrossTerms.getTags());
    assertEquals(2, withCrossTerms.getTags().size());
  }

  @Test
  void test_termLevelMutualExclusivity(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);

    CreateTable tableRequest = new CreateTable();
    tableRequest.setName(ns.prefix("term_mutex_table"));
    tableRequest.setDatabaseSchema(schema.getFullyQualifiedName());
    tableRequest.setColumns(
        List.of(
            ColumnBuilder.of("id", "BIGINT").primaryKey().notNull().build(),
            ColumnBuilder.of("name", "VARCHAR").dataLength(255).build()));
    Table table = client.tables().create(tableRequest);

    CreateGlossary glossaryRequest =
        new CreateGlossary()
            .withName(ns.prefix("g2"))
            .withDescription("Glossary for term-level mutual exclusivity")
            .withMutuallyExclusive(false);
    Glossary glossary = client.glossaries().create(glossaryRequest);
    assertFalse(glossary.getMutuallyExclusive());

    CreateGlossaryTerm term1Request =
        new CreateGlossaryTerm()
            .withName("t1")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term1 with mutually exclusive children")
            .withMutuallyExclusive(true);
    GlossaryTerm term1 = createEntity(term1Request);
    assertTrue(term1.getMutuallyExclusive());

    CreateGlossaryTerm term1_1Request =
        new CreateGlossaryTerm()
            .withName("t1_1")
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(term1.getFullyQualifiedName())
            .withDescription("First child of mutually exclusive Term1");
    GlossaryTerm term1_1 = createEntity(term1_1Request);

    CreateGlossaryTerm term1_1_1Request =
        new CreateGlossaryTerm()
            .withName("t1_1_1")
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(term1_1.getFullyQualifiedName())
            .withDescription("Grandchild of Term1");
    GlossaryTerm term1_1_1 = createEntity(term1_1_1Request);

    CreateGlossaryTerm term1_1_2Request =
        new CreateGlossaryTerm()
            .withName("t1_1_2")
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(term1_1.getFullyQualifiedName())
            .withDescription("Second grandchild of Term1");
    GlossaryTerm term1_1_2 = createEntity(term1_1_2Request);

    CreateGlossaryTerm term1_2Request =
        new CreateGlossaryTerm()
            .withName("t1_2")
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(term1.getFullyQualifiedName())
            .withDescription("Second child of mutually exclusive Term1");
    GlossaryTerm term1_2 = createEntity(term1_2Request);

    CreateGlossaryTerm term2Request =
        new CreateGlossaryTerm()
            .withName("t2")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term2 without mutual exclusivity");
    GlossaryTerm term2 = createEntity(term2Request);

    CreateGlossaryTerm term2_1Request =
        new CreateGlossaryTerm()
            .withName("t2_1")
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(term2.getFullyQualifiedName())
            .withDescription("Child of Term2");
    GlossaryTerm term2_1 = createEntity(term2_1Request);

    CreateGlossaryTerm term2_2Request =
        new CreateGlossaryTerm()
            .withName("t2_2")
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(term2.getFullyQualifiedName())
            .withDescription("Second child of Term2");
    GlossaryTerm term2_2 = createEntity(term2_2Request);

    TagLabel term1_1Label =
        new TagLabel()
            .withTagFQN(term1_1.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);

    table.setTags(List.of(term1_1Label));
    Table updatedTable = client.tables().update(table.getId().toString(), table);
    assertNotNull(updatedTable.getTags());
    assertEquals(1, updatedTable.getTags().size());

    TagLabel term1_2Label =
        new TagLabel()
            .withTagFQN(term1_2.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);

    Table fetchedTable = client.tables().get(updatedTable.getId().toString(), "tags");
    fetchedTable.setTags(List.of(term1_1Label, term1_2Label));

    Exception exception =
        assertThrows(
            Exception.class,
            () -> client.tables().update(fetchedTable.getId().toString(), fetchedTable),
            "Should fail when applying two sibling terms under mutually exclusive parent");

    String errorMessage = exception.getMessage();
    assertTrue(
        errorMessage.contains("Glossary terms") && errorMessage.contains("mutually exclusive"),
        "Error message should mention 'Glossary terms' and 'mutually exclusive', got: "
            + errorMessage);

    Table freshTable = client.tables().get(updatedTable.getId().toString(), "tags");
    TagLabel term1_1_1Label =
        new TagLabel()
            .withTagFQN(term1_1_1.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);
    TagLabel term1_1_2Label =
        new TagLabel()
            .withTagFQN(term1_1_2.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);

    freshTable.setTags(List.of(term1_1_1Label, term1_1_2Label));
    Table withGrandchildren = client.tables().update(freshTable.getId().toString(), freshTable);
    assertNotNull(withGrandchildren.getTags());
    assertEquals(2, withGrandchildren.getTags().size());

    Table anotherFreshTable = client.tables().get(updatedTable.getId().toString(), "tags");
    TagLabel term2_1Label =
        new TagLabel()
            .withTagFQN(term2_1.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);

    anotherFreshTable.setTags(List.of(term1_1Label, term2_1Label));
    Table withDifferentBranches =
        client.tables().update(anotherFreshTable.getId().toString(), anotherFreshTable);
    assertNotNull(withDifferentBranches.getTags());
    assertEquals(2, withDifferentBranches.getTags().size());

    Table yetAnotherFreshTable = client.tables().get(updatedTable.getId().toString(), "tags");
    TagLabel term1Label =
        new TagLabel()
            .withTagFQN(term1.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);
    TagLabel term2Label =
        new TagLabel()
            .withTagFQN(term2.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL);

    yetAnotherFreshTable.setTags(List.of(term1Label, term2Label));
    Table withTopLevelTerms =
        client.tables().update(yetAnotherFreshTable.getId().toString(), yetAnotherFreshTable);
    assertNotNull(withTopLevelTerms.getTags());
    assertEquals(2, withTopLevelTerms.getTags().size());
  }

  // ===================================================================
  // BULK REMOVE GLOSSARY FROM ASSETS: dryRun behavior (issue #27954)
  // ===================================================================

  @Test
  void test_bulkRemoveGlossaryFromAssets_dryRunFalse_removes(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    GlossaryTerm term = createGlossaryTermForBulk(ns, "dr_false");
    Table table = createTableTaggedWithTerm(ns, term, "dr_false");
    CachedTagUsageDao tagCache = CacheBundle.getCachedTagUsageDao();
    if (tagCache != null) {
      tagCache.putTags(
          Entity.TABLE,
          table.getId(),
          JsonUtils.pojoToJson(table.getTags()),
          SettingsCache.isGlossaryTagPropagationEnabled());
    }

    AddGlossaryToAssetsRequest realRemove =
        new AddGlossaryToAssetsRequest()
            .withDryRun(false)
            .withAssets(List.of(table.getEntityReference()));
    String path = "/v1/glossaryTerms/" + term.getId() + "/assets/remove";
    BulkOperationResult result =
        client.getHttpClient().execute(HttpMethod.PUT, path, realRemove, BulkOperationResult.class);

    assertNotNull(result);
    assertFalse(Boolean.TRUE.equals(result.getDryRun()));
    assertEquals(1, result.getNumberOfRowsPassed());

    assertFalse(
        tableHasTag(client, table.getId(), term.getFullyQualifiedName()),
        "Glossary tag should be removed from table when dryRun=false");
  }

  @Test
  void test_bulkAddGlossaryToAssets_dryRunTrue_doesNotApply(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    GlossaryTerm term = createGlossaryTermForBulk(ns, "add_dr_true");
    Table table = createBareTable(ns, "add_dr_true");

    AddGlossaryToAssetsRequest dryRunAdd =
        new AddGlossaryToAssetsRequest()
            .withDryRun(true)
            .withAssets(List.of(table.getEntityReference()));
    String path = "/v1/glossaryTerms/" + term.getId() + "/assets/add";
    BulkOperationResult result =
        client.getHttpClient().execute(HttpMethod.PUT, path, dryRunAdd, BulkOperationResult.class);

    assertNotNull(result);
    assertTrue(result.getDryRun(), "Result must propagate dryRun=true");
    assertEquals(1, result.getNumberOfRowsProcessed());
    assertEquals(1, result.getNumberOfRowsPassed());

    assertFalse(
        tableHasTag(client, table.getId(), term.getFullyQualifiedName()),
        "Glossary tag should NOT be applied to table on dryRun=true add");
  }

  @Test
  void test_bulkAddGlossaryToAssets_dryRunFalse_updatesCachedTable(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    GlossaryTerm term = createGlossaryTermForBulk(ns, "add_cached");
    Table table = createBareTable(ns, "add_cached");
    CachedTagUsageDao tagCache = CacheBundle.getCachedTagUsageDao();
    if (tagCache != null) {
      tagCache.putTags(
          Entity.TABLE,
          table.getId(),
          JsonUtils.pojoToJson(List.of()),
          SettingsCache.isGlossaryTagPropagationEnabled());
    }

    AddGlossaryToAssetsRequest request =
        new AddGlossaryToAssetsRequest()
            .withDryRun(false)
            .withAssets(List.of(table.getEntityReference()));
    client
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/glossaryTerms/" + term.getId() + "/assets/add",
            request,
            BulkOperationResult.class);

    assertTrue(tableHasTag(client, table.getId(), term.getFullyQualifiedName()));
  }

  @Test
  void test_bulkRemoveGlossaryFromAssets_dryRunOmitted_defaultsToPreview(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    GlossaryTerm term = createGlossaryTermForBulk(ns, "dr_omit");
    Table table = createTableTaggedWithTerm(ns, term, "dr_omit");

    String rawBody = "{\"assets\":[{\"id\":\"" + table.getId() + "\",\"type\":\"table\"}]}";
    String path = "/v1/glossaryTerms/" + term.getId() + "/assets/remove";
    BulkOperationResult result =
        client.getHttpClient().execute(HttpMethod.PUT, path, rawBody, BulkOperationResult.class);

    assertNotNull(result);
    assertTrue(
        result.getDryRun(), "Omitted dryRun must deserialize to schema default=true (preview)");
    assertEquals(1, result.getNumberOfRowsProcessed());
    assertEquals(1, result.getNumberOfRowsPassed());
    assertTrue(
        tableHasTag(client, table.getId(), term.getFullyQualifiedName()),
        "Glossary tag must remain on table when dryRun is omitted (default preview)");
  }

  private GlossaryTerm createGlossaryTermForBulk(TestNamespace ns, String suffix) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("br_g_" + suffix))
                    .withDescription("Glossary for bulk remove dryRun test"));
    return client
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName(ns.shortPrefix("br_term_" + suffix))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Term for bulk remove dryRun test"));
  }

  @Test
  void patch_mutuallyExclusive_afterCreation_isIgnored(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);
    GlossaryTerm parent =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("me_toggle_parent"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withMutuallyExclusive(false)
                .withDescription("Term whose flag a PATCH after its children exist cannot change"));
    for (String child : List.of("me_toggle_child1", "me_toggle_child2")) {
      createEntity(
          new CreateGlossaryTerm()
              .withName(ns.prefix(child))
              .withGlossary(glossary.getFullyQualifiedName())
              .withParent(parent.getFullyQualifiedName())
              .withDescription("Child"));
    }

    parent.setMutuallyExclusive(true);
    GlossaryTerm patched = patchEntity(parent.getId().toString(), parent);

    assertFalse(patched.getMutuallyExclusive());
    assertFalse(
        client.glossaryTerms().getByName(parent.getFullyQualifiedName()).getMutuallyExclusive());
  }

  // ===================================================================
  // BULK PARTIAL-FAILURE STATUS: `numberOfRowsPassed > 0` (was `> 1`)
  //
  // When exactly one asset passes validation and the rest fail, the aggregate
  // status must be `partialSuccess`, not `failure`. The old `> 1` threshold (a
  // copy-paste typo) hid the single passing asset and, in non-dryRun mode, hid
  // a real tag application. These tests build the narrow "1 pass, rest fail"
  // window with a mutually-exclusive classification and assert the status plus
  // the dryRun/non-dryRun side effects.
  // ===================================================================

  @Test
  void test_bulkAddGlossaryToAssets_partialFailure_onePassRestFail_reportsPartialSuccess(
      TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    MutualExclusiveGlossarySetup setup = mutualExclusiveGlossarySetup(ns, "pf_add");

    AddGlossaryToAssetsRequest add =
        new AddGlossaryToAssetsRequest().withDryRun(true).withAssets(allGlossaryAssetRefs(setup));
    String path = "/v1/glossaryTerms/" + setup.term.getId() + "/assets/add";
    BulkOperationResult result =
        client.getHttpClient().execute(HttpMethod.PUT, path, add, BulkOperationResult.class);

    assertNotNull(result);
    assertEquals(
        ApiStatus.PARTIAL_SUCCESS, result.getStatus(), "1 pass + rest fail must be partial");
    assertTrue(result.getDryRun(), "preview must propagate dryRun=true");
    assertEquals(setup.totalAssets(), result.getNumberOfRowsProcessed());
    assertEquals(1, result.getNumberOfRowsPassed());
    assertEquals(setup.failTables.size(), result.getNumberOfRowsFailed());
    assertEquals(1, result.getSuccessRequest().size());
    assertEquals(setup.failTables.size(), result.getFailedRequest().size());
    // dryRun must not mutate any asset
    assertFalse(
        tableHasTag(client, setup.passTable.getId(), setup.term.getFullyQualifiedName()),
        "dryRun add must not apply the term to any asset");
  }

  @Test
  void test_validateGlossaryTagsAddition_partialFailure_reportsPartialSuccess(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    MutualExclusiveGlossarySetup setup = mutualExclusiveGlossarySetup(ns, "pf_validate");

    // The validate endpoint iterates over assets ALREADY tagged with the term,
    // so apply the term to every table first.
    for (Table t : setup.allTables()) {
      applyTermToTable(client, t, setup.term);
    }

    ValidateGlossaryTagsRequest validate =
        new ValidateGlossaryTagsRequest().withGlossaryTags(List.of(setup.glossaryTagLabel));
    String path = "/v1/glossaryTerms/" + setup.term.getId() + "/tags/validate";
    BulkOperationResult result =
        client.getHttpClient().execute(HttpMethod.PUT, path, validate, BulkOperationResult.class);

    assertNotNull(result);
    assertEquals(
        ApiStatus.PARTIAL_SUCCESS, result.getStatus(), "1 pass + rest fail must be partial");
    assertTrue(result.getDryRun(), "validate endpoint is always a dryRun preview");
    assertEquals(setup.totalAssets(), result.getNumberOfRowsProcessed());
    assertEquals(1, result.getNumberOfRowsPassed());
    assertEquals(setup.failTables.size(), result.getNumberOfRowsFailed());
  }

  @Test
  void test_validateGlossaryTagsAddition_listsOnlyAssetsTheCallerMayView(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    MutualExclusiveGlossarySetup setup = mutualExclusiveGlossarySetup(ns, "pf_view");
    for (Table t : setup.allTables()) {
      applyTermToTable(admin, t, setup.term);
    }
    // Hide the failing tables only (they carry the conflicting tag); the passing table stays
    // visible.
    String conflictTagFqn =
        admin
            .tables()
            .get(setup.failTables.getFirst().getId().toString(), "tags")
            .getTags()
            .stream()
            .filter(tag -> tag.getSource() == TagLabel.TagSource.CLASSIFICATION)
            .findFirst()
            .orElseThrow()
            .getTagFQN();
    OpenMetadataClient denied =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("validate_view"),
            Entity.TABLE,
            MetadataOperation.VIEW_BASIC,
            "matchAnyTag('" + conflictTagFqn + "')");

    ValidateGlossaryTagsRequest validate =
        new ValidateGlossaryTagsRequest().withGlossaryTags(List.of(setup.glossaryTagLabel));
    String path = "/v1/glossaryTerms/" + setup.term.getId() + "/tags/validate";
    BulkOperationResult result =
        denied.getHttpClient().execute(HttpMethod.PUT, path, validate, BulkOperationResult.class);

    assertEquals(ApiStatus.PARTIAL_SUCCESS, result.getStatus());
    assertEquals(setup.failTables.size(), result.getNumberOfRowsFailed());
    assertTrue(result.getFailedRequest().isEmpty());
    assertEquals(1, result.getSuccessRequest().size());
    assertEquals(
        setup.passTable.getId(),
        JsonUtils.convertValue(
                result.getSuccessRequest().getFirst().getRequest(), EntityReference.class)
            .getId());
  }

  @Test
  void test_validateGlossaryTagsAddition_keepsRowsOfAssetsSearchHasNoDocumentFor(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    MutualExclusiveGlossarySetup setup = mutualExclusiveGlossarySetup(ns, "pf_nodoc");
    Topic topic = TopicTestFactory.createSimple(ns);
    Topic fetched = admin.topics().get(topic.getId().toString(), "tags");
    TagLabel conflictLabel =
        admin
            .tables()
            .get(setup.failTables.getFirst().getId().toString(), "tags")
            .getTags()
            .stream()
            .filter(tag -> TagLabel.TagSource.CLASSIFICATION.equals(tag.getSource()))
            .findFirst()
            .orElseThrow();
    fetched
        .getMessageSchema()
        .getSchemaFields()
        .getFirst()
        .setTags(
            List.of(
                new TagLabel()
                    .withTagFQN(setup.term.getFullyQualifiedName())
                    .withSource(TagLabel.TagSource.GLOSSARY)
                    .withLabelType(TagLabel.LabelType.MANUAL)
                    .withState(TagLabel.State.CONFIRMED),
                conflictLabel));
    admin.topics().update(topic.getId().toString(), fetched);

    ValidateGlossaryTagsRequest validate =
        new ValidateGlossaryTagsRequest().withGlossaryTags(List.of(setup.glossaryTagLabel));
    String path = "/v1/glossaryTerms/" + setup.term.getId() + "/tags/validate";
    BulkOperationResult asAdmin =
        admin.getHttpClient().execute(HttpMethod.PUT, path, validate, BulkOperationResult.class);
    OpenMetadataClient user =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns.shortPrefix("validate_nodoc"),
            Entity.TABLE,
            MetadataOperation.VIEW_BASIC,
            "isOwner()");
    BulkOperationResult asConsumer =
        user.getHttpClient().execute(HttpMethod.PUT, path, validate, BulkOperationResult.class);

    assertEquals(1, asAdmin.getNumberOfRowsProcessed(), asAdmin.toString());
    assertEquals(1, listOrEmpty(asAdmin.getFailedRequest()).size(), asAdmin.toString());
    assertTrue(
        asAdmin.getFailedRequest().getFirst().getMessage().contains(conflictLabel.getTagFQN()),
        asAdmin.toString());
    assertEquals(1, listOrEmpty(asConsumer.getFailedRequest()).size(), asConsumer.toString());
    assertFalse(
        asConsumer.getFailedRequest().getFirst().getMessage().contains(conflictLabel.getTagFQN()),
        asConsumer.toString());
    assertEquals(
        rowCount(asAdmin), rowCount(asConsumer), "admin=" + asAdmin + " consumer=" + asConsumer);
  }

  private static int rowCount(BulkOperationResult result) {
    return listOrEmpty(result.getSuccessRequest()).size()
        + listOrEmpty(result.getFailedRequest()).size();
  }

  @Test
  void test_bulkAddGlossaryToAssets_nonDryRun_passBeforeFail_appliesOneTagAndReportsPartialSuccess(
      TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    MutualExclusiveGlossarySetup setup = mutualExclusiveGlossarySetup(ns, "pf_pbf");
    // Each asset is saved on its own, so the lone passing asset gets the term
    // whatever its position. The status must surface PARTIAL_SUCCESS (the bug
    // previously reported FAILURE, hiding the real write).
    List<EntityReference> assets = new ArrayList<>();
    assets.add(setup.passTable.getEntityReference());
    assets.addAll(setup.failTables.stream().map(Table::getEntityReference).toList());

    AddGlossaryToAssetsRequest add =
        new AddGlossaryToAssetsRequest().withDryRun(false).withAssets(assets);
    String path = "/v1/glossaryTerms/" + setup.term.getId() + "/assets/add";
    BulkOperationResult result =
        client.getHttpClient().execute(HttpMethod.PUT, path, add, BulkOperationResult.class);

    assertEquals(ApiStatus.PARTIAL_SUCCESS, result.getStatus());
    assertEquals(1, result.getNumberOfRowsPassed());
    assertEquals(setup.failTables.size(), result.getNumberOfRowsFailed());
    assertTrue(
        tableHasTag(client, setup.passTable.getId(), setup.term.getFullyQualifiedName()),
        "pass-before-fail must apply the term to the lone passing asset");
    for (Table t : setup.failTables) {
      assertFalse(
          tableHasTag(client, t.getId(), setup.term.getFullyQualifiedName()),
          "failing assets must not be tagged");
    }
  }

  // ===================================================================
  // REGRESSION: adding assets to a term must not wipe the term's own tags
  //
  // PUT /v1/glossaryTerms/{id}/assets/add calls applyGlossaryTagsToTerm,
  // which historically did: deleteTagsByTarget(termFQN) then applyTags(glossary.tags).
  // That wiped every tag the term had been given directly (classification
  // labels such as PII.Sensitive, or other glossary-term labels) and re-applied
  // only the parent glossary's tags -- an empty list when the glossary was
  // untagged, so the term ended up with no tags at all. The fix merges the
  // term's own tags back and uses the certification-preserving delete, plus a
  // guard that is a no-op when the glossary has no tags.
  // ===================================================================

  private static void assertTermHasTag(OpenMetadataClient client, UUID termId, String tagFqn) {
    GlossaryTerm fetched = client.glossaryTerms().get(termId.toString(), "tags");
    boolean present =
        fetched.getTags() != null
            && fetched.getTags().stream().anyMatch(t -> tagFqn.equals(t.getTagFQN()));
    assertTrue(present, "term should still carry tag " + tagFqn);
  }

  private static void assertTermLacksTag(OpenMetadataClient client, UUID termId, String tagFqn) {
    GlossaryTerm fetched = client.glossaryTerms().get(termId.toString(), "tags");
    boolean present =
        fetched.getTags() != null
            && fetched.getTags().stream().anyMatch(t -> tagFqn.equals(t.getTagFQN()));
    assertFalse(present, "term should NOT carry tag " + tagFqn);
  }

  private TagLabel applyClassificationTagToTerm(
      OpenMetadataClient client, GlossaryTerm term, TestNamespace ns, String suffix) {
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(ns.shortPrefix("td_cls_" + suffix))
                    .withDescription("Classification applied directly to a term"));
    Tag tag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName(ns.shortPrefix("td_tag_" + suffix))
                    .withClassification(classification.getName())
                    .withDescription("Direct tag on the term"));
    TagLabel label = classificationTagLabel(tag);
    term.setTags(List.of(label));
    patchEntity(term.getId().toString(), term);
    assertTermHasTag(client, term.getId(), label.getTagFQN());
    return label;
  }

  @Test
  void test_bulkAddGlossaryToAssets_nonDryRun_preservesExistingTermTags_whenGlossaryHasNoTags(
      TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    // Glossary created without any tags (the common case).
    GlossaryTerm term = createGlossaryTermForBulk(ns, "term_protect_notag");
    TagLabel directLabel = applyClassificationTagToTerm(client, term, ns, "term_protect_notag");
    Table table = createBareTable(ns, "term_protect_notag");

    AddGlossaryToAssetsRequest request =
        new AddGlossaryToAssetsRequest()
            .withDryRun(false)
            .withAssets(List.of(table.getEntityReference()));
    String path = "/v1/glossaryTerms/" + term.getId() + "/assets/add";
    BulkOperationResult result =
        client.getHttpClient().execute(HttpMethod.PUT, path, request, BulkOperationResult.class);

    assertNotNull(result);
    assertFalse(result.getDryRun(), "non-dryRun must propagate dryRun=false");
    assertEquals(1, result.getNumberOfRowsPassed());
    assertTrue(
        tableHasTag(client, table.getId(), term.getFullyQualifiedName()),
        "asset must still receive the term tag");
    // Regression: the term's directly-applied classification tag must survive.
    assertTermHasTag(client, term.getId(), directLabel.getTagFQN());
  }

  @Test
  void test_bulkAddGlossaryToAssets_nonDryRun_mergesGlossaryTagsWithExistingTermTags(
      TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    // Create a non-mutually-exclusive classification so the term can legally keep its own
    // tag while the glossary's tag is applied on top.
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(ns.shortPrefix("tm_cls"))
                    .withDescription("Non-mutually-exclusive classification for merge test"));
    Tag glossaryTag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName(ns.shortPrefix("g_tag_term_merge"))
                    .withClassification(classification.getName())
                    .withDescription("tag carried by the glossary"));
    Tag termTag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName(ns.shortPrefix("t_tag_term_merge"))
                    .withClassification(classification.getName())
                    .withDescription("tag applied directly to the term"));
    TagLabel glossaryLabel = classificationTagLabel(glossaryTag);
    TagLabel termDirectLabel = classificationTagLabel(termTag);

    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("g_term_merge"))
                    .withDescription("Glossary carrying a tag")
                    .withTags(List.of(glossaryLabel)));
    GlossaryTerm term =
        client
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName(ns.shortPrefix("term_term_merge"))
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withDescription("Term carrying a direct tag"));
    term.setTags(List.of(termDirectLabel));
    patchEntity(term.getId().toString(), term);
    assertTermHasTag(client, term.getId(), termDirectLabel.getTagFQN());

    Table table = createBareTable(ns, "term_merge");
    AddGlossaryToAssetsRequest request =
        new AddGlossaryToAssetsRequest()
            .withDryRun(false)
            .withAssets(List.of(table.getEntityReference()));
    String path = "/v1/glossaryTerms/" + term.getId() + "/assets/add";
    BulkOperationResult result =
        client.getHttpClient().execute(HttpMethod.PUT, path, request, BulkOperationResult.class);

    assertNotNull(result);
    assertEquals(1, result.getNumberOfRowsPassed());
    assertTrue(
        tableHasTag(client, table.getId(), term.getFullyQualifiedName()),
        "asset must receive the term tag");
    // Regression: the term must end up with BOTH tags, not just the glossary's.
    assertTermHasTag(client, term.getId(), glossaryLabel.getTagFQN());
    assertTermHasTag(client, term.getId(), termDirectLabel.getTagFQN());
    // And the merged set must be visible in the search index.
    awaitDoc(
        "glossary_term_search_index",
        term.getId(),
        doc ->
            SearchDocs.tagFqns(doc).contains(glossaryLabel.getTagFQN())
                && SearchDocs.tagFqns(doc).contains(termDirectLabel.getTagFQN()));
  }

  @Test
  void test_bulkAddGlossaryToAssets_dryRunTrue_doesNotTouchTermTags(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    GlossaryTerm term = createGlossaryTermForBulk(ns, "term_dr_protect");
    TagLabel directLabel = applyClassificationTagToTerm(client, term, ns, "term_dr_protect");
    Table table = createBareTable(ns, "term_dr_protect");

    AddGlossaryToAssetsRequest dryRunAdd =
        new AddGlossaryToAssetsRequest()
            .withDryRun(true)
            .withAssets(List.of(table.getEntityReference()));
    String path = "/v1/glossaryTerms/" + term.getId() + "/assets/add";
    BulkOperationResult result =
        client.getHttpClient().execute(HttpMethod.PUT, path, dryRunAdd, BulkOperationResult.class);

    assertNotNull(result);
    assertTrue(result.getDryRun(), "dryRun must propagate");
    assertEquals(1, result.getNumberOfRowsPassed());
    assertFalse(
        tableHasTag(client, table.getId(), term.getFullyQualifiedName()),
        "dryRun must not apply the term tag to the asset");
    assertTermHasTag(client, term.getId(), directLabel.getTagFQN());
  }

  @Test
  void test_bulkAddGlossaryToAssets_partialFailure_doesNotTouchTermTags(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    MutualExclusiveGlossarySetup setup = mutualExclusiveGlossarySetup(ns, "term_pf_protect");
    // Apply a direct classification tag to the term before the add -- in a partial-failure
    // outcome the guard short-circuits on the non-empty failedRequest, so the term's tags,
    // cache, search index and RDF must not be rewritten at all.
    TagLabel directLabel =
        applyClassificationTagToTerm(client, setup.term, ns, "term_pf_protect_direct");
    List<EntityReference> assets = new ArrayList<>();
    assets.add(setup.passTable.getEntityReference());
    assets.addAll(setup.failTables.stream().map(Table::getEntityReference).toList());

    AddGlossaryToAssetsRequest add =
        new AddGlossaryToAssetsRequest().withDryRun(false).withAssets(assets);
    String path = "/v1/glossaryTerms/" + setup.term.getId() + "/assets/add";
    BulkOperationResult result =
        client.getHttpClient().execute(HttpMethod.PUT, path, add, BulkOperationResult.class);

    assertEquals(ApiStatus.PARTIAL_SUCCESS, result.getStatus());
    assertEquals(1, result.getNumberOfRowsPassed());
    assertEquals(setup.failTables.size(), result.getNumberOfRowsFailed());
    assertTrue(
        tableHasTag(client, setup.passTable.getId(), setup.term.getFullyQualifiedName()),
        "the lone passing asset must still be tagged");
    // Regression: the term's direct tag is preserved because the block is skipped entirely.
    assertTermHasTag(client, setup.term.getId(), directLabel.getTagFQN());
    // And the glossary's mutually-exclusive tag was NOT propagated to the term, since the block
    // short-circuited on the partial failure.
    assertTermLacksTag(client, setup.term.getId(), setup.glossaryTagLabel.getTagFQN());
  }

  @Test
  void test_bulkAddGlossaryToAssets_rejectsWhenTermOwnTagConflictsWithGlossaryTag(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    // Mutually-exclusive classification with two sibling tags: the glossary carries
    // one sibling, the term carries the other directly. Merging the two on the term
    // would leave mutually exclusive tags together, so the add must be rejected before
    // any asset is saved or any term tag is touched.
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(ns.shortPrefix("tc_cls"))
                    .withMutuallyExclusive(true)
                    .withDescription("Mutually-exclusive classification for term-conflict test"));
    Tag glossaryTag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName(ns.shortPrefix("tc_g_tag"))
                    .withClassification(classification.getName())
                    .withDescription("tag carried by the glossary"));
    Tag termTag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName(ns.shortPrefix("tc_t_tag"))
                    .withClassification(classification.getName())
                    .withDescription("conflicting sibling tag applied directly to the term"));
    TagLabel glossaryLabel = classificationTagLabel(glossaryTag);
    TagLabel termDirectLabel = classificationTagLabel(termTag);

    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("tc_g"))
                    .withDescription("Glossary carrying a mutually-exclusive tag")
                    .withTags(List.of(glossaryLabel)));
    GlossaryTerm term =
        client
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName(ns.shortPrefix("tc_t"))
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withDescription("Term carrying a conflicting direct tag"));
    term.setTags(List.of(termDirectLabel));
    patchEntity(term.getId().toString(), term);
    assertTermHasTag(client, term.getId(), termDirectLabel.getTagFQN());

    Table table = createBareTable(ns, "tc_conflict");
    AddGlossaryToAssetsRequest add =
        new AddGlossaryToAssetsRequest()
            .withDryRun(false)
            .withAssets(List.of(table.getEntityReference()));
    String path = "/v1/glossaryTerms/" + term.getId() + "/assets/add";
    InvalidRequestException conflict =
        assertThrows(
            InvalidRequestException.class,
            () ->
                client
                    .getHttpClient()
                    .execute(HttpMethod.PUT, path, add, BulkOperationResult.class),
            "Adding assets to a term whose own tag conflicts with its glossary's tag must be rejected");
    assertTrue(
        conflict.getMessage().contains("mutually exclusive"),
        "error should mention mutually exclusive, got: " + conflict.getMessage());

    // The asset must not have been tagged, and the term must keep its direct tag and
    // not have gained the glossary's conflicting tag.
    assertFalse(
        tableHasTag(client, table.getId(), term.getFullyQualifiedName()),
        "rejected add must not tag the asset");
    assertTermHasTag(client, term.getId(), termDirectLabel.getTagFQN());
    assertTermLacksTag(client, term.getId(), glossaryLabel.getTagFQN());
  }

  @Test
  void test_bulkAddGlossaryToAssets_dryRun_rejectsWhenTermOwnTagConflictsWithGlossaryTag(
      TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    // Same conflict as the non-dry-run reject test, but run as a preview so a
    // successful dryRun can be trusted to succeed for the real add.
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(ns.shortPrefix("tdr_cls"))
                    .withMutuallyExclusive(true)
                    .withDescription(
                        "Mutually-exclusive classification for dry-run term-conflict test"));
    Tag glossaryTag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName(ns.shortPrefix("tdr_g_tag"))
                    .withClassification(classification.getName())
                    .withDescription("tag carried by the glossary"));
    Tag termTag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName(ns.shortPrefix("tdr_t_tag"))
                    .withClassification(classification.getName())
                    .withDescription("conflicting sibling tag applied directly to the term"));
    TagLabel glossaryLabel = classificationTagLabel(glossaryTag);
    TagLabel termDirectLabel = classificationTagLabel(termTag);

    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("tdr_g"))
                    .withDescription("Glossary carrying a mutually-exclusive tag")
                    .withTags(List.of(glossaryLabel)));
    GlossaryTerm term =
        client
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName(ns.shortPrefix("tdr_t"))
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withDescription("Term carrying a conflicting direct tag"));
    term.setTags(List.of(termDirectLabel));
    patchEntity(term.getId().toString(), term);
    assertTermHasTag(client, term.getId(), termDirectLabel.getTagFQN());

    Table table = createBareTable(ns, "tdr_conflict");
    AddGlossaryToAssetsRequest add =
        new AddGlossaryToAssetsRequest()
            .withDryRun(true)
            .withAssets(List.of(table.getEntityReference()));
    String path = "/v1/glossaryTerms/" + term.getId() + "/assets/add";
    InvalidRequestException conflict =
        assertThrows(
            InvalidRequestException.class,
            () ->
                client
                    .getHttpClient()
                    .execute(HttpMethod.PUT, path, add, BulkOperationResult.class),
            "A dry-run add must reject a term whose own tag conflicts with its glossary's tag");
    assertTrue(
        conflict.getMessage().contains("mutually exclusive"),
        "error should mention mutually exclusive, got: " + conflict.getMessage());

    // The preview must not have tagged the asset or touched the term's tags.
    assertFalse(
        tableHasTag(client, table.getId(), term.getFullyQualifiedName()),
        "rejected dry-run must not tag the asset");
    assertTermHasTag(client, term.getId(), termDirectLabel.getTagFQN());
    assertTermLacksTag(client, term.getId(), glossaryLabel.getTagFQN());
  }

  @Test
  void test_bulkAddGlossaryToAssets_preservesTermManualTag_whenGlossaryCarriesSameTagAsDerived(
      TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(ns.shortPrefix("td_der_cls"))
                    .withDescription("Classification for derived-shadow regression test"));
    Tag directTag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName(ns.shortPrefix("td_der_tag"))
                    .withClassification(classification.getName())
                    .withDescription(
                        "Classification tag applied directly to term and helper term"));
    TagLabel directLabel = classificationTagLabel(directTag);

    Glossary helperGlossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("td_der_hg"))
                    .withDescription("Helper glossary whose term implies directTag"));
    GlossaryTerm helperTerm =
        client
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName(ns.shortPrefix("td_der_ht"))
                    .withGlossary(helperGlossary.getFullyQualifiedName())
                    .withDescription("Helper term carrying directTag")
                    .withTags(List.of(directLabel)));
    TagLabel helperTermLabel =
        new TagLabel()
            .withTagFQN(helperTerm.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);

    // Parent glossary carries helperTerm directly, so reading glossary.getTags() includes
    // directLabel as DERIVED. The child term carries directLabel directly as MANUAL.
    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("td_der_g"))
                    .withDescription("Glossary carrying helperTerm")
                    .withTags(List.of(helperTermLabel)));
    GlossaryTerm term =
        client
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName(ns.shortPrefix("td_der_t"))
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withDescription("Term carrying directLabel directly"));
    term.setTags(List.of(directLabel));
    patchEntity(term.getId().toString(), term);

    Table table = createBareTable(ns, "td_der_tbl");
    AddGlossaryToAssetsRequest request =
        new AddGlossaryToAssetsRequest()
            .withDryRun(false)
            .withAssets(List.of(table.getEntityReference()));
    String path = "/v1/glossaryTerms/" + term.getId() + "/assets/add";
    BulkOperationResult result =
        client.getHttpClient().execute(HttpMethod.PUT, path, request, BulkOperationResult.class);

    assertEquals(1, result.getNumberOfRowsPassed());
    // A read that overlaps the write can cache the old tags; the server evicts them again shortly.
    Awaitility.await("term " + term.getId() + " carries the glossary's tag")
        .pollInterval(Duration.ofMillis(200))
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(() -> assertTermHasTag(client, term.getId(), helperTermLabel.getTagFQN()));
    GlossaryTerm fetched = client.glossaryTerms().get(term.getId().toString(), "tags");
    TagLabel keptDirect =
        listOrEmpty(fetched.getTags()).stream()
            .filter(t -> directLabel.getTagFQN().equals(t.getTagFQN()))
            .findFirst()
            .orElse(null);
    assertNotNull(keptDirect, "term must still carry its direct tag");
    assertEquals(
        TagLabel.LabelType.MANUAL,
        keptDirect.getLabelType(),
        "glossary's DERIVED copy must not shadow and drop the term's own MANUAL tag");
  }

  private static final class MutualExclusiveGlossarySetup {
    final GlossaryTerm term;
    final TagLabel glossaryTagLabel;
    final Table passTable;
    final List<Table> failTables;

    MutualExclusiveGlossarySetup(
        GlossaryTerm term, TagLabel glossaryTagLabel, Table passTable, List<Table> failTables) {
      this.term = term;
      this.glossaryTagLabel = glossaryTagLabel;
      this.passTable = passTable;
      this.failTables = failTables;
    }

    int totalAssets() {
      return 1 + failTables.size();
    }

    List<Table> allTables() {
      List<Table> all = new ArrayList<>();
      all.add(passTable);
      all.addAll(failTables);
      return all;
    }
  }

  private MutualExclusiveGlossarySetup mutualExclusiveGlossarySetup(TestNamespace ns, String suffix)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    // Mutually-exclusive classification with two sibling tags; applying both to
    // the same asset violates the constraint. The glossary carries one sibling,
    // the failing assets already carry the other.
    Classification classification =
        client
            .classifications()
            .create(
                new CreateClassification()
                    .withName(ns.shortPrefix("mx_cls_" + suffix))
                    .withDescription("Mutually-exclusive classification for partial-failure test")
                    .withMutuallyExclusive(true));
    Tag conflictTag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName(ns.shortPrefix("mx_conflict_" + suffix))
                    .withClassification(classification.getName())
                    .withDescription("conflicting sibling tag on the failing assets"));
    Tag glossaryTag =
        client
            .tags()
            .create(
                new CreateTag()
                    .withName(ns.shortPrefix("mx_gloss_" + suffix))
                    .withClassification(classification.getName())
                    .withDescription("tag carried by the glossary"));

    TagLabel conflictLabel = classificationTagLabel(conflictTag);
    TagLabel glossaryLabel = classificationTagLabel(glossaryTag);

    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("mx_g_" + suffix))
                    .withDescription("Glossary carrying a mutually-exclusive tag")
                    .withTags(List.of(glossaryLabel)));
    GlossaryTerm term =
        client
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName(ns.shortPrefix("mx_t_" + suffix))
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withDescription("Term under a mutually-exclusive glossary"));

    Table passTable = createBareTable(ns, "mx_pass_" + suffix);
    List<Table> failTables = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      failTables.add(
          createTableTaggedWithClassification(ns, conflictLabel, "mx_fail_" + suffix + i));
    }
    return new MutualExclusiveGlossarySetup(term, glossaryLabel, passTable, failTables);
  }

  private TagLabel classificationTagLabel(Tag tag) {
    return new TagLabel()
        .withTagFQN(tag.getFullyQualifiedName())
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  private Table createTableTaggedWithClassification(
      TestNamespace ns, TagLabel classificationLabel, String suffix) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createBareTable(ns, suffix);
    Table fetched = client.tables().get(table.getId().toString(), "tags");
    fetched.setTags(List.of(classificationLabel));
    client.tables().update(table.getId().toString(), fetched);
    assertTrue(
        tableHasTag(client, table.getId(), classificationLabel.getTagFQN()),
        "fail-table should be pre-tagged with the conflicting classification tag");
    return table;
  }

  private void applyTermToTable(OpenMetadataClient client, Table table, GlossaryTerm term) {
    Table fetched = client.tables().get(table.getId().toString(), "tags");
    List<TagLabel> tags = new ArrayList<>();
    if (fetched.getTags() != null) {
      tags.addAll(fetched.getTags());
    }
    tags.add(
        new TagLabel()
            .withTagFQN(term.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED));
    fetched.setTags(tags);
    client.tables().update(table.getId().toString(), fetched);
  }

  private List<EntityReference> allGlossaryAssetRefs(MutualExclusiveGlossarySetup setup) {
    List<EntityReference> refs = new ArrayList<>();
    refs.add(setup.passTable.getEntityReference());
    refs.addAll(setup.failTables.stream().map(Table::getEntityReference).toList());
    return refs;
  }

  // ===================================================================
  // BULK ASSET AUTHORIZATION: broken access control fix
  //
  // /assets/add and /assets/remove must authorize EDIT_GLOSSARY_TERMS on
  // each target asset. Before the fix they called the repository with no
  // authorizer, so any authenticated caller could apply/strip a glossary
  // term on arbitrary assets (GHSA-jmw6-578h-gw4r).
  //
  // Each asset is authorized as its own PATCH: an asset the caller may not
  // edit is reported as a failed row and keeps its labels, while the
  // request itself is answered.
  // ===================================================================

  @Test
  void test_bulkRemoveGlossaryFromAssets_deniedUser_isRefused(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    GlossaryTerm term = createGlossaryTermForBulk(ns, "authz_rm_deny");
    Table table = createTableTaggedWithTerm(ns, term, "authz_rm_deny");
    String token = deniedGlossaryEditToken(ns, "rm");

    HttpResponse<String> response = putAssets(term.getId(), "remove", assetsBody(table), token);

    assertRefusedAsset(response);
    assertTrue(
        tableHasTag(admin, table.getId(), term.getFullyQualifiedName()),
        "Glossary term must remain on the asset when removal is rejected");
  }

  @Test
  void test_bulkAddGlossaryToAssets_deniedUser_isRefused(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    GlossaryTerm term = createGlossaryTermForBulk(ns, "authz_add_deny");
    Table table = createBareTable(ns, "authz_add_deny");
    String token = deniedGlossaryEditToken(ns, "add");

    HttpResponse<String> response = putAssets(term.getId(), "add", assetsBody(table), token);

    assertRefusedAsset(response);
    assertFalse(
        tableHasTag(admin, table.getId(), term.getFullyQualifiedName()),
        "Glossary term must not be applied to the asset when the add is rejected");
  }

  @Test
  void test_bulkAddGlossaryToAssets_authorizedUser_succeeds(TestNamespace ns) throws Exception {
    GlossaryTerm term = createGlossaryTermForBulk(ns, "authz_add_ok");
    Table table = createBareTable(ns, "authz_add_ok");
    // A plain user inherits the DataConsumer role (EDIT_GLOSSARY_TERMS on all assets) from the
    // Organization team, so the fix must not over-block legitimate callers on the add path.
    String token = dataConsumerToken(ns, "add");

    HttpResponse<String> response = putAssets(term.getId(), "add", assetsBody(table), token);

    assertAuthorizedBulkSuccess(response);
  }

  @Test
  void test_bulkRemoveGlossaryFromAssets_authorizedUser_succeeds(TestNamespace ns)
      throws Exception {
    GlossaryTerm term = createGlossaryTermForBulk(ns, "authz_rm_ok");
    Table table = createTableTaggedWithTerm(ns, term, "authz_rm_ok");
    String token = dataConsumerToken(ns, "rm");

    HttpResponse<String> response = putAssets(term.getId(), "remove", assetsBody(table), token);

    assertAuthorizedBulkSuccess(response);
  }

  @Test
  void test_bulkRemoveGlossaryFromAssets_columnAsset_authorizedUser_succeeds(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    GlossaryTerm term = createGlossaryTermForBulk(ns, "authz_col_ok");
    Table table = createTableWithColumnTaggedWithTerm(ns, term, "authz_col_ok");
    // A column is surfaced as a tableColumn asset but is edited through its table, so a user with
    // EDIT_GLOSSARY_TERMS on the table must be allowed to remove the column's term (not 403 because
    // the asset type is "tableColumn").
    String token = dataConsumerToken(ns, "col_ok");

    HttpResponse<String> response =
        putAssets(term.getId(), "remove", columnAssetBody(table), token);

    assertAuthorizedBulkSuccess(response);
    assertFalse(
        columnHasTag(admin, table.getId(), "id", term.getFullyQualifiedName()),
        "Glossary term must be removed from the column when the caller is authorized");
  }

  @Test
  void test_bulkRemoveGlossaryFromAssets_columnAsset_deniedUser_isRefused(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    GlossaryTerm term = createGlossaryTermForBulk(ns, "authz_col_deny");
    Table table = createTableWithColumnTaggedWithTerm(ns, term, "authz_col_deny");
    String token = deniedGlossaryEditToken(ns, "col");

    HttpResponse<String> response =
        putAssets(term.getId(), "remove", columnAssetBody(table), token);

    assertRefusedAsset(response);
    assertTrue(
        columnHasTag(admin, table.getId(), "id", term.getFullyQualifiedName()),
        "Glossary term must remain on the column when the caller is denied");
  }

  private String assetsBody(Table table) {
    return "{\"assets\":[{\"id\":\"" + table.getId() + "\",\"type\":\"table\"}],\"dryRun\":false}";
  }

  private String columnAssetBody(Table table) {
    // Columns are referenced by FQN. @Valid requires a non-null id on each asset, but neither the
    // authorization (which maps a column to its parent table) nor the repository (which resolves
    // the
    // column by FQN) uses the id value, mirroring the tableColumn asset the Assets page sends.
    String columnFqn = table.getFullyQualifiedName() + ".id";
    return "{\"assets\":[{\"id\":\""
        + UUID.randomUUID()
        + "\",\"type\":\"tableColumn\",\"fullyQualifiedName\":\""
        + columnFqn
        + "\"}],\"dryRun\":false}";
  }

  private Table createTableWithColumnTaggedWithTerm(
      TestNamespace ns, GlossaryTerm term, String suffix) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createBareTable(ns, suffix);
    TagLabel termLabel =
        new TagLabel()
            .withTagFQN(term.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);
    Table fetched = client.tables().get(table.getId().toString(), "columns,tags");
    fetched.getColumns().get(0).setTags(List.of(termLabel));
    Table tagged = client.tables().update(table.getId().toString(), fetched);
    assertTrue(
        columnHasTag(client, table.getId(), "id", term.getFullyQualifiedName()),
        "Precondition: the column should carry the glossary term before the bulk remove");
    return tagged;
  }

  private boolean columnHasTag(
      OpenMetadataClient client, UUID tableId, String columnName, String tagFqn) {
    Table refreshed = client.tables().get(tableId.toString(), "columns,tags");
    return refreshed.getColumns().stream()
        .filter(column -> columnName.equals(column.getName()))
        .findFirst()
        .map(
            column ->
                column.getTags() != null
                    && column.getTags().stream().anyMatch(t -> tagFqn.equals(t.getTagFQN())))
        .orElse(false);
  }

  private HttpResponse<String> putAssets(UUID termId, String action, String body, String token)
      throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(
                URI.create(
                    SdkClients.getServerUrl()
                        + "/v1/glossaryTerms/"
                        + termId
                        + "/assets/"
                        + action))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(body))
            .build();
    return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
  }

  /**
   * Asserts a bulk add/remove succeeded for an authorized caller, using only the synchronous
   * response so there is no read-after-write race: 200 (not 403) and the BulkOperationResult reports
   * the asset processed with no failures, which the endpoint only returns after applying the change.
   */
  private void assertAuthorizedBulkSuccess(HttpResponse<String> response) {
    assertEquals(
        200, response.statusCode(), "An authorized caller must not be blocked: " + response.body());
    BulkOperationResult result = JsonUtils.readValue(response.body(), BulkOperationResult.class);
    assertEquals(
        1,
        result.getNumberOfRowsPassed(),
        "The asset must be processed successfully for an authorized caller: " + response.body());
    assertTrue(
        result.getFailedRequest() == null || result.getFailedRequest().isEmpty(),
        "No asset must fail for an authorized caller: " + response.body());
  }

  /** The only asset of the request is reported as refused: a failed row naming the operation. */
  private void assertRefusedAsset(HttpResponse<String> response) {
    assertEquals(200, response.statusCode(), response.body());
    BulkOperationResult result = JsonUtils.readValue(response.body(), BulkOperationResult.class);
    assertEquals(ApiStatus.FAILURE, result.getStatus(), response.body());
    assertEquals(0, result.getNumberOfRowsPassed(), response.body());
    assertEquals(1, result.getFailedRequest().size(), response.body());
    assertTrue(
        result.getFailedRequest().getFirst().getMessage().contains("EditGlossaryTerms"),
        response.body());
  }

  /**
   * A token for a user explicitly denied EDIT_GLOSSARY_TERMS. Every user inherits the DataConsumer
   * role (which allows glossary-term edits on all assets) from the Organization team, so a genuinely
   * restricted caller needs an explicit DENY rule; deny wins over the inherited allow.
   */
  private String deniedGlossaryEditToken(TestNamespace ns, String suffix) {
    return deniedGlossaryOperationToken(ns, suffix, MetadataOperation.EDIT_GLOSSARY_TERMS);
  }

  private String dataConsumerToken(TestNamespace ns, String suffix) {
    String prefix = ns.shortPrefix("gtConsumer_" + suffix);
    String email = prefix + "@test.openmetadata.org";
    User user =
        SdkClients.adminClient().users().create(new CreateUser().withName(prefix).withEmail(email));
    return JwtAuthProvider.tokenFor(user.getEmail(), user.getEmail(), new String[] {}, 3600);
  }
}
