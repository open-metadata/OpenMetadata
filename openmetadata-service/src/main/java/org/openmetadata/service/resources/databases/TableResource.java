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

package org.openmetadata.service.resources.databases;

import static org.openmetadata.common.utils.CommonUtil.listOf;
import static org.openmetadata.service.search.SearchUtils.getRequiredEntityRelationshipFields;
import static org.openmetadata.service.security.DefaultAuthorizer.getSubjectContext;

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
import jakarta.validation.constraints.Size;
import jakarta.ws.rs.BadRequestException;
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
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.api.VoteRequest;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.data.CreateTableProfile;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.api.entityRelationship.EntityRelationshipDirection;
import org.openmetadata.schema.api.entityRelationship.SearchEntityRelationshipRequest;
import org.openmetadata.schema.api.entityRelationship.SearchEntityRelationshipResult;
import org.openmetadata.schema.api.tests.CreateCustomMetric;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.tests.CustomMetric;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.DataModel;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.PipelineObservability;
import org.openmetadata.schema.type.RegexMode;
import org.openmetadata.schema.type.SystemProfile;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.type.TableJoins;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.schema.type.TableProfilerConfig;
import org.openmetadata.schema.type.api.BulkDeleteStaleRequest;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.jdbi3.TableRepository.ColumnFilter;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.monitoring.LatencyPhase;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.EntityListSortParams;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.search.EntityRelationshipPermissionFilter;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ColumnFieldAccess;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.util.FullyQualifiedName;

