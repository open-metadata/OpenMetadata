package org.openmetadata.it.tests.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.openmetadata.it.tests.ontology.OntologyTestDatabase.migrate;
import static org.openmetadata.it.tests.ontology.OntologyTestDatabase.withDatabase;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.apache.commons.codec.digest.DigestUtils;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.transaction.TransactionIsolationLevel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.schema.entity.data.OntologyAxiom;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.OntologyAxiomType;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyReference;
import org.openmetadata.schema.type.OntologyReferenceRole;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

@Execution(ExecutionMode.CONCURRENT)
class OntologyReferenceDAOIT {
  @Test
  void reverseLookupIsExactAndScopedToTheOwningModule() {
    ConnectionType dialect = ScratchDatabase.dialect();
    withDatabase(
        handle -> {
          migrate(handle, dialect);
          var dao = handle.attach(CollectionDAO.class).ontologyReferenceDAO();
          UUID ontology = UUID.randomUUID();
          UUID source = UUID.randomUUID();
          List<String> iris =
              List.of(
                  "urn:example:Customer",
                  "URN:example:Customer",
                  "urn:example:café",
                  "urn:example:café");
          for (String iri : iris) {
            dao.insert(reference(ontology, source, iri), DigestUtils.sha256Hex(iri));
          }
          String selected = iris.getFirst();
          dao.insert(
              reference(UUID.randomUUID(), UUID.randomUUID(), selected),
              DigestUtils.sha256Hex(selected));
          // A hash match must still compare the full IRI.
          dao.insert(
              reference(ontology, UUID.randomUUID(), "urn:wrong"), DigestUtils.sha256Hex(selected));
          for (String iri : iris) {
            var matches = dao.list(ontology, DigestUtils.sha256Hex(iri), iri, "", "", "", 10);
            assertEquals(1, matches.size());
            assertEquals(iri, matches.getFirst().getIri().toString());
            assertEquals(source, matches.getFirst().getSource().getId());
            assertEquals(1, dao.count(ontology, DigestUtils.sha256Hex(iri), iri));
          }
          migrate(handle, dialect);
          assertEquals(1, dao.count(ontology, DigestUtils.sha256Hex(selected), selected));
        });
  }

  @Test
  void referencesHaveStablePagingAndShareTheirWritersTransaction() {
    ConnectionType dialect = ScratchDatabase.dialect();
    withDatabase(
        handle -> {
          migrate(handle, dialect);
          var dao = handle.attach(CollectionDAO.class).ontologyReferenceDAO();
          UUID ontology = UUID.randomUUID();
          UUID source = UUID.randomUUID();
          String iri = "urn:target";
          String hash = DigestUtils.sha256Hex(iri);
          OntologyReference domain =
              reference(ontology, source, iri).withRole(OntologyReferenceRole.DOMAIN);
          OntologyReference range =
              reference(ontology, source, iri).withRole(OntologyReferenceRole.RANGE);
          dao.insert(range, hash);
          dao.insert(domain, hash);
          var first = dao.list(ontology, hash, iri, "", "", "", 1).getFirst();
          assertEquals(OntologyReferenceRole.DOMAIN, first.getRole());
          var second =
              dao.list(
                      ontology,
                      hash,
                      iri,
                      first.getSource().getType(),
                      first.getSource().getId().toString(),
                      first.getRole().value(),
                      1)
                  .getFirst();
          assertEquals(OntologyReferenceRole.RANGE, second.getRole());
          assertThrows(
              IllegalStateException.class,
              () ->
                  handle.useTransaction(
                      ignored -> {
                        dao.delete("ontologyProperty", source);
                        throw new IllegalStateException("Rollback definition write");
                      }));
          assertEquals(2, dao.count(ontology, hash, iri));
          dao.delete("ontologyConcept", source);
          assertEquals(2, dao.count(ontology, hash, iri));
          dao.delete("ontologyProperty", source);
          assertEquals(0, dao.count(ontology, hash, iri));
        });
  }

  @Test
  void scopedReferenceJoinsReturnOnlyLiveRowsOfOwningOntology() {
    final ConnectionType dialect = ScratchDatabase.dialect();
    withDatabase(
        handle -> {
          migrate(handle, dialect);
          final ScopedFixture fixture = ScopedFixture.create(handle, "urn:example:Account");
          seedShapes(fixture);
          seedAxioms(fixture);
          seedProperties(fixture);
          handle.useTransaction(
              TransactionIsolationLevel.READ_COMMITTED, ignored -> assertScopedQueries(fixture));
        });
  }

  private static void seedShapes(final ScopedFixture fixture) {
    insertShape(fixture, shape(fixture.ontology(), "LiveShape", false));
    insertShape(fixture, shape(fixture.ontology(), "DeletedShape", true));
    insertShape(fixture, shape(fixture.otherOntology(), "OtherShape", false));
  }

  private static void insertShape(final ScopedFixture fixture, final OntologyShape row) {
    fixture.collection().ontologyShapeDAO().insert(row, row.getFullyQualifiedName());
    fixture.insertReference(
        row.getOntology().getId(),
        Entity.ONTOLOGY_SHAPE,
        row.getId(),
        OntologyReferenceRole.DOMAIN);
  }

  private static void seedAxioms(final ScopedFixture fixture) {
    insertAxiom(fixture, axiom(fixture.ontology(), "Sub", OntologyAxiomType.SUBCLASS_OF, false));
    insertAxiom(fixture, axiom(fixture.ontology(), "Disj", OntologyAxiomType.DISJOINT_WITH, false));
    insertAxiom(fixture, axiom(fixture.ontology(), "DelSub", OntologyAxiomType.SUBCLASS_OF, true));
    insertAxiom(
        fixture, axiom(fixture.otherOntology(), "OtherSub", OntologyAxiomType.SUBCLASS_OF, false));
  }

