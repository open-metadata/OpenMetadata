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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.it.tests.OntologyDraftFixtures.CHANGE_SETS;
import static org.openmetadata.it.tests.OntologyDraftFixtures.bindingOf;
import static org.openmetadata.it.tests.OntologyDraftFixtures.binds;
import static org.openmetadata.it.tests.OntologyDraftFixtures.draft;
import static org.openmetadata.it.tests.OntologyMappingFixtures.ORDER;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.filter;
import static org.openmetadata.it.tests.OntologyMappingFixtures.schema;
import static org.openmetadata.it.tests.OntologyMappingFixtures.table;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.tests.mcp.McpTestBase;
import org.openmetadata.it.tests.mcp.McpTestUtils;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyChangeSet;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * get_entity_details reads a change set with the right that reads its draft, as REST does, in every
 * call shape. A user with view rights on change sets and none on the ontology is refused, and the
 * answer holds no table id, column or filter value of a binding operation.
 */
@ExtendWith(TestNamespaceExtension.class)
class OntologyChangeSetDraftReadMcpIT extends McpTestBase {
  private static final String BEARER = "Bearer ";
  private static final String COLUMN = "draft_read_column";
  private static final String VALUE = "draft_read_value";
  private static final String NOT_ALLOWED = "not allowed";

  private record Scene(OntologyChangeSet draft, Table table, String editor, String viewer) {
    String fqn() {
      return draft.getFullyQualifiedName();
    }

    void assertRefused(final String call, final JsonNode answer) {
      final String text = answer.toString();
      assertTrue(text.contains(NOT_ALLOWED), call + ": " + text);
      assertFalse(text.contains(table.getId().toString()), call + ": " + text);
      assertFalse(text.contains(COLUMN), call + ": " + text);
      assertFalse(text.contains(VALUE), call + ": " + text);
    }

    void assertAnswered(final String call, final JsonNode answer) {
      final String text = answer.toString();
      assertFalse(text.contains(NOT_ALLOWED), call + ": " + text);
      assertTrue(text.contains(table.getId().toString()), call + ": " + text);
    }
  }

  @Test
  void aUserWhoMayOnlyViewChangeSetsIsRefusedInEveryCallShape(final TestNamespace ns)
      throws Exception {
    initAuth();
    try (var fixtures = new RdfAccessFixtures("mcpDraft" + ns.shortPrefix());
        var viewers = new RdfAccessFixtures("mcpDraftViewer" + ns.shortPrefix())) {
      final Scene scene = scene(ns, fixtures, viewers);

      for (final var call : calls(scene).entrySet()) {
        scene.assertRefused(call.getKey(), executeMcpRequest(call.getValue(), scene.viewer()));
      }
    }
  }

  @Test
  void theEditorAndAnAdminReadTheSameChangeSetInEveryCallShape(final TestNamespace ns)
      throws Exception {
    initAuth();
    try (var fixtures = new RdfAccessFixtures("mcpDraftEditor" + ns.shortPrefix());
        var viewers = new RdfAccessFixtures("mcpDraftEditorViewer" + ns.shortPrefix())) {
      final Scene scene = scene(ns, fixtures, viewers);

      for (final var call : calls(scene).entrySet()) {
        if (!call.getKey().startsWith("content")) {
          scene.assertAnswered(
              call.getKey() + " editor", executeMcpRequest(call.getValue(), scene.editor()));
          scene.assertAnswered(
              call.getKey() + " admin", executeMcpRequest(call.getValue(), authToken));
        }
      }
    }
  }

  @Test
  void aDeletedChangeSetIsRefusedOrMissingAndNeverReadByAViewer(final TestNamespace ns)
      throws Exception {
    initAuth();
    try (var fixtures = new RdfAccessFixtures("mcpDraftGone" + ns.shortPrefix());
        var viewers = new RdfAccessFixtures("mcpDraftGoneViewer" + ns.shortPrefix())) {
      final Scene scene = scene(ns, fixtures, viewers);
      final Map<String, Object> call = calls(scene).get("single");
      admin()
          .getHttpClient()
          .executeForString(
              HttpMethod.DELETE,
              CHANGE_SETS + "/" + scene.draft().getId() + "?hardDelete=false",
              null);

      scene.assertRefused("soft deleted", executeMcpRequest(call, scene.viewer()));

      admin()
          .getHttpClient()
          .executeForString(
              HttpMethod.DELETE,
              CHANGE_SETS + "/" + scene.draft().getId() + "?hardDelete=true",
              null);
      final String gone = executeMcpRequest(call, scene.viewer()).toString();
      assertFalse(gone.contains(scene.table().getId().toString()), gone);
      assertFalse(gone.contains(COLUMN), gone);
      assertFalse(gone.contains(VALUE), gone);
    }
  }

  private static Map<String, Map<String, Object>> calls(final Scene scene) {
    return Map.of(
        "single",
        McpTestUtils.createGetEntityToolCall("ontologyChangeSet", scene.fqn()),
        "batch",
        McpTestUtils.createToolCallRequest(
            "get_entity_details", Map.of("entities", List.of("ontologyChangeSet:" + scene.fqn()))),
        "include",
        McpTestUtils.createToolCallRequest(
            "get_entity_details",
            Map.of(
                "entityType",
                "ontologyChangeSet",
                "fqn",
                scene.fqn(),
                "include",
                List.of("lineage", "quality", "context", "content"))),
        "content only",
        McpTestUtils.createToolCallRequest(
            "get_entity_details",
            Map.of(
                "entityType",
                "ontologyChangeSet",
                "fqn",
                scene.fqn(),
                "include",
                List.of("content"))));
  }

  private static Scene scene(
      final TestNamespace ns, final RdfAccessFixtures fixtures, final RdfAccessFixtures viewers) {
    final Ontology ontology = BaseOntologyApprovalIT.createOntology(ns);
    BaseOntologyApprovalIT.declareClass(ontology, "Order", ORDER);
    final String editor =
        BEARER
            + OntologyDraftFixtures.tokenWithout(
                fixtures, MetadataOperation.VIEW_BASIC, Entity.TABLE, null);
    final var viewAll = viewers.allowRole(MetadataOperation.VIEW_ALL, Entity.ONTOLOGY_CHANGE_SET);
    final var viewBasic =
        viewers.allowRole(MetadataOperation.VIEW_BASIC, Entity.ONTOLOGY_CHANGE_SET);
    final var noTables = viewers.denyRole(MetadataOperation.VIEW_BASIC, Entity.TABLE, null);
    final String viewer =
        BEARER
            + viewers.userToken(
                "viewer", List.of(viewAll.getId(), viewBasic.getId(), noTables.getId()));
    final Table table = table(schema(ns), "hidden", column(COLUMN, ColumnDataType.VARCHAR));
    final OntologyChangeSet draft =
        draft(
            admin(),
            ns,
            ontology,
            binds(
                bindingOf(ORDER, table)
                    .withRole(OntologyBindingRole.IDENTITY)
                    .withSubjectKey(List.of(List.of(COLUMN)))
                    .withRowFilter(filter(COLUMN, OntologyRowFilterOperator.EQUALS, VALUE))));
    return new Scene(draft, table, editor, viewer);
  }
}
