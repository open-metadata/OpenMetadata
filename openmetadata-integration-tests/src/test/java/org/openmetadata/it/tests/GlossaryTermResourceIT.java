package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.it.util.SearchDocs.awaitDoc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.engine.RuntimeService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.factories.TopicTestFactory;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.GovernanceWorkflowActions;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SearchDocs;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.AddGlossaryToAssetsRequest;
import org.openmetadata.schema.api.ValidateGlossaryTagsRequest;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.MoveGlossaryTermRequest;
import org.openmetadata.schema.api.data.TermReference;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.domains.CreateDomain.DomainType;
import org.openmetadata.schema.api.feed.CreateConversation;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.tasks.CreateTask;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.data.Topic;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.feed.Conversation;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.BulkCreateConflictPolicy;
import org.openmetadata.schema.type.BulkCreateItemResult.Reason;
import org.openmetadata.schema.type.BulkCreateResult;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.DescriptionUpdatePayload;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TaskCategory;
import org.openmetadata.schema.type.TaskEntityStatus;
import org.openmetadata.schema.type.TaskEntityType;
import org.openmetadata.schema.type.TermRelation;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.fluent.Databases;
import org.openmetadata.sdk.fluent.GlossaryTerms;
import org.openmetadata.sdk.fluent.builders.ColumnBuilder;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.Entity;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.resources.settings.SettingsCache;

/**
 * Integration tests for GlossaryTerm entity operations.
 *
 * <p>Extends BaseEntityIT to inherit common entity tests. Adds glossary term-specific tests for
 * parent-child relationships, synonyms, and related terms.
 *
 * <p>Migrated from: org.openmetadata.service.resources.glossary.GlossaryTermResourceTest
 */
@Execution(ExecutionMode.CONCURRENT)
public class GlossaryTermResourceIT extends BaseEntityIT<GlossaryTerm, CreateGlossaryTerm> {

  // Disable tests that don't apply to GlossaryTerm
  {
    supportsFollowers = false; // GlossaryTerm doesn't support followers directly
    supportsAsyncDelete = true;
    supportsCustomExtension = true;
    // GlossaryTerm export is done through Glossary endpoint, not GlossaryTerm endpoint
    // The Glossary export (/v1/glossaries/name/{name}/export) exports all terms in that glossary
    supportsImportExport = false;
    supportsDataProductAssetsSearch = false;
    supportsListHistoryByTimestamp = true;
  }

  /** The glossary term picker searches this index, so a deleted glossary term must leave it. */
  @Test
  void test_hardDeletedGlossaryTerm_leavesTheGlossaryTermSearchIndex(TestNamespace ns) {
    assertHardDeleteRemovesSearchDocument(ns);
  }

  private Glossary lastCreatedGlossary;

  // ===================================================================
  // ABSTRACT METHOD IMPLEMENTATIONS (Required by BaseEntityIT)
  // ===================================================================

  // Without reviewers the minimal entity has nobody to review it, so it starts approved.
  @Override
  protected EntityStatus expectedInitialEntityStatus() {
    return EntityStatus.APPROVED;
  }

  @Override
  protected CreateGlossaryTerm createMinimalRequest(TestNamespace ns) {
    Glossary glossary;
    if (lastCreatedGlossary != null) {
      glossary = lastCreatedGlossary;
    } else {
      glossary = getOrCreateGlossary(ns);
    }

    return new CreateGlossaryTerm()
        .withName(ns.prefix("term"))
        .withGlossary(glossary.getFullyQualifiedName())
        .withDescription("Test glossary term created by integration test");
  }

  @Override
  protected CreateGlossaryTerm createRequest(String name, TestNamespace ns) {
    Glossary glossary = getOrCreateGlossary(ns);

    return new CreateGlossaryTerm()
        .withName(name)
        .withGlossary(glossary.getFullyQualifiedName())
        .withDescription("Test glossary term");
  }

  private Glossary getOrCreateGlossary(TestNamespace ns) {
    String glossaryName = ns.prefix("glossary");
    try {
      return SdkClients.adminClient().glossaries().getByName(glossaryName);
    } catch (Exception e) {
      CreateGlossary createGlossary =
          new CreateGlossary().withName(glossaryName).withDescription("Test glossary for terms");
      return SdkClients.adminClient().glossaries().create(createGlossary);
    }
  }

  @Override
  protected GlossaryTerm createEntity(CreateGlossaryTerm createRequest) {
    return SdkClients.adminClient().glossaryTerms().create(createRequest);
  }

  @Override
  protected GlossaryTerm getEntity(String id) {
    return SdkClients.adminClient().glossaryTerms().get(id);
  }

  @Override
  protected GlossaryTerm getEntityByName(String fqn) {
    return SdkClients.adminClient().glossaryTerms().getByName(fqn);
  }

  @Override
  protected GlossaryTerm patchEntity(String id, GlossaryTerm entity) {
    return SdkClients.adminClient().glossaryTerms().update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    SdkClients.adminClient().glossaryTerms().delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    SdkClients.adminClient().glossaryTerms().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    java.util.Map<String, String> params = new java.util.HashMap<>();
    params.put("hardDelete", "true");
    SdkClients.adminClient().glossaryTerms().delete(id, params);
  }

  @Override
  protected String getEntityType() {
    return "glossaryTerm";
  }

  @Override
  protected void validateCreatedEntity(GlossaryTerm entity, CreateGlossaryTerm createRequest) {
    assertEquals(createRequest.getName(), entity.getName());
    assertNotNull(entity.getGlossary(), "GlossaryTerm must have a parent glossary");

    if (createRequest.getDescription() != null) {
      assertEquals(createRequest.getDescription(), entity.getDescription());
    }

    assertTrue(
        entity.getFullyQualifiedName().contains(entity.getName()), "FQN should contain term name");
  }

  @Override
  protected ListResponse<GlossaryTerm> listEntities(ListParams params) {
    return SdkClients.adminClient().glossaryTerms().list(params);
  }

  @Override
  protected GlossaryTerm getEntityWithFields(String id, String fields) {
    return SdkClients.adminClient().glossaryTerms().get(id, fields);
  }

  @Override
  protected GlossaryTerm getEntityByNameWithFields(String fqn, String fields) {
    return SdkClients.adminClient().glossaryTerms().getByName(fqn, fields);
  }

