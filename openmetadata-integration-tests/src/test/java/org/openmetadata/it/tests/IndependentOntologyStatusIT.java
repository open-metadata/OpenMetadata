package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestRequestScope;
import org.openmetadata.schema.api.data.ActivateOntologyRelease;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.tasks.Task;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyDefinitionStatus;
import org.openmetadata.schema.type.OntologyPublicationStage;
import org.openmetadata.schema.type.OntologyPublicationStatus;
import org.openmetadata.schema.type.TaskResolutionType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.config.OpenMetadataConfig;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

@ExtendWith(TestNamespaceExtension.class)
class IndependentOntologyStatusIT extends BaseOntologyApprovalIT {
  @Test
  void anotherEditorSeesTheOpenReviewWhileANewerDraftWaitsForIt(TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    SdkClients.adminClient()
        .ontologies()
        .update(
            ontology.getId(),
            current(ontology).withOwners(List.of(SharedEntities.get().USER2.getEntityReference())));
    final OntologyRelease first = capture(ontology);
    final Task firstTask = submit(ns, Entity.ONTOLOGY_RELEASE, first.getFullyQualifiedName());
    declareClass(ontology, "Second", iri(ontology, "Second"));
    final OntologyRelease second = capture(ontology);
    final var editor = SdkClients.user2Client();
    final JsonNode olderLock = publicationJson(editor, ontology).path("reviewLock");
    assertEquals(first.getId().toString(), olderLock.path("inReview").path("releaseId").asText());
    assertEquals(1L, olderLock.path("inReview").path("releaseRevision").asLong());
    assertEquals(2, olderLock.path("inReview").size());
    assertEquals(second.getId(), publication(ontology).getLatest().getReleaseId());
    assertEquals(OntologyPublicationStage.DRAFT, publication(ontology).getLatest().getStage());
    String after = null;
    do {
      final JsonNode page =
          editor
              .getHttpClient()
              .execute(
                  HttpMethod.GET,
                  "/v1/ontologies/reviews?view=assigned&limit=100"
                      + (after == null ? "" : "&after=" + after),
                  null,
                  JsonNode.class);
      assertFalse(page.path("data").findValuesAsText("id").contains(first.getId().toString()));
      final JsonNode next = page.path("paging").path("after");
      after = next.isMissingNode() || next.isNull() ? null : next.asText();
    } while (after != null);
    for (final String patch :
        List.of(
            "[{\"op\":\"replace\",\"path\":\"/reviewers\",\"value\":[]}]",
            "[{\"op\":\"replace\",\"path\":\"/approvalRule\",\"value\":\"AllReviewers\"}]")) {
      assertEquals(
          409,
          assertThrows(
                  OpenMetadataException.class,
                  () -> editor.ontologies().patch(ontology.getId(), JsonUtils.readTree(patch)))
              .getStatusCode());
    }

    final OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () -> submit(ns, Entity.ONTOLOGY_RELEASE, second.getFullyQualifiedName()));
    assertEquals(409, refused.getStatusCode());
    assertTrue(refused.getMessage().contains("already has an open review"), refused.getMessage());
    assertEquals(first.getId(), publication(ontology).getReviewLock().getInReview().getReleaseId());
    resolve(firstTask, TaskResolutionType.Rejected);
    assertEquals(JsonUtils.readTree("{}"), publicationJson(editor, ontology).path("reviewLock"));