@Path("/v1/tables")
@Tag(
    name = "Tables",
    description =
        "`Table` organizes data in rows and columns and is defined in a `Database Schema`.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "tables")
public class TableResource extends EntityResource<Table, TableRepository> {
  private final TableMapper mapper = new TableMapper();
  public static final String COLLECTION_PATH = "/v1/tables/";
  public static final String FIELDS =
      "tableConstraints,tablePartition,tableSharding,usageSummary,owners,customMetrics,columns,sampleData,"
          + "tags,followers,joins,schemaDefinition,dataModel,extension,testSuite,domains,dataProducts,lifeCycle,sourceHash";

  @Override
  public Table addHref(UriInfo uriInfo, Table table) {
    super.addHref(uriInfo, table);
    Entity.withHref(uriInfo, table.getDatabaseSchema());
    Entity.withHref(uriInfo, table.getDatabase());
    Entity.withHref(uriInfo, table.getService());
    return table;
  }

  public TableResource(Authorizer authorizer, Limits limits) {
    super(Entity.TABLE, authorizer, limits);
  }

  @Override
  protected List<MetadataOperation> getEntitySpecificOperations() {
    allowedFields.add("customMetrics");
    addViewOperation(
        "columns,tableConstraints,tablePartition,joins,schemaDefinition,dataModel",
        MetadataOperation.VIEW_BASIC);
    addViewOperation("usageSummary", MetadataOperation.VIEW_USAGE);
    addViewOperation("customMetrics", MetadataOperation.VIEW_TESTS);
    addViewOperation("testSuite", MetadataOperation.VIEW_TESTS);
    addViewOperation("sampleData", MetadataOperation.VIEW_SAMPLE_DATA);
    return listOf(
        MetadataOperation.VIEW_TESTS,
        MetadataOperation.VIEW_QUERIES,
        MetadataOperation.VIEW_DATA_PROFILE,
        MetadataOperation.VIEW_SAMPLE_DATA,
        MetadataOperation.VIEW_USAGE,
        MetadataOperation.VIEW_PROFILER_GLOBAL_CONFIGURATION,
        MetadataOperation.EDIT_TESTS,
        MetadataOperation.EDIT_QUERIES,
        MetadataOperation.EDIT_DATA_PROFILE,
        MetadataOperation.EDIT_SAMPLE_DATA,
        MetadataOperation.EDIT_LINEAGE,
        MetadataOperation.EDIT_ENTITY_RELATIONSHIP,
        MetadataOperation.CREATE_TESTS);
  }

  public static class TableList extends ResultList<Table> {
    /* Required for serde */
  }

  public static class TableProfileList extends ResultList<TableProfile> {
    /* Required for serde */
  }

  public static class ColumnProfileList extends ResultList<ColumnProfile> {
    /* Required for serde */
  }

  public static class SystemProfileList extends ResultList<SystemProfile> {
    /* Required for serde */
  }

  public static class TableColumnList extends ResultList<org.openmetadata.schema.type.Column> {
    /* Required for serde */
  }

  @GET
  @Operation(
      operationId = "listTables",
      summary = "List tables",
      description =
          "Get a list of tables, optionally filtered by `database` it belongs to. Use `fields` "
              + "parameter to get only necessary fields. Use cursor-based pagination to limit the number "
              + "entries in the list using `limit` and `before` or `after` query params.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of tables",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TableList.class)))
      })
  public ResultList<Table> list(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(
              description = "Filter tables by database service name",
              schema = @Schema(type = "string", example = "snowflakeWestCoast"))
          @QueryParam("service")
          String serviceParam,
      @Parameter(
              description = "Filter tables by database fully qualified name",
              schema = @Schema(type = "string", example = "snowflakeWestCoast.financeDB"))
          @QueryParam("database")
          String databaseParam,
      @Parameter(
              description = "Filter tables by databaseSchema fully qualified name",
              schema = @Schema(type = "string", example = "snowflakeWestCoast.financeDB.schema"))
          @QueryParam("databaseSchema")
          String databaseSchemaParam,
      @Parameter(
              description =
                  "Filter tables by database schema regex pattern applied to databaseSchema.name by default. "
                      + "To apply the regex to the fully qualified name, set regexFilterByFqn=true. "
                      + "For better performance, use this in combination with the database query filter.",
              schema = @Schema(type = "string", example = "finance_schema_.*"))
          @QueryParam("databaseSchemaRegex")
          String databaseSchemaParamRegex,
      @Parameter(
              description =
                  "Filter tables by table regex pattern applied to the table name by default. "
                      + "To apply the regex to the table fully qualified name, set regexFilterByFqn=true. "
                      + "For better performance, use this in combination with the database and/or databaseSchema query filters.",
              schema = @Schema(type = "string", example = "orders_.*"))
          @QueryParam("tableRegex")
          String tableParamRegex,
      @Parameter(
              description =
                  "Include tables with an empty test suite (i.e. no test cases have been created for this table). Default to true",
              schema = @Schema(type = "boolean", example = "true"))
          @QueryParam("includeEmptyTestSuite")
          @DefaultValue("true")
          boolean includeEmptyTestSuite,
      @Parameter(description = "Limit the number tables returned. (1 to 1000000, default = 10) ")
          @DefaultValue("10")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(value = 1000000, message = "must be less than or equal to 1000000")
          @QueryParam("limit")
          int limitParam,
      @Parameter(
              description = "Returns list of tables before this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("before")
          String before,
      @Parameter(
              description = "Returns list of tables after this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("after")
          String after,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include,
      @Parameter(
              description =
                  "When true, regex filters match against fullyQualifiedName instead of name. Default is false.",
              schema = @Schema(type = "boolean", example = "false"))
          @QueryParam("regexFilterByFqn")
          @DefaultValue("false")
          boolean regexFilterByFqn,
      @Parameter(
              description =
                  "Controls how regex filters are applied. 'include' returns matching entities, 'exclude' returns non-matching entities. Default is 'include'.",
              schema = @Schema(implementation = RegexMode.class))
          @QueryParam("regexMode")
          @DefaultValue("include")
          RegexMode regexMode,
      @BeanParam EntityListSortParams sort) {
    ListFilter filter = new ListFilter(include);
    if (serviceParam != null) {
      filter.addQueryParam("service", serviceParam);
    }
    if (databaseParam != null) {
      filter.addQueryParam("database", databaseParam);
    }
    if (databaseSchemaParam != null) {
      filter.addQueryParam("databaseSchema", databaseSchemaParam);
    }
    if (regexFilterByFqn) {
      filter.addQueryParam("regexFilterByFqn", true);
    }
    if (regexMode != null) {
      filter.addQueryParam("regexMode", regexMode.value());
    }
    if (databaseSchemaParamRegex != null) {
      filter.addQueryParam("databaseSchemaRegex", databaseSchemaParamRegex);
      filter.addQueryParam("databaseSchemaRegexField", "databaseSchema.name");
    }
    if (tableParamRegex != null) {
      filter.addQueryParam("tableRegex", tableParamRegex);
      filter.addQueryParam("tableRegexField", "name");
    }
    // Only add includeEmptyTestSuite when it's explicitly false (default is true)
    if (!includeEmptyTestSuite) {
      if (sort.isSorted()) {
        throw new BadRequestException("sortBy cannot be combined with includeEmptyTestSuite=false");
      }
      filter.addQueryParam("includeEmptyTestSuite", false);
    }
    return super.listInternal(
        uriInfo, securityContext, fieldsParam, sort.applyTo(filter), limitParam, before, after);
  }

  @GET
  @Path("/{id}")
  @Operation(
      operationId = "getTableByID",
      summary = "Get a table by Id",
      description = "Get a table by `Id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "table",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class))),
        @ApiResponse(responseCode = "404", description = "Table for instance {id} is not found")
      })
  public Table get(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "table Id", schema = @Schema(type = "UUID")) @PathParam("id")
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
      operationId = "getTableByFQN",
      summary = "Get a table by fully qualified name",
      description = "Get a table by fully qualified table name.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "table",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class))),
        @ApiResponse(responseCode = "404", description = "Table for instance {fqn} is not found")
      })
  public Table getByName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fully qualified name of the table",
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

  @GET
  @Path("/{id}/versions")
  @Operation(
      operationId = "listAllTableVersion",
      summary = "List table versions",
      description = "Get a list of all the versions of a table identified by `Id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of table versions",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntityHistory.class)))
      })
  public EntityHistory listVersions(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Table Id", schema = @Schema(type = "string")) @PathParam("id")
          UUID id) {
    return super.listVersionsInternal(securityContext, id);
  }

  @GET
  @Path("/{id}/versions/{version}")
  @Operation(
      operationId = "getSpecificDatabaseVersion",
      summary = "Get a version of the table",
      description = "Get a version of the table by given `Id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "table",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class))),
        @ApiResponse(
            responseCode = "404",
            description = "Table for instance {id} and version {version} is not found")
      })
  public Table getVersion(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Table Id", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Parameter(
              description = "Table version number in the form `major`.`minor`",
              schema = @Schema(type = "string", example = "0.1 or 1.1"))
          @PathParam("version")
          String version) {
    return super.getVersionInternal(securityContext, id, version);
  }

  @POST
  @Operation(
      operationId = "createTable",
      summary = "Create a table",
      description = "Create a new table under an existing `database`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "table",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response create(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateTable create) {
    Table table = mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    return create(uriInfo, securityContext, table);
  }

  @PUT
  @Operation(
      operationId = "createOrUpdateTable",
      summary = "Create or update a table",
      description =
          "Create a table, if it does not exist. If a table already exists, update the table.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The table",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response createOrUpdate(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateTable create) {
    Table table = mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    return createOrUpdate(uriInfo, securityContext, table);
  }

  @PUT
  @Path("/bulk")
  @Operation(
      operationId = "bulkCreateOrUpdateTables",
      summary = "Bulk create or update tables",
      description =
          "Create or update multiple tables in a single operation. "
              + "Returns a BulkOperationResult with success/failure details for each table.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Bulk operation results",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BulkOperationResult.class))),
        @ApiResponse(
            responseCode = "202",
            description = "Bulk operation accepted for async processing",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BulkOperationResult.class))),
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
      List<CreateTable> createRequests) {
    return processBulkRequest(uriInfo, securityContext, createRequests, mapper, async);
  }

  @DELETE
  @Path("/deleteStale")
  @Operation(
      operationId = "bulkDeleteStaleTables",
      summary = "Delete stale tables within a scope",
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
      operationId = "patchTable",
      summary = "Update a table",
      description = "Update an existing table using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response patch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @RequestBody(
              description = "JsonPatch with array of operations",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_PATCH_JSON,
                      examples = {
                        @ExampleObject("[{op:remove, path:/a},{op:add, path: /b, value: val}]")
                      }))
          JsonPatch patch,
      @Parameter(
              description =
                  "Optional source of the change. If the change is made by a user use 'Manual'.",
              schema = @Schema(implementation = ChangeSource.class))
          @QueryParam("changeSource")
          ChangeSource changeSource) {
    return patchInternal(uriInfo, securityContext, id, patch, changeSource);
  }

  @PATCH
  @Path("/name/{fqn}")
  @Operation(
      operationId = "patchTable",
      summary = "Update a table by name.",
      description = "Update an existing table using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response patch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the table", schema = @Schema(type = "string"))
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
          JsonPatch patch,
      @Parameter(
              description = "Context of the change",
              schema = @Schema(implementation = ChangeSource.class))
          @QueryParam("changeSource")
          ChangeSource changeSource) {
    return patchInternal(uriInfo, securityContext, fqn, patch, changeSource);
  }

  @GET
  @Path("/name/{name}/exportAsync")
  @Produces(MediaType.TEXT_PLAIN)
  @Valid
  @Operation(
      operationId = "exportTable",
      summary = "Export table in CSV format",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Exported csv with columns from the table",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = String.class)))
      })
  public Response exportCsvAsync(
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the table", schema = @Schema(type = "string"))
          @PathParam("name")
          String name) {
    return exportCsvInternalAsync(securityContext, name, false);
  }

  @GET
  @Path("/name/{name}/export")
  @Produces(MediaType.TEXT_PLAIN)
  @Valid
  @Operation(
      operationId = "exportTable",
      summary = "Export table in CSV format",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Exported csv with columns from the table",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = String.class)))
      })
  public String exportCsv(
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the table", schema = @Schema(type = "string"))
          @PathParam("name")
          String name)
      throws IOException {
    return exportCsvInternal(securityContext, name, false);
  }

  @PUT
  @Path("/name/{name}/import")
  @Consumes(MediaType.TEXT_PLAIN)
  @Valid
  @Operation(
      operationId = "importTable",
      summary = "Import columns from CSV to update table (no creation allowed)",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Import result",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = CsvImportResult.class)))
      })
  public CsvImportResult importCsv(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the table", schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
      @Parameter(
              description =
                  "Dry-run when true is used for validating the CSV without really importing it. (default=true)",
              schema = @Schema(type = "boolean"))
          @DefaultValue("true")
          @QueryParam("dryRun")
          boolean dryRun,
      String csv)
      throws IOException {
    return importCsvInternal(uriInfo, securityContext, name, csv, dryRun, false);
  }

  @PUT
  @Path("/name/{name}/importAsync")
  @Consumes(MediaType.TEXT_PLAIN)
  @Valid
  @Operation(
      operationId = "importTableAsync",
      summary = "Import columns from CSV to update table asynchronously (no creation allowed)",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Import result",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = CsvImportResult.class)))
      })
  public Response importCsvAsync(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the table", schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
      @Parameter(
              description =
                  "Dry-run when true is used for validating the CSV without really importing it. (default=true)",
              schema = @Schema(type = "boolean"))
          @DefaultValue("true")
          @QueryParam("dryRun")
          boolean dryRun,
      String csv) {
    return importCsvInternalAsync(uriInfo, securityContext, name, csv, dryRun, false);
  }

  @DELETE
  @Path("/{id}")
  @Operation(
      operationId = "deleteTable",
      summary = "Delete a table by Id",
      description = "Delete a table by `Id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "Table for instance {id} is not found")
      })
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(
              description = "Recursively delete this entity and it's children. (Default `false`)")
          @QueryParam("recursive")
          @DefaultValue("false")
          boolean recursive,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    return delete(uriInfo, securityContext, id, recursive, hardDelete);
  }

  @DELETE
  @Path("/async/{id}")
  @Operation(
      operationId = "deleteTableAsync",
      summary = "Asynchronously delete a table by Id",
      description = "Asynchronously delete a table by `Id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "Table for instance {id} is not found")
      })
  public Response deleteByIdAsync(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(
              description = "Recursively delete this entity and it's children. (Default `false`)")
          @QueryParam("recursive")
          @DefaultValue("false")
          boolean recursive,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    return deleteByIdAsync(uriInfo, securityContext, id, recursive, hardDelete);
  }

  @DELETE
  @Path("/name/{fqn}")
  @Operation(
      operationId = "deleteTable",
      summary = "Delete a table by fully qualified name",
      description = "Delete a table by `fullyQualifiedName`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "Table for instance {fqn} is not found")
      })
  public Response deleteByFqn(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(
              description = "Recursively delete this entity and it's children. (Default `false`)")
          @QueryParam("recursive")
          @DefaultValue("false")
          boolean recursive,
      @Parameter(description = "Name of the table", schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn) {
    return deleteByName(uriInfo, securityContext, fqn, recursive, hardDelete);
  }

  @PUT
  @Path("/restore")
  @Operation(
      operationId = "restore",
      summary = "Restore a soft deleted table",
      description =
          "Restore a soft deleted table. Pass async=true to run the restore in the background"
              + " and receive a 202 Accepted response with a job id.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully restored the Table ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class))),
        @ApiResponse(
            responseCode = "202",
            description = "Async restore started. Track completion via the jobId.",
            content =
                @Content(
                    mediaType = "application/json",
                    schema =
                        @Schema(
                            implementation =
                                org.openmetadata.service.util.RestoreEntityResponse.class)))
      })
  public Response restoreTable(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Run the restore asynchronously. (Default = `false`)")
          @QueryParam("async")
          @DefaultValue("false")
          boolean async,
      @Valid RestoreEntity restore) {
    return restoreEntity(uriInfo, securityContext, restore.getId(), async);
  }

  @PUT
  @Path("/{id}/followers")
  @Operation(
      operationId = "addFollowerToTable",
      summary = "Add a follower",
      description = "Add a user identified by `userId` as followed of this table",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "OK",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ChangeEvent.class))),
        @ApiResponse(responseCode = "404", description = "Table for instance {id} is not found")
      })
  public Response addFollower(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Parameter(
              description = "Id of the user to be added as follower",
              schema = @Schema(type = "string"))
          UUID userId) {
    return addFollowerInternal(securityContext, id, userId);
  }

  @PUT
  @Path("/{id}/joins")
  @Operation(
      operationId = "addTableJoinInfo",
      summary = "Add table join information",
      description =
          "Add information about other tables that this table is joined with. Join information can only"
              + " be added for the last 30 days starting today.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully updated the Table",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class))),
        @ApiResponse(responseCode = "404", description = "Table for instance {id} is not found"),
        @ApiResponse(
            responseCode = "400",
            description = "Date range can only include past 30 days starting today")
      })
  public Table addJoins(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Valid TableJoins joins) {
    // TODO add EDIT_JOINS operation
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_ALL);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    Table table = repository.addJoins(id, joins);
    return addHref(uriInfo, table);
  }

  @PUT
  @Path("/{id}/sampleData")
  @LatencyPhase("tableSampleDataPut")
  @Operation(
      operationId = "addSampleData",
      summary = "Add sample data",
      description = "Add sample data to the table.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully update the Table",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class)))
      })
  public Table addSampleData(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Valid TableData tableData) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_SAMPLE_DATA);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    Table table = repository.addSampleData(id, tableData);
    return addHref(uriInfo, table);
  }

  @GET
  @Path("/{id}/sampleData")
  @LatencyPhase("tableSampleDataGet")
  @Operation(
      operationId = "getSampleData",
      summary = "Get sample data",
      description = "Get sample data from the table.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully update the Table",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class)))
      })
  public Table getSampleData(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.VIEW_SAMPLE_DATA);
    ResourceContext<?> resourceContext = getResourceContextById(id);
    authorizer.authorize(securityContext, operationContext, resourceContext);
    boolean authorizePII = authorizer.authorizePII(securityContext, resourceContext.getOwners());

    Table table = repository.getSampleData(id, authorizePII);
    return addHref(uriInfo, table);
  }

  @DELETE
  @Path("/{id}/sampleData")
  @LatencyPhase("tableSampleDataDelete")
  @Operation(
      operationId = "deleteSampleData",
      summary = "Delete sample data",
      description = "Delete sample data from the table.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully update the Table",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class)))
      })
  public Table deleteSampleData(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_SAMPLE_DATA);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    Table table = repository.deleteSampleData(id);
    return addHref(uriInfo, table);
  }

  @PUT
  @Path("/{id}/pipelineObservability")
  @LatencyPhase("tablePipelineObservabilityPut")
  @Operation(
      operationId = "addPipelineObservability",
      summary = "Add pipeline observability data",
      description = "Add pipeline observability data to the table.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully update the Table",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class)))
      })
  public Table addPipelineObservability(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @RequestBody(
              description = "Pipeline observability data",
              required = true,
              content =
                  @Content(
                      mediaType = "application/json",
                      schema =
                          @Schema(type = "array", implementation = PipelineObservability.class)))
          List<PipelineObservability> pipelineObservability) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_ALL);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    Table table = repository.addPipelineObservability(id, pipelineObservability);
    return addHref(uriInfo, table);
  }

  @GET
  @Path("/{id}/pipelineObservability")
  @LatencyPhase("tablePipelineObservabilityGet")
  @Operation(
      operationId = "getPipelineObservability",
      summary = "Get pipeline observability data",
      description = "Get pipeline observability data for the table.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of pipeline observability data",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(type = "array", implementation = PipelineObservability.class)))
      })
  public List<PipelineObservability> getPipelineObservability(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.VIEW_ALL);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    return repository.getPipelineObservability(id);
  }

  @GET
  @Path("/name/{fqn}/pipelineObservability")
  @LatencyPhase("tablePipelineObservabilityGetByName")
  @Operation(
      operationId = "getPipelineObservabilityByFQN",
      summary = "Get pipeline observability data by table FQN",
      description = "Get pipeline observability data for the table using fully qualified name.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of pipeline observability data",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(type = "array", implementation = PipelineObservability.class)))
      })
  public List<PipelineObservability> getPipelineObservabilityByName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fully qualified name of the table",
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.VIEW_ALL);
    authorizer.authorize(securityContext, operationContext, getResourceContextByName(fqn));
    return repository.getPipelineObservabilityByName(fqn);
  }

  @DELETE
  @Path("/{id}/pipelineObservability")
  @LatencyPhase("tablePipelineObservabilityDelete")
  @Operation(
      operationId = "deletePipelineObservability",
      summary = "Delete pipeline observability data",
      description = "Delete pipeline observability data from the table.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully update the Table",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class)))
      })
  public Table deletePipelineObservability(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_ALL);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    Table table = repository.deletePipelineObservability(id);
    return addHref(uriInfo, table);
  }

  @PUT
  @Path("/{id}/pipelineObservability/{pipelineFqn}")
  @LatencyPhase("tablePipelineObservabilityPutSingle")
  @Operation(
      operationId = "addSinglePipelineObservability",
      summary = "Add or update single pipeline observability data",
      description =
          "Add or update pipeline observability data for a specific pipeline on the table.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully update the Table",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class)))
      })
  public Table addSinglePipelineObservability(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Parameter(description = "Fully qualified name of the pipeline") @PathParam("pipelineFqn")
          String pipelineFqn,
      @RequestBody(
              description = "Pipeline observability data",
              required = true,
              content =
                  @Content(
                      mediaType = "application/json",
                      schema = @Schema(implementation = PipelineObservability.class)))
          PipelineObservability pipelineObservability) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_ALL);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    Table table = repository.addSinglePipelineObservability(id, pipelineObservability);
    return addHref(uriInfo, table);
  }

  @DELETE
  @Path("/{id}/pipelineObservability/{pipelineFqn}")
  @LatencyPhase("tablePipelineObservabilityDeleteSingle")
  @Operation(
      operationId = "deleteSinglePipelineObservability",
      summary = "Delete single pipeline observability data",
      description = "Delete pipeline observability data for a specific pipeline from the table.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully update the Table",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class)))
      })
  public Table deleteSinglePipelineObservability(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Parameter(description = "Fully qualified name of the pipeline") @PathParam("pipelineFqn")
          String pipelineFqn) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_ALL);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    Table table = repository.deleteSinglePipelineObservability(id, pipelineFqn);
    return addHref(uriInfo, table);
  }

  @PUT
  @Path("/{id}/tableProfilerConfig")
  @LatencyPhase("tableProfilerConfigPut")
  @Operation(
      operationId = "addDataProfilerConfig",
      summary = "Add table profile config",
      description = "Add table profile config to the table.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully updated the Table ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class)))
      })
  public Table addDataProfilerConfig(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Valid TableProfilerConfig tableProfilerConfig) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_DATA_PROFILE);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    Table table = repository.addTableProfilerConfig(id, tableProfilerConfig);
    return addHref(uriInfo, table);
  }

  @GET
  @Path("/{id}/tableProfilerConfig")
  @LatencyPhase("tableProfilerConfigGet")
  @Operation(
      operationId = "getDataProfilerConfig",
      summary = "Get table profile config",
      description = "Get table profile config to the table.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully updated the Table ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class)))
      })
  public Table getDataProfilerConfig(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.VIEW_DATA_PROFILE);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    Table table = repository.find(id, Include.NON_DELETED);
    return addHref(
        uriInfo, table.withTableProfilerConfig(repository.getTableProfilerConfig(table)));
  }

  @DELETE
  @Path("/{id}/tableProfilerConfig")
  @LatencyPhase("tableProfilerConfigDelete")
  @Operation(
      operationId = "delete DataProfilerConfig",
      summary = "Delete table profiler config",
      description = "delete table profile config to the table.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully deleted the Table profiler config",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class)))
      })
  public Table deleteDataProfilerConfig(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_DATA_PROFILE);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    Table table = repository.deleteTableProfilerConfig(id);
    return addHref(uriInfo, table);
  }

  @GET
  @Path("/{fqn}/tableProfile/latest")
  @LatencyPhase("tableProfileLatestGet")
  @Operation(
      operationId = "Get the latest table and column profile",
      summary = "Get the latest table profile",
      description = "Get the latest table and column profile ",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Table with profile and column profile",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class)))
      })
  public Response getLatestTableProfile(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "FQN of the table or column", schema = @Schema(type = "String"))
          @PathParam("fqn")
          String fqn,
      @Parameter(description = "Include column profile", schema = @Schema(type = "boolean"))
          @QueryParam("includeColumnProfile")
          @DefaultValue("true")
          boolean includeColumnProfile) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.VIEW_DATA_PROFILE);
    ResourceContext<?> resourceContext = getResourceContextByName(fqn);
    authorizer.authorize(securityContext, operationContext, resourceContext);

    return Response.status(Response.Status.OK)
        .entity(
            JsonUtils.pojoToJson(
                repository.getLatestTableProfile(
                    fqn, includeColumnProfile, authorizer, securityContext)))
        .build();
  }

  @GET
  @Path("/{fqn}/tableProfile")
  @LatencyPhase("tableProfileListGet")
  @Operation(
      operationId = "list Profiles",
      summary = "List of table profiles",
      description =
          "Get a list of all the table profiles for the given table fqn, optionally filtered by `extension`, `startTs` and `endTs` of the profile. "
              + "Use cursor-based pagination to limit the number of "
              + "entries in the list using `limit` and `before` or `after` query params.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of table profiles",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TableProfileList.class)))
      })
  public Response listTableProfiles(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "FQN of the table or column", schema = @Schema(type = "String"))
          @PathParam("fqn")
          String fqn,
      @Parameter(
              description = "Filter table/column profiles after the given start timestamp",
              schema = @Schema(type = "number"))
          @QueryParam("startTs")
          Long startTs,
      @Parameter(
              description = "Filter table/column profiles before the given end timestamp",
              schema = @Schema(type = "number"))
          @QueryParam("endTs")
          Long endTs) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.VIEW_DATA_PROFILE);
    authorizer.authorize(securityContext, operationContext, getResourceContextByName(fqn));
    return Response.status(Response.Status.OK)
        .entity(JsonUtils.pojoToJson(repository.getTableProfiles(fqn, startTs, endTs)))
        .build();
  }

  @GET
  @Path("/{fqn}/columnProfile")
  @Operation(
      operationId = "list column Profiles",
      summary = "List of column profiles",
      description =
          "Get a list of all the column profiles for the given table fqn, optionally filtered by `extension`, `startTs` and `endTs` of the profile. "
              + "Use cursor-based pagination to limit the number of "
              + "entries in the list using `limit` and `before` or `after` query params.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of table profiles",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ColumnProfileList.class)))
      })
  public ResultList<ColumnProfile> listColumnProfiles(
      @Context SecurityContext securityContext,
      @Parameter(description = "FQN of the column", schema = @Schema(type = "String"))
          @PathParam("fqn")
          String fqn,
      @Parameter(
              description = "Filter table/column profiles after the given start timestamp",
              schema = @Schema(type = "number"))
          @NotNull
          @QueryParam("startTs")
          Long startTs,
      @Parameter(
              description = "Filter table/column profiles before the given end timestamp",
              schema = @Schema(type = "number"))
          @NotNull
          @QueryParam("endTs")
          Long endTs) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.VIEW_DATA_PROFILE);
    String tableFqn =
        FullyQualifiedName.getTableFQN(
            fqn); // get table fqn for the resource context (vs column fqn)
    ResourceContext<?> resourceContext = getResourceContextByName(tableFqn);
    authorizer.authorize(securityContext, operationContext, resourceContext);
    return repository.getColumnProfiles(fqn, startTs, endTs, authorizer, securityContext);
  }

  @GET
  @Path("/{fqn}/systemProfile")
  @Operation(
      operationId = "list system Profiles",
      summary = "List of system profiles",
      description =
          "Get a list of all the system profiles for the given table fqn, filtered by `extension`, `startTs` and `endTs` of the profile. "
              + "Use cursor-based pagination to limit the number of "
              + "entries in the list using `limit` and `before` or `after` query params.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of system profiles",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SystemProfileList.class)))
      })
  public ResultList<SystemProfile> listSystemProfiles(
      @Context SecurityContext securityContext,
      @Parameter(description = "FQN of the table", schema = @Schema(type = "String"))
          @PathParam("fqn")
          String fqn,
      @Parameter(
              description = "Filter system profiles after the given start timestamp",
              schema = @Schema(type = "number"))
          @NotNull
          @QueryParam("startTs")
          Long startTs,
      @Parameter(
              description = "Filter system profiles before the given end timestamp",
              schema = @Schema(type = "number"))
          @NotNull
          @QueryParam("endTs")
          Long endTs) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.VIEW_DATA_PROFILE);
    authorizer.authorize(securityContext, operationContext, getResourceContextByName(fqn));
    return repository.getSystemProfiles(fqn, startTs, endTs);
  }

  @PUT
  @Path("/{id}/systemProfile/{scanId}/{batch}")
  @Operation(
      operationId = "stageSystemProfiles",
      summary = "Stage one zero-based batch of system profiles",
      description = "Returns the batch number. Retrying replaces this batch until publication.")
  public int stageSystemProfiles(
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @PathParam("scanId") UUID scanId,
      @PathParam("batch") @Min(0) int batch,
      @NotNull @Size(min = 1, max = 500) @Valid List<SystemProfile> profiles) {
    authorizeProfileWrite(securityContext, id);
    repository.stageSystemProfiles(id, scanId, batch, profiles);
    return batch;
  }

  @PUT
  @Path("/{id}/systemProfile/{scanId}/complete")
  @Operation(
      operationId = "publishSystemProfiles",
      summary = "Atomically publish all batches of a completed system profile scan",
      description =
          "Returns the batch count. Incomplete scans leave the previous history visible. "
              + "Retry with the same scan ID and count, or replay the full scan with a new ID.")
  public int publishSystemProfiles(
      @Context SecurityContext securityContext,
      @PathParam("id") UUID id,
      @PathParam("scanId") UUID scanId,
      @QueryParam("batchCount") @Min(1) int batchCount) {
    authorizeProfileWrite(securityContext, id);
    repository.publishSystemProfiles(id, scanId, batchCount);
    return batchCount;
  }

  private void authorizeProfileWrite(SecurityContext securityContext, UUID id) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_DATA_PROFILE);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
  }

  @PUT
  @Path("/{id}/tableProfile")
  @LatencyPhase("tableProfilePut")
  @Operation(
      operationId = "addDataProfiler",
      summary = "Add table profile data",
      description = "Add table profile data to the table.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully updated the Table ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class)))
      })
  public Table addDataProfiler(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Valid CreateTableProfile createTableProfile) {
    authorizeProfileWrite(securityContext, id);
    Table table = repository.addTableProfileData(id, createTableProfile);
    return addHref(uriInfo, table);
  }

  @DELETE
  @Path("/{fqn}/{entityType}/{timestamp}/profile")
  @Operation(
      operationId = "deleteDataProfiler",
      summary = "Delete table profile data",
      description = "Delete table profile data to the table.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully deleted the Table Profile",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TableProfile.class)))
      })
  public Response deleteDataProfiler(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "FQN of the table or column", schema = @Schema(type = "String"))
          @PathParam("fqn")
          String fqn,
      @Parameter(
              description = "type of the entity table or column",
              schema = @Schema(type = "String"))
          @PathParam("entityType")
          String entityType,
      @Parameter(description = "Timestamp of the table profile", schema = @Schema(type = "long"))
          @PathParam("timestamp")
          Long timestamp) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_DATA_PROFILE);
    authorizer.authorize(securityContext, operationContext, getResourceContextByName(fqn));
    repository.deleteTableProfile(fqn, entityType, timestamp);
    return Response.ok().build();
  }

  @PUT
  @Path("/{id}/dataModel")
  @Operation(
      operationId = "addDataModel",
      summary = "Add data modeling information to a table",
      description =
          "Add data modeling (such as DBT model) information on how the table was created to the table.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "OK",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class)))
      })
  public Table addDataModel(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "string"))
          @PathParam("id")
          UUID id,
      @Valid DataModel dataModel) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_ALL);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    Table table =
        repository.addDataModel(id, dataModel, securityContext.getUserPrincipal().getName());
    return addHref(uriInfo, table);
  }

  @PUT
  @Path("/{id}/customMetric")
  @Operation(
      operationId = "addCustomMetric",
      summary = "Add custom metrics",
      description = "Add custom metrics. For columns, add columnName.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "OK",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class)))
      })
  public Table addCustomMetric(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Valid CreateCustomMetric createCustomMetric) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_DATA_PROFILE);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    CustomMetric customMetric =
        mapper.createCustomMetricToEntity(
            createCustomMetric, securityContext.getUserPrincipal().getName());
    Table table = repository.addCustomMetric(id, customMetric);
    return addHref(uriInfo, table);
  }

  @PUT
  @Path("/{id}/vote")
  @Operation(
      operationId = "updateVoteForEntity",
      summary = "Update Vote for a Entity",
      description = "Update vote for a Entity",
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
  @Path("/{id}/customMetric/{customMetricName}")
  @Operation(
      operationId = "deleteCustomMetric",
      summary = "Delete custom metric from a table",
      description = "Delete a custom metric from a table.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "OK",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class)))
      })
  public Table deleteTableCustomMetric(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Parameter(description = "column Test Type", schema = @Schema(type = "string"))
          @PathParam("customMetricName")
          String customMetricName) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_TESTS);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    Table table = repository.deleteCustomMetric(id, null, customMetricName);
    return addHref(uriInfo, table);
  }

  @DELETE
  @Path("/{id}/customMetric/{columnName}/{customMetricName}")
  @Operation(
      operationId = "deleteCustomMetric",
      summary = "Delete custom metric from a column",
      description = "Delete a custom metric from a column.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "OK",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Table.class)))
      })
  public Table deleteColumnCustomMetric(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Parameter(description = "column of the table", schema = @Schema(type = "string"))
          @PathParam("columnName")
          String columnName,
      @Parameter(description = "column Test Type", schema = @Schema(type = "string"))
          @PathParam("customMetricName")
          String customMetricName) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_TESTS);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    Table table = repository.deleteCustomMetric(id, columnName, customMetricName);
    return addHref(uriInfo, table);
  }

  @DELETE
  @Path("/{id}/followers/{userId}")
  @Operation(
      operationId = "deleteFollower",
      summary = "Remove a follower",
      description = "Remove the user identified `userId` as a follower of the entity.",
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
      @Parameter(description = "Id of the Entity", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Parameter(
              description = "Id of the user being removed as follower",
              schema = @Schema(type = "string"))
          @PathParam("userId")
          String userId) {
    return deleteFollowerInternal(securityContext, id, UUID.fromString(userId));
  }

  @GET
  @Path("/{id}/columns")
  @Operation(
      operationId = "getTableColumns",
      summary = "Get table columns with pagination",
      description =
          "Get a paginated list of table columns. This endpoint provides server-side pagination to handle tables with large numbers of columns efficiently.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of table columns",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TableColumnList.class)))
      })
  public TableColumnList getTableColumns(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Parameter(description = "Limit the number of columns returned (1 to 1000, default = 50)")
          @DefaultValue("50")
          @Min(value = 1, message = "must be greater than or equal to 1")
          @Max(value = 1000, message = "must be less than or equal to 1000")
          @QueryParam("limit")
          int limitParam,
      @Parameter(description = "Offset for pagination (default = 0)")
          @DefaultValue("0")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @QueryParam("offset")
          int offsetParam,
      @Parameter(
              description = "Fields requested in the returned columns",
              schema = @Schema(type = "string", example = "tags,customMetrics"))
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
                  "Sort columns by field. Supported values: 'name' (default), 'displayName'"
                      + " (falling back to name), 'ordinalPosition',"
                      + " 'dataType', and the latest profile's 'nullProportion',"
                      + " 'uniqueProportion', 'distinctProportion' or 'valuesCount'",
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {
                        "name",
                        "displayName",
                        "ordinalPosition",
                        "dataType",
                        "nullProportion",
                        "uniqueProportion",
                        "distinctProportion",
                        "valuesCount"
                      }))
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
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.VIEW_BASIC);
    ResourceContext<Table> resourceContext = getResourceContextById(id, include);
    authorizer.authorize(securityContext, operationContext, resourceContext);

    ResultList<org.openmetadata.schema.type.Column> result =
        repository.getTableColumns(
            id,
            limitParam,
            offsetParam,
            readableColumnFields(securityContext, resourceContext, fieldsParam),
            include,
            readableColumnSortBy(securityContext, resourceContext, sortBy),
            sortOrder,
            resourceContext.getOwners(),
            authorizer,
            securityContext);
    TableColumnList tableColumnList = new TableColumnList();
    tableColumnList.setData(result.getData());
    tableColumnList.setPaging(result.getPaging());
    return tableColumnList;
  }

  @GET
  @Path("/name/{fqn}/columns")
  @Operation(
      operationId = "getTableColumnsByFQN",
      summary = "Get table columns with pagination by FQN",
      description =
          "Get a paginated list of table columns by fully qualified name. This endpoint provides server-side pagination to handle tables with large numbers of columns efficiently.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of table columns",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TableColumnList.class)))
      })
  public TableColumnList getTableColumnsByFQN(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fully qualified name of the table",
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn,
      @Parameter(description = "Limit the number of columns returned (1 to 1000, default = 50)")
          @DefaultValue("50")
          @Min(value = 1, message = "must be greater than or equal to 1")
          @Max(value = 1000, message = "must be less than or equal to 1000")
          @QueryParam("limit")
          int limitParam,
      @Parameter(description = "Offset for pagination (default = 0)")
          @DefaultValue("0")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @QueryParam("offset")
          int offsetParam,
      @Parameter(
              description = "Fields requested in the returned columns",
              schema = @Schema(type = "string", example = "tags,customMetrics"))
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
                  "Sort columns by field. Supported values: 'name' (default), 'displayName'"
                      + " (falling back to name), 'ordinalPosition',"
                      + " 'dataType', and the latest profile's 'nullProportion',"
                      + " 'uniqueProportion', 'distinctProportion' or 'valuesCount'",
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {
                        "name",
                        "displayName",
                        "ordinalPosition",
                        "dataType",
                        "nullProportion",
                        "uniqueProportion",
                        "distinctProportion",
                        "valuesCount"
                      }))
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
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.VIEW_BASIC);
    // JAX-RS automatically URL-decodes path parameters, so fqn is already decoded
    ResourceContext<Table> resourceContext = getResourceContextByName(fqn, include);
    authorizer.authorize(securityContext, operationContext, resourceContext);

    ResultList<org.openmetadata.schema.type.Column> result =
        repository.getTableColumnsByFQN(
            fqn,
            limitParam,
            offsetParam,
            readableColumnFields(securityContext, resourceContext, fieldsParam),
            include,
            readableColumnSortBy(securityContext, resourceContext, sortBy),
            sortOrder,
            resourceContext.getOwners(),
            authorizer,
            securityContext);
    TableColumnList tableColumnList = new TableColumnList();
    tableColumnList.setData(result.getData());
    tableColumnList.setPaging(result.getPaging());
    return tableColumnList;
  }

  @GET
  @Path("/entityRelationship")
  @Operation(
      operationId = "searchEntityRelationship",
      summary = "Search Entity Relationship",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "search response",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchEntityRelationshipResult.class)))
      })
  public SearchEntityRelationshipResult searchEntityRelationship(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "fqn") @QueryParam("fqn") String fqn,
      @Parameter(description = "upstreamDepth") @QueryParam("upstreamDepth") int upstreamDepth,
      @Parameter(description = "downstreamDepth") @QueryParam("downstreamDepth")
          int downstreamDepth,
      @Parameter(
              description =
                  "Elasticsearch query that will be combined with the query_string query generator from the `query` argument")
          @QueryParam("query_filter")
          String queryFilter,
      @Parameter(description = "Filter documents by deleted param. By default deleted is false")
          @QueryParam("includeDeleted")
          @DefaultValue("false")
          boolean deleted,
      @Parameter(description = "Source Fields to Include", schema = @Schema(type = "string"))
          @QueryParam("fields")
          @DefaultValue("*")
          String includeSourceFields,
      @Parameter(description = "From field to paginate the results, defaults to 0")
          @DefaultValue("0")
          @QueryParam("from")
          int from,
      @Parameter(description = "Size field to limit the no.of results returned, defaults to 1000")
          @DefaultValue("1000")
          @QueryParam("size")
          int size)
      throws IOException {
    if (fqn == null || fqn.trim().isEmpty()) {
      throw new IllegalArgumentException("FQN parameter is required and cannot be empty");
    }
    authorizeEntityRelationshipRoot(securityContext, fqn, deleted);

    return visibleToCaller(
        securityContext,
        fqn,
        Entity.getSearchRepository()
            .searchEntityRelationship(
                new SearchEntityRelationshipRequest()
                    .withFqn(fqn)
                    .withUpstreamDepth(upstreamDepth)
                    .withDownstreamDepth(downstreamDepth)
                    .withQueryFilter(queryFilter)
                    .withIncludeDeleted(deleted)
                    .withLayerFrom(from)
                    .withLayerSize(size)
                    .withIncludeSourceFields(
                        getRequiredEntityRelationshipFields(includeSourceFields))));
  }

  @GET
  @Path("/entityRelationship/{direction}")
  @Operation(
      operationId = "searchEntityRelationshipWithDirection",
      summary = "Search entity relationship with Direction",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "search response",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchEntityRelationshipResult.class)))
      })
  public SearchEntityRelationshipResult searchEntityRelationshipWithDirection(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "fqn") @QueryParam("fqn") String fqn,
      @Parameter(description = "Direction", required = true, schema = @Schema(type = "string"))
          @PathParam("direction")
          EntityRelationshipDirection direction,
      @Parameter(description = "upstreamDepth") @QueryParam("upstreamDepth") @DefaultValue("3")
          int upstreamDepth,
      @Parameter(description = "downstreamDepth") @QueryParam("downstreamDepth") @DefaultValue("3")
          int downstreamDepth,
      @Parameter(
              description =
                  "Elasticsearch query that will be combined with the query_string query generator from the `query` argument")
          @QueryParam("query_filter")
          String queryFilter,
      @Parameter(description = "Filter documents by deleted param. By default deleted is false")
          @QueryParam("includeDeleted")
          @DefaultValue("false")
          boolean deleted,
      @Parameter(description = "Source Fields to Include", schema = @Schema(type = "string"))
          @QueryParam("fields")
          @DefaultValue("*")
          String includeSourceFields,
      @Parameter(description = "From field to paginate the results, defaults to 0")
          @DefaultValue("0")
          @QueryParam("from")
          int from,
      @Parameter(description = "Size field to limit the no.of results returned, defaults to 1000")
          @DefaultValue("1000")
          @QueryParam("size")
          int size)
      throws IOException {
    // Validate required FQN parameter
    if (fqn == null || fqn.trim().isEmpty()) {
      throw new IllegalArgumentException("FQN parameter is required and cannot be empty");
    }
    authorizeEntityRelationshipRoot(securityContext, fqn, deleted);

    return visibleToCaller(
        securityContext,
        fqn,
        Entity.getSearchRepository()
            .searchEntityRelationshipWithDirection(
                new SearchEntityRelationshipRequest()
                    .withFqn(fqn)
                    .withUpstreamDepth(upstreamDepth)
                    .withDownstreamDepth(downstreamDepth)
                    .withQueryFilter(queryFilter)
                    .withIncludeDeleted(deleted)
                    .withDirection(direction)
                    .withLayerFrom(from)
                    .withLayerSize(size)
                    .withIncludeSourceFields(
                        getRequiredEntityRelationshipFields(includeSourceFields))));
  }

  private SearchEntityRelationshipResult visibleToCaller(
      SecurityContext securityContext, String fqn, SearchEntityRelationshipResult graph) {
    return new EntityRelationshipPermissionFilter(authorizer)
        .filter(securityContext, getSubjectContext(securityContext), graph, Set.of(fqn));
  }

  private void authorizeEntityRelationshipRoot(
      SecurityContext securityContext, String fqn, boolean includeDeleted) {
    Include include = includeDeleted ? Include.ALL : Include.NON_DELETED;
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, MetadataOperation.VIEW_BASIC),
        getResourceContextByName(fqn, include));
  }

  @GET
  @Path("/{id}/columns/search")
  @Operation(
      operationId = "searchTableColumnsById",
      summary = "Search table columns with pagination by ID",
      description =
          "Search table columns by name, description, or data type with server-side pagination. This endpoint provides efficient search functionality for tables with large numbers of columns.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of matching table columns",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TableColumnList.class)))
      })
  public TableColumnList searchTableColumnsById(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the table", schema = @Schema(type = "string"))
          @PathParam("id")
          UUID id,
      @Parameter(description = "Search query for column names, descriptions, or data types")
          @QueryParam("q")
          String query,
      @Parameter(description = "Limit the number of columns returned (1 to 1000, default = 50)")
          @DefaultValue("50")
          @Min(value = 1, message = "must be greater than or equal to 1")
          @Max(value = 1000, message = "must be less than or equal to 1000")
          @QueryParam("limit")
          int limitParam,
      @Parameter(description = "Offset for pagination (default = 0)")
          @DefaultValue("0")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @QueryParam("offset")
          int offsetParam,
      @Parameter(
              description = "Fields requested in the returned columns",
              schema = @Schema(type = "string", example = "tags,customMetrics"))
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
                  "Sort columns by field. Supported values: 'name' (default), 'displayName'"
                      + " (falling back to name), 'ordinalPosition',"
                      + " 'dataType', and the latest profile's 'nullProportion',"
                      + " 'uniqueProportion', 'distinctProportion' or 'valuesCount'",
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {
                        "name",
                        "displayName",
                        "ordinalPosition",
                        "dataType",
                        "nullProportion",
                        "uniqueProportion",
                        "distinctProportion",
                        "valuesCount"
                      }))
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
          String sortOrder,
      @Parameter(
              description =
                  "Filter by classification tags at column level (comma-separated tag FQNs)",
              example = "PII.Sensitive,PersonalData.Email")
          @QueryParam("tags")
          String tags,
      @Parameter(
              description =
                  "Filter by glossary terms at column level (comma-separated glossary term FQNs)",
              example = "Business.CustomerData,Business.Revenue")
          @QueryParam("glossaryTerms")
          String glossaryTerms,
      @Parameter(
              description =
                  "Filter by whether the column has a description: true returns described"
                      + " columns, false returns columns whose description is null or blank, and"
                      + " leaving it out does not filter. Combines with the other filters with AND;"
                      + " a nested match is returned under its ancestors.",
              schema = @Schema(type = "boolean"))
          @QueryParam("hasDescription")
          Boolean hasDescription) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.VIEW_BASIC);
    ResourceContext<Table> resourceContext = getResourceContextById(id);
    authorizer.authorize(securityContext, operationContext, resourceContext);
    ResultList<Column> result =
        repository.searchTableColumnsById(
            id,
            query,
            limitParam,
            offsetParam,
            readableColumnSearchFields(securityContext, resourceContext, fieldsParam),
            include,
            readableColumnSortBy(securityContext, resourceContext, sortBy),
            sortOrder,
            parseColumnFilters(tags, glossaryTerms, hasDescription),
            authorizer,
            securityContext);
    TableColumnList tableColumnList = new TableColumnList();
    tableColumnList.setData(result.getData());
    tableColumnList.setPaging(result.getPaging());
    return tableColumnList;
  }

  @GET
  @Path("/name/{fqn}/columns/search")
  @Operation(
      operationId = "searchTableColumnsByFQN",
      summary = "Search table columns with pagination by FQN",
      description =
          "Search table columns by name, description, or data type with server-side pagination. This endpoint provides efficient search functionality for tables with large numbers of columns.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of matching table columns",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = TableColumnList.class)))
      })
  public TableColumnList searchTableColumnsByFQN(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fully qualified name of the table",
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn,
      @Parameter(description = "Search query for column names, descriptions, or data types")
          @QueryParam("q")
          String query,
      @Parameter(description = "Limit the number of columns returned (1 to 1000, default = 50)")
          @DefaultValue("50")
          @Min(value = 1, message = "must be greater than or equal to 1")
          @Max(value = 1000, message = "must be less than or equal to 1000")
          @QueryParam("limit")
          int limitParam,
      @Parameter(description = "Offset for pagination (default = 0)")
          @DefaultValue("0")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @QueryParam("offset")
          int offsetParam,
      @Parameter(
              description = "Fields requested in the returned columns",
              schema = @Schema(type = "string", example = "tags,customMetrics"))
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
                  "Sort columns by field. Supported values: 'name' (default), 'displayName'"
                      + " (falling back to name), 'ordinalPosition',"
                      + " 'dataType', and the latest profile's 'nullProportion',"
                      + " 'uniqueProportion', 'distinctProportion' or 'valuesCount'",
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {
                        "name",
                        "displayName",
                        "ordinalPosition",
                        "dataType",
                        "nullProportion",
                        "uniqueProportion",
                        "distinctProportion",
                        "valuesCount"
                      }))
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
          String sortOrder,
      @Parameter(
              description =
                  "Filter by classification tags at column level (comma-separated tag FQNs)",
              example = "PII.Sensitive,PersonalData.Email")
          @QueryParam("tags")
          String tags,
      @Parameter(
              description =
                  "Filter by glossary terms at column level (comma-separated glossary term FQNs)",
              example = "Business.CustomerData,Business.Revenue")
          @QueryParam("glossaryTerms")
          String glossaryTerms,
      @Parameter(
              description =
                  "Filter by whether the column has a description: true returns described"
                      + " columns, false returns columns whose description is null or blank, and"
                      + " leaving it out does not filter. Combines with the other filters with AND;"
                      + " a nested match is returned under its ancestors.",
              schema = @Schema(type = "boolean"))
          @QueryParam("hasDescription")
          Boolean hasDescription) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.VIEW_BASIC);
    ResourceContext<Table> resourceContext = getResourceContextByName(fqn);
    authorizer.authorize(securityContext, operationContext, resourceContext);
    ResultList<org.openmetadata.schema.type.Column> result =
        repository.searchTableColumnsByFQN(
            fqn,
            query,
            limitParam,
            offsetParam,
            readableColumnSearchFields(securityContext, resourceContext, fieldsParam),
            include,
            readableColumnSortBy(securityContext, resourceContext, sortBy),
            sortOrder,
            parseColumnFilters(tags, glossaryTerms, hasDescription),
            authorizer,
            securityContext);
    TableColumnList tableColumnList = new TableColumnList();
    tableColumnList.setData(result.getData());
    tableColumnList.setPaging(result.getPaging());
    return tableColumnList;
  }

  private String readableColumnFields(
      SecurityContext securityContext, ResourceContext<Table> table, String fieldsParam) {
    return ColumnFieldAccess.readableFields(
        viewPermissionFilter, securityContext, table, fieldsParam);
  }

  private String readableColumnSortBy(
      SecurityContext securityContext, ResourceContext<Table> table, String sortBy) {
    return ColumnFieldAccess.readableSortBy(viewPermissionFilter, securityContext, table, sortBy);
  }

  private String readableColumnSearchFields(
      SecurityContext securityContext, ResourceContext<Table> table, String fieldsParam) {
    return ColumnFieldAccess.readableSearchFields(
        viewPermissionFilter, securityContext, table, fieldsParam);
  }

  private ColumnFilter parseColumnFilters(
      String tags, String glossaryTerms, Boolean hasDescription) {
    return new ColumnFilter(parseFqnCsv(tags), parseFqnCsv(glossaryTerms), hasDescription);
  }

  private Set<String> parseFqnCsv(String csv) {
    if (csv == null || csv.isBlank()) {
      return Set.of();
    }
    Set<String> fqns = new HashSet<>();
    for (String fqn : csv.split(",")) {
      String trimmed = fqn.trim();
      if (!trimmed.isEmpty()) {
        fqns.add(trimmed);
      }
    }
    return fqns;
  }
}
