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

package org.openmetadata.service.resources.lineage;

import static jakarta.ws.rs.core.Response.Status.NOT_FOUND;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.search.SearchUtils.getRequiredLineageFields;
import static org.openmetadata.service.search.SearchUtils.isConnectedVia;
import static org.openmetadata.service.security.DefaultAuthorizer.getSubjectContext;

import es.co.elastic.clients.elasticsearch.core.SearchResponse;
import io.dropwizard.jersey.PATCH;
import io.dropwizard.jersey.errors.ErrorMessage;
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
import jakarta.validation.constraints.Pattern;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.io.IOException;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.api.lineage.BulkLineageRequest;
import org.openmetadata.schema.api.lineage.EntityCountLineageRequest;
import org.openmetadata.schema.api.lineage.HydrateLineageRequest;
import org.openmetadata.schema.api.lineage.HydrateLineageResponse;
import org.openmetadata.schema.api.lineage.LineageAggregationRequest;
import org.openmetadata.schema.api.lineage.LineageBand;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.LineageLens;
import org.openmetadata.schema.api.lineage.LineagePaginationInfo;
import org.openmetadata.schema.api.lineage.LineageScene;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityLineage;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.service.Entity;
import org.openmetadata.service.csv.CsvAsyncJob;
import org.openmetadata.service.csv.CsvAsyncJobArgs;
import org.openmetadata.service.csv.CsvAsyncJobManager;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.LineageRepository;
import org.openmetadata.service.lineage.LineageHydrator;
import org.openmetadata.service.lineage.LineagePermissionFilter;
import org.openmetadata.service.lineage.LineageSceneResolver;
import org.openmetadata.service.lineage.write.BulkLineageWriter;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.lineage.LineageEdgeAccess.LineageEnd;
import org.openmetadata.service.resources.lineage.LineageEdgeAccess.ResolvedEdge;
import org.openmetadata.service.search.SearchAccessDecision;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.lineage.AbstractLineageGraphBuilder;
import org.openmetadata.service.search.lineage.LineageGraphs;
import org.openmetadata.service.search.lineage.LineageVisibility;
import org.openmetadata.service.search.lineage.SearchHitLineageFilter;
import org.openmetadata.service.search.lineage.SearchLineagePermissionFilter;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.mask.TestCaseSearchMasker;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.CSVExportResponse;

