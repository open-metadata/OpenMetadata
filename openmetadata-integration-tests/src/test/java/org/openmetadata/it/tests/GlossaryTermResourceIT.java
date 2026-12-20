package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.GlossaryTermITSupport.createGlossary;
import static org.openmetadata.it.tests.GlossaryTermITSupport.getOrCreateGlossary;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.service.Entity;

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

  private static final TestNamespace CLASS_NAMESPACE = new TestNamespace("GlossaryTermResourceIT");
  private static volatile Glossary sharedGlossary;

  @BeforeAll
  static void createSharedGlossary() {
    final CreateGlossary createGlossary =
        new CreateGlossary()
            .withName(CLASS_NAMESPACE.prefix("shared_glossary"))
            .withDescription("Shared test glossary for GlossaryTermResourceIT");
    sharedGlossary =
        CLASS_NAMESPACE.trackRoot(
            Entity.GLOSSARY, SdkClients.adminClient().glossaries().create(createGlossary));
  }

  @AfterAll
  static void deleteSharedGlossary() {
    sharedGlossary = null;
    NamespaceCleanup.deleteRoots(CLASS_NAMESPACE.drainTrackedRoots());
  }

  private Glossary resolveGlossary(final TestNamespace ns) {
    final Glossary glossary = sharedGlossary;
    return glossary != null && ns.belongsTo(GlossaryTermResourceIT.class)
        ? glossary
        : getOrCreateGlossary(ns);
  }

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
  protected CreateGlossaryTerm createMinimalRequest(final TestNamespace ns) {
    final Glossary glossary =
        lastCreatedGlossary != null ? lastCreatedGlossary : resolveGlossary(ns);

    return new CreateGlossaryTerm()
        .withName(ns.prefix("term"))
        .withGlossary(glossary.getFullyQualifiedName())
        .withDescription("Test glossary term created by integration test");
  }

  @Override
  protected CreateGlossaryTerm createRequest(final String name, final TestNamespace ns) {
    return new CreateGlossaryTerm()
        .withName(name)
        .withGlossary(resolveGlossary(ns).getFullyQualifiedName())
        .withDescription("Test glossary term");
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
