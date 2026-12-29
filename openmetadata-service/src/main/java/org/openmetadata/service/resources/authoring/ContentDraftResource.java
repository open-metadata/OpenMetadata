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

package org.openmetadata.service.resources.authoring;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.time.Clock;
import java.util.UUID;
import org.openmetadata.schema.api.data.PublishContentDraft;
import org.openmetadata.schema.api.data.SaveContentDraft;
import org.openmetadata.schema.type.ContentDraft;
import org.openmetadata.service.Entity;
import org.openmetadata.service.authoring.AuthoringAccess;
import org.openmetadata.service.authoring.ContentDraftService;
import org.openmetadata.service.events.RecordedEntity;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.security.Authorizer;

@Path("/v1/contentDrafts")
@Tag(
    name = "Content Drafts",
    description = "Unpublished text of an entity. Articles (`page`) have drafts.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "contentDrafts")
public class ContentDraftResource {
  private static final String ENTITY_PATH = "/{entityType}/{entityId}";
  private final AuthoringAccess access;
  private final ContentDraftService drafts;

  public ContentDraftResource(Authorizer authorizer) {
    this.access = new AuthoringAccess(authorizer);
    this.drafts = new ContentDraftService(Entity.getCollectionDAO(), Clock.systemUTC());
  }

  @GET
  @Path(ENTITY_PATH)
  @Operation(
      operationId = "getContentDraft",
      summary = "Get the draft of an entity",
      description =
          "The unpublished text, or the published text when nothing was drafted. For editors only.")
  public ContentDraft get(
      @Context SecurityContext securityContext,
      @PathParam("entityType") String entityType,
      @PathParam("entityId") UUID entityId) {
    access.requireEditor(securityContext, entityType, entityId);
    return drafts.get(entityType, entityId);
  }

  @PUT
  @Path(ENTITY_PATH)
  @Operation(
      operationId = "saveContentDraft",
      summary = "Save the draft of an entity",
      description =
          "Refused with 412 when the draft, or the published text it started from, changed since.")
  public ContentDraft save(
      @Context SecurityContext securityContext,
      @PathParam("entityType") String entityType,
      @PathParam("entityId") UUID entityId,
      @Valid SaveContentDraft request) {
    var editor = access.requireEditor(securityContext, entityType, entityId);
    return drafts.save(entityType, entityId, request, editor.reference());
  }

  @POST
  @Path(ENTITY_PATH + "/publish")
  @Operation(
      operationId = "publishContentDraft",
      summary = "Publish the draft of an entity",
      description =
          "Makes the draft the entity's text, as its next version, and answers with the state of "
              + "the draft after it. Needs permission to create entities of this type. The entity's "
              + "status stays as it is.")
  public Response publish(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @PathParam("entityType") String entityType,
      @PathParam("entityId") UUID entityId,
      @Valid PublishContentDraft request) {
    access.requirePublisher(securityContext, entityType, entityId);
    Response published =
        drafts
            .publish(
                uriInfo,
                entityType,
                entityId,
                request.getRevision(),
                securityContext.getUserPrincipal().getName())
            .toResponse();
    // The stored entity names things the publisher may not view, so only its event carries it.
    ContentDraft left = drafts.get(entityType, entityId);
    return Response.fromResponse(published)
        .entity(RecordedEntity.shownAs(left, published.getEntity()))
        .build();
  }

  @DELETE
  @Path(ENTITY_PATH)
  @Operation(
      operationId = "discardContentDraft",
      summary = "Discard the draft of an entity",
      description = "The published text stays as it is.")
  public Response discard(
      @Context SecurityContext securityContext,
      @PathParam("entityType") String entityType,
      @PathParam("entityId") UUID entityId) {
    access.requireEditor(securityContext, entityType, entityId);
    drafts.discard(entityType, entityId);
    return Response.noContent().build();
  }
}