  @Override
  protected GlossaryTerm getEntityIncludeDeleted(String id) {
    return SdkClients.adminClient().glossaryTerms().get(id, null, "deleted");
  }

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return SdkClients.adminClient().glossaryTerms().getVersionList(id);
  }

  @Override
  protected GlossaryTerm getVersion(UUID id, Double version) {
    return SdkClients.adminClient().glossaryTerms().getVersion(id.toString(), version);
  }

  @Override
  protected org.openmetadata.sdk.services.EntityServiceBase<GlossaryTerm> getEntityService() {
    return SdkClients.adminClient().glossaryTerms();
  }

  @Override
  protected String getImportExportContainerName(TestNamespace ns) {
    if (lastCreatedGlossary == null) {
      // Create a glossary to use as container
      CreateGlossary glossaryRequest = new CreateGlossary();
      glossaryRequest.setName(ns.prefix("export_glossary"));
      glossaryRequest.setDescription("Glossary for export testing");
      lastCreatedGlossary = SdkClients.adminClient().glossaries().create(glossaryRequest);
    }
    return lastCreatedGlossary.getFullyQualifiedName();
  }

  // ===================================================================
  // GLOSSARY TERM-SPECIFIC TESTS
  // ===================================================================

  @Test
  void test_parentTermChildrenCountFollowsItsChildrenInSearch(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);
    GlossaryTerm parent = createEntity(countedTerm(ns, "counted_parent", glossary, null));
    GlossaryTerm other = createEntity(countedTerm(ns, "counted_other", glossary, null));
    GlossaryTerm child = createEntity(countedTerm(ns, "counted_child", glossary, parent));
    awaitChildrenCount(parent, 1);

    GlossaryTerm moving = client.glossaryTerms().get(child.getId().toString(), "parent");
    moving.setParent(other.getEntityReference());
    client.glossaryTerms().update(child.getId().toString(), moving);
    awaitChildrenCount(parent, 0);
    awaitChildrenCount(other, 1);

    // A CSV import matches the term by glossary and name, so a new parent column moves it back.
    String movedBack =
        client
            .glossaries()
            .exportCsv(glossary.getName())
            .lines()
            .map(
                line ->
                    line.contains(child.getName())
                        ? line.replace(
                            other.getFullyQualifiedName(), parent.getFullyQualifiedName())
                        : line)
            .collect(Collectors.joining("\n", "", "\n"));
    CsvImportResult imported =
        JsonUtils.readValue(
            client.glossaries().importCsv(glossary.getName(), movedBack, false),
            CsvImportResult.class);
    assertEquals(0, imported.getNumberOfRowsFailed(), imported.getImportResultsCsv());
    awaitChildrenCount(other, 0);
    awaitChildrenCount(parent, 1);

    // The count includes soft-deleted terms, as REST reports it, so only a hard delete lowers it.
    client.glossaryTerms().delete(child.getId().toString(), Map.of("hardDelete", "true"));
    awaitChildrenCount(parent, 0);
  }

  private static CreateGlossaryTerm countedTerm(
      TestNamespace ns, String name, Glossary glossary, GlossaryTerm parent) {
    return new CreateGlossaryTerm()
        .withName(ns.prefix(name))
        .withGlossary(glossary.getFullyQualifiedName())
        .withParent(parent == null ? null : parent.getFullyQualifiedName())
        .withDescription("Counted term");
  }

  private static void awaitChildrenCount(GlossaryTerm term, int count) {
    awaitDoc(
        "glossary_term_search_index",
        term.getId(),
        doc -> doc.has("childrenCount") && doc.path("childrenCount").asInt() == count);
  }

  @Test
  void post_glossaryTermWithSynonyms_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_synonyms"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with synonyms")
            .withSynonyms(List.of("alias1", "alias2", "alias3"));

    GlossaryTerm term = createEntity(request);
    assertNotNull(term);
    assertNotNull(term.getSynonyms());
    assertEquals(3, term.getSynonyms().size());
    assertTrue(term.getSynonyms().contains("alias1"));
  }

  @Test
  void post_glossaryTermWithReferences_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_refs"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with references")
            .withReferences(
                List.of(
                    new TermReference()
                        .withName("Wikipedia")
                        .withEndpoint(URI.create("https://wikipedia.org")),
                    new TermReference()
                        .withName("Documentation")
                        .withEndpoint(URI.create("https://docs.example.com"))));

    GlossaryTerm term = createEntity(request);
    assertNotNull(term);
    assertNotNull(term.getReferences());
    assertEquals(2, term.getReferences().size());
  }

  @Test
  void post_childGlossaryTerm_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create parent term
    CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("parent_term"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Parent term");

    GlossaryTerm parentTerm = createEntity(parentRequest);
    assertNotNull(parentTerm);

    // Create child term under parent
    CreateGlossaryTerm childRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("child_term"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(parentTerm.getFullyQualifiedName())
            .withDescription("Child term");

    GlossaryTerm childTerm = createEntity(childRequest);
    assertNotNull(childTerm);
    assertNotNull(childTerm.getParent());
    assertEquals(parentTerm.getId(), childTerm.getParent().getId());
  }

  @Test
  void put_glossaryTermDescription_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_update_desc"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Initial description");

    GlossaryTerm term = createEntity(request);
    assertEquals("Initial description", term.getDescription());

    // Update description
    term.setDescription("Updated description");
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertEquals("Updated description", updated.getDescription());
  }

  @Test
  void test_glossaryTermNameUniquenessWithinGlossary(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create first term
    String termName = ns.prefix("unique_term");
    CreateGlossaryTerm request1 =
        new CreateGlossaryTerm()
            .withName(termName)
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("First term");

    GlossaryTerm term1 = createEntity(request1);
    assertNotNull(term1);

    // Attempt to create duplicate within same glossary
    CreateGlossaryTerm request2 =
        new CreateGlossaryTerm()
            .withName(termName)
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Duplicate term");

    assertThrows(
        Exception.class,
        () -> createEntity(request2),
        "Creating duplicate term in same glossary should fail");
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void createMany_skipsExistingAndRepeatedNames(boolean softDeleted, TestNamespace ns) {
    final Glossary glossary =
        GlossaryTestFactory.createWithName(ns, "bulk_existing_" + softDeleted);
    final CreateGlossaryTerm existingRequest =
        new CreateGlossaryTerm()
            .withName("existing")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Existing description");
    final GlossaryTerm existing = createEntity(existingRequest);
    if (softDeleted) {
      deleteEntity(existing.getId().toString());
    }
    final CreateGlossaryTerm fresh =
        new CreateGlossaryTerm()
            .withName("fresh")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("First occurrence");
    final CreateGlossaryTerm repeated =
        new CreateGlossaryTerm()
            .withName(fresh.getName())
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Must not replace the first occurrence");
    existingRequest.setDescription("Must not overwrite the existing term");

    final List<GlossaryTerm> created = createManyTerms(List.of(fresh, existingRequest, repeated));

    assertEquals(List.of(fresh.getName()), created.stream().map(GlossaryTerm::getName).toList());
    assertEquals(
        fresh.getDescription(), getEntity(created.getFirst().getId().toString()).getDescription());
    final GlossaryTerm stored =
        SdkClients.adminClient().glossaryTerms().get(existing.getId().toString(), "", "all");
    assertEquals(existing.getDescription(), stored.getDescription());
    assertEquals(softDeleted, stored.getDeleted());
    assertTrue(createManyTerms(List.of(existingRequest)).isEmpty());
  }

  @Test
  void createMany_sameNameInDifferentGlossariesCreatesBoth(TestNamespace ns) {
    final Glossary first = GlossaryTestFactory.createWithName(ns, "first");
    final Glossary second = GlossaryTestFactory.createWithName(ns, "second");
    final List<GlossaryTerm> created =
        createManyTerms(
            List.of(
                new CreateGlossaryTerm()
                    .withName("shared")
                    .withGlossary(first.getFullyQualifiedName())
                    .withDescription("First"),
                new CreateGlossaryTerm()
                    .withName("shared")
                    .withGlossary(second.getFullyQualifiedName())
                    .withDescription("Second")));

    assertEquals(2, created.size());
    assertNotEquals(
        created.getFirst().getFullyQualifiedName(), created.getLast().getFullyQualifiedName());
  }

  @Test
  void createMany_sameNameUnderDifferentParentReportsValidationFailure(TestNamespace ns) {
    final Glossary glossary = GlossaryTestFactory.createWithName(ns, "different_parent");
    final CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName("parent")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Parent term");
    final GlossaryTerm parent = createEntity(parentRequest);
    final CreateGlossaryTerm existingRequest =
        new CreateGlossaryTerm()
            .withName("shared")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Existing root term");
    createEntity(existingRequest);
    existingRequest.setParent(parent.getFullyQualifiedName());
    final CreateGlossaryTerm fresh =
        new CreateGlossaryTerm()
            .withName("fresh")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Fresh term");

    final BulkCreateResult result =
        SdkClients.adminClient()
            .glossaryTerms()
            .createMany(List.of(fresh, existingRequest), BulkCreateConflictPolicy.SKIP);
    assertEquals(1, result.getCreatedCount());
    assertEquals(1, result.getFailedCount());
    assertEquals(Reason.VALIDATION_ERROR, result.getResults().getLast().getReason());
    assertFalse(result.getResults().getLast().getMessage().isBlank());
    assertNull(result.getResults().getLast().getId());
    assertEquals(
        fresh.getName(), getEntity(result.getResults().getFirst().getId().toString()).getName());
  }

  private List<GlossaryTerm> createManyTerms(List<CreateGlossaryTerm> requests) {
    final String response =
        SdkClients.adminClient()
            .getHttpClient()
            .executeForString(HttpMethod.POST, "/v1/glossaryTerms/createMany", requests);
    return JsonUtils.readObjects(response, GlossaryTerm.class);
  }

  @Test
  void createMany_firstValidOccurrenceWinsAfterMappingFailure(TestNamespace ns) {
    final Glossary glossary = GlossaryTestFactory.createSimple(ns);
    final CreateGlossaryTerm fresh =
        new CreateGlossaryTerm()
            .withName("fresh")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Valid");
    final CreateGlossaryTerm invalid =
        new CreateGlossaryTerm()
            .withName(fresh.getName())
            .withGlossary(glossary.getFullyQualifiedName())
            .withRelatedTerms(List.of(ns.prefix("missing_term")))
            .withDescription("Invalid reference");

    final BulkCreateResult result = GlossaryTerms.createMany(List.of(invalid, fresh)).execute();
    assertEquals(1, result.getCreatedCount());
    assertEquals(1, result.getFailedCount());
    assertEquals(0, result.getResults().getFirst().getIndex());
    assertEquals(Reason.VALIDATION_ERROR, result.getResults().getFirst().getReason());
    assertTrue(result.getResults().getFirst().getMessage().contains("not found"));
    assertNull(result.getResults().getFirst().getId());
    assertEquals(
        fresh.getName(), getEntity(result.getResults().getLast().getId().toString()).getName());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void createMany_failPolicyPreservesExistingTerms(boolean softDeleted, TestNamespace ns) {
    final Glossary glossary = GlossaryTestFactory.createWithName(ns, "fail_policy_" + softDeleted);
    final CreateGlossaryTerm existingRequest =
        new CreateGlossaryTerm()
            .withName("existing")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Original");
    final GlossaryTerm existing = createEntity(existingRequest);
    if (softDeleted) {
      deleteEntity(existing.getId().toString());
    }
    existingRequest.setDescription("Must not overwrite");
    final CreateGlossaryTerm fresh =
        new CreateGlossaryTerm()
            .withName("fresh")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("New");
    final BulkCreateResult result =
        GlossaryTerms.createMany(List.of(existingRequest, fresh, fresh))
            .onConflict(BulkCreateConflictPolicy.FAIL)
            .execute();

    assertEquals(1, result.getCreatedCount());
    assertEquals(0, result.getSkippedCount());
    assertEquals(2, result.getFailedCount());
    assertNull(result.getResults().getFirst().getId());
    assertEquals(Reason.ALREADY_EXISTS, result.getResults().getFirst().getReason());
    assertEquals(Reason.DUPLICATE_IN_REQUEST, result.getResults().getLast().getReason());
    final GlossaryTerm stored =
        SdkClients.adminClient().glossaryTerms().get(existing.getId().toString(), "", "all");
    assertEquals(softDeleted, stored.getDeleted());
    assertEquals(existing.getDescription(), stored.getDescription());
  }

  @Test
  void createMany_withoutPolicyRejectsInvalidTermsBeforeWriting(TestNamespace ns) {
    final Glossary glossary = GlossaryTestFactory.createSimple(ns);
    final CreateGlossaryTerm fresh =
        new CreateGlossaryTerm()
            .withName("fresh")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Valid");
    final CreateGlossaryTerm invalid =
        new CreateGlossaryTerm()
            .withName("invalid")
            .withGlossary(ns.prefix("missing_glossary"))
            .withDescription("Invalid");
    final OpenMetadataException error =
        assertThrows(OpenMetadataException.class, () -> createManyTerms(List.of(fresh, invalid)));
    assertEquals(404, error.getStatusCode());
    assertEquals(
        List.of(fresh.getName()),
        createManyTerms(List.of(fresh)).stream().map(GlossaryTerm::getName).toList());
  }

  @ParameterizedTest
  @ValueSource(strings = {"skip", "fail"})
  void createMany_conflictsDoNotExposeUnreadableEntityIds(String policy, TestNamespace ns)
      throws Exception {
    final Glossary glossary = GlossaryTestFactory.createWithName(ns, "no_read_" + policy);
    final CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName("existing")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Original");
    final GlossaryTerm existing = createEntity(request);
    final String token =
        deniedGlossaryOperationToken(ns, "noRead_" + policy, MetadataOperation.VIEW_BASIC);
    final HttpClient client = HttpClient.newHttpClient();
    final String path = SdkClients.getServerUrl() + "/v1/glossaryTerms";
    final HttpResponse<String> read =
        client.send(
            HttpRequest.newBuilder()
                .uri(URI.create(path + "/" + existing.getId()))
                .header("Authorization", "Bearer " + token)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(403, read.statusCode(), read.body());
    final HttpResponse<String> response =
        client.send(
            HttpRequest.newBuilder()
                .uri(URI.create(path + "/createMany?onConflict=" + policy))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtils.pojoToJson(List.of(request))))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, response.statusCode(), response.body());
    final BulkCreateResult result = JsonUtils.readValue(response.body(), BulkCreateResult.class);
    assertEquals(Reason.ALREADY_EXISTS, result.getResults().getFirst().getReason());
    assertNull(result.getResults().getFirst().getId());
    assertFalse(response.body().contains(existing.getId().toString()));
  }

  /**
   * ADR:2026-11-03-a-listing-returns-only-rows-the-caller-may-read: a term a deny rule refuses is
   * left out of its glossary's listing, and reading it by name is refused, which is what sends the
   * UI to its permission page.
   */
  @Test
  void listing_leavesOutATermADenyRuleRefuses(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String prefix = ns.shortPrefix("gtDenyList");
    Classification classification =
        admin
            .classifications()
            .create(
                new CreateClassification()
                    .withName(prefix + "_cls")
                    .withDescription("Classification a deny rule matches"));
    String secret =
        admin
            .tags()
            .create(
                new CreateTag()
                    .withName("secret")
                    .withDescription("Tag a deny rule hides")
                    .withClassification(classification.getFullyQualifiedName()))
            .getFullyQualifiedName();
    Glossary glossary = GlossaryTestFactory.createSimple(ns);
    GlossaryTerm hidden =
        createEntity(
            new CreateGlossaryTerm()
                .withName("hidden")
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Carries the secret tag")
                .withTags(
                    List.of(
                        new TagLabel()
                            .withTagFQN(secret)
                            .withSource(TagLabel.TagSource.CLASSIFICATION)
                            .withLabelType(TagLabel.LabelType.MANUAL)
                            .withState(TagLabel.State.CONFIRMED))));
    GlossaryTerm visible =
        createEntity(
            new CreateGlossaryTerm()
                .withName("visible")
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Carries no tag"));
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(prefix + "_pol")
                    .withRules(
                        List.of(
                            new Rule()
                                .withName("denySecret")
                                .withResources(List.of("All"))
                                .withOperations(List.of(MetadataOperation.ALL))
                                .withEffect(Rule.Effect.DENY)
                                .withCondition("matchAllTags('" + secret + "')"))));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(prefix + "_role")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    String email = prefix + "@test.openmetadata.org";
    admin
        .users()
        .create(
            new CreateUser().withName(prefix).withEmail(email).withRoles(List.of(role.getId())));
    String token = JwtAuthProvider.tokenFor(email, email, new String[] {}, 3600);
    HttpClient client = HttpClient.newHttpClient();
    String base = SdkClients.getServerUrl() + "/v1/glossaryTerms";

    HttpResponse<String> listing =
        client.send(
            HttpRequest.newBuilder()
                .uri(URI.create(base + "?limit=50&glossary=" + glossary.getId()))
                .header("Authorization", "Bearer " + token)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, listing.statusCode(), listing.body());
    List<String> ids = new ArrayList<>();
    JsonUtils.readTree(listing.body()).path("data").forEach(t -> ids.add(t.path("id").asText()));
    assertEquals(List.of(visible.getId().toString()), ids, listing.body());

    HttpResponse<String> byName =
        client.send(
            HttpRequest.newBuilder()
                .uri(URI.create(base + "/name/" + hidden.getFullyQualifiedName()))
                .header("Authorization", "Bearer " + token)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(403, byName.statusCode(), byName.body());
  }

  @Test
  void createMany_deniedCallerCannotCreateOrReadConflictIds(TestNamespace ns) throws Exception {
    final Glossary glossary = GlossaryTestFactory.createSimple(ns);
    final CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName("existing")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Original");
    final GlossaryTerm existing = createEntity(request);
    final String token = deniedGlossaryOperationToken(ns, "bulkCreate", MetadataOperation.CREATE);
    final HttpRequest httpRequest =
        HttpRequest.newBuilder()
            .uri(URI.create(SdkClients.getServerUrl() + "/v1/glossaryTerms/createMany"))
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(JsonUtils.pojoToJson(List.of(request))))
            .build();
    final HttpResponse<String> response =
        HttpClient.newHttpClient().send(httpRequest, HttpResponse.BodyHandlers.ofString());
    assertEquals(403, response.statusCode(), response.body());
    assertFalse(response.body().contains(existing.getId().toString()));
  }

  @Test
  void test_duplicateTermInGlossaryWithDottedName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // 1. Create a new glossary with a dot in its name
    String glossaryName = ns.prefix("dotted.glossary");
    CreateGlossary createGlossary =
        new CreateGlossary().withName(glossaryName).withDescription("Glossary with a dotted name");
    Glossary glossary = client.glossaries().create(createGlossary);
    assertEquals(glossaryName, glossary.getName());

    // 2. Create the first term
    String termName = "testTerm";
    CreateGlossaryTerm request1 =
        new CreateGlossaryTerm()
            .withName(termName)
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("First term in dotted glossary");

    GlossaryTerm term1 = createEntity(request1);
    assertNotNull(term1);
    assertEquals(termName, term1.getName());

    // 3. Attempt to create a duplicate term (case-insensitive) in the same glossary
    CreateGlossaryTerm request2 =
        new CreateGlossaryTerm()
            .withName(termName.toUpperCase()) // Using uppercase to test case-insensitivity
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Duplicate term in dotted glossary");

    // 4. Assert that the creation fails
    assertThrows(
        Exception.class,
        () -> createEntity(request2),
        "Creating a duplicate term in a glossary with a dotted name should fail");

    // 5. Attempt to create a duplicate term (case-insensitive - lowercase) in the same glossary
    CreateGlossaryTerm request3 =
        new CreateGlossaryTerm()
            .withName(termName.toLowerCase()) // Using lowercase to test case-insensitivity
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Duplicate term in dotted glossary");

    // 6. Assert that the creation fails
    assertThrows(
        Exception.class,
        () -> createEntity(request3),
        "Creating a duplicate term in a glossary with a dotted name should fail");
  }

  // ===================================================================
  // ADDITIONAL GLOSSARY TERM TESTS - Migrated from GlossaryTermResourceTest
  // ===================================================================

  @Test
  void post_glossaryTermWithRelatedTerms_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create first term
    CreateGlossaryTerm request1 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_related_1"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("First related term");
    GlossaryTerm term1 = createEntity(request1);

    // Create second term with related term reference
    CreateGlossaryTerm request2 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_related_2"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Second related term")
            .withRelatedTerms(List.of(term1.getFullyQualifiedName()));
    GlossaryTerm term2 = createEntity(request2);

    assertNotNull(term2);
    GlossaryTerm fetchedTerm2 =
        SdkClients.adminClient().glossaryTerms().get(term2.getId().toString(), "relatedTerms");
    assertNotNull(fetchedTerm2.getRelatedTerms());
    assertTrue(fetchedTerm2.getRelatedTerms().size() >= 1);
  }

  @Test
  void test_buildGlossaryTermNestedHierarchy(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create parent term
    CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("nested_parent"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Parent term");
    GlossaryTerm parent = createEntity(parentRequest);

    // Create child term
    CreateGlossaryTerm childRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("nested_child"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(parent.getFullyQualifiedName())
            .withDescription("Child term");
    GlossaryTerm child = createEntity(childRequest);

    // Create grandchild term
    CreateGlossaryTerm grandchildRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("nested_grandchild"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(child.getFullyQualifiedName())
            .withDescription("Grandchild term");
    GlossaryTerm grandchild = createEntity(grandchildRequest);

    assertNotNull(grandchild);
    assertEquals(child.getId(), grandchild.getParent().getId());
    assertTrue(grandchild.getFullyQualifiedName().contains(child.getName()));
    assertTrue(grandchild.getFullyQualifiedName().contains(parent.getName()));
  }

  @Test
  void test_glossaryTermVersionHistory(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_version"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Initial description");
    GlossaryTerm term = createEntity(request);
    Double initialVersion = term.getVersion();

    // Update to create new version
    term.setDescription("Updated description v2");
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertTrue(updated.getVersion() >= initialVersion);

    // Get version history
    EntityHistory history = getVersionHistory(term.getId());
    assertNotNull(history);
    assertNotNull(history.getVersions());
    assertTrue(history.getVersions().size() >= 1);

    // Get specific version
    GlossaryTerm version = getVersion(term.getId(), initialVersion);
    assertNotNull(version);
  }

  @Test
  void test_glossaryTermSoftDeleteAndRestore(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_soft_delete"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for soft delete test");
    GlossaryTerm term = createEntity(request);
    String termId = term.getId().toString();

    // Soft delete
    deleteEntity(termId);

    // Verify deleted
    GlossaryTerm deleted = getEntityIncludeDeleted(termId);
    assertTrue(deleted.getDeleted());

    // Restore
    restoreEntity(termId);

    // Verify restored
    GlossaryTerm restored = getEntity(termId);
    assertFalse(restored.getDeleted() != null && restored.getDeleted());
  }

  @Test
  void test_glossaryTermHardDelete(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_hard_delete"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for hard delete test");
    GlossaryTerm term = createEntity(request);
    String termId = term.getId().toString();

    // Hard delete
    hardDeleteEntity(termId);

    // Verify completely gone
    assertThrows(
        Exception.class,
        () -> getEntityIncludeDeleted(termId),
        "Hard deleted term should not be retrievable");
  }

  @Test
  void test_listGlossaryTermsWithPagination(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create multiple terms
    for (int i = 0; i < 5; i++) {
      CreateGlossaryTerm request =
          new CreateGlossaryTerm()
              .withName(ns.prefix("paginated_term_" + i))
              .withGlossary(glossary.getFullyQualifiedName())
              .withDescription("Paginated term " + i);
      createEntity(request);
    }

    // List with pagination
    ListParams params = new ListParams();
    params.setLimit(2);
    ListResponse<GlossaryTerm> page1 = listEntities(params);

    assertNotNull(page1);
    assertNotNull(page1.getData());
    assertNotNull(page1.getPaging());
  }

  @Test
  void test_listGlossaryTerms(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a new unique glossary for this test
    CreateGlossary createGlossary =
        new CreateGlossary()
            .withName(ns.prefix("list_glossary"))
            .withDescription("Glossary for list test");
    Glossary glossary = client.glossaries().create(createGlossary);

    // Create terms in the glossary
    for (int i = 0; i < 3; i++) {
      CreateGlossaryTerm request =
          new CreateGlossaryTerm()
              .withName(ns.prefix("filter_term_" + i))
              .withGlossary(glossary.getFullyQualifiedName())
              .withDescription("Term for filter test " + i);
      createEntity(request);
    }

    // List all terms - basic verification
    ListParams params = new ListParams();
    params.setLimit(100);
    ListResponse<GlossaryTerm> terms = listEntities(params);

    assertNotNull(terms);
    assertNotNull(terms.getData());
    assertTrue(terms.getData().size() >= 3);
  }

  @Test
  void test_glossaryTermWithOwner(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_with_owner"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with owner")
            .withOwners(List.of(testUser1().getEntityReference()));

    GlossaryTerm term = createEntity(request);
    assertNotNull(term.getOwners());
    assertFalse(term.getOwners().isEmpty());
    assertEquals(testUser1().getId(), term.getOwners().get(0).getId());
  }

  @Test
  void test_glossaryTermWithReviewers(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_with_reviewers"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with reviewers")
            .withReviewers(List.of(testUser1().getEntityReference()));

    GlossaryTerm term = createEntity(request);
    assertNotNull(term);

    // Fetch with reviewers field
    GlossaryTerm fetched = client.glossaryTerms().get(term.getId().toString(), "reviewers");
    assertNotNull(fetched.getReviewers());
  }

  enum StatusWrite {
    DIRECT,
    WORKFLOW_COMMIT,
    WORKFLOW_ROLLBACK
  }

  @ParameterizedTest
  @EnumSource(StatusWrite.class)
  void approvingATermClosesItsWorkflowApprovalTask(StatusWrite writer, TestNamespace ns) {
    Glossary glossary =
        SdkClients.adminClient()
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("stage_" + writer))
                    .withDescription("Glossary for a status review"));
    GlossaryTerm term =
        createEntity(
            new CreateGlossaryTerm()
                .withName("reviewed_term")
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Term with a pending status review")
                .withReviewers(List.of(testUser1().getEntityReference())));
    Task review = ChangeRequestITSupport.awaitOpenApprovalTask(term.getFullyQualifiedName());
    assertNotNull(review.getWorkflowInstanceId());
    String runId = review.getWorkflowInstanceId().toString();
    WorkflowHandler workflow = WorkflowHandler.getInstance();
    RuntimeService runtime = workflow.getRuntimeService();
    Awaitility.await()
        .atMost(Duration.ofSeconds(30))
        .until(() -> workflow.hasActiveRuntimeTask(review.getId()));
    assertTrue(runtime.createProcessInstanceQuery().processInstanceBusinessKey(runId).count() > 0);
    assertEquals(EntityStatus.IN_REVIEW, getEntity(term.getId().toString()).getEntityStatus());

    // The deployed glossary workflow owns the stage. Write it outside the task resolution.
    Runnable approve =
        () ->
            GovernanceWorkflowActions.moveToStage(
                Entity.GLOSSARY_TERM, term.getId(), EntityStatus.APPROVED);
    runStatusWrite(writer, workflow, approve);

    Task closed = SdkClients.adminClient().tasks().get(review.getId().toString());
    assertEquals(TaskEntityStatus.Cancelled, closed.getStatus());
    assertEquals("Approved the glossary term", closed.getResolution().getComment());
    assertEquals(EntityStatus.APPROVED, getEntity(term.getId().toString()).getEntityStatus());
    Awaitility.await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(
            () ->
                assertEquals(
                    0,
                    runtime
                        .createProcessInstanceQuery()
                        .processInstanceBusinessKey(runId)
                        .count()));
  }

  private static void runStatusWrite(
      StatusWrite writer, WorkflowHandler workflow, Runnable approve) {
    Runnable writeInEngine =
        () ->
            workflow
                .getManagementService()
                .executeCommand(
                    ignored -> {
                      approve.run();
                      if (writer == StatusWrite.WORKFLOW_ROLLBACK) {
                        throw new FlowableException(
                            "Roll back the engine command after the catalog write");
                      }
                      return null;
                    });
    switch (writer) {
      case DIRECT -> approve.run();
      case WORKFLOW_COMMIT -> writeInEngine.run();
      case WORKFLOW_ROLLBACK -> assertThrows(FlowableException.class, writeInEngine::run);
    }
  }

  @Test
  void test_glossaryApprovalTaskRemainsVisibleInGlossaryFeed(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    CreateGlossary glossaryRequest =
        new CreateGlossary()
            .withName(ns.prefix("glossary_task_visibility"))
            .withDescription("Glossary to validate approval task feed consistency")
            .withReviewers(List.of(testUser1().getEntityReference()));
    Glossary glossary = client.glossaries().create(glossaryRequest);

    GlossaryTerm term = null;
    Task approvalTask = null;
    try {
      CreateGlossaryTerm termRequest =
          new CreateGlossaryTerm()
              .withName(ns.prefix("term_task_visibility"))
              .withGlossary(glossary.getFullyQualifiedName())
              .withDescription("Term that should keep an open approval task visible in feed");
      term = client.glossaryTerms().create(termRequest);
      final String termName = term.getName();
      assertEquals(EntityStatus.DRAFT, term.getEntityStatus());

      User assigneeUser = client.users().getByName(testUser1().getName());
      CreateTask createTask =
          new CreateTask()
              .withName(ns.prefix("glossary-approval-task"))
              .withDescription("Please approve glossary term")
              .withAbout(String.format("<#E::glossaryTerm::%s>", term.getFullyQualifiedName()))
              .withCategory(TaskCategory.Approval)
              .withType(TaskEntityType.GlossaryApproval)
              .withAssignees(List.of(assigneeUser.getFullyQualifiedName()));
      approvalTask = client.tasks().create(createTask);
      assertNotNull(approvalTask);

      Awaitility.await("wait for open approval task to appear in glossary feed")
          .atMost(java.time.Duration.ofSeconds(60))
          .pollInterval(java.time.Duration.ofSeconds(2))
          .untilAsserted(
              () ->
                  assertTrue(
                      getOpenGlossaryTaskEntityNames(glossary.getFullyQualifiedName())
                          .contains(termName),
                      "Expected open approval task for created glossary term"));

      Awaitility.await("open approval task should not disappear before reviewer action")
          .during(java.time.Duration.ofSeconds(5))
          .atMost(java.time.Duration.ofSeconds(20))
          .pollInterval(java.time.Duration.ofMillis(500))
          .untilAsserted(
              () ->
                  assertTrue(
                      getOpenGlossaryTaskEntityNames(glossary.getFullyQualifiedName())
                          .contains(termName),
                      "Open approval task disappeared from glossary feed before resolution"));
    } finally {
      if (approvalTask != null) {
        client
            .tasks()
            .delete(approvalTask.getId().toString(), java.util.Map.of("hardDelete", "true"));
      }
      if (term != null) {
        client
            .glossaryTerms()
            .delete(term.getId().toString(), java.util.Map.of("hardDelete", "true"));
      }
      client
          .glossaries()
          .delete(glossary.getId().toString(), java.util.Map.of("hardDelete", "true"));
    }
  }

  private List<String> getOpenGlossaryTaskEntityNames(String glossaryFqn) throws Exception {
    ListResponse<Task> tasks =
        SdkClients.adminClient()
            .tasks()
            .listWithFilters(
                java.util.Map.of(
                    "type", TaskEntityType.GlossaryApproval.value(),
                    "statusGroup", "open",
                    "fields", "about",
                    "limit", "1000"));

    return tasks.getData().stream()
        .map(Task::getAbout)
        .filter(java.util.Objects::nonNull)
        .filter(reference -> reference.getFullyQualifiedName().startsWith(glossaryFqn + "."))
        .map(org.openmetadata.schema.type.EntityReference::getName)
        .toList();
  }

  @Test
  void patch_glossaryTermAddSynonyms(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_add_synonyms"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term to add synonyms");

    GlossaryTerm term = createEntity(request);
    assertTrue(term.getSynonyms() == null || term.getSynonyms().isEmpty());

    // Add synonyms
    term.setSynonyms(List.of("synonym1", "synonym2"));
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertNotNull(updated.getSynonyms());
    assertEquals(2, updated.getSynonyms().size());
  }

  @Test
  void patch_glossaryTermAddReferences(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_add_refs"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term to add references");

    GlossaryTerm term = createEntity(request);
    assertTrue(term.getReferences() == null || term.getReferences().isEmpty());

    // Add references
    term.setReferences(
        List.of(
            new TermReference().withName("Ref1").withEndpoint(URI.create("https://example.com/1")),
            new TermReference()
                .withName("Ref2")
                .withEndpoint(URI.create("https://example.com/2"))));
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertNotNull(updated.getReferences());
    assertEquals(2, updated.getReferences().size());
  }

  @Test
  void test_glossaryTermWithExtension(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_with_extension"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with extension data");

    GlossaryTerm term = createEntity(request);
    assertNotNull(term);
    assertNotNull(term.getGlossary());
  }

  @Test
  void test_glossaryTermDisplayName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_display"))
            .withDisplayName("My Custom Display Name")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with display name");

    GlossaryTerm term = createEntity(request);
    assertEquals("My Custom Display Name", term.getDisplayName());

    // Update display name
    term.setDisplayName("Updated Display Name");
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertEquals("Updated Display Name", updated.getDisplayName());
  }

  @Test
  void test_glossaryTermByName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_by_name"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for get by name test");

    GlossaryTerm term = createEntity(request);
    String fqn = term.getFullyQualifiedName();

    // Get by FQN
    GlossaryTerm fetched = getEntityByName(fqn);
    assertEquals(term.getId(), fetched.getId());
    assertEquals(term.getName(), fetched.getName());
  }

  @Test
  void test_createDuplicateGlossaryTerm_inDifferentGlossary(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create two glossaries
    CreateGlossary createGlossary1 =
        new CreateGlossary()
            .withName(ns.prefix("glossary_dup_1"))
            .withDescription("First glossary for duplicate test");
    Glossary glossary1 = client.glossaries().create(createGlossary1);

    CreateGlossary createGlossary2 =
        new CreateGlossary()
            .withName(ns.prefix("glossary_dup_2"))
            .withDescription("Second glossary for duplicate test");
    Glossary glossary2 = client.glossaries().create(createGlossary2);

    // Create term with same name in both glossaries - should succeed
    String termName = ns.prefix("duplicate_term");

    CreateGlossaryTerm request1 =
        new CreateGlossaryTerm()
            .withName(termName)
            .withGlossary(glossary1.getFullyQualifiedName())
            .withDescription("Term in first glossary");
    GlossaryTerm term1 = createEntity(request1);

    CreateGlossaryTerm request2 =
        new CreateGlossaryTerm()
            .withName(termName)
            .withGlossary(glossary2.getFullyQualifiedName())
            .withDescription("Term in second glossary");
    GlossaryTerm term2 = createEntity(request2);

    assertNotNull(term1);
    assertNotNull(term2);
    assertNotEquals(term1.getId(), term2.getId());
    assertEquals(term1.getName(), term2.getName());
    assertNotEquals(term1.getFullyQualifiedName(), term2.getFullyQualifiedName());
  }

  @Test
  void test_getImmediateChildrenGlossaryTermsWithParentFQN(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create parent term
    CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("parent_children"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Parent term");
    GlossaryTerm parent = createEntity(parentRequest);

    // Create children
    for (int i = 0; i < 3; i++) {
      CreateGlossaryTerm childRequest =
          new CreateGlossaryTerm()
              .withName(ns.prefix("child_" + i))
              .withGlossary(glossary.getFullyQualifiedName())
              .withParent(parent.getFullyQualifiedName())
              .withDescription("Child term " + i);
      createEntity(childRequest);
    }

    // Fetch parent with children field to verify children were created
    GlossaryTerm fetchedParent = client.glossaryTerms().get(parent.getId().toString(), "children");
    assertNotNull(fetchedParent);
    assertNotNull(fetchedParent.getChildren());
    assertEquals(3, fetchedParent.getChildren().size());
  }

  @Test
  void test_glossaryTermWithTags(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_with_tags"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with tags");

    GlossaryTerm term = createEntity(request);
    assertNotNull(term);

    // Fetch with tags field
    GlossaryTerm fetched = client.glossaryTerms().get(term.getId().toString(), "tags");
    assertNotNull(fetched);
  }

  @Test
  void test_glossaryTermFullyQualifiedName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_fqn_test"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for FQN test");

    GlossaryTerm term = createEntity(request);
    assertNotNull(term);
    assertNotNull(term.getFullyQualifiedName());
    assertTrue(term.getFullyQualifiedName().contains(glossary.getName()));
  }

  @Test
  void test_glossaryTermFQNFormat(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("fqn_format_term"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for FQN format test");

    GlossaryTerm term = createEntity(request);
    assertNotNull(term.getFullyQualifiedName());
    assertTrue(term.getFullyQualifiedName().startsWith(glossary.getName()));
    assertTrue(term.getFullyQualifiedName().contains(term.getName()));
  }

  @Test
  void test_glossaryTermWithMultipleSynonyms(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_multi_synonyms"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with multiple synonyms")
            .withSynonyms(List.of("syn1", "syn2", "syn3", "syn4", "syn5"));

    GlossaryTerm term = createEntity(request);
    assertNotNull(term.getSynonyms());
    assertEquals(5, term.getSynonyms().size());
    assertTrue(term.getSynonyms().containsAll(List.of("syn1", "syn2", "syn3", "syn4", "syn5")));
  }

  @Test
  void test_createGlossaryTermWithReferences(TestNamespace ns) {
    Glossary glossary = getOrCreateGlossary(ns);
    List<TermReference> references =
        List.of(
            new TermReference().withName("Ref1").withEndpoint(URI.create("https://example.com/1")),
            new TermReference().withName("Ref2").withEndpoint(URI.create("https://example.com/2")));

    GlossaryTerm created =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("term_create_refs"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Term created with references")
                .withReferences(references));

    assertEquals(references, created.getReferences());
    assertEquals(references, getEntity(created.getId().toString()).getReferences());
  }

  @Test
  void patch_glossaryTermDescription(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_patch_desc"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Original description");

    GlossaryTerm term = createEntity(request);
    assertEquals("Original description", term.getDescription());

    // Patch description
    term.setDescription("Patched description");
    GlossaryTerm patched = patchEntity(term.getId().toString(), term);
    assertEquals("Patched description", patched.getDescription());
    assertTrue(patched.getVersion() > term.getVersion());
  }

  @Test
  void test_glossaryTermChildCount(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create parent
    CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("parent_count"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Parent for child count test");
    GlossaryTerm parent = createEntity(parentRequest);

    // Create children
    for (int i = 0; i < 4; i++) {
      CreateGlossaryTerm childRequest =
          new CreateGlossaryTerm()
              .withName(ns.prefix("child_count_" + i))
              .withGlossary(glossary.getFullyQualifiedName())
              .withParent(parent.getFullyQualifiedName())
              .withDescription("Child " + i);
      createEntity(childRequest);
    }

    // Fetch parent with children field
    GlossaryTerm fetchedParent =
        SdkClients.adminClient().glossaryTerms().get(parent.getId().toString(), "childrenCount");
    assertNotNull(fetchedParent);
    // childrenCount might be available depending on the fields requested
  }

  @Test
  void patch_addDeleteReviewers(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create term without reviewers
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_reviewers"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for reviewer patch test");
    GlossaryTerm term = createEntity(request);
    assertTrue(term.getReviewers() == null || term.getReviewers().isEmpty());

    // Add reviewer
    term.setReviewers(List.of(testUser1().getEntityReference()));
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertNotNull(updated.getReviewers());
    assertEquals(1, updated.getReviewers().size());

    // Add another reviewer — re-fetch first so the patch diff contains only the
    // reviewer change. Adding the first reviewer triggers the async approval
    // workflow which flips entityStatus to IN_REVIEW; patching the stale
    // `updated` object (still APPROVED) would otherwise produce an IN_REVIEW ->
    // APPROVED status diff that checkUpdatedByReviewer rejects because admin is
    // not a reviewer.
    GlossaryTerm fresh1 = SdkClients.adminClient().glossaryTerms().get(updated.getId().toString());
    fresh1.setReviewers(
        List.of(testUser1().getEntityReference(), testUser2().getEntityReference()));
    GlossaryTerm updated2 = patchEntity(fresh1.getId().toString(), fresh1);
    assertNotNull(updated2.getReviewers());
    assertTrue(updated2.getReviewers().size() >= 2);

    // Remove a reviewer — re-fetch to pick up any async entityStatus change from the approval
    // workflow so the patch diff contains only the reviewer removal, not an unintended status
    // change
    GlossaryTerm fresh2 = SdkClients.adminClient().glossaryTerms().get(updated2.getId().toString());
    fresh2.setReviewers(List.of(testUser2().getEntityReference()));
    GlossaryTerm updated3 = patchEntity(fresh2.getId().toString(), fresh2);
    assertNotNull(updated3.getReviewers());
    assertEquals(1, updated3.getReviewers().size());
  }

  @Test
  void patch_addDeleteReferences(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create term without references
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_references"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for reference patch test");
    GlossaryTerm term = createEntity(request);

    // Add reference
    org.openmetadata.schema.api.data.TermReference ref1 =
        new org.openmetadata.schema.api.data.TermReference()
            .withName("reference1")
            .withEndpoint(java.net.URI.create("http://reference1.example.com"));
    term.setReferences(List.of(ref1));
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertNotNull(updated.getReferences());
    assertEquals(1, updated.getReferences().size());

    // Add another reference
    org.openmetadata.schema.api.data.TermReference ref2 =
        new org.openmetadata.schema.api.data.TermReference()
            .withName("reference2")
            .withEndpoint(java.net.URI.create("http://reference2.example.com"));
    updated.setReferences(List.of(ref1, ref2));
    GlossaryTerm updated2 = patchEntity(updated.getId().toString(), updated);
    assertNotNull(updated2.getReferences());
    assertEquals(2, updated2.getReferences().size());

    // Remove a reference
    updated2.setReferences(List.of(ref2));
    GlossaryTerm updated3 = patchEntity(updated2.getId().toString(), updated2);
    assertNotNull(updated3.getReferences());
    assertEquals(1, updated3.getReferences().size());
  }

  @Test
  void patch_addSameRelatedTermWithDifferentRelationTypes(TestNamespace ns) {
    // Reproduces the bug where adding the same related term with multiple relation types
    // via separate PATCH calls collapses to a single relation. The entity_relationship row
    // is keyed on (fromId, toId, relation) without the JSON-encoded relationType, so the
    // second add UPSERTs over the first one and only the last relationType survives.
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm sourceRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_multi_rel_source"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Source term for multi relation-type test");
    GlossaryTerm sourceTerm = createEntity(sourceRequest);

    CreateGlossaryTerm relatedRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_multi_rel_target"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Related term referenced with multiple relation types");
    GlossaryTerm relatedTerm = createEntity(relatedRequest);

    GlossaryTerm v1 = client.glossaryTerms().get(sourceTerm.getId().toString(), "relatedTerms");
    v1.setRelatedTerms(
        List.of(
            new TermRelation()
                .withTerm(relatedTerm.getEntityReference())
                .withRelationType("synonym")));
    patchEntity(v1.getId().toString(), v1);

    GlossaryTerm afterFirstPatch =
        client.glossaryTerms().get(sourceTerm.getId().toString(), "relatedTerms");
    assertNotNull(afterFirstPatch.getRelatedTerms());
    assertEquals(1, afterFirstPatch.getRelatedTerms().size());
    assertEquals(relatedTerm.getId(), afterFirstPatch.getRelatedTerms().get(0).getTerm().getId());
    assertEquals("synonym", afterFirstPatch.getRelatedTerms().get(0).getRelationType());

    GlossaryTerm v2 = client.glossaryTerms().get(sourceTerm.getId().toString(), "relatedTerms");
    List<TermRelation> bothRelations = new ArrayList<>(v2.getRelatedTerms());
    bothRelations.add(
        new TermRelation().withTerm(relatedTerm.getEntityReference()).withRelationType("seeAlso"));
    v2.setRelatedTerms(bothRelations);
    patchEntity(v2.getId().toString(), v2);

    GlossaryTerm afterSecondPatch =
        client.glossaryTerms().get(sourceTerm.getId().toString(), "relatedTerms");
    assertNotNull(afterSecondPatch.getRelatedTerms());

    List<String> relationTypesForRelatedTerm =
        afterSecondPatch.getRelatedTerms().stream()
            .filter(tr -> tr.getTerm() != null && relatedTerm.getId().equals(tr.getTerm().getId()))
            .map(TermRelation::getRelationType)
            .sorted()
            .toList();

    assertEquals(
        List.of("seeAlso", "synonym"),
        relationTypesForRelatedTerm,
        "Both relation types should be preserved when the same term is added with different "
            + "relationship types; got "
            + relationTypesForRelatedTerm);
    assertEquals(
        2,
        afterSecondPatch.getRelatedTerms().size(),
        "relatedTerms should contain two entries for the same target term, one per relation type");
  }

  @Test
  void patch_removeOneRelationTypeKeepsOtherTypeForSameTerm(TestNamespace ns) {
    // Companion to patch_addSameRelatedTermWithDifferentRelationTypes — verifies the delete path
    // for the multi-row case. With relationType in the entity_relationship primary key the same
    // (fromId, toId, RELATED_TO) pair carries one row per type, so the PATCH that drops one type
    // must delete only that row and leave the other intact.
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm sourceRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_remove_one_source"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Source term for remove-one-relation-type test");
    GlossaryTerm sourceTerm = createEntity(sourceRequest);

    CreateGlossaryTerm relatedRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_remove_one_target"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Target term reached with two relation types");
    GlossaryTerm relatedTerm = createEntity(relatedRequest);

    GlossaryTerm withBoth =
        client.glossaryTerms().get(sourceTerm.getId().toString(), "relatedTerms");
    withBoth.setRelatedTerms(
        List.of(
            new TermRelation()
                .withTerm(relatedTerm.getEntityReference())
                .withRelationType("synonym"),
            new TermRelation()
                .withTerm(relatedTerm.getEntityReference())
                .withRelationType("seeAlso")));
    patchEntity(withBoth.getId().toString(), withBoth);

    GlossaryTerm beforeRemoval =
        client.glossaryTerms().get(sourceTerm.getId().toString(), "relatedTerms");
    assertEquals(2, beforeRemoval.getRelatedTerms().size());

    beforeRemoval.setRelatedTerms(
        beforeRemoval.getRelatedTerms().stream()
            .filter(tr -> !"synonym".equals(tr.getRelationType()))
            .toList());
    patchEntity(beforeRemoval.getId().toString(), beforeRemoval);

    GlossaryTerm afterRemoval =
        client.glossaryTerms().get(sourceTerm.getId().toString(), "relatedTerms");
    assertNotNull(afterRemoval.getRelatedTerms());

    List<String> remainingTypes =
        afterRemoval.getRelatedTerms().stream()
            .filter(tr -> tr.getTerm() != null && relatedTerm.getId().equals(tr.getTerm().getId()))
            .map(TermRelation::getRelationType)
            .toList();
    assertEquals(
        List.of("seeAlso"),
        remainingTypes,
        "Removing the synonym relation must leave seeAlso intact; got " + remainingTypes);
  }

  @Test
  void hardDeletingTaggedTable_clearsGlossaryTermUsage(TestNamespace ns) {
    // Tag a Table with a GlossaryTerm, hard-delete the Table, and verify the term's
    // usageCount drops back to zero. Glossary tags on entities live in tag_usage (not
    // entity_relationship), but this exercises the cleanup branch that runs alongside
    // the entity_relationship cascade — we want to be sure neither path was disturbed
    // by the relationType PK change.
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm termRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_usage_cleanup"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term applied to a table for usage-cleanup verification");
    GlossaryTerm term = createEntity(termRequest);

    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);

    CreateTable tableRequest = new CreateTable();
    tableRequest.setName(ns.prefix("usage_cleanup_table"));
    tableRequest.setDatabaseSchema(schema.getFullyQualifiedName());
    tableRequest.setColumns(
        List.of(ColumnBuilder.of("id", "BIGINT").primaryKey().notNull().build()));
    tableRequest.setTags(
        List.of(
            new TagLabel()
                .withTagFQN(term.getFullyQualifiedName())
                .withSource(TagLabel.TagSource.GLOSSARY)
                .withLabelType(TagLabel.LabelType.MANUAL)));
    Table table = client.tables().create(tableRequest);
    assertNotNull(table.getTags());
    assertEquals(1, table.getTags().size());

    GlossaryTerm beforeDelete = client.glossaryTerms().get(term.getId().toString(), "usageCount");
    assertEquals(
        Integer.valueOf(1),
        beforeDelete.getUsageCount(),
        "Glossary term usageCount should be 1 while the tagged table exists");

    java.util.Map<String, String> params = new java.util.HashMap<>();
    params.put("hardDelete", "true");
    params.put("recursive", "true");
    client.tables().delete(table.getId().toString(), params);

    GlossaryTerm afterDelete = client.glossaryTerms().get(term.getId().toString(), "usageCount");
    assertEquals(
        Integer.valueOf(0),
        afterDelete.getUsageCount(),
        "Glossary term usageCount should drop to 0 after the tagged table is hard-deleted");
  }

  @Test
  void test_longFqnGlossaryTermAppliesAsTagWithoutOverflow(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // entityName permits up to 256 chars; combined with the glossary prefix the resulting term FQN
    // exceeds the legacy tag_usage.tagFQN VARCHAR(256) limit (but stays within the widened 512).
    // Before the widening this applyTag INSERT failed with
    // "value too long for type character varying(256)".
    String longName = ("longterm_" + "x".repeat(256)).substring(0, 256);
    CreateGlossaryTerm termRequest =
        new CreateGlossaryTerm()
            .withName(longName)
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Long-named term exercising the widened tag_usage.tagFQN column");
    GlossaryTerm term = createEntity(termRequest);
    assertTrue(
        term.getFullyQualifiedName().length() > 256,
        "Term FQN must exceed the legacy 256-char tag_usage limit to exercise the fix: "
            + term.getFullyQualifiedName().length());

    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns, service);
    CreateTable tableRequest = new CreateTable();
    tableRequest.setName(ns.prefix("long_fqn_tag_table"));
    tableRequest.setDatabaseSchema(schema.getFullyQualifiedName());
    tableRequest.setColumns(
        List.of(ColumnBuilder.of("id", "BIGINT").primaryKey().notNull().build()));
    tableRequest.setTags(
        List.of(
            new TagLabel()
                .withTagFQN(term.getFullyQualifiedName())
                .withSource(TagLabel.TagSource.GLOSSARY)
                .withLabelType(TagLabel.LabelType.MANUAL)));

    Table table = client.tables().create(tableRequest);
    assertNotNull(table.getTags());
    assertEquals(1, table.getTags().size());
    assertEquals(term.getFullyQualifiedName(), table.getTags().get(0).getTagFQN());
  }

  @Test
  void test_glossaryTermInheritsGlossaryOwner(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create glossary with owner
    CreateGlossary glossaryRequest = new CreateGlossary();
    glossaryRequest.setName(ns.prefix("glossary_inherited_owner"));
    glossaryRequest.setDescription("Glossary with owner for inheritance test");
    glossaryRequest.setOwners(List.of(testUser1().getEntityReference()));
    Glossary glossary = client.glossaries().create(glossaryRequest);
    assertNotNull(glossary.getOwners());

    // Create term under this glossary without explicit owner
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_inherit_owner"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term to inherit owner");
    GlossaryTerm term = createEntity(request);
    assertNotNull(term);
    // The term inherits owner from glossary
  }

  @Test
  void test_deleteRecursive(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create parent term
    CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("parent_recursive"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Parent for recursive delete test");
    GlossaryTerm parent = createEntity(parentRequest);

    // Create child terms
    for (int i = 0; i < 3; i++) {
      CreateGlossaryTerm childRequest =
          new CreateGlossaryTerm()
              .withName(ns.prefix("child_recursive_" + i))
              .withGlossary(glossary.getFullyQualifiedName())
              .withParent(parent.getFullyQualifiedName())
              .withDescription("Child " + i);
      createEntity(childRequest);
    }

    // Delete parent with recursive flag
    java.util.Map<String, String> params = new java.util.HashMap<>();
    params.put("recursive", "true");
    params.put("hardDelete", "true");
    SdkClients.adminClient().glossaryTerms().delete(parent.getId().toString(), params);

    // Verify parent is deleted
    assertThrows(Exception.class, () -> client.glossaryTerms().get(parent.getId().toString()));
  }

  @Test
  void test_glossaryTermStyle(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create term
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_style"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for style test");
    GlossaryTerm term = createEntity(request);

    // Add style
    org.openmetadata.schema.entity.type.Style style =
        new org.openmetadata.schema.entity.type.Style()
            .withColor("#FF0000")
            .withIconURL("http://example.com/icon.png");
    term.setStyle(style);
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertNotNull(updated.getStyle());
    assertEquals("#FF0000", updated.getStyle().getColor());
  }

  @Test
  void test_glossaryTermMutuallyExclusive(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create mutually exclusive glossary
    CreateGlossary glossaryRequest = new CreateGlossary();
    glossaryRequest.setName(ns.prefix("mutexclusive_glossary"));
    glossaryRequest.setDescription("Mutually exclusive glossary");
    glossaryRequest.setMutuallyExclusive(true);
    Glossary glossary = client.glossaries().create(glossaryRequest);
    assertTrue(glossary.getMutuallyExclusive());

    // Create term under mutually exclusive glossary
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_mutex"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term in mutually exclusive glossary");
    GlossaryTerm term = createEntity(request);
    assertNotNull(term);
  }

  @Test
  void test_glossaryTermWithMultipleRelatedTerms(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create multiple terms
    List<GlossaryTerm> relatedTerms = new java.util.ArrayList<>();
    for (int i = 0; i < 3; i++) {
      CreateGlossaryTerm relatedRequest =
          new CreateGlossaryTerm()
              .withName(ns.prefix("related_multi_" + i))
              .withGlossary(glossary.getFullyQualifiedName())
              .withDescription("Related term " + i);
      relatedTerms.add(createEntity(relatedRequest));
    }

    // Create term with multiple related terms
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_multi_related"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with multiple related terms")
            .withRelatedTerms(
                relatedTerms.stream()
                    .map(t -> t.getFullyQualifiedName())
                    .collect(java.util.stream.Collectors.toList()));
    GlossaryTerm term = createEntity(request);
    assertNotNull(term.getRelatedTerms());
    assertEquals(3, term.getRelatedTerms().size());
  }

  @Test
  void test_glossaryTermAbbreviation(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create term with abbreviation
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_abbrev"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with abbreviation");
    GlossaryTerm term = createEntity(request);
    assertNotNull(term);
  }

  @Test
  void test_deeplyNestedGlossaryTerms(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create deeply nested hierarchy (4 levels)
    GlossaryTerm parent = null;
    for (int level = 0; level < 4; level++) {
      CreateGlossaryTerm request =
          new CreateGlossaryTerm()
              .withName(ns.prefix("level_" + level))
              .withGlossary(glossary.getFullyQualifiedName())
              .withDescription("Level " + level + " term");
      if (parent != null) {
        request.setParent(parent.getFullyQualifiedName());
      }
      parent = createEntity(request);
      assertNotNull(parent);

      // Verify FQN grows with each level
      String[] parts = parent.getFullyQualifiedName().split("\\.");
      assertTrue(parts.length >= level + 2); // glossary.level0.level1.level2.level3
    }
  }

  @Test
  void test_inheritDomain(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a domain first
    org.openmetadata.schema.api.domains.CreateDomain createDomain =
        new org.openmetadata.schema.api.domains.CreateDomain()
            .withName(ns.prefix("domain"))
            .withDescription("Test domain for inheritance")
            .withDomainType(org.openmetadata.schema.api.domains.CreateDomain.DomainType.AGGREGATE);

    org.openmetadata.schema.entity.domains.Domain domain = client.domains().create(createDomain);
    assertNotNull(domain);

    // Create glossary with domain
    CreateGlossary createGlossary =
        new CreateGlossary()
            .withName(ns.prefix("glossary_domain"))
            .withDescription("Glossary with domain")
            .withDomains(List.of(domain.getFullyQualifiedName()));
    Glossary glossary = client.glossaries().create(createGlossary);
    assertNotNull(glossary.getDomains());

    // Create term without explicit domain
    CreateGlossaryTerm createTerm =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_inherit_domain"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term should inherit domain");

    GlossaryTerm term = createEntity(createTerm);
    assertNotNull(term);

    // Fetch with domains field to verify inheritance
    GlossaryTerm fetchedTerm = client.glossaryTerms().get(term.getId().toString(), "domains");
    assertNotNull(fetchedTerm);
  }

  @Test
  void test_glossaryTermStatus(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create term - default status should be APPROVED when no reviewers
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_status"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for status test");

    GlossaryTerm term = createEntity(request);
    assertNotNull(term);

    // Status should be set
    org.openmetadata.schema.type.EntityStatus status = term.getEntityStatus();
    assertNotNull(status);
  }

  @Test
  void test_glossaryTermStatusTransitions(TestNamespace ns) {
    Glossary glossary = GlossaryTestFactory.createForStatusTests(ns);

    // Create term
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_status_transition"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for status transition test");

    GlossaryTerm term = createEntity(request);
    assertNotNull(term.getEntityStatus());
    term.setEntityStatus(EntityStatus.DEPRECATED);
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertEquals(EntityStatus.DEPRECATED, updated.getEntityStatus());
  }

  @Test
  void test_glossaryTermStatusTransitionUpdatesSearchIndex(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    ObjectMapper mapper = new ObjectMapper();
    Glossary glossary = GlossaryTestFactory.createForStatusTests(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_status_search"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for search status propagation");

    GlossaryTerm term = createEntity(request);
    term.setEntityStatus(EntityStatus.DEPRECATED);
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertEquals(EntityStatus.DEPRECATED, updated.getEntityStatus());

    Awaitility.await("Glossary term status should be reflected in search")
        .atMost(java.time.Duration.ofSeconds(30))
        .pollInterval(java.time.Duration.ofMillis(500))
        .untilAsserted(
            () -> {
              String response =
                  client
                      .search()
                      .query("id:" + updated.getId())
                      .index("glossary_term_search_index")
                      .size(5)
                      .execute();
              JsonNode root = mapper.readTree(response);
              JsonNode hits = root.path("hits").path("hits");
              assertTrue(hits.isArray() && !hits.isEmpty(), "Glossary term should be searchable");

              JsonNode source = null;
              for (JsonNode hit : hits) {
                if (updated.getId().toString().equals(hit.path("_id").asText())
                    || updated.getId().toString().equals(hit.path("_source").path("id").asText())) {
                  source = hit.path("_source");
                  break;
                }
              }
              assertNotNull(source, "Expected glossary term document in search hits");
              assertEquals(updated.getEntityStatus().value(), source.path("entityStatus").asText());
            });
  }

  @Test
  void test_commonPrefixTagLabelCount(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create nested terms with common prefix: a, aa, aaa
    CreateGlossaryTerm createA =
        new CreateGlossaryTerm()
            .withName(ns.prefix("a"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term a");
    GlossaryTerm termA = createEntity(createA);

    CreateGlossaryTerm createAa =
        new CreateGlossaryTerm()
            .withName(ns.prefix("aa"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term aa");
    GlossaryTerm termAa = createEntity(createAa);

    CreateGlossaryTerm createAaa =
        new CreateGlossaryTerm()
            .withName(ns.prefix("aaa"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term aaa");
    GlossaryTerm termAaa = createEntity(createAaa);

    // Verify all terms were created
    assertNotNull(termA);
    assertNotNull(termAa);
    assertNotNull(termAaa);

    // Note: Testing actual tag usage count would require creating tables and applying tags
    // which is beyond the scope of this basic test
  }

  @Test
  void test_glossaryTermWithLanguage(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create term with unicode characters (e.g., Japanese)
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_日本語"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with Japanese characters");

    GlossaryTerm term = createEntity(request);
    assertNotNull(term);
    assertTrue(term.getName().contains("日本語"));
  }

  @Test
  void test_patchGlossaryTermTags(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create term without tags
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_tags"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for tags test");

    GlossaryTerm term = createEntity(request);
    assertTrue(term.getTags() == null || term.getTags().isEmpty());

    // Add tags
    org.openmetadata.schema.type.TagLabel tag =
        new org.openmetadata.schema.type.TagLabel()
            .withTagFQN("PII.Sensitive")
            .withSource(org.openmetadata.schema.type.TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(org.openmetadata.schema.type.TagLabel.LabelType.MANUAL);

    term.setTags(List.of(tag));
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertNotNull(updated.getTags());
    assertTrue(updated.getTags().size() >= 1);
  }

  @Test
  void test_glossaryTermAcrossMultipleGlossaries(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create two different glossaries
    CreateGlossary createGlossary1 =
        new CreateGlossary()
            .withName(ns.prefix("glossary_multi_1"))
            .withDescription("First glossary");
    Glossary glossary1 = client.glossaries().create(createGlossary1);

    CreateGlossary createGlossary2 =
        new CreateGlossary()
            .withName(ns.prefix("glossary_multi_2"))
            .withDescription("Second glossary");
    Glossary glossary2 = client.glossaries().create(createGlossary2);

    // Create terms in both glossaries with same name - should succeed
    String termName = ns.prefix("shared_term");

    CreateGlossaryTerm request1 =
        new CreateGlossaryTerm()
            .withName(termName)
            .withGlossary(glossary1.getFullyQualifiedName())
            .withDescription("Term in glossary 1");
    GlossaryTerm term1 = createEntity(request1);

    CreateGlossaryTerm request2 =
        new CreateGlossaryTerm()
            .withName(termName)
            .withGlossary(glossary2.getFullyQualifiedName())
            .withDescription("Term in glossary 2");
    GlossaryTerm term2 = createEntity(request2);

    // Verify both were created with different IDs but same name
    assertNotNull(term1);
    assertNotNull(term2);
    assertNotEquals(term1.getId(), term2.getId());
    assertEquals(term1.getName(), term2.getName());
    assertNotEquals(term1.getFullyQualifiedName(), term2.getFullyQualifiedName());
  }

  @Test
  void test_moveTermToSameGlossary(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    // Use a dedicated glossary with shorter name to avoid FQN length issues
    String glossaryName = ns.prefix("mvGls");
    CreateGlossary createGlossary =
        new CreateGlossary().withName(glossaryName).withDescription("Glossary for move test");
    Glossary glossary = client.glossaries().create(createGlossary);

    // Use short names to avoid FQN length issues when nesting
    CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName("parent")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Parent for move test");
    GlossaryTerm parent = createEntity(parentRequest);

    // Create term to move with short name
    CreateGlossaryTerm termRequest =
        new CreateGlossaryTerm()
            .withName("child")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term to be moved");
    GlossaryTerm term = createEntity(termRequest);

    String originalFqn = term.getFullyQualifiedName();

    // Move term under parent
    term.setParent(parent.getEntityReference());
    GlossaryTerm movedTerm = patchEntity(term.getId().toString(), term);

    // Verify parent is set
    assertNotNull(movedTerm.getParent());
    assertEquals(parent.getId(), movedTerm.getParent().getId());

    // FQN should have changed to include parent
    assertNotEquals(originalFqn, movedTerm.getFullyQualifiedName());
    assertTrue(movedTerm.getFullyQualifiedName().contains(parent.getName()));
  }

  /** A term moved to another glossary takes its children with it, still under it. */
  @Test
  void test_moveTermWithChildrenToAnotherGlossaryRoot(TestNamespace ns) throws Exception {
    Glossary source = createGlossary(ns, "mvKidsSrc");
    Glossary target = createGlossary(ns, "mvKidsDst");
    GlossaryTerm term = createChildTerm(source, null, "movedParent");
    GlossaryTerm child = createChildTerm(source, term, "movedChild");

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/glossaryTerms/%s/moveAsync".formatted(term.getId()),
            new MoveGlossaryTermRequest()
                .withParent(new EntityReference().withId(target.getId()).withType("glossary")),
            RequestOptions.builder().build());

    String childFqn = target.getFullyQualifiedName() + ".movedParent.movedChild";
    Awaitility.await("the child moves with its parent")
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () ->
                assertEquals(
                    childFqn,
                    SdkClients.adminClient()
                        .glossaryTerms()
                        .get(child.getId().toString(), "")
                        .getFullyQualifiedName()));
    GlossaryTerm moved =
        SdkClients.adminClient().glossaryTerms().get(child.getId().toString(), "parent");
    assertEquals(target.getId(), moved.getGlossary().getId());
    assertEquals(term.getId(), moved.getParent().getId());
  }

  /** The UI's change-parent dialog moves a term to the root of another glossary. */
  @Test
  void test_moveTermToAnotherGlossaryRoot(TestNamespace ns) throws Exception {
    Glossary source = createGlossary(ns, "mvSrcGls");
    Glossary target = createGlossary(ns, "mvDstGls");
    GlossaryTerm term = createChildTerm(source, null, "moved");

    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(
            HttpMethod.PUT,
            "/v1/glossaryTerms/%s/moveAsync".formatted(term.getId()),
            new MoveGlossaryTermRequest()
                .withParent(new EntityReference().withId(target.getId()).withType("glossary")),
            RequestOptions.builder().build());

    String movedFqn = target.getFullyQualifiedName() + "." + term.getName();
    Awaitility.await("term moves to the other glossary")
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(
            () ->
                assertEquals(
                    movedFqn,
                    SdkClients.adminClient()
                        .glossaryTerms()
                        .get(term.getId().toString(), "")
                        .getFullyQualifiedName()));
    GlossaryTerm moved = SdkClients.adminClient().glossaryTerms().getByName(movedFqn);
    assertEquals(target.getId(), moved.getGlossary().getId());
    assertNull(moved.getParent());
  }

  @Test
  void test_moveTermNeedsTheAccessChangingItsParentNeeds(TestNamespace ns) {
    Glossary glossary = createGlossary(ns, "mvAuthGls");
    GlossaryTerm parent = createChildTerm(glossary, null, "parent");
    GlossaryTerm term = createChildTerm(glossary, null, "child");

    // USER3 holds only the default role and owns nothing here: it may tag assets with glossary
    // terms but not restructure a glossary.
    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.user3Client()
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.PUT,
                        "/v1/glossaryTerms/%s/moveAsync".formatted(term.getId()),
                        new MoveGlossaryTermRequest().withParent(parent.getEntityReference()),
                        RequestOptions.builder().build()));

    assertEquals(403, error.getStatusCode());
    assertEquals(
        term.getFullyQualifiedName(),
        SdkClients.adminClient()
            .glossaryTerms()
            .get(term.getId().toString(), "")
            .getFullyQualifiedName());
  }

  @Test
  void test_moveTermNeedsAParentWithIdAndType(TestNamespace ns) {
    Glossary glossary = createGlossary(ns, "mvParentGls");
    GlossaryTerm parent = createChildTerm(glossary, null, "parent");
    GlossaryTerm term = createChildTerm(glossary, null, "child");
    String path = "/v1/glossaryTerms/%s/moveAsync".formatted(term.getId());

    for (MoveGlossaryTermRequest move :
        List.of(
            new MoveGlossaryTermRequest(),
            new MoveGlossaryTermRequest()
                .withParent(new EntityReference().withType(Entity.GLOSSARY_TERM)),
            new MoveGlossaryTermRequest()
                .withParent(new EntityReference().withId(parent.getId())))) {
      OpenMetadataException error =
          assertThrows(
              OpenMetadataException.class,
              () ->
                  SdkClients.adminClient()
                      .getHttpClient()
                      .executeForString(
                          HttpMethod.PUT, path, move, RequestOptions.builder().build()));
      assertEquals(400, error.getStatusCode(), JsonUtils.pojoToJson(move));
    }
    assertEquals(
        term.getFullyQualifiedName(),
        SdkClients.adminClient()
            .glossaryTerms()
            .get(term.getId().toString(), "")
            .getFullyQualifiedName());
  }

  @Test
  void test_parentMustBeInTheTermsGlossary(TestNamespace ns) {
    Glossary source = createGlossary(ns, "parentGlsA");
    Glossary target = createGlossary(ns, "parentGlsB");
    GlossaryTerm term = createChildTerm(source, null, "moving");
    GlossaryTerm parent = createChildTerm(target, null, "parent");
    String parentOp =
        "{\"op\":\"add\",\"path\":\"/parent\",\"value\":{\"id\":\"%s\",\"type\":\"glossaryTerm\"}}"
            .formatted(parent.getId());
    String glossaryOp =
        "{\"op\":\"replace\",\"path\":\"/glossary\",\"value\":{\"id\":\"%s\",\"type\":\"glossary\"}}"
            .formatted(target.getId());

    OpenMetadataException error =
        assertThrows(
            OpenMetadataException.class, () -> patchTerm(term, "[%s]".formatted(parentOp)));
    assertEquals(400, error.getStatusCode());
    GlossaryTerm unchanged =
        SdkClients.adminClient().glossaryTerms().get(term.getId().toString(), "");
    assertEquals(term.getFullyQualifiedName(), unchanged.getFullyQualifiedName());
    assertEquals(source.getId(), unchanged.getGlossary().getId());

    // A PUT that creates a term under a parent from another glossary is refused the same way.
    OpenMetadataException putError =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.PUT,
                        "/v1/glossaryTerms",
                        new CreateGlossaryTerm()
                            .withName("created")
                            .withGlossary(source.getFullyQualifiedName())
                            .withParent(parent.getFullyQualifiedName())
                            .withDescription("Created under another glossary's term"),
                        RequestOptions.builder().build()));
    assertEquals(400, putError.getStatusCode());

    // Moving it with its glossary is the same move made consistently, and is published.
    GlossaryTerm moved = patchTerm(term, "[%s,%s]".formatted(parentOp, glossaryOp));
    assertEquals(
        "%s.%s".formatted(parent.getFullyQualifiedName(), term.getName()),
        moved.getFullyQualifiedName());
    assertEquals(target.getId(), moved.getGlossary().getId());
  }

  private static GlossaryTerm patchTerm(GlossaryTerm term, String operations) {
    return SdkClients.adminClient()
        .glossaryTerms()
        .patch(term.getId().toString(), JsonUtils.readTree(operations));
  }

  // task_entity.aboutFqnHash stores one 32-char hash per FQN level, so eight levels (263 chars)
  // need more than the varchar(256) the column was created with.
  @Test
  void test_createTaskAboutEighthLevelTerm(TestNamespace ns) {
    Glossary glossary = createGlossary(ns, "deepTaskGls");
    GlossaryTerm term = null;
    for (int level = 2; level <= 8; level++) {
      term = createChildTerm(glossary, term, "l" + level);
    }

    Task task = SdkClients.adminClient().tasks().create(descriptionUpdateTask(ns, term));

    assertEquals(List.of(task.getId()), taskIdsAbout(term.getFullyQualifiedName()));
  }

  @Test
  void test_moveTermWithTaskToEighthLevel_repointsTask(TestNamespace ns) {
    Glossary glossary = createGlossary(ns, "deepMoveGls");
    GlossaryTerm levelSix = null;
    for (int level = 2; level <= 6; level++) {
      levelSix = createChildTerm(glossary, levelSix, "l" + level);
    }
    GlossaryTerm newParent = createChildTerm(glossary, levelSix, "l7a");
    GlossaryTerm term = createChildTerm(glossary, levelSix, "l7b");
    Task task = SdkClients.adminClient().tasks().create(descriptionUpdateTask(ns, term));
    String oldFqn = term.getFullyQualifiedName();

    term.setParent(newParent.getEntityReference());
    GlossaryTerm movedTerm = patchEntity(term.getId().toString(), term);

    assertEquals(newParent.getId(), movedTerm.getParent().getId());
    assertEquals(List.of(task.getId()), taskIdsAbout(movedTerm.getFullyQualifiedName()));
    assertTrue(taskIdsAbout(oldFqn).isEmpty());
  }

  private Glossary createGlossary(TestNamespace ns, String name) {
    return SdkClients.adminClient()
        .glossaries()
        .create(new CreateGlossary().withName(ns.prefix(name)).withDescription("Deep glossary"));
  }

  private GlossaryTerm createChildTerm(Glossary glossary, GlossaryTerm parent, String name) {
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(name)
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Deep glossary term");
    if (parent != null) {
      request.withParent(parent.getFullyQualifiedName());
    }
    return createEntity(request);
  }

  private CreateTask descriptionUpdateTask(TestNamespace ns, GlossaryTerm term) {
    return new CreateTask()
        .withName(ns.prefix("deep-term-description"))
        .withCategory(TaskCategory.MetadataUpdate)
        .withType(TaskEntityType.DescriptionUpdate)
        .withAbout("<#E::glossaryTerm::%s>".formatted(term.getFullyQualifiedName()))
        .withPayload(
            new DescriptionUpdatePayload()
                .withFieldPath("description")
                .withCurrentDescription(term.getDescription())
                .withNewDescription("Updated deep term description"));
  }

  private List<UUID> taskIdsAbout(String entityFqn) {
    return SdkClients.adminClient()
        .tasks()
        .listWithFilters(Map.of("aboutEntity", entityFqn, "limit", "100"))
        .getData()
        .stream()
        .map(Task::getId)
        .toList();
  }

  @Test
  void test_circularReferencePreventionInHierarchy(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create parent
    CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("parent_circular"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Parent");
    GlossaryTerm parent = createEntity(parentRequest);

    // Create child under parent
    CreateGlossaryTerm childRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("child_circular"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(parent.getFullyQualifiedName())
            .withDescription("Child");
    GlossaryTerm child = createEntity(childRequest);

    // Try to make parent a child of child - should fail
    parent.setParent(child.getEntityReference());
    assertThrows(
        Exception.class,
        () -> patchEntity(parent.getId().toString(), parent),
        "Creating circular reference should fail");
  }

  @Test
  void test_glossaryTermWithMultipleOwners(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create term with multiple owners
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_multi_owners"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with multiple owners")
            .withOwners(
                List.of(testUser1().getEntityReference(), testUser2().getEntityReference()));

    GlossaryTerm term = createEntity(request);
    assertNotNull(term.getOwners());
    assertEquals(2, term.getOwners().size());
  }

  @Test
  void test_updateGlossaryTermSynonyms(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create term with synonyms
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_update_syn"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for synonym update")
            .withSynonyms(List.of("initial1", "initial2"));

    GlossaryTerm term = createEntity(request);
    assertEquals(2, term.getSynonyms().size());

    // Update synonyms
    term.setSynonyms(List.of("updated1", "updated2", "updated3"));
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertEquals(3, updated.getSynonyms().size());
    assertTrue(updated.getSynonyms().contains("updated1"));
    assertFalse(updated.getSynonyms().contains("initial1"));
  }

  @Test
  void test_glossaryTermWithEmptyFields(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create minimal term with only required fields (description is required)
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_minimal"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Minimal term for testing");

    GlossaryTerm term = createEntity(request);
    assertNotNull(term);
    assertEquals(ns.prefix("term_minimal"), term.getName());
    assertTrue(term.getSynonyms() == null || term.getSynonyms().isEmpty());
    assertTrue(term.getRelatedTerms() == null || term.getRelatedTerms().isEmpty());
  }

  @Test
  void test_glossaryTermReferencesUpdate(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create term
    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_ref_update"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for reference update");

    GlossaryTerm term = createEntity(request);

    // Add references
    TermReference ref1 =
        new TermReference().withName("Ref1").withEndpoint(URI.create("https://example1.com"));
    TermReference ref2 =
        new TermReference().withName("Ref2").withEndpoint(URI.create("https://example2.com"));

    term.setReferences(List.of(ref1, ref2));
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertEquals(2, updated.getReferences().size());

    // Update references - replace with new ones
    TermReference ref3 =
        new TermReference().withName("Ref3").withEndpoint(URI.create("https://example3.com"));
    updated.setReferences(List.of(ref3));
    GlossaryTerm updated2 = patchEntity(updated.getId().toString(), updated);
    assertEquals(1, updated2.getReferences().size());
    assertEquals("Ref3", updated2.getReferences().get(0).getName());
  }

  @Test
  void test_glossaryTermChildrenCount(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create parent
    CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("parent_children_count"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Parent for children count");
    GlossaryTerm parent = createEntity(parentRequest);

    // Create multiple children
    int childCount = 5;
    for (int i = 0; i < childCount; i++) {
      CreateGlossaryTerm childRequest =
          new CreateGlossaryTerm()
              .withName(ns.prefix("child_count_" + i))
              .withGlossary(glossary.getFullyQualifiedName())
              .withParent(parent.getFullyQualifiedName())
              .withDescription("Child " + i);
      createEntity(childRequest);
    }

    // Fetch parent with children
    GlossaryTerm fetchedParent = client.glossaryTerms().get(parent.getId().toString(), "children");
    assertNotNull(fetchedParent);
    assertNotNull(fetchedParent.getChildren());
    assertEquals(childCount, fetchedParent.getChildren().size());
  }

  @Test
  void test_bidirectionalRelatedTerms(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create two terms
    CreateGlossaryTerm request1 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_bidirect_1"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("First bidirectional term");
    GlossaryTerm term1 = createEntity(request1);

    CreateGlossaryTerm request2 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_bidirect_2"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Second bidirectional term")
            .withRelatedTerms(List.of(term1.getFullyQualifiedName()));
    GlossaryTerm term2 = createEntity(request2);

    // Fetch both with relatedTerms field
    GlossaryTerm fetchedTerm1 =
        client.glossaryTerms().get(term1.getId().toString(), "relatedTerms");
    GlossaryTerm fetchedTerm2 =
        client.glossaryTerms().get(term2.getId().toString(), "relatedTerms");

    // term2 should have term1 as related
    assertNotNull(fetchedTerm2.getRelatedTerms());
    assertTrue(fetchedTerm2.getRelatedTerms().size() >= 1);

    // In OpenMetadata, related terms relationship might be bidirectional
    // depending on implementation
  }

  @Test
  void test_glossaryTermUpdatePreservesRelationships(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create parent and child
    CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("parent_preserve"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Parent");
    GlossaryTerm parent = createEntity(parentRequest);

    CreateGlossaryTerm childRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("child_preserve"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(parent.getFullyQualifiedName())
            .withDescription("Child");
    GlossaryTerm child = createEntity(childRequest);

    // Update child's description
    child.setDescription("Updated child description");
    GlossaryTerm updated = patchEntity(child.getId().toString(), child);

    // Verify parent relationship is preserved
    assertNotNull(updated.getParent());
    assertEquals(parent.getId(), updated.getParent().getId());
    assertEquals("Updated child description", updated.getDescription());
  }

  @Test
  void test_glossaryTermFullyQualifiedNameHierarchy(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    // Create 3-level hierarchy
    CreateGlossaryTerm level1Request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("level1"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Level 1");
    GlossaryTerm level1 = createEntity(level1Request);

    CreateGlossaryTerm level2Request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("level2"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(level1.getFullyQualifiedName())
            .withDescription("Level 2");
    GlossaryTerm level2 = createEntity(level2Request);

    CreateGlossaryTerm level3Request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("level3"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(level2.getFullyQualifiedName())
            .withDescription("Level 3");
    GlossaryTerm level3 = createEntity(level3Request);

    // Verify FQN hierarchy
    String glossaryName = glossary.getName();
    assertTrue(level1.getFullyQualifiedName().startsWith(glossaryName));
    assertTrue(level2.getFullyQualifiedName().contains(level1.getName()));
    assertTrue(level3.getFullyQualifiedName().contains(level2.getName()));

    // level3 FQN should contain all ancestors
    assertTrue(level3.getFullyQualifiedName().contains(glossaryName));
    assertTrue(level3.getFullyQualifiedName().contains(level1.getName()));
    assertTrue(level3.getFullyQualifiedName().contains(level2.getName()));
  }

  @Test
  void get_listGlossaryTermsWithDifferentFilters(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary createGlossary1 =
        new CreateGlossary()
            .withName(ns.prefix("glossary_filter_1"))
            .withDescription("First glossary for filter test");
    Glossary glossary1 = client.glossaries().create(createGlossary1);

    CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("parent_filter"))
            .withGlossary(glossary1.getFullyQualifiedName())
            .withDescription("Parent term");
    GlossaryTerm parent = createEntity(parentRequest);

    CreateGlossaryTerm child1Request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("child_filter_1"))
            .withGlossary(glossary1.getFullyQualifiedName())
            .withParent(parent.getFullyQualifiedName())
            .withDescription("Child 1");
    GlossaryTerm child1 = createEntity(child1Request);

    CreateGlossaryTerm child2Request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("child_filter_2"))
            .withGlossary(glossary1.getFullyQualifiedName())
            .withParent(parent.getFullyQualifiedName())
            .withDescription("Child 2");
    GlossaryTerm child2 = createEntity(child2Request);

    ListParams params = new ListParams();
    params.setFields("children,relatedTerms,reviewers,tags");
    ListResponse<GlossaryTerm> list = listEntities(params);
    assertNotNull(list);
    assertNotNull(list.getData());
    assertTrue(list.getData().size() > 0);
  }

  @Test
  void test_inheritGlossaryReviewerAndOwner(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary glossaryRequest = new CreateGlossary();
    glossaryRequest.setName(ns.prefix("glossary_inherit"));
    glossaryRequest.setDescription("Glossary with reviewers and owner");
    glossaryRequest.setOwners(List.of(testUser2().getEntityReference()));
    glossaryRequest.setReviewers(List.of(testUser1().getEntityReference()));
    Glossary glossary = client.glossaries().create(glossaryRequest);

    CreateGlossaryTerm termRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_inherit"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term to inherit reviewers and owner");
    GlossaryTerm term = createEntity(termRequest);

    GlossaryTerm fetched = client.glossaryTerms().get(term.getId().toString(), "reviewers,owners");
    assertNotNull(fetched);
    assertNotNull(fetched.getReviewers());
    assertNotNull(fetched.getOwners());
  }

  @Test
  void patch_addDeleteRelatedTerms(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request1 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_related_patch_1"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("First term");
    GlossaryTerm term1 = createEntity(request1);

    CreateGlossaryTerm request2 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_related_patch_2"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Second term");
    GlossaryTerm term2 = createEntity(request2);

    term2.setRelatedTerms(
        List.of(
            new TermRelation().withTerm(term1.getEntityReference()).withRelationType("relatedTo")));
    GlossaryTerm updated = patchEntity(term2.getId().toString(), term2);
    assertNotNull(updated.getRelatedTerms());
    assertTrue(updated.getRelatedTerms().size() >= 1);

    // Clearing related terms via PATCH requires setting to empty list, not null
    // Setting to null is a no-op in PATCH (field is not included in patch)
    updated.setRelatedTerms(new java.util.ArrayList<>());
    GlossaryTerm updated2 = patchEntity(updated.getId().toString(), updated);
    // After clearing, the server may return null or empty list
    assertTrue(updated2.getRelatedTerms() == null || updated2.getRelatedTerms().isEmpty());
  }

  @Test
  @org.junit.jupiter.api.Disabled("JsonValue conversion error in PATCH - needs SDK investigation")
  void patch_addDeleteTags(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_patch_tags"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for tag patching");
    GlossaryTerm term = createEntity(request);

    org.openmetadata.schema.type.TagLabel tag =
        new org.openmetadata.schema.type.TagLabel()
            .withTagFQN("PII.Sensitive")
            .withSource(org.openmetadata.schema.type.TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(org.openmetadata.schema.type.TagLabel.LabelType.MANUAL);

    term.setTags(List.of(tag));
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertNotNull(updated.getTags());
    assertTrue(updated.getTags().size() >= 1);

    updated.setTags(null);
    GlossaryTerm updated2 = patchEntity(updated.getId().toString(), updated);
    assertTrue(updated2.getTags() == null || updated2.getTags().isEmpty());
  }

  @Test
  void patch_addDeleteStyle(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_style_patch"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for style patching");
    GlossaryTerm term = createEntity(request);

    org.openmetadata.schema.entity.type.Style style =
        new org.openmetadata.schema.entity.type.Style()
            .withColor("#00FF00")
            .withIconURL("http://example.com/icon.png");

    term.setStyle(style);
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertNotNull(updated.getStyle());
    assertEquals("#00FF00", updated.getStyle().getColor());

    updated.setStyle(null);
    GlossaryTerm updated2 = patchEntity(updated.getId().toString(), updated);
    assertNull(updated2.getStyle());
  }

  @Test
  void get_entityWithDifferentFields_200_OK(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_fields"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for fields test")
            .withOwners(List.of(testUser1().getEntityReference()))
            .withReviewers(List.of(testUser2().getEntityReference()));
    GlossaryTerm term = createEntity(request);

    GlossaryTerm withOwners = client.glossaryTerms().get(term.getId().toString(), "owners");
    assertNotNull(withOwners);
    assertNotNull(withOwners.getOwners());

    GlossaryTerm withReviewers = client.glossaryTerms().get(term.getId().toString(), "reviewers");
    assertNotNull(withReviewers);
    assertNotNull(withReviewers.getReviewers());

    GlossaryTerm withTags = client.glossaryTerms().get(term.getId().toString(), "tags");
    assertNotNull(withTags);

    GlossaryTerm withAll =
        client.glossaryTerms().get(term.getId().toString(), "owners,reviewers,tags");
    assertNotNull(withAll);
  }

  @Test
  void get_glossaryTermsWithPagination_200(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    for (int i = 0; i < 10; i++) {
      CreateGlossaryTerm request =
          new CreateGlossaryTerm()
              .withName(ns.prefix("page_term_" + i))
              .withGlossary(glossary.getFullyQualifiedName())
              .withDescription("Pagination test term " + i);
      createEntity(request);
    }

    ListParams params = new ListParams();
    params.setLimit(5);
    ListResponse<GlossaryTerm> page1 = listEntities(params);
    assertNotNull(page1);
    assertNotNull(page1.getData());
    assertNotNull(page1.getPaging());
  }

  @Test
  void test_createDuplicateGlossaryTerm(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    String termName = ns.prefix("duplicate");
    CreateGlossaryTerm request1 =
        new CreateGlossaryTerm()
            .withName(termName)
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("First term");
    createEntity(request1);

    CreateGlossaryTerm request2 =
        new CreateGlossaryTerm()
            .withName(termName)
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Duplicate term");
    assertThrows(Exception.class, () -> createEntity(request2));
  }

  @Test
  void test_selfReferenceValidation(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("self_ref"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Self reference test");
    GlossaryTerm term = createEntity(request);

    term.setParent(term.getEntityReference());
    assertThrows(
        Exception.class,
        () -> patchEntity(term.getId().toString(), term),
        "Self-reference should fail");
  }

  @Test
  void test_childrenCountIncludesAllNestedTerms(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("parent_nested_count"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Parent");
    GlossaryTerm parent = createEntity(parentRequest);

    CreateGlossaryTerm child1Request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("child1_nested"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(parent.getFullyQualifiedName())
            .withDescription("Child 1");
    GlossaryTerm child1 = createEntity(child1Request);

    CreateGlossaryTerm grandchildRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("grandchild_nested"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(child1.getFullyQualifiedName())
            .withDescription("Grandchild");
    createEntity(grandchildRequest);

    GlossaryTerm fetchedParent =
        client.glossaryTerms().get(parent.getId().toString(), "children,childrenCount");
    assertNotNull(fetchedParent);
    assertNotNull(fetchedParent.getChildren());
  }

  /** HTML entities, quotes and non-ASCII text are stored and read back exactly as sent. */
  @Test
  void create_specialAndUnicodeCharactersRoundTrip(TestNamespace ns) {
    Glossary glossary = getOrCreateGlossary(ns);
    String description = "Special chars: &amp; \"quotes\" & apostrophe's, unicode: café naïve 日本語";
    List<String> synonyms = List.of("synonym-1", "synonym_2", "同義語");

    GlossaryTerm created =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("term_special_unicode"))
                .withDisplayName("Special-Term_日本語")
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription(description)
                .withSynonyms(synonyms));
    GlossaryTerm read = getEntity(created.getId().toString());

    assertEquals(description, read.getDescription());
    assertEquals("Special-Term_日本語", read.getDisplayName());
    assertEquals(synonyms, read.getSynonyms());
  }

  /**
   * A relation is read from the other term too, with its inverse type: relatedTo stays relatedTo,
   * narrower is broader there, hasPart is partOf. That is what the term page shows on each side.
   */
  @Test
  void relatedTerms_theOtherTermCarriesTheInverseType(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);
    GlossaryTerm from = createEntity(termIn(ns.prefix("inv_from"), glossary));
    GlossaryTerm to = createEntity(termIn(ns.prefix("inv_to"), glossary));
    GlossaryTerm whole = createEntity(termIn(ns.prefix("inv_whole"), glossary));
    GlossaryTerm part = createEntity(termIn(ns.prefix("inv_part"), glossary));
    GlossaryTerm one = createEntity(termIn(ns.prefix("inv_one"), glossary));
    GlossaryTerm other = createEntity(termIn(ns.prefix("inv_other"), glossary));

    for (var pair :
        List.of(
            List.of(from, to, "narrower"),
            List.of(whole, part, "hasPart"),
            List.of(one, other, "relatedTo"))) {
      GlossaryTerm source = (GlossaryTerm) pair.get(0);
      GlossaryTerm current = client.glossaryTerms().get(source.getId().toString(), "relatedTerms");
      current.setRelatedTerms(
          List.of(
              new TermRelation()
                  .withTerm(((GlossaryTerm) pair.get(1)).getEntityReference())
                  .withRelationType((String) pair.get(2))));
      patchEntity(current.getId().toString(), current);
    }

    assertEquals(List.of("narrower"), relationTypes(client, from, to));
    assertEquals(List.of("broader"), relationTypes(client, to, from));
    assertEquals(List.of("hasPart"), relationTypes(client, whole, part));
    assertEquals(List.of("partOf"), relationTypes(client, part, whole));
    assertEquals(List.of("relatedTo"), relationTypes(client, other, one));
  }

  private static CreateGlossaryTerm termIn(String name, Glossary glossary) {
    return new CreateGlossaryTerm()
        .withName(name)
        .withGlossary(glossary.getFullyQualifiedName())
        .withDescription("Relation end " + name);
  }

  /** The relation types `term` reads for `other`. */
  private static List<String> relationTypes(
      OpenMetadataClient client, GlossaryTerm term, GlossaryTerm other) {
    return client
        .glossaryTerms()
        .get(term.getId().toString(), "relatedTerms")
        .getRelatedTerms()
        .stream()
        .filter(r -> r.getTerm().getId().equals(other.getId()))
        .map(TermRelation::getRelationType)
        .toList();
  }

  @Test
  void test_glossaryTermNameWithSpecialCharacters(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_with_spaces"))
            .withDisplayName("Term With Spaces And Special-Chars_123")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with special characters");

    GlossaryTerm term = createEntity(request);
    assertNotNull(term);
    assertEquals(ns.prefix("term_with_spaces"), term.getName());
  }

  @Test
  void test_glossaryTermParentUpdate(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    String shortId = ns.shortPrefix();

    CreateGlossary glossaryRequest =
        new CreateGlossary()
            .withName("glp_" + shortId)
            .withDescription("Test glossary for parent update test");
    Glossary glossary = client.glossaries().create(glossaryRequest);

    CreateGlossaryTerm parent1Request =
        new CreateGlossaryTerm()
            .withName("p1_" + shortId)
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("First parent");
    GlossaryTerm parent1 = createEntity(parent1Request);

    CreateGlossaryTerm parent2Request =
        new CreateGlossaryTerm()
            .withName("p2_" + shortId)
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Second parent");
    GlossaryTerm parent2 = createEntity(parent2Request);

    CreateGlossaryTerm childRequest =
        new CreateGlossaryTerm()
            .withName("ch_" + shortId)
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(parent1.getFullyQualifiedName())
            .withDescription("Child");
    GlossaryTerm child = createEntity(childRequest);

    assertEquals(parent1.getId(), child.getParent().getId());

    child.setParent(parent2.getEntityReference());
    GlossaryTerm updated = patchEntity(child.getId().toString(), child);
    assertEquals(parent2.getId(), updated.getParent().getId());
  }

  @Test
  void test_glossaryTermRelatedTermsSymmetry(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request1 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_sym_1"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("First term for symmetry test");
    GlossaryTerm term1 = createEntity(request1);

    CreateGlossaryTerm request2 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_sym_2"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Second term for symmetry test")
            .withRelatedTerms(List.of(term1.getFullyQualifiedName()));
    GlossaryTerm term2 = createEntity(request2);

    GlossaryTerm fetchedTerm2 =
        client.glossaryTerms().get(term2.getId().toString(), "relatedTerms");
    assertNotNull(fetchedTerm2.getRelatedTerms());
    assertTrue(fetchedTerm2.getRelatedTerms().size() >= 1);
  }

  @Test
  void test_deleteGlossaryTermWithChildren(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm parentRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("parent_del_children"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Parent to delete");
    GlossaryTerm parent = createEntity(parentRequest);

    CreateGlossaryTerm childRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("child_del"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(parent.getFullyQualifiedName())
            .withDescription("Child");
    createEntity(childRequest);

    assertThrows(
        Exception.class,
        () -> deleteEntity(parent.getId().toString()),
        "Should not be able to delete parent with children without recursive flag");
  }

  @Test
  void test_glossaryTermVersionIncrement(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_version_inc"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Initial description");
    GlossaryTerm term = createEntity(request);
    Double initialVersion = term.getVersion();

    term.setDescription("Updated description v2");
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    // Version should increment for description change
    assertTrue(updated.getVersion() >= initialVersion, "Version should not decrease");

    // Must use the updated entity for the next patch to avoid version conflicts
    updated.setDescription("Updated description v3 - more changes");
    GlossaryTerm updated2 = patchEntity(updated.getId().toString(), updated);
    // Version may or may not increment depending on change significance
    assertTrue(updated2.getVersion() >= updated.getVersion(), "Version should not decrease");
  }

  @Test
  void test_glossaryTermReviewersMultipleUpdates(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_reviewers_multi"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for multiple reviewer updates");
    GlossaryTerm term = createEntity(request);

    term.setReviewers(List.of(testUser1().getEntityReference()));
    GlossaryTerm updated1 = patchEntity(term.getId().toString(), term);
    assertNotNull(updated1.getReviewers());
    assertEquals(1, updated1.getReviewers().size());

    GlossaryTerm fresh1 = SdkClients.adminClient().glossaryTerms().get(updated1.getId().toString());
    fresh1.setReviewers(
        List.of(testUser1().getEntityReference(), testUser2().getEntityReference()));
    GlossaryTerm updated2 = patchEntity(fresh1.getId().toString(), fresh1);
    assertNotNull(updated2.getReviewers());
    assertTrue(updated2.getReviewers().size() >= 2);

    GlossaryTerm fresh2 = SdkClients.adminClient().glossaryTerms().get(updated2.getId().toString());
    fresh2.setReviewers(List.of(testUser2().getEntityReference()));
    GlossaryTerm updated3 = patchEntity(fresh2.getId().toString(), fresh2);
    assertNotNull(updated3.getReviewers());
    assertEquals(1, updated3.getReviewers().size());
  }

  @Test
  void test_glossaryTermSynonymsPreservedOnUpdate(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_syn_preserve"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with synonyms")
            .withSynonyms(List.of("syn1", "syn2", "syn3"));
    GlossaryTerm term = createEntity(request);
    assertEquals(3, term.getSynonyms().size());

    term.setDescription("Updated description");
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertNotNull(updated.getSynonyms());
    assertEquals(3, updated.getSynonyms().size());
    assertTrue(updated.getSynonyms().containsAll(List.of("syn1", "syn2", "syn3")));
  }

  @Test
  void test_glossaryTermOwnersUpdate(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    CreateGlossaryTerm request =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_owners_update"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for owner updates")
            .withOwners(List.of(testUser1().getEntityReference()));
    GlossaryTerm term = createEntity(request);
    assertEquals(1, term.getOwners().size());

    term.setOwners(List.of(testUser2().getEntityReference()));
    GlossaryTerm updated = patchEntity(term.getId().toString(), term);
    assertNotNull(updated.getOwners());
    assertEquals(1, updated.getOwners().size());
    assertEquals(testUser2().getId(), updated.getOwners().get(0).getId());
  }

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

  /**
   * Helper method to search glossary terms with pagination and filters.
   * This is test-only code that directly calls the search API endpoint.
   */
  private ResultList<GlossaryTerm> searchGlossaryTerms(
      OpenMetadataClient client,
      String query,
      String glossaryFqn,
      String entityStatus,
      Integer limit,
      Integer offset) {
    org.openmetadata.sdk.network.RequestOptions.Builder optionsBuilder =
        org.openmetadata.sdk.network.RequestOptions.builder();

    if (query != null) {
      optionsBuilder.queryParam("q", query);
    }
    if (glossaryFqn != null) {
      optionsBuilder.queryParam("glossaryFqn", glossaryFqn);
    }
    if (entityStatus != null) {
      optionsBuilder.queryParam("entityStatus", entityStatus);
    }
    if (limit != null) {
      optionsBuilder.queryParam("limit", limit.toString());
    }
    if (offset != null) {
      optionsBuilder.queryParam("offset", offset.toString());
    }

    return client
        .getHttpClient()
        .execute(
            org.openmetadata.sdk.network.HttpMethod.GET,
            "/v1/glossaryTerms/search",
            null,
            GlossaryTermResultList.class,
            optionsBuilder.build());
  }

  /** Result list type for deserializing glossary term search results. */
  private static class GlossaryTermResultList extends ResultList<GlossaryTerm> {}

  @Test
  void test_searchGlossaryTermsWithOffsetPagination(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a dedicated glossary for this test
    CreateGlossary createGlossary =
        new CreateGlossary()
            .withName(ns.prefix("offset_glossary"))
            .withDescription("Glossary for offset pagination test");
    Glossary glossary = client.glossaries().create(createGlossary);

    // Create 5 terms
    for (int i = 0; i < 5; i++) {
      CreateGlossaryTerm create =
          new CreateGlossaryTerm()
              .withName(ns.prefix("offsetTerm" + i))
              .withGlossary(glossary.getFullyQualifiedName())
              .withDescription("Term for offset test");
      createEntity(create);
    }

    // Search with no query (empty query path) — page 1
    ResultList<GlossaryTerm> page1 =
        searchGlossaryTerms(client, null, glossary.getFullyQualifiedName(), null, 2, 0);
    assertNotNull(page1.getData());
    assertEquals(2, page1.getData().size());
    assertEquals(5, page1.getPaging().getTotal());
    assertEquals(0, page1.getPaging().getOffset());

    // Offset=2 skips first 2 rows — this was the bug: offset > 0 with empty query would crash
    ResultList<GlossaryTerm> page2 =
        searchGlossaryTerms(client, null, glossary.getFullyQualifiedName(), null, 2, 2);
    assertNotNull(page2.getData());
    assertEquals(2, page2.getData().size());
    assertEquals(2, page2.getPaging().getOffset());

    // Offset=4 skips first 4 rows — only 1 remaining
    ResultList<GlossaryTerm> page3 =
        searchGlossaryTerms(client, null, glossary.getFullyQualifiedName(), null, 2, 4);
    assertNotNull(page3.getData());
    assertEquals(1, page3.getData().size());
    assertEquals(4, page3.getPaging().getOffset());

    // Verify no duplicates across pages
    List<UUID> allIds = new ArrayList<>();
    page1.getData().forEach(t -> allIds.add(t.getId()));
    page2.getData().forEach(t -> allIds.add(t.getId()));
    page3.getData().forEach(t -> allIds.add(t.getId()));
    assertEquals(5, new java.util.HashSet<>(allIds).size(), "No duplicates across pages");
  }

  @Test
  void test_listGlossaryTermsWithEntityStatusFilter(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Glossary glossary = GlossaryTestFactory.createForStatusTests(ns);

    // Create two terms - both start as APPROVED (default status when no reviewers)
    CreateGlossaryTerm request1 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("list_approved_term"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term that will stay approved");
    GlossaryTerm approvedTerm = createEntity(request1);
    assertEquals(EntityStatus.APPROVED, approvedTerm.getEntityStatus());

    CreateGlossaryTerm request2 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("list_draft_term"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term that will be changed to draft");
    GlossaryTerm draftTerm = createEntity(request2);
    assertEquals(EntityStatus.APPROVED, draftTerm.getEntityStatus());

    draftTerm.setEntityStatus(EntityStatus.DRAFT);
    GlossaryTerm updatedDraftTerm = patchEntity(draftTerm.getId().toString(), draftTerm);
    assertEquals(EntityStatus.DRAFT, updatedDraftTerm.getEntityStatus());

    // List with APPROVED status filter - only approved term should be returned
    ListParams approvedParams = new ListParams();
    approvedParams.setLimit(100);
    approvedParams.addQueryParam("glossary", glossary.getId().toString());
    approvedParams.addQueryParam("entityStatus", EntityStatus.APPROVED.value());
    ListResponse<GlossaryTerm> approvedTerms = client.glossaryTerms().list(approvedParams);

    assertNotNull(approvedTerms);
    assertNotNull(approvedTerms.getData());
    java.util.List<GlossaryTerm> ourApprovedTerms =
        approvedTerms.getData().stream()
            .filter(
                t ->
                    t.getName().equals(approvedTerm.getName())
                        || t.getName().equals(updatedDraftTerm.getName()))
            .toList();
    assertEquals(1, ourApprovedTerms.size(), "Only approved term should be returned from list API");
    assertEquals(approvedTerm.getName(), ourApprovedTerms.getFirst().getName());

    // List with DRAFT status filter - only draft term should be returned
    ListParams draftParams = new ListParams();
    draftParams.setLimit(100);
    draftParams.addQueryParam("glossary", glossary.getId().toString());
    draftParams.addQueryParam("entityStatus", EntityStatus.DRAFT.value());
    ListResponse<GlossaryTerm> draftTerms = client.glossaryTerms().list(draftParams);

    assertNotNull(draftTerms);
    assertNotNull(draftTerms.getData());
    java.util.List<GlossaryTerm> ourDraftTerms =
        draftTerms.getData().stream()
            .filter(
                t ->
                    t.getName().equals(approvedTerm.getName())
                        || t.getName().equals(updatedDraftTerm.getName()))
            .toList();
    assertEquals(1, ourDraftTerms.size(), "Only draft term should be returned from list API");
    assertEquals(updatedDraftTerm.getName(), ourDraftTerms.getFirst().getName());

    // List with multiple status filter (APPROVED,DRAFT) - both terms should be returned
    ListParams multiParams = new ListParams();
    multiParams.setLimit(100);
    multiParams.addQueryParam("glossary", glossary.getId().toString());
    multiParams.addQueryParam("entityStatus", "Approved,Draft");
    ListResponse<GlossaryTerm> multiStatusTerms = client.glossaryTerms().list(multiParams);

    assertNotNull(multiStatusTerms);
    assertNotNull(multiStatusTerms.getData());
    java.util.List<GlossaryTerm> ourMultiTerms =
        multiStatusTerms.getData().stream()
            .filter(
                t ->
                    t.getName().equals(approvedTerm.getName())
                        || t.getName().equals(updatedDraftTerm.getName()))
            .toList();
    assertEquals(
        2,
        ourMultiTerms.size(),
        "Both terms should be returned with multi-status filter on list API");
  }

  @Test
  void test_glossaryTermEntityStatusFiltering(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Glossary glossary = GlossaryTestFactory.createForStatusTests(ns);

    // Step 2: Create two terms - both should start as APPROVED (default status when no reviewers)
    CreateGlossaryTerm request1 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("approved_term"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term that will stay approved");
    GlossaryTerm approvedTerm = client.glossaryTerms().create(request1);
    assertEquals(EntityStatus.APPROVED, approvedTerm.getEntityStatus());

    CreateGlossaryTerm request2 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("review_term"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term that will be changed to in review");
    GlossaryTerm reviewTerm = client.glossaryTerms().create(request2);
    assertEquals(EntityStatus.APPROVED, reviewTerm.getEntityStatus());

    reviewTerm.setEntityStatus(EntityStatus.IN_REVIEW);
    GlossaryTerm updatedReviewTerm = patchEntity(reviewTerm.getId().toString(), reviewTerm);
    assertEquals(EntityStatus.IN_REVIEW, updatedReviewTerm.getEntityStatus());

    // Step 4: Search without entityStatus filter - both terms should be returned
    ResultList<GlossaryTerm> allTerms =
        searchGlossaryTerms(client, null, glossary.getFullyQualifiedName(), null, 1000, 0);

    assertNotNull(allTerms);
    assertNotNull(allTerms.getData());
    // Should contain at least our 2 terms (may contain more if other tests created terms in this
    // glossary)
    long ourTermsCount =
        allTerms.getData().stream()
            .filter(
                t ->
                    t.getName().equals(approvedTerm.getName())
                        || t.getName().equals(updatedReviewTerm.getName()))
            .count();
    assertEquals(2, ourTermsCount, "Both terms should be returned without entityStatus filter");

    // Step 5: Search with APPROVED status - only the first term should be returned
    ResultList<GlossaryTerm> approvedTerms =
        searchGlossaryTerms(
            client, null, glossary.getFullyQualifiedName(), EntityStatus.APPROVED.value(), 1000, 0);

    assertNotNull(approvedTerms);
    assertNotNull(approvedTerms.getData());

    // Filter to only our test terms and verify only approved term is present
    java.util.List<GlossaryTerm> ourApprovedTerms =
        approvedTerms.getData().stream()
            .filter(
                t ->
                    t.getName().equals(approvedTerm.getName())
                        || t.getName().equals(updatedReviewTerm.getName()))
            .toList();

    assertEquals(
        1, ourApprovedTerms.size(), "Only one term should be returned with APPROVED filter");
    assertEquals(approvedTerm.getName(), ourApprovedTerms.getFirst().getName());
    assertEquals(EntityStatus.APPROVED, ourApprovedTerms.getFirst().getEntityStatus());

    // Step 6: Search with IN_REVIEW status - only the second term should be returned
    ResultList<GlossaryTerm> reviewTerms =
        searchGlossaryTerms(
            client,
            null,
            glossary.getFullyQualifiedName(),
            EntityStatus.IN_REVIEW.value(),
            1000,
            0);

    assertNotNull(reviewTerms);
    assertNotNull(reviewTerms.getData());

    // Filter to only our test terms and verify only under review term is present
    java.util.List<GlossaryTerm> ourReviewTerms =
        reviewTerms.getData().stream()
            .filter(
                t ->
                    t.getName().equals(approvedTerm.getName())
                        || t.getName().equals(updatedReviewTerm.getName()))
            .toList();

    assertEquals(
        1, ourReviewTerms.size(), "Only one term should be returned with IN_REVIEW filter");
    assertEquals(updatedReviewTerm.getName(), ourReviewTerms.getFirst().getName());
    assertEquals(EntityStatus.IN_REVIEW, ourReviewTerms.getFirst().getEntityStatus());

    // Additional test: Multiple status filter (APPROVED,IN_REVIEW) - both terms should be returned
    ResultList<GlossaryTerm> multiStatusTerms =
        searchGlossaryTerms(
            client, null, glossary.getFullyQualifiedName(), "Approved,In Review", 1000, 0);

    assertNotNull(multiStatusTerms);
    assertNotNull(multiStatusTerms.getData());

    // Filter to only our test terms - both should be present
    java.util.List<GlossaryTerm> ourMultiStatusTerms =
        multiStatusTerms.getData().stream()
            .filter(
                t ->
                    t.getName().equals(approvedTerm.getName())
                        || t.getName().equals(updatedReviewTerm.getName()))
            .toList();

    assertEquals(
        2, ourMultiStatusTerms.size(), "Both terms should be returned with multi-status filter");
  }

  /**
   * What the glossary page's terms table asks for: a level by {@code directChildrenOf} filtered
   * by status, and a text search matching nested terms in any case, scoped to the glossary or
   * term the page shows and filtered by status.
   */
  @Test
  void test_termsTable_statusFilterAndSearchCoverNestedTermsInScope(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = GlossaryTestFactory.createForStatusTests(ns);
    String glossaryFqn = glossary.getFullyQualifiedName();
    GlossaryTerm parent =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("TableParent"))
                .withGlossary(glossaryFqn)
                .withDescription("Approved parent"));
    GlossaryTerm child =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("TableChild"))
                .withGlossary(glossaryFqn)
                .withParent(parent.getFullyQualifiedName())
                .withDescription("Draft child"));
    child.setEntityStatus(EntityStatus.DRAFT);
    child = patchEntity(child.getId().toString(), child);
    GlossaryTerm sibling =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("TableChildSibling"))
                .withGlossary(glossaryFqn)
                .withDescription("Top-level term named like the child"));

    ListParams level = new ListParams();
    level.setLimit(100);
    level.addQueryParam("directChildrenOf", glossaryFqn);
    level.addQueryParam("entityStatus", EntityStatus.APPROVED.value());
    assertEquals(
        Set.of(parent.getName(), sibling.getName()),
        names(client.glossaryTerms().list(level).getData()),
        "a status-filtered level lists that level only");

    String childName = child.getName();
    for (String q :
        List.of(childName.toLowerCase(Locale.ROOT), childName.toUpperCase(Locale.ROOT))) {
      assertEquals(
          Set.of(childName),
          names(searchGlossaryTerms(client, q, glossaryFqn, "Draft", 50, 0).getData()),
          "a search finds a nested term in any case, filtered by status: " + q);
    }
    assertEquals(
        Set.of(sibling.getName()),
        names(searchGlossaryTerms(client, "TableChild", glossaryFqn, "Approved", 50, 0).getData()),
        "the nested Draft term is left out of an Approved search");
    assertEquals(
        Set.of(childName),
        names(
            searchGlossaryTerms(client, "TableChild", parent.getFullyQualifiedName(), null, 50, 0)
                .getData()),
        "a search from a term stays under that term");
  }

  private static Set<String> names(List<GlossaryTerm> terms) {
    return terms.stream().map(GlossaryTerm::getName).collect(Collectors.toSet());
  }

  // ===================================================================
  // ASSET ENDPOINT TESTS WITH PARENT FILTER
  // ===================================================================

  @Test
  void get_assetsCountsWithParentFilter(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create two glossaries with terms
    CreateGlossary createGlossary1 =
        new CreateGlossary()
            .withName(ns.prefix("asset_count_glossary1"))
            .withDescription("Glossary 1 for asset count test");
    Glossary glossary1 = client.glossaries().create(createGlossary1);

    CreateGlossary createGlossary2 =
        new CreateGlossary()
            .withName(ns.prefix("asset_count_glossary2"))
            .withDescription("Glossary 2 for asset count test");
    Glossary glossary2 = client.glossaries().create(createGlossary2);

    // Create terms in glossary1
    CreateGlossaryTerm termReq1 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("count_term1"))
            .withGlossary(glossary1.getFullyQualifiedName())
            .withDescription("Term 1 in glossary 1");
    GlossaryTerm term1 = createEntity(termReq1);

    CreateGlossaryTerm termReq2 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("count_term2"))
            .withGlossary(glossary1.getFullyQualifiedName())
            .withDescription("Term 2 in glossary 1");
    GlossaryTerm term2 = createEntity(termReq2);

    // Create term in glossary2
    CreateGlossaryTerm termReq3 =
        new CreateGlossaryTerm()
            .withName(ns.prefix("count_term3"))
            .withGlossary(glossary2.getFullyQualifiedName())
            .withDescription("Term in glossary 2");
    GlossaryTerm term3 = createEntity(termReq3);

    // Get counts with parent=glossary1 — should only include glossary1's terms
    String countsWithParent = getAssetCounts(client, glossary1.getFullyQualifiedName());
    assertNotNull(countsWithParent);
    ObjectMapper mapper = new ObjectMapper();
    JsonNode filteredCounts = mapper.readTree(countsWithParent);
    assertTrue(
        filteredCounts.has(term1.getFullyQualifiedName()), "Should contain term1 from glossary1");
    assertTrue(
        filteredCounts.has(term2.getFullyQualifiedName()), "Should contain term2 from glossary1");
    assertFalse(
        filteredCounts.has(term3.getFullyQualifiedName()),
        "Should not contain terms from glossary2 when filtering by glossary1");

    // The unfiltered count spans every term on the shared server (get_assetsCountsWithNoParent);
    // the other parent shows the filter keeps each glossary's terms apart.
    JsonNode glossary2Counts =
        mapper.readTree(getAssetCounts(client, glossary2.getFullyQualifiedName()));
    assertTrue(
        glossary2Counts.has(term3.getFullyQualifiedName()), "Should contain term3 from glossary2");
    assertFalse(
        glossary2Counts.has(term1.getFullyQualifiedName()),
        "Should not contain terms from glossary1 when filtering by glossary2");
  }

  @Test
  void get_assetsCountsWithNoParent(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Calling without parent should succeed and return a response
    String counts = getAssetCounts(client, null);
    assertNotNull(counts);
  }

  @Test
  void get_termAssetsById(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary createGlossary =
        new CreateGlossary()
            .withName(ns.prefix("noparent_assets_glossary"))
            .withDescription("Glossary for assets without parent test");
    Glossary glossary = client.glossaries().create(createGlossary);

    CreateGlossaryTerm termReq =
        new CreateGlossaryTerm()
            .withName(ns.prefix("noparent_term"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for no-parent test");
    GlossaryTerm term = createEntity(termReq);

    String result = getTermAssetsById(client, term.getId().toString());
    assertNotNull(result);
  }

  @Test
  void get_termAssetsByName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary createGlossary =
        new CreateGlossary()
            .withName(ns.prefix("noparent_name_glossary"))
            .withDescription("Glossary for name assets without parent test");
    Glossary glossary = client.glossaries().create(createGlossary);

    CreateGlossaryTerm termReq =
        new CreateGlossaryTerm()
            .withName(ns.prefix("noparent_name_term"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for no-parent name test");
    GlossaryTerm term = createEntity(termReq);

    String result = getTermAssetsByName(client, term.getFullyQualifiedName());
    assertNotNull(result);
  }

  @Test
  void test_glossaryTermSearchIndexUpdatedWhenGlossaryOwnerChanges(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    ObjectMapper mapper = new ObjectMapper();

    CreateGlossary glossaryRequest =
        new CreateGlossary()
            .withName(ns.prefix("owner_prop_glossary"))
            .withDescription("Glossary for owner propagation test");
    Glossary glossary = client.glossaries().create(glossaryRequest);

    CreateGlossaryTerm termRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("owner_prop_term"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for owner propagation test");
    GlossaryTerm term = createEntity(termRequest);

    Glossary fetchedGlossary = client.glossaries().get(glossary.getId().toString(), "owners");
    fetchedGlossary.setOwners(List.of(testUser1().getEntityReference()));
    client.glossaries().update(fetchedGlossary.getId().toString(), fetchedGlossary);

    String termId = term.getId().toString();
    Awaitility.await("GlossaryTerm search index should reflect inherited owner from glossary")
        .atMost(java.time.Duration.ofSeconds(30))
        .pollDelay(java.time.Duration.ofMillis(500))
        .pollInterval(java.time.Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String response =
                  client
                      .search()
                      .query("id:" + termId)
                      .index("glossary_term_search_index")
                      .size(1)
                      .execute();
              JsonNode root = mapper.readTree(response);
              JsonNode hits = root.path("hits").path("hits");
              assertTrue(
                  hits.isArray() && !hits.isEmpty(), "GlossaryTerm should be in search index");

              JsonNode source = hits.get(0).path("_source");
              JsonNode owners = source.path("owners");
              assertTrue(
                  owners.isArray() && !owners.isEmpty(),
                  "Owners should be propagated to glossary term search index");
              boolean ownerFound = false;
              for (JsonNode owner : owners) {
                if (testUser1().getId().toString().equals(owner.path("id").asText())) {
                  ownerFound = true;
                  break;
                }
              }
              assertTrue(ownerFound, "Owner should match user set on glossary");
            });
  }

  @Test
  void test_glossaryTermSearchIndexUpdatedWhenGlossaryReviewerChanges(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    ObjectMapper mapper = new ObjectMapper();

    CreateGlossary glossaryRequest =
        new CreateGlossary()
            .withName(ns.prefix("reviewer_prop_glossary"))
            .withDescription("Glossary for reviewer propagation test")
            .withReviewers(List.of(testUser1().getEntityReference()));
    Glossary glossary = client.glossaries().create(glossaryRequest);

    CreateGlossaryTerm termRequest =
        new CreateGlossaryTerm()
            .withName(ns.prefix("reviewer_prop_term"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for reviewer propagation test");
    GlossaryTerm term = createEntity(termRequest);

    String termId = term.getId().toString();
    Awaitility.await("GlossaryTerm search index should reflect inherited reviewers from glossary")
        .atMost(java.time.Duration.ofSeconds(30))
        .pollDelay(java.time.Duration.ofMillis(500))
        .pollInterval(java.time.Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String response =
                  client
                      .search()
                      .query("id:" + termId)
                      .index("glossary_term_search_index")
                      .size(1)
                      .execute();
              JsonNode root = mapper.readTree(response);
              JsonNode hits = root.path("hits").path("hits");
              assertTrue(
                  hits.isArray() && !hits.isEmpty(), "GlossaryTerm should be in search index");

              JsonNode source = hits.get(0).path("_source");
              JsonNode reviewers = source.path("reviewers");
              assertTrue(
                  reviewers.isArray() && !reviewers.isEmpty(),
                  "Reviewers should be propagated to glossary term search index");
              boolean reviewerFound = false;
              for (JsonNode reviewer : reviewers) {
                if (testUser1().getId().toString().equals(reviewer.path("id").asText())) {
                  reviewerFound = true;
                  break;
                }
              }
              assertTrue(reviewerFound, "Reviewer should match user set on glossary");
            });
  }

  @Test
  @ResourceLock(value = SharedResourceLocks.SEARCH_SETTINGS, mode = ResourceAccessMode.READ)
  void test_hierarchySearchKeepsParentOfEveryMatchOnThePage(TestNamespace ns) throws Exception {
    assertHierarchySearchKeepsFullPath(ns, "hier_page", 1);
  }

  @Test
  @ResourceLock(value = SharedResourceLocks.SEARCH_SETTINGS, mode = ResourceAccessMode.READ)
  void test_hierarchySearchKeepsFullPathOfDeeplyNestedMatches(TestNamespace ns) throws Exception {
    assertHierarchySearchKeepsFullPath(ns, "hier_deep", 4);
  }

  // More matches than the page holds, nested under parents that don't match the search: every
  // match on the page must still come back under its full path. Creates index synchronously with a
  // refresh, so no wait is needed; the post_filter keeps other tests' terms out of the result.
  private void assertHierarchySearchKeepsFullPath(TestNamespace ns, String prefix, int depth)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    // Letters that never occur in the generated names (hex + "hier_page/deep_g/l/m"), so no n-gram
    // of the word can fuzzily match a parent's name and parents never compete with the matches
    String word = randomWordFrom("jknoqstuvwxyz", 16);
    int matchCount = 30;
    int pageSize = 25;
    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix(prefix + "_g"))
                    .withDescription("Glossary for hierarchy search"));
    try {
      List<GlossaryTerm> path = new ArrayList<>();
      for (int level = 0; level < depth; level++) {
        path.add(
            createEntity(
                new CreateGlossaryTerm()
                    .withName(ns.shortPrefix(prefix + "_l" + level))
                    .withGlossary(glossary.getFullyQualifiedName())
                    .withParent(level == 0 ? null : path.get(level - 1).getFullyQualifiedName())
                    .withDescription("Parent that does not match the search word")));
      }
      String deepestParent = path.get(depth - 1).getFullyQualifiedName();
      for (int i = 0; i < matchCount; i++) {
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.shortPrefix(prefix + "_m" + i))
                .withGlossary(glossary.getFullyQualifiedName())
                .withParent(deepestParent)
                .withDescription("Child matching " + word));
      }

      String ownGlossary =
          "{\"query\":{\"term\":{\"glossary.name.keyword\":\""
              + glossary.getName().toLowerCase()
              + "\"}}}";
      JsonNode node =
          findByFqn(
              searchGlossaryTerms(client, word, ownGlossary, pageSize, true),
              glossary.getFullyQualifiedName());
      assertNotNull(node, "Glossary of the matches should be returned");
      for (GlossaryTerm parent : path) {
        node = findByFqn(node.path("children"), parent.getFullyQualifiedName());
        assertNotNull(node, "Parent " + parent.getName() + " should be returned");
      }
      assertEquals(
          pageSize,
          node.path("children").size(),
          "Every match on the page should sit under its full path");
    } finally {
      // Best-effort: a cleanup hiccup must not fail a test whose assertions passed
      try {
        client
            .glossaries()
            .delete(
                glossary.getId().toString(),
                java.util.Map.of("hardDelete", "true", "recursive", "true"));
      } catch (Exception ignored) {
        // the namespace-scoped glossary cannot affect other tests' assertions
      }
    }
  }

  private static String randomWordFrom(String alphabet, int length) {
    java.util.concurrent.ThreadLocalRandom random =
        java.util.concurrent.ThreadLocalRandom.current();
    StringBuilder word = new StringBuilder(length);
    for (int i = 0; i < length; i++) {
      word.append(alphabet.charAt(random.nextInt(alphabet.length())));
    }
    return word.toString();
  }

  private static JsonNode searchGlossaryTerms(
      OpenMetadataClient client, String query, String postFilter, int size, boolean hierarchy)
      throws Exception {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("q", query)
            .queryParam("index", "glossary_term_search_index")
            .queryParam("from", "0")
            .queryParam("size", String.valueOf(size))
            .queryParam("deleted", "false")
            .queryParam("post_filter", postFilter)
            .queryParam("getHierarchy", String.valueOf(hierarchy))
            .build();
    return new ObjectMapper()
        .readTree(
            client
                .getHttpClient()
                .executeForString(HttpMethod.GET, "/v1/search/query", null, options));
  }

  private static JsonNode findByFqn(JsonNode nodes, String fqn) {
    for (JsonNode node : nodes) {
      if (fqn.equals(node.path("fullyQualifiedName").asText())) {
        return node;
      }
    }
    return null;
  }

  private String getAssetCounts(OpenMetadataClient client, String parent) {
    RequestOptions.Builder optionsBuilder = RequestOptions.builder();
    if (parent != null) {
      optionsBuilder.queryParam("parent", parent);
    }
    return client
        .getHttpClient()
        .executeForString(
            HttpMethod.GET, "/v1/glossaryTerms/assets/counts", null, optionsBuilder.build());
  }

  private String getTermAssetsById(OpenMetadataClient client, String id) {
    RequestOptions.Builder optionsBuilder = RequestOptions.builder();
    optionsBuilder.queryParam("limit", "10");
    optionsBuilder.queryParam("offset", "0");
    return client
        .getHttpClient()
        .executeForString(
            HttpMethod.GET, "/v1/glossaryTerms/" + id + "/assets", null, optionsBuilder.build());
  }

  private String getTermAssetsByName(OpenMetadataClient client, String fqn) {
    RequestOptions.Builder optionsBuilder = RequestOptions.builder();
    optionsBuilder.queryParam("limit", "10");
    optionsBuilder.queryParam("offset", "0");
    return client
        .getHttpClient()
        .executeForString(
            HttpMethod.GET,
            "/v1/glossaryTerms/name/" + fqn + "/assets",
            null,
            optionsBuilder.build());
  }

  @Test
  void softDeletedReviewer_notReturnedInListEndpoint(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    String userName = ns.shortPrefix("reviewer_list");
    User reviewer =
        client
            .users()
            .create(
                new CreateUser()
                    .withName(userName)
                    .withEmail(userName + "@test.openmetadata.org")
                    .withDescription("Reviewer user for glossary soft-delete list test"));

    CreateGlossaryTerm create =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term_softdel_reviewer"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for soft-delete reviewer list test")
            .withReviewers(List.of(reviewer.getEntityReference()));
    GlossaryTerm term = createEntity(create);

    client.users().delete(reviewer.getId().toString());

    ListParams params =
        new ListParams()
            .setFields("reviewers")
            .withLimit(100)
            .addFilter("glossary", glossary.getId().toString());
    ListResponse<GlossaryTerm> list = listEntities(params);
    GlossaryTerm listed =
        list.getData().stream()
            .filter(t -> t.getId().equals(term.getId()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("GlossaryTerm not found in list"));
    assertTrue(
        listed.getReviewers() == null || listed.getReviewers().isEmpty(),
        "Soft-deleted reviewer must not appear in list endpoint");
  }

  // ===================================================================
  // BULK REMOVE GLOSSARY FROM ASSETS — dryRun behavior (issue #27954)
  // ===================================================================

  @Test
  void test_bulkRemoveGlossaryFromAssets_dryRunTrue_doesNotRemove(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    GlossaryTerm term = createGlossaryTermForBulk(ns, "dr_true");
    Table table = createTableTaggedWithTerm(ns, term, "dr_true");

    AddGlossaryToAssetsRequest dryRunRemove =
        new AddGlossaryToAssetsRequest()
            .withDryRun(true)
            .withAssets(List.of(table.getEntityReference()));
    String path = "/v1/glossaryTerms/" + term.getId() + "/assets/remove";
    BulkOperationResult result =
        client
            .getHttpClient()
            .execute(HttpMethod.PUT, path, dryRunRemove, BulkOperationResult.class);

    assertNotNull(result);
    assertTrue(result.getDryRun(), "Result must propagate dryRun=true");
    assertEquals(1, result.getNumberOfRowsProcessed());
    assertEquals(1, result.getNumberOfRowsPassed());

    Awaitility.await("Glossary tag must remain on table after dryRun=true remove")
        .pollDelay(Duration.ofMillis(500))
        .pollInterval(Duration.ofSeconds(1))
        .atMost(Duration.ofSeconds(15))
        .during(Duration.ofSeconds(5))
        .until(() -> tableHasTag(client, table.getId(), term.getFullyQualifiedName()));
  }

  @Test
  void test_bulkRemoveGlossaryFromAssets_dryRunFalse_removes(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    GlossaryTerm term = createGlossaryTermForBulk(ns, "dr_false");
    Table table = createTableTaggedWithTerm(ns, term, "dr_false");
    var tagCache = CacheBundle.getCachedTagUsageDao();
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
    var tagCache = CacheBundle.getCachedTagUsageDao();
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

  private Table createBareTable(TestNamespace ns, String suffix) {
    OpenMetadataClient client = SdkClients.adminClient();
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    Database database =
        Databases.create()
            .name(ns.shortPrefix("br_db_" + suffix))
            .in(service.getFullyQualifiedName())
            .execute();
    DatabaseSchema schema = DatabaseSchemaTestFactory.create(ns, database.getFullyQualifiedName());

    CreateTable createTable =
        new CreateTable()
            .withName(ns.shortPrefix("br_tbl_" + suffix))
            .withDatabaseSchema(schema.getFullyQualifiedName())
            .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT)));
    return client.tables().create(createTable);
  }

  private Table createTableTaggedWithTerm(TestNamespace ns, GlossaryTerm term, String suffix) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createBareTable(ns, suffix);

    TagLabel termLabel =
        new TagLabel()
            .withTagFQN(term.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);

    Table fetched = client.tables().get(table.getId().toString(), "tags");
    fetched.setTags(List.of(termLabel));
    Table tagged = client.tables().update(table.getId().toString(), fetched);
    assertTrue(
        tableHasTag(client, table.getId(), term.getFullyQualifiedName()),
        "Patched table should already have the glossary term applied");
    return tagged;
  }

  private boolean tableHasTag(OpenMetadataClient client, UUID tableId, String tagFqn) {
    Table refreshed = client.tables().get(tableId.toString(), "tags");
    return refreshed.getTags() != null
        && refreshed.getTags().stream().anyMatch(t -> tagFqn.equals(t.getTagFQN()));
  }

  @Test
  void patch_synonymsReferencesRelatedTerms_recordedInVersionChangeDescription(TestNamespace ns) {
    Glossary glossary = getOrCreateGlossary(ns);
    GlossaryTerm related =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("version_diff_related"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Term the other relates to"));
    GlossaryTerm term =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("version_diff_term"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Term whose version records the additions"));

    term.setSynonyms(List.of("s1"));
    term.setReferences(
        List.of(
            new TermReference()
                .withName("reference1")
                .withEndpoint(URI.create("https://example.com"))));
    term.setRelatedTerms(
        List.of(
            new TermRelation()
                .withTerm(related.getEntityReference())
                .withRelationType("relatedTo")));
    GlossaryTerm patched = patchEntity(term.getId().toString(), term);
    GlossaryTerm version = getVersion(term.getId(), patched.getVersion());

    assertEquals(term.getVersion(), version.getChangeDescription().getPreviousVersion());
    Map<String, String> added =
        version.getChangeDescription().getFieldsAdded().stream()
            .collect(
                java.util.stream.Collectors.toMap(
                    FieldChange::getName, f -> String.valueOf(f.getNewValue()), (a, b) -> a + b));
    assertTrue(added.get("synonyms").contains("s1"), added.toString());
    assertTrue(added.get("references").contains("reference1"), added.toString());
    assertTrue(added.get("relatedTerms").contains(related.getId().toString()), added.toString());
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

  @Test
  void hardDeletingTerm_removesItsTagFromAssets(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);
    GlossaryTerm term =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("deleted_tag_term"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Term whose delete must untag its assets"));
    Table table = createTableTaggedWithTerm(ns, term, "deleted_term_asset");

    hardDeleteEntity(term.getId().toString());

    assertFalse(tableHasTag(client, table.getId(), term.getFullyQualifiedName()));
  }

  @Test
  void hardDeletingParentTerm_removesParentAndChildTagsFromAssets(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);
    GlossaryTerm parent =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("deleted_tag_parent"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Parent whose delete must untag its and its child's assets"));
    GlossaryTerm child =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("deleted_tag_child"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withParent(parent.getFullyQualifiedName())
                .withDescription("Child deleted with its parent"));
    Table parentAsset = createTableTaggedWithTerm(ns, parent, "deleted_parent_asset");
    Table childAsset = createTableTaggedWithTerm(ns, child, "deleted_child_asset");

    client
        .glossaryTerms()
        .delete(parent.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    assertFalse(tableHasTag(client, parentAsset.getId(), parent.getFullyQualifiedName()));
    assertFalse(tableHasTag(client, childAsset.getId(), child.getFullyQualifiedName()));
  }

  @Test
  void hardDeletingGlossary_removesItsTermTagsFromAssets(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("deleted_tag_glossary"))
                    .withDescription("Glossary whose delete must untag its terms' assets"));
    GlossaryTerm term =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("deleted_glossary_term"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Term deleted with its glossary"));
    Table table = createTableTaggedWithTerm(ns, term, "deleted_glossary_asset");

    client
        .glossaries()
        .delete(glossary.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));

    assertFalse(tableHasTag(client, table.getId(), term.getFullyQualifiedName()));
  }

  // ===================================================================
  // BULK PARTIAL-FAILURE STATUS — `numberOfRowsPassed > 0` (was `> 1`)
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
    assertTermHasTag(client, term.getId(), helperTermLabel.getTagFQN());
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
  // BULK ASSET AUTHORIZATION — broken access control fix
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
    // column by FQN) uses the id value — mirroring the tableColumn asset the Assets page sends.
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
   * the asset processed with no failures — which the endpoint only returns after applying the change.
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
   * restricted caller needs an explicit DENY rule — deny wins over the inherited allow.
   */
  private String deniedGlossaryEditToken(TestNamespace ns, String suffix) {
    return deniedGlossaryOperationToken(ns, suffix, MetadataOperation.EDIT_GLOSSARY_TERMS);
  }

  private String deniedGlossaryOperationToken(
      TestNamespace ns, String suffix, MetadataOperation operation) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String prefix = ns.shortPrefix("gtNoEdit_" + suffix);
    Rule deny =
        new Rule()
            .withName("DenyGlossaryTermEdit")
            .withResources(List.of("All"))
            .withOperations(List.of(operation))
            .withEffect(Rule.Effect.DENY);
    final List<Rule> rules = new ArrayList<>(List.of(deny));
    if (operation == MetadataOperation.VIEW_BASIC) {
      rules.add(
          new Rule()
              .withName("AllowGlossaryTermCreate")
              .withResources(List.of("glossaryTerm"))
              .withOperations(List.of(MetadataOperation.CREATE))
              .withEffect(Rule.Effect.ALLOW));
    }
    Policy policy =
        admin.policies().create(new CreatePolicy().withName(prefix + "_pol").withRules(rules));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(prefix + "_role")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    Team team =
        admin
            .teams()
            .create(
                new CreateTeam()
                    .withName(prefix + "_team")
                    .withTeamType(CreateTeam.TeamType.GROUP)
                    .withDefaultRoles(List.of(role.getId())));
    String email = prefix + "@test.openmetadata.org";
    User user =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(prefix)
                    .withEmail(email)
                    .withTeams(List.of(team.getId())));
    return JwtAuthProvider.tokenFor(user.getEmail(), user.getEmail(), new String[] {}, 3600);
  }

  private String dataConsumerToken(TestNamespace ns, String suffix) {
    String prefix = ns.shortPrefix("gtConsumer_" + suffix);
    String email = prefix + "@test.openmetadata.org";
    User user =
        SdkClients.adminClient().users().create(new CreateUser().withName(prefix).withEmail(email));
    return JwtAuthProvider.tokenFor(user.getEmail(), user.getEmail(), new String[] {}, 3600);
  }

  // -------------------------------------------------------------------------
  // GET /glossaryTerms/byIds — batch fetch tests
  //
  // Regression coverage for the Sentry-reported N+1 on the Relations Graph
  // tab: the UI used to fan out N parallel `GET /glossaryTerms/{id}` calls
  // (~180ms each) to hydrate related-term graphs. The byIds endpoint replaces
  // that with a single batched call.
  // -------------------------------------------------------------------------

  @Test
  void getGlossaryTermsByIds_returnsAllRequestedTerms_inOneCall(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    GlossaryTerm term1 =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("byids_term1"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("byIds test term 1"));
    GlossaryTerm term2 =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("byids_term2"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("byIds test term 2"));
    GlossaryTerm term3 =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("byids_term3"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("byIds test term 3"));

    String idsParam = term1.getId() + "," + term2.getId() + "," + term3.getId();
    String response = byIds(client, idsParam, null);

    JsonNode arr = new ObjectMapper().readTree(response);
    assertTrue(arr.isArray(), "Response must be a JSON array");
    assertEquals(3, arr.size(), "All 3 requested terms should be returned");
  }

  @Test
  void getGlossaryTermsByIds_honorsFieldsParam_hydratesRelatedTerms(TestNamespace ns)
      throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    GlossaryTerm related =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("byids_related"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Related term"));
    GlossaryTerm focused =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("byids_focused"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Focused term")
                .withRelatedTerms(List.of(related.getFullyQualifiedName())));

    String response =
        byIds(client, focused.getId().toString(), "relatedTerms,children,parent,owners");

    JsonNode arr = new ObjectMapper().readTree(response);
    assertEquals(1, arr.size());
    JsonNode node = arr.get(0);
    JsonNode relatedTerms = node.path("relatedTerms");
    assertTrue(
        relatedTerms.isArray() && relatedTerms.size() == 1,
        "relatedTerms should be hydrated when requested via fields=relatedTerms");
    // TermRelation shape is {relationType, term: {id, ...}} — the id lives
    // nested under `term`, not at the top of the array element.
    assertEquals(related.getId().toString(), relatedTerms.get(0).path("term").path("id").asText());
  }

  @Test
  void getGlossaryTermsByIds_silentlyOmitsMissingIds(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = getOrCreateGlossary(ns);

    GlossaryTerm real =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.prefix("byids_real"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Real term"));
    UUID fake = UUID.randomUUID();

    String response = byIds(client, real.getId() + "," + fake, null);

    JsonNode arr = new ObjectMapper().readTree(response);
    assertEquals(
        1, arr.size(), "Missing Ids must be silently dropped, not raise a 404 for the batch");
    assertEquals(real.getId().toString(), arr.get(0).path("id").asText());
  }

  @Test
  void getGlossaryTermsByIds_emptyIdsParam_returnsEmptyArray(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    String response = byIds(client, "", null);

    JsonNode arr = new ObjectMapper().readTree(response);
    assertTrue(arr.isArray());
    assertEquals(0, arr.size());
  }

  @Test
  void getGlossaryTermsByIds_malformedUuid_returns400(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // The SDK throws InvalidRequestException ONLY for HTTP 400 — any
    // other status surfaces as ApiException or a status-specific
    // subclass, so the type assertion locks the status code while the
    // message substring locks the error body.
    InvalidRequestException ex =
        assertThrows(
            InvalidRequestException.class, () -> byIds(client, "not-a-uuid,also-not-a-uuid", null));
    assertTrue(
        ex.getMessage().toLowerCase().contains("invalid"),
        "Expected 'invalid' in the error body, got: " + ex.getMessage());
  }

  @Test
  void getGlossaryTermsByIds_tooManyIds_returns400(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // 101 > MAX_BATCH_BY_IDS (100) — small enough that the URL stays well
    // under Jetty's 8 KB request-header limit so the request reaches the
    // resource's server-side cap and gets a real 400 (instead of being
    // rejected upstream with 431 Request Header Fields Too Large).
    StringBuilder ids = new StringBuilder();
    for (int i = 0; i < 101; i++) {
      if (i > 0) {
        ids.append(',');
      }
      ids.append(UUID.randomUUID());
    }

    InvalidRequestException ex =
        assertThrows(InvalidRequestException.class, () -> byIds(client, ids.toString(), null));
    assertTrue(
        ex.getMessage().toLowerCase().contains("too many"),
        "Expected 'too many' in the error body, got: " + ex.getMessage());
  }

  private String byIds(OpenMetadataClient client, String idsParam, String fieldsParam) {
    RequestOptions.Builder opts = RequestOptions.builder().queryParam("ids", idsParam);
    if (fieldsParam != null) {
      opts.queryParam("fields", fieldsParam);
    }
    return client
        .getHttpClient()
        .executeForString(HttpMethod.GET, "/v1/glossaryTerms/byIds", null, opts.build());
  }

  // -------------------------------------------------------------------------
  // Issue #28696: renaming a glossary term so the new name keeps the original
  // name as a PREFIX (e.g. "Customer Lifetime Value" -> "Customer Lifetime
  // Value Renamed") corrupted the glossary tagFQN on every linked asset in the
  // search index. The term's asset page then showed 0 assets even though the
  // database relationship stayed intact.
  //
  // Root cause: a non-idempotent prefix replace runs twice on the same asset
  // doc. updateAssetIndexes (in-transaction) rewrites the tag old -> new, then
  // propagateToRelatedEntities (post-commit, gated on the simultaneous
  // displayName change a UI rename sends) re-runs replace(oldFqn, newFqn) on
  // the already-renamed tag, producing "<newFqn> Renamed" because the new FQN
  // still startsWith the old FQN.
  // -------------------------------------------------------------------------
  @Test
  void test_renameGlossaryTermPrefixExtension_keepsAssetGlossaryTagInSearch(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    ObjectMapper mapper = new ObjectMapper();

    // Short, dot-free names: the FQN must stay unquoted so the new FQN literally
    // startsWith the old one, and stay well under the tag_usage.tagFQN(256) limit.
    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("clv_g"))
                    .withDescription("Glossary for rename-prefix search regression (#28696)"));
    GlossaryTerm term =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.shortPrefix("clv"))
                .withDisplayName("Customer Lifetime Value")
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Term for rename-prefix search regression (#28696)"));
    String oldFqn = term.getFullyQualifiedName();

    Table table = createTableTaggedWithTerm(ns, term, "clv_asset");
    String tableId = table.getId().toString();

    awaitTableGlossaryTag(client, mapper, tableId, oldFqn);

    // UI rename shape: the new name extends the old name as a prefix AND the
    // displayName changes in the same PATCH (EntityNameModal submits both).
    GlossaryTerm toRename = client.glossaryTerms().get(term.getId().toString(), "tags");
    toRename.setName(term.getName() + " Renamed");
    toRename.setDisplayName("Customer Lifetime Value Renamed");
    GlossaryTerm renamed = patchEntity(term.getId().toString(), toRename);

    String newFqn = renamed.getFullyQualifiedName();
    assertNotEquals(oldFqn, newFqn);
    assertTrue(
        newFqn.startsWith(oldFqn),
        "Reproduction requires the new FQN to extend the old FQN as a prefix: " + newFqn);

    // The asset's glossary tag in search must equal the NEW FQN exactly. The
    // regression produced "<newFqn> Renamed", dropping the asset from the term.
    awaitTableGlossaryTag(client, mapper, tableId, newFqn);

    // ...and the term's asset listing (search backed) must still surface the table.
    awaitGlossaryTagAssetSearchable(client, mapper, newFqn, tableId);
  }

  // -------------------------------------------------------------------------
  // #32433: renaming a glossary must rewrite tags.tagFQN on the search docs of
  // every asset tagged with its terms (tables and data products), and leave a
  // sibling glossary whose name extends the old one untouched.
  // -------------------------------------------------------------------------
  @Test
  void test_renameGlossary_rewritesAssetGlossaryTagsInSearch(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    ObjectMapper mapper = new ObjectMapper();
    String glossaryName = ns.shortPrefix("fin_g");
    GlossaryTerm term = createTermInNewGlossary(client, glossaryName);
    GlossaryTerm siblingTerm = createTermInNewGlossary(client, glossaryName + "rpt");

    Table table = createTableTaggedWithTerm(ns, term, "gl_rename");
    String tableId = table.getId().toString();
    Table withSibling = client.tables().get(tableId, "tags");
    withSibling.setTags(List.of(glossaryLabel(term), glossaryLabel(siblingTerm)));
    client.tables().update(tableId, withSibling);
    String productId = createDataProductTaggedWith(client, ns, term).getId().toString();

    awaitGlossaryTagsInSearch(
        client,
        mapper,
        "table_search_index",
        tableId,
        Set.of(term.getFullyQualifiedName(), siblingTerm.getFullyQualifiedName()));
    awaitGlossaryTagsInSearch(
        client,
        mapper,
        "data_product_search_index",
        productId,
        Set.of(term.getFullyQualifiedName()));

    Glossary glossary = client.glossaries().getByName(glossaryName);
    String renamedGlossary = glossaryName + "_renamed";
    glossary.setName(renamedGlossary);
    client.glossaries().update(glossary.getId().toString(), glossary);
    String renamedTermFqn = renamedGlossary + "." + term.getName();

    awaitGlossaryTagsInSearch(
        client,
        mapper,
        "table_search_index",
        tableId,
        Set.of(renamedTermFqn, siblingTerm.getFullyQualifiedName()));
    awaitGlossaryTagsInSearch(
        client, mapper, "data_product_search_index", productId, Set.of(renamedTermFqn));
  }

  private GlossaryTerm createTermInNewGlossary(OpenMetadataClient client, String glossaryName) {
    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(glossaryName)
                    .withDescription("Glossary for the glossary-rename search regression"));
    return createEntity(
        new CreateGlossaryTerm()
            .withName("rev")
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term for the glossary-rename search regression"));
  }

  private static TagLabel glossaryLabel(GlossaryTerm term) {
    return new TagLabel()
        .withTagFQN(term.getFullyQualifiedName())
        .withSource(TagLabel.TagSource.GLOSSARY)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  private DataProduct createDataProductTaggedWith(
      OpenMetadataClient client, TestNamespace ns, GlossaryTerm term) {
    Domain domain =
        client
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.shortPrefix("gl_dom"))
                    .withDescription("Domain for the glossary-rename search regression")
                    .withDomainType(DomainType.AGGREGATE));
    return client
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(ns.shortPrefix("gl_dp"))
                .withDescription("Data product for the glossary-rename search regression")
                .withDomains(List.of(domain.getFullyQualifiedName()))
                .withTags(List.of(glossaryLabel(term))));
  }

  private void awaitGlossaryTagsInSearch(
      OpenMetadataClient client,
      ObjectMapper mapper,
      String index,
      String entityId,
      Set<String> expectedGlossaryFqns) {
    Awaitility.await(
            "%s doc %s carries glossary tags %s".formatted(index, entityId, expectedGlossaryFqns))
        .atMost(Duration.ofSeconds(60))
        .pollDelay(Duration.ofMillis(500))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String response =
                  client.search().query("id:" + entityId).index(index).size(1).execute();
              JsonNode hits = mapper.readTree(response).path("hits").path("hits");
              assertTrue(
                  hits.isArray() && !hits.isEmpty(), "%s should be indexed".formatted(entityId));
              Set<String> glossaryFqns = new HashSet<>();
              for (JsonNode tag : hits.get(0).path("_source").path("tags")) {
                if ("Glossary".equals(tag.path("source").asText())) {
                  glossaryFqns.add(tag.path("tagFQN").asText());
                }
              }
              assertEquals(expectedGlossaryFqns, glossaryFqns);
            });
  }

  @Test
  void test_renameGlossaryTermUpdatesConversationEntityLink(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("conversation_rename_glossary"))
                    .withDescription("Glossary for Conversation V2 rename coverage"));
    GlossaryTerm term =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.shortPrefix("conversation_rename_term"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Term for Conversation V2 rename coverage"));
    String oldFqn = term.getFullyQualifiedName();
    String oldAbout = "<#E::glossaryTerm::" + oldFqn + ">";
    String createdJson =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.POST,
                "/v1/conversations",
                new CreateConversation()
                    .withAbout(oldAbout)
                    .withMessage("Conversation survives glossary term rename"),
                RequestOptions.builder().build());
    Conversation created = new ObjectMapper().readValue(createdJson, Conversation.class);

    GlossaryTerm toRename = client.glossaryTerms().get(term.getId().toString(), "tags");
    toRename.setName(term.getName() + " Renamed");
    GlossaryTerm renamed = patchEntity(term.getId().toString(), toRename);
    String newFqn = renamed.getFullyQualifiedName();
    String updatedJson =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/conversations/" + created.getId(),
                null,
                RequestOptions.builder().build());
    Conversation updated = new ObjectMapper().readValue(updatedJson, Conversation.class);

    assertEquals(newFqn, updated.getEntityRef().getFullyQualifiedName());
    assertEquals("<#E::glossaryTerm::" + newFqn + ">", updated.getAbout());
    assertConversationLookup(client, oldAbout, created.getId(), false);
    assertConversationLookup(client, "<#E::glossaryTerm::" + newFqn + ">", created.getId(), true);
  }

  @Test
  void test_renameTermWithQuotesAndBackslashes_movesItsChildrenAndTheirTags(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary =
        client
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.shortPrefix("quoted_g"))
                    .withDescription("Glossary for renames of names with quotes and backslashes"));
    GlossaryTerm parent =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.shortPrefix("o") + "\\'\\'brien 100%_off")
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Parent whose name has quotes, backslashes and wildcards"));
    GlossaryTerm child =
        createEntity(
            new CreateGlossaryTerm()
                .withName(ns.shortPrefix("child"))
                .withGlossary(glossary.getFullyQualifiedName())
                .withParent(parent.getFullyQualifiedName())
                .withDescription("Child that follows the rename"));
    Table table = createTableTaggedWithTerm(ns, child, "quoted_asset");
    // The rename finds the assets whose cached tags it must drop through search, so the table has
    // to be searchable under the child's old FQN first. Reading it then caches the old label: a
    // rename that fails to evict it leaves that label for the read below.
    awaitTableGlossaryTag(
        client, new ObjectMapper(), table.getId().toString(), child.getFullyQualifiedName());
    assertTrue(tableHasTag(client, table.getId(), child.getFullyQualifiedName()));

    GlossaryTerm toRename = client.glossaryTerms().get(parent.getId().toString(), "tags");
    toRename.setName(ns.shortPrefix("renamed") + " it's fine");
    GlossaryTerm renamed = patchEntity(parent.getId().toString(), toRename);

    String childFqn = renamed.getFullyQualifiedName() + "." + child.getName();
    assertEquals(
        childFqn, client.glossaryTerms().get(child.getId().toString()).getFullyQualifiedName());
    assertEquals(child.getId(), client.glossaryTerms().getByName(childFqn).getId());
    assertTrue(
        tableHasTag(client, table.getId(), childFqn),
        "The table's label for the child term must follow the rename");
  }

  private void assertConversationLookup(
      OpenMetadataClient client, String entityLink, UUID conversationId, boolean expected)
      throws Exception {
    RequestOptions options =
        RequestOptions.builder()
            .queryParam("entityLink", entityLink)
            .queryParam("limit", "100")
            .build();
    String response =
        client.getHttpClient().executeForString(HttpMethod.GET, "/v1/conversations", null, options);
    JsonNode data = new ObjectMapper().readTree(response).path("data");
    boolean found = false;
    for (JsonNode item : data) {
      if (conversationId.toString().equals(item.path("id").asText())) {
        found = true;
        break;
      }
    }
    assertEquals(expected, found);
  }

  private void awaitTableGlossaryTag(
      OpenMetadataClient client, ObjectMapper mapper, String tableId, String expectedGlossaryFqn) {
    Awaitility.await("table search doc carries glossary tag " + expectedGlossaryFqn)
        .atMost(Duration.ofSeconds(60))
        .pollDelay(Duration.ofMillis(500))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String response =
                  client
                      .search()
                      .query("id:" + tableId)
                      .index("table_search_index")
                      .size(1)
                      .execute();
              JsonNode hits = mapper.readTree(response).path("hits").path("hits");
              assertTrue(hits.isArray() && !hits.isEmpty(), "table should be indexed");
              List<String> glossaryFqns = new ArrayList<>();
              for (JsonNode tag : hits.get(0).path("_source").path("tags")) {
                if ("Glossary".equals(tag.path("source").asText())) {
                  glossaryFqns.add(tag.path("tagFQN").asText());
                }
              }
              assertTrue(
                  glossaryFqns.contains(expectedGlossaryFqn),
                  "Expected glossary tagFQN '"
                      + expectedGlossaryFqn
                      + "' on table search doc but found "
                      + glossaryFqns);
            });
  }

  private void awaitGlossaryTagAssetSearchable(
      OpenMetadataClient client, ObjectMapper mapper, String glossaryFqn, String tableId) {
    String queryFilter =
        "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"tags.tagFQN\":\"" + glossaryFqn + "\"}}]}}}";
    Awaitility.await("asset is searchable by glossary tag " + glossaryFqn)
        .atMost(Duration.ofSeconds(60))
        .pollDelay(Duration.ofMillis(500))
        .pollInterval(Duration.ofSeconds(1))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              String response =
                  client
                      .search()
                      .query("*")
                      .index("table_search_index")
                      .queryFilter(queryFilter)
                      .size(50)
                      .execute();
              JsonNode hits = mapper.readTree(response).path("hits").path("hits");
              boolean found = false;
              for (JsonNode hit : hits) {
                if (tableId.equals(hit.path("_id").asText())
                    || tableId.equals(hit.path("_source").path("id").asText())) {
                  found = true;
                  break;
                }
              }
              assertTrue(
                  found,
                  "Glossary term assets page (search by tags.tagFQN="
                      + glossaryFqn
                      + ") must still include the linked table");
            });
  }

  /** Rename, then edit the description in the same session: the rename survives consolidation. */
  @Test
  void test_renameAndUpdateDescriptionConsolidation(final TestNamespace ns) {
    final GlossaryTerm entity = createEntity(createMinimalRequest(ns));
    final GlossaryTerm updated =
        renameThenUpdateDescription(entity, "renamed_" + ns.uniqueShortId(), 1);
    assertEquals(
        updated.getFullyQualifiedName(),
        getEntityByName(updated.getFullyQualifiedName()).getFullyQualifiedName());
  }
}
