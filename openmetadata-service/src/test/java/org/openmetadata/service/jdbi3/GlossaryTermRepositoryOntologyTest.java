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

package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.GlossaryTermRelationGraphEdge;
import org.openmetadata.schema.api.data.OntologyAssetCluster;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.RelationshipType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.RelationProvenance;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TermRelationMetadata;
import org.openmetadata.service.jdbi3.OntologyDAO.OntologyLineageRow;
import org.openmetadata.service.jdbi3.OntologyDAO.OntologyRelationRow;
import org.openmetadata.service.search.InheritedFieldEntitySearch.GlossaryTermAssetBucket;

class GlossaryTermRepositoryOntologyTest {

  @Test
  void storedTermLookupFallsBackToGlossaryForParentlessTerm() {
    Glossary glossary = new Glossary().withFullyQualifiedName("Ontology");
    GlossaryTerm parentless =
        term("Child").withGlossary(new EntityReference().withFullyQualifiedName("Ontology"));
    GlossaryTerm parent = term("Parent");

    assertEquals("Ontology", GlossaryTermRepository.storedTermBaseFqn(parentless, null, glossary));
    assertEquals("Ontology", GlossaryTermRepository.storedTermBaseFqn(parentless, null, null));
    assertEquals(
        "Ontology.Parent", GlossaryTermRepository.storedTermBaseFqn(parentless, parent, glossary));
    assertNull(GlossaryTermRepository.storedTermBaseFqn(parentless, new GlossaryTerm(), glossary));
  }

  @Test
  void excludesTermsWithoutAnAuthorizedAssetBucket() {
    GlossaryTerm visible = term("Visible");
    GlossaryTerm hidden = term("Hidden");
    GlossaryTermAssetBucket visibleBucket =
        new GlossaryTermAssetBucket(visible.getFullyQualifiedName(), 2, List.of());

    List<OntologyAssetCluster> clusters =
        GlossaryTermRepository.ontologyClusters(
            List.of(visible, hidden), Map.of(visible.getFullyQualifiedName(), visibleBucket));
    List<GlossaryTerm> visibleTerms =
        GlossaryTermRepository.visibleOntologyTerms(List.of(visible, hidden), clusters);

    assertEquals(1, clusters.size());
    assertEquals(visible.getId(), clusters.getFirst().getTerm().getId());
    assertEquals(2, clusters.getFirst().getAssetCount());
    assertEquals(List.of(visible), visibleTerms);
    assertEquals(
        List.of(visible.getId()),
        GlossaryTermRepository.visibleOntologySeedTermIds(List.of(visible, hidden), clusters));
  }

  @Test
  void includesConnectedTermsOutsideTheRankedSeedPageWithinTheBound() {
    GlossaryTerm firstSeed = term("FirstSeed");
    GlossaryTerm secondSeed = term("SecondSeed");
    GlossaryTerm firstContext = term("FirstContext");
    GlossaryTerm secondContext = term("SecondContext");
    List<OntologyRelationRow> relations =
        List.of(
            relation(firstSeed.getId(), secondSeed.getId(), Relationship.RELATED_TO),
            relation(firstSeed.getId(), firstContext.getId(), Relationship.RELATED_TO),
            relation(secondContext.getId(), secondSeed.getId(), Relationship.CONTAINS));

    assertEquals(
        List.of(firstContext.getId()),
        GlossaryTermRepository.connectedOntologyTermIds(
            List.of(firstSeed, secondSeed), relations, 1));
    assertEquals(
        List.of(firstContext.getId(), secondContext.getId()),
        GlossaryTermRepository.connectedOntologyTermIds(
            List.of(firstSeed, secondSeed), relations, 2));
  }

