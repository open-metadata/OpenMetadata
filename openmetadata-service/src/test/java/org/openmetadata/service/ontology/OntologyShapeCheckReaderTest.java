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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.ClientErrorException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyRelease;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyReleaseMember;
import org.openmetadata.schema.type.OntologyReleaseMember.MemberKind;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.jdbi3.OntologyReleaseDAO;
import org.openmetadata.service.ontology.OntologyBindingAccess.TableViews;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedTable;
import org.openmetadata.service.ontology.OntologyShapeCheckAnswer.Hidden;
import org.openmetadata.service.ontology.OntologyShapeCheckReader.Asked;
import org.openmetadata.service.ontology.OntologyShapeCheckReader.Read;

/**
 * What an answer is read from: the binding revision its rows were read under, the shapes that
 * target the class and that the caller may view, the properties the caller may not view, and the
 * classes that get no answer because one read cannot hold all of theirs.
 */
class OntologyShapeCheckReaderTest {
  private static final UUID ORDER = UUID.fromString("00000000-0000-0000-0000-00000000000a");
  private static final UUID PERSON = UUID.fromString("00000000-0000-0000-0000-00000000000b");
  private static final UUID ONTOLOGY = UUID.fromString("00000000-0000-0000-0000-0000000000f0");
  private static final UUID RELEASE = UUID.fromString("00000000-0000-0000-0000-0000000000e0");
  private static final URI ORDER_IRI = URI.create("https://example.org/shop#Order");
  private static final URI PERSON_IRI = URI.create("https://example.org/shop#Person");
  private static final URI PRODUCT_IRI = URI.create("https://example.org/shop#Product");
  private static final URI CHANNEL_IRI = URI.create("https://example.org/shop#orderChannel");
  private static final URI PLACED_BY_IRI = URI.create("https://example.org/shop#placedBy");
  private static final int MOST_SHAPES_OF_A_DRAFT = 1001;
  private static final Asked DRAFT_ORDER =
      new Asked(ORDER, ORDER_IRI, ONTOLOGY, new OntologyVersion.Draft(7L));

  private final OntologyConceptBindingStore store = mock(OntologyConceptBindingStore.class);
  private final OntologyBindingAccess catalog = mock(OntologyBindingAccess.class);
  private final OntologyShapeCheckReader reader = new OntologyShapeCheckReader(store, catalog);

  /** Every table that is asked for exists, and the caller may view it and every definition. */
  @BeforeEach
  void everythingExistsAndIsViewable() {
    when(catalog.tableViews(any(), anyCollection()))
        .thenAnswer(
            call -> {
              final Map<UUID, Table> live =
                  call.<Collection<UUID>>getArgument(1).stream()
                      .distinct()
                      .collect(Collectors.toMap(id -> id, id -> new Table().withId(id)));
              return new TableViews(live, live.keySet());
            });
    when(catalog.viewable(any(), anyString(), ArgumentMatchers.<OntologyDefinition>anyList()))
        .thenAnswer(
            call ->
                call.<List<OntologyDefinition>>getArgument(2).stream()
                    .collect(
                        Collectors.<OntologyDefinition, UUID, EntityInterface<?>>toMap(
                            OntologyDefinition::getId, definition -> new OntologyShape())));
  }

  @Test
  void anAnswerNamesTheRevisionItsRowsWereReadUnder() {
    final BindingRow orders = row(1, OntologyBindingRole.IDENTITY);
    final BindingRow items = row(2, OntologyBindingRole.CONTRIBUTING);
    when(store.revisions(anyCollection())).thenReturn(Map.of(ORDER, 4L));
    when(store.identityFirstTables(List.of(ORDER), 101)).thenReturn(List.of(orders, items));

    final Read read = reader.read(null, DRAFT_ORDER);

    assertEquals(Map.of(ORDER, 4L), read.facts().revisions());
    assertEquals(List.of(orders, items), rows(read));
    assertEquals(new Hidden(Set.of(), Set.of(), Set.of()), read.hidden());
  }

  @Test
  void aBindingWriteThatLandsWhileTheRowsAreReadMakesTheReaderReadThemAgain() {
    final BindingRow before = row(1, OntologyBindingRole.IDENTITY);
    final BindingRow after = row(2, OntologyBindingRole.IDENTITY);
    when(store.revisions(anyCollection()))
        .thenReturn(Map.of(ORDER, 4L), Map.of(ORDER, 5L), Map.of(ORDER, 5L));
    when(store.identityFirstTables(List.of(ORDER), 101))
        .thenReturn(List.of(before), List.of(after));

    final Read read = reader.read(null, DRAFT_ORDER);

    assertEquals(Map.of(ORDER, 5L), read.facts().revisions());
    assertEquals(List.of(after), rows(read));
  }