  private static void insertAxiom(final ScopedFixture fixture, final OntologyAxiom row) {
    fixture.collection().ontologyAxiomDAO().insert(row, row.getFullyQualifiedName());
    fixture.insertReference(
        row.getOntology().getId(),
        Entity.ONTOLOGY_AXIOM,
        row.getId(),
        OntologyReferenceRole.AXIOM_SUBJECT);
  }

  private static void seedProperties(final ScopedFixture fixture) {
    insertProperty(
        fixture,
        property(fixture.ontology(), "displayProp", true, false),
        OntologyReferenceRole.DOMAIN);
    insertProperty(
        fixture,
        property(fixture.ontology(), "deletedProp", true, true),
        OntologyReferenceRole.DOMAIN);
    insertProperty(
        fixture,
        property(fixture.otherOntology(), "otherProp", true, false),
        OntologyReferenceRole.DOMAIN);
    insertProperty(
        fixture,
        property(fixture.ontology(), "inverseProp", false, false),
        OntologyReferenceRole.INVERSE);
  }

  private static void insertProperty(
      final ScopedFixture fixture, final OntologyProperty row, final OntologyReferenceRole role) {
    fixture.collection().ontologyPropertyDAO().insert(row, row.getFullyQualifiedName());
    fixture.insertReference(row.getOntology().getId(), Entity.ONTOLOGY_PROPERTY, row.getId(), role);
  }

  private static void assertScopedQueries(final ScopedFixture fixture) {
    final var dao = fixture.collection().ontologyReferenceDAO();
    final List<String> hashes = List.of(fixture.hash());
    assertEquals(
        List.of("LiveShape"), dao.shapesNaming(fixture.ontology(), fixture.hash(), 10, ""));
    assertEquals(1, dao.ancestors(fixture.ontology(), hashes, 10, "").size());
    assertEquals(1, dao.disjointAxioms(fixture.ontology(), hashes, 10, "").size());
    assertEquals(2, dao.axiomsOfSubjects(fixture.ontology(), hashes, 10, "").size());
    assertEquals(1, dao.incomingInverses(fixture.ontology(), hashes, 10, "").size());
    assertEquals(1, dao.displayNameSiblings(fixture.ontology(), hashes, 10).size());
    assertEquals(8, dao.referencing(fixture.ontology(), hashes, 20).size());
  }

  private record ScopedFixture(
      CollectionDAO collection, UUID ontology, UUID otherOntology, String iri, String hash) {
    private static ScopedFixture create(final Handle handle, final String iri) {
      return new ScopedFixture(
          handle.attach(CollectionDAO.class),
          UUID.randomUUID(),
          UUID.randomUUID(),
          iri,
          DigestUtils.sha256Hex(iri));
    }

    private void insertReference(
        final UUID ontologyId,
        final String sourceType,
        final UUID sourceId,
        final OntologyReferenceRole role) {
      collection
          .ontologyReferenceDAO()
          .insert(reference(ontologyId, sourceType, sourceId, role, iri), hash);
    }
  }

  private static OntologyShape shape(
      final UUID ontology, final String name, final boolean deleted) {
    final UUID id = UUID.randomUUID();
    return new OntologyShape()
        .withId(id)
        .withName(name)
        .withFullyQualifiedName(ontology + "." + name)
        .withOntology(new EntityReference().withId(ontology).withType(Entity.ONTOLOGY))
        .withUpdatedAt(1L)
        .withUpdatedBy(Entity.ADMIN_USER_NAME)
        .withDeleted(deleted);
  }

  private static OntologyAxiom axiom(
      final UUID ontology, final String name, final OntologyAxiomType type, final boolean deleted) {
    final UUID id = UUID.randomUUID();
    return new OntologyAxiom()
        .withId(id)
        .withName(name)
        .withFullyQualifiedName(ontology + "." + name)
        .withOntology(new EntityReference().withId(ontology).withType(Entity.ONTOLOGY))
        .withAxiomType(type)
        .withUpdatedAt(1L)
        .withUpdatedBy(Entity.ADMIN_USER_NAME)
        .withDeleted(deleted);
  }

  private static OntologyProperty property(
      final UUID ontology, final String name, final boolean isDisplayName, final boolean deleted) {
    final UUID id = UUID.randomUUID();
    return new OntologyProperty()
        .withId(id)
        .withName(name)
        .withFullyQualifiedName(ontology + "." + name)
        .withOntology(new EntityReference().withId(ontology).withType(Entity.ONTOLOGY))
        .withIri(URI.create("urn:example:prop:" + id))
        .withKind(OntologyPropertyKind.OBJECT)
        .withIsDisplayName(isDisplayName)
        .withUpdatedAt(1L)
        .withUpdatedBy(Entity.ADMIN_USER_NAME)
        .withDeleted(deleted);
  }

  private static OntologyReference reference(
      final UUID ontology,
      final String sourceType,
      final UUID source,
      final OntologyReferenceRole role,
      final String iri) {
    return new OntologyReference()
        .withOntologyId(ontology)
        .withSource(new EntityReference().withType(sourceType).withId(source))
        .withRole(role)
        .withIri(URI.create(iri));
  }

  private static OntologyReference reference(
      final UUID ontology, final UUID source, final String iri) {
    return reference(ontology, Entity.ONTOLOGY_PROPERTY, source, OntologyReferenceRole.DOMAIN, iri);
  }
}
