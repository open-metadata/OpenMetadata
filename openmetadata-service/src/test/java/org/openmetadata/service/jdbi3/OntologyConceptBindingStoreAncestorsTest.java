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

package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.OntologyAxiom;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.OntologyAxiomType;
import org.openmetadata.schema.type.OntologyExpression;
import org.openmetadata.schema.type.OntologyExpressionKind;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.exception.BadRequestException;

/**
 * The walk up the named subclass steps of a class, with the axioms served by a stubbed DAO that
 * answers as the real one does: the subclass axioms of the classes asked for, by axiom name, up to
 * the limit. The walk is bound at 10,000, which {@link OntologyConceptBindingStore#ancestors} reads
 * as the classes it returns, the start included, and {@link
 * OntologyConceptBindingStore#namedParentsAbove} as the classes above the starts and the axioms it
 * reads, all starts together.
 */
class OntologyConceptBindingStoreAncestorsTest {
  private static final UUID ONTOLOGY = UUID.randomUUID();
  private static final String BASE = "https://example.org/walk/";
  private static final String REFUSED =
      "Binding property inheritance exceeds the 10000 axiom limit";

  /** A stubbed DAO that counts the statements asked of it. */
  private static final class Axioms {
    private final List<Stored> stored = new ArrayList<>();
    private final AtomicInteger statements = new AtomicInteger();
    private final AtomicInteger mostHashes = new AtomicInteger();
    private final AtomicInteger lastHashes = new AtomicInteger();
    private final OntologyConceptBindingStore store;

    private record Stored(String name, String subjectHash, String json) {}

    Axioms() {
      final CollectionDAO dao = mock(CollectionDAO.class);
      final OntologyReferenceDAO references = mock(OntologyReferenceDAO.class);
      when(dao.ontologyReferenceDAO()).thenReturn(references);
      when(references.ancestors(any(UUID.class), anyList(), anyInt(), anyString()))
          .thenAnswer(
              call -> {
                statements.incrementAndGet();
                final List<String> asked = call.getArgument(1);
                mostHashes.accumulateAndGet(asked.size(), Math::max);
                lastHashes.set(asked.size());
                final Set<String> hashes = new HashSet<>(asked);
                final int limit = call.getArgument(2);
                return stored.stream()
                    .filter(axiom -> hashes.contains(axiom.subjectHash()))
                    .sorted(Comparator.comparing(Stored::name))
                    .limit(limit)
                    .map(Stored::json)
                    .toList();
              });
      store = new OntologyConceptBindingStore(dao, type -> "table");
    }

    /** {@code child} is a subclass of {@code parent}, in an axiom of the given name. */
    Axioms subclass(final String name, final String child, final String parent) {
      final OntologyAxiom axiom =
          new OntologyAxiom()
              .withId(UUID.randomUUID())
              .withName(name)
              .withAxiomType(OntologyAxiomType.SUBCLASS_OF)
              .withSubjectIri(iri(child))
              .withExpressions(
                  List.of(
                      new OntologyExpression()
                          .withKind(OntologyExpressionKind.NAMED_CLASS)
                          .withClassIri(iri(parent))));
      stored.add(
          new Stored(
              name, DigestUtils.sha256Hex(iri(child).toString()), JsonUtils.pojoToJson(axiom)));
      return this;
    }

    /** One axiom that puts {@code child} under every one of {@code parents}. */
    Axioms subclassOfAll(final String name, final String child, final List<String> parents) {
      final OntologyAxiom axiom =
          new OntologyAxiom()
              .withId(UUID.randomUUID())
              .withName(name)
              .withAxiomType(OntologyAxiomType.SUBCLASS_OF)
              .withSubjectIri(iri(child))
              .withExpressions(
                  parents.stream()
                      .map(
                          parent ->
                              new OntologyExpression()
                                  .withKind(OntologyExpressionKind.NAMED_CLASS)
                                  .withClassIri(iri(parent)))
                      .toList());
      stored.add(
          new Stored(
              name, DigestUtils.sha256Hex(iri(child).toString()), JsonUtils.pojoToJson(axiom)));
      return this;
    }

