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

package org.openmetadata.service.resources.glossary;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import io.swagger.v3.oas.annotations.ExternalDocumentation;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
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
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.api.VoteRequest;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.GlossaryTermPropertyImpact;
import org.openmetadata.schema.api.data.OntologyImportResult;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.api.rdf.SparqlQuery;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfigHolder;
import org.openmetadata.service.glossary.GlossaryTermPropertyPermissions;
import org.openmetadata.service.jdbi3.GlossaryRepository;
import org.openmetadata.service.jdbi3.GlossaryRepository.GlossaryCsv;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.rdf.GlossaryOntologyExporter;
import org.openmetadata.service.rdf.GlossaryRdfImporter;
import org.openmetadata.service.rdf.OntologySparqlQueryService;
import org.openmetadata.service.rdf.RdfSerializationFormat;
import org.openmetadata.service.rdf.SparqlQueryExecutionGuard;
import org.openmetadata.service.rdf.federation.SparqlFederationGuard;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.policyevaluator.CreateResourceContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.util.CSVExportResponse;

@Path("/v1/glossaries")
@Tag(
    name = "Glossaries",
    description = "A `Glossary` is collection of hierarchical `GlossaryTerms`.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(
    name = "glossaries",
    order = 6) // Initialize before GlossaryTerm and after Classification and Tags
public class GlossaryResource extends EntityResource<Glossary, GlossaryRepository> {
  public static final String COLLECTION_PATH = "/v1/glossaries/";
  private static final String SPARQL_JSON = "application/sparql-results+json";
  private static final String SPARQL_XML = "application/sparql-results+xml";
  private static final String SPARQL_CSV = "text/csv";
  private static final String SPARQL_TSV = "text/tab-separated-values";
  private static final SparqlQueryExecutionGuard SPARQL_EXECUTION_GUARD =
      SparqlQueryExecutionGuard.shared();
  static final String FIELDS =
      "owners,tags,reviewers,usageCount,termCount,domains,extension,propertyDefinitions";
  private final GlossaryMapper mapper = new GlossaryMapper();

  public GlossaryResource(Authorizer authorizer, Limits limits) {
    super(Entity.GLOSSARY, authorizer, limits);
  }

  @Override
  protected List<MetadataOperation> getEntitySpecificOperations() {
    addViewOperation(
        "reviewers,usageCount,termCount,propertyDefinitions", MetadataOperation.VIEW_BASIC);
    return List.of(
        MetadataOperation.CREATE_PROPERTY,
        MetadataOperation.EDIT_PROPERTY,
        MetadataOperation.DELETE_PROPERTY);
  }

  @Override
  protected OperationContext patchOperationContext(
      JsonPatch patch, ResourceContextInterface resourceContext) {
    return GlossaryPropertyPatchOperations.contextFor(
        entityType,
        patch,
        resourceContext,
        Glossary.class,
        id ->
            repository.get(
                null, id, repository.getFields("propertyDefinitions"), Include.NON_DELETED, false),
        Glossary::getPropertyDefinitions);
  }

  /**
   * A definition needs CreateProperty on the glossary that declares it. A PUT of an existing
   * glossary needs EditAll, and also the operations of its diff, so an explicit deny of one of them
   * still refuses it.
   */
  @Override
  protected void authorizeCreateOrUpdate(
      SecurityContext securityContext, Glossary entity, Glossary stored) {
    if (stored == null && !nullOrEmpty(entity.getPropertyDefinitions())) {
      authorizer.authorize(
          securityContext,
          new OperationContext(entityType, MetadataOperation.CREATE_PROPERTY),
          new CreateResourceContext<>(entityType, entity));
    } else if (stored != null && entity.getPropertyDefinitions() != null) {
      authorizeDefinitionsOfPut(securityContext, entity, stored.getId());
    }
  }