  @Test
  void aBindingWriteOfAClassThatAPartNamesMakesTheReaderReadTheRowsAgain() {
    final BindingRow orders = row(1, OntologyBindingRole.IDENTITY);
    final BindingRow before = row(PERSON, 2, OntologyBindingRole.IDENTITY);
    final BindingRow after = row(PERSON, 3, OntologyBindingRole.IDENTITY);
    when(store.shapesNamingClass(ONTOLOGY, ORDER_IRI, MOST_SHAPES_OF_A_DRAFT))
        .thenReturn(List.of(shape(1, "a", ORDER_IRI, on(PLACED_BY_IRI).withClassIri(PERSON_IRI))));
    when(store.liveConcepts(ONTOLOGY, Set.of(PERSON_IRI)))
        .thenReturn(List.of(new OntologyConcept().withId(PERSON).withIri(PERSON_IRI)));
    when(store.revisions(anyCollection()))
        .thenReturn(
            Map.of(ORDER, 4L, PERSON, 7L),
            Map.of(ORDER, 4L, PERSON, 8L),
            Map.of(ORDER, 4L, PERSON, 8L));
    when(store.identityFirstTables(List.of(ORDER), 101)).thenReturn(List.of(orders));
    when(store.identityRows(List.of(PERSON))).thenReturn(List.of(before), List.of(after));

    final Read read = reader.read(null, DRAFT_ORDER);

    assertEquals(Map.of(ORDER, 4L, PERSON, 8L), read.facts().revisions());
    assertEquals(after, read.facts().targets().get(PERSON_IRI).identity().row());
    verify(store, times(2)).identityFirstTables(List.of(ORDER), 101);
    verify(store, times(2)).identityRows(List.of(PERSON));
  }

  @Test
  void filteredClassesAreReadForTheirSubclassesInOneReadOfTheRowsAndOneQuestion() {
    final UUID placer = new UUID(5, 1);
    final UUID buyer = new UUID(5, 2);
    final URI placerIri = URI.create("https://example.org/shop#Placer");
    final URI buyerIri = URI.create("https://example.org/shop#Buyer");
    final OntologyConcept subOfPerson =
        new OntologyConcept()
            .withId(placer)
            .withIri(placerIri)
            .withOntology(new EntityReference().withId(ONTOLOGY));
    final OntologyConcept unrelated =
        new OntologyConcept()
            .withId(buyer)
            .withIri(buyerIri)
            .withOntology(new EntityReference().withId(ONTOLOGY));
    final BindingRow person = filtered(PERSON, 2, OntologyBindingRole.IDENTITY);
    final BindingRow product = filtered(new UUID(4, 1), 3, OntologyBindingRole.IDENTITY);
    when(store.shapesNamingClass(ONTOLOGY, ORDER_IRI, MOST_SHAPES_OF_A_DRAFT))
        .thenReturn(
            List.of(
                shape(
                    1,
                    "a",
                    ORDER_IRI,
                    on(PLACED_BY_IRI).withClassIri(PERSON_IRI),
                    on(CHANNEL_IRI).withId("c2").withClassIri(PRODUCT_IRI))));
    when(store.liveConcepts(ONTOLOGY, Set.of(PERSON_IRI, PRODUCT_IRI)))
        .thenReturn(
            List.of(
                new OntologyConcept().withId(PERSON).withIri(PERSON_IRI),
                new OntologyConcept().withId(product.conceptId()).withIri(PRODUCT_IRI)));
    when(store.identityFirstTables(List.of(ORDER), 101))
        .thenReturn(List.of(row(1, OntologyBindingRole.IDENTITY)));
    when(store.identityRows(anyCollection())).thenReturn(List.of(person, product));
    when(store.firstForAssets(anyCollection(), eq(101)))
        .thenReturn(
            List.of(
                person,
                row(placer, 2, OntologyBindingRole.IDENTITY),
                product,
                row(buyer, 3, OntologyBindingRole.IDENTITY)));
    when(store.liveConcepts(ArgumentMatchers.<Collection<UUID>>any()))
        .thenReturn(List.of(subOfPerson, unrelated));
    when(store.namedParentsAbove(ONTOLOGY, Set.of(placerIri.toString(), buyerIri.toString())))
        .thenReturn(Map.of(placerIri.toString(), Set.of(PERSON_IRI.toString())));

    final Read read = reader.read(null, DRAFT_ORDER);

    assertEquals(true, read.facts().targets().get(PERSON_IRI).subclassSharesTable());
    assertEquals(false, read.facts().targets().get(PRODUCT_IRI).subclassSharesTable());
    verify(store, times(1)).firstForAssets(anyCollection(), eq(101));
    verify(store, times(1)).liveConcepts(ArgumentMatchers.<Collection<UUID>>any());
    verify(store, times(1)).namedParentsAbove(eq(ONTOLOGY), anyCollection());
  }

