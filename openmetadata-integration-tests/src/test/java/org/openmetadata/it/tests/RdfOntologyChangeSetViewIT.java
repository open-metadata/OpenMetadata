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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.openmetadata.it.tests.OntologyDraftFixtures.callerWithout;
import static org.openmetadata.it.tests.OntologyDraftFixtures.creates;
import static org.openmetadata.it.tests.OntologyDraftFixtures.draft;
import static org.openmetadata.it.tests.OntologyDraftFixtures.evidence;
import static org.openmetadata.it.tests.OntologyDraftFixtures.proposedClass;
import static org.openmetadata.it.tests.OntologyMappingFixtures.CUSTOMER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.schema;
import static org.openmetadata.it.tests.OntologyMappingFixtures.table;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.RdfTestUtils;
import org.openmetadata.it.util.TestLane;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyChangeEvidenceKind;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * A change set is a draft, read with the draft read right and with its evidence masked per reader,
 * so the knowledge graph holds none of it and its RDF view refuses every caller.
 *
 * <p>Isolated like the other {@code /v1/rdf/sparql/agent} tests ({@link AgentSparqlResourceIT},
 * {@link RdfAgentCallersIT}, {@link RdfPolicyRevocationIT}): this test calls {@link
 * RdfAccessFixtures#markProjectionReady()} and polls the shared projection over several seconds, so
 * concurrent bulk RDF imports can otherwise lag {@code rdf_live_write_queue} past {@code
 * MAX_HEALTHY_LAG_MILLIS} mid-loop and flip the projection to {@code DEGRADED}.
 */
@Tag(TestLane.RDF)
@Isolated
@ExtendWith(TestNamespaceExtension.class)
class RdfOntologyChangeSetViewIT extends BaseOntologyApprovalIT {
  private static final String COLUMN = "hidden_evidence_column";
  private static final String OPERATIONS = "https://open-metadata.org/ontology/operations";
  private static final int POLLS = 12;
  private static final long POLL_MILLIS = 1500;

  @Test
  void noCallerReadsAChangeSetAsRdfOrFindsItsOperationsInTheGraph(final TestNamespace ns)
      throws InterruptedException {
    assumeTrue(RdfTestUtils.isRdfEnabled(), "Requires the RDF integration-test profile");
    final Ontology ontology = createOntology(ns);
    try (var editor = new RdfAccessFixtures("rdfEditor" + ns.shortPrefix());
        var viewer = new RdfAccessFixtures("rdfViewer" + ns.shortPrefix())) {
      final OpenMetadataClient reader =
          callerWithout(editor, MetadataOperation.VIEW_BASIC, Entity.TABLE, null);
      final var deny = viewer.denyRole(MetadataOperation.VIEW_BASIC, Entity.TABLE, null);
      final OpenMetadataClient plain =
          OntologyBindingFixtures.client(viewer.userToken("plain", List.of(deny.getId())));
      final Table hidden = table(schema(ns), "hidden", column(COLUMN, ColumnDataType.BIGINT));
      final OntologyChangeSet draft =
          draft(
              admin(),
              ns,
              ontology,
              creates(proposedClass(ontology, "Customer", CUSTOMER))
                  .withEvidence(
                      List.of(
                          evidence(hidden, OntologyChangeEvidenceKind.NAME)
                              .withColumns(List.of(List.of(COLUMN))))));

      for (final OpenMetadataClient caller : List.of(reader, plain, admin())) {
        for (final String format : List.of("turtle", "jsonld", "ntriples", "rdfxml")) {
          final OpenMetadataException refusal =
              assertThrows(
                  OpenMetadataException.class,
                  () ->
                      caller
                          .getHttpClient()
                          .executeForString(
                              HttpMethod.GET,
                              "/v1/rdf/entity/ontologyChangeSet/"
                                  + draft.getId()
                                  + "?format="
                                  + format,
                              null),
                  format);
          assertEquals(403, refusal.getStatusCode(), format);
          assertFalse(refusal.getMessage().contains(hidden.getId().toString()), format);
        }
      }

      viewer.markProjectionReady();
      final String query =
          "SELECT ?o WHERE { <https://open-metadata.org/entity/ontologyChangeSet/"
              + draft.getId()
              + "> <"
              + OPERATIONS
              + "> ?o }";
      for (int poll = 0; poll < POLLS; poll++) {
        for (final OpenMetadataClient caller : List.of(plain, reader, admin())) {
          final String body =
              caller
                  .getHttpClient()
                  .executeForString(
                      HttpMethod.POST, "/v1/rdf/sparql/agent", Map.of("query", query));
          assertFalse(body.contains(hidden.getId().toString()), body);
          assertFalse(body.contains(COLUMN), body);
        }
        Thread.sleep(POLL_MILLIS);
      }
    }
  }
}
