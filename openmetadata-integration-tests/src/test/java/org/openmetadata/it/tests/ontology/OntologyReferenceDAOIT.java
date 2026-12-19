package org.openmetadata.it.tests.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.openmetadata.it.tests.ontology.OntologyTestDatabase.migrate;
import static org.openmetadata.it.tests.ontology.OntologyTestDatabase.withDatabase;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.apache.commons.codec.digest.DigestUtils;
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
    ConnectionType dialect = ScratchDatabase.dialect();
    withDatabase(
        handle -> {
          migrate(handle, dialect);
          var collection = handle.attach(CollectionDAO.class);
          var dao = collection.ontologyReferenceDAO();
          UUID ontology = UUID.randomUUID();
          UUID otherOntology = UUID.randomUUID();
          String iri = "urn:example:Account";
          String hash = DigestUtils.sha256Hex(iri);

          OntologyShape liveShape = shape(ontology, "LiveShape", false);
          OntologyShape deletedShape = shape(ontology, "DeletedShape", true);
          OntologyShape otherShape = shape(otherOntology, "OtherShape", false);
          collection.ontologyShapeDAO().insert(liveShape, liveShape.getFullyQualifiedName());
          collection.ontologyShapeDAO().insert(deletedShape, deletedShape.getFullyQualifiedName());
          collection.ontologyShapeDAO().insert(otherShape, otherShape.getFullyQualifiedName());
          dao.insert(
              reference(
                  ontology, "ontologyShape", liveShape.getId(), OntologyReferenceRole.DOMAIN, iri),
              hash);
          dao.insert(
              reference(
                  ontology,
                  "ontologyShape",
                  deletedShape.getId(),
                  OntologyReferenceRole.DOMAIN,
                  iri),
              hash);
          dao.insert(
              reference(
                  otherOntology,
                  "ontologyShape",
                  otherShape.getId(),
                  OntologyReferenceRole.DOMAIN,
                  iri),
              hash);

          OntologyAxiom subClass = axiom(ontology, "Sub", OntologyAxiomType.SUBCLASS_OF, false);
          OntologyAxiom disjoint = axiom(ontology, "Disj", OntologyAxiomType.DISJOINT_WITH, false);
          OntologyAxiom deletedAxiom =
              axiom(ontology, "DelSub", OntologyAxiomType.SUBCLASS_OF, true);
          OntologyAxiom otherAxiom =
              axiom(otherOntology, "OtherSub", OntologyAxiomType.SUBCLASS_OF, false);
          collection.ontologyAxiomDAO().insert(subClass, subClass.getFullyQualifiedName());
          collection.ontologyAxiomDAO().insert(disjoint, disjoint.getFullyQualifiedName());
          collection.ontologyAxiomDAO().insert(deletedAxiom, deletedAxiom.getFullyQualifiedName());
          collection.ontologyAxiomDAO().insert(otherAxiom, otherAxiom.getFullyQualifiedName());
          for (OntologyAxiom a : List.of(subClass, disjoint, deletedAxiom)) {
            dao.insert(
                reference(
                    ontology, "ontologyAxiom", a.getId(), OntologyReferenceRole.AXIOM_SUBJECT, iri),
                hash);
          }
          dao.insert(
              reference(
                  otherOntology,
                  "ontologyAxiom",
                  otherAxiom.getId(),
                  OntologyReferenceRole.AXIOM_SUBJECT,
                  iri),
              hash);

          OntologyProperty displayProp = property(ontology, "displayProp", true, false);
          OntologyProperty inverseProp = property(ontology, "inverseProp", false, false);
          OntologyProperty deletedProp = property(ontology, "deletedProp", true, true);
          OntologyProperty otherProp = property(otherOntology, "otherProp", true, false);
          collection.ontologyPropertyDAO().insert(displayProp, displayProp.getFullyQualifiedName());
          collection.ontologyPropertyDAO().insert(inverseProp, inverseProp.getFullyQualifiedName());
          collection.ontologyPropertyDAO().insert(deletedProp, deletedProp.getFullyQualifiedName());
          collection.ontologyPropertyDAO().insert(otherProp, otherProp.getFullyQualifiedName());
          dao.insert(
              reference(
                  ontology,
                  "ontologyProperty",
                  displayProp.getId(),
                  OntologyReferenceRole.DOMAIN,
                  iri),
              hash);
          dao.insert(
              reference(
                  ontology,
                  "ontologyProperty",
                  deletedProp.getId(),
                  OntologyReferenceRole.DOMAIN,
                  iri),
              hash);
          dao.insert(
              reference(
                  otherOntology,
                  "ontologyProperty",
                  otherProp.getId(),
                  OntologyReferenceRole.DOMAIN,
                  iri),
              hash);
          dao.insert(
              reference(
                  ontology,
                  "ontologyProperty",
                  inverseProp.getId(),
                  OntologyReferenceRole.INVERSE,
                  iri),
              hash);

          handle.useTransaction(
              TransactionIsolationLevel.READ_COMMITTED,
              ignored -> {
                assertEquals(List.of("LiveShape"), dao.shapesNaming(ontology, hash, 10, ""));
                assertEquals(1, dao.ancestors(ontology, List.of(hash), 10, "").size());
                assertEquals(1, dao.disjointAxioms(ontology, List.of(hash), 10, "").size());
                assertEquals(2, dao.axiomsOfSubjects(ontology, List.of(hash), 10, "").size());
                assertEquals(1, dao.incomingInverses(ontology, List.of(hash), 10, "").size());
                assertEquals(1, dao.displayNameSiblings(ontology, List.of(hash), 10).size());
                assertEquals(8, dao.referencing(ontology, List.of(hash), 20).size());
              });
        });
  }

  private static OntologyShape shape(UUID ontology, String name, boolean deleted) {
    UUID id = UUID.randomUUID();
    return new OntologyShape()
        .withId(id)
        .withName(name)
        .withFullyQualifiedName(ontology + "." + name)
        .withOntology(new EntityReference().withId(ontology).withType("ontology"))
        .withUpdatedAt(1L)
        .withUpdatedBy("admin")
        .withDeleted(deleted);
  }

  private static OntologyAxiom axiom(
      UUID ontology, String name, OntologyAxiomType type, boolean deleted) {
    UUID id = UUID.randomUUID();
    return new OntologyAxiom()
        .withId(id)
        .withName(name)
        .withFullyQualifiedName(ontology + "." + name)
        .withOntology(new EntityReference().withId(ontology).withType("ontology"))
        .withAxiomType(type)
        .withUpdatedAt(1L)
        .withUpdatedBy("admin")
        .withDeleted(deleted);
  }

  private static OntologyProperty property(
      UUID ontology, String name, boolean isDisplayName, boolean deleted) {
    UUID id = UUID.randomUUID();
    return new OntologyProperty()
        .withId(id)
        .withName(name)
        .withFullyQualifiedName(ontology + "." + name)
        .withOntology(new EntityReference().withId(ontology).withType("ontology"))
        .withIri(URI.create("urn:example:prop:" + id))
        .withKind(OntologyPropertyKind.OBJECT)
        .withIsDisplayName(isDisplayName)
        .withUpdatedAt(1L)
        .withUpdatedBy("admin")
        .withDeleted(deleted);
  }

  private static OntologyReference reference(
      UUID ontology, String sourceType, UUID source, OntologyReferenceRole role, String iri) {
    return new OntologyReference()
        .withOntologyId(ontology)
        .withSource(new EntityReference().withType(sourceType).withId(source))
        .withRole(role)
        .withIri(URI.create(iri));
  }

  private static OntologyReference reference(UUID ontology, UUID source, String iri) {
    return reference(ontology, "ontologyProperty", source, OntologyReferenceRole.DOMAIN, iri);
  }
}
