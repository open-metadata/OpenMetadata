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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.OntologyDraftFixtures.creates;
import static org.openmetadata.it.tests.OntologyDraftFixtures.draft;
import static org.openmetadata.it.tests.OntologyDraftFixtures.evidence;
import static org.openmetadata.it.tests.OntologyDraftFixtures.proposedClass;
import static org.openmetadata.it.tests.OntologyDraftFixtures.read;
import static org.openmetadata.it.tests.OntologyDraftFixtures.tokenWithout;
import static org.openmetadata.it.tests.OntologyMappingFixtures.CUSTOMER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.ownedTable;
import static org.openmetadata.it.tests.OntologyMappingFixtures.schema;
import static org.openmetadata.it.tests.OntologyMappingFixtures.table;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.tests.mcp.McpTestBase;
import org.openmetadata.it.tests.mcp.McpTestUtils;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyChangeEvidenceKind;
import org.openmetadata.service.Entity;

/**
 * A stored change set as the entity tools hand it to a caller. get_entity_details leaves out the
 * evidence about tables its caller may not view and counts it, as every REST read of a change set
 * does. patch_entity refuses a change set, because a JSON Patch can copy a stored evidence entry to
 * a member that every reader is shown.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyChangeSetEvidenceMcpIT extends McpTestBase {
  private static final String BEARER = "Bearer ";

  /** A draft whose one operation rests on a table the caller owns and on one it may not view. */
  private record Scene(String token, Table shown, Table hidden, OntologyChangeSet draft) {}

  @Test
  void theEntityToolLeavesOutTheEvidenceOfTablesItsCallerMayNotView(final TestNamespace ns)
      throws Exception {
    initAuth();
    final Ontology ontology = BaseOntologyApprovalIT.createOntology(ns);
    try (var fixtures = new RdfAccessFixtures("toolEvidence" + ns.shortPrefix())) {
      final Scene scene = scene(ns, fixtures, ontology);
      final String shown = scene.shown().getId().toString();
      final String hidden = scene.hidden().getId().toString();

      final JsonNode stored = operationReadBy(authToken, scene.draft());
      final JsonNode seen = operationReadBy(BEARER + scene.token(), scene.draft());

      assertEquals(List.of(shown, hidden), evidenceTables(stored));
      assertEquals(0, stored.path("withheldEvidenceCount").asInt(-1));
      assertEquals(List.of(shown), evidenceTables(seen));
      assertEquals(1, seen.path("withheldEvidenceCount").asInt(-1));
      assertFalse(seen.toString().contains(hidden), seen::toString);
    }
  }

  @Test
  void thePatchToolRefusesAChangeSetSoNoPatchCopiesEvidenceToAMemberEveryReaderSees(
      final TestNamespace ns) throws Exception {
    initAuth();
    final Ontology ontology = BaseOntologyApprovalIT.createOntology(ns);
    try (var fixtures = new RdfAccessFixtures("toolPatch" + ns.shortPrefix())) {
      final Scene scene = scene(ns, fixtures, ontology);

      final JsonNode answer =
          executeMcpRequest(
              McpTestUtils.createPatchEntityToolCall(
                  Entity.ONTOLOGY_CHANGE_SET,
                  scene.draft().getFullyQualifiedName(),
                  "[{\"op\":\"copy\",\"from\":\"/operations/0/evidence/1/tableId\","
                      + "\"path\":\"/description\"}]"),
              BEARER + scene.token());

      assertTrue(answer.at("/result/isError").asBoolean(false), answer::toString);
      assertTrue(
          answer
              .at("/result/content/0/text")
              .asText()
              .contains("cannot be patched through patch_entity"),
          answer::toString);
      assertFalse(answer.toString().contains(scene.hidden().getId().toString()), answer::toString);
      assertEquals(scene.draft().getDescription(), read(admin(), scene.draft()).getDescription());
    }
  }

  private static Scene scene(
      final TestNamespace ns, final RdfAccessFixtures fixtures, final Ontology ontology) {
    final String token =
        tokenWithout(fixtures, MetadataOperation.VIEW_BASIC, Entity.TABLE, "!isOwner()");
    final DatabaseSchema schema = schema(ns);
    final Table shown =
        ownedTable(
            schema,
            "customers",
            OntologyBindingFixtures.readerReference(OntologyBindingFixtures.client(token)),
            column("id", ColumnDataType.BIGINT));
    final Table hidden = table(schema, "payments", column("id", ColumnDataType.BIGINT));
    final OntologyChangeSet draft =
        draft(
            admin(),
            ns,
            ontology,
            creates(proposedClass(ontology, "Customer", CUSTOMER))
                .withEvidence(
                    List.of(
                        evidence(shown, OntologyChangeEvidenceKind.NAME),
                        evidence(hidden, OntologyChangeEvidenceKind.PROFILE))));
    return new Scene(token, shown, hidden, draft);
  }

  /** The one operation of the draft as get_entity_details answers its caller. */
  private JsonNode operationReadBy(final String bearer, final OntologyChangeSet draft)
      throws Exception {
    final JsonNode response =
        executeMcpRequest(
            McpTestUtils.createGetEntityToolCall(
                Entity.ONTOLOGY_CHANGE_SET, draft.getFullyQualifiedName()),
            bearer);
    assertFalse(response.at("/result/isError").asBoolean(false), response::toString);
    return OBJECT_MAPPER
        .readTree(response.at("/result/content/0/text").asText())
        .at("/operations/0");
  }

  private static List<String> evidenceTables(final JsonNode operation) {
    return StreamSupport.stream(operation.path("evidence").spliterator(), false)
        .map(entry -> entry.path("tableId").asText())
        .toList();
  }
}
