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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.rdf.OntologyReleaseExportFixture.CUSTOMER;
import static org.openmetadata.service.rdf.OntologyReleaseExportFixture.EX;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.api.data.OntologyReleaseExportOptions;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeSeverity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.ontology.OntologyReleaseManifest;
import org.openmetadata.service.rdf.OntologyReleaseExportFixture.Sealed;

/** Shapes in a sealed release: exported as SHACL, and invisible to the OWL graph formats. */
class OntologyReleaseShapeExportTest {
  private static final OntologyShape SHAPE =
      new OntologyShape()
          .withId(OntologyReleaseExportFixture.id("customer-shape"))
          .withName("CustomerShape")
          .withDisplayName("Customer shape")
          .withDescription("")
          .withOntology(OntologyReleaseExportFixture.ROOT.getEntityReference())
          .withTargetConcept(CUSTOMER.getIri())
          .withSeverity(OntologyShapeSeverity.INFO)
          .withConstraints(
              List.of(
                  new OntologyShapeConstraint()
                      .withId("buys")
                      .withPath(URI.create(EX + "buysFrom"))
                      .withMinCount(1),
                  new OntologyShapeConstraint()
                      .withId("buys-max")
                      .withPath(URI.create(EX + "buysFrom"))
                      .withMaxCount(5)));

  private static final Sealed WITH_SHAPE = sealed(true);
  private static final Sealed WITHOUT_SHAPE = sealed(false);

  @Test
  void shaclExportReadsBackWithTheConstraintIdsOfTheSealedShape() {
    final String shacl =
        OntologyReleaseExporter.render(
            WITH_SHAPE.release(),
            WITH_SHAPE.members(),
            OntologyExportFormat.SHACL,
            new OntologyReleaseExportOptions(),
            BoundAssetLinks.NONE);

    final var parsed = OntologyShaclReader.read(shacl);

    assertEquals(List.of(), parsed.unsupported());
    assertEquals(1, parsed.shapes().size());
    final var shape = parsed.shapes().getFirst();
    assertEquals("CustomerShape", shape.name());
    assertEquals(CUSTOMER.getIri(), shape.targetConcept());
    assertEquals(OntologyShapeSeverity.INFO, shape.severity());
    assertEquals(
        List.of("buys", "buys-max"),
        shape.constraints().stream().map(OntologyShapeConstraint::getId).toList());
  }

  @Test
  void aReleaseWithoutShapesExportsEmptyShacl() {
    final String shacl =
        OntologyReleaseExporter.render(
            WITHOUT_SHAPE.release(),
            WITHOUT_SHAPE.members(),
            OntologyExportFormat.SHACL,
            new OntologyReleaseExportOptions(),
            BoundAssetLinks.NONE);

    assertEquals(List.of(), OntologyShaclReader.read(shacl).shapes());
  }

  @Test
  void theOwlGraphOfAReleaseIsTheSameWithOrWithoutItsShapes() {
    final var options = new OntologyReleaseExportOptions();
    final String with =
        OntologyReleaseExporter.render(
            WITH_SHAPE.release(),
            WITH_SHAPE.members(),
            OntologyExportFormat.TURTLE,
            options,
            BoundAssetLinks.NONE);
    final String without =
        OntologyReleaseExporter.render(
            WITHOUT_SHAPE.release(),
            WITHOUT_SHAPE.members(),
            OntologyExportFormat.TURTLE,
            options,
            BoundAssetLinks.NONE);

    assertTrue(
        OntologyReleaseExportFixture.turtle(with)
            .isIsomorphicWith(OntologyReleaseExportFixture.turtle(without)),
        "a shape adds no statement to the OWL graph");
  }

  @Test
  void aSealedShapeChangesTheDigestAndStillVerifies() {
    assertNotEquals(
        WITHOUT_SHAPE.release().getContentDigest(), WITH_SHAPE.release().getContentDigest());
    OntologyReleaseManifest.verify(WITH_SHAPE.release(), WITH_SHAPE.members());
  }

  @Test
  void boundAssetLinksAreRefusedForShacl() {
    final var refused =
        assertThrows(
            BadRequestException.class,
            () ->
                OntologyReleaseExporter.render(
                    WITH_SHAPE.release(),
                    WITH_SHAPE.members(),
                    OntologyExportFormat.SHACL,
                    new OntologyReleaseExportOptions().withIncludeBoundAssets(true),
                    BoundAssetLinks.NONE));
    assertEquals("Bound asset links cannot be written to shacl", refused.getMessage());
  }

  private static Sealed sealed(final boolean withShape) {
    final List<OntologyDefinition> definitions = new ArrayList<>();
    definitions.add(CUSTOMER);
    definitions.add(OntologyReleaseExportFixture.property("buysFrom", "soldTo"));
    if (withShape) {
      definitions.add(SHAPE);
    }
    return OntologyReleaseExportFixture.seal(definitions);
  }
}
