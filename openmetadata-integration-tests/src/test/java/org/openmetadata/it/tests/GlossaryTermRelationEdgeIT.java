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

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.GlossaryTestFactory;
import org.openmetadata.it.factories.MessagingServiceTestFactory;
import org.openmetadata.it.util.DenyPolicyPrincipals;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.RelationshipTypeTestSupport;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.GlossaryTermRelationGraph;
import org.openmetadata.schema.api.data.GlossaryTermRelationGraphEdge;
import org.openmetadata.schema.api.data.OntologyGraphTruncationReason;
import org.openmetadata.schema.api.data.UpdateTermRelation;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.RelationshipType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.RelationProvenance;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TermRelation;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * Integration tests for the first-class single-edge relation endpoints introduced in Ontology
 * Ontology Phase 2: POST create with provenance/status metadata, PUT change-type, and DELETE. Each
 * test creates its own pair of terms so they are independent and can run concurrently.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class GlossaryTermRelationEdgeIT {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final HttpClient HTTP =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build();

  private OpenMetadataClient client;
  private Glossary glossary;

  @BeforeEach
  void setup(TestNamespace ns) throws Exception {
    client = OssTestServer.defaultHandle().sdk();
    glossary = GlossaryTestFactory.createSimple(ns);
    assertNotNull(glossary, "Test glossary should be created");
  }

  @AfterEach
  void cleanup(TestNamespace ns) {
    NamespaceCleanup.deleteRoots(ns.drainTrackedRoots());
  }

  @Test
  void postRelationPersistsProvenanceAndStatus() throws Exception {
    GlossaryTerm from = createTerm("PostFrom");
    GlossaryTerm to = createTerm("PostTo");

    postRelation(from.getId(), to.getId(), "broader", RelationProvenance.MANUAL);

    TermRelation edge = findEdge(from, to.getId());
    assertNotNull(edge, "Relation should exist after POST");
    assertEquals("broader", edge.getRelationType());
    assertEquals(
        RelationProvenance.MANUAL, edge.getProvenance(), "Manual provenance should round-trip");
    assertNotNull(edge.getStatus(), "Status should default and round-trip");
  }

  @Test
  void postRelationWithoutProvenanceDefaultsToManual() throws Exception {
    GlossaryTerm from = createTerm("DefaultFrom");
    GlossaryTerm to = createTerm("DefaultTo");

    postRelation(from.getId(), to.getId(), "synonym", null);

    TermRelation edge = findEdge(from, to.getId());
    assertNotNull(edge, "Relation should exist after POST");
    assertEquals(
        RelationProvenance.MANUAL,
        edge.getProvenance(),
        "Provenance should default to Manual when omitted");
  }

  @Test
  void inferredProvenanceCannotBeAuthoredThroughTheMutationApi() throws Exception {
    GlossaryTerm from = createTerm("InferredFrom");
    GlossaryTerm to = createTerm("InferredTo");

    HttpResponse<String> response =
        postRelationResponse(from.getId(), to.getId(), "broader", RelationProvenance.INFERRED);

    assertEquals(400, response.statusCode(), response.body());
    assertNull(findEdge(from, to.getId()));
  }

  @Test
  void postRelationCreatesVersionFieldChangeAndChangeEvent() throws Exception {
    GlossaryTerm from = createTerm("VersionedPostFrom");
    GlossaryTerm to = createTerm("VersionedPostTo");
    long timestampBeforeUpdate = System.currentTimeMillis() - 1000;

    HttpResponse<String> response =
        postRelationResponse(from.getId(), to.getId(), "broader", RelationProvenance.IMPORTED);

    assertVersionedRelatedTermsChange(response, from.getVersion());
    assertVersionHistoryContainsRelatedTermsChange(from.getId());
    assertUpdateChangeEvent(from.getId(), timestampBeforeUpdate);
  }

  @Test
  void putChangesRelationTypeBidirectionally() throws Exception {
    GlossaryTerm from = createTerm("ChangeFrom");
    GlossaryTerm to = createTerm("ChangeTo");

    postRelation(from.getId(), to.getId(), "broader", RelationProvenance.MANUAL);
    putRelation(from.getId(), to.getId(), "narrower");

    TermRelation fromEdge = findEdge(from, to.getId());
    assertNotNull(fromEdge, "Relation should still exist after PUT");
    assertEquals(
        "narrower", fromEdge.getRelationType(), "Relation type should be changed to narrower");

    // The inverse must be reflected on the other side: to sees 'broader' back to from
    GlossaryTerm reloadedTo =
        client.glossaryTerms().getByName(to.getFullyQualifiedName(), "relatedTerms");
    TermRelation inverse = firstEdgeTo(reloadedTo, from.getId());
    assertNotNull(inverse, "Inverse relation should exist on the target term");
    assertEquals("broader", inverse.getRelationType(), "Inverse of narrower should be broader");
  }

  @Test
  void putRelationCreatesVersionAndFieldChange() throws Exception {
    GlossaryTerm to = createTerm("VersionedPutTo");
    GlossaryTerm from = createTerm("VersionedPutFrom", to);

    HttpResponse<String> response = putRelationResponse(from.getId(), to.getId(), "broader");

    assertVersionedRelatedTermsChange(response, from.getVersion());
  }

  @Test
  void deleteRelationCreatesVersionAndFieldChange() throws Exception {
    GlossaryTerm to = createTerm("VersionedDeleteTo");
    GlossaryTerm from = createTerm("VersionedDeleteFrom", to);

    HttpResponse<String> response = deleteRelationResponse(from.getId(), to.getId(), "relatedTo");

    assertVersionedRelatedTermsChange(response, from.getVersion());
    assertNull(findEdge(from, to.getId()), "the relation should be absent after versioned DELETE");
  }

  @Test
  void putOnNonexistentRelationReturns404() throws Exception {
    GlossaryTerm from = createTerm("MissingFrom");
    GlossaryTerm to = createTerm("MissingTo");

    int status = putRelationRaw(from.getId(), to.getId(), "narrower");
    assertEquals(404, status, "PUT on a nonexistent relation should return 404");
  }

  @Test
  void updateByStableIdPreservesIdentityAndAuditMetadata() throws Exception {
    GlossaryTerm from = createTerm("StableUpdateFrom");
    GlossaryTerm to = createTerm("StableUpdateTo");
    postRelation(from.getId(), to.getId(), "broader", RelationProvenance.MANUAL);
    TermRelation original = findEdge(from, to.getId(), "broader");
    assertNotNull(original);

    HttpResponse<String> response =
        updateRelationById(
            from.getId(),
            original.getId(),
            new UpdateTermRelation()
                .withRelationType("narrower")
                .withProvenance(RelationProvenance.IMPORTED)
                .withStatus(EntityStatus.APPROVED));

    assertVersionedRelatedTermsChange(response, from.getVersion());
    TermRelation updated = findEdge(from, to.getId(), "narrower");
    assertEquals(original.getId(), updated.getId());
    assertEquals(original.getCreatedAt(), updated.getCreatedAt());
    assertEquals(original.getCreatedBy(), updated.getCreatedBy());
    assertEquals(RelationProvenance.IMPORTED, updated.getProvenance());
    assertEquals(EntityStatus.APPROVED, updated.getStatus());
    TermRelation inverse = findEdge(to, from.getId(), "broader");
    assertEquals(original.getId(), inverse.getId());
  }

  @Test
  void partialStableIdUpdatePreservesOmittedFields() throws Exception {
    GlossaryTerm from = createTerm("PartialUpdateFrom");
    GlossaryTerm to = createTerm("PartialUpdateTo");
    postRelation(from.getId(), to.getId(), "broader", RelationProvenance.IMPORTED);
    TermRelation original = findEdge(from, to.getId(), "broader");
    assertNotNull(original);

    HttpResponse<String> response =
        updateRelationById(
            from.getId(),
            original.getId(),
            new UpdateTermRelation().withStatus(EntityStatus.APPROVED));

    assertVersionedRelatedTermsChange(response, from.getVersion());
    TermRelation updated = findEdge(from, to.getId(), "broader");
    assertEquals(original.getId(), updated.getId());
    assertEquals(RelationProvenance.IMPORTED, updated.getProvenance());
    assertEquals(EntityStatus.APPROVED, updated.getStatus());
  }

  @Test
  void ontologyEdgeKeepsAuthoredDirectionThroughTargetEdits(TestNamespace ns) throws Exception {
    RelationshipType directed =
        RelationshipTypeTestSupport.createType(
            RelationshipTypeTestSupport.relationTypeName(ns, "produces"), null);
    RelationshipType producedBy =
        RelationshipTypeTestSupport.createType(
            RelationshipTypeTestSupport.relationTypeName(ns, "producedBy"), null);
    RelationshipType oneWay =
        RelationshipTypeTestSupport.createType(
            RelationshipTypeTestSupport.relationTypeName(ns, "makes"), producedBy.getName());
    String messagingService = MessagingServiceTestFactory.createKafka(ns).getFullyQualifiedName();
    try {
      String type = directed.getName();
      assertDirectionSurvivesTargetEdits(ns, messagingService, type, type, true);
      assertDirectionSurvivesTargetEdits(ns, messagingService, type, type, false);
      // A one-way inverse authored from the higher id is stored as the inverse the target sees.
      assertDirectionSurvivesTargetEdits(
          ns, messagingService, oneWay.getName(), producedBy.getName(), true);
      assertDirectionSurvivesUnrelatedTargetEdit(ns, messagingService, type);
    } finally {
      RelationshipTypeTestSupport.deleteType(oneWay.getId(), true);
      RelationshipTypeTestSupport.deleteType(producedBy.getId(), true);
      RelationshipTypeTestSupport.deleteType(directed.getId(), true);
    }
  }

  @Test
  void restoredRelationSkipsCardinalityAndKeepsStoredMetadata(TestNamespace ns) throws Exception {
    String type = RelationshipTypeTestSupport.relationTypeName(ns, "capped");
    var request = RelationshipTypeTestSupport.typeRequest(type, null);
    request.set("cardinality", MAPPER.createObjectNode().put("sourceMax", 1));
    var created =
        RelationshipTypeTestSupport.send(
            "POST", RelationshipTypeTestSupport.TYPES, request.toString());
    assertEquals(201, created.status(), created.message());
    UUID typeId = RelationshipTypeTestSupport.asType(created).getId();
    try {
      GlossaryTerm a = createTerm("CappedA");
      GlossaryTerm b = createTerm("CappedB");
      GlossaryTerm c = createTerm("CappedC");
      postRelation(b.getId(), c.getId(), type, RelationProvenance.MANUAL);
      postRelation(a.getId(), b.getId(), type, RelationProvenance.IMPORTED);
      // Approving the incoming relation from B is an edit, not a second outgoing
      // relation, so sourceMax=1 must not reject it.
      TermRelation incoming = findEdge(b, a.getId(), type);
      HttpResponse<String> unprocess =
          updateRelationById(
              b.getId(),
              incoming.getId(),
              new UpdateTermRelation().withStatus(EntityStatus.UNPROCESSED));
      assertEquals(200, unprocess.statusCode(), unprocess.body());
      assertEquals(EntityStatus.UNPROCESSED, findEdge(b, a.getId(), type).getStatus());
      // An update carrying the relation id but omitting status and provenance keeps
      // the stored values instead of resetting them to the prepare-time defaults. It is
      // sent by another user so it is not merged into the earlier same-session edits.
      OpenMetadataClient otherUser = SdkClients.botClient();
      GlossaryTerm fetched =
          otherUser.glossaryTerms().getByName(b.getFullyQualifiedName(), "relatedTerms");
      fetched.getRelatedTerms().stream()
          .filter(relation -> a.getId().equals(relation.getTerm().getId()))
          .forEach(
              relation -> {
                relation.setStatus(null);
                relation.setProvenance(null);
              });
      otherUser.glossaryTerms().update(b.getId().toString(), fetched);
      TermRelation kept = findEdge(b, a.getId(), type);
      assertEquals(EntityStatus.UNPROCESSED, kept.getStatus());
      assertEquals(RelationProvenance.IMPORTED, kept.getProvenance());
      HttpResponse<String> approval =
          updateRelationById(
              b.getId(),
              incoming.getId(),
              new UpdateTermRelation().withStatus(EntityStatus.APPROVED));
      assertEquals(200, approval.statusCode(), approval.body());
      assertEquals(EntityStatus.APPROVED, findEdge(b, a.getId(), type).getStatus());
      // Same omitted-field update after approval: APPROVED must also survive, where
      // the prepare-time default would reset it to UNPROCESSED.
      GlossaryTerm refetched =
          otherUser.glossaryTerms().getByName(b.getFullyQualifiedName(), "relatedTerms");
      refetched.getRelatedTerms().stream()
          .filter(relation -> a.getId().equals(relation.getTerm().getId()))
          .forEach(
              relation -> {
                relation.setStatus(null);
                relation.setProvenance(null);
              });
      otherUser.glossaryTerms().update(b.getId().toString(), refetched);
      TermRelation keptApproved = findEdge(b, a.getId(), type);
      assertEquals(EntityStatus.APPROVED, keptApproved.getStatus());
      assertEquals(RelationProvenance.IMPORTED, keptApproved.getProvenance());
      // An explicit provenance still wins over the stored one, while the omitted
      // status keeps the stored APPROVED.
      GlossaryTerm explicit =
          otherUser.glossaryTerms().getByName(b.getFullyQualifiedName(), "relatedTerms");
      explicit.getRelatedTerms().stream()
          .filter(relation -> a.getId().equals(relation.getTerm().getId()))
          .forEach(
              relation -> {
                relation.setStatus(null);
                relation.setProvenance(RelationProvenance.MANUAL);
              });
      otherUser.glossaryTerms().update(b.getId().toString(), explicit);
      TermRelation explicitManual = findEdge(b, a.getId(), type);
      assertEquals(EntityStatus.APPROVED, explicitManual.getStatus());
      assertEquals(RelationProvenance.MANUAL, explicitManual.getProvenance());
      // Restoring an outgoing relation while adding a genuinely new one of the same
      // type still exceeds sourceMax=1.
      GlossaryTerm d = createTerm("CappedD");
      GlossaryTerm e = createTerm("CappedE");
      GlossaryTerm f = createTerm("CappedF");
      postRelation(d.getId(), e.getId(), type, RelationProvenance.MANUAL);
      GlossaryTerm fetchedD =
          otherUser.glossaryTerms().getByName(d.getFullyQualifiedName(), "relatedTerms");
      fetchedD.getRelatedTerms().forEach(relation -> relation.setStatus(EntityStatus.UNPROCESSED));
      fetchedD
          .getRelatedTerms()
          .add(
              new TermRelation()
                  .withTerm(f.getEntityReference())
                  .withRelationType(type)
                  .withProvenance(RelationProvenance.MANUAL)
                  .withStatus(EntityStatus.APPROVED));
      InvalidRequestException capped =
          assertThrows(
              InvalidRequestException.class,
              () -> otherUser.glossaryTerms().update(d.getId().toString(), fetchedD));
      assertTrue(capped.getMessage().contains("exceeds source cardinality"), capped.getMessage());
    } finally {
      RelationshipTypeTestSupport.deleteType(typeId, true);
    }
  }

  @Test
  void deleteByStableIdLeavesOtherRelationshipTypesUntouched() throws Exception {
    GlossaryTerm from = createTerm("StableDeleteFrom");
    GlossaryTerm to = createTerm("StableDeleteTo");
    postRelation(from.getId(), to.getId(), "broader", RelationProvenance.MANUAL);
    postRelation(from.getId(), to.getId(), "synonym", RelationProvenance.MANUAL);
    TermRelation broader = findEdge(from, to.getId(), "broader");
    GlossaryTerm beforeDelete =
        client.glossaryTerms().getByName(from.getFullyQualifiedName(), "relatedTerms");
    assertNotNull(broader);

    HttpResponse<String> response = deleteRelationById(from.getId(), broader.getId());

    assertVersionedRelatedTermsChange(response, beforeDelete.getVersion());
    assertNull(findEdge(from, to.getId(), "broader"));
    assertNotNull(findEdge(from, to.getId(), "synonym"));
  }

  @Test
  void emptyStableIdUpdateIsRejected() throws Exception {
    GlossaryTerm from = createTerm("EmptyUpdateFrom");
    GlossaryTerm to = createTerm("EmptyUpdateTo");
    postRelation(from.getId(), to.getId(), "broader", RelationProvenance.MANUAL);
    TermRelation relation = findEdge(from, to.getId(), "broader");
    assertNotNull(relation);

    HttpResponse<String> response =
        updateRelationById(from.getId(), relation.getId(), new UpdateTermRelation());

    assertEquals(400, response.statusCode(), response.body());
  }

  @Test
  void relationGraphReportsNodeAndEdgeTruncation() throws Exception {
    GlossaryTerm root = createTerm("SliceRoot");
    GlossaryTerm first = createTerm("SliceFirst");
    GlossaryTerm second = createTerm("SliceSecond");
    GlossaryTerm third = createTerm("SliceThird");
    postRelation(root.getId(), first.getId(), "relatedTo", RelationProvenance.MANUAL);
    postRelation(root.getId(), second.getId(), "relatedTo", RelationProvenance.MANUAL);
    postRelation(root.getId(), third.getId(), "relatedTo", RelationProvenance.MANUAL);

    GlossaryTermRelationGraph nodeBounded = relationGraph(root.getId(), 2, 10);
    GlossaryTermRelationGraph edgeBounded = relationGraph(root.getId(), 10, 1);

    assertTrue(nodeBounded.getTruncated());
    assertEquals(OntologyGraphTruncationReason.NODE_LIMIT, nodeBounded.getTruncationReason());
    assertEquals(2, nodeBounded.getNodes().size());
    assertTrue(edgeBounded.getTruncated());
    assertEquals(OntologyGraphTruncationReason.EDGE_LIMIT, edgeBounded.getTruncationReason());
    assertEquals(1, edgeBounded.getEdges().size());
  }

  @Test
  void pagesOneHopWithoutDroppingRelationsOrLoadingTheNextHop() throws Exception {
    GlossaryTerm root = createTerm("PagedRoot");
    GlossaryTerm a = createTerm("PagedA");
    GlossaryTerm b = createTerm("PagedB");
    GlossaryTerm c = createTerm("PagedC");
    postRelation(root.getId(), a.getId(), "relatedTo", RelationProvenance.MANUAL);
    postRelation(root.getId(), b.getId(), "relatedTo", RelationProvenance.MANUAL);
    postRelation(a.getId(), c.getId(), "relatedTo", RelationProvenance.MANUAL);
    assertOneHopPages(root.getId(), c.getId());
  }

  private static String oneHopPath(UUID root) {
    return "/v1/glossaryTerms/"
        + root
        + "/relationsGraph?includeHierarchy=true&nodeLimit=2&edgeLimit=1";
  }

  private void assertOneHopPages(UUID rootId, UUID excludedId) throws Exception {
    String path = SdkClients.getServerUrl() + oneHopPath(rootId);
    GlossaryTermRelationGraph first = graphPage(path);
    assertEquals(1, first.getNextEdgeOffset());
    GlossaryTermRelationGraph second = graphPage(path + "&edgeOffset=" + first.getNextEdgeOffset());
    assertFalse(second.getTruncated());
    assertEquals(
        2,
        Set.of(first.getEdges().getFirst().getId(), second.getEdges().getFirst().getId()).size());
    for (GlossaryTermRelationGraph page : List.of(first, second)) {
      assertEquals(2, page.getNodes().size());
      assertTrue(page.getNodes().stream().anyMatch(n -> rootId.equals(n.getId())));
      assertFalse(page.getNodes().stream().anyMatch(n -> excludedId.equals(n.getId())));
    }
  }

  @Test
  void glossaryPagesAdvanceByTermCursor() throws Exception {
    createTerm("First");
    createTerm("Second");
    String glossaryPath =
        SdkClients.getServerUrl()
            + "/v1/glossaryTerms/relationsGraph?glossary="
            + glossary.getId()
            + "&limit=1";
    GlossaryTermRelationGraph slice = graphPage(glossaryPath);
    assertNotNull(slice.getPaging().getAfter());
    assertEquals(2, slice.getPaging().getTotal());
    GlossaryTermRelationGraph next =
        graphPage(
            glossaryPath
                + "&after="
                + URLEncoder.encode(slice.getPaging().getAfter(), StandardCharsets.UTF_8));
    assertFalse(slice.getNodes().getFirst().getId().equals(next.getNodes().getFirst().getId()));
  }

  @Test
  void relationPagingCountsOnlyReadableEdges(TestNamespace ns) throws Exception {
    GlossaryTerm root = createTerm("ReadableRoot");
    OpenMetadataClient reader =
        DenyPolicyPrincipals.clientDeniedWhen(
            ns, "glossaryTerm", MetadataOperation.VIEW_ALL, "matchAnyTag('PII.Sensitive')");
    addHiddenNeighbors(root);
    String path = oneHopPath(root.getId());
    assertTrue(graphPage(SdkClients.getServerUrl() + path).getTruncated());
    assertNoReadableEdges(readableGraph(reader, path));
    GlossaryTerm a = createTerm("VisibleA");
    GlossaryTerm b = createTerm("VisibleB");
    postRelation(root.getId(), a.getId(), "relatedTo", RelationProvenance.MANUAL);
    postRelation(root.getId(), b.getId(), "relatedTo", RelationProvenance.MANUAL);
    assertReadablePages(reader, path, Set.of(a.getId(), b.getId()));
  }

  private void addHiddenNeighbors(GlossaryTerm root) throws Exception {
    TagLabel sensitive =
        new TagLabel()
            .withTagFQN("PII.Sensitive")
            .withSource(TagLabel.TagSource.CLASSIFICATION)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);
    for (String name : List.of("HiddenA", "HiddenB")) {
      GlossaryTerm hidden =
          client
              .glossaryTerms()
              .create(
                  new CreateGlossaryTerm()
                      .withName(name)
                      .withDescription(name)
                      .withGlossary(glossary.getFullyQualifiedName())
                      .withTags(List.of(sensitive)));
      postRelation(root.getId(), hidden.getId(), "relatedTo", RelationProvenance.MANUAL);
    }
  }

  private static void assertNoReadableEdges(GlossaryTermRelationGraph empty) {
    assertEquals(1, empty.getNodes().size());
    assertTrue(empty.getEdges().isEmpty());
    assertFalse(empty.getTruncated());
    assertEquals(OntologyGraphTruncationReason.NONE, empty.getTruncationReason());
    assertNull(empty.getNextEdgeOffset());
  }

  private void assertReadablePages(OpenMetadataClient reader, String path, Set<UUID> expected) {
    GlossaryTermRelationGraph first = readableGraph(reader, path);
    assertEquals(1, first.getNextEdgeOffset());
    assertTrue(first.getTruncated());
    GlossaryTermRelationGraph last = readableGraph(reader, path + "&edgeOffset=1");
    assertEquals(1, first.getEdges().size());
    assertEquals(1, last.getEdges().size());
    assertEquals(
        expected, Set.of(first.getNodes().getLast().getId(), last.getNodes().getLast().getId()));
    assertFalse(last.getTruncated());
    assertNull(last.getNextEdgeOffset());
  }

  private GlossaryTermRelationGraph readableGraph(OpenMetadataClient reader, String path) {
    return reader
        .getHttpClient()
        .execute(HttpMethod.GET, path, null, GlossaryTermRelationGraph.class);
  }

  @Test
  void hierarchyPageIncludesParentWithoutLoadingSiblings() throws Exception {
    GlossaryTerm parent = createTerm("HierarchyRoot");
    GlossaryTerm child = createChildTerm(parent);
    GlossaryTermRelationGraph page =
        graphPage(
            SdkClients.getServerUrl()
                + "/v1/glossaryTerms/"
                + child.getId()
                + "/relationsGraph?includeHierarchy=true");
    assertEquals(2, page.getNodes().size());
    assertTrue(
        page.getNodes().stream().allMatch(node -> glossary.getId().equals(node.getGlossaryId())));
    assertEquals("parentOf", page.getEdges().getFirst().getRelationType());
    assertEquals(parent.getId(), page.getEdges().getFirst().getFrom());
    assertEquals(child.getId(), page.getEdges().getFirst().getTo());
  }

  private GlossaryTerm createChildTerm(GlossaryTerm parent) throws Exception {
    return client
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName("Child")
                .withDescription("Child")
                .withParent(parent.getFullyQualifiedName())
                .withGlossary(glossary.getFullyQualifiedName()));
  }

  private GlossaryTermRelationGraph graphPage(String path) throws Exception {
    HttpResponse<String> response = send("GET", path, "");
    assertEquals(200, response.statusCode(), response.body());
    return MAPPER.readValue(response.body(), GlossaryTermRelationGraph.class);
  }

  @Test
  void customInverseRelationTypesPreserveCorrectPerspective() throws Exception {
    GlossaryTerm termA = createTerm("InvA");
    GlossaryTerm termB = createTerm("InvB");
    GlossaryTerm termC = createTerm("InvC");

    postRelation(termA.getId(), termB.getId(), "narrower", RelationProvenance.MANUAL);
    postRelation(termA.getId(), termC.getId(), "narrower", RelationProvenance.MANUAL);

    GlossaryTerm reloadedA =
        client.glossaryTerms().getByName(termA.getFullyQualifiedName(), "relatedTerms");
    TermRelation aToB = firstEdgeTo(reloadedA, termB.getId());
    TermRelation aToC = firstEdgeTo(reloadedA, termC.getId());
    assertNotNull(aToB, "A should have relation to B");
    assertNotNull(aToC, "A should have relation to C");
    assertEquals("narrower", aToB.getRelationType(), "A should see 'narrower' toward B");
    assertEquals("narrower", aToC.getRelationType(), "A should see 'narrower' toward C");

    GlossaryTerm reloadedB =
        client.glossaryTerms().getByName(termB.getFullyQualifiedName(), "relatedTerms");
    TermRelation bToA = firstEdgeTo(reloadedB, termA.getId());
    assertNotNull(bToA, "B should have inverse relation to A");
    assertEquals("broader", bToA.getRelationType(), "B should see inverse 'broader' toward A");

    GlossaryTerm reloadedC =
        client.glossaryTerms().getByName(termC.getFullyQualifiedName(), "relatedTerms");
    TermRelation cToA = firstEdgeTo(reloadedC, termA.getId());
    assertNotNull(cToA, "C should have inverse relation to A");
    assertEquals("broader", cToA.getRelationType(), "C should see inverse 'broader' toward A");
  }

  @Test
  void addTermRelationDetectsDuplicateAcrossInverse() throws Exception {
    GlossaryTerm termA = createTerm("DupInvA");
    GlossaryTerm termB = createTerm("DupInvB");

    postRelation(termA.getId(), termB.getId(), "narrower", RelationProvenance.MANUAL);

    GlossaryTerm reloadedB =
        client.glossaryTerms().getByName(termB.getFullyQualifiedName(), "relatedTerms");
    TermRelation bToA = firstEdgeTo(reloadedB, termA.getId());
    assertNotNull(bToA, "B should see A via inverse");
    assertEquals("broader", bToA.getRelationType());

    HttpResponse<String> duplicateResponse =
        postRelationResponse(termB.getId(), termA.getId(), "broader", RelationProvenance.MANUAL);
    assertTrue(
        duplicateResponse.statusCode() >= 200 && duplicateResponse.statusCode() < 300,
        "Duplicate-via-inverse POST should not fail: " + duplicateResponse.body());

    GlossaryTerm reReloadedB =
        client.glossaryTerms().getByName(termB.getFullyQualifiedName(), "relatedTerms");
    long countBtoA =
        reReloadedB.getRelatedTerms() == null
            ? 0
            : reReloadedB.getRelatedTerms().stream()
                .filter(r -> r.getTerm() != null && termA.getId().equals(r.getTerm().getId()))
                .count();
    assertEquals(1, countBtoA, "B should have exactly one relation to A, not a duplicate");
  }

  private GlossaryTerm createTerm(String prefix) throws Exception {
    String name = prefix + "_" + UUID.randomUUID().toString().substring(0, 8);
    return client
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName(name)
                .withDescription(name)
                .withGlossary(glossary.getFullyQualifiedName()));
  }

  private GlossaryTerm createTerm(String prefix, GlossaryTerm relatedTerm) throws Exception {
    String name = prefix + "_" + UUID.randomUUID().toString().substring(0, 8);
    return client
        .glossaryTerms()
        .create(
            new CreateGlossaryTerm()
                .withName(name)
                .withDescription(name)
                .withGlossary(glossary.getFullyQualifiedName())
                .withRelatedTerms(List.of(relatedTerm.getFullyQualifiedName())));
  }

  /**
   * Authors a relation, approves it by id from the target term, then edits it there without an id:
   * the ontology edge keeps the authored direction throughout. When the target sees another type
   * it sees the inverse, so the edge reads from the target (e.g. a one-way inverse). The ontology
   * data graph only draws relations between terms that tag an asset, so both tag a topic.
   */
  private void assertDirectionSurvivesTargetEdits(
      TestNamespace ns,
      String messagingService,
      String authoredType,
      String targetType,
      boolean authoredFromHigherId)
      throws Exception {
    GlossaryTerm first = createTerm("Authored");
    GlossaryTerm second = createTerm("Authored");
    boolean firstIsHigher = first.getId().compareTo(second.getId()) > 0;
    GlossaryTerm source = firstIsHigher == authoredFromHigherId ? first : second;
    GlossaryTerm target = source == first ? second : first;
    boolean targetSeesInverse = !authoredType.equals(targetType);
    GlossaryTerm edgeFrom = targetSeesInverse ? target : source;
    GlossaryTerm edgeTo = targetSeesInverse ? source : target;
    OntologyResourceIT.taggedTopic(ns, messagingService, source);
    OntologyResourceIT.taggedTopic(ns, messagingService, target);
    postRelation(source.getId(), target.getId(), authoredType, RelationProvenance.MANUAL);
    try {
      assertOntologyEdge(edgeFrom, edgeTo, targetType, "as authored");
      TermRelation incoming = findEdge(target, source.getId(), targetType);
      assertNotEquals(EntityStatus.APPROVED, incoming.getStatus());
      HttpResponse<String> response =
          updateRelationById(
              target.getId(),
              incoming.getId(),
              new UpdateTermRelation().withStatus(EntityStatus.APPROVED));
      assertEquals(200, response.statusCode(), response.body());
      assertOntologyEdge(edgeFrom, edgeTo, targetType, "after the target term approved it");
      TermRelation returned = editWithoutIdFromTarget(target, source, targetType);
      assertOntologyEdge(edgeFrom, edgeTo, targetType, "after an id-less edit from the target");
      // The response carries the restored row's id and audit fields, not a regenerated id.
      assertEquals(incoming.getId(), returned.getId());
      assertEquals(incoming.getCreatedBy(), returned.getCreatedBy());
      assertEquals(incoming.getCreatedAt(), returned.getCreatedAt());
      assertEquals(RelationProvenance.IMPORTED, returned.getProvenance());
    } finally {
      deleteRelationResponse(source.getId(), target.getId(), authoredType);
    }
  }

  /**
   * An unrelated edit to the target term merged into an earlier same-session edit presents the
   * relation as added only; it must still restore the stored row instead of re-authoring the
   * relation from the target and reversing the edge.
   */
  private void assertDirectionSurvivesUnrelatedTargetEdit(
      TestNamespace ns, String messagingService, String type) throws Exception {
    GlossaryTerm first = createTerm("Authored");
    GlossaryTerm second = createTerm("Authored");
    GlossaryTerm source = first.getId().compareTo(second.getId()) > 0 ? first : second;
    GlossaryTerm target = source == first ? second : first;
    OntologyResourceIT.taggedTopic(ns, messagingService, source);
    OntologyResourceIT.taggedTopic(ns, messagingService, target);
    patchDescription(target, "before the relation was authored");
    postRelation(source.getId(), target.getId(), type, RelationProvenance.MANUAL);
    try {
      assertOntologyEdge(source, target, type, "as authored");
      TermRelation incoming = findEdge(target, source.getId(), type);
      patchDescription(target, "after the relation was authored");
      assertOntologyEdge(source, target, type, "after an unrelated edit to the target term");
      assertEquals(incoming.getId(), findEdge(target, source.getId(), type).getId());
    } finally {
      deleteRelationResponse(source.getId(), target.getId(), type);
    }
  }

  private void patchDescription(GlossaryTerm term, String description) {
    GlossaryTerm fetched =
        client.glossaryTerms().getByName(term.getFullyQualifiedName(), "relatedTerms");
    fetched.setDescription(description);
    client.glossaryTerms().update(term.getId().toString(), fetched);
  }

  private TermRelation editWithoutIdFromTarget(
      GlossaryTerm target, GlossaryTerm source, String type) throws Exception {
    GlossaryTerm fetched =
        client.glossaryTerms().getByName(target.getFullyQualifiedName(), "relatedTerms");
    fetched.setRelatedTerms(
        List.of(
            new TermRelation()
                .withTerm(source.getEntityReference())
                .withRelationType(type)
                .withProvenance(RelationProvenance.IMPORTED)
                .withStatus(EntityStatus.APPROVED)));
    GlossaryTerm updated = client.glossaryTerms().update(target.getId().toString(), fetched);
    return updated.getRelatedTerms().stream()
        .filter(relation -> relation.getTerm().getId().equals(source.getId()))
        .findFirst()
        .orElseThrow();
  }

  private void assertOntologyEdge(
      GlossaryTerm source, GlossaryTerm target, String type, String when) {
    Set<UUID> endpoints = Set.of(source.getId(), target.getId());
    GlossaryTermRelationGraphEdge edge =
        await("ontology " + type + " edge " + when)
            .atMost(Duration.ofSeconds(60))
            .pollInterval(Duration.ofSeconds(1))
            .until(() -> ontologyEdge(type, endpoints), Optional::isPresent)
            .orElseThrow();
    assertEquals(source.getId(), edge.getFrom(), "edge must start at the expected term " + when);
    assertEquals(target.getId(), edge.getTo(), "edge must end at the target term " + when);
  }

  private Optional<GlossaryTermRelationGraphEdge> ontologyEdge(String type, Set<UUID> endpoints) {
    return client
        .glossaryTerms()
        .ontologyData(glossary.getFullyQualifiedName(), 12, 0, 1)
        .getEdges()
        .stream()
        .filter(e -> type.equals(e.getRelationType()))
        .filter(e -> endpoints.equals(Set.of(e.getFrom(), e.getTo())))
        .findFirst();
  }

  private static TermRelation buildBody(UUID toId, String relationType, RelationProvenance prov) {
    TermRelation termRelation =
        new TermRelation()
            .withTerm(new EntityReference().withId(toId).withType("glossaryTerm"))
            .withRelationType(relationType);
    if (prov != null) {
      termRelation.withProvenance(prov);
    }
    return termRelation;
  }

  private void postRelation(UUID fromId, UUID toId, String type, RelationProvenance prov)
      throws Exception {
    HttpResponse<String> response = postRelationResponse(fromId, toId, type, prov);
    assertTrue(
        response.statusCode() >= 200 && response.statusCode() < 300,
        "POST relation should succeed, got " + response.statusCode() + ": " + response.body());
  }

  private HttpResponse<String> postRelationResponse(
      UUID fromId, UUID toId, String type, RelationProvenance prov) throws Exception {
    String url = SdkClients.getServerUrl() + "/v1/glossaryTerms/" + fromId + "/relations";
    return send("POST", url, MAPPER.writeValueAsString(buildBody(toId, type, prov)));
  }

  private void putRelation(UUID fromId, UUID toId, String type) throws Exception {
    assertEquals(200, putRelationRaw(fromId, toId, type), "PUT relation should succeed");
  }

  private int putRelationRaw(UUID fromId, UUID toId, String type) throws Exception {
    return putRelationResponse(fromId, toId, type).statusCode();
  }

  private HttpResponse<String> putRelationResponse(UUID fromId, UUID toId, String type)
      throws Exception {
    String url = SdkClients.getServerUrl() + "/v1/glossaryTerms/" + fromId + "/relations/" + toId;
    return send("PUT", url, MAPPER.writeValueAsString(buildBody(toId, type, null)));
  }

  private HttpResponse<String> deleteRelationResponse(UUID fromId, UUID toId, String type)
      throws Exception {
    String url =
        SdkClients.getServerUrl()
            + "/v1/glossaryTerms/"
            + fromId
            + "/relations/"
            + toId
            + "?relationType="
            + type;
    return send("DELETE", url, "");
  }

  private HttpResponse<String> updateRelationById(
      UUID termId, UUID relationshipId, UpdateTermRelation update) throws Exception {
    String url =
        SdkClients.getServerUrl()
            + "/v1/glossaryTerms/"
            + termId
            + "/relations/id/"
            + relationshipId;
    return send("PUT", url, MAPPER.writeValueAsString(update));
  }

  private HttpResponse<String> deleteRelationById(UUID termId, UUID relationshipId)
      throws Exception {
    String url =
        SdkClients.getServerUrl()
            + "/v1/glossaryTerms/"
            + termId
            + "/relations/id/"
            + relationshipId;
    return send("DELETE", url, "");
  }

  private GlossaryTermRelationGraph relationGraph(UUID termId, int nodeLimit, int edgeLimit)
      throws Exception {
    String url =
        SdkClients.getServerUrl()
            + "/v1/glossaryTerms/"
            + termId
            + "/relationsGraph?depth=1&nodeLimit="
            + nodeLimit
            + "&edgeLimit="
            + edgeLimit;
    HttpResponse<String> response = send("GET", url, "");
    assertEquals(200, response.statusCode(), response.body());
    return MAPPER.readValue(response.body(), GlossaryTermRelationGraph.class);
  }

  private HttpResponse<String> send(String method, String url, String body) throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder()
            .uri(URI.create(url))
            .header("Authorization", "Bearer " + SdkClients.getAdminToken())
            .header("Content-Type", "application/json")
            .method(method, HttpRequest.BodyPublishers.ofString(body))
            .build();
    return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
  }

  private TermRelation findEdge(GlossaryTerm from, UUID toId) throws Exception {
    GlossaryTerm reloaded =
        client.glossaryTerms().getByName(from.getFullyQualifiedName(), "relatedTerms");
    return firstEdgeTo(reloaded, toId);
  }

  private TermRelation findEdge(GlossaryTerm from, UUID toId, String relationType)
      throws Exception {
    GlossaryTerm reloaded =
        client.glossaryTerms().getByName(from.getFullyQualifiedName(), "relatedTerms");
    return firstEdgeTo(reloaded, toId, relationType);
  }

  private static TermRelation firstEdgeTo(GlossaryTerm term, UUID toId) {
    TermRelation result = null;
    if (term.getRelatedTerms() != null) {
      for (TermRelation relation : term.getRelatedTerms()) {
        if (relation.getTerm() != null && toId.equals(relation.getTerm().getId())) {
          result = relation;
          break;
        }
      }
    }
    return result;
  }

  private static TermRelation firstEdgeTo(GlossaryTerm term, UUID toId, String relationType) {
    TermRelation result = null;
    if (term.getRelatedTerms() != null) {
      for (TermRelation relation : term.getRelatedTerms()) {
        boolean hasTarget = relation.getTerm() != null && toId.equals(relation.getTerm().getId());
        if (hasTarget && relationType.equals(relation.getRelationType())) {
          result = relation;
          break;
        }
      }
    }
    return result;
  }

  private static void assertVersionedRelatedTermsChange(
      HttpResponse<String> response, Double originalVersion) throws Exception {
    assertEquals(200, response.statusCode(), response.body());
    JsonNode updated = MAPPER.readTree(response.body());
    assertTrue(
        updated.path("version").asDouble() > originalVersion,
        "the relation mutation must increment the term version: " + response.body());
    JsonNode changeDescription = updated.path("changeDescription");
    assertTrue(
        containsFieldChange(changeDescription, "fieldsAdded", "relatedTerms")
            || containsFieldChange(changeDescription, "fieldsDeleted", "relatedTerms")
            || containsFieldChange(changeDescription, "fieldsUpdated", "relatedTerms"),
        "the response must record a relatedTerms field change: " + response.body());
  }

  private static boolean containsFieldChange(
      JsonNode changeDescription, String changeType, String fieldName) {
    for (JsonNode fieldChange : changeDescription.path(changeType)) {
      if (fieldName.equals(fieldChange.path("name").asText())) {
        return true;
      }
    }
    return false;
  }

  private void assertUpdateChangeEvent(UUID entityId, long timestamp) {
    String url =
        SdkClients.getServerUrl() + "/v1/events?entityUpdated=glossaryTerm&timestamp=" + timestamp;
    await("glossaryTerm update ChangeEvent for " + entityId)
        .atMost(Duration.ofSeconds(10))
        .pollInterval(Duration.ofMillis(250))
        .until(() -> containsUpdateEvent(url, entityId));
  }

  private boolean containsUpdateEvent(String url, UUID entityId) throws Exception {
    HttpResponse<String> response = send("GET", url, "");
    assertEquals(200, response.statusCode(), response.body());
    boolean found = false;
    for (JsonNode event : MAPPER.readTree(response.body()).path("data")) {
      found = found || isUpdateEvent(event, entityId);
    }
    return found;
  }

  private static boolean isUpdateEvent(JsonNode event, UUID entityId) {
    return entityId.toString().equals(event.path("entityId").asText())
        && "entityUpdated".equals(event.path("eventType").asText());
  }

  private void assertVersionHistoryContainsRelatedTermsChange(UUID entityId) throws Exception {
    String url = SdkClients.getServerUrl() + "/v1/glossaryTerms/" + entityId + "/versions";
    HttpResponse<String> response = send("GET", url, "");
    assertEquals(200, response.statusCode(), response.body());
    JsonNode versions = MAPPER.readTree(response.body()).path("versions");
    assertTrue(versions.size() >= 2, "relation mutation must create a new history version");
    for (JsonNode version : versions) {
      JsonNode versionContent = version.isTextual() ? MAPPER.readTree(version.asText()) : version;
      JsonNode changeDescription = versionContent.path("changeDescription");
      if (containsFieldChange(changeDescription, "fieldsAdded", "relatedTerms")
          || containsFieldChange(changeDescription, "fieldsDeleted", "relatedTerms")
          || containsFieldChange(changeDescription, "fieldsUpdated", "relatedTerms")) {
        return;
      }
    }
    throw new AssertionError(
        "No relatedTerms field change found in version history for " + entityId);
  }
}
