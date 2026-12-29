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

package org.openmetadata.service.resources.drives;

import static org.openmetadata.common.utils.CommonUtil.listOf;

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
import org.openmetadata.schema.api.VoteRequest;
import org.openmetadata.schema.api.data.CreateFile;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.entity.data.File;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.type.api.BulkDeleteStaleRequest;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.FileRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.EntityListSortParams;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;

@Path("/v1/drives/files")
@Tag(name = "Files", description = "A `File` is a document or resource stored in a Drive Service.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "files")
public class FileResource extends EntityResource<File, FileRepository> {
  public static final String COLLECTION_PATH = "/v1/drives/files/";
  static final String FIELDS =
      "owners,directory,usageSummary,tags,fileExtension,extension,domains,sourceHash,lifeCycle,votes,followers,columns,sampleData";
  private final FileMapper mapper = new FileMapper();

  @Override
  public File addHref(UriInfo uriInfo, File file) {
    super.addHref(uriInfo, file);
    Entity.withHref(uriInfo, file.getDirectory());
    Entity.withHref(uriInfo, file.getService());
    return file;
  }

  @Override
  protected List<MetadataOperation> getEntitySpecificOperations() {
    addViewOperation("directory", MetadataOperation.VIEW_BASIC);
    addViewOperation("columns", MetadataOperation.VIEW_BASIC);
    addViewOperation("usageSummary", MetadataOperation.VIEW_USAGE);
    addViewOperation("sampleData", MetadataOperation.VIEW_SAMPLE_DATA);
    return listOf(
        MetadataOperation.VIEW_USAGE,
        MetadataOperation.EDIT_USAGE,
        MetadataOperation.VIEW_SAMPLE_DATA,
        MetadataOperation.EDIT_SAMPLE_DATA);
  }

  public FileResource(Authorizer authorizer, Limits limits) {
    super(Entity.FILE, authorizer, limits);
  }

  public static class FileList extends ResultList<File> {
    /* Required for serde */
  }

  @GET
  @Operation(
      operationId = "listFiles",
      summary = "List files",
      description =
          "Get a list of files, optionally filtered by `service` or `directory` it belongs to. Use `fields` "
              + "parameter to get only necessary fields. Use cursor-based pagination to limit the number "
              + "entries in the list using `limit` and `before` or `after` query params.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of files",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = FileList.class)))
      })
  public ResultList<File> list(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(
              description = "Filter files by service name",
              schema = @Schema(type = "string", example = "googleDrive"))
          @QueryParam("service")
          String serviceParam,
      @Parameter(
              description = "Filter files by directory fully qualified name",
              schema = @Schema(type = "string"))
          @QueryParam("directory")
          String directoryParam,
      @Parameter(description = "Filter files by file type", schema = @Schema(type = "string"))
          @QueryParam("fileType")
          String fileTypeParam,
      @Parameter(
              description = "List files at the root level (without parent) when `true`",
              schema = @Schema(type = "boolean"))
          @QueryParam("root")
          @DefaultValue("false")
          boolean root,
      @Parameter(description = "Limit the number files returned. (1 to 1000000, default = 10)")
          @DefaultValue("10")
          @QueryParam("limit")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(value = 1000000, message = "must be less than or equal to 1000000")
          int limitParam,
      @Parameter(
              description = "Returns list of files before this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("before")
          String before,
      @Parameter(
              description = "Returns list of files after this cursor",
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
            .addQueryParam("directory", directoryParam)
            .addQueryParam("fileType", fileTypeParam)
            .addQueryParam("root", String.valueOf(root));
    return super.listInternal(
        uriInfo, securityContext, fieldsParam, sort.applyTo(filter), limitParam, before, after);
  }

  @GET
  @Path("/{id}")
  @Operation(
      operationId = "getFileByID",
      summary = "Get a file by Id",
      description = "Get a file by `Id`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The file",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = File.class))),
        @ApiResponse(responseCode = "404", description = "File for instance {id} is not found")
      })
  public File get(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the file", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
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
      operationId = "getFileByFQN",
      summary = "Get a file by fully qualified name",
      description = "Get a file by fully qualified name.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The file",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = File.class))),
        @ApiResponse(responseCode = "404", description = "File for instance {fqn} is not found")
      })
  public File getByName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fully qualified name of the file",
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn,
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

  @POST
  @Operation(
      operationId = "createFile",
      summary = "Create a file",
      description = "Create a new file under an existing `directory`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The file",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = File.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response create(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateFile create) {
    File file = mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    return create(uriInfo, securityContext, file);
  }

  @PUT
  @Path("/bulk")
  @Operation(
      operationId = "bulkCreateOrUpdateFiles",
      summary = "Bulk create or update files",
      description = "Create or update multiple files in a single operation.",
      responses = {
        @ApiResponse(responseCode = "200", description = "Bulk operation results"),
        @ApiResponse(
            responseCode = "202",
            description = "Bulk operation accepted for async processing"),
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
      List<CreateFile> createRequests) {
    return processBulkRequest(uriInfo, securityContext, createRequests, mapper, async);
  }

  @DELETE
  @Path("/deleteStale")
  @Operation(
      operationId = "bulkDeleteStaleFiles",
      summary = "Delete stale files within a scope",
      description =
          "Delete entities within the given scope that the ingestion connector did not report in "
              + "the current run. The connector sends the set of FQNs it saw; entities in scope not "
              + "in that set are considered stale. By default the deletion is soft; pass "
              + "hardDelete=true to hard-delete instead. Returns a BulkOperationResult of deleted "
              + "(or, for dryRun, would-be-deleted) entities.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Stale deletion results",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BulkOperationResult.class))),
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
      operationId = "patchFile",
      summary = "Update a file",
      description = "Update an existing file using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response patch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the file", schema = @Schema(type = "UUID")) @PathParam("id")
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
      operationId = "patchFile",
      summary = "Update a file by name.",
      description = "Update an existing file using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response patch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the file", schema = @Schema(type = "string"))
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
      operationId = "createOrUpdateFile",
      summary = "Create or update a file",
      description = "Create a new file, if it does not exist or update an existing file.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The file",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = File.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response createOrUpdate(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateFile create) {
    File file = mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    return createOrUpdate(uriInfo, securityContext, file);
  }

  @DELETE
  @Path("/{id}")
  @Operation(
      operationId = "deleteFile",
      summary = "Delete a file by Id",
      description = "Delete a file by `Id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "File for instance {id} is not found")
      })
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(description = "Id of the file", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    return delete(uriInfo, securityContext, id, false, hardDelete);
  }

  @DELETE
  @Path("/name/{fqn}")
  @Operation(
      operationId = "deleteFileByFQN",
      summary = "Delete a file by fully qualified name",
      description = "Delete a file by `fullyQualifiedName`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "File for instance {fqn} is not found")
      })
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(
              description = "Fully qualified name of the file",
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn) {
    return deleteByName(uriInfo, securityContext, fqn, false, hardDelete);
  }

  @DELETE
  @Path("/async/{id}")
  @Operation(
      operationId = "deleteFileAsync",
      summary = "Asynchronously delete a file by Id",
      description = "Asynchronously delete a file by `Id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "File for instance {id} is not found")
      })
  public Response deleteByIdAsync(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(description = "Recursively delete this entity and its children. (Default `false`)")
          @QueryParam("recursive")
          @DefaultValue("false")
          boolean recursive,
      @Parameter(description = "Id of the file", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    return deleteByIdAsync(uriInfo, securityContext, id, recursive, hardDelete);
  }

  @PUT
  @Path("{id}/restore")
  @Operation(
      operationId = "restoreFile",
      summary = "Restore a soft deleted file",
      description = "Restore a soft deleted file.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully restored the file ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = File.class)))
      })
  public Response restoreFile(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the file", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    return restoreEntity(uriInfo, securityContext, id);
  }

  @PUT
  @Path("/restore")
  @Operation(
      operationId = "restoreFileById",
      summary = "Restore a soft deleted file by id",
      description = "Restore a soft deleted file by id.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully restored the file",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = File.class)))
      })
  public Response restore(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid RestoreEntity restore) {
    return restoreEntity(uriInfo, securityContext, restore.getId());
  }

  @GET
  @Path("/{id}/versions")
  @Operation(
      operationId = "listAllFileVersion",
      summary = "List file versions",
      description = "Get a list of all the versions of a file identified by `Id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of file versions",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntityHistory.class)))
      })
  public EntityHistory listVersions(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the file", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    return super.listVersionsInternal(securityContext, id);
  }

  @GET
  @Path("/{id}/versions/{version}")
  @Operation(
      operationId = "getSpecificFileVersion",
      summary = "Get a specific version of the file",
      description = "Get a specific version of the file identified by `Id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "File",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = File.class))),
        @ApiResponse(
            responseCode = "404",
            description = "File for instance {id} and version {version} is not found")
      })
  public File getVersion(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the file", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Parameter(
              description = "File version number in the form `major`.`minor`",
              schema = @Schema(type = "string", example = "0.1 or 1.1"))
          @PathParam("version")
          String version) {
    return super.getVersionInternal(securityContext, id, version);
  }

  @PUT
  @Path("/{id}/followers")
  @Operation(
      operationId = "addFollowerToFile",
      summary = "Add a follower",
      description = "Add a user identified by `userId` as follower of this file",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "OK",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ChangeEvent.class))),
        @ApiResponse(responseCode = "404", description = "File for instance {id} is not found")
      })
  public Response addFollower(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the file", schema = @Schema(type = "UUID")) @PathParam("id")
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
      operationId = "removeFollowerFromFile",
      summary = "Remove a follower",
      description = "Remove the user identified `userId` as a follower of the file.",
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
      @Parameter(description = "Id of the file", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Parameter(
              description = "Id of the user being removed as follower",
              schema = @Schema(type = "UUID"))
          @PathParam("userId")
          UUID userId) {
    return deleteFollowerInternal(securityContext, id, userId);
  }

  @PUT
  @Path("/{id}/vote")
  @Operation(
      operationId = "updateVoteForFile",
      summary = "Update Vote for a file",
      description = "Update vote for a file",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "OK",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ChangeEvent.class))),
        @ApiResponse(responseCode = "404", description = "File for instance {id} is not found")
      })
  public Response updateVote(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the file", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Valid VoteRequest request) {
    return updateVoteInternal(securityContext, id, request);
  }

  @PUT
  @Path("/{id}/sampleData")
  @Operation(
      operationId = "addSampleData",
      summary = "Add sample data",
      description = "Add sample data to the file.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The file with sample data",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = File.class)))
      })
  public File addSampleData(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the file", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Valid TableData tableData) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_SAMPLE_DATA);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    File file = repository.addSampleData(id, tableData);
    return addHref(uriInfo, file);
  }

  @GET
  @Path("/{id}/sampleData")
  @Operation(
      operationId = "getSampleData",
      summary = "Get sample data",
      description = "Get sample data from the file.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The file with sample data",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = File.class)))
      })
  public File getSampleData(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the file", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.VIEW_SAMPLE_DATA);
    ResourceContext<?> resourceContext = getResourceContextById(id);
    authorizer.authorize(securityContext, operationContext, resourceContext);
    File file = repository.getSampleData(id);
    return addHref(uriInfo, file);
  }

  @DELETE
  @Path("/{id}/sampleData")
  @Operation(
      operationId = "deleteSampleData",
      summary = "Delete sample data",
      description = "Delete sample data from the file.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The file",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = File.class)))
      })
  public File deleteSampleData(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the file", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_SAMPLE_DATA);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    File file = repository.deleteSampleData(id);
    return addHref(uriInfo, file);
  }
}
