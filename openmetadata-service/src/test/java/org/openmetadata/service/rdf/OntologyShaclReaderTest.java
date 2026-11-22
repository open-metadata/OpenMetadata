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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URI;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.openmetadata.schema.api.data.OntologyShapeUnsupportedConstruct;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.service.exception.BadRequestException;

/** What the SHACL reader keeps, reports and refuses; every report is named in the result. */
class OntologyShaclReaderTest {
  private static final String HEAD =
      """
      @prefix sh: <http://www.w3.org/ns/shacl#> .
      @prefix ex: <https://example.org/onto/> .
      @prefix xsd: <http://www.w3.org/2001/XMLSchema#> .
      @prefix rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> .
      """;

  @Test
  @Timeout(value = 20, unit = TimeUnit.SECONDS)
  void aListThatLoopsBackOnItselfIsReportedAndItsConstraintLeftOut() {
    final String file =
        HEAD
            + """
            ex:S a sh:NodeShape ; sh:targetClass ex:P ; sh:property ex:Sp .
            ex:Sp sh:path ex:name ; sh:in _:l1 .
            _:l1 rdf:first "a" ; rdf:rest _:l1 .
            """;

    final OntologyShaclReader.Parsed parsed = OntologyShaclReader.read(file);

    assertEquals(
        List.of(
            "sh:in: The value is not a well-formed list of at most 1000 IRIs and literals; the"
                + " constraint was left out",
            "sh:property: A property shape with no supported constraint was left out"),
        reports(parsed));
    assertEquals(List.of(), parsed.shapes().getFirst().constraints());
  }

  @Test
  @Timeout(value = 20, unit = TimeUnit.SECONDS)
  void aListThatEndsEarlyOrRunsPastTheCellCapIsReported() {
    final StringBuilder longList = new StringBuilder("( ");
    for (int cell = 0; cell <= OntologyShaclReader.MAX_LIST_CELLS; cell++) {
      longList.append("\"v").append(cell).append("\" ");
    }
    final String unterminated =
        HEAD
            + """
            ex:S a sh:NodeShape ; sh:targetClass ex:P ;
              sh:property [ sh:path ex:name ; sh:minCount 1 ; sh:in _:l1 ] .
            _:l1 rdf:first "a" .
            """;
    final String tooLong =
        HEAD
            + "ex:S a sh:NodeShape ; sh:targetClass ex:P ; sh:property [ sh:path ex:name ;"
            + " sh:minCount 1 ; sh:in "
            + longList
            + ") ] .\n";

    final OntologyShaclReader.Parsed ended = OntologyShaclReader.read(unterminated);
    final OntologyShaclReader.Parsed overCap = OntologyShaclReader.read(tooLong);

    for (final OntologyShaclReader.Parsed parsed : List.of(ended, overCap)) {
      assertEquals(
          List.of(
              "sh:in: The value is not a well-formed list of at most 1000 IRIs and literals; the"
                  + " constraint was left out"),
          reports(parsed));
      assertEquals(
          Integer.valueOf(1), parsed.shapes().getFirst().constraints().getFirst().getMinCount());
      assertNull(parsed.shapes().getFirst().constraints().getFirst().getIn());
    }
  }

  @Test
  void aPredicateWithTwoValuesIsReportedAndTheFirstInLexicalOrderIsKept() {
    final String file =
        HEAD
            + """
            ex:S a sh:NodeShape ; sh:name "Zed" , "Alpha" ; sh:targetClass ex:P ;
              sh:property [ sh:path ex:knows ; sh:class ex:B , ex:A ; sh:pattern "b$" , "^a" ;
                            sh:datatype xsd:string , xsd:integer ; sh:minCount 2 , 1 ] .
            """;

    final OntologyShaclReader.Parsed parsed = OntologyShaclReader.read(file);

    final String once = "Only one value is held; the first in lexical order was used";
    assertEquals(
        List.of(
            "sh:name: " + once,
            "sh:minCount: " + once,
            "sh:class: " + once,
            "sh:datatype: " + once,
            "sh:pattern: " + once),
        reports(parsed));
    assertEquals("Alpha", parsed.shapes().getFirst().name());
    final OntologyShapeConstraint kept = parsed.shapes().getFirst().constraints().getFirst();
    assertEquals(Integer.valueOf(1), kept.getMinCount());
    assertEquals(URI.create("https://example.org/onto/A"), kept.getClassIri());
    assertEquals(URI.create("http://www.w3.org/2001/XMLSchema#integer"), kept.getDatatypeIri());
    assertEquals("^a", kept.getPattern());
  }

