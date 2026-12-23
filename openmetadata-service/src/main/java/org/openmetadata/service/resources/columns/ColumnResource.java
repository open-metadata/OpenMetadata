/*
 *  Copyright 2024 Collate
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

package org.openmetadata.service.resources.columns;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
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
import org.openmetadata.schema.FieldInterface;
import org.openmetadata.schema.api.data.UpdateColumn;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.service.jdbi3.ColumnRepository;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.util.RestUtil;

@Path("/v1/columns")
@Tag(
    name = "Columns",
    description =
        "Columns represent individual data fields within tables and dashboard data models. "
            + "This API provides operations to update column metadata such as tags, glossary terms, "
            + "descriptions, and other properties using the column's fully qualified name.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "columns")
public class ColumnResource {

  private final ColumnRepository repository;

  public ColumnResource(Authorizer authorizer) {
    this.repository = new ColumnRepository(authorizer);
  }

  @GET
  @Path("/name/{fqn}")
  @Operation(
      operationId = "getColumnByFQN",
      summary = "Get a column by fully qualified name",
      description =
          "Retrieve a single column by its fully qualified name. The parent entity type must be specified. "
              + "Supports field projection via the 'fields' parameter (e.g. tags, customMetrics, extension, profile).",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The column",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Column.class))),
        @ApiResponse(responseCode = "400", description = "Bad request"),
        @ApiResponse(responseCode = "404", description = "Column not found")
      })
  public Response getColumnByFQN(
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fully qualified name of the column",
              schema = @Schema(type = "string"),
              example = "sample_data.ecommerce_db.shopify.dim_address.address_id")
          @PathParam("fqn")
          String fqn,
      @Parameter(
              description = "Entity type of the parent entity",
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {
                        "table",
                        "dashboardDataModel",
                        "topic",
                        "container",
                        "mlmodel",
                        "pipeline",
                        "searchIndex",
                        "apiEndpoint",
                        "worksheet"
                      }),
              example = "table",
              required = true)
          @QueryParam("entityType")
          @NotNull
          String entityType,
      @Parameter(
              description =
                  "Fields to include in the response (comma-separated). Supported: tags, customMetrics, extension, profile",
              schema = @Schema(type = "string", example = "tags,customMetrics,extension,profile"))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include) {
    FieldInterface child =
        repository.getChildByFQN(securityContext, fqn, entityType, fieldsParam, include);
    return Response.ok(child).build();
  }

  @PUT
  @Path("/name/{fqn}")
  @Operation(
      operationId = "updateColumnByFQN",
      summary = "Update a column by fully qualified name",
      description =
          "Update column metadata such as display name, description, tags, glossary terms, "
              + "and other properties. This API works for the inline children of every supported entity "
              + "type: table and dashboardDataModel columns, topic and apiEndpoint schema fields, "
              + "container data-model columns, mlmodel features, pipeline tasks, searchIndex fields and "
              + "worksheet columns. "
              + "The column is identified by its fully qualified name and the parent entity type is specified. "
              + "\n\nPer-type support:"
              + "\n• description, displayName and tags apply to every type, except displayName on mlmodel"
              + " features, which have no such property (400)"
              + "\n• constraint and removeConstraint apply to table columns, are ignored for"
              + " dashboardDataModel, and are rejected for every other type (400)"
              + "\n• extension applies to table and dashboardDataModel columns only (400 elsewhere)"
              + "\n\nTag Management Examples:"
              + "\n• Add tags: {\"tags\": [{\"tagFQN\": \"PersonalData.PII\", \"source\": \"Classification\"}]}"
              + "\n• Remove specific tag: {\"tags\": []} (specify only tags you want to keep)"
              + "\n• Remove all tags: {\"tags\": []}"
              + "\n• Mix classifications and glossary terms: {\"tags\": [{\"tagFQN\": \"PII.Sensitive\", \"source\": \"Classification\"}, {\"tagFQN\": \"Glossary.CustomerData\", \"source\": \"Glossary\"}]}"
              + "\n• Don't change tags: omit the 'tags' field entirely"
              + "\n\nValidation Rules:"
              + "\n• Invalid or non-existent tags/glossary terms will result in a 404 error"
              + "\n• All tags and glossary terms must exist and be valid before the request succeeds",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The updated column",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Column.class))),
        @ApiResponse(
            responseCode = "202",
            description =
                "An approval workflow holds the update: nothing is published, and the "
                    + "X-OpenMetadata-Pending-Change header names the change request",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Column.class))),
        @ApiResponse(responseCode = "400", description = "Bad request"),
        @ApiResponse(responseCode = "404", description = "Column not found")
      })
  public Response updateColumnByFQN(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fully qualified name of the column",
              schema = @Schema(type = "string"),
              example = "sample_data.ecommerce_db.shopify.dim_address.address_id")
          @PathParam("fqn")
          String fqn,
      @Parameter(
              description = "Entity type of the parent entity",
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {
                        "table",
                        "dashboardDataModel",
                        "topic",
                        "container",
                        "mlmodel",
                        "pipeline",
                        "searchIndex",
                        "apiEndpoint",
                        "worksheet"
                      }),
              example = "table",
              required = true)
          @QueryParam("entityType")
          @NotNull
          String entityType,
      @Parameter(
              description =
                  "Provenance of this change (Manual, Propagated, Automated, Derived, Ingested, Suggested)",
              schema = @Schema(type = "string"))
          @QueryParam("changeSource")
          String changeSourceParam,
      @RequestBody(
              description = "Column update payload",
              content =
                  @Content(
                      mediaType = "application/json",
                      schema = @Schema(implementation = UpdateColumn.class)))
          @Valid
          UpdateColumn updateColumn) {

    ChangeSource changeSource =
        changeSourceParam == null ? null : ChangeSource.fromValue(changeSourceParam);
    ColumnRepository.ChildUpdate update =
        repository.submitChildUpdateByFQN(
            uriInfo, securityContext, fqn, entityType, updateColumn, changeSource);

    // A held update answers like a held entity PATCH: 202 and the change request that holds it.
    return update.pendingChangeRequestId() == null
        ? Response.ok(update.child()).build()
        : Response.accepted(update.child())
            .header(RestUtil.PENDING_CHANGE_HEADER, update.pendingChangeRequestId().toString())
            .build();
  }
}