    /** {@code length} single-parent steps above {@code bottom}, each class named for its step. */
    Axioms chain(final String bottom, final int length) {
      String child = bottom;
      for (int step = 1; step <= length; step++) {
        final String parent = bottom + "Above" + step;
        subclass(child + "Is" + parent, child, parent);
        child = parent;
      }
      return this;
    }

    Set<String> ancestors(final String start) {
      return store.ancestors(concept(start));
    }

    Map<String, Set<String>> above(final String... starts) {
      return store.namedParentsAbove(
          ONTOLOGY, java.util.Arrays.stream(starts).map(s -> iri(s).toString()).toList());
    }

    int statements() {
      return statements.get();
    }

    int mostHashesInAStatement() {
      return mostHashes.get();
    }

    int hashesInTheLastStatement() {
      return lastHashes.get();
    }
  }

  private static URI iri(final String name) {
    return URI.create(BASE + name);
  }

  private static OntologyConcept concept(final String name) {
    return new OntologyConcept()
        .withId(UUID.nameUUIDFromBytes(name.getBytes()))
        .withName(name)
        .withIri(iri(name))
        .withOntology(new EntityReference().withId(ONTOLOGY).withType("ontology"));
  }

  private static Set<String> iris(final String... names) {
    return java.util.Arrays.stream(names)
        .map(name -> iri(name).toString())
        .collect(java.util.stream.Collectors.toSet());
  }

  /** 5,000 and 4,999 axioms: 9,999 classes above the starts, under the bound of 10,000. */
  @Test
  void twoStartsUnderDisjointChainsOf5000And4999AxiomsAreWalkedTogether() {
    final Axioms axioms = new Axioms().chain("First", 5_000).chain("Second", 4_999);

    final Map<String, Set<String>> parents = axioms.above("First", "Second");

    assertEquals(9_999, parents.size());
    assertEquals(Set.of(iri("FirstAbove1").toString()), parents.get(iri("First").toString()));
    assertEquals(Set.of(iri("SecondAbove1").toString()), parents.get(iri("Second").toString()));
    assertEquals(5_001, axioms.statements());
  }

  /** 5,000 and 5,000 axioms: exactly 10,000 classes above the starts, which the bound allows. */
  @Test
  void twoStartsWhoseChainsHoldExactlyTheBoundAreWalked() {
    final Axioms axioms = new Axioms().chain("First", 5_000).chain("Second", 5_000);

    assertEquals(10_000, axioms.above("First", "Second").size());
  }

  /** 5,001 and 5,000 axioms: 10,001 classes above the starts together, over the bound. */
  @Test
  void twoStartsWhoseChainsHoldMoreThanTheBoundTogetherAreRefused() {
    final Axioms axioms = new Axioms().chain("First", 5_001).chain("Second", 5_000);

    final BadRequestException refused =
        assertThrows(BadRequestException.class, () -> axioms.above("First", "Second"));

    assertEquals(REFUSED, refused.getMessage());
  }

  /**
   * One start under 10,000 axioms: 10,000 classes above it, which {@code namedParentsAbove} allows.
   * {@code ancestors} counts the start too, 10,001 classes in all, over the bound as it was.
   */
  @Test
  void oneStartUnderAChainOf10000AxiomsIsWalkedAboveButRefusedAsAnAncestorSet() {
    final Axioms axioms = new Axioms().chain("Start", 10_000);

    assertEquals(10_000, axioms.above("Start").size());
    final BadRequestException refused =
        assertThrows(BadRequestException.class, () -> axioms.ancestors("Start"));

    assertEquals(REFUSED, refused.getMessage());
  }

  /** 9,999 axioms: 10,000 classes with the start, which the bound allows. */
  @Test
  void oneStartUnderAChainOf9999AxiomsHasAnAncestorSetOfExactlyTheBound() {
    final Axioms axioms = new Axioms().chain("Start", 9_999);

    assertEquals(10_000, axioms.ancestors("Start").size());
  }

