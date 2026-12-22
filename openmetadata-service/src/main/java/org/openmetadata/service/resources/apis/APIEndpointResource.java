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

package org.openmetadata.service.resources.apis;

import io.swagger.v3.oas.annotations.ExternalDocumentation;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.json.JsonPatch;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.BeanParam;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.util.List;
import java.util.UUID;
import org.openmetadata.schema.FieldInterface;
import org.openmetadata.schema.api.VoteRequest;
import org.openmetadata.schema.api.data.CreateAPIEndpoint;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.entity.data.APIEndpoint;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.api.BulkDeleteStaleRequest;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.APIEndpointRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.EntityListSortParams;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.security.Authorizer;

@Path("/v1/apiEndpoints")
@Tag(
    name = "API Endpoint",
    description =
        "A `API Endpoint` is a specific endpoint of an API that is part of an API Collection..")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "apiEndpoints")
public class APIEndpointResource extends EntityResource<APIEndpoint, APIEndpointRepository> {
  public static final String COLLECTION_PATH = "/v1/apiEndpoints/";
  private final APIEndpointMapper mapper = new APIEndpointMapper();

  static final String FIELDS = "owners,followers,tags,extension,domains,dataProducts,sourceHash";

  @Override
  public APIEndpoint addHref(UriInfo uriInfo, APIEndpoint apiEndpoint) {
    super.addHref(uriInfo, apiEndpoint);
    Entity.withHref(uriInfo, apiEndpoint.getApiCollection());
    Entity.withHref(uriInfo, apiEndpoint.getService());
    return apiEndpoint;
  }

  public APIEndpointResource(Authorizer authorizer, Limits limits) {
    super(Entity.API_ENDPOINT, authorizer, limits);
  }

  public static class ApiEndpointSchemaFieldList extends ResultList<FieldInterface> {
    /* Required for serde */
  }

