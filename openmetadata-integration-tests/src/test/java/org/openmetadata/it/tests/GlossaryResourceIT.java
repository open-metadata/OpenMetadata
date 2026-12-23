/*
 *  Copyright 2021 Collate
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.openmetadata.csv.EntityCsv.IMPORT_FAILED;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.util.CustomPropertyTestSupport;
import org.openmetadata.it.util.GovernanceWorkflowActions;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.resources.glossary.GlossaryResource;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Integration tests for Glossary entity operations.
 *
 * <p>Extends BaseEntityIT to inherit all common entity tests. Adds glossary-specific tests for
 * reviewers, mutually exclusive terms, and term hierarchy.
 *
 * <p>Migrated from: org.openmetadata.service.resources.glossary.GlossaryResourceTest
 */
@Execution(ExecutionMode.CONCURRENT)
public class GlossaryResourceIT extends BaseEntityIT<Glossary, CreateGlossary> {
  private static final org.slf4j.Logger log =
      org.slf4j.LoggerFactory.getLogger(GlossaryResourceIT.class);

  private static final String GLOSSARY_TERM_CSV_HEADER =
      "parent,name*,displayName,description,synonyms,relatedTerms,references,tags,reviewers,owner,glossaryStatus,color,iconURL,domains,extension\n";

  {
    supportsImportExport = true;
    supportsAsyncDelete = true;
    supportsBatchImport = true;
    supportsRecursiveImport = true; // Glossary supports recursive import with hierarchical terms
  }

  private Glossary lastCreatedGlossary;

  public GlossaryResourceIT() {
    supportsFollowers = false;
    supportsTags = true;
    supportsDomains = true;
    supportsDataProducts = true;
    supportsDataProductAssetsSearch = false;
    supportsSoftDelete = true;
    supportsPatch = true;
    supportsOwners = true;
    supportsListHistoryByTimestamp = true;
  }

  @Override
  protected String getResourcePath() {
    return GlossaryResource.COLLECTION_PATH;
  }

  @Override
  protected CreateGlossary createMinimalRequest(TestNamespace ns) {
    return new CreateGlossary()
        .withName(ns.prefix("glossary"))
        .withDescription("Test glossary created by integration test");
  }

  @Override
  protected CreateGlossary createRequest(String name, TestNamespace ns) {
    return new CreateGlossary().withName(name).withDescription("Test glossary");
  }

  @Override
  protected Glossary createEntity(CreateGlossary createRequest) {
    return SdkClients.adminClient().glossaries().create(createRequest);
  }

  @Override
  protected Glossary getEntity(String id) {
    return SdkClients.adminClient().glossaries().get(id);
  }

  @Override
  protected Glossary getEntityByName(String fqn) {
    return SdkClients.adminClient().glossaries().getByName(fqn);
  }

  @Override
  protected Glossary patchEntity(String id, Glossary entity) {
    entity.setTermCount(null);
    entity.setUsageCount(null);
    return SdkClients.adminClient().glossaries().update(id, entity);
  }

  @Override
  protected void deleteEntity(String id) {
    SdkClients.adminClient().glossaries().delete(id);
  }

  @Override
  protected void restoreEntity(String id) {
    SdkClients.adminClient().glossaries().restore(id);
  }

  @Override
  protected void hardDeleteEntity(String id) {
    SdkClients.adminClient()
        .glossaries()
        .delete(id, Map.of("hardDelete", "true", "recursive", "true"));
  }

  @Override
  protected String getEntityType() {
    return "glossary";
  }

  @Override
  protected void validateCreatedEntity(Glossary entity, CreateGlossary createRequest) {
    assertEquals(createRequest.getName(), entity.getName());
    if (createRequest.getDescription() != null) {
      assertEquals(createRequest.getDescription(), entity.getDescription());
    }
    if (createRequest.getMutuallyExclusive() != null) {
      assertEquals(createRequest.getMutuallyExclusive(), entity.getMutuallyExclusive());
    }
  }

  @Override
  protected Glossary getEntityWithFields(String id, String fields) {
    return SdkClients.adminClient().glossaries().get(id, fields);
  }

  @Override
  protected Glossary getEntityByNameWithFields(String fqn, String fields) {
    return SdkClients.adminClient().glossaries().getByName(fqn, fields);
  }

  @Override
  protected Glossary getEntityIncludeDeleted(String id) {
    return SdkClients.adminClient().glossaries().get(id, null, "deleted");
  }

  @Override
  protected ListResponse<Glossary> listEntities(ListParams params) {
    return SdkClients.adminClient().glossaries().list(params);
  }

  // ===================================================================
  // GLOSSARY-SPECIFIC TESTS
  // ===================================================================

