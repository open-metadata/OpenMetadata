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

package org.openmetadata.service.resources.ontology;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.json.JsonPatch;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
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
import java.util.stream.Stream;
import org.openmetadata.schema.api.data.CreateOntologyConcept;
import org.openmetadata.schema.api.data.OntologyAggregateStatementRequest;
import org.openmetadata.schema.api.data.OntologyConceptDeleteImpact;
import org.openmetadata.schema.api.data.OntologyConceptQuery;
import org.openmetadata.schema.api.data.OntologyExpandStatementRequest;
import org.openmetadata.schema.api.data.OntologyFindStatementRequest;
import org.openmetadata.schema.api.data.OntologyOpenStatementRequest;
import org.openmetadata.schema.api.data.OntologyShapeChecks;
import org.openmetadata.schema.api.data.OntologyStatementPlan;
import org.openmetadata.schema.api.data.OntologyStatementVersion;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.api.data.UpdateOntologyConceptBinding;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyAssetConceptLinks;
import org.openmetadata.schema.type.OntologyConceptBindingsResponse;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.jdbi3.OntologyConceptRepository;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.ontology.OntologyConceptBindingService;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;
import org.openmetadata.service.ontology.OntologyConceptQueryService;
import org.openmetadata.service.ontology.OntologyStatementService;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;