  @Test
  void aLanguageTaggedLiteralIsReportedAndItsConstraintLeftOut() {
    final String file =
        HEAD
            + """
            ex:S a sh:NodeShape ; sh:targetClass ex:P ;
              sh:property [ sh:path ex:label ; sh:minCount 1 ; sh:in ( "chat"@fr "cat"@en ) ] ,
                          [ sh:path ex:title ; sh:minCount 1 ; sh:minInclusive "a"@en ; sh:maxInclusive "z" ] .
            """;

    final OntologyShaclReader.Parsed parsed = OntologyShaclReader.read(file);

    assertEquals(
        List.of(
            "sh:in: A list value that is not an IRI or a plain or typed literal is not held; the"
                + " constraint was left out",
            "sh:minInclusive: A language-tagged literal is not held; the constraint was left out"),
        reports(parsed).stream().sorted().toList());
    final List<OntologyShapeConstraint> constraints = parsed.shapes().getFirst().constraints();
    assertEquals(2, constraints.size());
    assertNull(constraints.get(0).getIn());
    assertNull(constraints.get(1).getMinInclusive());
    assertEquals("z", constraints.get(1).getMaxInclusive().getValue());
  }

  @Test
  void aSuffixThatTellsTwoEqualNamesApartStaysWithinTheNameLength() {
    final String name = "n".repeat(256);
    final String file =
        HEAD
            + "ex:S1 a sh:NodeShape ; sh:name \""
            + name
            + "\" ; sh:targetClass ex:P ; sh:property [ sh:path ex:a ; sh:minCount 1 ] .\n"
            + "ex:S2 a sh:NodeShape ; sh:name \""
            + name
            + "\" ; sh:targetClass ex:P ; sh:property [ sh:path ex:a ; sh:minCount 1 ] .\n";

    final List<String> names =
        OntologyShaclReader.read(file).shapes().stream()
            .map(OntologyShaclReader.ParsedShape::name)
            .toList();

    assertEquals(List.of("n".repeat(255) + "2", "n".repeat(256)), names);
  }

  @Test
  void aNameLongerThanTheLimitIsKeptSoTheCallerCanRefuseIt() {
    final String file =
        HEAD
            + "ex:S1 a sh:NodeShape ; sh:name \""
            + "n".repeat(300)
            + "\" ; sh:targetClass ex:P ; sh:property [ sh:path ex:a ; sh:minCount 1 ] .\n";

    assertEquals(300, OntologyShaclReader.read(file).shapes().getFirst().name().length());
  }

  @Test
  void aFileOverTheShapeCapIsRefused() {
    final StringBuilder file = new StringBuilder(HEAD);
    for (int shape = 0; shape <= OntologyShaclReader.MAX_SHAPES; shape++) {
      file.append("ex:S").append(shape).append(" a sh:NodeShape ; sh:targetClass ex:P .\n");
    }

    final BadRequestException refused =
        assertThrows(BadRequestException.class, () -> OntologyShaclReader.read(file.toString()));

    assertEquals("A file holds at most 1000 shapes", refused.getMessage());
  }

  @Test
  void aRelativeIdentifierIsRefused() {
    assertThrows(
        BadRequestException.class,
        () ->
            OntologyShaclReader.read(
                "@prefix sh: <http://www.w3.org/ns/shacl#> .\n<relative> a sh:NodeShape .\n"));
  }

  private static List<String> reports(final OntologyShaclReader.Parsed parsed) {
    return parsed.unsupported().stream()
        .map(
            (OntologyShapeUnsupportedConstruct item) ->
                item.getConstruct() + ": " + item.getMessage())
        .toList();
  }
}