  @Test
  void test_createGlossaryWithDisplayName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.prefix("glossaryDisplayName"))
            .withDisplayName("My Custom Glossary")
            .withDescription("Glossary with display name");

    Glossary glossary = createEntity(create);
    assertEquals("My Custom Glossary", glossary.getDisplayName());
  }

  @Test
  void test_createGlossaryMutuallyExclusive(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.prefix("glossaryMutuallyExclusive"))
            .withMutuallyExclusive(true)
            .withDescription("Mutually exclusive glossary");

    Glossary glossary = createEntity(create);
    assertTrue(glossary.getMutuallyExclusive());
  }

  @Test
  void test_createGlossaryWithOwner(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    EntityReference ownerRef = testUser1().getEntityReference();

    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.prefix("ownedGlossary"))
            .withOwners(List.of(ownerRef))
            .withDescription("Glossary with owner");

    Glossary glossary = createEntity(create);

    Glossary fetched = client.glossaries().get(glossary.getId().toString(), "owners");
    assertNotNull(fetched.getOwners());
    assertFalse(fetched.getOwners().isEmpty());
  }

  @Test
  void test_createGlossaryWithReviewers(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    EntityReference reviewerRef = testUser1().getEntityReference();

    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.prefix("reviewedGlossary"))
            .withReviewers(List.of(reviewerRef))
            .withDescription("Glossary with reviewers");

    Glossary glossary = createEntity(create);

    Glossary fetched = client.glossaries().get(glossary.getId().toString(), "reviewers");
    assertNotNull(fetched.getReviewers());
    assertFalse(fetched.getReviewers().isEmpty());
  }

  @Test
  void test_updateGlossaryDescription(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create = createMinimalRequest(ns);
    Glossary glossary = createEntity(create);

    glossary.setDescription("Updated glossary description");
    Glossary updated = patchEntity(glossary.getId().toString(), glossary);

    assertEquals("Updated glossary description", updated.getDescription());
  }

  @Test
  void test_updateGlossaryDisplayName(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create = createMinimalRequest(ns);
    Glossary glossary = createEntity(create);

    glossary.setDisplayName("My Updated Glossary");
    Glossary updated = patchEntity(glossary.getId().toString(), glossary);

    assertEquals("My Updated Glossary", updated.getDisplayName());
  }

  @Test
  void test_mutuallyExclusiveImmutableAfterCreation(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.prefix("immutableMutuallyExclusive"))
            .withMutuallyExclusive(false)
            .withDescription("Glossary with immutable mutuallyExclusive");

    Glossary glossary = createEntity(create);
    assertFalse(glossary.getMutuallyExclusive());

    glossary.setMutuallyExclusive(true);
    Glossary updated = patchEntity(glossary.getId().toString(), glossary);

    assertFalse(updated.getMutuallyExclusive());
  }

  @Test
  void test_addReviewersToGlossary(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create = createMinimalRequest(ns);
    Glossary glossary = createEntity(create);

    Glossary fetched = client.glossaries().get(glossary.getId().toString(), "reviewers");
    EntityReference reviewerRef = testUser1().getEntityReference();
    fetched.setReviewers(List.of(reviewerRef));

    Glossary updated = patchEntity(fetched.getId().toString(), fetched);

    Glossary verify = client.glossaries().get(updated.getId().toString(), "reviewers");
    assertNotNull(verify.getReviewers());
    assertTrue(verify.getReviewers().stream().anyMatch(r -> r.getId().equals(reviewerRef.getId())));
  }

  @Test
  void test_softDeleteAndRestoreGlossary(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create = createMinimalRequest(ns);
    Glossary glossary = createEntity(create);
    String glossaryId = glossary.getId().toString();

    deleteEntity(glossaryId);

    assertThrows(
        Exception.class, () -> getEntity(glossaryId), "Deleted glossary should not be retrievable");

    Glossary deleted = getEntityIncludeDeleted(glossaryId);
    assertTrue(deleted.getDeleted());

    restoreEntity(glossaryId);

    Glossary restored = getEntity(glossaryId);
    assertFalse(restored.getDeleted());
  }

  @Test
  void test_hardDeleteGlossary(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create = createMinimalRequest(ns);
    Glossary glossary = createEntity(create);
    String glossaryId = glossary.getId().toString();

    hardDeleteEntity(glossaryId);

    assertThrows(
        Exception.class,
        () -> getEntity(glossaryId),
        "Hard deleted glossary should not be retrievable");
  }

  @Test
  void test_glossaryVersionHistory(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create = createMinimalRequest(ns);
    Glossary glossary = createEntity(create);
    assertEquals(0.1, glossary.getVersion(), 0.001);

    glossary.setDescription("Updated description v1");
    Glossary v2 = patchEntity(glossary.getId().toString(), glossary);
    assertEquals(0.2, v2.getVersion(), 0.001);

    var history = client.glossaries().getVersionList(glossary.getId());
    assertNotNull(history);
    assertNotNull(history.getVersions());
    assertTrue(history.getVersions().size() >= 2);
  }

  @Test
  void test_listGlossaries(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    for (int i = 0; i < 3; i++) {
      CreateGlossary create =
          new CreateGlossary()
              .withName(ns.prefix("listGlossary" + i))
              .withDescription("Glossary for list test");
      createEntity(create);
    }

    ListParams params = new ListParams();
    params.setLimit(100);
    ListResponse<Glossary> response = listEntities(params);

    assertNotNull(response);
    assertNotNull(response.getData());
    assertTrue(response.getData().size() >= 3);
  }

  @Test
  void test_getGlossaryWithReviewersField(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    EntityReference reviewerRef = testUser1().getEntityReference();

    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.prefix("glossaryWithReviewersField"))
            .withReviewers(List.of(reviewerRef))
            .withDescription("Glossary to test reviewers field");

    Glossary glossary = createEntity(create);

    Glossary fetched = client.glossaries().get(glossary.getId().toString(), "reviewers");
    assertNotNull(fetched.getReviewers());
    assertFalse(fetched.getReviewers().isEmpty());

    for (EntityReference reviewer : fetched.getReviewers()) {
      assertNotNull(reviewer.getId());
      assertNotNull(reviewer.getName());
      assertNotNull(reviewer.getType());
    }
  }

  @Test
  void test_getGlossaryWithOwnersField(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    EntityReference ownerRef = testUser1().getEntityReference();

    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.prefix("glossaryWithOwnersField"))
            .withOwners(List.of(ownerRef))
            .withDescription("Glossary to test owners field");

    Glossary glossary = createEntity(create);

    Glossary fetched = client.glossaries().get(glossary.getId().toString(), "owners");
    assertNotNull(fetched.getOwners());
    assertFalse(fetched.getOwners().isEmpty());

    for (EntityReference owner : fetched.getOwners()) {
      assertNotNull(owner.getId());
      assertNotNull(owner.getName());
      assertNotNull(owner.getType());
    }
  }

  @Test
  void test_createGlossaryNotMutuallyExclusive(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.prefix("glossaryNotMutuallyExclusive"))
            .withMutuallyExclusive(false)
            .withDescription("Not mutually exclusive glossary");

    Glossary glossary = createEntity(create);
    assertFalse(glossary.getMutuallyExclusive());
  }

  @Test
  void test_addMultipleReviewers(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create = createMinimalRequest(ns);
    Glossary glossary = createEntity(create);

    Glossary fetched = client.glossaries().get(glossary.getId().toString(), "reviewers");

    EntityReference reviewer1 = testUser1().getEntityReference();
    EntityReference reviewer2 = testUser2().getEntityReference();
    fetched.setReviewers(List.of(reviewer1, reviewer2));

    Glossary updated = patchEntity(fetched.getId().toString(), fetched);

    Glossary verify = client.glossaries().get(updated.getId().toString(), "reviewers");
    assertNotNull(verify.getReviewers());
    assertEquals(2, verify.getReviewers().size());
  }

  @Test
  void test_patchAddDeleteReviewers(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create = createMinimalRequest(ns);
    Glossary glossary = createEntity(create);

    Glossary fetched = client.glossaries().get(glossary.getId().toString(), "reviewers");
    EntityReference reviewer1 = testUser1().getEntityReference();
    fetched.setReviewers(List.of(reviewer1));

    Glossary updated = patchEntity(fetched.getId().toString(), fetched);
    assertEquals(0.2, updated.getVersion(), 0.001);

    Glossary verify = client.glossaries().get(updated.getId().toString(), "reviewers");
    assertNotNull(verify.getReviewers());
    assertEquals(1, verify.getReviewers().size());

    EntityReference reviewer2 = testUser2().getEntityReference();
    verify.setReviewers(List.of(reviewer1, reviewer2));
    updated = patchEntity(verify.getId().toString(), verify);

    verify = client.glossaries().get(updated.getId().toString(), "reviewers");
    assertEquals(2, verify.getReviewers().size());

    verify.setReviewers(List.of(reviewer2));
    updated = patchEntity(verify.getId().toString(), verify);

    verify = client.glossaries().get(updated.getId().toString(), "reviewers");
    assertEquals(1, verify.getReviewers().size());
    assertEquals(reviewer2.getId(), verify.getReviewers().get(0).getId());
  }

  @Test
  void test_updateGlossaryMutuallyExclusiveRemainsSame(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.prefix("mutuallyExclusiveGlossary"))
            .withMutuallyExclusive(true)
            .withDescription("Test mutually exclusive immutability");

    Glossary glossary = createEntity(create);
    assertTrue(glossary.getMutuallyExclusive());

    glossary.setMutuallyExclusive(false);
    Glossary updated = patchEntity(glossary.getId().toString(), glossary);

    assertTrue(updated.getMutuallyExclusive());
  }

  @Test
  void test_glossaryWithDomain(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    EntityReference domainRef = testDomain().getEntityReference();

    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.prefix("glossaryWithDomain"))
            .withDomains(List.of(domainRef.getFullyQualifiedName()))
            .withDescription("Glossary with domain");

    Glossary glossary = createEntity(create);

    Glossary fetched = client.glossaries().get(glossary.getId().toString(), "domains");
    assertNotNull(fetched.getDomains());
    assertFalse(fetched.getDomains().isEmpty());
    assertEquals(domainRef.getId(), fetched.getDomains().get(0).getId());
  }

  @Test
  void test_glossaryWithTagsAndOwner(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    EntityReference ownerRef = testUser1().getEntityReference();
    List<TagLabel> tags = List.of(personalDataTagLabel());

    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.prefix("glossaryWithTagsOwner"))
            .withOwners(List.of(ownerRef))
            .withTags(tags)
            .withDescription("Glossary with tags and owner");

    Glossary glossary = createEntity(create);

    Glossary fetched = client.glossaries().get(glossary.getId().toString(), "owners,tags");
    assertNotNull(fetched.getOwners());
    assertNotNull(fetched.getTags());
    assertFalse(fetched.getOwners().isEmpty());
    assertFalse(fetched.getTags().isEmpty());
  }

  @Test
  void test_deleteGlossaryWithTerms(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary createGlossary = createMinimalRequest(ns);
    Glossary glossary = createEntity(createGlossary);

    org.openmetadata.schema.api.data.CreateGlossaryTerm createTerm =
        new org.openmetadata.schema.api.data.CreateGlossaryTerm()
            .withName(ns.prefix("term1"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Test term");
    client.glossaryTerms().create(createTerm);

    assertThrows(
        Exception.class,
        () -> deleteEntity(glossary.getId().toString()),
        "Cannot delete glossary with terms without recursive flag");

    hardDeleteEntity(glossary.getId().toString());

    assertThrows(
        Exception.class,
        () -> getEntity(glossary.getId().toString()),
        "Glossary should be hard deleted");
  }

  @Test
  void test_renameGlossarySystemProvider(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.prefix("systemGlossary"))
            .withProvider(org.openmetadata.schema.type.ProviderType.SYSTEM)
            .withDescription("System glossary");

    Glossary glossary = createEntity(create);

    glossary.setName(ns.prefix("renamedSystemGlossary"));

    assertThrows(
        Exception.class,
        () -> patchEntity(glossary.getId().toString(), glossary),
        "Cannot rename system provider glossary");
  }

  /**
   * Reproduces the bug where renaming a glossary leaves child terms with stale glossary denorm
   * (glossary.name / glossary.fullyQualifiedName) and stale own fullyQualifiedName in the search
   * index. The DB rename cascades, but before the inline updateAssetIndexes call was added in
   * GlossaryRepository.updateName the ES cascade only ran via entityRelationshipReindex — which
   * has had no caller since PR #19550.
   */
  @Test
  void test_renameGlossaryPropagatesToChildTermSearchIndex(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();

    String originalName = ns.prefix("renameProp");
    Glossary glossary =
        createEntity(
            new CreateGlossary()
                .withName(originalName)
                .withDescription("Glossary used for rename-propagation IT"));

    CreateGlossaryTerm createTerm =
        new CreateGlossaryTerm()
            .withName(ns.prefix("term"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("term under renamed glossary");
    GlossaryTerm term = client.glossaryTerms().create(createTerm);

    CreateGlossaryTerm createSubTerm =
        new CreateGlossaryTerm()
            .withName(ns.prefix("subterm"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withParent(term.getFullyQualifiedName())
            .withDescription("subterm under renamed glossary");
    GlossaryTerm subTerm = client.glossaryTerms().create(createSubTerm);

    awaitTermIndexed(client, term.getId().toString());
    awaitTermIndexed(client, subTerm.getId().toString());

    String newName = ns.prefix("renamePropAfter");
    glossary.setName(newName);
    Glossary renamed = patchEntity(glossary.getId().toString(), glossary);
    assertEquals(newName, renamed.getName());
    assertEquals(newName, renamed.getFullyQualifiedName());

    String expectedTermFqn = newName + "." + term.getName();
    String expectedSubTermFqn = expectedTermFqn + "." + subTerm.getName();

    Awaitility.await("term ES doc reflects glossary rename")
        .pollInterval(Duration.ofMillis(500))
        .atMost(Duration.ofSeconds(60))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              JsonNode termDoc = searchTermSourceById(client, term.getId().toString());
              assertNotNull(termDoc, "child term doc must be present in search index");
              assertEquals(
                  expectedTermFqn,
                  termDoc.path("fullyQualifiedName").asText(""),
                  "child term fullyQualifiedName must reflect renamed glossary");
              assertEquals(
                  newName,
                  termDoc.path("glossary").path("name").asText(""),
                  "child term glossary.name denorm must reflect rename");
              assertEquals(
                  newName,
                  termDoc.path("glossary").path("fullyQualifiedName").asText(""),
                  "child term glossary.fullyQualifiedName denorm must reflect rename");

              JsonNode subDoc = searchTermSourceById(client, subTerm.getId().toString());
              assertNotNull(subDoc, "grandchild term doc must be present in search index");
              assertEquals(
                  expectedSubTermFqn,
                  subDoc.path("fullyQualifiedName").asText(""),
                  "grandchild fullyQualifiedName must reflect renamed glossary");
              assertEquals(
                  newName,
                  subDoc.path("glossary").path("name").asText(""),
                  "grandchild glossary.name denorm must reflect rename");
              assertEquals(
                  expectedTermFqn,
                  subDoc.path("parent").path("fullyQualifiedName").asText(""),
                  "grandchild parent.fullyQualifiedName must reflect renamed glossary");
            });
  }

  private static final ObjectMapper RENAME_PROP_MAPPER = new ObjectMapper();
  private static final String GLOSSARY_TERM_SEARCH_INDEX = "glossary_term_search_index";

  private JsonNode searchTermSourceById(OpenMetadataClient client, String termId) throws Exception {
    String filter = "{\"query\":{\"term\":{\"id.keyword\":\"" + termId + "\"}}}";
    String response =
        client
            .search()
            .query("*")
            .index(GLOSSARY_TERM_SEARCH_INDEX)
            .queryFilter(filter)
            .size(1)
            .deleted(false)
            .execute();
    JsonNode hits = RENAME_PROP_MAPPER.readTree(response).path("hits").path("hits");
    JsonNode result = null;
    for (JsonNode hit : hits) {
      if (termId.equals(hit.path("_source").path("id").asText(""))) {
        result = hit.path("_source");
        break;
      }
    }
    return result;
  }

  private void awaitTermIndexed(OpenMetadataClient client, String termId) {
    Awaitility.await("glossary term " + termId + " becomes searchable")
        .pollInterval(Duration.ofMillis(500))
        .atMost(Duration.ofSeconds(60))
        .ignoreExceptions()
        .untilAsserted(
            () -> assertNotNull(searchTermSourceById(client, termId), "term not yet indexed"));
  }

  @Test
  void test_listGlossariesWithFields(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    EntityReference ownerRef = testUser1().getEntityReference();

    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.prefix("listGlossaryFields"))
            .withOwners(List.of(ownerRef))
            .withDescription("Glossary for listing with fields");
    createEntity(create);

    org.openmetadata.sdk.models.ListParams params = new org.openmetadata.sdk.models.ListParams();
    params.setFields("owners,tags");
    params.setLimit(100);

    org.openmetadata.sdk.models.ListResponse<Glossary> response = listEntities(params);

    assertNotNull(response);
    assertNotNull(response.getData());
  }

  @Test
  void test_glossaryTermCount(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary createGlossary = createMinimalRequest(ns);
    Glossary glossary = createEntity(createGlossary);

    Glossary fetched = client.glossaries().get(glossary.getId().toString(), "termCount");
    assertEquals(0, fetched.getTermCount());

    org.openmetadata.schema.api.data.CreateGlossaryTerm createTerm1 =
        new org.openmetadata.schema.api.data.CreateGlossaryTerm()
            .withName(ns.prefix("termForCount1"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Test term 1");
    client.glossaryTerms().create(createTerm1);

    org.openmetadata.schema.api.data.CreateGlossaryTerm createTerm2 =
        new org.openmetadata.schema.api.data.CreateGlossaryTerm()
            .withName(ns.prefix("termForCount2"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Test term 2");
    client.glossaryTerms().create(createTerm2);

    fetched = client.glossaries().get(glossary.getId().toString(), "termCount");
    assertTrue(fetched.getTermCount() >= 2);
  }

  @Test
  void test_glossaryUsageCount(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary createGlossary = createMinimalRequest(ns);
    Glossary glossary = createEntity(createGlossary);

    Glossary fetched = client.glossaries().get(glossary.getId().toString(), "usageCount");
    assertNotNull(fetched);
  }

  @Test
  void test_updateGlossaryTags(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create = createMinimalRequest(ns);
    Glossary glossary = createEntity(create);

    Glossary fetched = client.glossaries().get(glossary.getId().toString(), "tags");

    List<TagLabel> tags = List.of(personalDataTagLabel());
    fetched.setTags(tags);

    Glossary updated = patchEntity(fetched.getId().toString(), fetched);

    Glossary verify = client.glossaries().get(updated.getId().toString(), "tags");
    assertNotNull(verify.getTags());
    assertFalse(verify.getTags().isEmpty());
  }

  @Test
  void test_glossaryPagination(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    for (int i = 0; i < 5; i++) {
      CreateGlossary create =
          new CreateGlossary()
              .withName(ns.prefix("paginationGlossary" + i))
              .withDescription("Glossary for pagination test " + i);
      createEntity(create);
    }

    org.openmetadata.sdk.models.ListParams params = new org.openmetadata.sdk.models.ListParams();
    params.setLimit(2);

    org.openmetadata.sdk.models.ListResponse<Glossary> firstPage = listEntities(params);
    assertNotNull(firstPage);
    assertEquals(2, firstPage.getData().size());

    if (firstPage.getPaging() != null && firstPage.getPaging().getAfter() != null) {
      params.setAfter(firstPage.getPaging().getAfter());
      org.openmetadata.sdk.models.ListResponse<Glossary> secondPage = listEntities(params);
      assertNotNull(secondPage);
    }
  }

  @Test
  void test_glossaryFieldValidation(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create =
        new CreateGlossary().withName(ns.prefix("validationGlossary")).withDescription("");

    Glossary glossary = createEntity(create);
    assertNotNull(glossary);
    assertEquals(ns.prefix("validationGlossary"), glossary.getName());
  }

  @Test
  void test_glossaryWithEmptyReviewers(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.prefix("emptyReviewersGlossary"))
            .withReviewers(List.of())
            .withDescription("Glossary with empty reviewers list");

    Glossary glossary = createEntity(create);
    assertNotNull(glossary);

    Glossary fetched = client.glossaries().get(glossary.getId().toString(), "reviewers");
    if (fetched.getReviewers() != null) {
      assertTrue(fetched.getReviewers().isEmpty());
    }
  }

  @Test
  void test_updateGlossaryOwner(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create = createMinimalRequest(ns);
    Glossary glossary = createEntity(create);

    Glossary fetched = client.glossaries().get(glossary.getId().toString(), "owners");

    EntityReference ownerRef = testUser1().getEntityReference();
    fetched.setOwners(List.of(ownerRef));

    Glossary updated = patchEntity(fetched.getId().toString(), fetched);

    Glossary verify = client.glossaries().get(updated.getId().toString(), "owners");
    assertNotNull(verify.getOwners());
    assertEquals(1, verify.getOwners().size());
    assertEquals(ownerRef.getId(), verify.getOwners().get(0).getId());

    EntityReference newOwner = testUser2().getEntityReference();
    verify.setOwners(List.of(newOwner));
    updated = patchEntity(verify.getId().toString(), verify);

    verify = client.glossaries().get(updated.getId().toString(), "owners");
    assertEquals(1, verify.getOwners().size());
    assertEquals(newOwner.getId(), verify.getOwners().get(0).getId());
  }

  @Test
  void test_glossaryVersionIncrement(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create = createMinimalRequest(ns);
    Glossary glossary = createEntity(create);
    assertEquals(0.1, glossary.getVersion(), 0.001);

    Glossary fetched = client.glossaries().get(glossary.getId().toString());
    fetched.setDescription("Updated description for version test");
    Glossary updated = patchEntity(fetched.getId().toString(), fetched);
    assertEquals(0.2, updated.getVersion(), 0.001);

    // displayName update may or may not increment version depending on implementation
    fetched = client.glossaries().get(updated.getId().toString());
    fetched.setDisplayName("Updated Display Name");
    updated = patchEntity(fetched.getId().toString(), fetched);
    assertTrue(
        updated.getVersion() >= 0.2, "Version should be at least 0.2 after displayName update");
  }

  @Test
  void test_getGlossaryVersions(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create = createMinimalRequest(ns);
    Glossary glossary = createEntity(create);

    Glossary fetched = client.glossaries().get(glossary.getId().toString());
    fetched.setDescription("Version 2 update");
    patchEntity(fetched.getId().toString(), fetched);

    fetched = client.glossaries().get(glossary.getId().toString());
    fetched.setDescription("Version 3 update");
    patchEntity(fetched.getId().toString(), fetched);

    var versionHistory = client.glossaries().getVersionList(glossary.getId());
    assertNotNull(versionHistory);
    assertNotNull(versionHistory.getVersions());
    // Version history should have at least 2 versions (creation + 1 update)
    assertTrue(
        versionHistory.getVersions().size() >= 2, "Should have at least 2 versions in history");
  }

  @Test
  void test_getGlossarySpecificVersion(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create = createMinimalRequest(ns);
    Glossary glossary = createEntity(create);
    String originalDescription = glossary.getDescription();

    Glossary fetched = client.glossaries().get(glossary.getId().toString());
    fetched.setDescription("Updated to version 2");
    Glossary v2 = patchEntity(fetched.getId().toString(), fetched);

    Glossary version1 = client.glossaries().getVersion(glossary.getId().toString(), 0.1);
    assertEquals(0.1, version1.getVersion(), 0.001);
    assertEquals(originalDescription, version1.getDescription());

    Glossary version2 = client.glossaries().getVersion(glossary.getId().toString(), 0.2);
    assertEquals(0.2, version2.getVersion(), 0.001);
    assertEquals("Updated to version 2", version2.getDescription());
  }

  @Test
  void test_glossaryDisplayNameUpdate(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.prefix("displayNameGlossary"))
            .withDisplayName("Original Display Name")
            .withDescription("Test display name");

    Glossary glossary = createEntity(create);
    assertEquals("Original Display Name", glossary.getDisplayName());

    glossary.setDisplayName("Updated Display Name");
    Glossary updated = patchEntity(glossary.getId().toString(), glossary);
    assertEquals("Updated Display Name", updated.getDisplayName());
  }

  @Test
  void test_glossaryWithAllFields(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    EntityReference ownerRef = testUser1().getEntityReference();
    EntityReference reviewerRef = testUser2().getEntityReference();
    List<TagLabel> tags = List.of(personalDataTagLabel());

    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.prefix("allFieldsGlossary"))
            .withDisplayName("All Fields Glossary")
            .withDescription("Glossary with all possible fields")
            .withOwners(List.of(ownerRef))
            .withReviewers(List.of(reviewerRef))
            .withTags(tags)
            .withMutuallyExclusive(true);

    Glossary glossary = createEntity(create);

    Glossary fetched =
        client.glossaries().get(glossary.getId().toString(), "owners,reviewers,tags");
    assertEquals("All Fields Glossary", fetched.getDisplayName());
    assertTrue(fetched.getMutuallyExclusive());
    assertNotNull(fetched.getOwners());
    assertNotNull(fetched.getReviewers());
    assertNotNull(fetched.getTags());
  }

  // ===================================================================
  // CSV IMPORT VERSIONING TESTS
  // ===================================================================

  /**
   * Test: Bulk CSV import of glossary terms increments the glossary version
   * and creates proper version history with bulk import change description.
   *
   * This test validates the implementation that adds versioning support
   * for bulk import operations for both sync and async endpoints.
   */
  @Test
  void test_bulkImportGlossaryTermsIncrementsVersion(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Step 1: Create a glossary with initial version 0.1
    CreateGlossary createGlossary = createMinimalRequest(ns);
    Glossary glossary = createEntity(createGlossary);
    assertEquals(0.1, glossary.getVersion(), 0.001, "Initial version should be 0.1");

    // Step 2: Prepare CSV content with multiple glossary terms
    String csvContent = buildGlossaryTermsCsv(glossary.getFullyQualifiedName(), ns);

    // Step 3: Import CSV using SYNC method (now also creates version history!)
    CsvImportResult importResult = null;
    try {
      String result =
          client.glossaries().importCsv(glossary.getFullyQualifiedName(), csvContent, false);
      assertNotNull(result, "Import should return result");

      importResult = JsonUtils.readValue(result, CsvImportResult.class);
      assertNotNull(importResult, "Should parse CsvImportResult from response");
      assertEquals(ApiStatus.SUCCESS, importResult.getStatus(), "Import should succeed");
      assertEquals(3, importResult.getNumberOfRowsProcessed(), "Should process 3 data rows");
      assertEquals(3, importResult.getNumberOfRowsPassed(), "All 3 data rows should pass");
      assertEquals(0, importResult.getNumberOfRowsFailed(), "No rows should fail");
      assertFalse(importResult.getDryRun(), "Should not be a dry run");
    } catch (Exception e) {
      fail("CSV import failed: " + e.getMessage());
    }

    // Step 4: Verify version incremented to 0.2
    Glossary updatedGlossary = client.glossaries().get(glossary.getId().toString());
    assertEquals(
        0.2,
        updatedGlossary.getVersion(),
        0.001,
        "Glossary version should increment to 0.2 after bulk import");

    // Step 5: Retrieve version history
    EntityHistory versionHistory = client.glossaries().getVersionList(glossary.getId());
    assertNotNull(versionHistory, "Version history should exist");
    assertNotNull(versionHistory.getVersions(), "Version list should exist");
    assertTrue(
        versionHistory.getVersions().size() >= 2, "Should have at least 2 versions (0.1 and 0.2)");

    // Step 6: Get version 0.2 and verify it has change description
    Glossary version0_2 = client.glossaries().getVersion(glossary.getId().toString(), 0.2);
    assertNotNull(version0_2, "Version 0.2 should exist");
    assertNotNull(version0_2.getChangeDescription(), "Version 0.2 should have change description");

    // Step 7: Verify change description contains 'bulkImport' field change
    boolean hasBulkImportChange =
        version0_2.getChangeDescription().getFieldsUpdated().stream()
            .anyMatch(fc -> "bulkImport".equals(fc.getName()));
    assertTrue(hasBulkImportChange, "Change description should contain 'bulkImport' field change");

    // Step 8: Verify bulkImport field has statistics
    FieldChange bulkImportField =
        version0_2.getChangeDescription().getFieldsUpdated().stream()
            .filter(fc -> "bulkImport".equals(fc.getName()))
            .findFirst()
            .orElse(null);
    assertNotNull(bulkImportField, "bulkImport field change should exist");
    assertNotNull(
        bulkImportField.getNewValue(),
        "bulkImport field should contain import statistics (CsvImportResult)");

    // Step 9: Verify glossary terms were actually created
    try {
      List<org.openmetadata.schema.entity.data.GlossaryTerm> terms =
          client
              .glossaryTerms()
              .list(
                  new org.openmetadata.sdk.models.ListParams()
                      .addFilter("glossary", glossary.getId().toString())
                      .setLimit(100))
              .getData();

      assertNotNull(terms, "Glossary terms should be returned");
      assertEquals(3, terms.size(), "Should have imported 3 glossary terms");
    } catch (Exception e) {
      fail("Failed to verify imported glossary terms: " + e.getMessage());
    }
  }

  /**
   * Helper method to create CSV content for glossary terms import.
   * Returns CSV with header and 3 glossary terms with all required columns.
   *
   * CSV Format (15 columns):
   * parent,name*,displayName,description,synonyms,relatedTerms,references,tags,
   * reviewers,owner,glossaryStatus,color,iconURL,domains,extension
   *
   * Note: parent column is for PARENT GLOSSARY TERM, not glossary.
   * For top-level terms, leave parent EMPTY.
   *
   * @param glossaryFqn Fully qualified name of the parent glossary (not used in CSV)
   * @param ns Test namespace for unique naming
   * @return CSV string ready for import
   */
  private String buildGlossaryTermsCsv(String glossaryFqn, TestNamespace ns) {
    StringBuilder csv = new StringBuilder();
    // CSV header with all 15 columns as expected by GlossaryCsv.addRecord()
    // Note: 'owner' (singular) NOT 'owners', and 'glossaryStatus' NOT 'status'
    csv.append(GLOSSARY_TERM_CSV_HEADER);

    // Add 3 top-level glossary terms with EMPTY parent column
    // Columns: parent, name, displayName, description, synonyms, relatedTerms, references,
    //          tags, reviewers, owner, glossaryStatus, color, iconURL, domains, extension
    csv.append(
        String.format(
            ",\"%s\",\"Term 1\",\"First test term for bulk import\",,,,,,,,,,,\n",
            ns.prefix("bulkTerm1")));
    csv.append(
        String.format(
            ",\"%s\",\"Term 2\",\"Second test term for bulk import\",,,,,,,,,,,\n",
            ns.prefix("bulkTerm2")));
    csv.append(
        String.format(
            ",\"%s\",\"Term 3\",\"Third test term for bulk import\",,,,,,,,,,,\n",
            ns.prefix("bulkTerm3")));

    return csv.toString();
  }

  // ===================================================================
  // VERSION HISTORY SUPPORT
  // ===================================================================

  @Override
  protected EntityHistory getVersionHistory(UUID id) {
    return SdkClients.adminClient().glossaries().getVersionList(id);
  }

  @Override
  protected Glossary getVersion(UUID id, Double version) {
    return SdkClients.adminClient().glossaries().getVersion(id.toString(), version);
  }

  @Override
  protected org.openmetadata.sdk.services.EntityServiceBase<Glossary> getEntityService() {
    return SdkClients.adminClient().glossaries();
  }

  @Override
  protected String getImportExportContainerName(TestNamespace ns) {
    if (lastCreatedGlossary == null) {
      CreateGlossary request = createMinimalRequest(ns);
      request.setName(ns.prefix("export_glossary"));
      lastCreatedGlossary = createEntity(request);
    }
    return lastCreatedGlossary.getFullyQualifiedName();
  }

  // ===================================================================
  // RENAME CONSOLIDATION TESTS
  // These tests verify that child entities (glossary terms) are preserved
  // when a glossary is renamed and then other fields are updated within
  // the same session (which triggers change consolidation).
  // ===================================================================

  /**
   * Test that glossary terms are preserved when a glossary is renamed and then the description is
   * updated. This tests the consolidation logic to ensure it doesn't revert to a previous version
   * with the old FQN.
   */
  @Test
  void test_renameAndUpdateDescriptionPreservesTerms(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a glossary with terms
    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.prefix("glossary_rename_consolidate"))
            .withDescription("Initial description");
    Glossary glossary = createEntity(create);

    // Add a glossary term
    org.openmetadata.schema.api.data.CreateGlossaryTerm createTerm =
        new org.openmetadata.schema.api.data.CreateGlossaryTerm()
            .withName(ns.prefix("term_for_rename"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Test term");
    org.openmetadata.schema.entity.data.GlossaryTerm term =
        client.glossaryTerms().create(createTerm);

    // Verify term count before rename
    Glossary beforeRename = client.glossaries().get(glossary.getId().toString(), "termCount");
    assertTrue(beforeRename.getTermCount() >= 1, "Should have at least 1 term before rename");

    // Rename the glossary
    String newName = "renamed-" + glossary.getName();
    glossary.setName(newName);
    Glossary renamed = patchEntity(glossary.getId().toString(), glossary);
    assertEquals(newName, renamed.getName());

    // Verify terms after rename
    Glossary afterRename = client.glossaries().get(renamed.getId().toString(), "termCount");
    assertTrue(afterRename.getTermCount() >= 1, "Should have at least 1 term after rename");

    // Update description (triggers consolidation logic)
    renamed.setDescription("Updated description after rename");
    Glossary afterDescUpdate = patchEntity(renamed.getId().toString(), renamed);
    assertEquals("Updated description after rename", afterDescUpdate.getDescription());

    // Verify terms are preserved after consolidation
    Glossary afterConsolidation =
        client.glossaries().get(afterDescUpdate.getId().toString(), "termCount");
    assertTrue(
        afterConsolidation.getTermCount() >= 1,
        "CRITICAL: Terms should be preserved after rename + description update consolidation");

    // Verify the term's glossary reference has the updated FQN
    org.openmetadata.schema.entity.data.GlossaryTerm updatedTerm =
        client.glossaryTerms().get(term.getId().toString(), "glossary");
    assertEquals(
        afterDescUpdate.getFullyQualifiedName(),
        updatedTerm.getGlossary().getFullyQualifiedName(),
        "Term's glossary reference should have updated FQN after consolidation");
  }

  /**
   * Test multiple renames followed by updates within the same session. This is a more complex
   * scenario that tests the robustness of the consolidation fix.
   */
  @Test
  void test_multipleRenamesWithUpdatesPreservesTerms(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    CreateGlossary create =
        new CreateGlossary()
            .withName(ns.prefix("glossary_multi_rename"))
            .withDescription("Initial description");
    Glossary glossary = createEntity(create);

    // Add a glossary term
    org.openmetadata.schema.api.data.CreateGlossaryTerm createTerm =
        new org.openmetadata.schema.api.data.CreateGlossaryTerm()
            .withName(ns.prefix("term_multi_rename"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Test term");
    org.openmetadata.schema.entity.data.GlossaryTerm term =
        client.glossaryTerms().create(createTerm);

    Glossary fetched = client.glossaries().get(glossary.getId().toString(), "termCount");
    assertTrue(fetched.getTermCount() >= 1);

    String[] names = {"renamed-first", "renamed-second", "renamed-third"};

    for (int i = 0; i < names.length; i++) {
      String newName = names[i] + "-" + UUID.randomUUID().toString().substring(0, 8);

      glossary.setName(newName);
      glossary = patchEntity(glossary.getId().toString(), glossary);
      assertEquals(newName, glossary.getName());

      fetched = client.glossaries().get(glossary.getId().toString(), "termCount");
      assertTrue(fetched.getTermCount() >= 1, "Terms should be preserved after rename " + (i + 1));

      glossary.setDescription("Description after rename " + (i + 1));
      glossary = patchEntity(glossary.getId().toString(), glossary);

      fetched = client.glossaries().get(glossary.getId().toString(), "termCount");
      assertTrue(
          fetched.getTermCount() >= 1,
          "Terms should be preserved after rename + update iteration " + (i + 1));
    }

    // Verify the term's glossary reference has the final updated FQN
    org.openmetadata.schema.entity.data.GlossaryTerm updatedTerm =
        client.glossaryTerms().get(term.getId().toString(), "glossary");
    assertEquals(
        glossary.getFullyQualifiedName(),
        updatedTerm.getGlossary().getFullyQualifiedName(),
        "Term's glossary reference should have final updated FQN");
  }

  /**
   * Test that importing a glossary with unapproved (IN_REVIEW) glossary terms as related terms
   * fails with appropriate error message.
   */
  @Test
  void test_importCsv_cannotEditTermInAnotherGlossary(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String userName = ns.shortPrefix("glossaryCsvOwner");
    org.openmetadata.schema.entity.teams.User owner =
        admin
            .users()
            .create(
                new org.openmetadata.schema.api.teams.CreateUser()
                    .withName(userName)
                    .withEmail(userName + "@test.openmetadata.org"));
    Glossary ownedGlossary =
        admin
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("ownedGlossary"))
                    .withDescription("Owned glossary")
                    .withOwners(List.of(owner.getEntityReference())));
    Glossary otherGlossary =
        admin
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("otherGlossary"))
                    .withDescription("Other glossary"));
    GlossaryTerm parent =
        admin
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName(ns.prefix("parent"))
                    .withGlossary(otherGlossary.getFullyQualifiedName())
                    .withDescription("Parent term"));
    GlossaryTerm term =
        admin
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName(ns.prefix("term"))
                    .withGlossary(otherGlossary.getFullyQualifiedName())
                    .withParent(parent.getFullyQualifiedName())
                    .withDescription("Original term description"));

    String csv =
        GLOSSARY_TERM_CSV_HEADER
            + String.format(
                "\"%s\",%s,%s,Rewritten by another glossary import,,,,,,,,,,,",
                parent.getFullyQualifiedName(), term.getName(), term.getName());
    OpenMetadataClient ownerClient =
        SdkClients.createClient(owner.getName(), owner.getEmail(), new String[] {});
    String result = ownerClient.glossaries().importCsv(ownedGlossary.getName(), csv, false);

    assertTrue(result.contains("failure"), result);
    assertEquals(
        "Original term description",
        admin.glossaryTerms().get(term.getId().toString()).getDescription());
  }

  @Test
  void test_importCsv_glossaryOwnerCreatesNestedTerms(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String userName = ns.shortPrefix("glossaryNestOwner");
    org.openmetadata.schema.entity.teams.User owner =
        admin
            .users()
            .create(
                new org.openmetadata.schema.api.teams.CreateUser()
                    .withName(userName)
                    .withEmail(userName + "@test.openmetadata.org"));
    Glossary glossary =
        admin
            .glossaries()
            .create(
                new CreateGlossary()
                    .withName(ns.prefix("nestGlossary"))
                    .withDescription("Owned glossary")
                    .withOwners(List.of(owner.getEntityReference())));
    String parentName = ns.prefix("parentTerm");
    String csv =
        GLOSSARY_TERM_CSV_HEADER
            + String.format(",%s,%s,Parent term,,,,,,,,,,,%n", parentName, parentName)
            + String.format(
                "\"%s.%s\",childTerm,childTerm,Child term,,,,,,,,,,,",
                glossary.getFullyQualifiedName(), parentName);
    OpenMetadataClient ownerClient =
        SdkClients.createClient(owner.getName(), owner.getEmail(), new String[] {});

    for (boolean dryRun : List.of(true, false)) {
      String result = ownerClient.glossaries().importCsv(glossary.getName(), csv, dryRun);
      assertFalse(result.contains("failure"), result);
    }
    assertNotNull(
        admin
            .glossaryTerms()
            .getByName(glossary.getFullyQualifiedName() + "." + parentName + ".childTerm"));
  }

  @Test
  void test_importCsv_withUnapprovedRelatedTerm_fails(TestNamespace ns)
      throws InterruptedException, com.fasterxml.jackson.core.JsonProcessingException {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a glossary
    CreateGlossary createGlossary = createMinimalRequest(ns);
    Glossary glossary = createEntity(createGlossary);

    // Create a glossary term with a reviewer
    EntityReference reviewerRef = testUser1().getEntityReference();
    org.openmetadata.schema.api.data.CreateGlossaryTerm createInReviewTerm =
        new org.openmetadata.schema.api.data.CreateGlossaryTerm()
            .withName(ns.prefix("inReviewTerm"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term in review status")
            .withReviewers(List.of(reviewerRef));
    org.openmetadata.schema.entity.data.GlossaryTerm inReviewTerm =
        client.glossaryTerms().create(createInReviewTerm);

    // The approval workflow puts a new term with reviewers in review and owns its stage, so move
    // the term there the way the workflow does
    GovernanceWorkflowActions.moveToStage(
        Entity.GLOSSARY_TERM,
        inReviewTerm.getId(),
        org.openmetadata.schema.type.EntityStatus.IN_REVIEW);

    // Create a CSV trying to import a new term with the IN_REVIEW term as a related term
    String csv =
        GLOSSARY_TERM_CSV_HEADER
            + ","
            + ns.prefix("newTerm")
            + ",New Term,Test Term,,\""
            + inReviewTerm.getFullyQualifiedName()
            + "\",,,,,,,,,";
    log.info("TEST: Attempting CSV import for glossary: {}", glossary.getName());
    String resultCsv = client.glossaries().importCsv(glossary.getName(), csv, false);

    // Verify import failed with appropriate error message
    assertNotNull(resultCsv);
    // The result should indicate failure
    boolean hasStatusMessage = resultCsv.contains("must have APPROVED status");
    boolean hasInReview = resultCsv.contains("IN_REVIEW") || resultCsv.contains("Reviewed");
    boolean hasFailure = resultCsv.contains("failure");

    assertTrue(
        hasFailure,
        "Import should fail when trying to link an unapproved glossary term. Result: " + resultCsv);
    assertTrue(
        hasStatusMessage || hasInReview || resultCsv.contains(inReviewTerm.getFullyQualifiedName()),
        "Error message should mention the unapproved term and status requirement. Result: "
            + resultCsv);
  }

  /**
   * Test that importing a glossary with APPROVED glossary terms as related terms succeeds.
   */
  @Test
  void test_importCsv_withApprovedRelatedTerm_succeeds(TestNamespace ns)
      throws com.fasterxml.jackson.core.JsonProcessingException {
    OpenMetadataClient client = SdkClients.adminClient();

    // Create a glossary
    CreateGlossary createGlossary = createMinimalRequest(ns);
    Glossary glossary = createEntity(createGlossary);

    // Create an APPROVED glossary term
    org.openmetadata.schema.api.data.CreateGlossaryTerm createApprovedTerm =
        new org.openmetadata.schema.api.data.CreateGlossaryTerm()
            .withName(ns.prefix("approvedTerm"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term with approved status");
    org.openmetadata.schema.entity.data.GlossaryTerm approvedTerm =
        client.glossaryTerms().create(createApprovedTerm);

    // Verify the term is APPROVED
    org.openmetadata.schema.entity.data.GlossaryTerm fetchedTerm =
        client.glossaryTerms().get(approvedTerm.getId().toString());
    assertEquals(org.openmetadata.schema.type.EntityStatus.APPROVED, fetchedTerm.getEntityStatus());

    // Create a CSV importing a new term with the APPROVED term as a related term
    String csv =
        GLOSSARY_TERM_CSV_HEADER
            + ","
            + ns.prefix("newTermWithApproved")
            + ",New Term With Approved,Test Term,,\""
            + approvedTerm.getFullyQualifiedName()
            + "\",,,,,,,,,";

    String resultCsv = client.glossaries().importCsv(glossary.getName(), csv, false);

    // Verify import succeeded
    assertNotNull(resultCsv);
    // Check the result doesn't contain failure
    boolean hasFailure = resultCsv.contains("failure");
    assertFalse(
        hasFailure,
        "Import should succeed when linking an APPROVED glossary term. Result: " + resultCsv);

    // If there were no failures, verify the term was created with the related term
    if (!hasFailure && resultCsv.contains("success")) {
      // Verify the term was created with the related term
      org.openmetadata.schema.entity.data.GlossaryTerm createdTerm =
          client
              .glossaryTerms()
              .getByName(
                  glossary.getFullyQualifiedName() + "." + ns.prefix("newTermWithApproved"),
                  "relatedTerms");

      assertNotNull(createdTerm.getRelatedTerms());
      assertEquals(1, createdTerm.getRelatedTerms().size());
      assertEquals(
          approvedTerm.getFullyQualifiedName(),
          createdTerm.getRelatedTerms().getFirst().getTerm().getFullyQualifiedName());
    }
  }

  /**
   * Regression test for issue #29510: glossaryStatus column must be parsed case-insensitively.
   * Users supplying valid status values in any casing (draft, APPROVED, drAFT, deprecated, etc.)
   * should produce a successful import with the canonical {@link EntityStatus} stored on the term.
   * Invalid values must still surface as a clear validation error.
   */
  @Test
  void test_importCsv_glossaryStatusIsCaseInsensitive(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Glossary glossary = createEntity(createMinimalRequest(ns));
    String header =
        client.glossaries().exportCsv(glossary.getName()).lines().findFirst().orElse("");
    assertTrue(header.contains("glossaryStatus"), "Exported header must include glossaryStatus");

    List<StatusCase> cases =
        List.of(
            new StatusCase(ns.prefix("statusDraft"), "Lower Draft", "draft (lower)", "draft"),
            new StatusCase(
                ns.prefix("statusApproved"), "Upper Approved", "approved (upper)", "APPROVED"),
            new StatusCase(
                ns.prefix("statusDeprecated"),
                "Lower Deprecated",
                "deprecated (lower)",
                "deprecated"),
            new StatusCase(ns.prefix("statusMixed"), "Mixed Draft", "drAFT (mixed)", "drAFT"));

    StringBuilder csvBuilder = new StringBuilder(header).append('\n');
    for (StatusCase c : cases) {
      csvBuilder.append(
          buildStatusRow(header, c.termName(), c.displayName(), c.description(), c.csvCasing()));
    }

    String resultJson =
        client.glossaries().importCsv(glossary.getName(), csvBuilder.toString(), false);
    CsvImportResult importResult = JsonUtils.readValue(resultJson, CsvImportResult.class);
    assertEquals(
        ApiStatus.SUCCESS,
        importResult.getStatus(),
        "Case-insensitive glossaryStatus import should succeed. Result: " + resultJson);
    assertEquals(cases.size(), importResult.getNumberOfRowsPassed());
    assertEquals(0, importResult.getNumberOfRowsFailed());

    String resultsCsv = importResult.getImportResultsCsv();
    assertNotNull(resultsCsv, "Per-row import results should be present. Result: " + resultJson);
    for (StatusCase c : cases) {
      boolean rowSucceeded =
          resultsCsv
              .lines()
              .anyMatch(
                  line ->
                      line.startsWith("success")
                          && line.contains(c.termName())
                          && line.contains("," + c.csvCasing() + ","));
      assertTrue(
          rowSucceeded,
          "Row for '"
              + c.termName()
              + "' with casing '"
              + c.csvCasing()
              + "' should be reported as success. importResultsCsv="
              + resultsCsv);
    }

    for (StatusCase c : cases) {
      GlossaryTerm term =
          client.glossaryTerms().getByName(glossary.getFullyQualifiedName() + "." + c.termName());
      assertNotNull(
          term.getEntityStatus(),
          "Imported term '" + c.termName() + "' must have an entityStatus assigned");
    }
  }

  private record StatusCase(
      String termName, String displayName, String description, String csvCasing) {}

  /**
   * A glossary CSV import reports each invalid row (a term that is its own parent, a parent that
   * does not exist, a missing name) as failed and still imports the valid rows, nested ones
   * included.
   */
  @Test
  void importCsv_failsOnlyTheInvalidRows(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = createEntity(createMinimalRequest(ns));
    String g = glossary.getName();
    // An existing term re-imported as its own parent is a hierarchy error.
    client
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName("self")
                .withGlossary(glossary.getFullyQualifiedName())
                .withDescription("Already imported"));
    String header = client.glossaries().exportCsv(g).lines().findFirst().orElse("");
    String csv =
        header
            + "\n"
            + csvRow(header, Map.of("parent", g + ".self", "name", "self"))
            + csvRow(header, Map.of("name", "validParent"))
            + csvRow(header, Map.of("parent", g + ".validParent", "name", "validChild"))
            + csvRow(header, Map.of("parent", g + ".noSuchParent", "name", "orphan"))
            + csvRow(header, Map.of("description", "<p>no name</p>"));

    CsvImportResult result =
        JsonUtils.readValue(client.glossaries().importCsv(g, csv, false), CsvImportResult.class);

    assertEquals(3, result.getNumberOfRowsFailed(), result.getImportResultsCsv());
    assertEquals(ApiStatus.PARTIAL_SUCCESS, result.getStatus(), "Some rows import, some fail");
    assertTrue(
        result
            .getImportResultsCsv()
            .contains("Invalid hierarchy: Term '" + g + ".self' cannot be its own parent"),
        result.getImportResultsCsv());
    assertNotNull(client.glossaryTerms().getByName(g + ".validParent"));
    assertNotNull(client.glossaryTerms().getByName(g + ".validParent.validChild"));
  }

  /** A name reused under another parent fails that row, in a dry run as in a real import. */
  @ParameterizedTest
  @CsvSource({"true, false", "false, true"})
  void importCsv_rejectsSameNameUnderAnotherParent(
      final boolean dryRun, final boolean firstRateStored, final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final String glossaryName = createEntity(createMinimalRequest(ns)).getName();
    final String header =
        client.glossaries().exportCsv(glossaryName).lines().findFirst().orElse("");
    final String csv =
        header
            + "\n"
            + csvRow(header, Map.of("name", "Rate"))
            + csvRow(header, Map.of("name", "Loan"))
            + csvRow(header, Map.of("parent", glossaryName + ".Loan", "name", "Rate"));

    final CsvImportResult result =
        JsonUtils.readValue(
            client.glossaries().importCsv(glossaryName, csv, dryRun), CsvImportResult.class);

    assertEquals(1, result.getNumberOfRowsFailed(), result.getImportResultsCsv());
    assertTrue(
        result
            .getImportResultsCsv()
            .contains(CatalogExceptionMessage.duplicateGlossaryTerm("Rate", glossaryName)),
        result.getImportResultsCsv());
    assertEquals(firstRateStored, termExists(glossaryName + ".Rate"));
    assertFalse(termExists(glossaryName + ".Loan.Rate"));
  }

  /** A new term is refused a stored term's name even when its row comes before the stored one. */
  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void importCsv_rejectsNewTermNamedLikeALaterStoredTerm(
      final boolean dryRun, final TestNamespace ns) {
    final OpenMetadataClient client = SdkClients.adminClient();
    final String glossaryName = createEntity(createMinimalRequest(ns)).getName();
    final GlossaryTerm loan =
        client
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName("Loan")
                    .withGlossary(glossaryName)
                    .withDescription("Loan"));
    client
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName("Rate")
                .withGlossary(glossaryName)
                .withParent(loan.getFullyQualifiedName())
                .withDescription("Rate"));
    final String header =
        client.glossaries().exportCsv(glossaryName).lines().findFirst().orElse("");
    final String csv =
        header
            + "\n"
            + csvRow(header, Map.of("name", "Rate", "description", "Rate"))
            + csvRow(header, Map.of("name", "Loan", "description", "Loan"))
            + csvRow(
                header,
                Map.of("parent", glossaryName + ".Loan", "name", "Rate", "description", "Rate"));

    final CsvImportResult result =
        JsonUtils.readValue(
            client.glossaries().importCsv(glossaryName, csv, dryRun), CsvImportResult.class);

    assertEquals(1, result.getNumberOfRowsFailed(), result.getImportResultsCsv());
    assertNotNull(client.glossaryTerms().getByName(glossaryName + ".Loan.Rate"));
    assertFalse(termExists(glossaryName + ".Rate"));
  }

  private static boolean termExists(final String fqn) {
    try {
      return SdkClients.adminClient().glossaryTerms().getByName(fqn) != null;
    } catch (final OpenMetadataException e) {
      assertEquals(404, e.getStatusCode(), e.getMessage());
      return false;
    }
  }

  /** A glossary's CSV export lists every term, each nested one with its parent's FQN. */
  @Test
  void exportCsv_listsEveryTermWithItsParent(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary glossary = createEntity(createMinimalRequest(ns));
    String g = glossary.getFullyQualifiedName();
    for (int i = 0; i < 20; i++) {
      client
          .glossaryTerms()
          .create(
              new CreateGlossaryTerm()
                  .withName("ExportTerm" + i)
                  .withGlossary(g)
                  .withDescription("Term " + i));
    }
    GlossaryTerm parent =
        client
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName("HierarchyParent")
                    .withGlossary(g)
                    .withDescription("Parent"));
    GlossaryTerm child =
        client
            .glossaryTerms()
            .create(
                new CreateGlossaryTerm()
                    .withName("HierarchyChild")
                    .withGlossary(g)
                    .withParent(parent.getFullyQualifiedName())
                    .withDescription("Child"));
    client
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName("HierarchyGrandchild")
                .withGlossary(g)
                .withParent(child.getFullyQualifiedName())
                .withDescription("Grandchild"));

    List<String> rows = client.glossaries().exportCsv(glossary.getName()).lines().toList();

    for (int i = 0; i < 20; i++) {
      String name = "ExportTerm" + i;
      assertTrue(rows.stream().anyMatch(r -> r.contains("," + name + ",")), name);
    }
    assertTrue(
        rows.stream()
            .anyMatch(r -> r.startsWith(parent.getFullyQualifiedName() + ",HierarchyChild,")),
        String.join("\n", rows));
    assertTrue(
        rows.stream()
            .anyMatch(r -> r.startsWith(child.getFullyQualifiedName() + ",HierarchyGrandchild,")),
        String.join("\n", rows));
  }

  /** One CSV row for `header`, with `values` by column name (a trailing `*` is ignored). */
  private static String csvRow(String header, Map<String, String> values) {
    String[] columns = header.split(",");
    String[] row = new String[columns.length];
    for (int i = 0; i < columns.length; i++) {
      String value = values.get(columns[i].trim().replace("*", ""));
      row[i] = value == null ? "" : "\"" + value + "\"";
    }
    return String.join(",", row) + "\n";
  }

  /**
   * Values holding commas and double quotes survive import, export and re-import: the export
   * doubles each quote inside a quoted field, and importing that export into another glossary
   * recreates the same terms.
   */
  @Test
  void importExportCsv_roundTripsQuotesAndCommas(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();
    Glossary source = createEntity(createMinimalRequest(ns));
    Glossary target = createEntity(createRequest(ns.prefix("quotesTarget"), ns));
    String header = client.glossaries().exportCsv(source.getName()).lines().findFirst().orElse("");
    String csv =
        header
            + "\n"
            + csvRow(
                header,
                Map.of(
                    "name", "TermWithComma,AndQuote",
                    "displayName", "Display name with \"\"quoted\"\" text, and comma",
                    "description", "<p>Description with \"\"quotes\"\" and, commas</p>",
                    "glossaryStatus", "Approved"))
            + csvRow(
                header,
                Map.of(
                    "name", "Term1",
                    "description", "<p>Most recent \"\"login\"\" of this user, for PINs.</p>",
                    "glossaryStatus", "Approved"));

    assertImportedRows(client.glossaries().importCsv(source.getName(), csv, false), 2);
    String exported = client.glossaries().exportCsv(source.getName());
    assertTrue(exported.contains("\"TermWithComma,AndQuote\""), exported);
    assertTrue(exported.contains("\"\"quoted\"\""), exported);
    assertTrue(exported.contains("\"\"login\"\""), exported);

    assertImportedRows(client.glossaries().importCsv(target.getName(), exported, false), 2);
    GlossaryTerm reimported =
        client
            .glossaryTerms()
            .getByName(FullyQualifiedName.add(target.getName(), "TermWithComma,AndQuote"));
    assertEquals("Display name with \"quoted\" text, and comma", reimported.getDisplayName());
    assertEquals("<p>Description with \"quotes\" and, commas</p>", reimported.getDescription());
  }

  private static void assertImportedRows(String resultJson, int rows) {
    CsvImportResult result = JsonUtils.readValue(resultJson, CsvImportResult.class);
    assertEquals(ApiStatus.SUCCESS, result.getStatus(), result.getImportResultsCsv());
    assertEquals(rows, result.getNumberOfRowsPassed(), result.getImportResultsCsv());
  }

  /** Invalid glossaryStatus values must still surface as a clear validation failure. */
  @Test
  void test_importCsv_glossaryStatusInvalidValueFails(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Glossary glossary = createEntity(createMinimalRequest(ns));
    String header =
        client.glossaries().exportCsv(glossary.getName()).lines().findFirst().orElse("");

    String badTermName = ns.prefix("statusBad");
    String csv =
        header
            + "\n"
            + buildStatusRow(header, badTermName, "Bad Status", "invalid status", "not-a-status");

    String resultJson = client.glossaries().importCsv(glossary.getName(), csv, false);
    assertNotNull(resultJson);
    CsvImportResult importResult = JsonUtils.readValue(resultJson, CsvImportResult.class);
    assertTrue(
        importResult.getNumberOfRowsFailed() != null && importResult.getNumberOfRowsFailed() >= 1,
        "Import should report at least one failed row. Result: " + resultJson);
    assertTrue(
        importResult.getImportResultsCsv() != null
            && importResult.getImportResultsCsv().contains("not-a-status"),
        "Failure message should reference the invalid status value. Result: " + resultJson);
    assertTrue(
        importResult.getImportResultsCsv().contains("is invalid"),
        "Failure message should mark the value as invalid. Result: " + resultJson);
  }

  private static String buildStatusRow(
      String header, String name, String displayName, String description, String status) {
    String[] columns = header.split(",");
    int statusIdx = -1;
    int nameIdx = -1;
    int displayIdx = -1;
    int descIdx = -1;
    for (int i = 0; i < columns.length; i++) {
      String col = columns[i].trim();
      if (col.equals("glossaryStatus")) {
        statusIdx = i;
      } else if (col.equals("name*") || col.equals("name")) {
        nameIdx = i;
      } else if (col.equals("displayName")) {
        displayIdx = i;
      } else if (col.equals("description")) {
        descIdx = i;
      }
    }
    String[] row = new String[columns.length];
    for (int i = 0; i < row.length; i++) {
      row[i] = "";
    }
    if (nameIdx >= 0) {
      row[nameIdx] = "\"" + name + "\"";
    }
    if (displayIdx >= 0) {
      row[displayIdx] = "\"" + displayName + "\"";
    }
    if (descIdx >= 0) {
      row[descIdx] = "\"" + description + "\"";
    }
    if (statusIdx >= 0) {
      row[statusIdx] = status;
    }
    return String.join(",", row) + "\n";
  }

  /**
   * Regression test: glossary terms must keep their assigned domains through a CSV export/import
   * round-trip (the UI "bulk edit" flow). Domains were silently dropped because the glossary CSV
   * had no domains column.
   */
  @Test
  void test_importExportCsv_preservesDomains(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Glossary glossary = createEntity(createMinimalRequest(ns));

    CreateGlossaryTerm createTerm =
        new CreateGlossaryTerm()
            .withName(ns.prefix("termWithDomain"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term that must keep its domain through CSV import");
    GlossaryTerm term = client.glossaryTerms().create(createTerm);

    String domainFqn = testDomain().getFullyQualifiedName();
    term.setDomains(List.of(testDomain().getEntityReference()));
    client.glossaryTerms().update(term.getId(), term);

    String exportedCsv = client.glossaries().exportCsv(glossary.getName());
    assertTrue(
        exportedCsv.contains(domainFqn),
        "Exported glossary CSV should contain the term's domain. CSV:\n" + exportedCsv);

    String resultCsv = client.glossaries().importCsv(glossary.getName(), exportedCsv, false);
    assertImportSucceeded(resultCsv);

    GlossaryTerm reimported =
        client.glossaryTerms().getByName(term.getFullyQualifiedName(), "domains");
    assertNotNull(reimported.getDomains(), "Domain must be preserved after CSV re-import");
    assertEquals(1, reimported.getDomains().size());
    assertEquals(domainFqn, reimported.getDomains().getFirst().getFullyQualifiedName());
  }

  /**
   * A term that only <b>inherits</b> its domain from the parent glossary must not have that domain
   * materialized as a direct domain through a CSV export/import round-trip. Inherited domains are
   * excluded from the exported domains column, so re-import leaves the term inheriting (not owning)
   * the domain.
   */
  @Test
  void test_importExportCsv_doesNotMaterializeInheritedDomains(TestNamespace ns) {
    OpenMetadataClient client = SdkClients.adminClient();

    Glossary glossary = createEntity(createMinimalRequest(ns));
    String domainFqn = testDomain().getFullyQualifiedName();
    glossary.setDomains(List.of(testDomain().getEntityReference()));
    patchEntity(glossary.getId().toString(), glossary);

    CreateGlossaryTerm createTerm =
        new CreateGlossaryTerm()
            .withName(ns.prefix("inheritingTerm"))
            .withGlossary(glossary.getFullyQualifiedName())
            .withDescription("Term that only inherits the glossary's domain");
    GlossaryTerm term = client.glossaryTerms().create(createTerm);

    String exportedCsv = client.glossaries().exportCsv(glossary.getName());
    String termRow =
        exportedCsv.lines().filter(line -> line.contains(term.getName())).findFirst().orElseThrow();
    assertFalse(
        termRow.contains(domainFqn),
        "Inherited domain must not be written to the exported CSV. Row: " + termRow);

    String resultCsv = client.glossaries().importCsv(glossary.getName(), exportedCsv, false);
    assertImportSucceeded(resultCsv);

    GlossaryTerm reimported =
        client.glossaryTerms().getByName(term.getFullyQualifiedName(), "domains");
    boolean hasDirectDomain =
        reimported.getDomains() != null
            && reimported.getDomains().stream()
                .anyMatch(domain -> !Boolean.TRUE.equals(domain.getInherited()));
    assertFalse(
        hasDirectDomain,
        "Inherited domain must not be materialized as a direct domain after CSV round-trip");

    boolean stillInherits =
        reimported.getDomains() != null
            && reimported.getDomains().stream()
                .anyMatch(
                    domain ->
                        domainFqn.equals(domain.getFullyQualifiedName())
                            && Boolean.TRUE.equals(domain.getInherited()));
    assertTrue(stillInherits, "Inherited domain must still be present after CSV round-trip");
  }

  private static void assertImportSucceeded(String resultCsv) {
    boolean anyRowFailed = resultCsv.lines().anyMatch(line -> line.startsWith(IMPORT_FAILED + ","));
    assertFalse(anyRowFailed, "CSV import reported a failure row:\n" + resultCsv);
  }

  // ===================================================================
  // CSV IMPORT/EXPORT SUPPORT
  // ===================================================================

  protected String generateValidCsvData(TestNamespace ns, List<Glossary> entities) {
    if (entities == null || entities.isEmpty()) {
      return null;
    }

    StringBuilder csv = new StringBuilder();
    csv.append(GLOSSARY_TERM_CSV_HEADER);

    for (Glossary glossary : entities) {
      // Generate sample glossary terms for this glossary
      csv.append(escapeCSVValue("")).append(","); // parent - root level
      csv.append(escapeCSVValue("term_" + ns.shortPrefix())).append(",");
      csv.append(escapeCSVValue("Sample Term")).append(",");
      csv.append(escapeCSVValue("Sample description for glossary term")).append(",");
      csv.append(escapeCSVValue("synonym1,synonym2")).append(",");
      csv.append(escapeCSVValue("")).append(","); // relatedTerms
      csv.append(escapeCSVValue("")).append(","); // references
      csv.append(escapeCSVValue(formatTagsForCsv(null))).append(","); // tags
      csv.append(escapeCSVValue("")).append(","); // reviewers
      csv.append(escapeCSVValue(formatOwnersForCsv(glossary.getOwners()))).append(",");
      csv.append(escapeCSVValue("Approved")).append(","); // glossaryStatus
      csv.append(escapeCSVValue("#FF5733")).append(","); // color
      csv.append(escapeCSVValue("")).append(","); // iconURL
      csv.append(escapeCSVValue("")).append(","); // domains
      csv.append(escapeCSVValue(formatExtensionForCsv(null))); // extension
      csv.append("\n");
    }

    return csv.toString();
  }

  protected String generateInvalidCsvData(TestNamespace ns) {
    StringBuilder csv = new StringBuilder();
    csv.append(GLOSSARY_TERM_CSV_HEADER);
    // Missing required name field
    csv.append(",,Term,Description,,,,,,,,,,\n");
    // Invalid glossary status
    csv.append(",invalid_term,,,,,,,,INVALID_STATUS,,,,\n");
    return csv.toString();
  }

  protected List<String> getRequiredCsvHeaders() {
    return List.of("name*");
  }

  protected List<String> getAllCsvHeaders() {
    return List.of(
        "parent",
        "name*",
        "displayName",
        "description",
        "synonyms",
        "relatedTerms",
        "references",
        "tags",
        "reviewers",
        "owner",
        "glossaryStatus",
        "color",
        "iconURL",
        "domains",
        "extension");
  }

  private String formatOwnersForCsv(List<org.openmetadata.schema.type.EntityReference> owners) {
    if (owners == null || owners.isEmpty()) {
      return "";
    }
    return owners.stream()
        .map(
            owner -> {
              String prefix = "user";
              if ("team".equals(owner.getType())) {
                prefix = "team";
              }
              return prefix + ";" + owner.getName();
            })
        .reduce((a, b) -> a + ";" + b)
        .orElse("");
  }

  private String formatTagsForCsv(List<org.openmetadata.schema.type.TagLabel> tags) {
    if (tags == null || tags.isEmpty()) {
      return "";
    }
    return tags.stream()
        .map(org.openmetadata.schema.type.TagLabel::getTagFQN)
        .reduce((a, b) -> a + ";" + b)
        .orElse("");
  }

  private String formatExtensionForCsv(Object extension) {
    if (extension == null) {
      return "";
    }
    return extension.toString();
  }

  private String escapeCSVValue(String value) {
    if (value == null) {
      return "";
    }
    if (value.contains(",") || value.contains("\"") || value.contains("\n")) {
      return "\"" + value.replace("\"", "\"\"") + "\"";
    }
    return value;
  }

  @Override
  protected void validateCsvDataPersistence(
      List<Glossary> originalEntities, String csvData, CsvImportResult result) {
    super.validateCsvDataPersistence(originalEntities, csvData, result);

    if (result.getStatus() != ApiStatus.SUCCESS) {
      return;
    }

    if (originalEntities != null) {
      for (Glossary originalEntity : originalEntities) {
        Glossary updatedEntity =
            getEntityByNameWithFields(originalEntity.getName(), "owners,tags,reviewers");
        assertNotNull(
            updatedEntity,
            "Glossary " + originalEntity.getName() + " should exist after CSV import");

        validateGlossaryFieldsAfterImport(originalEntity, updatedEntity);
      }
    }
  }

  private void validateGlossaryFieldsAfterImport(Glossary original, Glossary imported) {
    assertEquals(original.getName(), imported.getName(), "Glossary name should match");

    if (original.getDisplayName() != null) {
      assertEquals(
          original.getDisplayName(),
          imported.getDisplayName(),
          "Glossary displayName should be preserved");
    }

    if (original.getDescription() != null) {
      assertEquals(
          original.getDescription(),
          imported.getDescription(),
          "Glossary description should be preserved");
    }

    if (original.getMutuallyExclusive() != null) {
      assertEquals(
          original.getMutuallyExclusive(),
          imported.getMutuallyExclusive(),
          "Glossary mutuallyExclusive flag should be preserved");
    }

    if (original.getOwners() != null && !original.getOwners().isEmpty()) {
      assertNotNull(imported.getOwners(), "Glossary owners should be preserved");
      assertEquals(
          original.getOwners().size(),
          imported.getOwners().size(),
          "Glossary owner count should match");
    }

    if (original.getTags() != null && !original.getTags().isEmpty()) {
      assertNotNull(imported.getTags(), "Glossary tags should be preserved");
      assertEquals(
          original.getTags().size(), imported.getTags().size(), "Glossary tag count should match");
    }

    if (original.getReviewers() != null && !original.getReviewers().isEmpty()) {
      assertNotNull(imported.getReviewers(), "Glossary reviewers should be preserved");
      assertEquals(
          original.getReviewers().size(),
          imported.getReviewers().size(),
          "Glossary reviewer count should match");
    }
  }

  // Domain filter (#31173): GET /glossaries?domain=<fqn> must scope the list by domain.

  private record DomainGlossary(Domain domain, Glossary glossary) {}

  private DomainGlossary seedGlossaryInDomain(TestNamespace ns, String suffix) {
    final Domain domain =
        SdkClients.adminClient()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix("domain-" + suffix))
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)
                    .withDescription("Domain " + suffix));
    final Glossary glossary =
        createEntity(
            createRequest(ns.prefix("glossary-" + suffix), ns)
                .withDomains(List.of(domain.getFullyQualifiedName())));
    return new DomainGlossary(domain, glossary);
  }

  // High limit so a busy shared test instance cannot page a target glossary out of the results.
  private List<Glossary> listGlossariesByDomain(String domainFqn) {
    return listEntities(new ListParams().setDomain(domainFqn).setLimit(1000000)).getData();
  }

  @Test
  void test_listGlossaries_domainFilterIncludesGlossaryInThatDomain(TestNamespace ns) {
    final DomainGlossary seeded = seedGlossaryInDomain(ns, "a");
    final List<Glossary> listed = listGlossariesByDomain(seeded.domain().getFullyQualifiedName());
    assertTrue(
        listed.stream().anyMatch(g -> g.getId().equals(seeded.glossary().getId())),
        "Glossary in the domain must be listed when filtering by that domain");
  }

  @Test
  void test_listGlossaries_domainFilterExcludesGlossaryInOtherDomain(TestNamespace ns) {
    final DomainGlossary target = seedGlossaryInDomain(ns, "a");
    final DomainGlossary other = seedGlossaryInDomain(ns, "b");
    final List<Glossary> listed = listGlossariesByDomain(target.domain().getFullyQualifiedName());
    assertFalse(
        listed.stream().anyMatch(g -> g.getId().equals(other.glossary().getId())),
        "Glossary in another domain must not be listed when filtering by this domain");
  }

  @Test
  void test_listGlossaries_emptyDomainReturnsUnfiltered(TestNamespace ns) {
    final DomainGlossary seeded = seedGlossaryInDomain(ns, "a");
    // Empty domain must be treated as no filter, not resolved as an FQN (which would 404).
    final List<Glossary> listed =
        listEntities(new ListParams().setDomain("").setLimit(1000000)).getData();
    assertTrue(
        listed.stream().anyMatch(g -> g.getId().equals(seeded.glossary().getId())),
        "Empty domain filter must not 404 and must return glossaries");
  }

  @Test
  void test_csvImportDecimalNumberCustomProperty(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String propertyName = ns.prefix("scoreNumber");
    try {
      CustomPropertyTestSupport.registerProperty(
          client, Entity.GLOSSARY_TERM, propertyName, "number");
      Glossary glossary = createEntity(createMinimalRequest(ns));
      String decimalTerm = ns.prefix("decimalTerm");
      String smallDecimalTerm = ns.prefix("smallDecimalTerm");
      String negativeDecimalTerm = ns.prefix("negativeDecimalTerm");
      String integerTerm = ns.prefix("integerTerm");
      String invalidTerm = ns.prefix("invalidTerm");

      String dryRunCsv =
          GLOSSARY_TERM_CSV_HEADER
              + String.format(
                  ",%s,Decimal Term,desc,,,,,,,Approved,,,,%s:4.5\n", decimalTerm, propertyName)
              + String.format(
                  ",%s,Small Term,desc,,,,,,,Approved,,,,%s:0.1\n", smallDecimalTerm, propertyName)
              + String.format(
                  ",%s,Negative Term,desc,,,,,,,Approved,,,,%s:-2.75\n",
                  negativeDecimalTerm, propertyName)
              + String.format(
                  ",%s,Integer Term,desc,,,,,,,Approved,,,,%s:42\n", integerTerm, propertyName)
              + String.format(
                  ",%s,Invalid Term,desc,,,,,,,Approved,,,,%s:notanumber\n",
                  invalidTerm, propertyName);

      CsvImportResult dryRunResult =
          JsonUtils.readValue(
              client.glossaries().importCsv(glossary.getFullyQualifiedName(), dryRunCsv, true),
              CsvImportResult.class);
      assertEquals(
          ApiStatus.PARTIAL_SUCCESS, dryRunResult.getStatus(), dryRunResult.getImportResultsCsv());
      assertEquals(5, dryRunResult.getNumberOfRowsProcessed());
      assertEquals(4, dryRunResult.getNumberOfRowsPassed(), dryRunResult.getImportResultsCsv());
      assertEquals(1, dryRunResult.getNumberOfRowsFailed(), dryRunResult.getImportResultsCsv());
      assertTrue(dryRunResult.getImportResultsCsv().contains(IMPORT_FAILED));

      String validCsv =
          GLOSSARY_TERM_CSV_HEADER
              + String.format(
                  ",%s,Decimal Term,desc,,,,,,,Approved,,,,%s:4.5\n", decimalTerm, propertyName)
              + String.format(
                  ",%s,Small Term,desc,,,,,,,Approved,,,,%s:0.1\n", smallDecimalTerm, propertyName)
              + String.format(
                  ",%s,Negative Term,desc,,,,,,,Approved,,,,%s:-2.75\n",
                  negativeDecimalTerm, propertyName)
              + String.format(
                  ",%s,Integer Term,desc,,,,,,,Approved,,,,%s:42\n", integerTerm, propertyName);

      CsvImportResult importResult =
          JsonUtils.readValue(
              client.glossaries().importCsv(glossary.getFullyQualifiedName(), validCsv, false),
              CsvImportResult.class);
      assertEquals(ApiStatus.SUCCESS, importResult.getStatus(), importResult.getImportResultsCsv());
      assertEquals(4, importResult.getNumberOfRowsPassed());
      assertEquals(0, importResult.getNumberOfRowsFailed());

      GlossaryTerm loadedDecimal =
          client
              .glossaryTerms()
              .getByName(glossary.getFullyQualifiedName() + "." + decimalTerm, "extension");
      assertEquals(
          4.5,
          ((Number)
                  CustomPropertyTestSupport.extensionValue(
                      loadedDecimal.getExtension(), propertyName))
              .doubleValue(),
          0.0001);
      GlossaryTerm loadedSmall =
          client
              .glossaryTerms()
              .getByName(glossary.getFullyQualifiedName() + "." + smallDecimalTerm, "extension");
      assertEquals(
          0.1,
          ((Number)
                  CustomPropertyTestSupport.extensionValue(
                      loadedSmall.getExtension(), propertyName))
              .doubleValue(),
          0.0001);
      GlossaryTerm loadedNegative =
          client
              .glossaryTerms()
              .getByName(glossary.getFullyQualifiedName() + "." + negativeDecimalTerm, "extension");
      assertEquals(
          -2.75,
          ((Number)
                  CustomPropertyTestSupport.extensionValue(
                      loadedNegative.getExtension(), propertyName))
              .doubleValue(),
          0.0001);
      GlossaryTerm loadedInteger =
          client
              .glossaryTerms()
              .getByName(glossary.getFullyQualifiedName() + "." + integerTerm, "extension");
      assertEquals(
          42,
          ((Number)
                  CustomPropertyTestSupport.extensionValue(
                      loadedInteger.getExtension(), propertyName))
              .intValue());

      String exportedCsv = client.glossaries().exportCsv(glossary.getFullyQualifiedName());
      assertTrue(exportedCsv.contains(propertyName + ":4.5"), exportedCsv);
      CsvImportResult reimportResult =
          JsonUtils.readValue(
              client.glossaries().importCsv(glossary.getFullyQualifiedName(), exportedCsv, false),
              CsvImportResult.class);
      assertEquals(
          ApiStatus.SUCCESS, reimportResult.getStatus(), reimportResult.getImportResultsCsv());
      assertEquals(0, reimportResult.getNumberOfRowsFailed());
      GlossaryTerm reloadedDecimal =
          client
              .glossaryTerms()
              .getByName(glossary.getFullyQualifiedName() + "." + decimalTerm, "extension");
      assertEquals(
          4.5,
          ((Number)
                  CustomPropertyTestSupport.extensionValue(
                      reloadedDecimal.getExtension(), propertyName))
              .doubleValue(),
          0.0001);
      GlossaryTerm reloadedInteger =
          client
              .glossaryTerms()
              .getByName(glossary.getFullyQualifiedName() + "." + integerTerm, "extension");
      assertEquals(
          42,
          ((Number)
                  CustomPropertyTestSupport.extensionValue(
                      reloadedInteger.getExtension(), propertyName))
              .intValue());
    } finally {
      CustomPropertyTestSupport.removeProperty(client, Entity.GLOSSARY_TERM, propertyName);
    }
  }

  // ADR:2026-12-04-a-csv-writes-a-hyperlink-as-its-url-then-its-display-text
  @Test
  void test_csvImportHyperlinkCustomProperty(TestNamespace ns) throws Exception {
    OpenMetadataClient client = SdkClients.adminClient();
    String propertyName = ns.prefix("docsLink");
    String regionProperty = ns.prefix("region");
    try {
      CustomPropertyTestSupport.registerProperty(
          client, Entity.GLOSSARY_TERM, propertyName, "hyperlink-cp");
      CustomPropertyTestSupport.registerProperty(
          client, Entity.GLOSSARY_TERM, regionProperty, "string");
      Glossary glossary = createEntity(createMinimalRequest(ns));
      String linkTerm = ns.prefix("linkTerm");
      String urlOnlyTerm = ns.prefix("urlOnlyTerm");
      String unsafeTerm = ns.prefix("unsafeTerm");
      String linkRow =
          String.format(
              ",%s,Link Term,desc,,,,,,,Approved,,,,\"%s:https://docs.example.com/a|Runbook | on-call;%s:eu-west-1\"\n",
              linkTerm, propertyName, regionProperty);
      String urlOnlyRow =
          String.format(
              ",%s,Url Term,desc,,,,,,,Approved,,,,%s:https://docs.example.com/b\n",
              urlOnlyTerm, propertyName);

      // A link that is not http or https fails its own row; the others pass.
      String dryRunCsv =
          GLOSSARY_TERM_CSV_HEADER
              + linkRow
              + urlOnlyRow
              + String.format(
                  ",%s,Unsafe Term,desc,,,,,,,Approved,,,,%s:javascript:alert(1)\n",
                  unsafeTerm, propertyName);
      CsvImportResult dryRunResult =
          JsonUtils.readValue(
              client.glossaries().importCsv(glossary.getFullyQualifiedName(), dryRunCsv, true),
              CsvImportResult.class);
      assertEquals(
          ApiStatus.PARTIAL_SUCCESS, dryRunResult.getStatus(), dryRunResult.getImportResultsCsv());
      assertEquals(2, dryRunResult.getNumberOfRowsPassed(), dryRunResult.getImportResultsCsv());
      assertEquals(1, dryRunResult.getNumberOfRowsFailed(), dryRunResult.getImportResultsCsv());
      assertTrue(
          dryRunResult.getImportResultsCsv().contains("http or https"),
          dryRunResult.getImportResultsCsv());

      CsvImportResult importResult =
          JsonUtils.readValue(
              client
                  .glossaries()
                  .importCsv(
                      glossary.getFullyQualifiedName(),
                      GLOSSARY_TERM_CSV_HEADER + linkRow + urlOnlyRow,
                      false),
              CsvImportResult.class);
      assertEquals(ApiStatus.SUCCESS, importResult.getStatus(), importResult.getImportResultsCsv());

      Map<String, String> link =
          Map.of("url", "https://docs.example.com/a", "displayText", "Runbook | on-call");
      Map<String, String> urlOnly = Map.of("url", "https://docs.example.com/b");
      assertEquals(link, storedExtension(client, glossary, linkTerm, propertyName));
      assertEquals("eu-west-1", storedExtension(client, glossary, linkTerm, regionProperty));
      assertEquals(urlOnly, storedExtension(client, glossary, urlOnlyTerm, propertyName));

      // The export writes the same form, and it imports back unchanged.
      String exportedCsv = client.glossaries().exportCsv(glossary.getFullyQualifiedName());
      assertTrue(
          exportedCsv.contains(propertyName + ":https://docs.example.com/a|Runbook | on-call"),
          exportedCsv);
      assertTrue(exportedCsv.contains(propertyName + ":https://docs.example.com/b"), exportedCsv);
      CsvImportResult reimportResult =
          JsonUtils.readValue(
              client.glossaries().importCsv(glossary.getFullyQualifiedName(), exportedCsv, false),
              CsvImportResult.class);
      assertEquals(
          ApiStatus.SUCCESS, reimportResult.getStatus(), reimportResult.getImportResultsCsv());
      assertEquals(link, storedExtension(client, glossary, linkTerm, propertyName));
      assertEquals("eu-west-1", storedExtension(client, glossary, linkTerm, regionProperty));
      assertEquals(urlOnly, storedExtension(client, glossary, urlOnlyTerm, propertyName));
    } finally {
      CustomPropertyTestSupport.removeProperty(client, Entity.GLOSSARY_TERM, propertyName);
      CustomPropertyTestSupport.removeProperty(client, Entity.GLOSSARY_TERM, regionProperty);
    }
  }

  private static Object storedExtension(
      OpenMetadataClient client, Glossary glossary, String termName, String propertyName) {
    GlossaryTerm term =
        client
            .glossaryTerms()
            .getByName(glossary.getFullyQualifiedName() + "." + termName, "extension");
    return CustomPropertyTestSupport.extensionValue(term.getExtension(), propertyName);
  }

  /**
   * ADR:2026-11-03-a-listing-returns-only-rows-the-caller-may-read: reading by name a glossary a
   * deny rule refuses is refused, which is what sends the UI to its permission page.
   * deny rule refuses is refused, which is what sends the UI to its permission page.
   */
  @Test
  void getByName_aDenyRuleOnATagRefusesTheGlossary(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String prefix = ns.shortPrefix("gDenyName");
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
    Glossary hidden =
        createEntity(
            createMinimalRequest(ns)
                .withName(prefix + "_hidden")
                .withTags(
                    List.of(
                        new TagLabel()
                            .withTagFQN(secret)
                            .withSource(TagLabel.TagSource.CLASSIFICATION)
                            .withLabelType(TagLabel.LabelType.MANUAL)
                            .withState(TagLabel.State.CONFIRMED))));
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

    HttpResponse<String> byName =
        HttpClient.newHttpClient()
            .send(
                HttpRequest.newBuilder()
                    .uri(
                        URI.create(
                            SdkClients.getServerUrl()
                                + "/v1/glossaries/name/"
                                + hidden.getFullyQualifiedName()))
                    .header("Authorization", "Bearer " + token)
                    .GET()
                    .build(),
                HttpResponse.BodyHandlers.ofString());
    assertEquals(403, byName.statusCode(), byName.body());
  }
}
