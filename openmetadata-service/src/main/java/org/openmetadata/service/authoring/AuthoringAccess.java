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

package org.openmetadata.service.authoring;

import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import java.util.UUID;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/** Decides who may draft, publish and review the text of an entity, from the entity's policies. */
public record AuthoringAccess(Authorizer authorizer) {

  /** Whoever can read the entity can read what is said about it, as far as it is for them. */
  public Reviewer requireReader(SecurityContext securityContext, String entityType, UUID id) {
    authorize(securityContext, entityType, id, MetadataOperation.VIEW_BASIC);
    SubjectContext caller = DefaultAuthorizer.getSubjectContext(securityContext);
    String actingBot = ImpersonationContext.getImpersonatedBy();
    EntityReference reference =
        actingBot == null
            ? caller.user().getEntityReference()
            : Entity.getEntityReferenceByName(Entity.USER, actingBot, Include.NON_DELETED);
    return new Reviewer(
        reference,
        actingBot != null || caller.isBot(),
        mayEdit(securityContext, entityType, id),
        caller.isOwner(new ResourceContext<>(entityType, id, null).getOwners()));
  }

  /** Writing a comment and replying to one. */
  public Reviewer requireCommenter(SecurityContext securityContext, String entityType, UUID id) {
    Reviewer commenter = requireReader(securityContext, entityType, id);
    authorize(securityContext, entityType, id, MetadataOperation.COMMENT);
    return commenter;
  }

  public Reviewer requireSuggester(SecurityContext securityContext, String entityType, UUID id) {
    Reviewer suggester = requireReader(securityContext, entityType, id);
    authorize(securityContext, entityType, id, MetadataOperation.SUGGEST);
    return suggester;
  }

  /** Giving a comment to the agent, whose answer may be a suggestion. */
  public Reviewer requireAgentAsker(SecurityContext securityContext, String entityType, UUID id) {
    Reviewer asker = requireCommenter(securityContext, entityType, id);
    authorize(securityContext, entityType, id, MetadataOperation.SUGGEST);
    return asker;
  }

  /** The entities among {@code ids} the caller can read. */
  public List<UUID> readable(SecurityContext securityContext, String entityType, List<UUID> ids) {
    List<EntityReference> existing =
        Entity.getEntityReferencesByIds(entityType, ids, Include.NON_DELETED);
    return List.copyOf(new ViewPermissionFilter(authorizer).viewableIds(securityContext, existing));
  }

  public boolean isEditor(SecurityContext securityContext, String entityType, UUID id) {
    return requireReader(securityContext, entityType, id).isEditor();
  }

  /** An agent never changes the text itself: it has to suggest. */
  public Reviewer requireEditor(SecurityContext securityContext, String entityType, UUID id) {
    authorize(securityContext, entityType, id, MetadataOperation.EDIT_DESCRIPTION);
    Reviewer editor = requireReader(securityContext, entityType, id);
    if (editor.isAgent()) {
      throw new AuthorizationException("An agent suggests changes instead of editing the text");
    }
    return editor;
  }

  /** Whoever may create entities of this type publishes, on top of being able to edit this one. */
  public void requirePublisher(SecurityContext securityContext, String entityType, UUID id) {
    requireEditor(securityContext, entityType, id);
    authorize(securityContext, entityType, id, MetadataOperation.CREATE);
  }

  private boolean mayEdit(SecurityContext securityContext, String entityType, UUID id) {
    boolean mayEdit = true;
    try {
      authorize(securityContext, entityType, id, MetadataOperation.EDIT_DESCRIPTION);
    } catch (AuthorizationException refused) {
      mayEdit = false;
    }
    return mayEdit;
  }

  private void authorize(
      SecurityContext securityContext, String entityType, UUID id, MetadataOperation operation) {
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, operation),
        new ResourceContext<>(entityType, id, null));
  }
}
