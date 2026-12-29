package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * Glossary term ITs: Finding terms: list filters, status filters, the terms table, hierarchy
 * search, and search documents that follow changes to the term or its glossary.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class GlossaryTermSearchIT extends GlossaryTermITSupport {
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
        .atMost(Duration.ofSeconds(30))
        .pollInterval(Duration.ofMillis(500))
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

    ListParams params =
        new ListParams()
            .setFields("children,relatedTerms,reviewers,tags")
            .addFilter("glossary", glossary1.getId().toString());
    GlossaryTerm listedParent =
        listEntities(params).getData().stream()
            .filter(term -> term.getId().equals(parent.getId()))
            .findFirst()
            .orElseThrow();
    assertEquals(
        Set.of(child1.getId(), child2.getId()),
        listedParent.getChildren().stream().map(EntityReference::getId).collect(Collectors.toSet()),
        "children of the listed parent");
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
    RequestOptions.Builder optionsBuilder = RequestOptions.builder();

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
            HttpMethod.GET,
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

    // Search with no query (empty query path): page 1
    ResultList<GlossaryTerm> page1 =
        searchGlossaryTerms(client, null, glossary.getFullyQualifiedName(), null, 2, 0);
    assertNotNull(page1.getData());
    assertEquals(2, page1.getData().size());
    assertEquals(5, page1.getPaging().getTotal());
    assertEquals(0, page1.getPaging().getOffset());

    // Offset=2 skips first 2 rows: this was the bug: offset > 0 with empty query would crash
    ResultList<GlossaryTerm> page2 =
        searchGlossaryTerms(client, null, glossary.getFullyQualifiedName(), null, 2, 2);
    assertNotNull(page2.getData());
    assertEquals(2, page2.getData().size());
    assertEquals(2, page2.getPaging().getOffset());

    // Offset=4 skips first 4 rows: only 1 remaining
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
    assertEquals(5, new HashSet<>(allIds).size(), "No duplicates across pages");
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
    List<GlossaryTerm> ourApprovedTerms =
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
    List<GlossaryTerm> ourDraftTerms =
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
    List<GlossaryTerm> ourMultiTerms =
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
    List<GlossaryTerm> ourApprovedTerms =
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
    List<GlossaryTerm> ourReviewTerms =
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
    List<GlossaryTerm> ourMultiStatusTerms =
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
        .atMost(Duration.ofSeconds(30))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(250))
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
        .atMost(Duration.ofSeconds(30))
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(250))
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
    // One match more than the page holds is enough to push every parent off the page
    int matchCount = 6;
    int pageSize = 5;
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
            .delete(glossary.getId().toString(), Map.of("hardDelete", "true", "recursive", "true"));
      } catch (Exception ignored) {
        // the namespace-scoped glossary cannot affect other tests' assertions
      }
    }
  }

  private static String randomWordFrom(String alphabet, int length) {
    ThreadLocalRandom random = ThreadLocalRandom.current();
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
}
