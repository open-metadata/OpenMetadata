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
  void givesTheOtherTermTheInverseTypeAndSkipsAMissingReference() {
    final UUID term = UUID.randomUUID();
    final UUID related = UUID.randomUUID();
    final RelatedTermEdge edge = edge(term, related);
    final Map<UUID, List<TermRelation>> relations = new HashMap<>();

    GlossaryTermRepository.addRelation(relations, edge, term, reference(related));
    GlossaryTermRepository.addRelation(relations, edge, related, reference(term));
    GlossaryTermRepository.addRelation(relations, edge(related, term), term, null);

    assertEquals("broader", relations.get(term).getFirst().getRelationType());
    assertEquals(related, relations.get(term).getFirst().getTerm().getId());
    assertEquals("narrower", relations.get(related).getFirst().getRelationType());
    assertEquals(term, relations.get(related).getFirst().getTerm().getId());
    assertEquals(1, relations.get(term).size());
    assertEquals(1, relations.get(related).size());
  }

  private static RelatedTermEdge edge(final UUID termId, final UUID relatedTermId) {
    return new RelatedTermEdge(
        termId,
        relatedTermId,
        new TermRelationMetadata().withId(UUID.randomUUID()).withRelationType("broader"),
        BROADER,
        NARROWER);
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
