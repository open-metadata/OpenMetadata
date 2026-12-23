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

package org.openmetadata.service.resources.governance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.governance.changeRequest.ChangeConflict;
import org.openmetadata.schema.governance.changeRequest.ChangeRef;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.changeRequest.ChangeRequestPreview;
import org.openmetadata.schema.governance.changeRequest.ChangeRevision;
import org.openmetadata.schema.governance.changeRequest.MutationOp;
import org.openmetadata.schema.governance.changeRequest.MutationOpType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.ai.AISkillApprovalVisibility;
import org.openmetadata.service.security.ViewPermissionFilter;

/**
 * Unit tests for the {@code statusGroup} query param parsing in {@link ChangeRequestResource}. The
 * param is a single group token the server owns; {@code open} selects the open (Pending/Approved)
 * set, anything else surfaces a 400 so a caller sees a clear error instead of an opaque empty
 * result.
 */
class ChangeRequestResourceTest {

  @Test
  void skillApprovalMetadataUsesCurrentPackageAccessForEachAsset() {
    final var caller = mock(SecurityContext.class);
    final var permissions = mock(ViewPermissionFilter.class);
    final var projected = new AISkillApprovalVisibility(permissions);
    final var hidden = UUID.randomUUID();
    final var visible = UUID.randomUUID();
    when(permissions.viewableIds(eq(caller), eq(MetadataOperation.VIEW_ALL), anyList()))
        .thenReturn(Set.of(visible));
    final List<MutationOp> ops =
        List.of(
            new MutationOp()
                .withField("instructions")
                .withBaseValue("old-body")
                .withValue("new-body"),
            new MutationOp().withField("files").withValue("package-file"),
            new MutationOp().withField("description").withValue("catalog metadata"));
    final var revision = new ChangeRevision().withOps(ops);
    final var request =
        new ChangeRequest()
            .withEntityId(hidden)
            .withEntityType(Entity.AI_SKILL)
            .withActiveRevision(revision)
            .withConflicts(
                List.of(
                    new ChangeConflict()
                        .withField("files")
                        .withBaseValue("base-file")
                        .withCurrentValue("current-file")));
    final var permitted = JsonUtils.deepCopy(request, ChangeRequest.class).withEntityId(visible);
    final var requests = projected.requests(caller, List.of(request, permitted));
    final var preview =
        projected.preview(
            caller,
            new ChangeRequestPreview()
                .withEntityId(hidden)
                .withEntityType(Entity.AI_SKILL)
                .withOps(ops));
    final var revisions = projected.revisions(caller, request, List.of(revision));
    for (final var document : List.of(requests.getFirst(), preview, revisions)) {
      final String json = JsonUtils.pojoToJson(document);
      assertTrue(json.contains("catalog metadata"), json);
      for (String value :
          List.of("old-body", "new-body", "package-file", "base-file", "current-file")) {
        assertFalse(json.contains(value), json);
      }
    }
    assertSame(permitted, requests.getLast());
    assertEquals(ops, request.getActiveRevision().getOps());
    assertEquals(
        ops, projected.revisions(caller, permitted, List.of(revision)).getFirst().getOps());
  }