  @Test
  void mapsHierarchyAndObservedLineageIntoTheOntologyContract() {
    UUID parentId = UUID.randomUUID();
    UUID childId = UUID.randomUUID();
    OntologyRelationRow hierarchy = relation(parentId, childId, Relationship.CONTAINS);
    GlossaryTermRelationGraphEdge hierarchyEdge =
        GlossaryTermRepository.toOntologyParentEdge(hierarchy);

    assertNotNull(hierarchyEdge.getId());
    assertEquals(parentId, hierarchyEdge.getFrom());
    assertEquals(childId, hierarchyEdge.getTo());
    assertEquals("parentOf", hierarchyEdge.getRelationType());
    assertEquals(RelationProvenance.MANUAL, hierarchyEdge.getProvenance());
    assertEquals(EntityStatus.APPROVED, hierarchyEdge.getStatus());

    assertEquals(
        List.of(assetId(parentId), assetId(childId)),
        GlossaryTermRepository.ontologyAssetIds(
            List.of(cluster(parentId, parentId, childId), cluster(childId, childId))));
    assertEquals(
        parentId,
        GlossaryTermRepository.toOntologyLineageEdges(
                List.of(new OntologyLineageRow(parentId.toString(), childId.toString())))
            .getFirst()
            .getFromEntity());
    assertEquals(
        childId,
        GlossaryTermRepository.toOntologyLineageEdges(
                List.of(new OntologyLineageRow(parentId.toString(), childId.toString())))
            .getFirst()
            .getToEntity());
  }

  @Test
  void boundsAndDeduplicatesOntologyRelationCandidates() {
    UUID first = UUID.fromString("11111111-1111-1111-1111-111111111111");
    UUID second = UUID.fromString("22222222-2222-2222-2222-222222222222");
    UUID third = UUID.fromString("33333333-3333-3333-3333-333333333333");
    OntologyRelationRow duplicate = relation(first, second, Relationship.RELATED_TO);

    assertEquals(500, GlossaryTermRepository.ontologyRelationCandidateLimit(100));
    assertEquals(2500, GlossaryTermRepository.ontologyRelationCandidateLimit(500));
    assertEquals(
        List.of(duplicate, relation(third, first, Relationship.RELATED_TO)),
        GlossaryTermRepository.boundedOntologyRelations(
            List.of(duplicate),
            List.of(duplicate, relation(third, first, Relationship.RELATED_TO)),
            2));
  }

  @Test
  void skipsSemanticEdgesWithUnregisteredRelationshipTypes() {
    UUID from = UUID.randomUUID();
    UUID to = UUID.randomUUID();
    OntologyRelationRow relation = relation(from, to, Relationship.RELATED_TO);
    TermRelationMetadata metadata =
        new TermRelationMetadata()
            .withRelationType("relatedTo")
            .withProvenance(RelationProvenance.MANUAL)
            .withStatus(EntityStatus.APPROVED);

    assertTrue(
        GlossaryTermRepository.toOntologySemanticEdge(relation, metadata, null, false).isEmpty());

    RelationshipType relationshipType =
        new RelationshipType()
            .withId(UUID.randomUUID())
            .withName("relatedTo")
            .withFullyQualifiedName("relatedTo");
    var edge =
        GlossaryTermRepository.toOntologySemanticEdge(relation, metadata, relationshipType, true);

    assertTrue(edge.isPresent());
    assertEquals(from, edge.orElseThrow().getFrom());
    assertEquals(to, edge.orElseThrow().getTo());
    assertFalse(edge.orElseThrow().getRelationshipType().getId().toString().isBlank());
  }

  @Test
  void restoresAuthoredDirectionForDirectedTypeWithoutInverse() {
    UUID authoredSource = UUID.fromString("22222222-2222-2222-2222-222222222222");
    UUID authoredTarget = UUID.fromString("11111111-1111-1111-1111-111111111111");
    OntologyRelationRow stored = relation(authoredTarget, authoredSource, Relationship.RELATED_TO);
    TermRelationMetadata metadata =
        new TermRelationMetadata()
            .withRelationType("produces")
            .withAuthoredRelationType("produces")
            .withSourceTermId(authoredSource)
            .withProvenance(RelationProvenance.MANUAL)
            .withStatus(EntityStatus.APPROVED);
    RelationshipType produces = relationshipType("produces", null);

    var edge = GlossaryTermRepository.toOntologySemanticEdge(stored, metadata, produces, false);

    assertTrue(edge.isPresent());
    assertEquals(authoredSource, edge.orElseThrow().getFrom());
    assertEquals(authoredTarget, edge.orElseThrow().getTo());
    assertEquals("produces", edge.orElseThrow().getRelationType());
  }

