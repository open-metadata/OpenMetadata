/*
 *  Copyright 2021 Collate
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

package org.openmetadata.service.resources.events;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.util.List;
import java.util.function.UnaryOperator;
import lombok.Getter;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.Entity.EntityList;
import org.openmetadata.service.glossary.GlossaryTermPropertyVisibility;
import org.openmetadata.service.jdbi3.ChangeEventRepository;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.util.RestUtil;

@Path("/v1/events")
@Tag(
    name = "Events",
    description =
        "The `Events` are changes to metadata and are sent when entities are created, modified, or updated. External systems can subscribe to events using event subscription API over Webhooks, Slack, or Microsoft Teams.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "events")
public class EventResource {
  @Getter private final ChangeEventRepository repository;
  private final Authorizer authorizer;
  private final ChangeEventVisibility visibility;

  public static class EventList extends ResultList<ChangeEvent> {

    @SuppressWarnings("unused") /* Required for tests */
    public EventList() {}

    public EventList(List<ChangeEvent> data, String beforeCursor, String afterCursor, int total) {
      super(data, beforeCursor, afterCursor, total);
    }
  }

  public EventResource(Authorizer authorizer) {
    this(authorizer, Entity.getChangeEventRepository(), new ChangeEventVisibility(authorizer));
  }

  EventResource(
      Authorizer authorizer, ChangeEventRepository repository, ChangeEventVisibility visibility) {
    this.authorizer = authorizer;
    this.repository = repository;
    this.visibility = visibility;
  }

  @GET
  @Valid
  @Operation(
      operationId = "listChangeEvents",
      summary = "Get change events",
      description =
          "Get change events within a time range, one page at a time. Use `limit` to set the page "
              + "size and `after` to fetch the next page. A caller whose view is restricted gets "
              + "only the events it may view, so a page can be short or empty while "
              + "`paging.after` is set: keep paging with `after` until it is empty.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Entity events",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EventList.class))),
        @ApiResponse(responseCode = "404", description = "Entity for instance {id} is not found")
      })
  public ResultList<ChangeEvent> get(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description =
                  "List of comma separated entities requested for "
                      + "`entityCreated` event. When set to `*` all entities will be "
                      + "returned",
              schema = @Schema(type = "string", example = "table,dashboard,..."))
          @QueryParam("entityCreated")
          String entityCreated,
      @Parameter(
              description =
                  "List of comma separated entities requested for "
                      + "`entityUpdated` event. When set to `*` all entities will be "
                      + "returned",
              schema = @Schema(type = "string", example = "table,dashboard,..."))
          @QueryParam("entityUpdated")
          String entityUpdated,
      @Parameter(
              description =
                  "List of comma separated entities requested for "
                      + "`entityRestored` event. When set to `*` all entities will be "
                      + "returned",
              schema = @Schema(type = "string", example = "table,dashboard,..."))
          @QueryParam("entityRestored")
          String entityRestored,
      @Parameter(
              description =
                  "List of comma separated entities requested for "
                      + "`entityCreated` event. When set to `*` all entities will be "
                      + "returned",
              schema = @Schema(type = "string", example = "table,dashboard,..."))
          @QueryParam("entityDeleted")
          String entityDeleted,
      @Parameter(
              description = "Events starting from this unix timestamp in milliseconds",
              required = true,
              schema = @Schema(type = "long", example = "1426349294842"))
          @QueryParam("timestamp")
          long timestamp,
      @Parameter(
              description =
                  "Only return events up to this unix timestamp in milliseconds. "
                      + "Defaults to no end limit.",
              schema = @Schema(type = "long", example = "1426349294842"))
          @DefaultValue("0")
          @QueryParam("endTs")
          long endTs,
      @Parameter(
              description = "Limit the number of events returned. (1 to 1000, default = 100)",
              schema = @Schema(type = "integer", example = "100"))
          @DefaultValue("100")
          @Min(value = 1, message = "must be greater than or equal to 1")
          @Max(value = 1000, message = "must be less than or equal to 1000")
          @QueryParam("limit")
          int limitParam,
      @Parameter(
              description =
                  "Cursor from the previous response's `paging.after`. Pass it back to get the next "
                      + "page; keep going until it is empty.",
              schema = @Schema(type = "string"))
          @QueryParam("after")
          String after) {
    // Admins read the stream as stored; any other bot gets the events of entities it may view,
    // checked only for types one of its rules could refuse (e.g. a domain-only role).
    authorizer.authorizeAdminOrBot(securityContext);
    ChangeEventRepository.Query query =
        new ChangeEventRepository.Query(
            timestamp,
            endTs <= 0 ? Long.MAX_VALUE : endTs,
            EntityList.getEntityList("entityCreated", entityCreated),
            EntityList.getEntityList("entityUpdated", entityUpdated),
            EntityList.getEntityList("entityRestored", entityRestored),
            EntityList.getEntityList("entityDeleted", entityDeleted),
            decodeAfterOffset(after),
            limitParam);
    UnaryOperator<List<ChangeEvent>> filter =
        visibility.isAdmin(securityContext)
            ? null
            : batch -> visibility.filter(securityContext, batch);
    ResultList<ChangeEvent> events = repository.list(query, filter);
    // An event records what its write stored; a bot reads it as it would read the entity.
    GlossaryTermPropertyVisibility.eventRedaction(authorizer, securityContext)
        .ifPresent(redaction -> events.setData(events.getData().stream().map(redaction).toList()));
    return events;
  }

  private static long decodeAfterOffset(String after) {
    String decodedCursor = RestUtil.decodeCursor(after);
    return decodedCursor == null ? 0 : Long.parseLong(decodedCursor);
  }
}