  private static String step(final int index) {
    return index == 0 ? "Start" : "StartAbove" + index;
  }

  /** The chain of 5,999 steps over Start, and {@code skips} axioms that put step i under i + 2. */
  private static Axioms chainWithSkips(final int skips) {
    final Axioms axioms = new Axioms().chain("Start", 5_999);
    for (int i = 0; i < skips; i++) {
      axioms.subclass("Skip" + i, step(i), step(i + 2));
    }
    return axioms;
  }

  /** 5,999 classes above Start, 5,999 + 4,002 = 10,001 axioms: over the bound by the axioms. */
  @Test
  void oneStartWithMoreAxiomsThanClassesAboveItIsRefusedByTheAxioms() {
    final Axioms axioms = chainWithSkips(4_002);

    final BadRequestException refusedAbove =
        assertThrows(BadRequestException.class, () -> axioms.above("Start"));
    final BadRequestException refusedAncestors =
        assertThrows(BadRequestException.class, () -> axioms.ancestors("Start"));

    assertEquals(REFUSED, refusedAbove.getMessage());
    assertEquals(REFUSED, refusedAncestors.getMessage());
  }

  /** The same 5,999 classes above Start and 10,000 axioms: at the bound, answered. */
  @Test
  void oneStartWithExactlyTheBoundInAxiomsAndFewerClassesAboveItIsWalked() {
    final Axioms axioms = chainWithSkips(4_001);

    assertEquals(5_999, axioms.above("Start").size());
    assertEquals(6_000, axioms.ancestors("Start").size());
  }

  /** 10,001 starts with one axiom each under one class: 1 class above, 10,001 axioms in one read. */
  @Test
  void startsWhoseAxiomsAreMoreThanTheBoundAreRefusedAfterTheFirstStatement() {
    final Axioms axioms = new Axioms();
    final List<String> starts = new ArrayList<>();
    for (int i = 0; i < 10_001; i++) {
      starts.add("Sharing" + i);
      axioms.subclass("Axiom" + i, "Sharing" + i, "Named");
    }

    final BadRequestException refused =
        assertThrows(BadRequestException.class, () -> axioms.above(starts.toArray(String[]::new)));

    assertEquals(REFUSED, refused.getMessage());
    assertEquals(1, axioms.statements());
  }

  /** Two axioms of 5,001 named parents each: 10,002 classes in the one level, refused at once. */
  @Test
  void aLevelOfMoreClassesThanTheBoundIsRefusedBeforeAnotherStatementIsAsked() {
    final List<String> first = new ArrayList<>();
    final List<String> second = new ArrayList<>();
    for (int i = 0; i < 5_001; i++) {
      first.add("ParentA" + i);
      second.add("ParentB" + i);
    }
    final Axioms axioms =
        new Axioms()
            .subclassOfAll("AxiomA", "Start", first)
            .subclassOfAll("AxiomB", "Start", second);

    final BadRequestException refused =
        assertThrows(BadRequestException.class, () -> axioms.above("Start"));

    assertEquals(REFUSED, refused.getMessage());
    assertEquals(1, axioms.statements());
  }

  /** 30,001 starts, a chunk of 30,000 and one more. 5,001 of them are under Named: 1 class above. */
  @Test
  void startsLongerThanOneChunkAreReadInChunksAndWalkedOnce() {
    final Axioms axioms = new Axioms();
    final String[] starts = new String[CHUNK + 1];
    for (int i = 0; i <= CHUNK; i++) {
      starts[i] = "Sharing" + i;
    }
    for (int i = 0; i < 5_000; i++) {
      axioms.subclass("Axiom" + i, "Sharing" + i, "Named");
    }
    axioms.subclass("AxiomLast", "Sharing" + CHUNK, "Named");

    final Map<String, Set<String>> parents = axioms.above(starts);

    assertEquals(5_001, parents.size());
    assertEquals(Set.of(iri("Named").toString()), parents.get(iri("Sharing30000").toString()));
    assertEquals(30_000, axioms.mostHashesInAStatement());
    assertEquals(3, axioms.statements());
  }