    final Task secondTask = submit(ns, Entity.ONTOLOGY_RELEASE, second.getFullyQualifiedName());
    declareClass(ontology, "Third", iri(ontology, "Third"));
    final OntologyRelease third = capture(ontology);
    assertEquals(
        second.getId(), publication(ontology).getReviewLock().getInReview().getReleaseId());
    assertEquals(third.getId(), publication(ontology).getLatest().getReleaseId());
    resolve(secondTask, TaskResolutionType.Approved);
    assertEquals(JsonUtils.readTree("{}"), publicationJson(editor, ontology).path("reviewLock"));
  }

  @Test
  void minimalLockFollowsOwnerViewWhileReleaseDetailsStayDenied(TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyRelease release = capture(ontology);
    submit(ns, Entity.ONTOLOGY_RELEASE, release.getFullyQualifiedName());
    try (RdfAccessFixtures fixtures = new RdfAccessFixtures("lock" + ns.shortPrefix())) {
      final var allowed = fixtures.allowRole(MetadataOperation.VIEW_BASIC, Entity.ONTOLOGY);
      final var denied = fixtures.denyRole(MetadataOperation.VIEW_ALL, Entity.ONTOLOGY_RELEASE);
      final OpenMetadataClient reader =
          client(fixtures.userToken("reader", List.of(allowed.getId(), denied.getId())));
      final JsonNode hint = publicationJson(reader, ontology).path("reviewLock").path("inReview");
      assertEquals(release.getId().toString(), hint.path("releaseId").asText());
      assertEquals(2, hint.size(), hint.toString());
      assertEquals(
          403,
          assertThrows(
                  OpenMetadataException.class, () -> reader.ontologyReleases().get(release.getId()))
              .getStatusCode());
      assertEquals(
          403,
          assertThrows(
                  OpenMetadataException.class,
                  () ->
                      reader
                          .getHttpClient()
                          .execute(
                              HttpMethod.GET,
                              "/v1/ontologyReleases/" + release.getId() + "/review",
                              null,
                              JsonNode.class))
              .getStatusCode());
      assertEquals(
          release.getId(),
          listed(reader, ontology)
              .getPublicationStatus()
              .getReviewLock()
              .getInReview()
              .getReleaseId());
    }
  }

  /**
   * The test's own ontology as the listing returns it. Other tests create ontologies at the same
   * time, so it can be on any page: follow the cursor until it appears.
   */
  private static Ontology listed(OpenMetadataClient reader, Ontology ontology) {
    Ontology found = null;
    String after = null;
    boolean morePages = true;
    while (found == null && morePages) {
      final var page =
          reader
              .ontologies()
              .list(new ListParams().setLimit(100).setFields("publicationStatus").setAfter(after));
      found =
          page.getData().stream()
              .filter(item -> item.getId().equals(ontology.getId()))
              .findFirst()
              .orElse(null);
      after = page.getPaging() == null ? null : page.getPaging().getAfter();
      morePages = after != null;
    }
    assertNotNull(found, "The listing should contain ontology " + ontology.getFullyQualifiedName());
    return found;
  }

  @Test
  void deniedOwnerViewCannotReadLocksThroughGetOrList(TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyRelease release = capture(ontology);
    submit(ns, Entity.ONTOLOGY_RELEASE, release.getFullyQualifiedName());
    try (RdfAccessFixtures fixtures = new RdfAccessFixtures("hiddenlock" + ns.shortPrefix())) {
      final var denied = fixtures.denyRole(MetadataOperation.VIEW_BASIC, Entity.ONTOLOGY);
      final OpenMetadataClient reader =
          client(fixtures.userToken("reader", List.of(denied.getId())));
      assertEquals(
          403,
          assertThrows(OpenMetadataException.class, () -> publicationJson(reader, ontology))
              .getStatusCode());
      assertEquals(
          403,
          assertThrows(
                  OpenMetadataException.class,
                  () -> reader.ontologies().list(new ListParams().setFields("publicationStatus")))
              .getStatusCode());
    }
  }

  @Test
  void lockProjectionIsRequestedAndCannotBePatched(TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    assertNull(
        SdkClients.adminClient()
            .ontologies()
            .get(ontology.getId().toString())
            .getPublicationStatus());
    assertEquals(
        JsonUtils.readTree("{}"),
        publicationJson(SdkClients.adminClient(), ontology).path("reviewLock"));
    for (final String path : List.of("/publicationStatus", "/publicationStatus/reviewLock")) {
      final JsonNode patch =
          JsonUtils.readTree("[{\"op\":\"add\",\"path\":\"%s\",\"value\":{}}]".formatted(path));
      assertEquals(
          400,
          assertThrows(
                  OpenMetadataException.class,
                  () -> SdkClients.adminClient().ontologies().patch(ontology.getId(), patch))
              .getStatusCode());
    }
    assertFalse(
        SdkClients.adminClient()
            .getHttpClient()
            .execute(HttpMethod.GET, "/v1/ontologies/" + ontology.getId(), null, JsonNode.class)
            .has("publicationStatus"));
  }

  @Test
  void aConceptWalksThroughEditReviewRejectionApprovalAndActivation(TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyConcept concept = declareClass(ontology, "Customer", iri(ontology, "Customer"));
    assertEquals(OntologyDefinitionStatus.DRAFT, status(concept));
    assertNull(publication(ontology).getLatest());

    final OntologyRelease first = capture(ontology);
    assertEquals(OntologyDefinitionStatus.DRAFT, status(concept));
    final Task firstReview = submit(ns, Entity.ONTOLOGY_RELEASE, first.getFullyQualifiedName());
    assertEquals(OntologyDefinitionStatus.IN_REVIEW, status(concept));
    assertEquals(OntologyPublicationStage.IN_REVIEW, publication(ontology).getLatest().getStage());

    resolve(firstReview, TaskResolutionType.Rejected);
    assertEquals(OntologyDefinitionStatus.DRAFT, status(concept));
    assertEquals(
        OntologyPublicationStage.CHANGES_REQUESTED, publication(ontology).getLatest().getStage());

    edit(concept, "A party that buys");
    assertEquals(OntologyDefinitionStatus.DRAFT, status(concept));
    final OntologyRelease second = capture(ontology);
    final Task secondReview = submit(ns, Entity.ONTOLOGY_RELEASE, second.getFullyQualifiedName());
    assertEquals(OntologyDefinitionStatus.IN_REVIEW, status(concept));

    resolve(secondReview, TaskResolutionType.Approved);
    assertEquals(OntologyDefinitionStatus.APPROVED, status(concept));
    final OntologyPublicationStatus approved = publication(ontology);
    assertNull(approved.getActive());
    assertEquals(OntologyPublicationStage.APPROVED, approved.getLatest().getStage());

    activate(ontology, second);
    final OntologyPublicationStatus published = publication(ontology);
    assertEquals(second.getId(), published.getActive().getReleaseId());
    assertNotNull(published.getActive().getActivatedAt());
    assertEquals(OntologyPublicationStage.PUBLISHED, published.getLatest().getStage());
    assertEquals(0, published.getUnpublishedChanges());
    assertEquals(OntologyDefinitionStatus.APPROVED, status(concept));
  }

  @Test
  void editingAnApprovedConceptTurnsOnlyThatConceptBackToDraft(TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyConcept edited = declareClass(ontology, "Edited", iri(ontology, "Edited"));
    final OntologyConcept sibling = declareClass(ontology, "Sibling", iri(ontology, "Sibling"));
    final OntologyRelease release = capture(ontology);
    approve(ns, release);

    edit(edited, "Changed after approval");

    assertEquals(OntologyDefinitionStatus.DRAFT, status(edited));
    assertEquals(OntologyDefinitionStatus.APPROVED, status(sibling));
  }

  @Test
  void clientsCannotWriteTheDerivedFields(TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyConcept concept = declareClass(ontology, "Fixed", iri(ontology, "Fixed"));
    final var client = SdkClients.adminClient();
    final var patch =
        org.openmetadata.schema.utils.JsonUtils.readTree(
            "[{\"op\":\"add\",\"path\":\"/lifecycleStatus\",\"value\":\"Approved\"}]");

    assertEquals(
        400,
        assertThrows(
                OpenMetadataException.class,
                () -> client.ontologyConcepts().patch(concept.getId(), patch))
            .getStatusCode());
    assertEquals(OntologyDefinitionStatus.DRAFT, status(concept));
  }

  @Test
  void unpublishedChangesEqualTheRowsOfEachOntologysWorkingDiff(TestNamespace ns) {
    final Ontology first = createOntology(ns, "first");
    final Ontology second = createOntology(ns, "second");
    final OntologyConcept firstA = declareClass(first, "A", iri(first, "A"));
    declareClass(first, "B", iri(first, "B"));
    final OntologyConcept secondA = declareClass(second, "A", iri(second, "A"));
    for (final Ontology ontology : new Ontology[] {first, second}) {
      final OntologyRelease release = capture(ontology);
      approve(ns, release);
      activate(ontology, release);
    }
    assertEquals(0, publication(first).getUnpublishedChanges());

    edit(firstA, "changed");
    declareClass(first, "C", iri(first, "C"));
    edit(secondA, "changed");

    for (final Ontology ontology : new Ontology[] {first, second}) {
      assertEquals(workingDiffRows(ontology), publication(ontology).getUnpublishedChanges());
    }
    assertEquals(2, publication(first).getUnpublishedChanges());
    assertEquals(1, publication(second).getUnpublishedChanges());
  }

  @Test
  void aCapturedReleaseStoresTheCountsOfItsDiff(TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    final OntologyConcept changed = declareClass(ontology, "Changed", iri(ontology, "Changed"));
    declareClass(ontology, "Kept", iri(ontology, "Kept"));
    final OntologyRelease base = capture(ontology);
    approve(ns, base);
    activate(ontology, base);
    assertEquals(3, base.getChangeSummary().getAdded());

    edit(changed, "changed");
    declareClass(ontology, "AddedOne", iri(ontology, "AddedOne"));
    declareClass(ontology, "AddedTwo", iri(ontology, "AddedTwo"));
    final OntologyRelease release = capture(ontology);

    assertEquals(2, release.getChangeSummary().getAdded());
    assertEquals(1, release.getChangeSummary().getChanged());
    assertEquals(0, release.getChangeSummary().getRemoved());
    assertEquals(
        3,
        SdkClients.adminClient()
            .ontologyReleases()
            .diff(release.getId(), null, 100, null)
            .getPaging()
            .getTotal());
  }

  private static int workingDiffRows(Ontology ontology) {
    final Set<String> seen = new HashSet<>();
    String after = null;
    do {
      final var page =
          SdkClients.adminClient().ontologies().workingDiff(ontology.getId(), 1, after);
      page.getData().forEach(row -> seen.add(row.getMemberKind() + ":" + row.getEntity().getId()));
      after = page.getPaging().getAfter();
    } while (after != null);
    return seen.size();
  }

  private static OntologyDefinitionStatus status(OntologyConcept concept) {
    return SdkClients.adminClient()
        .ontologyConcepts()
        .get(concept.getId().toString(), "lifecycleStatus")
        .getLifecycleStatus();
  }

  static OntologyPublicationStatus publication(Ontology ontology) {
    return SdkClients.adminClient()
        .ontologies()
        .get(ontology.getId().toString(), "publicationStatus")
        .getPublicationStatus();
  }

  private static JsonNode publicationJson(OpenMetadataClient client, Ontology ontology) {
    return client
        .getHttpClient()
        .execute(
            HttpMethod.GET,
            "/v1/ontologies/" + ontology.getId() + "?fields=publicationStatus",
            null,
            JsonNode.class)
        .path("publicationStatus");
  }

  private static OpenMetadataClient client(final String token) {
    return new OpenMetadataClient(
        OpenMetadataConfig.builder()
            .serverUrl(SdkClients.baseUrl())
            .accessToken(token)
            .headerProvider(TestRequestScope::currentHeaders)
            .build());
  }

  static void edit(OntologyConcept concept, String description) {
    final var service = SdkClients.adminClient().ontologyConcepts();
    final OntologyConcept loaded = service.get(concept.getId().toString(), "lifecycleStatus");
    service.update(concept.getId().toString(), loaded.withDescription(description));
  }

  static void approve(TestNamespace ns, OntologyRelease release) {
    resolve(
        submit(ns, Entity.ONTOLOGY_RELEASE, release.getFullyQualifiedName()),
        TaskResolutionType.Approved);
  }

  private static void resolve(Task task, TaskResolutionType type) {
    SdkClients.user1Client().tasks().resolve(task.getId().toString(), decision(type));
  }

  private static void activate(Ontology ontology, OntologyRelease release) {
    final var service = SdkClients.adminClient().ontologies();
    service.activate(
        ontology.getId(),
        new ActivateOntologyRelease()
            .withReleaseId(release.getId())
            .withExpectedActivationRevision(
                service.state(ontology.getId()).getActivationRevision()));
  }

  static URI iri(Ontology ontology, String name) {
    return URI.create(ontology.getNamespace() + name);
  }
}