@Path("/v1/ontologyConcepts")
@Tag(
    name = "Ontology Concepts",
    description = "Independent ontology definitions governed through approval workflows.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "ontologyConcepts", order = 3)
public class OntologyConceptResource
    extends EntityResource<OntologyConcept, OntologyConceptRepository> {
  public static final String COLLECTION_PATH = "/v1/ontologyConcepts/";
  private final OntologyConceptMapper mapper = new OntologyConceptMapper();
  private final OntologyConceptBindingService bindings;
  private final OntologyConceptQueryService queries;
  private final OntologyStatementService statements;

  public OntologyConceptResource(final Authorizer authorizer, final Limits limits) {
    super(Entity.ONTOLOGY_CONCEPT, authorizer, limits);
    addViewOperation("lifecycleStatus", MetadataOperation.VIEW_BASIC);
    final var store =
        new OntologyConceptBindingStore(
            Entity.getCollectionDAO(), OntologyConceptBindingStore.registeredAssetTables());
    bindings = new OntologyConceptBindingService(store, authorizer, Entity::getEntityRepository);
    queries = new OntologyConceptQueryService(store, authorizer, Entity::getEntityRepository);
    statements =
        new OntologyStatementService(
            store,
            Entity.getCollectionDAO(),
            authorizer,
            Entity::getEntityRepository,
            (context, ontologyId) ->
                OntologyResourceAccess.requireDraftRead(
                    authorizer, context, new ResourceContext<>(Entity.ONTOLOGY, ontologyId, null)));
  }

  public static class OntologyConceptList extends ResultList<OntologyConcept> {}

  @GET
  @Operation(operationId = "listOntologyConcepts", summary = "List ontology concept definitions")
  public ResultList<OntologyConcept> list(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @QueryParam("fields") final String fields,
      @QueryParam("ontology") final String ontology,
      @QueryParam("limit") @DefaultValue("50") @Min(0) @Max(1000000) final int limit,
      @QueryParam("before") final String before,
      @QueryParam("after") final String after,
      @QueryParam("include") @DefaultValue("non-deleted") final Include include) {
    final UUID ontologyId = ontologyIdOf(ontology);
    OntologyResourceAccess.requireDraftListRead(authorizer, securityContext, ontologyId);
    final ListFilter filter = ontologyFilter(include, ontologyId);
    final ResultList<OntologyConcept> page =
        listInternal(uriInfo, securityContext, fields, filter, limit, before, after);
    OntologyResourceAccess.requireDraftRowsRead(
        authorizer,
        securityContext,
        ontologyId,
        OntologyResourceAccess.ontologyIdsOf(page.getData()));
    return page;
  }

  private static UUID ontologyIdOf(final String ontology) {
    return ontology == null
        ? null
        : Entity.getEntityReferenceByName(Entity.ONTOLOGY, ontology, Include.NON_DELETED).getId();
  }

  private static ListFilter ontologyFilter(final Include include, final UUID ontologyId) {
    final ListFilter filter = new ListFilter(include);
    if (ontologyId != null) {
      filter.addQueryParam("ontologyId", ontologyId.toString());
    }
    return filter;
  }

  @GET
  @Path("/{id}")
  @Operation(operationId = "getOntologyConceptById", summary = "Get an ontology concept")
  public OntologyConcept get(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @QueryParam("fields") final String fields,
      @QueryParam("include") @DefaultValue("non-deleted") final Include include) {
    return getInternal(uriInfo, securityContext, id, fields, include, null);
  }

  @GET
  @Path("/{id}/bindings")
  @Operation(
      operationId = "getOntologyConceptBindings",
      summary = "Get one page of the catalog bindings of a concept the caller may view")
  public OntologyConceptBindingsResponse getBindings(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @QueryParam("limit") @DefaultValue("100") @Min(1) @Max(100) final int limit,
      @QueryParam("after") final String after) {
    return bindings.get(new Access(uriInfo, securityContext), id, limit, after);
  }

  @GET
  @Path("/boundTo/{assetType}/{assetId}")
  @Operation(
      operationId = "getOntologyConceptsBoundToAsset",
      summary = "Get the concepts one catalog asset is bound to, with the columns bound to each")
  public OntologyAssetConceptLinks getConceptsBoundToAsset(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("assetType") final String assetType,
      @PathParam("assetId") final UUID assetId) {
    return bindings.linksForAsset(new Access(uriInfo, securityContext), assetType, assetId);
  }

  @GET
  @Path("/{id}/deleteImpact")
  @Operation(
      operationId = "getOntologyConceptDeleteImpact",
      summary =
          "List the children, relationships, rules and blockers that deleting a concept touches")
  public OntologyConceptDeleteImpact getDeleteImpact(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id) {
    final OntologyConcept concept =
        getInternal(uriInfo, securityContext, id, "", Include.NON_DELETED, null);
    final OntologyConceptDeleteImpact impact = repository.deleteImpact(concept);
    Stream.of(impact.getRelationships(), impact.getRules(), impact.getBlockers())
        .flatMap(List::stream)
        .forEach(
            source ->
                authorizer.authorize(
                    securityContext,
                    new OperationContext(source.getType(), MetadataOperation.VIEW_ALL),
                    new ResourceContext<>(source.getType(), source.getId(), null)));
    return impact;
  }

  @PUT
  @Path("/{id}/bindings")
  @Operation(
      operationId = "updateOntologyConceptBinding",
      summary = "Replace one concept catalog association")
  public OntologyConceptBindingsResponse updateBinding(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Valid final UpdateOntologyConceptBinding request) {
    return bindings.put(new Access(uriInfo, securityContext), id, request);
  }

  @DELETE
  @Path("/{id}/bindings/{assetType}/{assetId}")
  @Operation(
      operationId = "deleteOntologyConceptBinding",
      summary = "Remove one concept catalog association")
  public OntologyConceptBindingsResponse deleteBinding(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @PathParam("assetType") final String assetType,
      @PathParam("assetId") final UUID assetId,
      @QueryParam("expectedRevision") @Min(0) final Long expectedRevision) {
    return bindings.remove(
        new Access(uriInfo, securityContext), id, assetType, assetId, expectedRevision);
  }

  @POST
  @Path("/{id}/query")
  @Operation(
      operationId = "generateOntologyConceptQuery",
      summary = "Generate SQL over the concept's bound tables, joined along search-around hops",
      description =
          "Reads bindings and table metadata the caller may view and returns a SELECT with LIMIT 50."
              + " Nothing runs and nothing is stored.")
  public OntologyConceptQuery generateQuery(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Valid final OntologyConceptQuery request) {
    return queries.generate(new Access(uriInfo, securityContext), id, request);
  }

  @POST
  @Path("/{id}/statements/find")
  @Operation(
      operationId = "generateOntologyFindStatement",
      summary = "Generate the SELECT that lists records of a class",
      description =
          "Returns one SELECT over the identity table of the class, at most 25 rows, with a column"
              + " plan. Nothing runs and nothing is stored.")
  public OntologyStatementPlan findStatement(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Valid final OntologyFindStatementRequest request) {
    return statements.find(new Access(uriInfo, securityContext), id, request);
  }

  @POST
  @Path("/{id}/statements/open")
  @Operation(
      operationId = "generateOntologyOpenStatement",
      summary = "Generate the SELECT that reads every bound column of one record",
      description =
          "Returns one SELECT that joins the contributing tables of the class to its identity"
              + " table on the subject key. Nothing runs and nothing is stored.")
  public OntologyStatementPlan openStatement(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Valid @NotNull final OntologyOpenStatementRequest request) {
    return statements.open(new Access(uriInfo, securityContext), id, request);
  }

  @POST
  @Path("/{id}/statements/expand")
  @Operation(
      operationId = "generateOntologyExpandStatement",
      summary = "Generate the SELECT that lists the records one record relates to",
      description =
          "Returns one SELECT that follows a confirmed join of the relation and asks for one row"
              + " more than a page of 25. Nothing runs and nothing is stored.")
  public OntologyStatementPlan expandStatement(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Valid @NotNull final OntologyExpandStatementRequest request) {
    return statements.expand(new Access(uriInfo, securityContext), id, request);
  }

  @POST
  @Path("/{id}/statements/aggregate")
  @Operation(
      operationId = "generateOntologyAggregateStatement",
      summary = "Generate the SELECT that counts records of a class",
      description =
          "With no relation, returns the SELECT that counts the records of the class. With a"
              + " relation and a direction, returns the SELECT that lists the 8 records related to"
              + " the most records. Nothing runs and nothing is stored.")
  public OntologyStatementPlan aggregateStatement(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Valid final OntologyAggregateStatementRequest request) {
    return statements.aggregate(new Access(uriInfo, securityContext), id, request);
  }

  @GET
  @Path("/{id}/shapeChecks")
  @Operation(
      operationId = "getOntologyShapeChecks",
      summary = "Say how the shapes of a class are checked on its tables",
      description =
          "For each part of each constraint of the shapes that target the class, returns the data"
              + " quality test that finds exactly the records that break it, or says that the table"
              + " bindings already hold it, that the property is not mapped, or why no exact test"
              + " exists. Nothing is created, scheduled or run.")
  public OntologyShapeChecks shapeChecks(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @Parameter(description = "The ontology version to read: its active release, or its draft")
          @QueryParam("version")
          @DefaultValue("release")
          final OntologyStatementVersion version) {
    return statements.shapeChecks(new Access(uriInfo, securityContext), id, version);
  }

  @GET
  @Path("/name/{fqn}")
  @Operation(operationId = "getOntologyConceptByName", summary = "Get an ontology concept by name")
  public OntologyConcept getByName(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("fqn") final String fqn,
      @QueryParam("fields") final String fields,
      @QueryParam("include") @DefaultValue("non-deleted") final Include include) {
    return getByNameInternal(uriInfo, securityContext, fqn, fields, include, null);
  }

  @POST
  @Operation(operationId = "createOntologyConcept", summary = "Create an ontology concept")
  public Response create(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @Valid final CreateOntologyConcept request) {
    final OntologyConcept entity = mapper.createToEntity(request, user(securityContext));
    return OntologyResourceAccess.createOrRecreate(
        repository,
        entity,
        () -> create(uriInfo, securityContext, entity),
        () -> createOrUpdate(uriInfo, securityContext, entity));
  }

  @PUT
  @Operation(
      operationId = "createOrUpdateOntologyConcept",
      summary = "Create or update an ontology concept")
  public Response createOrUpdate(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @Valid final CreateOntologyConcept request) {
    final OntologyConcept entity = mapper.createToEntity(request, user(securityContext));
    return createOrUpdate(uriInfo, securityContext, entity);
  }

  @PATCH
  @Path("/{id}")
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  @Operation(operationId = "patchOntologyConcept", summary = "Patch an ontology concept")
  public Response patch(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      final JsonPatch patch) {
    OntologyResourceAccess.requireEditForContentPatch(
        authorizer, securityContext, Entity.ONTOLOGY_CONCEPT, id, patch);
    return patchInternal(uriInfo, securityContext, id, patch);
  }

  @GET
  @Path("/{id}/versions")
  @Operation(
      operationId = "listOntologyConceptVersions",
      summary = "List ontology concept versions")
  public EntityHistory listVersions(
      @Context final SecurityContext securityContext, @PathParam("id") final UUID id) {
    return listVersionsInternal(securityContext, id);
  }

  @GET
  @Path("/{id}/versions/{version}")
  @Operation(operationId = "getOntologyConceptVersion", summary = "Get an ontology concept version")
  public OntologyConcept getVersion(
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @PathParam("version") final String version) {
    return getVersionInternal(securityContext, id, version);
  }

  @DELETE
  @Path("/{id}")
  @Operation(operationId = "deleteOntologyConcept", summary = "Delete an ontology concept")
  public Response delete(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @QueryParam("hardDelete") @DefaultValue("false") final boolean hardDelete) {
    return delete(uriInfo, securityContext, id, false, hardDelete);
  }

  @DELETE
  @Path("/name/{fqn}")
  @Operation(
      operationId = "deleteOntologyConceptByName",
      summary = "Delete an ontology definition by name")
  public Response deleteByName(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("fqn") final String fqn,
      @QueryParam("recursive") @DefaultValue("false") final boolean recursive,
      @QueryParam("hardDelete") @DefaultValue("false") final boolean hardDelete) {
    return super.deleteByName(uriInfo, securityContext, fqn, recursive, hardDelete);
  }

  @PUT
  @Path("/restore")
  @Operation(operationId = "restoreOntologyConcept", summary = "Restore an ontology concept")
  public Response restore(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @Valid final RestoreEntity restore) {
    return OntologyResourceAccess.restoreOrKeepLive(
        authorizer,
        securityContext,
        repository,
        restore.getId(),
        () -> restoreEntity(uriInfo, securityContext, restore.getId()));
  }

  private static String user(final SecurityContext securityContext) {
    return securityContext.getUserPrincipal().getName();
  }
}