  private void authorizeDefinitionsOfPut(
      SecurityContext securityContext, Glossary sent, UUID storedId) {
    boolean bot = DefaultAuthorizer.getSubjectContext(securityContext).isBot();
    Glossary current =
        repository.get(
            null, storedId, repository.getFields("propertyDefinitions"), Include.ALL, false);
    Set<MetadataOperation> operations =
        GlossaryTermPropertyPermissions.definitionOperations(
            current.getPropertyDefinitions(),
            GlossaryTermPropertyPermissions.afterPut(
                current.getPropertyDefinitions(), sent.getPropertyDefinitions(), bot));
    if (!operations.isEmpty()) {
      authorizer.authorize(
          securityContext,
          new OperationContext(entityType, operations.toArray(new MetadataOperation[0])),
          getResourceContextById(storedId));
    }
  }

  @GET
  @Path("/{id}/propertyDefinitions/{name}/impact")
  @Operation(
      operationId = "getGlossaryPropertyImpact",
      summary = "Preview the effect of changing a glossary property",
      description =
          "Counts the terms in the glossary that store a value for one of its properties and the "
              + "live terms that store none, with a sample of up to 20 of each. Deleting the "
              + "property removes those values, and making it required blocks writes of the terms "
              + "that lack one. A name the glossary does not declare yet is previewed the same way.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The terms that hold a value and the terms that lack one",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = GlossaryTermPropertyImpact.class))),
        @ApiResponse(responseCode = "404", description = "The glossary is not found")
      })
  public GlossaryTermPropertyImpact getPropertyImpact(
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the glossary", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(description = "Name of the property", schema = @Schema(type = "string"))
          @PathParam("name")
          String name) {
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, MetadataOperation.VIEW_BASIC),
        getResourceContextById(id));
    return repository.getPropertyImpact(id, name);
  }

  public static class GlossaryList extends ResultList<Glossary> {
    /* Required for serde */
  }

  @GET
  @Valid
  @Operation(
      operationId = "listGlossaries",
      summary = "List glossaries",
      description =
          "Get a list of glossaries. Use `fields` parameter to get only necessary fields. "
              + " Use cursor-based pagination to limit the number "
              + "entries in the list using `limit` and `before` or `after` query params.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of glossaries",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = GlossaryList.class)))
      })
  public ResultList<Glossary> list(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(description = "Limit the number glossaries returned. (1 to 1000000, default = 10)")
          @DefaultValue("10")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(value = 1000000, message = "must be less than or equal to 1000000")
          @QueryParam("limit")
          int limitParam,
      @Parameter(
              description = "Returns list of glossaries before this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("before")
          String before,
      @Parameter(
              description = "Returns list of glossaries after this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("after")
          String after,
      @Parameter(description = "Filter by domain FQN", schema = @Schema(type = "string"))
          @QueryParam("domain")
          String domain,
      @Parameter(
              description = "Include all, deleted, or non-deleted entities.",
              schema = @Schema(implementation = Include.class))
          @QueryParam("include")
          @DefaultValue("non-deleted")
          Include include) {
    ListFilter filter = new ListFilter(include);
    if (!nullOrEmpty(domain)) {
      EntityReference domainReference =
          Entity.getEntityReferenceByName(Entity.DOMAIN, domain, Include.NON_DELETED);
      filter.addQueryParam("domainId", String.format("'%s'", domainReference.getId()));
    }
    return super.listInternal(
        uriInfo, securityContext, fieldsParam, filter, limitParam, before, after);
  }

  @GET
  @Path("/{id}")
  @Operation(
      operationId = "getGlossaryByID",
      summary = "Get a glossary by Id",
      description = "Get a glossary by `Id`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The glossary",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Glossary.class))),
        @ApiResponse(responseCode = "404", description = "Glossary for instance {id} is not found")
      })
  public Glossary get(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the glossary", schema = @Schema(type = "UUID"))
          @PathParam("id")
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
  @Path("/name/{name}")
  @Operation(
      operationId = "getGlossaryByFQN",
      summary = "Get a glossary by name",
      description = "Get a glossary by name.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The glossary",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Glossary.class))),
        @ApiResponse(
            responseCode = "404",
            description = "Glossary for instance {name} is not found")
      })
  public Glossary getByName(
      @Context UriInfo uriInfo,
      @Parameter(description = "Name of the glossary", schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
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
          Include include) {
    return getByNameInternal(uriInfo, securityContext, name, fieldsParam, include);
  }

  @GET
  @Path("/{id}/versions")
  @Operation(
      operationId = "listAllGlossaryVersion",
      summary = "List glossary versions",
      description = "Get a list of all the versions of a glossary identified by `id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of glossary versions",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntityHistory.class)))
      })
  public EntityHistory listVersions(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the glossary", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    return super.listVersionsInternal(securityContext, id);
  }

  @GET
  @Path("/{id}/versions/{version}")
  @Operation(
      operationId = "getSpecificGlossaryVersion",
      summary = "Get a version of the glossaries",
      description = "Get a version of the glossary by given `Id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "glossaries",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Glossary.class))),
        @ApiResponse(
            responseCode = "404",
            description = "Glossary for instance {id} and version {version} is not found")
      })
  public Glossary getVersion(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the glossary", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(
              description = "glossary version number in the form `major`.`minor`",
              schema = @Schema(type = "string", example = "0.1 or 1.1"))
          @PathParam("version")
          String version) {
    return super.getVersionInternal(securityContext, id, version);
  }

  @POST
  @Operation(
      operationId = "createGlossary",
      summary = "Create a glossary",
      description = "Create a new glossary.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The glossary",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Glossary.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response create(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateGlossary create) {
    Glossary glossary = mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    return create(uriInfo, securityContext, glossary);
  }

  @PATCH
  @Path("/{id}")
  @Operation(
      operationId = "patchGlossary",
      summary = "Update a glossary",
      description = "Update an existing glossary using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response patch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the glossary", schema = @Schema(type = "UUID"))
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
      operationId = "patchGlossary",
      summary = "Update a glossary using name.",
      description = "Update an existing glossary using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response patch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the glossary", schema = @Schema(type = "string"))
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
      operationId = "createOrUpdateGlossary",
      summary = "Create or update a glossary",
      description = "Create a new glossary, if it does not exist or update an existing glossary.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The glossary",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Glossary.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response createOrUpdate(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateGlossary create) {
    Glossary glossary = mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    return createOrUpdate(uriInfo, securityContext, glossary);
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
  @Path("/{id}")
  @Operation(
      operationId = "deleteGlossary",
      summary = "Delete a glossary by Id",
      description = "Delete a glossary by `Id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "glossary for instance {id} is not found")
      })
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Recursively delete this entity and it's children. (Default `false`)")
          @DefaultValue("false")
          @QueryParam("recursive")
          boolean recursive,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(description = "Id of the glossary", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    return delete(uriInfo, securityContext, id, recursive, hardDelete);
  }

  @DELETE
  @Path("/async/{id}")
  @Operation(
      operationId = "deleteGlossaryAsync",
      summary = "Asynchronously delete a glossary by Id",
      description = "Asynchronously delete a glossary by `Id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(responseCode = "404", description = "glossary for instance {id} is not found")
      })
  public Response deleteByIdAsync(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Recursively delete this entity and it's children. (Default `false`)")
          @DefaultValue("false")
          @QueryParam("recursive")
          boolean recursive,
      @Parameter(description = "Hard delete the entity. (Default = `false`)")
          @QueryParam("hardDelete")
          @DefaultValue("false")
          boolean hardDelete,
      @Parameter(description = "Id of the glossary", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    return deleteByIdAsync(uriInfo, securityContext, id, recursive, hardDelete);
  }

  @DELETE
  @Path("/name/{name}")
  @Operation(
      operationId = "deleteGlossaryByName",
      summary = "Delete a glossary by name",
      description = "Delete a glossary by `name`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(
            responseCode = "404",
            description = "glossary for instance {name} is not found")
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
          @DefaultValue("false")
          @QueryParam("recursive")
          boolean recursive,
      @Parameter(description = "Name of the glossary", schema = @Schema(type = "string"))
          @PathParam("name")
          String name) {
    return deleteByName(uriInfo, securityContext, name, recursive, hardDelete);
  }

  @PUT
  @Path("/restore")
  @Operation(
      operationId = "restore",
      summary = "Restore a soft deleted glossary",
      description = "Restore a soft deleted Glossary.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully restored the Glossary ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Glossary.class)))
      })
  public Response restoreGlossary(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid RestoreEntity restore) {
    return restoreEntity(uriInfo, securityContext, restore.getId());
  }

  @GET
  @Path("/documentation/csv")
  @Valid
  @Operation(operationId = "getCsvDocumentation", summary = "Get CSV documentation")
  public String getCsvDocumentation(@Context SecurityContext securityContext) {
    return JsonUtils.pojoToJson(GlossaryCsv.DOCUMENTATION);
  }

  @GET
  @Path("/name/{name}/exportAsync")
  @Produces(MediaType.TEXT_PLAIN)
  @Valid
  @Operation(
      operationId = "exportGlossary",
      summary = "Export glossary in CSV format",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Exported csv with glossary terms",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = CSVExportResponse.class)))
      })
  public Response exportCsvAsync(
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the glossary", schema = @Schema(type = "string"))
          @PathParam("name")
          String name) {
    return exportCsvInternalAsync(securityContext, name, false);
  }

  @GET
  @Path("/name/{name}/export")
  @Produces(MediaType.TEXT_PLAIN)
  @Valid
  @Operation(
      operationId = "exportGlossary",
      summary = "Export glossary in CSV format",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Exported csv with glossary terms",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = String.class)))
      })
  public String exportCsv(
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the glossary", schema = @Schema(type = "string"))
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
      operationId = "importGlossary",
      summary = "Import glossary terms from CSV to create, and update glossary terms",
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
      @Parameter(description = "Name of the glossary", schema = @Schema(type = "string"))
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
  @Produces(MediaType.APPLICATION_JSON)
  @Valid
  @Operation(
      operationId = "importGlossaryAsync",
      summary = "Import glossary in CSV format asynchronously",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Import initiated successfully",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = CsvImportResult.class)))
      })
  public Response importCsvAsync(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the glossary", schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
      @RequestBody(description = "CSV data to import", required = true) String csv,
      @Parameter(description = "Dry run the import", schema = @Schema(type = "boolean"))
          @QueryParam("dryRun")
          @DefaultValue("true")
          boolean dryRun) {
    return importCsvInternalAsync(uriInfo, securityContext, name, csv, dryRun, false);
  }

  @PUT
  @Path("/name/{name}/importRdf")
  @Consumes({
    MediaType.TEXT_PLAIN,
    "text/turtle",
    "application/rdf+xml",
    "application/n-triples",
    "application/ld+json"
  })
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(
      operationId = "importGlossaryRdf",
      summary = "Import an OWL/SKOS ontology (RDF) into glossaries",
      description =
          "Materialize an external OWL/SKOS ontology (Turtle, RDF/XML or N-Triples) as "
              + "glossary terms and typed relations through the glossary repository. SKOS concepts / "
              + "OWL classes become GlossaryTerms, skos:broader / rdfs:subClassOf become the parent "
              + "hierarchy, skos:*Match become concept mappings, owl:DatatypeProperty definitions "
              + "become glossary custom properties with admin permission, and owl:ObjectProperty edges become typed "
              + "relationships. JSON-LD may use inline contexts or bundled OpenMetadata contexts. "
              + "The RDF triplestore is optional; when enabled the created terms are mirrored "
              + "automatically.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Ontology import result",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = OntologyImportResult.class)))
      })
  public OntologyImportResult importRdf(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the target glossary", schema = @Schema(type = "string"))
          @PathParam("name")
          String name,
      @Parameter(description = "RDF syntax of the payload (turtle, rdfxml, ntriples, jsonld)")
          @QueryParam("format")
          @DefaultValue("turtle")
          String format,
      @Parameter(
              description = "Dry-run validates the ontology without persisting it. (default=true)",
              schema = @Schema(type = "boolean"))
          @DefaultValue("true")
          @QueryParam("dryRun")
          boolean dryRun,
      String rdf) {
    OperationContext operationContext =
        new OperationContext(Entity.GLOSSARY, MetadataOperation.EDIT_ALL);
    authorizer.authorize(securityContext, operationContext, getResourceContextByName(name));
    String updatedBy = securityContext.getUserPrincipal().getName();
    boolean allowGlobalSchemaChanges =
        DefaultAuthorizer.getSubjectContext(securityContext).isAdmin();
    return new GlossaryRdfImporter(uriInfo, updatedBy, allowGlobalSchemaChanges)
        .importRdf(rdf, format, name, dryRun);
  }

  @GET
  @Path("/{id}/exportOntology")
  @Produces({"text/turtle", "application/rdf+xml", "application/n-triples", "application/ld+json"})
  @Operation(
      operationId = "exportGlossaryOntology",
      summary = "Export a glossary as an ontology",
      description =
          "Export the glossary vocabulary, configured term relations, "
              + "and its lossless annex. This endpoint remains available when RDF storage is off.")
  public Response exportOntology(
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @QueryParam("format") @DefaultValue("turtle") final String requestedFormat,
      @QueryParam("includeRelations") @DefaultValue("true") final boolean includeRelations) {
    authorizer.authorize(
        securityContext,
        new OperationContext(Entity.GLOSSARY, MetadataOperation.VIEW_ALL),
        getResourceContextById(id));
    final RdfSerializationFormat format = RdfSerializationFormat.parse(requestedFormat);
    final String ontology = ontologyExporter().export(id, format.externalName(), includeRelations);
    return Response.ok(ontology, format.mediaType())
        .header(
            "Content-Disposition",
            "attachment; filename=\"ontology-" + id + "." + format.extension() + "\"")
        .build();
  }

  @POST
  @Path("/{id}/sparql")
  @Produces({
    SPARQL_JSON,
    SPARQL_XML,
    SPARQL_CSV,
    SPARQL_TSV,
    "text/turtle",
    "application/rdf+xml",
    "application/n-triples",
    "application/ld+json"
  })
  @Operation(
      operationId = "queryGlossaryOntology",
      summary = "Query one glossary ontology",
      description =
          "Execute read-only SPARQL against the authorized database-primary glossary model. "
              + "The query cannot access other metadata assets, external datasets, or SERVICE "
              + "endpoints, and remains available when RDF storage is off.")
  public Response queryOntology(
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Valid final SparqlQuery request) {
    authorizer.authorize(
        securityContext,
        new OperationContext(Entity.GLOSSARY, MetadataOperation.VIEW_ALL),
        getResourceContextById(id));
    try {
      final OntologySparqlQueryService.QueryResult result =
          SPARQL_EXECUTION_GUARD.execute(
              securityContext.getUserPrincipal().getName(),
              () -> ontologySparqlQueryService().query(id, request));
      return Response.ok(result.body(), result.mediaType()).build();
    } catch (SparqlFederationGuard.FederationDisallowedException exception) {
      throw new ForbiddenException(exception.getMessage(), exception);
    } catch (SparqlQueryExecutionGuard.QueryCapacityException exception) {
      throw new ClientErrorException(
          exception.getMessage(),
          Response.status(Response.Status.TOO_MANY_REQUESTS)
              .header(HttpHeaders.RETRY_AFTER, 1)
              .build());
    } catch (SparqlQueryExecutionGuard.QueryTimeoutException exception) {
      throw new ServiceUnavailableException(
          Response.status(Response.Status.SERVICE_UNAVAILABLE)
              .entity(exception.getMessage())
              .build(),
          exception);
    }
  }

  private static GlossaryOntologyExporter ontologyExporter() {
    final URI baseUri =
        OpenMetadataApplicationConfigHolder.getInstance().getRdfConfiguration().getBaseUri();
    return new GlossaryOntologyExporter(baseUri, Entity.getCollectionDAO().ontologyAnnexDAO());
  }

  private static OntologySparqlQueryService ontologySparqlQueryService() {
    return new OntologySparqlQueryService(ontologyExporter());
  }
}