  @Test
  void bindingsThatChangeOnEveryReadGiveNoAnswer() {
    when(store.revisions(anyCollection()))
        .thenReturn(
            Map.of(ORDER, 1L),
            Map.of(ORDER, 2L),
            Map.of(ORDER, 3L),
            Map.of(ORDER, 4L),
            Map.of(ORDER, 5L),
            Map.of(ORDER, 6L));

    assertRefused(
        "The table bindings changed while the answer was built. Ask again",
        () -> reader.read(null, DRAFT_ORDER));
  }

  @Test
  void aClassThatBindsMoreTablesThanAnAnswerReadsGivesNoAnswer() {
    final List<BindingRow> rows = new ArrayList<>();
    rows.add(row(1, OntologyBindingRole.IDENTITY));
    IntStream.rangeClosed(2, 101)
        .forEach(table -> rows.add(row(table, OntologyBindingRole.CONTRIBUTING)));
    when(store.identityFirstTables(List.of(ORDER), 101)).thenReturn(rows, rows.subList(0, 100));

    assertRefused(
        "Class https://example.org/shop#Order binds more than 100 tables",
        () -> reader.read(null, DRAFT_ORDER));
    assertEquals(rows.subList(0, 100), rows(reader.read(null, DRAFT_ORDER)));
  }

  @Test
  void aDraftClassThatMoreShapesNameThanOneStatementReadsGivesNoAnswer() {
    final List<OntologyShape> naming =
        IntStream.rangeClosed(1, 1001)
            .mapToObj(shape -> shape(shape, "s" + shape, PRODUCT_IRI))
            .toList();
    when(store.shapesNamingClass(ONTOLOGY, ORDER_IRI, 1001))
        .thenReturn(naming, naming.subList(0, 1000));

    assertRefused(
        "More than 1000 shapes name class https://example.org/shop#Order",
        () -> reader.read(null, DRAFT_ORDER));
    assertEquals(List.of(), reader.read(null, DRAFT_ORDER).shapes());
  }

  @Test
  void theShapesOfAnAnswerAreTheOnesThatTargetTheClassInNameOrder() {
    final OntologyShape second = shape(1, "b", ORDER_IRI);
    final OntologyShape first = shape(2, "a", ORDER_IRI);
    final OntologyShape namesItInAConstraint = shape(3, "c", PRODUCT_IRI);
    when(store.shapesNamingClass(ONTOLOGY, ORDER_IRI, 1001))
        .thenReturn(List.of(second, namesItInAConstraint, first));

    assertEquals(List.of(first, second), reader.read(null, DRAFT_ORDER).shapes());
  }

  @Test
  void aShapeTheCallerMayNotViewIsLeftOutAndNothingIsReadForIt() {
    final OntologyShape viewable = shape(1, "b", ORDER_IRI, on(CHANNEL_IRI).withMinCount(1));
    final OntologyShape denied =
        shape(2, "a", ORDER_IRI, on(PLACED_BY_IRI).withClassIri(PERSON_IRI));
    when(store.shapesNamingClass(ONTOLOGY, ORDER_IRI, MOST_SHAPES_OF_A_DRAFT))
        .thenReturn(List.of(denied, viewable));
    when(catalog.viewable(null, Entity.ONTOLOGY_SHAPE, List.of(denied, viewable)))
        .thenReturn(Map.of(viewable.getId(), viewable));

    final Read read = reader.read(null, DRAFT_ORDER);

    assertEquals(List.of(viewable), read.shapes());
    verify(store).liveProperties(ONTOLOGY, Set.of(CHANNEL_IRI));
    verify(store).liveConcepts(ONTOLOGY, Set.of());
  }