@Path("/v1/lineage")
@Tag(
    name = "Lineage",
    description =
        "The `Lineage` for a given data asset, has information of the input datasets "
            + "used and the ETL pipeline that created it.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "lineage")
public class LineageResource {
  private static final String FIELD_FACTS = "facts";
  private final LineageRepository dao;
  private final Authorizer authorizer;
  private final LineageHydrator hydrator;
  private final LineagePermissionFilter lineagePermissionFilter;
  private final SearchLineagePermissionFilter searchLineagePermissionFilter;
  private final SearchLineagePermissionFilter wholeLineagePermissionFilter;
  private final LineageSceneResolver sceneResolver;
  private final LineageEdgeAccess edgeAccess;

  public LineageResource(Authorizer authorizer) {
    this(authorizer, new LineageEdgeAccess(authorizer));
  }

  LineageResource(Authorizer authorizer, LineageEdgeAccess edgeAccess) {
    this.dao = Entity.getLineageRepository();
    this.authorizer = authorizer;
    this.edgeAccess = edgeAccess;
    this.hydrator = new LineageHydrator(authorizer);
    this.lineagePermissionFilter = new LineagePermissionFilter(authorizer);
    this.searchLineagePermissionFilter = new SearchLineagePermissionFilter(authorizer);
    this.wholeLineagePermissionFilter = SearchLineagePermissionFilter.forWholeLineage(authorizer);
    this.sceneResolver = new LineageSceneResolver(hydrator);
  }

  /**
   * A page of a node's children other than the root's is cut from the filtered walk from the root,
   * so its counts hold only for a request that keeps the paths to a node-level filter's matches.
   */
  private static void validateParentPage(SearchLineageRequest request) {
    if (request.getParentFqn() != null && !AbstractLineageGraphBuilder.isFilteredPage(request)) {
      throw new BadRequestException(
          "parent_fqn pages a node's children within a filtered lineage: it needs a query_filter on"
              + " node fields and preserve_paths");
    }
  }

  private static void validateTemporalBounds(Long startTime, Long endTime) {
    if (startTime != null && endTime != null && startTime > endTime) {
      throw new IllegalArgumentException("startTime must be less than or equal to endTime");
    }
  }

  private void authorizeLineageReference(
      SecurityContext securityContext, EntityReference entityReference) {
    authorizeLineageReference(securityContext, entityReference, MetadataOperation.EDIT_LINEAGE);
  }

  private void authorizeLineageReference(
      SecurityContext securityContext,
      EntityReference entityReference,
      MetadataOperation operation) {
    LineageEdgeAccess.authorizeReference(authorizer, securityContext, entityReference, operation);
  }

  private static EntitiesEdge edgeBetween(
      final String fromEntity, final UUID fromId, final String toEntity, final UUID toId) {
    return new EntitiesEdge()
        .withFromEntity(new EntityReference().withType(fromEntity).withId(fromId))
        .withToEntity(new EntityReference().withType(toEntity).withId(toId));
  }

  private Consumer<EntityReference> pipelineCheck(SecurityContext securityContext) {
    return LineageEdgeAccess.pipelineCheck(authorizer, securityContext);
  }

  /** Authorizes the scene's focus and returns its id, or null for an unfocused scene. */
  private UUID authorizeLineageSceneFocus(
      SecurityContext securityContext, String focusFqn, String entityType, boolean includeDeleted) {
    boolean hasFocus = !nullOrEmpty(focusFqn);
    boolean hasEntityType = !nullOrEmpty(entityType);
    if (hasFocus != hasEntityType) {
      throw new IllegalArgumentException("focusFqn and entityType must be provided together");
    }
    if (!hasFocus) {
      return null;
    }
    Include include = includeDeleted ? Include.DELETED : Include.NON_DELETED;
    EntityReference focus = getLineageReferenceByName(entityType, focusFqn, include);
    authorizeLineageReference(securityContext, focus, MetadataOperation.VIEW_BASIC);
    return focus.getId();
  }

  private void authorizeLineageReference(
      SecurityContext securityContext, String entityType, UUID entityId, Include include) {
    authorizeLineageReference(
        securityContext, Entity.getEntityReferenceById(entityType, entityId, include));
  }

  private EntityReference getLineageReferenceByName(
      String entityType, String entityFQN, Include include) {
    return Entity.getEntityReferenceByName(entityType, entityFQN, include);
  }

  /**
   * The entity a search lineage request roots its graph on, authorized for the caller: by type and
   * name from the database when the caller names the type, otherwise the single live indexed entity
   * with that FQN (ADR:2026-12-07-search-lineage-roots-resolve-by-type-and-id).
   */
  private EntityReference authorizeLineageRoot(
      SecurityContext securityContext, String entityType, String fqn) throws IOException {
    if (nullOrEmpty(fqn)) {
      throw new IllegalArgumentException("fqn is required");
    }
    EntityReference root =
        nullOrEmpty(entityType)
            ? indexedLineageRoot(fqn)
            : Entity.getEntityReferenceByName(entityType, fqn, Include.ALL);
    if (!getSubjectContext(securityContext).isAdmin()) {
      authorizeLineageRootView(securityContext, root);
    }
    return root;
  }

  /**
   * The index names the root's type; its id comes from the database, so a stale copy of the
   * document (e.g. one a failed delete left behind) cannot stand in for the entity.
   */
  private static EntityReference indexedLineageRoot(String fqn) throws IOException {
    EntityReference indexed =
        Entity.getSearchRepository()
            .getLineageRoot(fqn)
            .orElseThrow(() -> EntityNotFoundException.byName(fqn));
    return Entity.hasEntityRepository(indexed.getType())
        ? Entity.getEntityReferenceByName(indexed.getType(), fqn, Include.ALL)
        : indexed;
  }

  /** The parent of a paged node needs the same view as a root; an unindexed parent is skipped. */
  private void authorizeLineageParent(SecurityContext securityContext, String parentFqn)
      throws IOException {
    if (!nullOrEmpty(parentFqn) && !getSubjectContext(securityContext).isAdmin()) {
      Entity.getSearchRepository()
          .getLineageRoot(parentFqn)
          .ifPresent(parent -> authorizeLineageRootView(securityContext, parent));
    }
  }

  private void authorizeLineageRootView(SecurityContext securityContext, EntityReference root) {
    // Include.ALL: a soft-deleted root still has its policies evaluated, not skipped as missing.
    authorizer.authorize(
        securityContext,
        new OperationContext(root.getType(), MetadataOperation.VIEW_BASIC),
        new ResourceContext<>(
            root.getType(), root.getId(), root.getFullyQualifiedName(), Include.ALL));
  }

  @GET
  @Valid
  @Path("/{entity}/{id}")
  @Operation(
      operationId = "getLineage",
      summary = "Get lineage by Id",
      description = "Get lineage details for an entity identified by `Id`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Entity lineage",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntityLineage.class))),
        @ApiResponse(responseCode = "404", description = "Entity for instance {id} is not found")
      })
  public EntityLineage get(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Entity type for which lineage is requested",
              required = true,
              schema = @Schema(type = "string", example = "table, report, metrics, or dashboard"))
          @PathParam("entity")
          String entity,
      @Parameter(
              description = "Id of the entity",
              required = true,
              schema = @Schema(type = "string"))
          @PathParam("id")
          String id,
      @Parameter(description = "Upstream depth of lineage (default=1, min=0, max=3)")
          @DefaultValue("1")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(3)
          @QueryParam("upstreamDepth")
          int upstreamDepth,
      @Parameter(description = "Upstream depth of lineage (default=1, min=0, max=3)")
          @DefaultValue("1")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(3)
          @QueryParam("downstreamDepth")
          int downStreamDepth) {
    authorizeLineageReference(
        securityContext,
        new EntityReference().withType(entity).withId(UUID.fromString(id)),
        MetadataOperation.VIEW_BASIC);
    SubjectContext subjectContext = getSubjectContext(securityContext);
    EntityLineage lineage = dao.get(entity, id, upstreamDepth, downStreamDepth, subjectContext);
    return addHref(
        uriInfo,
        lineagePermissionFilter.filter(securityContext, subjectContext, lineage).lineage());
  }

  @GET
  @Valid
  @Path("/{entity}/name/{fqn}")
  @Operation(
      operationId = "getLineageByFQN",
      summary = "Get lineage by fully qualified name",
      description = "Get lineage details for an entity identified by fully qualified name.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Entity lineage",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntityLineage.class))),
        @ApiResponse(responseCode = "404", description = "Entity for instance {fqn} is not found")
      })
  public EntityLineage getByName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Entity type for which lineage is requested",
              required = true,
              schema = @Schema(type = "string", example = "table, report, metrics, or dashboard"))
          @PathParam("entity")
          String entity,
      @Parameter(
              description = "Fully qualified name of the entity that uniquely identifies an entity",
              required = true,
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn,
      @Parameter(description = "Upstream depth of lineage (default=1, min=0, max=3)")
          @DefaultValue("1")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(3)
          @QueryParam("upstreamDepth")
          int upstreamDepth,
      @Parameter(description = "Upstream depth of lineage (default=1, min=0, max=3)")
          @DefaultValue("1")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(3)
          @QueryParam("downstreamDepth")
          int downStreamDepth) {
    authorizeLineageReference(
        securityContext,
        getLineageReferenceByName(entity, fqn, Include.NON_DELETED),
        MetadataOperation.VIEW_BASIC);
    SubjectContext subjectContext = getSubjectContext(securityContext);
    EntityLineage lineage =
        dao.getByName(entity, fqn, upstreamDepth, downStreamDepth, subjectContext);
    return addHref(
        uriInfo,
        lineagePermissionFilter.filter(securityContext, subjectContext, lineage).lineage());
  }

  @GET
  @Path("/scene")
  @Operation(
      operationId = "getLineageScene",
      summary = "Get semantic lineage scene",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Semantic lineage scene",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = LineageScene.class)))
      })
  public LineageScene getLineageScene(
      @Context SecurityContext securityContext,
      @Parameter(description = "Focused entity fully qualified name") @QueryParam("focusFqn")
          String focusFqn,
      @Parameter(description = "Focused entity type") @QueryParam("entityType") String entityType,
      @Parameter(description = "Lineage lens")
          @QueryParam("lens")
          @DefaultValue("service")
          @Pattern(
              regexp = "service|domain|dataProduct",
              message = "Invalid lens. Allowed values: service, domain, dataProduct.")
          String lens,
      @Parameter(description = "Lineage altitude band")
          @QueryParam("band")
          @DefaultValue("ASSET")
          @Pattern(
              regexp = "LAYER|ASSET|FIELD",
              message = "Invalid band. Allowed values: LAYER, ASSET, FIELD.")
          String band,
      @Parameter(description = "Upstream depth")
          @DefaultValue("1")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(3)
          @QueryParam("upstreamDepth")
          int upstreamDepth,
      @Parameter(description = "Downstream depth")
          @DefaultValue("1")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(3)
          @QueryParam("downstreamDepth")
          int downstreamDepth,
      @Parameter(description = "Maximum scene nodes")
          @DefaultValue("200")
          @Min(value = 1, message = "must be greater than or equal to 1")
          @Max(1000)
          @QueryParam("size")
          int size,
      @Parameter(
              description =
                  "Elasticsearch query that will be combined with the query_string query generator from the `query` argument")
          @QueryParam("query_filter")
          String queryFilter,
      @Parameter(description = "Filter documents by deleted param. By default deleted is false")
          @QueryParam("includeDeleted")
          boolean includeDeleted)
      throws IOException {
    UUID focusId =
        authorizeLineageSceneFocus(securityContext, focusFqn, entityType, includeDeleted);
    return sceneResolver.getScene(
        focusFqn,
        entityType,
        focusId,
        LineageLens.fromValue(lens),
        LineageBand.fromValue(band),
        upstreamDepth,
        downstreamDepth,
        size,
        queryFilter,
        includeDeleted,
        securityContext,
        getSubjectContext(securityContext));
  }

  @GET
  @Path("/getLineage")
  @Operation(
      operationId = "searchLineage",
      summary = "Search lineage",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "search response",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchResponse.class)))
      })
  public SearchLineageResult searchLineage(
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
          boolean deleted,
      @Parameter(description = "Source Fields to Include", schema = @Schema(type = "string"))
          @QueryParam("fields")
          @DefaultValue("*")
          String includeSourceFields,
      @Parameter(description = "entity type") @QueryParam("type") String entityType,
      @Parameter(description = "From field to paginate the results, defaults to 0")
          @DefaultValue("0")
          @QueryParam("from")
          int from,
      @Parameter(description = "Size field to limit the no.of results returned, defaults to 10")
          @DefaultValue("1000")
          @QueryParam("size")
          int size,
      @Parameter(
              description =
                  "Column-level lineage filter. Supports filtering by column names, tags, or glossary terms (e.g., 'columnName:customer_id', 'tag:PII', 'glossary:BusinessTerm')")
          @QueryParam("column_filter")
          String columnFilter,
      @Parameter(
              description =
                  "When true, preserves all nodes in the path to filtered results. When false, only returns nodes matching the filter. Default is true.")
          @QueryParam("preserve_paths")
          @DefaultValue("true")
          Boolean preservePaths,
      @Parameter(
              description =
                  "Filter lineage edges by observed time window (epoch millis). Inclusive lower bound; matched via range overlap on edge createdAt/updatedAt.")
          @QueryParam("startTime")
          Long startTime,
      @Parameter(
              description =
                  "Filter lineage edges by observed time window (epoch millis). Inclusive upper bound; matched via range overlap on edge createdAt/updatedAt.")
          @QueryParam("endTime")
          Long endTime)
      throws IOException {
    EntityReference root = authorizeLineageRoot(securityContext, entityType, fqn);
    validateTemporalBounds(startTime, endTime);
    SubjectContext subjectContext = getSubjectContext(securityContext);
    SearchLineageRequest request =
        new SearchLineageRequest()
            .withFqn(fqn)
            .withEntityType(root.getType())
            .withRootId(root.getId())
            .withUpstreamDepth(upstreamDepth)
            .withDownstreamDepth(downstreamDepth)
            .withQueryFilter(queryFilter)
            .withIncludeDeleted(deleted)
            .withIsConnectedVia(isConnectedVia(root.getType()))
            .withLayerFrom(from)
            .withLayerSize(size)
            .withGraphPage(true)
            .withIncludeSourceFields(getRequiredLineageFields(includeSourceFields))
            .withColumnFilter(columnFilter)
            .withPreservePaths(preservePaths)
            .withStartTime(startTime)
            .withEndTime(endTime);
    return searchLineageGraph(securityContext, subjectContext, request);
  }

  private SearchLineageResult searchLineageGraph(
      SecurityContext securityContext, SubjectContext subjectContext, SearchLineageRequest request)
      throws IOException {
    final Optional<SearchLineageResult> answer =
        LineageGraphs.ask(subjectContext, graphs -> graphs.graph(request));
    return answer.isPresent()
        ? answer.get()
        : searchLineageGraphInSearch(securityContext, subjectContext, request);
  }

  private SearchLineageResult searchLineageGraphInSearch(
      SecurityContext securityContext, SubjectContext subjectContext, SearchLineageRequest request)
      throws IOException {
    SearchLineagePermissionFilter permissionFilter =
        AbstractLineageGraphBuilder.isFilteredPage(request)
            ? wholeLineagePermissionFilter
            : searchLineagePermissionFilter;
    LineageVisibility.Graph graph =
        Entity.getSearchRepository()
            .searchLineageGraph(
                request,
                subjectContext,
                (walk, pageNodes) ->
                    permissionFilter.visibilityOfGraph(
                        securityContext, subjectContext, walk, request.getFqn(), pageNodes));
    return permissionFilter.filterGraph(securityContext, graph);
  }

  @GET
  @Path("/getPlatformLineage")
  @Operation(
      operationId = "getPlatformLineage",
      summary = "Get Platform Lineage",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "search response",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchResponse.class)))
      })
  public SearchLineageResult searchLineage(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "view (service or domain)")
          @QueryParam("view")
          @Pattern(
              regexp = "service|domain|dataProduct|all",
              message = "Invalid type. Allowed values: service, domain.")
          String view,
      @Parameter(
              description =
                  "Elasticsearch query that will be combined with the query_string query generator from the `query` argument")
          @QueryParam("query_filter")
          String queryFilter,
      @Parameter(description = "Filter documents by deleted param. By default deleted is false")
          @QueryParam("includeDeleted")
          boolean deleted)
      throws IOException {
    // The whole catalog's lineage, unfiltered: only the lineage scene serves it per caller.
    authorizer.authorizeAdmin(securityContext);
    return Entity.getSearchRepository()
        .searchPlatformLineage(view, queryFilter, deleted, getSubjectContext(securityContext));
  }

  @GET
  @Path("/getLineage/{direction}")
  @Operation(
      operationId = "searchLineageWithDirection",
      summary = "Search lineage with Direction",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "search response",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchResponse.class)))
      })
  public SearchLineageResult searchLineageWithDirection(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "fqn") @QueryParam("fqn") String fqn,
      @Parameter(description = "Direction", required = true, schema = @Schema(type = "string"))
          @PathParam("direction")
          LineageDirection direction,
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
          boolean deleted,
      @Parameter(description = "Source Fields to Include", schema = @Schema(type = "string"))
          @QueryParam("fields")
          @DefaultValue("*")
          String includeSourceFields,
      @Parameter(description = "entity type") @QueryParam("type") String entityType,
      @Parameter(description = "From field to paginate the results, defaults to 0")
          @DefaultValue("0")
          @QueryParam("from")
          int from,
      @Parameter(description = "Size field to limit the no.of results returned, defaults to 10")
          @DefaultValue("1000")
          @QueryParam("size")
          int size,
      @Parameter(
              description =
                  "With a node-level `query_filter`: the node of the lineage of `fqn` whose children `from` and `size` page. The lineage is still walked from `fqn`, so the children are the ones its filtered count promised. Defaults to `fqn`.")
          @QueryParam("parent_fqn")
          String parentFqn,
      @Parameter(
              description =
                  "Column-level lineage filter. Supports filtering by column names, tags, or glossary terms (e.g., 'columnName:customer_id', 'tag:PII', 'glossary:BusinessTerm')")
          @QueryParam("column_filter")
          String columnFilter,
      @Parameter(
              description =
                  "When true, preserves all nodes in the path to filtered results. When false, only returns nodes matching the filter. Default is true.")
          @QueryParam("preserve_paths")
          @DefaultValue("true")
          Boolean preservePaths,
      @Parameter(
              description =
                  "Filter lineage edges by observed time window (epoch millis). Inclusive lower bound; matched via range overlap on edge createdAt/updatedAt.")
          @QueryParam("startTime")
          Long startTime,
      @Parameter(
              description =
                  "Filter lineage edges by observed time window (epoch millis). Inclusive upper bound; matched via range overlap on edge createdAt/updatedAt.")
          @QueryParam("endTime")
          Long endTime)
      throws IOException {
    SearchLineageRequest request =
        new SearchLineageRequest()
            .withFqn(fqn)
            .withUpstreamDepth(upstreamDepth)
            .withDownstreamDepth(downstreamDepth)
            .withQueryFilter(queryFilter)
            .withIncludeDeleted(deleted)
            .withDirection(direction)
            .withLayerFrom(from)
            .withLayerSize(size)
            .withGraphPage(true)
            .withParentFqn(nullOrEmpty(parentFqn) ? null : parentFqn)
            .withIncludeSourceFields(getRequiredLineageFields(includeSourceFields))
            .withColumnFilter(columnFilter)
            .withPreservePaths(preservePaths)
            .withStartTime(startTime)
            .withEndTime(endTime);
    validateParentPage(request);
    EntityReference root = authorizeLineageRoot(securityContext, entityType, fqn);
    request
        .withEntityType(root.getType())
        .withRootId(root.getId())
        .withIsConnectedVia(isConnectedVia(root.getType()));
    // A node the caller cannot view is a 403 as a parent, as it is as a root.
    authorizeLineageParent(securityContext, request.getParentFqn());
    validateTemporalBounds(startTime, endTime);
    SubjectContext subjectContext = getSubjectContext(securityContext);
    return searchLineageGraph(securityContext, subjectContext, request);
  }

  @GET
  @Path("/getDataQualityLineage")
  @Operation(
      operationId = "searchDataQualityLineage",
      summary = "Search Data Quality lineage",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "search response",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchResponse.class)))
      })
  public Response searchDataQualityLineage(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "fqn") @QueryParam("fqn") String fqn,
      @Parameter(description = "entity type") @QueryParam("type") String entityType,
      @Parameter(description = "upstreamDepth") @QueryParam("upstreamDepth") int upstreamDepth,
      @Parameter(
              description =
                  "Elasticsearch query that will be combined with the query_string query generator from the `query` argument")
          @QueryParam("query_filter")
          String queryFilter,
      @Parameter(description = "Filter documents by deleted param. By default deleted is false")
          @QueryParam("includeDeleted")
          boolean deleted)
      throws IOException {
    EntityReference root = authorizeLineageRoot(securityContext, entityType, fqn);

    return Entity.getSearchRepository()
        .dataQualityLineage(
            root, upstreamDepth + 1, queryFilter, deleted, getSubjectContext(securityContext));
  }

  @GET
  @Path("/export")
  @Produces(MediaType.TEXT_PLAIN)
  @Operation(
      operationId = "exportLineage",
      summary = "Export lineage",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "search response",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchResponse.class)))
      })
  public String exportLineage(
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
          boolean deleted,
      @Parameter(description = "entity type") @QueryParam("type") String entityType)
      throws IOException {
    EntityReference root = authorizeLineageRoot(securityContext, entityType, fqn);
    return dao.exportCsv(
        fqn,
        upstreamDepth,
        downstreamDepth,
        queryFilter,
        deleted,
        root.getType(),
        root.getId(),
        getSubjectContext(securityContext));
  }

  @GET
  @Path("/exportAsync")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(
      operationId = "exportLineage",
      summary = "Export lineage",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "search response",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = CSVExportResponse.class)))
      })
  public Response exportLineageAsync(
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
          boolean deleted,
      @Parameter(description = "entity type") @QueryParam("type") String entityType,
      @Parameter(
              description =
                  "Filter lineage edges by observed time window (epoch millis). Inclusive lower bound; matched via range overlap on edge createdAt/updatedAt.")
          @QueryParam("startTime")
          Long startTime,
      @Parameter(
              description =
                  "Filter lineage edges by observed time window (epoch millis). Inclusive upper bound; matched via range overlap on edge createdAt/updatedAt.")
          @QueryParam("endTime")
          Long endTime)
      throws IOException {
    EntityReference root = authorizeLineageRoot(securityContext, entityType, fqn);
    validateTemporalBounds(startTime, endTime);
    CsvAsyncJobArgs.LineageExportArgs args =
        new CsvAsyncJobArgs.LineageExportArgs()
            .setByEntityCount(false)
            .setFqn(fqn)
            .setEntityType(root.getType())
            .setQueryFilter(queryFilter)
            .setDeleted(deleted)
            .setStartTime(startTime)
            .setEndTime(endTime)
            .setUpstreamDepth(upstreamDepth)
            .setDownstreamDepth(downstreamDepth);
    return acceptLineageExportJob(securityContext, args);
  }

  // ADR:2026-12-07-column-impact-csv-matches-the-visible-traversal
  @GET
  @Path("/exportColumnImpactAsync")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(
      operationId = "exportColumnImpact",
      summary = "Export column mappings in one lineage direction",
      responses = {
        @ApiResponse(
            responseCode = "202",
            description = "Column Impact CSV export queued",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = CSVExportResponse.class)))
      })
  public Response exportColumnImpactAsync(
      @Context SecurityContext securityContext,
      @Parameter(required = true) @QueryParam("fqn") String fqn,
      @Parameter(required = true) @QueryParam("type") String entityType,
      @Parameter(required = true) @QueryParam("direction") LineageDirection direction,
      @Parameter(description = "Depth in the selected direction", required = true)
          @QueryParam("depth")
          Integer depth,
      @Parameter(description = "Filter for lineage entities") @QueryParam("query_filter")
          String queryFilter,
      @Parameter(description = "Filter for column mappings") @QueryParam("column_filter")
          String columnFilter,
      @Parameter(description = "Inclusive lower edge time bound in epoch milliseconds")
          @QueryParam("startTime")
          Long startTime,
      @Parameter(description = "Inclusive upper edge time bound in epoch milliseconds")
          @QueryParam("endTime")
          Long endTime)
      throws IOException {
    validateTemporalBounds(startTime, endTime);
    if (nullOrEmpty(fqn) || nullOrEmpty(entityType)) {
      throw new IllegalArgumentException("fqn and type are required.");
    }
    if (direction == null || depth == null || depth < 1) {
      throw new IllegalArgumentException("A direction and a positive depth are required.");
    }
    authorizeLineageRoot(securityContext, entityType, fqn);
    var args =
        new CsvAsyncJobArgs.ColumnImpactExportArgs()
            .setFqn(fqn)
            .setEntityType(entityType)
            .setDirection(direction)
            .setDepth(depth)
            .setQueryFilter(queryFilter)
            .setColumnFilter(columnFilter)
            .setStartTime(startTime)
            .setEndTime(endTime)
            .setImpersonatedBy(ImpersonationContext.getImpersonatedBy());
    CsvAsyncJob job =
        CsvAsyncJobManager.getInstance()
            .createColumnImpactExportJob(securityContext.getUserPrincipal().getName(), args);
    return acceptedLineageExport(job);
  }

  /**
   * Queues the export on the shared job table rather than a local executor, so the result is
   * downloadable from any server via {@code GET /v1/csvAsyncJobs/{jobId}/result}.
   */
  private Response acceptLineageExportJob(
      SecurityContext securityContext, CsvAsyncJobArgs.LineageExportArgs args) {
    args.setImpersonatedBy(ImpersonationContext.getImpersonatedBy());
    CsvAsyncJob job =
        CsvAsyncJobManager.getInstance()
            .createLineageExportJob(securityContext.getUserPrincipal().getName(), args);
    return acceptedLineageExport(job);
  }

  private Response acceptedLineageExport(CsvAsyncJob job) {
    CSVExportResponse response =
        new CSVExportResponse(job.getJobId(), "Export initiated successfully.");
    return Response.accepted().entity(response).type(MediaType.APPLICATION_JSON).build();
  }

  @GET
  @Path("/getPaginationInfo")
  @Operation(
      operationId = "getLineagePaginationInfo",
      summary = "Get lineage pagination information",
      description = "Get pagination information showing total entities per layer and across depth",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "pagination info response",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = LineagePaginationInfo.class)))
      })
  public LineagePaginationInfo getLineagePaginationInfo(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "fqn") @QueryParam("fqn") String fqn,
      @Parameter(description = "upstreamDepth") @QueryParam("upstreamDepth") @DefaultValue("10000")
          int upstreamDepth,
      @Parameter(description = "downstreamDepth")
          @QueryParam("downstreamDepth")
          @DefaultValue("10000")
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
      @Parameter(description = "entity type") @QueryParam("type") String entityType,
      @Parameter(
              description =
                  "Filter lineage edges by observed time window (epoch millis). Inclusive lower bound; matched via range overlap on edge createdAt/updatedAt.")
          @QueryParam("startTime")
          Long startTime,
      @Parameter(
              description =
                  "Filter lineage edges by observed time window (epoch millis). Inclusive upper bound; matched via range overlap on edge createdAt/updatedAt.")
          @QueryParam("endTime")
          Long endTime)
      throws IOException {
    EntityReference root = authorizeLineageRoot(securityContext, entityType, fqn);
    validateTemporalBounds(startTime, endTime);
    SearchLineageRequest counted =
        new SearchLineageRequest()
            .withFqn(fqn)
            .withEntityType(root.getType())
            .withRootId(root.getId())
            .withUpstreamDepth(upstreamDepth)
            .withDownstreamDepth(downstreamDepth)
            .withQueryFilter(queryFilter)
            .withIncludeDeleted(deleted)
            .withIsConnectedVia(isConnectedVia(root.getType()))
            .withStartTime(startTime)
            .withEndTime(endTime);
    final SubjectContext subjectContext = getSubjectContext(securityContext);
    final Optional<LineagePaginationInfo> answer =
        LineageGraphs.ask(subjectContext, graphs -> graphs.counts(counted));
    return answer.isPresent()
        ? answer.get()
        : countInSearch(securityContext, subjectContext, counted);
  }

  private LineagePaginationInfo countInSearch(
      SecurityContext securityContext, SubjectContext subjectContext, SearchLineageRequest counted)
      throws IOException {
    // The counts cover only what the caller may see, decided on the whole lineage they count.
    LineageVisibility visibility =
        wholeLineagePermissionFilter.visibilityOf(securityContext, subjectContext, counted);
    return Entity.getSearchRepository().getLineagePaginationInfo(counted, visibility);
  }

  @GET
  @Path("/exportByEntityCountAsync")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(
      operationId = "exportLineageByEntityCount",
      summary = "Export lineage by entity count",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "export response",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = CSVExportResponse.class)))
      })
  public Response exportLineageByEntityCountAsync(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "fqn", required = true) @QueryParam("fqn") String fqn,
      @Parameter(description = "Direction of lineage traversal", required = true)
          @QueryParam("direction")
          @Valid
          LineageDirection direction,
      @Parameter(description = "Starting offset for pagination (0-based)")
          @QueryParam("from")
          @DefaultValue("0")
          @Min(0)
          int from,
      @Parameter(description = "Number of entities to return in this page")
          @QueryParam("size")
          @DefaultValue("10000")
          int size,
      @Parameter(
              description = "Filter entities by specific node depth level (optional)",
              required = true)
          @QueryParam("nodeDepth")
          Integer nodeDepth,
      @Parameter(description = "Maximum depth to traverse in the specified direction")
          @QueryParam("maxDepth")
          @DefaultValue("10000")
          int maxDepth,
      @Parameter(description = "Maximum upstream depth to compute pagination info for")
          @QueryParam("upstreamDepth")
          Integer upstreamDepth,
      @Parameter(description = "Maximum downstream depth to compute pagination info for")
          @QueryParam("downstreamDepth")
          Integer downstreamDepth,
      @Parameter(
              description =
                  "Elasticsearch query that will be combined with the query_string query generator from the `query` argument")
          @QueryParam("query_filter")
          String queryFilter,
      @Parameter(description = "Filter documents by deleted param. By default deleted is false")
          @QueryParam("includeDeleted")
          @DefaultValue("false")
          boolean deleted,
      @Parameter(description = "entity type") @QueryParam("entityType") String entityType,
      @Parameter(description = "Source Fields to Include", schema = @Schema(type = "string"))
          @QueryParam("fields")
          @DefaultValue("*")
          String includeSourceFields,
      @Parameter(
              description =
                  "Filter lineage edges by observed time window (epoch millis). Inclusive lower bound; matched via range overlap on edge createdAt/updatedAt.")
          @QueryParam("startTime")
          Long startTime,
      @Parameter(
              description =
                  "Filter lineage edges by observed time window (epoch millis). Inclusive upper bound; matched via range overlap on edge createdAt/updatedAt.")
          @QueryParam("endTime")
          Long endTime)
      throws IOException {
    EntityReference root = authorizeLineageRoot(securityContext, entityType, fqn);
    validateTemporalBounds(startTime, endTime);
    CsvAsyncJobArgs.LineageExportArgs args =
        new CsvAsyncJobArgs.LineageExportArgs()
            .setByEntityCount(true)
            .setFqn(fqn)
            .setEntityType(root.getType())
            .setQueryFilter(queryFilter)
            .setDeleted(deleted)
            .setStartTime(startTime)
            .setEndTime(endTime)
            .setDirection(direction)
            .setFrom(from)
            .setSize(size)
            .setNodeDepth(nodeDepth)
            .setMaxDepth(maxDepth)
            .setIncludeSourceFields(includeSourceFields);
    return acceptLineageExportJob(securityContext, args);
  }

  @GET
  @Path("/getLineageByEntityCount")
  @Operation(
      operationId = "getLineageByEntityCount",
      summary = "Get lineage with entity count based pagination",
      description =
          "Get lineage entities with pagination support, optionally filtered by node depth",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "lineage response",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchLineageResult.class)))
      })
  public SearchLineageResult getLineageByEntityCount(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "fqn", required = true) @QueryParam("fqn") String fqn,
      @Parameter(description = "Direction of lineage traversal", required = true)
          @QueryParam("direction")
          @Valid
          LineageDirection direction,
      @Parameter(description = "Starting offset for pagination (0-based)")
          @QueryParam("from")
          @DefaultValue("0")
          @Min(0)
          int from,
      @Parameter(description = "Number of entities to return in this page")
          @QueryParam("size")
          @DefaultValue("10000")
          int size,
      @Parameter(
              description = "Filter entities by specific node depth level (optional)",
              required = true)
          @QueryParam("nodeDepth")
          Integer nodeDepth,
      @Parameter(description = "Maximum depth to traverse in the specified direction")
          @QueryParam("maxDepth")
          @DefaultValue("10000")
          int maxDepth,
      @Parameter(description = "Maximum upstream depth to use when calculating pagination info")
          @QueryParam("upstreamDepth")
          @DefaultValue("10000")
          int upstreamDepth,
      @Parameter(description = "Maximum downstream depth to use when calculating pagination info")
          @QueryParam("downstreamDepth")
          @DefaultValue("10000")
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
      @Parameter(description = "entity type") @QueryParam("entityType") String entityType,
      @Parameter(description = "Source Fields to Include", schema = @Schema(type = "string"))
          @QueryParam("fields")
          @DefaultValue("*")
          String includeSourceFields,
      @Parameter(
              description =
                  "Column-level lineage filter. Supports filtering by column names, tags, or glossary terms (e.g., 'columnName:customer_id', 'tag:PII', 'glossary:BusinessTerm')")
          @QueryParam("column_filter")
          String columnFilter,
      @Parameter(
              description =
                  "When true, preserves all nodes in the path to filtered results. When false, only returns nodes matching the filter. Default is false.")
          @QueryParam("preserve_paths")
          @DefaultValue("false")
          Boolean preservePaths,
      @Parameter(
              description =
                  "When true, includes pagination totals and depth counts in the entity-count response.")
          @QueryParam("include_pagination_info")
          @DefaultValue("false")
          Boolean includePaginationInfo,
      @Parameter(
              description =
                  "Filter lineage edges by observed time window (epoch millis). Inclusive lower bound; matched via range overlap on edge createdAt/updatedAt.")
          @QueryParam("startTime")
          Long startTime,
      @Parameter(
              description =
                  "Filter lineage edges by observed time window (epoch millis). Inclusive upper bound; matched via range overlap on edge createdAt/updatedAt.")
          @QueryParam("endTime")
          Long endTime)
      throws IOException {
    EntityReference root = authorizeLineageRoot(securityContext, entityType, fqn);
    validateTemporalBounds(startTime, endTime);
    if (nullOrEmpty(direction)) {
      throw new IllegalArgumentException("Lineage Direction is required.");
    }
    SubjectContext subjectContext = getSubjectContext(securityContext);
    EntityCountLineageRequest request =
        new EntityCountLineageRequest()
            .withFqn(fqn)
            .withEntityType(root.getType())
            .withRootId(root.getId())
            .withDirection(direction)
            .withFrom(from)
            .withSize(size)
            .withNodeDepth(nodeDepth)
            .withMaxDepth(maxDepth)
            .withUpstreamDepth(upstreamDepth)
            .withDownstreamDepth(downstreamDepth)
            .withQueryFilter(queryFilter)
            .withIncludeDeleted(deleted)
            .withIsConnectedVia(isConnectedVia(root.getType()))
            .withIncludeSourceFields(getRequiredLineageFields(includeSourceFields))
            .withColumnFilter(columnFilter)
            .withPreservePaths(preservePaths)
            .withIncludePaginationInfo(includePaginationInfo)
            .withStartTime(startTime)
            .withEndTime(endTime);
    final Optional<SearchLineageResult> answer =
        LineageGraphs.ask(subjectContext, graphs -> graphs.page(request));
    return answer.isPresent()
        ? answer.get()
        : pageInSearch(securityContext, subjectContext, request);
  }

  private SearchLineageResult pageInSearch(
      SecurityContext securityContext,
      SubjectContext subjectContext,
      EntityCountLineageRequest request)
      throws IOException {
    // The page is cut from, and its counts taken over, only what the caller may see of the whole
    // lineage the counts cover.
    LineageVisibility visibility =
        wholeLineagePermissionFilter.visibilityOf(securityContext, subjectContext, request);
    SearchLineageResult page =
        Entity.getSearchRepository()
            .searchLineageByEntityCount(request, subjectContext, visibility);
    return wholeLineagePermissionFilter.filterPage(
        securityContext, subjectContext, page, request, visibility);
  }

  @PUT
  @Operation(
      operationId = "addLineageEdge",
      summary = "Add a lineage edge",
      description =
          "Add a lineage edge with from entity as upstream node and to entity as downstream node.",
      responses = {
        @ApiResponse(responseCode = "200"),
        @ApiResponse(responseCode = "404", description = "Entity for instance {id} is not found")
      })
  public Response addLineage(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid AddLineage addLineage) {
    EntitiesEdge edge = addLineage.getEdge();
    LineageEdgeAccess.authorizeEdge(
        authorizer, securityContext, edge, MetadataOperation.EDIT_LINEAGE);
    dao.putLineage(
        addLineage, securityContext.getUserPrincipal().getName(), pipelineCheck(securityContext));
    return Response.status(Status.OK).build();
  }

  @PUT
  @Path("/bulk")
  @Operation(
      operationId = "addLineageEdges",
      summary = "Add several lineage edges",
      description =
          "Add several lineage edges, each accepted or rejected on its own. With a replace scope, "
              + "edges the source reported into the target before and leaves out here are removed; "
              + "an edge that is rejected keeps what is stored for it.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "What was stored, and the rejected edges with the reason for each",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BulkOperationResult.class))),
        @ApiResponse(responseCode = "403", description = "The scope's target may not be edited"),
        @ApiResponse(responseCode = "404", description = "The scope's target is not found")
      })
  public BulkOperationResult addLineageInBulk(
      @Context final SecurityContext securityContext, @Valid final BulkLineageRequest batch) {
    return new BulkLineageWriter(dao)
        .write(
            batch,
            new BulkLineageWriter.Caller(
                securityContext.getUserPrincipal().getName(),
                edge ->
                    LineageEdgeAccess.authorizeEdge(
                        authorizer, securityContext, edge, MetadataOperation.EDIT_LINEAGE),
                pipelineCheck(securityContext),
                target ->
                    authorizeLineageReference(
                        securityContext, target.getType(), target.getId(), Include.ALL)));
  }

  @PUT
  @Path("/{fromEntity}/name/{fromFQN}/{toEntity}/name/{toFQN}")
  @Operation(
      operationId = "addLineageEdgeByName",
      summary = "Add a lineage edge by entity FQNs",
      description =
          "Add a lineage edge with from entity as upstream node and to entity as downstream node.",
      responses = {
        @ApiResponse(responseCode = "200"),
        @ApiResponse(responseCode = "404", description = "Entity for instance {fqn} is not found")
      })
  public Response addLineageByName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Entity type of upstream entity of the edge",
              required = true,
              schema = @Schema(type = "string", example = "table, report, metrics, or dashboard"))
          @PathParam("fromEntity")
          String fromEntity,
      @Parameter(description = "Entity FQN", required = true, schema = @Schema(type = "string"))
          @PathParam("fromFQN")
          String fromFQN,
      @Parameter(
              description = "Entity type for downstream entity of the edge",
              required = true,
              schema = @Schema(type = "string", example = "table, report, metrics, or dashboard"))
          @PathParam("toEntity")
          String toEntity,
      @Parameter(description = "Entity FQN", required = true, schema = @Schema(type = "string"))
          @PathParam("toFQN")
          String toFQN,
      @Valid LineageDetails lineageDetails) {
    ResolvedEdge edge =
        edgeAccess.resolveAndAuthorizeEdge(
            securityContext,
            new LineageEnd(fromEntity, fromFQN, Include.NON_DELETED),
            new LineageEnd(toEntity, toFQN, Include.NON_DELETED),
            MetadataOperation.EDIT_LINEAGE);
    dao.putLineage(
        new AddLineage()
            .withEdge(
                new EntitiesEdge()
                    .withFromEntity(edge.from())
                    .withToEntity(edge.to())
                    .withLineageDetails(lineageDetails)),
        securityContext.getUserPrincipal().getName(),
        pipelineCheck(securityContext));
    return Response.status(Status.OK).build();
  }

  @POST
  @Path("/hydrate")
  @Operation(
      operationId = "hydrateLineageEntities",
      summary = "Batch-hydrate lineage nodes into full entity objects",
      description =
          "Replaces N per-node entity GETs with a single round-trip. Accepts a list of "
              + "(type, id) pairs of lineage data assets (tables, topics, dashboards, pipelines, "
              + "...); returns hydrated entities grouped by entityType. Each entity is authorized "
              + "individually with the view operations its requested fields need — entities the "
              + "caller cannot read are silently dropped from the response (rather than failing "
              + "the whole batch). Other entity types, such as services and users, are refused.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Hydrated entities grouped by entityType",
            content = @Content(mediaType = "application/json")),
        @ApiResponse(
            responseCode = "400",
            description =
                "Request body is missing or empty, or names a type that is not a lineage data asset")
      })
  public HydrateLineageResponse hydrateLineageEntities(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid HydrateLineageRequest request) {
    return hydrator.hydrate(uriInfo, securityContext, request);
  }

  @POST
  @Path("/aggregate")
  @Operation(
      operationId = "aggregateLineage",
      summary = "Aggregate a field over an entity's lineage",
      description =
          "Runs a field aggregation over every entity in the lineage of `fqn` within the given "
              + "depths, not only the entities a lineage page has loaded. The lineage graph uses it "
              + "to list the values its filters can take. The response has the shape of "
              + "`POST /v1/search/aggregate`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description =
                "Aggregation over the lineage's entities, in the shape of `POST /v1/search/aggregate`",
            content = @Content(mediaType = "application/json"))
      })
  public Response aggregateLineage(
      @Context SecurityContext securityContext, @Valid LineageAggregationRequest request)
      throws IOException {
    EntityReference root =
        authorizeLineageRoot(securityContext, request.getType(), request.getFqn());
    validateTemporalBounds(request.getStartTime(), request.getEndTime());
    SubjectContext subjectContext = getSubjectContext(securityContext);
    SearchAccessDecision decision = SearchAccessDecision.capture();
    AggregationRequest aggregation =
        SearchRepository.scopeAggregationToLineage(
            request.getAggregation(),
            lineageToAggregate(securityContext, subjectContext, request, root));
    // Bucket top hits return node documents, whose upstream lineage follows the caller's access.
    return SearchHitLineageFilter.filter(
        TestCaseSearchMasker.maskAggregation(
            aggregation,
            authorizer,
            securityContext,
            new TestCaseSearchMasker.AggregationContext(
                Entity.getSearchRepository(), subjectContext)),
        authorizer,
        securityContext,
        subjectContext,
        decision);
  }

  private SearchLineageResult lineageToAggregate(
      final SecurityContext securityContext,
      final SubjectContext subjectContext,
      final LineageAggregationRequest request,
      final EntityReference root)
      throws IOException {
    final boolean connectedVia = isConnectedVia(root.getType());
    final SearchLineageRequest whole =
        SearchRepository.lineageToAggregateRequest(request, root, connectedVia);
    final Optional<SearchLineageResult> answer =
        LineageGraphs.ask(
            subjectContext, graphs -> graphs.whole(whole, whole.getIncludeSourceFields()));
    return answer.isPresent()
        ? answer.get()
        : wholeLineagePermissionFilter.filter(
            securityContext,
            subjectContext,
            Entity.getSearchRepository()
                .lineageToAggregate(request, root, connectedVia, subjectContext),
            request.getFqn());
  }

  @GET
  @Path("/getLineageEdge/{fromId}/{toId}")
  @Operation(
      operationId = "getLineageEdge",
      summary = "Get  a lineage edge",
      description =
          "Get a lineage edge with from entity as upstream node and to entity as downstream node.",
      responses = {
        @ApiResponse(responseCode = "200"),
        @ApiResponse(
            responseCode = "404",
            description = "Entity for instance {fromId} is not found")
      })
  public Response getLineageEdge(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Entity FQN", required = true, schema = @Schema(type = "string"))
          @PathParam("fromId")
          UUID fromId,
      @Parameter(description = "Entity FQN", required = true, schema = @Schema(type = "string"))
          @PathParam("toId")
          UUID toId,
      @Parameter(
              description =
                  "`facts` adds what each source says about the edge, the one it is shown with first",
              schema = @Schema(type = "string", example = "facts"))
          @QueryParam("fields")
          String fields) {
    EntitiesEdge stored = dao.getStoredEdge(fromId, toId);
    LineageEdgeAccess.authorizeEdge(
        authorizer, securityContext, stored, MetadataOperation.VIEW_BASIC);
    return FIELD_FACTS.equals(fields)
        ? dao.getLineageEdgeWithFacts(stored, getSubjectContext(securityContext))
        : dao.getLineageEdge(stored);
  }

  @GET
  @Path("/getLineageEdge/{fromEntity}/name/{fromFQN}/{toEntity}/name/{toFQN}")
  @Operation(
      operationId = "getLineageEdgeByName",
      summary = "Get a lineage edge by entity FQNs",
      description =
          "Get a lineage edge with from entity as upstream node and to entity as downstream node.",
      responses = {
        @ApiResponse(responseCode = "200"),
        @ApiResponse(
            responseCode = "404",
            description = "Entity for instance {fromFQN} is not found")
      })
  public Response getLineageEdgeByName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Entity type of upstream entity of the edge",
              required = true,
              schema = @Schema(type = "string", example = "table, report, metrics, or dashboard"))
          @PathParam("fromEntity")
          String fromEntity,
      @Parameter(description = "Entity FQN", required = true, schema = @Schema(type = "string"))
          @PathParam("fromFQN")
          String fromFQN,
      @Parameter(
              description = "Entity type for downstream entity of the edge",
              required = true,
              schema = @Schema(type = "string", example = "table, report, metrics, or dashboard"))
          @PathParam("toEntity")
          String toEntity,
      @Parameter(description = "Entity FQN", required = true, schema = @Schema(type = "string"))
          @PathParam("toFQN")
          String toFQN) {
    ResolvedEdge edge =
        edgeAccess.resolveAndAuthorizeEdge(
            securityContext,
            new LineageEnd(fromEntity, fromFQN, Include.NON_DELETED),
            new LineageEnd(toEntity, toFQN, Include.NON_DELETED),
            MetadataOperation.VIEW_BASIC);
    return dao.getLineageEdge(edge.from().getId(), edge.to().getId());
  }

  @PATCH
  @Path("/{fromEntity}/{fromId}/{toEntity}/{toId}")
  @Operation(
      operationId = "patchLineageEdge",
      summary = "Patch a lineage edge",
      description =
          "Patch a lineage edge with from entity as upstream node and to entity as downstream node.",
      responses = {
        @ApiResponse(responseCode = "200"),
        @ApiResponse(
            responseCode = "404",
            description = "Entity for instance {fromId} is not found")
      })
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response patchLineageEdge(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Entity type of upstream entity of the edge",
              required = true,
              schema = @Schema(type = "string", example = "table, report, metrics, or dashboard"))
          @PathParam("fromEntity")
          String fromEntity,
      @Parameter(description = "Entity id", required = true, schema = @Schema(type = "string"))
          @PathParam("fromId")
          UUID fromId,
      @Parameter(
              description = "Entity type for downstream entity of the edge",
              required = true,
              schema = @Schema(type = "string", example = "table, report, metrics, or dashboard"))
          @PathParam("toEntity")
          String toEntity,
      @Parameter(description = "Entity id", required = true, schema = @Schema(type = "string"))
          @PathParam("toId")
          UUID toId,
      @RequestBody(
              description = "JsonPatch with array of operations",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_PATCH_JSON,
                      examples = {
                        @ExampleObject("[{op:remove, path:/a},{op:add, path: /b, value: val}]")
                      }))
          JsonPatch patch) {
    LineageEdgeAccess.authorizeEdge(
        authorizer,
        securityContext,
        edgeBetween(fromEntity, fromId, toEntity, toId),
        MetadataOperation.EDIT_LINEAGE);
    return dao.patchLineageEdge(
        fromEntity,
        fromId,
        toEntity,
        toId,
        patch,
        securityContext.getUserPrincipal().getName(),
        pipelineCheck(securityContext));
  }

  @PATCH
  @Path("/{fromEntity}/name/{fromFQN}/{toEntity}/name/{toFQN}")
  @Operation(
      operationId = "patchLineageEdgeByName",
      summary = "Patch a lineage edge by FQNs",
      description =
          "Patch a lineage edge with from entity as upstream node and to entity as downstream node.",
      responses = {
        @ApiResponse(responseCode = "200"),
        @ApiResponse(
            responseCode = "404",
            description = "Entity for instance {fromFQN} is not found")
      })
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response patchLineageEdgeByName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Entity type of upstream entity of the edge",
              required = true,
              schema = @Schema(type = "string", example = "table, report, metrics, or dashboard"))
          @PathParam("fromEntity")
          String fromEntity,
      @Parameter(description = "Entity FQN", required = true, schema = @Schema(type = "string"))
          @PathParam("fromFQN")
          String fromFQN,
      @Parameter(
              description = "Entity type for downstream entity of the edge",
              required = true,
              schema = @Schema(type = "string", example = "table, report, metrics, or dashboard"))
          @PathParam("toEntity")
          String toEntity,
      @Parameter(description = "Entity FQN", required = true, schema = @Schema(type = "string"))
          @PathParam("toFQN")
          String toFQN,
      @RequestBody(
              description = "JsonPatch with array of operations",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_PATCH_JSON,
                      examples = {
                        @ExampleObject("[{op:remove, path:/a},{op:add, path: /b, value: val}]")
                      }))
          JsonPatch patch) {
    ResolvedEdge edge =
        edgeAccess.resolveAndAuthorizeEdge(
            securityContext,
            new LineageEnd(fromEntity, fromFQN, Include.NON_DELETED),
            new LineageEnd(toEntity, toFQN, Include.NON_DELETED),
            MetadataOperation.EDIT_LINEAGE);
    return dao.patchLineageEdge(
        edge.from().getType(),
        edge.from().getId(),
        edge.to().getType(),
        edge.to().getId(),
        patch,
        securityContext.getUserPrincipal().getName(),
        pipelineCheck(securityContext));
  }

  @DELETE
  @Path("/{fromEntity}/{fromId}/{toEntity}/{toId}")
  @Operation(
      operationId = "deleteLineageEdge",
      summary = "Delete a lineage edge",
      description =
          "Delete a lineage edge with from entity as upstream node and to entity as downstream node.",
      responses = {
        @ApiResponse(responseCode = "200"),
        @ApiResponse(
            responseCode = "404",
            description = "Entity for instance {fromId} is not found")
      })
  public Response deleteLineage(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Entity type of upstream entity of the edge",
              required = true,
              schema = @Schema(type = "string", example = "table, report, metrics, or dashboard"))
          @PathParam("fromEntity")
          String fromEntity,
      @Parameter(description = "Entity id", required = true, schema = @Schema(type = "string"))
          @PathParam("fromId")
          String fromId,
      @Parameter(
              description = "Entity type for downstream entity of the edge",
              required = true,
              schema = @Schema(type = "string", example = "table, report, metrics, or dashboard"))
          @PathParam("toEntity")
          String toEntity,
      @Parameter(description = "Entity id", required = true, schema = @Schema(type = "string"))
          @PathParam("toId")
          String toId) {
    LineageEdgeAccess.authorizeEdge(
        authorizer,
        securityContext,
        edgeBetween(fromEntity, UUID.fromString(fromId), toEntity, UUID.fromString(toId)),
        MetadataOperation.EDIT_LINEAGE);

    return deletionResponse(
        dao.deleteLineage(
            fromEntity, fromId, toEntity, toId, securityContext.getUserPrincipal().getName()));
  }

  @DELETE
  @Path("/{fromEntity}/name/{fromFQN}/{toEntity}/name/{toFQN}")
  @Operation(
      operationId = "deleteLineageEdgeByName",
      summary = "Delete a lineage edge by FQNs",
      description =
          "Delete a lineage edge with from entity as upstream node and to entity as downstream node.",
      responses = {
        @ApiResponse(responseCode = "200"),
        @ApiResponse(
            responseCode = "404",
            description = "Entity for instance {fromFQN} is not found")
      })
  public Response deleteLineageByName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Entity type of upstream entity of the edge",
              required = true,
              schema = @Schema(type = "string", example = "table, report, metrics, or dashboard"))
          @PathParam("fromEntity")
          String fromEntity,
      @Parameter(description = "Entity FQN", required = true, schema = @Schema(type = "string"))
          @PathParam("fromFQN")
          String fromFQN,
      @Parameter(
              description = "Entity type for downstream entity of the edge",
              required = true,
              schema = @Schema(type = "string", example = "table, report, metrics, or dashboard"))
          @PathParam("toEntity")
          String toEntity,
      @Parameter(description = "Entity FQN", required = true, schema = @Schema(type = "string"))
          @PathParam("toFQN")
          String toFQN) {
    ResolvedEdge edge =
        edgeAccess.resolveAndAuthorizeInTurn(
            securityContext,
            new LineageEnd(fromEntity, fromFQN, Include.ALL),
            new LineageEnd(toEntity, toFQN, Include.ALL),
            MetadataOperation.EDIT_LINEAGE);
    return deletionResponse(
        dao.deleteLineage(
            edge.from().getType(),
            edge.from().getId().toString(),
            edge.to().getType(),
            edge.to().getId().toString(),
            securityContext.getUserPrincipal().getName()));
  }

  @DELETE
  @Path("/{entityType}/{entityId}/type/{lineageSource}")
  @Operation(
      operationId = "deleteLineageEdgeByType",
      summary = "Delete a lineage edge by Type",
      description =
          "Delete a lineage edge with from entity as upstream node and to entity as downstream node by source of lineage",
      responses = {
        @ApiResponse(responseCode = "200"),
        @ApiResponse(
            responseCode = "404",
            description = "Entity for instance {entityFQN} is not found")
      })
  public Response deleteLineageByType(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Entity type of upstream entity of the edge",
              required = true,
              schema = @Schema(type = "string", example = "table, report, metrics, or dashboard"))
          @PathParam("entityType")
          String entityType,
      @Parameter(description = "Entity ID", required = true, schema = @Schema(type = "string"))
          @PathParam("entityId")
          UUID entityId,
      @Parameter(
              description = "Lineage Type",
              required = true,
              schema = @Schema(type = "string", example = "ViewLineage"))
          @PathParam("lineageSource")
          String lineageSource) {
    authorizeLineageReference(securityContext, entityType, entityId, Include.ALL);
    dao.deleteLineageBySource(
        entityId, entityType, lineageSource, securityContext.getUserPrincipal().getName());
    return Response.status(Status.OK).build();
  }

  @DELETE
  @Path("/source/name/{entityType}/{entityFQN}/type/{lineageSource}")
  @Operation(
      operationId = "deleteLineageEdgeByTypeAndName",
      summary = "Delete lineage edges by type and entity FQN",
      description =
          "Delete lineage edges for an entity by source of lineage using the entity fully qualified name",
      responses = {
        @ApiResponse(responseCode = "200"),
        @ApiResponse(
            responseCode = "404",
            description = "Entity for instance {entityFQN} is not found")
      })
  public Response deleteLineageByTypeAndName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Entity type",
              required = true,
              schema = @Schema(type = "string", example = "table, report, metrics, or dashboard"))
          @PathParam("entityType")
          String entityType,
      @Parameter(description = "Entity FQN", required = true, schema = @Schema(type = "string"))
          @PathParam("entityFQN")
          String entityFQN,
      @Parameter(
              description = "Lineage Type",
              required = true,
              schema = @Schema(type = "string", example = "ViewLineage"))
          @PathParam("lineageSource")
          String lineageSource) {
    EntityReference end =
        edgeAccess.resolveAndAuthorize(
            securityContext,
            new LineageEnd(entityType, entityFQN, Include.ALL),
            MetadataOperation.EDIT_LINEAGE);
    dao.deleteLineageBySource(
        end.getId(), end.getType(), lineageSource, securityContext.getUserPrincipal().getName());
    return Response.status(Status.OK).build();
  }

  private static Response deletionResponse(boolean deleted) {
    return deleted
        ? Response.status(Status.OK).build()
        : Response.status(NOT_FOUND)
            .entity(new ErrorMessage(NOT_FOUND.getStatusCode(), "Lineage edge not found"))
            .build();
  }

  private EntityLineage addHref(UriInfo uriInfo, EntityLineage lineage) {
    Entity.withHref(uriInfo, lineage.getEntity());
    Entity.withHref(uriInfo, lineage.getNodes());
    return lineage;
  }
}
