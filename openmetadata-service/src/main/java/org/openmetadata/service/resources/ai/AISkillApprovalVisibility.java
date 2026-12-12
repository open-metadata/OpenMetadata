package org.openmetadata.service.resources.ai;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.changeRequest.ChangeRequestPreview;
import org.openmetadata.schema.governance.changeRequest.ChangeRevision;
import org.openmetadata.schema.governance.changeRequest.MutationOp;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.ViewPermissionFilter;

/** Approval operations include the stored package as well as its proposed replacement. */
public final class AISkillApprovalVisibility {
  private final ViewPermissionFilter permissions;

  public AISkillApprovalVisibility(final ViewPermissionFilter permissions) {
    this.permissions = permissions;
  }

  public List<ChangeRequest> requests(
      final SecurityContext caller, final List<ChangeRequest> requests) {
    final List<UUID> ids =
        requests.stream()
            .filter(request -> Entity.AI_SKILL.equals(request.getEntityType()))
            .map(ChangeRequest::getEntityId)
            .distinct()
            .toList();
    final Set<UUID> allowed = readableSkills(caller, ids);
    return requests.stream()
        .map(
            request ->
                Entity.AI_SKILL.equals(request.getEntityType())
                        && !allowed.contains(request.getEntityId())
                    ? metadataOnly(request)
                    : request)
        .toList();
  }

  public ChangeRequestPreview preview(
      final SecurityContext caller, final ChangeRequestPreview preview) {
    if (hidePackage(caller, preview.getEntityType(), preview.getEntityId())) {
      preview.setOps(metadataOps(preview.getOps()));
    }
    return preview;
  }

  public List<ChangeRevision> revisions(
      final SecurityContext caller,
      final ChangeRequest request,
      final List<ChangeRevision> revisions) {
    return hidePackage(caller, request.getEntityType(), request.getEntityId())
        ? revisions.stream().map(AISkillApprovalVisibility::metadataRevision).toList()
        : revisions;
  }

  private boolean hidePackage(final SecurityContext caller, final String type, final UUID id) {
    return Entity.AI_SKILL.equals(type) && !readableSkills(caller, List.of(id)).contains(id);
  }

  private Set<UUID> readableSkills(final SecurityContext caller, final List<UUID> ids) {
    return ids.isEmpty()
        ? Set.of()
        : permissions.viewableIds(
            caller,
            MetadataOperation.VIEW_ALL,
            ids.stream()
                .map(id -> new EntityReference().withType(Entity.AI_SKILL).withId(id))
                .toList());
  }

  private static ChangeRequest metadataOnly(final ChangeRequest request) {
    final ChangeRequest copy = JsonUtils.deepCopy(request, ChangeRequest.class);
    if (copy.getActiveRevision() != null) {
      copy.getActiveRevision().setOps(metadataOps(copy.getActiveRevision().getOps()));
    }
    copy.setConflicts(
        listOrEmpty(copy.getConflicts()).stream()
            .filter(conflict -> !AISkillVisibility.isPackageField(conflict.getField()))
            .toList());
    return copy;
  }

  private static ChangeRevision metadataRevision(final ChangeRevision revision) {
    final ChangeRevision copy = JsonUtils.deepCopy(revision, ChangeRevision.class);
    return copy.withOps(metadataOps(copy.getOps()));
  }

  private static List<MutationOp> metadataOps(final List<MutationOp> ops) {
    return listOrEmpty(ops).stream()
        .filter(op -> !AISkillVisibility.isPackageField(op.getField()))
        .toList();
  }
}
