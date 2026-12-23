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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateOntologyProperty;
import org.openmetadata.schema.api.data.CreateOntologyShape;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyReleaseChangeType;
import org.openmetadata.schema.type.OntologyReleaseMemberChange;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.schema.type.OntologyShapeSeverity;
import org.openmetadata.sdk.models.ListParams;

/** What a shape edit does to the working state, the working diff and the publication status. */
@ExtendWith(TestNamespaceExtension.class)
class IndependentOntologyShapeStatusIT extends BaseOntologyApprovalIT {

  @Test
  void editingASealedShapeIsOneUnpublishedChangeOnTheSingleReadAndOnTheList(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    declareModel(ontology);
    final OntologyShape shape =
        SdkClients.adminClient().ontologyShapes().create(request(ontology, "PersonShape"));
    activate(ns, ontology);
    assertEquals(0, unpublishedOnSingleRead(ontology));
    assertEquals(0, unpublishedOnList(ontology));

    SdkClients.adminClient()
        .ontologyShapes()
        .update(shape.getId(), shape.withSeverity(OntologyShapeSeverity.WARNING));

    assertEquals(1, unpublishedOnSingleRead(ontology));
    assertEquals(1, unpublishedOnList(ontology));
  }

  @Test
  void everyShapeWriteMovesTheWorkingRevisionAndTheWorkingDiffListsTheEditedShape(
      final TestNamespace ns) {
    final Ontology ontology = createOntology(ns);
    declareModel(ontology);
    final var service = SdkClients.adminClient().ontologyShapes();
    long revision = workingRevision(ontology);

    final OntologyShape shape = service.create(request(ontology, "PersonShape"));
    final long afterCreate = workingRevision(ontology);
    assertTrue(afterCreate > revision, "create");

    activate(ns, ontology);
    final long afterActivation = workingRevision(ontology);
    service.update(shape.getId(), shape.withSeverity(OntologyShapeSeverity.WARNING));
    final long afterUpdate = workingRevision(ontology);
    assertTrue(afterUpdate > afterActivation, "update");
    final List<OntologyReleaseMemberChange> diff =
        SdkClients.adminClient().ontologies().workingDiff(ontology.getId(), 100, null).getData();
    assertEquals(
        List.of("SHAPE:CHANGED:" + shape.getId()),
        diff.stream()
            .map(
                row ->
                    row.getMemberKind() + ":" + row.getChangeType() + ":" + row.getEntity().getId())
            .toList());
    assertEquals(OntologyReleaseChangeType.CHANGED, diff.getFirst().getChangeType());

    service.delete(shape.getId().toString());
    assertTrue(workingRevision(ontology) > afterUpdate, "delete");
  }

  private static int unpublishedOnSingleRead(final Ontology ontology) {
    return SdkClients.adminClient()
        .ontologies()
        .get(ontology.getId().toString(), "publicationStatus")
        .getPublicationStatus()
        .getUnpublishedChanges();
  }

  private static int unpublishedOnList(final Ontology ontology) {
    return SdkClients.adminClient()
        .ontologies()
        .list(new ListParams().setLimit(1000).setFields("publicationStatus"))
        .getData()
        .stream()
        .filter(listed -> listed.getId().equals(ontology.getId()))
        .findFirst()
        .orElseThrow()
        .getPublicationStatus()
        .getUnpublishedChanges();
  }

  private static long workingRevision(final Ontology ontology) {
    return SdkClients.adminClient().ontologies().state(ontology.getId()).getWorkingRevision();
  }

  private static void declareModel(final Ontology ontology) {
    declareClass(ontology, "Person", model("Person"));
    SdkClients.adminClient()
        .ontologyProperties()
        .create(
            new CreateOntologyProperty()
                .withName("name")
                .withOntology(ontology.getFullyQualifiedName())
                .withIri(model("name"))
                .withKind(OntologyPropertyKind.DATA));
  }

  private static CreateOntologyShape request(final Ontology ontology, final String name) {
    return new CreateOntologyShape()
        .withName(name)
        .withDisplayName(name)
        .withDescription("Shape of a person")
        .withOntology(ontology.getFullyQualifiedName())
        .withTargetConcept(model("Person"))
        .withSeverity(OntologyShapeSeverity.INFO)
        .withConstraints(
            new ArrayList<>(
                List.of(
                    new OntologyShapeConstraint()
                        .withId("has-name")
                        .withPath(model("name"))
                        .withMinCount(1))));
  }

  private static URI model(final String name) {
    return URI.create("https://example.org/model/" + name);
  }
}
