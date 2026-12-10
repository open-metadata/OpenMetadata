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

package org.openmetadata.service.rdf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.apache.jena.rdf.model.Model;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.OntologyShapeUnsupportedConstruct;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.OntologyLiteral;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeSeverity;
import org.openmetadata.schema.type.OntologyShapeValue;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.exception.BadRequestException;

class OntologyShaclRoundTripTest {
  private static final URI PERSON = URI.create("https://example.org/onto/Person");
  private static final URI NAME = URI.create("https://example.org/onto/name");
  private static final URI AGE = URI.create("https://example.org/onto/age");
  private static final URI STATUS = URI.create("https://example.org/onto/status");
  private static final URI XSD_INTEGER = URI.create("http://www.w3.org/2001/XMLSchema#integer");

  @Test
  void exportedShapesImportBackWithEveryConstraintIdAndTheirOrder() {
    final OntologyShape person =
        shape(
            "Person shape",
            PERSON,
            OntologyShapeSeverity.WARNING,
            new OntologyShapeConstraint()
                .withId("z-first")
                .withPath(NAME)
                .withMinCount(1)
                .withMaxCount(1)
                .withPattern("^[A-Z]"),
            new OntologyShapeConstraint()
                .withId("age.range")
                .withPath(AGE)
                .withDatatypeIri(XSD_INTEGER)
                .withMinInclusive(new OntologyLiteral().withValue("0").withDatatypeIri(XSD_INTEGER))
                .withMaxInclusive(
                    new OntologyLiteral().withValue("150").withDatatypeIri(XSD_INTEGER)),
            new OntologyShapeConstraint()
                .withId("status_in")
                .withPath(STATUS)
                .withClassIri(URI.create("https://example.org/onto/Status"))
                .withIn(
                    List.of(
                        new OntologyShapeValue()
                            .withIri(URI.create("https://example.org/onto/Active")),
                        new OntologyShapeValue()
                            .withLiteral(new OntologyLiteral().withValue("retired")))));
    final OntologyShape empty = shape("Plain", PERSON, OntologyShapeSeverity.VIOLATION);

    final String turtle = turtle(person, empty);
    final OntologyShaclReader.Parsed parsed = OntologyShaclReader.read(turtle);

    assertEquals(List.of(), parsed.unsupported());
    assertEquals(
        List.of("Person shape", "Plain"),
        parsed.shapes().stream().map(OntologyShaclReader.ParsedShape::name).toList());
    final OntologyShaclReader.ParsedShape read = parsed.shapes().get(0);
    assertEquals(PERSON, read.targetConcept());
    assertEquals(OntologyShapeSeverity.WARNING, read.severity());
    assertEquals("Person shape display", read.displayName());
    assertEquals("Person shape description", read.description());
    assertEquals(
        JsonUtils.pojoToJson(person.getConstraints()), JsonUtils.pojoToJson(read.constraints()));
    assertEquals(
        List.of("z-first", "age.range", "status_in"),
        read.constraints().stream().map(OntologyShapeConstraint::getId).toList());
    assertEquals(List.of(), parsed.shapes().get(1).constraints());
  }

  @Test
  void aFileFromElsewhereImportsItsSupportedPartsAndNamesTheRest() {
    final String file =
        """
        @prefix sh: <http://www.w3.org/ns/shacl#> .
        @prefix ex: <https://example.org/onto/> .
        @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .

        ex:PersonShape a sh:NodeShape ;
          sh:targetClass ex:Person ;
          sh:closed true ;
          sh:property [ sh:path ex:name ; sh:minCount 1 ; sh:minLength 2 ] ;
          sh:property [ sh:path ex:age ; sh:datatype xsd:integer ; sh:or ( [ sh:minInclusive 0 ] [ sh:maxInclusive 5 ] ) ] ;
          sh:property [ sh:path [ sh:inversePath ex:knows ] ; sh:minCount 1 ] ;
          sh:property [ sh:path ex:nick ; sh:uniqueLang true ] ;
          sh:sparql [ sh:select "SELECT $this WHERE { }" ] .

        ex:Orphan a sh:NodeShape ; sh:targetNode ex:Alice .
        """;

    final OntologyShaclReader.Parsed parsed = OntologyShaclReader.read(file);

    assertEquals(1, parsed.shapes().size());
    final OntologyShaclReader.ParsedShape person = parsed.shapes().get(0);
    assertEquals("PersonShape", person.name());
    assertEquals(
        List.of("age=null/null", "name=1/null"),
        person.constraints().stream()
            .map(
                c ->
                    c.getPath().toString().replaceAll(".*/", "")
                        + "="
                        + c.getMinCount()
                        + "/"
                        + c.getMaxCount())
            .sorted()
            .toList());
    assertEquals(
        List.of("c1", "c2"),
        person.constraints().stream().map(OntologyShapeConstraint::getId).toList());
    assertEquals(
        List.of(
            "sh:closed",
            "sh:minLength",
            "sh:or",
            "sh:path",
            "sh:property",
            "sh:sparql",
            "sh:targetClass",
            "sh:targetNode",
            "sh:uniqueLang"),
        parsed.unsupported().stream()
            .map(OntologyShapeUnsupportedConstruct::getConstruct)
            .distinct()
            .sorted()
            .toList());
    assertTrue(
        parsed.unsupported().stream()
            .anyMatch(
                item ->
                    item.getConstruct().equals("sh:path") && "PersonShape".equals(item.getShape())),
        "a property path that is not a single IRI is named with its shape");
  }

  @Test
  void aShapeWithoutOneTargetClassIsLeftOutAndNamed() {
    final OntologyShaclReader.Parsed parsed =
        OntologyShaclReader.read(
            """
            @prefix sh: <http://www.w3.org/ns/shacl#> .
            @prefix ex: <https://example.org/onto/> .
            ex:NoTarget a sh:NodeShape ; sh:property [ sh:path ex:name ; sh:minCount 1 ] .
            """);

    assertEquals(List.of(), parsed.shapes());
    assertEquals("sh:targetClass", parsed.unsupported().get(0).getConstruct());
    assertEquals("https://example.org/onto/NoTarget", parsed.unsupported().get(0).getShape());
  }

  @Test
  void textThatIsNotTurtleIsRefused() {
    assertThrows(BadRequestException.class, () -> OntologyShaclReader.read("this is { not turtle"));
  }

  private static String turtle(final OntologyShape... shapes) {
    final Model model =
        OntologyShaclWriter.write(
            new Ontology().withIri(URI.create("https://example.org/onto")), List.of(shapes));
    try {
      return RdfGraphSerializer.asString(model, RdfSerializationFormat.TURTLE);
    } finally {
      model.close();
    }
  }

  private static OntologyShape shape(
      final String name,
      final URI target,
      final OntologyShapeSeverity severity,
      final OntologyShapeConstraint... constraints) {
    return new OntologyShape()
        .withId(UUID.randomUUID())
        .withName(name)
        .withDisplayName(name + " display")
        .withDescription(name + " description")
        .withTargetConcept(target)
        .withSeverity(severity)
        .withConstraints(List.of(constraints));
  }
}