  @GET
  @Path("/name/{fqn}/columns")
  @Operation(
      operationId = "getApiEndpointSchemaFieldsByFQN",
      summary = "Get paginated schema fields of an API endpoint by fully qualified name",
      description =
          "Returns the request-schema fields followed by the response-schema fields, as one page.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Paginated schema fields",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ApiEndpointSchemaFieldList.class))),
        @ApiResponse(responseCode = "404", description = "API endpoint not found")
      })
  public ApiEndpointSchemaFieldList getSchemaFieldsByFQN(
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fully qualified name of the API endpoint",
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn,
      @Parameter(description = "Limit the number of fields returned (1 to 1000, default = 50)")
          @DefaultValue("50")
          @Min(1)
          @Max(1000)
          @QueryParam("limit")
          int limit,
      @Parameter(description = "Offset for pagination (default = 0)")
          @DefaultValue("0")
          @Min(0)
          @QueryParam("offset")
          int offset,
      @Parameter(description = "Fields requested in the returned schema fields (tags)")
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(description = "Include all, deleted, or non-deleted entities.")
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include,
      @Parameter(
              description =
                  "Sort fields by. Supported values: 'name' (default), 'displayName' (falling back to name), 'ordinalPosition'",
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {"name", "displayName", "ordinalPosition"}))
          @QueryParam("sortBy")
          @DefaultValue("name")
          String sortBy,
      @Parameter(
              description = "Sort order. Supported values: 'asc' (default), 'desc'",
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {"asc", "desc"}))
          @QueryParam("sortOrder")
          @DefaultValue("asc")
          String sortOrder) {
    ResultList<FieldInterface> page =
        getChildFieldPage(
            securityContext, fqn, limit, offset, fieldsParam, include, sortBy, sortOrder);
    ApiEndpointSchemaFieldList result = new ApiEndpointSchemaFieldList();
    result.setData(page.getData());
    result.setPaging(page.getPaging());
    return result;
  }

  public static class APIEndpointList extends ResultList<APIEndpoint> {
    /* Required for serde */
  }

  @GET
  @Operation(
      operationId = "listAPIEndpoints",
      summary = "List API Endpoints",
      description =
          "Get a list of API Endpoints, optionally filtered by `service` it belongs to. Use `fields` "
              + "parameter to get only necessary fields. Use cursor-based pagination to limit the number "
              + "entries in the list using `limit` and `before` or `after` query params.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of API Endpoints",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = APIEndpointList.class)))
      })
  public ResultList<APIEndpoint> list(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(
              description = "Filter APIEndpoints by service name",
              schema = @Schema(type = "string", example = "OpenMetadata API Service"))
          @QueryParam("service")
          String serviceParam,
      @Parameter(
              description = "Filter APIEndpoints by apiCollection name",
              schema = @Schema(type = "string", example = "UsersAPI"))
          @QueryParam("apiCollection")
          String apiCollectionParam,
      @Parameter(
              description = "Limit the number APIEndpoints returned. (1 to 1000000, default = 10)")
          @DefaultValue("10")
          @QueryParam("limit")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(value = 1000000, message = "must be less than or equal to 1000000")
          int limitParam,
      @Parameter(
              description = "Returns list of APIEndpoints before this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("before")
          String before,
      @Parameter(
              description = "Returns list of APIEndpoints after this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("after")
          String after,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include,
      @BeanParam EntityListSortParams sort) {
    ListFilter filter =
        new ListFilter(include)
            .addQueryParam("service", serviceParam)
            .addQueryParam("apiCollection", apiCollectionParam);
    return super.listInternal(
        uriInfo, securityContext, fieldsParam, sort.applyTo(filter), limitParam, before, after);
  }

  @GET
  @Path("/{id}/versions")
  @Operation(
      operationId = "listAllAPIEndpointVersion",
      summary = "List API Endpoint versions",
      description = "Get a list of all the versions of a APIEndpoint identified by `id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of APIEndpoint versions",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntityHistory.class)))
      })
  public EntityHistory listVersions(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the APIEndpoint", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    return super.listVersionsInternal(securityContext, id);
  }

  @GET
  @Path("/{id}")
  @Operation(
      operationId = "getEndpointById",
      summary = "Get a APIEndpoint by id",
      description = "Get a APIEndpoint by `id`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The APIEndpoint",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = APIEndpoint.class))),
        @ApiResponse(
            responseCode = "404",
            description = "APIEndpoint for instance {id} is not found")
      })
  public APIEndpoint get(
      @Context UriInfo uriInfo,
      @Parameter(description = "Id of the APIEndpoint", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include,
      @Parameter(
              description =
                  "Per-relation include control. Format: field:value,field2:value2. "
                      + "Example: owners:non-deleted,followers:all. "
                      + "Valid values: all, deleted, non-deleted. "
                      + "If not specified for a field, uses the entity's include value.",
              schema = @Schema(type = "string", example = "owners:non-deleted,followers:all"))
          @QueryParam("includeRelations")
          String includeRelations) {
    return getInternal(uriInfo, securityContext, id, fieldsParam, include, includeRelations);
  }

  @GET
  @Path("/name/{fqn}")
  @Operation(
      operationId = "getEndpointByFQN",
      summary = "Get a Endpoint by fully qualified name.",
      description = "Get a Endpoint by fully qualified name.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The APIEndpoint",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = APIEndpoint.class))),
        @ApiResponse(responseCode = "404", description = "Endpoint for instance {fqn} is not found")
      })
  public APIEndpoint getByName(
      @Context UriInfo uriInfo,
      @Parameter(
              description = "Fully qualified name of the Endpoint",
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include,
      @Parameter(
              description =
                  "Per-relation include control. Format: field:value,field2:value2. "
                      + "Example: owners:non-deleted,followers:all. "
                      + "Valid values: all, deleted, non-deleted. "
                      + "If not specified for a field, uses the entity's include value.",
              schema = @Schema(type = "string", example = "owners:non-deleted,followers:all"))
          @QueryParam("includeRelations")
          String includeRelations) {
    return getByNameInternal(uriInfo, securityContext, fqn, fieldsParam, include, includeRelations);
  }

  @GET
  @Path("/{id}/versions/{version}")
  @Operation(
      operationId = "getSpecificEndpointVersion",
      summary = "Get a version of the APIEndpoint",
      description = "Get a version of the APIEndpoint by given `id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "APIEndpoint Version",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = APIEndpoint.class))),
        @ApiResponse(
            responseCode = "404",
            description = "APIEndpoint for instance {id} and version {version} is not found")
      })
  public APIEndpoint getVersion(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the APIEndpoint", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(
              description = "APIEndpoint version number in the form `major`.`minor`",
              schema = @Schema(type = "string", example = "0.1 or 1.1"))
          @PathParam("version")
          String version) {
    return super.getVersionInternal(securityContext, id, version);
  }

  @POST
  @Operation(
      operationId = "createAPIEndpoint",
      summary = "Create a API Endpoint",
      description = "Create a API Endpoint under an existing `service`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The API Endpoint",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = APIEndpoint.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response create(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateAPIEndpoint create) {
    APIEndpoint apiEndpoint =
        mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    return create(uriInfo, securityContext, apiEndpoint);
  }

  @PUT
  @Path("/bulk")
  @Operation(
      operationId = "bulkCreateOrUpdateAPIEndpoints",
      summary = "Bulk create or update API endpoints",
      description =
          "Create or update multiple API endpoints in a single operation. "
              + "Returns a BulkOperationResult with success/failure details for each API endpoint.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Bulk operation results",
            content =
                @Content(
                    mediaType = "application/json",
                    schema =
                        @Schema(
                            implementation =
                                org.openmetadata.schema.type.api.BulkOperationResult.class))),
        @ApiResponse(
            responseCode = "202",
            description = "Bulk operation accepted for async processing",
            content =
                @Content(
                    mediaType = "application/json",
                    schema =
                        @Schema(
                            implementation =
                                org.openmetadata.schema.type.api.BulkOperationResult.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  @Parameter(
      name = "overrideMetadata",
      in = ParameterIn.QUERY,
      description =
          "When true, allows the bulk update to overwrite user-curated fields "
              + "(description, displayName, owners, tags) that bot-driven updates "
              + "normally preserve, and disables the sourceHash fast-path so unchanged "
              + "entities are re-evaluated. Defaults to false.",
      schema = @Schema(type = "boolean", defaultValue = "false"))
  public Response bulkCreateOrUpdate(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @DefaultValue("false") @QueryParam("async") boolean async,
      List<CreateAPIEndpoint> createRequests) {
    return processBulkRequest(uriInfo, securityContext, createRequests, mapper, async);
  }

  @DELETE
  @Path("/deleteStale")
  @Operation(
      operationId = "bulkDeleteStaleAPIEndpoints",
      summary = "Delete stale apiendpoints within a scope",
      description =
          "Delete entities within the given scope (service, database, or databaseSchema) "
              + "that the ingestion connector did not report in the current run. The connector "
              + "sends the set of FQNs it saw; entities in scope not in that set are considered "
              + "stale. By default the deletion is soft; pass hardDelete=true to hard-delete "
              + "instead. Returns a BulkOperationResult of deleted (or, for dryRun, would-be-deleted) "
              + "entities.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Stale deletion results",
            content =
                @Content(
                    mediaType = "application/json",
                    schema =
                        @Schema(
                            implementation =
                                org.openmetadata.schema.type.api.BulkOperationResult.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response deleteStale(
      @Context SecurityContext securityContext,
      @RequestBody(
              required = true,
              description =
                  "Scope to reconcile and the FQNs the connector saw this run. Carried as a"
                      + " request body on DELETE; a topology that strips it is rejected with 400"
                      + " rather than being read as an empty seen-set.",
              content = @Content(schema = @Schema(implementation = BulkDeleteStaleRequest.class)))
          @NotNull
          @Valid
          BulkDeleteStaleRequest request) {
    return deleteStaleEntities(securityContext, request);
  }

  @PATCH
  @Path("/{id}")
  @Operation(
      operationId = "patchAPIEndpoint",
      summary = "Update a APIEndpoint",
      description = "Update an existing APIEndpoint using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response updateMetric(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the APIEndpoint", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @RequestBody(
              description = "JsonPatch with array of operations",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_PATCH_JSON,
                      examples = {
                        @ExampleObject("[{op:remove, path:/a},{op:add, path: /b, value: val}]")
                      }))
          JsonPatch patch) {
    return patchInternal(uriInfo, securityContext, id, patch);
  }

  @PATCH
  @Path("/name/{fqn}")
  @Operation(
      operationId = "patchAPIEndpoint",
      summary = "Update a APIEndpoint using name.",
      description = "Update an existing APIEndpoint using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response updateAPIEndpoint(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the APIEndpoint", schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn,
      @RequestBody(
              description = "JsonPatch with array of operations",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_PATCH_JSON,
                      examples = {
                        @ExampleObject("[{op:remove, path:/a},{op:add, path: /b, value: val}]")
                      }))
          JsonPatch patch) {
    return patchInternal(uriInfo, securityContext, fqn, patch);
  }

  @PUT
  @Operation(
      operationId = "createOrUpdateAPIEndpoint",
      summary = "Update API Endpoint",
      description =
          "Create a API Endpoint, it it does not exist or update an existing API Endpoint.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The updated api endpoint ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = APIEndpoint.class)))
      })
  public Response createOrUpdate(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateAPIEndpoint create) {
    APIEndpoint apiEndpoint =
        mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    return createOrUpdate(uriInfo, securityContext, apiEndpoint);
  }

  @PUT
  @Path("/{id}/followers")
  @Operation(
      operationId = "addFollower",
      summary = "Add a follower",
      description = "Add a user identified by `userId` as followed of this APiEndpoint.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "OK",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ChangeEvent.class))),
        @ApiResponse(
            responseCode = "404",
            description = "APIEndpoint for instance {id} is not found")
      })
  public Response addFollower(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the APIEndpoint", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(
              description = "Id of the user to be added as follower",
              schema = @Schema(type = "UUID"))
          UUID userId) {
    return addFollowerInternal(securityContext, id, userId);
  }

  @DELETE
  @Path("/{id}/followers/{userId}")
  @Operation(
      summary = "Remove a follower",
      description = "Remove the user identified `userId` as a follower of the APIEndpoint.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "OK",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ChangeEvent.class)))
      })
  public Response deleteFollower(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the APIEndpoint", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(
              description = "Id of the user being removed as follower",
              schema = @Schema(type = "string"))
          @PathParam("userId")
          String userId) {
    return deleteFollowerInternal(securityContext, id, UUID.fromString(userId));
  }

  @PUT
  @Path("/{id}/vote")
  @Operation(
      operationId = "updateVoteForAPIEndpoint",
      summary = "Update Vote for a APIEndpoint",
      description = "Update vote for a APIEndpoint",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "OK",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ChangeEvent.class))),
        @ApiResponse(responseCode = "404", description = "model for instance {id} is not found")
      })
  public Response updateVote(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Entity", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Valid VoteRequest request) {
    return updateVoteInternal(securityContext, id, request);
  }

  @DELETE
  @Path("/{id}")
  @Operation(
      operationId = "deleteAPIEndpoint",
      summary = "Delete a APIEndpoint by id",
      description = "Delete a APIEndpoint by `id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(
            responseCode = "404",
            description = "APIEndpoint for instance {id} is not found")
      })
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(description = "Id of the APIEndpoint", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    return delete(uriInfo, securityContext, id, false, hardDelete);
  }

  @DELETE
  @Path("/async/{id}")
  @Operation(
      operationId = "deleteAPIEndpointAsync",
      summary = "Asynchronously delete a APIEndpoint by id",
      description = "Asynchronously delete a APIEndpoint by `id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(
            responseCode = "404",
            description = "APIEndpoint for instance {id} is not found")
      })
  public Response deleteByIdAsync(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(description = "Id of the APIEndpoint", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    return deleteByIdAsync(uriInfo, securityContext, id, false, hardDelete);
  }

  @DELETE
  @Path("/name/{fqn}")
  @Operation(
      operationId = "deleteAPIEndpointByFQN",
      summary = "Delete a APIEndpoint by fully qualified name",
      description = "Delete a APIEndpoint by `fullyQualifiedName`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(
            responseCode = "404",
            description = "APIEndpoint for instance {fqn} is not found")
      })
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(
              description = "Fully qualified name of the APIEndpoint",
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn) {
    return deleteByName(uriInfo, securityContext, fqn, false, hardDelete);
  }

  @PUT
  @Path("/restore")
  @Operation(
      operationId = "restore",
      summary = "Restore a soft deleted APIEndpoint",
      description = "Restore a soft deleted APIEndpoint.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully restored the APIEndpoint. ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = APIEndpoint.class)))
      })
  public Response restore(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid RestoreEntity restore) {
    return restoreEntity(uriInfo, securityContext, restore.getId());
  }
}