  @Test
  void keepsCanonicalDirectionWhenStoredTypeIsTheInverse() {
    UUID authoredSource = UUID.fromString("22222222-2222-2222-2222-222222222222");
    UUID authoredTarget = UUID.fromString("11111111-1111-1111-1111-111111111111");
    OntologyRelationRow stored = relation(authoredTarget, authoredSource, Relationship.RELATED_TO);
    TermRelationMetadata metadata =
        new TermRelationMetadata()
            .withRelationType("producedBy")
            .withAuthoredRelationType("produces")
            .withSourceTermId(authoredSource)
            .withProvenance(RelationProvenance.MANUAL)
            .withStatus(EntityStatus.APPROVED);
    RelationshipType producedBy = relationshipType("producedBy", "produces");

    var edge = GlossaryTermRepository.toOntologySemanticEdge(stored, metadata, producedBy, true);

    assertTrue(edge.isPresent());
    assertEquals(authoredTarget, edge.orElseThrow().getFrom());
    assertEquals(authoredSource, edge.orElseThrow().getTo());
    assertEquals("producedBy", edge.orElseThrow().getRelationType());
  }

  @Test
  void keepsCanonicalDirectionForSymmetricAndLegacyRelations() {
    UUID authoredSource = UUID.fromString("22222222-2222-2222-2222-222222222222");
    UUID authoredTarget = UUID.fromString("11111111-1111-1111-1111-111111111111");
    OntologyRelationRow stored = relation(authoredTarget, authoredSource, Relationship.RELATED_TO);

    TermRelationMetadata symmetricMetadata =
        new TermRelationMetadata()
            .withRelationType("relatedTo")
            .withAuthoredRelationType("relatedTo")
            .withSourceTermId(authoredSource)
            .withProvenance(RelationProvenance.MANUAL)
            .withStatus(EntityStatus.APPROVED);
    var symmetricEdge =
        GlossaryTermRepository.toOntologySemanticEdge(
            stored, symmetricMetadata, relationshipType("relatedTo", "relatedTo"), true);

    assertTrue(symmetricEdge.isPresent());
    assertEquals(authoredTarget, symmetricEdge.orElseThrow().getFrom());
    assertEquals(authoredSource, symmetricEdge.orElseThrow().getTo());

    TermRelationMetadata legacyMetadata =
        new TermRelationMetadata()
            .withRelationType("produces")
            .withProvenance(RelationProvenance.MANUAL)
            .withStatus(EntityStatus.APPROVED);
    var legacyEdge =
        GlossaryTermRepository.toOntologySemanticEdge(
            stored, legacyMetadata, relationshipType("produces", null), false);

    assertTrue(legacyEdge.isPresent());
    assertEquals(authoredTarget, legacyEdge.orElseThrow().getFrom());
    assertEquals(authoredSource, legacyEdge.orElseThrow().getTo());

    // Rows predating sourceTermId were backfilled with the stored fromId, so they never flip.
    TermRelationMetadata migratedMetadata =
        new TermRelationMetadata()
            .withRelationType("produces")
            .withSourceTermId(authoredTarget)
            .withProvenance(RelationProvenance.MANUAL)
            .withStatus(EntityStatus.APPROVED);
    var migratedEdge =
        GlossaryTermRepository.toOntologySemanticEdge(
            stored, migratedMetadata, relationshipType("produces", null), false);

    assertTrue(migratedEdge.isPresent());
    assertEquals(authoredTarget, migratedEdge.orElseThrow().getFrom());
    assertEquals(authoredSource, migratedEdge.orElseThrow().getTo());

    // Legacy rows without authoredRelationType fall back to the live inverse configuration.
    TermRelationMetadata legacySwappedMetadata =
        new TermRelationMetadata()
            .withRelationType("produces")
            .withSourceTermId(authoredSource)
            .withProvenance(RelationProvenance.MANUAL)
            .withStatus(EntityStatus.APPROVED);
    var legacySwappedEdge =
        GlossaryTermRepository.toOntologySemanticEdge(
            stored, legacySwappedMetadata, relationshipType("produces", null), false);
    assertTrue(legacySwappedEdge.isPresent());
    assertEquals(authoredSource, legacySwappedEdge.orElseThrow().getFrom());
    assertEquals(authoredTarget, legacySwappedEdge.orElseThrow().getTo());

    // A status edit restores the row's RDF triple in the direction the row reads in.
    var legacySwappedTriple =
        GlossaryTermRepository.restoredRdfEdge(
            authoredTarget,
            authoredSource,
            legacySwappedMetadata,
            Map.of("produces", relationshipType("produces", null)));
    assertEquals(authoredSource, legacySwappedTriple.getFrom());
    assertEquals(authoredTarget, legacySwappedTriple.getTo());

    var legacyPairedEdge =
        GlossaryTermRepository.toOntologySemanticEdge(
            stored, legacySwappedMetadata, relationshipType("produces", "producedBy"), true);
    assertTrue(legacyPairedEdge.isPresent());
    assertEquals(authoredTarget, legacyPairedEdge.orElseThrow().getFrom());
    assertEquals(authoredSource, legacyPairedEdge.orElseThrow().getTo());

    var legacyPairedTriple =
        GlossaryTermRepository.restoredRdfEdge(
            authoredSource,
            authoredTarget,
            legacySwappedMetadata,
            Map.of(
                "produces", relationshipType("produces", "producedBy"),
                "producedBy", relationshipType("producedBy", "produces")));
    assertEquals(authoredTarget, legacyPairedTriple.getFrom());
    assertEquals(authoredSource, legacyPairedTriple.getTo());
  }

