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

package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import jakarta.ws.rs.BadRequestException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.ontology.OntologyCheckReconciler.Found;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Checks;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Compiled;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.DeleteTest;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Held;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Proposed;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Refused;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.TaskState;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.TestState;
import org.openmetadata.service.ontology.OntologyCheckReconciliation.Write;

class OntologyCheckReconcilerTest {
  private static final UUID CLASS = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
  private static final UUID TEST = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final UUID TASK = UUID.fromString("00000000-0000-0000-0000-000000000002");

  @Test
  void aCompileThatTheServerRefusesIsReadAsRefusedAndNotAsNoChecks() {
    final Found found =
        OntologyCheckReconciler.attempt(
            CLASS,
            () -> {
              throw new BadRequestException("Binding property inheritance exceeds the limit");
            });

    final Refused refused = assertInstanceOf(Refused.class, found.decision());
    assertEquals("Binding property inheritance exceeds the limit", refused.reason());
    assertEquals(Map.of(), found.byIdentity());
  }

  @Test
  void aCompileThatFailsIsReadAsRefusedWithItsMessage() {
    final Found found =
        OntologyCheckReconciler.attempt(
            CLASS,
            () -> {
              throw new IllegalStateException("the binding rows changed");
            });

    assertEquals(
        new Refused("the binding rows changed"), assertInstanceOf(Refused.class, found.decision()));
  }

  @Test
  void aCompileThatAnswersIsPassedOn() {
    final Found answered = new Found(new Checks(List.of()), Map.of());
    assertEquals(answered, OntologyCheckReconciler.attempt(CLASS, () -> answered));
  }

  @Test
  void aRefusedCompileLeavesTheTestAndTheOpenTaskOfItsClassAlone() {
    final Found found =
        OntologyCheckReconciler.attempt(
            CLASS,
            () -> {
              throw new BadRequestException("refused");
            });
    final Map<UUID, Compiled> decisions = Map.of(CLASS, found.decision());
    final Held test = new Held(TEST, CLASS, "test", "a", "d1", List.of(), TestState.LIVE);
    final Proposed task = new Proposed(TASK, CLASS, "b", "d1", List.of(), TaskState.OPEN, "other");

    final List<Write> writes =
        OntologyCheckReconciliation.decide(decisions, List.of(test), List.of(task));

    assertEquals(List.<Write>of(), writes);
    assertEquals(
        List.<Write>of(new DeleteTest(TEST)),
        OntologyCheckReconciliation.decide(
            Map.of(CLASS, new Checks(List.of())), List.of(test), List.of()));
  }

  @Test
  void hardDeletedClassFromAnotherOntologyIsExcludedFromThisOntologyReconcile() {
    final UUID thisOntology = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    final UUID otherOntology = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    final UUID liveMine = UUID.fromString("00000000-0000-0000-0000-000000000101");
    final UUID liveOther = UUID.fromString("00000000-0000-0000-0000-000000000102");
    final UUID hardDeletedMine = UUID.fromString("00000000-0000-0000-0000-000000000103");
    final UUID hardDeletedOther = UUID.fromString("00000000-0000-0000-0000-000000000104");
    final UUID hardDeletedUnknown = UUID.fromString("00000000-0000-0000-0000-000000000105");

    final List<OntologyConcept> persisted =
        List.of(concept(liveMine, thisOntology), concept(liveOther, otherOntology));
    final Map<UUID, String> classFqns =
        Map.of(
            liveMine, "renamed_old.Account",
            liveOther, "\"my.ontology\".Other",
            hardDeletedMine, "\"my.ontology\".GoneAccount",
            hardDeletedOther, "other_ontology.GoneAccount");

    final Set<UUID> kept =
        OntologyCheckReconciler.filterClassesInOntology(
            thisOntology,
            "\"my.ontology\"",
            Set.of(liveMine, liveOther, hardDeletedMine, hardDeletedOther, hardDeletedUnknown),
            persisted,
            classFqns);

    assertEquals(Set.of(liveMine, hardDeletedMine), kept);

    final Set<UUID> unquotedKept =
        OntologyCheckReconciler.filterClassesInOntology(
            thisOntology,
            "plain_ontology",
            Set.of(hardDeletedMine, hardDeletedOther),
            List.of(),
            Map.of(
                hardDeletedMine, "plain_ontology.GoneAccount",
                hardDeletedOther, "other_ontology.GoneAccount"));
    assertEquals(Set.of(hardDeletedMine), unquotedKept);
  }

  private static OntologyConcept concept(final UUID id, final UUID ontologyId) {
    return new OntologyConcept()
        .withId(id)
        .withOntology(new EntityReference().withId(ontologyId).withType("ontology"));
  }
}