  @Test
  void aPropertyTheCallerMayNotViewIsReadForTheCompileAndNamedAsHidden() {
    final OntologyProperty channel = property(1, CHANNEL_IRI);
    final OntologyProperty placedBy = property(2, PLACED_BY_IRI);
    when(store.shapesNamingClass(ONTOLOGY, ORDER_IRI, MOST_SHAPES_OF_A_DRAFT))
        .thenReturn(
            List.of(
                shape(
                    1,
                    "a",
                    ORDER_IRI,
                    on(CHANNEL_IRI).withMinCount(1),
                    on(PLACED_BY_IRI).withMinCount(1))));
    when(store.liveProperties(ONTOLOGY, Set.of(CHANNEL_IRI, PLACED_BY_IRI)))
        .thenReturn(List.of(channel, placedBy));
    when(catalog.viewable(null, Entity.ONTOLOGY_PROPERTY, List.of(channel, placedBy)))
        .thenReturn(Map.of(channel.getId(), channel));

    final Read read = reader.read(null, DRAFT_ORDER);

    assertEquals(new Hidden(Set.of(), Set.of(PLACED_BY_IRI), Set.of()), read.hidden());
    assertEquals(Map.of(CHANNEL_IRI, channel, PLACED_BY_IRI, placedBy), read.facts().properties());
  }

  @Test
  void aClassThatAPartNamesAndTheCallerMayNotViewIsNamedAsHidden() {
    final OntologyConcept product =
        new OntologyConcept().withId(new UUID(4, 1)).withIri(PRODUCT_IRI);
    final OntologyConcept person = new OntologyConcept().withId(new UUID(4, 2)).withIri(PERSON_IRI);
    when(store.shapesNamingClass(ONTOLOGY, ORDER_IRI, MOST_SHAPES_OF_A_DRAFT))
        .thenReturn(
            List.of(
                shape(
                    1,
                    "a",
                    ORDER_IRI,
                    on(PLACED_BY_IRI).withClassIri(PERSON_IRI),
                    on(CHANNEL_IRI).withId("c2").withClassIri(PRODUCT_IRI))));
    when(store.liveConcepts(ONTOLOGY, Set.of(PERSON_IRI, PRODUCT_IRI)))
        .thenReturn(List.of(person, product));
    when(catalog.viewable(null, Entity.ONTOLOGY_CONCEPT, List.of(person, product)))
        .thenReturn(Map.of(person.getId(), person));

    final Read read = reader.read(null, DRAFT_ORDER);

    assertEquals(new Hidden(Set.of(), Set.of(), Set.of(PRODUCT_IRI)), read.hidden());
  }

  @Test
  void theDraftAuthorizesTheRowsItReadAndReadsNoneAgain() {
    final OntologyShape order = shape(1, "a", ORDER_IRI, on(CHANNEL_IRI).withMinCount(1));
    final OntologyProperty channel = property(1, CHANNEL_IRI);
    when(store.shapesNamingClass(ONTOLOGY, ORDER_IRI, MOST_SHAPES_OF_A_DRAFT))
        .thenReturn(List.of(order));
    when(store.liveProperties(ONTOLOGY, Set.of(CHANNEL_IRI))).thenReturn(List.of(channel));

    reader.read(null, DRAFT_ORDER);

    verify(catalog).viewable(null, Entity.ONTOLOGY_SHAPE, List.of(order));
    verify(catalog).viewable(null, Entity.ONTOLOGY_PROPERTY, List.of(channel));
    verify(catalog, never()).viewable(any(), anyString(), anyCollection());
  }

  @Test
  void theShapesOfAReleaseAreReadFromEveryPageOfItsMembers() {
    final List<OntologyShape> members = new ArrayList<>();
    IntStream.rangeClosed(1, OntologyVersion.SHAPE_MEMBERS_READ)
        .forEach(shape -> members.add(released(shape, PRODUCT_IRI)));
    final OntologyShape onTheFirstPage = released(7, ORDER_IRI);
    members.set(6, onTheFirstPage);
    final OntologyShape onTheSecondPage =
        released(OntologyVersion.SHAPE_MEMBERS_READ + 2, ORDER_IRI);
    members.add(released(OntologyVersion.SHAPE_MEMBERS_READ + 1, PRODUCT_IRI));
    members.add(onTheSecondPage);
    final OntologyVersion release = release(members);

    assertEquals(
        List.of(onTheFirstPage.getId(), onTheSecondPage.getId()),
        release.shapesTargeting(store, ONTOLOGY, ORDER_IRI).stream()
            .map(OntologyShape::getId)
            .toList());
  }