  @Test
  void approvalHistoryFiltersHiddenReferencesInOpsKeysAndConflicts() {
    final var caller = mock(SecurityContext.class);
    final var permissions = mock(ViewPermissionFilter.class);
    final var projected = new AISkillApprovalVisibility(permissions);
    final var skillId = UUID.randomUUID();
    final var hiddenTable =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TABLE).withName("secret");
    final var visibleTable =
        new EntityReference().withId(UUID.randomUUID()).withType(Entity.TABLE).withName("public");
    final var hiddenAgent =
        new EntityReference()
            .withId(UUID.randomUUID())
            .withType(Entity.AI_APPLICATION)
            .withName("secretAgent");
    when(permissions.viewableIds(eq(caller), eq(MetadataOperation.VIEW_ALL), anyList()))
        .thenReturn(Set.of(skillId));
    when(permissions.viewableIds(eq(caller), anyList())).thenReturn(Set.of(visibleTable.getId()));
    final List<MutationOp> ops =
        List.of(
            new MutationOp()
                .withOp(MutationOpType.REMOVE)
                .withField("dataSources")
                .withKey(hiddenTable.getId().toString())
                .withValue(JsonUtils.pojoToJson(hiddenTable)),
            new MutationOp()
                .withOp(MutationOpType.ADD)
                .withField("dataSources")
                .withKey(visibleTable.getId().toString())
                .withValue(JsonUtils.pojoToJson(visibleTable)),
            new MutationOp()
                .withOp(MutationOpType.SET)
                .withField("usedByAgents")
                .withBaseValue(JsonUtils.pojoToJson(List.of(hiddenAgent)))
                .withValue(JsonUtils.pojoToJson(List.of(hiddenAgent, visibleTable))));
    final var revision = new ChangeRevision().withOps(ops);
    final var request =
        new ChangeRequest()
            .withEntityId(skillId)
            .withEntityType(Entity.AI_SKILL)
            .withActiveRevision(revision)
            .withAlreadyPublished(
                List.of(
                    new ChangeRef()
                        .withField("dataSources")
                        .withKey(hiddenTable.getId().toString()),
                    new ChangeRef()
                        .withField("dataSources")
                        .withKey(visibleTable.getId().toString())))
            .withConflicts(
                List.of(
                    new ChangeConflict()
                        .withField("dataSources")
                        .withBaseValue(JsonUtils.pojoToJson(List.of(hiddenTable, visibleTable)))
                        .withCurrentValue(JsonUtils.pojoToJson(List.of(visibleTable)))
                        .withProposedValue(JsonUtils.pojoToJson(List.of(hiddenTable))),
                    new ChangeConflict()
                        .withField("usedByAgents")
                        .withBaseValue(JsonUtils.pojoToJson(hiddenAgent))));
    final var projectedRequest = projected.requests(caller, List.of(request)).getFirst();
    final var projectedPreview =
        projected.preview(
            caller,
            new ChangeRequestPreview()
                .withEntityId(skillId)
                .withEntityType(Entity.AI_SKILL)
                .withOps(ops));
    final var projectedRevisions = projected.revisions(caller, request, List.of(revision));
    for (final var document : List.of(projectedRequest, projectedPreview, projectedRevisions)) {
      final String json = JsonUtils.pojoToJson(document);
      assertTrue(json.contains(visibleTable.getId().toString()), json);
      assertFalse(json.contains(hiddenTable.getId().toString()), json);
      assertFalse(json.contains("secret"), json);
      assertFalse(json.contains(hiddenAgent.getId().toString()), json);
    }
    assertEquals(1, projectedRequest.getAlreadyPublished().size());
    assertEquals(1, projectedRequest.getConflicts().size());
  }

  @Test
  void nullParamYieldsNoFilter() {
    assertFalse(ChangeRequestResource.parseStatusGroup(null));
  }

  @Test
  void blankParamYieldsNoFilter() {
    assertFalse(ChangeRequestResource.parseStatusGroup(""));
    assertFalse(ChangeRequestResource.parseStatusGroup("   "));
  }

  @Test
  void openGroupIsParsed() {
    assertTrue(ChangeRequestResource.parseStatusGroup("open"));
  }

  @Test
  void openGroupIsCaseInsensitiveAndTrimmed() {
    assertTrue(ChangeRequestResource.parseStatusGroup("  Open  "));
    assertTrue(ChangeRequestResource.parseStatusGroup("OPEN"));
  }

  @Test
  void unknownGroupThrowsBadRequest() {
    BadRequestException e =
        assertThrows(
            BadRequestException.class, () -> ChangeRequestResource.parseStatusGroup("Nope"));
    assertTrue(e.getMessage().contains("Nope"));
    assertTrue(e.getMessage().contains("open"));
  }

  @Test
  void closedGroupIsNotSupported() {
    // Only the open group is exposed; a closed group is a 400 rather than a silent empty page.
    BadRequestException e =
        assertThrows(
            BadRequestException.class, () -> ChangeRequestResource.parseStatusGroup("closed"));
    assertTrue(e.getMessage().contains("closed"));
  }
}