  @Test
  void inverseEditsDoNotReverseExistingEdges() {
    UUID authoredSource = UUID.fromString("22222222-2222-2222-2222-222222222222");
    UUID authoredTarget = UUID.fromString("11111111-1111-1111-1111-111111111111");
    OntologyRelationRow stored = relation(authoredTarget, authoredSource, Relationship.RELATED_TO);

    // Authored with an inverse pair, so storage flipped the type. Clearing both inverse
    // fields afterwards must not swap the endpoints back under the flipped label.
    TermRelationMetadata flippedMetadata =
        new TermRelationMetadata()
            .withRelationType("producedBy")
            .withAuthoredRelationType("produces")
            .withSourceTermId(authoredSource)
            .withProvenance(RelationProvenance.MANUAL)
            .withStatus(EntityStatus.APPROVED);
    var clearedEdge =
        GlossaryTermRepository.toOntologySemanticEdge(
            stored, flippedMetadata, relationshipType("producedBy", null), false);

    assertTrue(clearedEdge.isPresent());
    assertEquals(authoredTarget, clearedEdge.orElseThrow().getFrom());
    assertEquals(authoredSource, clearedEdge.orElseThrow().getTo());
    assertEquals("producedBy", clearedEdge.orElseThrow().getRelationType());

    // Authored without an inverse, so storage kept the type. Adding an inverse afterwards
    // must not leave the swapped row rendering backwards.
    TermRelationMetadata keptMetadata =
        new TermRelationMetadata()
            .withRelationType("produces")
            .withAuthoredRelationType("produces")
            .withSourceTermId(authoredSource)
            .withProvenance(RelationProvenance.MANUAL)
            .withStatus(EntityStatus.APPROVED);
    var addedEdge =
        GlossaryTermRepository.toOntologySemanticEdge(
            stored, keptMetadata, relationshipType("produces", "producedBy"), true);

    assertTrue(addedEdge.isPresent());
    assertEquals(authoredSource, addedEdge.orElseThrow().getFrom());
    assertEquals(authoredTarget, addedEdge.orElseThrow().getTo());
    assertEquals("produces", addedEdge.orElseThrow().getRelationType());
  }