  @Test
  void aReleaseAuthorizesTheClassRowsItWasGivenAndNotTheirIds() {
    final OntologyConcept released =
        new OntologyConcept().withId(new UUID(4, 1)).withIri(PRODUCT_IRI);
    when(catalog.viewable(null, Entity.ONTOLOGY_CONCEPT, List.of(released)))
        .thenReturn(Map.of(released.getId(), released));

    final Set<UUID> viewable =
        release(List.of()).viewable(catalog, null, Entity.ONTOLOGY_CONCEPT, List.of(released));

    assertEquals(Set.of(released.getId()), viewable);
    verify(catalog).viewable(null, Entity.ONTOLOGY_CONCEPT, List.of(released));
    verifyNoMoreInteractions(catalog);
  }

  /** A sealed release whose shape members are {@code shapes}, listed a page at a time by id. */
  private static OntologyVersion release(final List<OntologyShape> shapes) {
    final OntologyReleaseDAO releases = mock(OntologyReleaseDAO.class);
    final CollectionDAO dao = mock(CollectionDAO.class);
    when(dao.ontologyReleaseDAO()).thenReturn(releases);
    final List<OntologyReleaseMember> members =
        shapes.stream()
            .map(
                shape ->
                    new OntologyReleaseMember()
                        .withReleaseId(RELEASE)
                        .withMemberKind(MemberKind.SHAPE)
                        .withMemberId(shape.getId())
                        .withPayload(JsonUtils.valueToTree(shape)))
            .toList();
    final int[] listed = {0};
    when(releases.listMembers(eq(RELEASE), eq(MemberKind.SHAPE.value()), anyString(), anyInt()))
        .thenAnswer(
            call -> {
              // A cursor that never moves would list the first page for ever.
              assertTrue(++listed[0] <= members.size(), "the cursor does not move");
              final String after = call.getArgument(2);
              return members.stream()
                  .filter(member -> member.getMemberId().toString().compareTo(after) > 0)
                  .limit(call.<Integer>getArgument(3))
                  .toList();
            });
    return new OntologyVersion.Release(
        dao,
        new OntologyRelease()
            .withId(RELEASE)
            .withEncodingVersion(OntologyRelease.EncodingVersion.ONTOLOGY_RELEASE_V_1)
            .withOntology(new EntityReference().withId(ONTOLOGY)),
        "shop");
  }

  /** A shape as a release holds it, with an id that sorts in the order of {@code number}. */
  private static OntologyShape released(final int number, final URI target) {
    return new OntologyShape()
        .withId(new UUID(2, number))
        .withName("s" + number)
        .withTargetConcept(target)
        .withOntology(new EntityReference().withId(ONTOLOGY));
  }

  private static void assertRefused(final String message, final Runnable read) {
    final ClientErrorException refused = assertThrows(ClientErrorException.class, read::run);

    assertEquals(409, refused.getResponse().getStatus());
    assertEquals(message, refused.getMessage());
  }

  /** The binding rows of the tables of the class that an answer was read from, in its order. */
  private static List<BindingRow> rows(final Read read) {
    return read.facts().subject().tables().stream().map(MappedTable::row).toList();
  }

  private static BindingRow row(final int table, final OntologyBindingRole role) {
    return row(ORDER, table, role);
  }

  private static BindingRow filtered(
      final UUID type, final int table, final OntologyBindingRole role) {
    final BindingRow plain = row(type, table, role);
    return new BindingRow(
        plain.conceptId(),
        plain.assetId(),
        plain.assetType(),
        plain.assetFqnHash(),
        plain.columns(),
        plain.role(),
        plain.subjectKey(),
        new OntologyRowFilter()
            .withColumn(List.of("title"))
            .withOperator(OntologyRowFilterOperator.NOT_EQUALS)
            .withValue("x"));
  }

  private static BindingRow row(final UUID type, final int table, final OntologyBindingRole role) {
    return new BindingRow(
        type,
        new UUID(0, table),
        OntologyBindingAssetType.TABLE,
        "hash" + table,
        List.of(),
        role,
        List.of(List.of("id")),
        null);
  }

  private static OntologyShape shape(
      final int id,
      final String name,
      final URI target,
      final OntologyShapeConstraint... constraints) {
    return new OntologyShape()
        .withId(new UUID(1, id))
        .withName(name)
        .withTargetConcept(target)
        .withConstraints(List.of(constraints));
  }

  private static OntologyShapeConstraint on(final URI path) {
    return new OntologyShapeConstraint().withId(path.getFragment()).withPath(path);
  }

  private static OntologyProperty property(final int id, final URI iri) {
    return new OntologyProperty()
        .withId(new UUID(3, id))
        .withIri(iri)
        .withKind(OntologyPropertyKind.DATA);
  }
}
