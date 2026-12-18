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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.RelationshipType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TermRelation;
import org.openmetadata.schema.type.TermRelationMetadata;
import org.openmetadata.service.jdbi3.GlossaryTermRepository.RelatedTermEdge;

class GlossaryTermRelatedTermsTest {

  private static final RelationshipType BROADER = type("broader");
  private static final RelationshipType NARROWER = type("narrower");
  private static final TermRelationMetadata METADATA =
      new TermRelationMetadata().withId(UUID.randomUUID()).withRelationType("broader");

  @Test
  void keepsOneEdgePerStoredRowWhenBothTermsAreOnThePage() {
    final UUID first = UUID.randomUUID();
    final UUID second = UUID.randomUUID();
    final List<RelatedTermEdge> edges = new ArrayList<>();
    final Set<String> seen = new HashSet<>();

    GlossaryTermRepository.addIfUnseen(edges, seen, edge(first, second), "broader");
    GlossaryTermRepository.addIfUnseen(edges, seen, edge(second, first), "broader");
    GlossaryTermRepository.addIfUnseen(edges, seen, edge(first, second), "narrower");

    assertEquals(2, edges.size());
  }

  @Test
  void aRowFoundFromItsSourceGivesTheSourceTheStoredTypeAndTheTargetItsInverse() {
    final UUID source = UUID.randomUUID();
    final UUID target = UUID.randomUUID();

    final Map<UUID, List<TermRelation>> relations =
        relationsOf(
            GlossaryTermRepository.relatedTermEdge(
                row(source, target), true, METADATA, BROADER, NARROWER));

    assertRelation(relations, source, target, "broader");
    assertRelation(relations, target, source, "narrower");
  }

  @Test
  void aRowFoundFromItsTargetGivesTheSameTypesAsFromItsSource() {
    final UUID source = UUID.randomUUID();
    final UUID target = UUID.randomUUID();

    final Map<UUID, List<TermRelation>> relations =
        relationsOf(
            GlossaryTermRepository.relatedTermEdge(
                row(source, target), false, METADATA, BROADER, NARROWER));

    assertRelation(relations, source, target, "broader");
    assertRelation(relations, target, source, "narrower");
  }

  @Test
  void skipsARelationWhoseOtherTermIsMissing() {
    final UUID term = UUID.randomUUID();
    final Map<UUID, List<TermRelation>> relations = new HashMap<>();

    GlossaryTermRepository.addRelation(relations, edge(term, UUID.randomUUID()), term, null);

    assertTrue(relations.isEmpty());
  }

  private static Map<UUID, List<TermRelation>> relationsOf(final RelatedTermEdge edge) {
    final Map<UUID, List<TermRelation>> relations = new HashMap<>();
    GlossaryTermRepository.addRelation(
        relations, edge, edge.termId(), reference(edge.relatedTermId()));
    GlossaryTermRepository.addRelation(
        relations, edge, edge.relatedTermId(), reference(edge.termId()));
    return relations;
  }

  private static void assertRelation(
      final Map<UUID, List<TermRelation>> relations,
      final UUID owner,
      final UUID other,
      final String relationType) {
    final List<TermRelation> ownerRelations = relations.get(owner);
    assertEquals(1, ownerRelations.size());
    assertEquals(other, ownerRelations.getFirst().getTerm().getId());
    assertEquals(relationType, ownerRelations.getFirst().getRelationType());
  }

  private static CollectionDAO.EntityRelationshipObject row(final UUID from, final UUID to) {
    return CollectionDAO.EntityRelationshipObject.builder()
        .fromId(from.toString())
        .toId(to.toString())
        .build();
  }

  private static RelatedTermEdge edge(final UUID termId, final UUID relatedTermId) {
    return new RelatedTermEdge(termId, relatedTermId, METADATA, BROADER, NARROWER);
  }

  private static RelationshipType type(final String name) {
    return new RelationshipType()
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName(name);
  }

  private static EntityReference reference(final UUID id) {
    return new EntityReference().withId(id).withType("glossaryTerm").withName(id.toString());
  }
}