  /**
   * Every parent is a start, so the first level finds no new class and no level follows. The first
   * chunk of starts holds 9,999 axioms and the last start, alone in the second chunk, 1 or 2:
   * 10,000 axioms in two statements, which the bound allows, or 10,001, which it does not, though
   * neither chunk is over the limit of its own statement.
   */
  @Test
  void theChunksOfTheFirstLevelAreBoundTogether() {
    final Axioms refusing = chunkedStarts(2);
    final Axioms control = chunkedStarts(1);

    final BadRequestException refused =
        assertThrows(BadRequestException.class, () -> refusing.above(chunkedStartNames()));
    final Map<String, Set<String>> parents = control.above(chunkedStartNames());

    assertEquals(REFUSED, refused.getMessage());
    assertEquals(2, refusing.statements());
    assertEquals(1, refusing.hashesInTheLastStatement());
    assertEquals(2, control.statements());
    assertEquals(10_000, parents.size());
    assertEquals(Set.of(iri("X1").toString()), parents.get(iri("X0").toString()));
    assertEquals(Set.of(iri("X9999").toString()), parents.get(iri("X9998").toString()));
    assertEquals(Set.of(iri("X0").toString()), parents.get(iri("Last").toString()));
  }

  private static final int CHUNK = 30_000;

  private static String[] chunkedStartNames() {
    final String[] starts = new String[CHUNK + 1];
    for (int i = 0; i < CHUNK; i++) {
      starts[i] = "X" + i;
    }
    starts[CHUNK] = "Last";
    return starts;
  }

  /** X(i) is under X(i+1) for the 9,999 axioms of the first chunk, and Last, alone in the second, under {@code last} of them. */
  private static Axioms chunkedStarts(final int last) {
    final Axioms axioms = new Axioms();
    for (int i = 0; i < 9_999; i++) {
      axioms.subclass("Axiom" + i, "X" + i, "X" + (i + 1));
    }
    for (int i = 0; i < last; i++) {
      axioms.subclass("Last" + i, "Last", "X" + i);
    }
    return axioms;
  }

  @Test
  void twoChainsThatMeetAreWalkedInThreeStatements() {
    final Axioms axioms = twoParentsThatMeet();

    final Set<String> ancestors = axioms.ancestors("Start");

    assertEquals(iris("Start", "A", "B", "X", "Top"), ancestors);
    assertEquals(3, axioms.statements());
  }

  @Test
  void aClassUnderTwoClassesHasBothAndEverythingAboveEach() {
    final Axioms axioms = twoParentsThatMeet();

    final Map<String, Set<String>> parents = axioms.above("Start");

    assertEquals(
        Set.of(iri("A").toString(), iri("B").toString()), parents.get(iri("Start").toString()));
    assertEquals(Set.of(iri("Top").toString()), parents.get(iri("A").toString()));
    assertEquals(Set.of(iri("X").toString()), parents.get(iri("B").toString()));
    assertEquals(Set.of(iri("Top").toString()), parents.get(iri("X").toString()));
  }

  @Test
  void aClassWithNoParentIsItsOwnAncestorSetInOneStatement() {
    final Axioms axioms = new Axioms();

    assertEquals(iris("Start"), axioms.ancestors("Start"));
    assertEquals(1, axioms.statements());
  }

  /** Start is under A and B, A is under Top, and B is under X, which is under Top. */
  private static Axioms twoParentsThatMeet() {
    return new Axioms()
        .subclass("StartIsA", "Start", "A")
        .subclass("StartIsB", "Start", "B")
        .subclass("AIsTop", "A", "Top")
        .subclass("BIsX", "B", "X")
        .subclass("XIsTop", "X", "Top");
  }
}