  @Test
  void restoredRdfEdgeKeepsAuthoredTripleForKeptAndFlippedRows() {
    UUID authoredSource = UUID.fromString("22222222-2222-2222-2222-222222222222");
    UUID authoredTarget = UUID.fromString("11111111-1111-1111-1111-111111111111");
    Map<String, RelationshipType> types =
        Map.of(
            "produces", relationshipType("produces", "producedBy"),
            "producedBy", relationshipType("producedBy", "produces"));

    // Kept row: authored without an inverse, so storage kept the authored type. The
    // inverse added afterwards must not change the triple a status edit writes back.
    TermRelationMetadata keptMetadata =
        new TermRelationMetadata()
            .withRelationType("produces")
            .withAuthoredRelationType("produces")
            .withSourceTermId(authoredSource)
            .withProvenance(RelationProvenance.MANUAL)
            .withStatus(EntityStatus.APPROVED);
    var keptTriple =
        GlossaryTermRepository.restoredRdfEdge(authoredTarget, authoredSource, keptMetadata, types);
    assertEquals(authoredSource, keptTriple.getFrom());
    assertEquals(authoredTarget, keptTriple.getTo());
    assertEquals("produces", keptTriple.getRelationType());

    // Flipped row: authored with an inverse pair, so storage flipped the type. The
    // triple is still the authored one, not the stored label read from the target.
    TermRelationMetadata flippedMetadata =
        new TermRelationMetadata()
            .withRelationType("producedBy")
            .withAuthoredRelationType("produces")
            .withSourceTermId(authoredSource)
            .withProvenance(RelationProvenance.MANUAL)
            .withStatus(EntityStatus.APPROVED);
    var flippedTriple =
        GlossaryTermRepository.restoredRdfEdge(
            authoredTarget, authoredSource, flippedMetadata, types);
    assertEquals(authoredSource, flippedTriple.getFrom());
    assertEquals(authoredTarget, flippedTriple.getTo());
    assertEquals("produces", flippedTriple.getRelationType());
  }

  @Test
  void detectsInversePartnersInEitherDirection() {
    RelationshipType produces = relationshipType("produces", "producedBy");
    RelationshipType producedBy = relationshipType("producedBy", "produces");
    RelationshipType oneWayProducedBy = relationshipType("producedBy", null);
    RelationshipType unpaired = relationshipType("specifies", null);
    RelationshipType dangling = relationshipType("fulfills", "fulfilledBy");

    assertTrue(
        GlossaryTermRepository.hasInversePartner(
            metadataOfType("producedBy"), Map.of("produces", produces, "producedBy", producedBy)));
    // One-way declaration: stored type declares none, another type declares it as inverse.
    assertTrue(
        GlossaryTermRepository.hasInversePartner(
            metadataOfType("producedBy"),
            Map.of("produces", produces, "producedBy", oneWayProducedBy)));
    assertFalse(
        GlossaryTermRepository.hasInversePartner(
            metadataOfType("specifies"), Map.of("specifies", unpaired)));
    // An inverse reference naming no live type does not count, matching the write path.
    assertFalse(
        GlossaryTermRepository.hasInversePartner(
            metadataOfType("fulfills"), Map.of("fulfills", dangling)));
  }

  private static TermRelationMetadata metadataOfType(String relationType) {
    return new TermRelationMetadata().withRelationType(relationType);
  }

  private static RelationshipType relationshipType(String name, String inverseName) {
    RelationshipType relationshipType =
        new RelationshipType()
            .withId(UUID.randomUUID())
            .withName(name)
            .withFullyQualifiedName(name);
    if (inverseName != null) {
      relationshipType.setInverse(
          new EntityReference()
              .withId(UUID.randomUUID())
              .withName(inverseName)
              .withType("relationshipType"));
    }
    return relationshipType;
  }

  private static OntologyRelationRow relation(UUID from, UUID to, Relationship relationship) {
    return new OntologyRelationRow(from.toString(), to.toString(), relationship.ordinal(), null);
  }

  private static OntologyAssetCluster cluster(UUID termId, UUID... assetIds) {
    GlossaryTerm clusterTerm = term("Cluster" + termId);
    clusterTerm.setId(termId);
    GlossaryTermAssetBucket bucket =
        new GlossaryTermAssetBucket(
            clusterTerm.getFullyQualifiedName(),
            assetIds.length,
            List.of(assetIds).stream()
                .map(id -> new EntityReference().withId(id).withType("table"))
                .toList());
    return GlossaryTermRepository.ontologyClusters(
            List.of(clusterTerm), Map.of(clusterTerm.getFullyQualifiedName(), bucket))
        .getFirst();
  }

  private static String assetId(UUID id) {
    return id.toString();
  }

  private static GlossaryTerm term(String name) {
    return new GlossaryTerm()
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName("Ontology." + name);
  }
}
