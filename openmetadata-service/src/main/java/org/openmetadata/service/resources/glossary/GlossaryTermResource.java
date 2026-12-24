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
import static org.openmetadata.service.Entity.ADMIN_USER_NAME;
import static org.openmetadata.service.Entity.GLOSSARY;
import static org.openmetadata.service.Entity.GLOSSARY_TERM;

import io.swagger.v3.oas.annotations.ExternalDocumentation;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.AddGlossaryToAssetsRequest;
import org.openmetadata.schema.api.ValidateGlossaryTagsRequest;
import org.openmetadata.schema.api.VoteRequest;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.GlossaryTermMoveCheck;
import org.openmetadata.schema.api.data.GlossaryTermPropertyImpact;
import org.openmetadata.schema.api.data.GlossaryTermRelationGraph;
import org.openmetadata.schema.api.data.LoadGlossary;
import org.openmetadata.schema.api.data.MoveGlossaryTermRequest;
import org.openmetadata.schema.api.data.OntologyDataGraph;
import org.openmetadata.schema.api.data.OntologySummary;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.api.data.UpdateTermRelation;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.type.BulkCreateConflictPolicy;
import org.openmetadata.schema.type.BulkCreateResult;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.ProviderType;
import org.openmetadata.schema.type.RelationshipTypeUsage;
import org.openmetadata.schema.type.TermRelation;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.ResourceRegistry;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.glossary.GlossaryTermPropertyPermissions;
import org.openmetadata.service.glossary.GlossaryTermPropertyVisibility;
import org.openmetadata.service.governance.approval.ApprovalGate;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.GlossaryRepository;
import org.openmetadata.service.jdbi3.GlossaryTermPendingLabels;
import org.openmetadata.service.jdbi3.GlossaryTermRepository;
import org.openmetadata.service.jdbi3.GlossaryTermRepository.GraphLimits;
import org.openmetadata.service.jdbi3.GlossaryTermRepository.MovePlan;
import org.openmetadata.service.jdbi3.GlossaryTermRepository.RelationPageRequest;
import org.openmetadata.service.jdbi3.GlossaryTermRepository.TermSearch;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.security.AuthRequest;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.AuthorizationLogic;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.PatchRequester;
import org.openmetadata.service.security.listaccess.CallerScope;
import org.openmetadata.service.security.policyevaluator.CreateResourceContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.seeding.SeedDataGate;
import org.openmetadata.service.util.AsyncService;
import org.openmetadata.service.util.AsyncService.DatabaseOperation;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.MoveGlossaryTermResponse;
import org.openmetadata.service.util.RestUtil;
import org.openmetadata.service.util.WebsocketNotificationHandler;

@Slf4j
@Path("/v1/glossaryTerms")
@Tag(
    name = "Glossaries",
    description = "A `Glossary` is collection of hierarchical `GlossaryTerms`.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(
    name = "glossaryTerms",
    order = 7) // Initialized after Glossary, Classification, and Tags
public class GlossaryTermResource extends EntityResource<GlossaryTerm, GlossaryTermRepository> {
  private final GlossaryTermMapper mapper = new GlossaryTermMapper();
  private final GlossaryMapper glossaryMapper = new GlossaryMapper();
  private final GlossaryTermPropertyVisibility propertyVisibility;
  public static final String COLLECTION_PATH = "/v1/glossaryTerms/";
  static final String FIELDS =
      "children,relatedTerms,reviewers,owners,tags,usageCount,domains,extension,childrenCount,"
          + "propertyDefinitions,propertyValues,effectiveProperties";
  // 100 keeps the query-string-encoded ids list (~37 chars per UUID +
  // separators) well below Jetty's default 8 KB request-header limit
  // and matches the client's BATCH_SIZE in useOntologyExplorer.ts.
  private static final int MAX_BATCH_BY_IDS = 100;

  @Override
  public GlossaryTerm addHref(UriInfo uriInfo, GlossaryTerm term) {
    super.addHref(uriInfo, term);
    Entity.withHref(uriInfo, term.getGlossary());
    Entity.withHref(uriInfo, term.getParent());
    if (term.getRelatedTerms() != null) {
      for (TermRelation tr : term.getRelatedTerms()) {
        Entity.withHref(uriInfo, tr.getTerm());
      }
    }
    return term;
  }

  public GlossaryTermResource(Authorizer authorizer, Limits limits) {
    super(Entity.GLOSSARY_TERM, authorizer, limits);
    propertyVisibility = new GlossaryTermPropertyVisibility(repository, authorizer);
    // The operation of a task that edits the values. A patch does not read this mapping: the
    // repository authorizes the properties by what the patch changes in them.
    ResourceRegistry.mapEntityFieldOperation(
        Entity.GLOSSARY_TERM, "propertyValues", MetadataOperation.EDIT_PROPERTY_VALUES);
  }

  @Override
  protected List<MetadataOperation> getEntitySpecificOperations() {
    addViewOperation(
        "children,relatedTerms,reviewers,usageCount,"
            + "propertyDefinitions,propertyValues,effectiveProperties",
        MetadataOperation.VIEW_BASIC);
    return List.of(
        MetadataOperation.CREATE_PROPERTY,
        MetadataOperation.EDIT_PROPERTY,
        MetadataOperation.DELETE_PROPERTY,
        MetadataOperation.EDIT_PROPERTY_VALUES);
  }

  /**
   * A definition needs CreateProperty on the term that declares it, as Create is checked. A PUT of
   * an existing term needs EditAll, and also the operations of its diff, so an explicit deny of one
   * of them still refuses it.
   */
  @Override
  protected void authorizeCreateOrUpdate(
      SecurityContext securityContext, GlossaryTerm entity, GlossaryTerm stored) {
    if (stored == null) {
      authorizePropertiesOfNewTerm(securityContext, entity);
    } else if (entity.getPropertyDefinitions() != null || entity.getPropertyValues() != null) {
      authorizePropertiesOfPut(securityContext, entity, stored.getId());
    }
  }

  private void authorizePropertiesOfNewTerm(SecurityContext securityContext, GlossaryTerm entity) {
    if (!nullOrEmpty(entity.getPropertyDefinitions())) {
      authorizer.authorize(
          securityContext,
          new OperationContext(entityType, MetadataOperation.CREATE_PROPERTY),
          new CreateResourceContext<>(entityType, entity));
    }
  }

  private void authorizePropertiesOfPut(
      SecurityContext securityContext, GlossaryTerm sent, UUID storedId) {
    boolean bot = DefaultAuthorizer.getSubjectContext(securityContext).isBot();
    GlossaryTerm current =
        repository.get(
            null,
            storedId,
            repository.getFields("propertyDefinitions,propertyValues"),
            Include.ALL,
            false);
    Set<MetadataOperation> operations =
        new LinkedHashSet<>(
            GlossaryTermPropertyPermissions.definitionOperations(
                current.getPropertyDefinitions(),
                GlossaryTermPropertyPermissions.afterPut(
                    current.getPropertyDefinitions(), sent.getPropertyDefinitions(), bot)));
    if (GlossaryTermPropertyPermissions.changesValues(
        current.getPropertyValues(),
        GlossaryTermPropertyPermissions.valuesAfterPut(
            current.getPropertyValues(), sent.getPropertyValues(), bot))) {
      operations.add(MetadataOperation.EDIT_PROPERTY_VALUES);
    }
    if (!operations.isEmpty()) {
      authorizer.authorize(
          securityContext,
          new OperationContext(entityType, operations.toArray(new MetadataOperation[0])),
          getResourceContextById(storedId));
    }
  }

  // The change descriptions come with every read, whatever fields it asks for.
  @Override
  protected void retainViewableValues(
      SecurityContext securityContext, Fields fields, List<GlossaryTerm> terms) {
    propertyVisibility.retainViewable(securityContext, terms);
  }

  @Override
  protected GlossaryTerm viewableValues(SecurityContext securityContext, GlossaryTerm term) {
    return propertyVisibility.viewableCopy(
        securityContext, repository.withEffectiveProperties(term));
  }

  @Override
  protected void keepHiddenValues(
      SecurityContext securityContext, GlossaryTerm sent, GlossaryTerm stored) {
    propertyVisibility.keepHidden(securityContext, sent, stored.getId());
  }

  /** A stored version holds the reference values and their changes as a read of the term does. */
  @Override
  protected Optional<UnaryOperator<GlossaryTerm>> snapshotRedaction(
      SecurityContext securityContext) {
    return propertyVisibility.snapshotRedaction(securityContext);
  }

  public static class GlossaryTermList extends ResultList<GlossaryTerm> {
    /* Required for serde */
  }

  @Override
  public void initialize(OpenMetadataApplicationConfig config) throws IOException {
    if (!SeedDataGate.getInstance().shouldSeed()) {
      return;
    }
    super.initialize(config);
    // Load glossaries provided by OpenMetadata
    GlossaryRepository glossaryRepository =
        (GlossaryRepository) Entity.getEntityRepository(GLOSSARY);
    List<LoadGlossary> loadGlossaries =
        EntityRepository.getEntitiesFromSeedData(
            GLOSSARY, ".*json/data/glossary/.*Glossary\\.json$", LoadGlossary.class);
    for (LoadGlossary loadGlossary : loadGlossaries) {
      Glossary glossary =
          glossaryMapper.createToEntity(loadGlossary.getCreateGlossary(), ADMIN_USER_NAME);
      glossary.setFullyQualifiedName(glossary.getName());
      glossaryRepository.initializeEntity(glossary);

      List<GlossaryTerm> termsToCreate = new ArrayList<>();
      for (CreateGlossaryTerm createTerm : loadGlossary.getCreateTerms()) {
        createTerm.withGlossary(glossary.getName());
        createTerm.withProvider(glossary.getProvider());
        GlossaryTerm term = mapper.createToEntity(createTerm, ADMIN_USER_NAME);
        repository.setFullyQualifiedName(term); // FQN required for ordering tags based on hierarchy
        termsToCreate.add(term);
      }

      // Sort tags based on tag hierarchy
      EntityUtil.sortByFQN(termsToCreate);

      for (GlossaryTerm term : termsToCreate) {
        repository.initializeEntity(term);
      }
    }
  }

  @GET
  @Valid
  @Operation(
      operationId = "listGlossaryTerm",
      summary = "List glossary terms",
      description =
          "Get a list of glossary terms. Use `fields` parameter to get only necessary fields. "
              + " Use cursor-based pagination to limit the number "
              + "entries in the list using `limit` and `before` or `after` query params.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of glossary terms",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = GlossaryTermList.class)))
      })
  public ResultList<GlossaryTerm> list(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description =
                  "List glossary terms filtered by glossary identified by Id given in `glossary` parameter.",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("glossary")
          String glossaryIdParam,
      @Parameter(
              description =
                  "List glossary terms filtered by children of glossary term identified by Id given in "
                      + "`parent` parameter.",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("parent")
          UUID parentTermParam,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(
              description =
                  "Limit the number glossary terms returned. (1 to 1000000, default = 10)")
          @DefaultValue("10")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(value = 1000000, message = "must be less than or equal to 1000000")
          @QueryParam("limit")
          int limitParam,
      @Parameter(
              description = "Returns list of glossary terms before this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("before")
          String before,
      @Parameter(
              description = "Returns list of glossary terms after this cursor",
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
                  "List glossary terms filtered to retrieve the first level/immediate children of the glossary term "
                      + "`directChildrenOf` parameter.",
              schema = @Schema(type = "string"))
          @QueryParam("directChildrenOf")
          String parentTermFQNParam,
      @Parameter(
              description =
                  "Filter by entity status (comma-separated: Approved,Draft,In Review,Rejected,Deprecated,Unprocessed)")
          @QueryParam("entityStatus")
          String entityStatus) {
    RestUtil.validateCursors(before, after);
    Fields fields = getFields(fieldsParam);

    ResourceContextInterface glossaryResourceContext = new ResourceContext<>(GLOSSARY);
    OperationContext glossaryOperationContext =
        new OperationContext(GLOSSARY, getViewOperations(fields));
    OperationContext glossaryTermOperationContext =
        new OperationContext(entityType, getViewOperations(fields));
    ResourceContextInterface glossaryTermResourceContext = new ResourceContext<>(GLOSSARY_TERM);

    List<AuthRequest> authRequests =
        List.of(
            new AuthRequest(glossaryOperationContext, glossaryResourceContext),
            new AuthRequest(glossaryTermOperationContext, glossaryTermResourceContext));
    authorizer.authorizeRequests(securityContext, authRequests, AuthorizationLogic.ANY);

    // Filter by glossary
    String fqn = null;
    EntityReference glossary = null;
    if (glossaryIdParam != null) {
      glossary = repository.getGlossary(glossaryIdParam);
      fqn = glossary.getFullyQualifiedName();
    }

    // Filter by glossary parent term
    if (parentTermParam != null) {
      GlossaryTerm parentTerm =
          repository.get(null, parentTermParam, repository.getFields("parent"));
      fqn = parentTerm.getFullyQualifiedName();

      // Ensure parent glossary term belongs to the glossary
      if ((glossary != null) && (!parentTerm.getGlossary().getId().equals(glossary.getId()))) {
        throw new IllegalArgumentException(
            CatalogExceptionMessage.glossaryTermMismatch(
                parentTermParam.toString(), glossaryIdParam));
      }
    }
    ListFilter filter =
        new ListFilter(include)
            .addQueryParam("parent", fqn)
            .addQueryParam("directChildrenOf", parentTermFQNParam)
            .addQueryParam("entityStatus", entityStatus);
    // Only the navbar filter: this list never enforced domain access (terms are checked per
    // entity).
    UUID listGlossaryId = glossary == null ? null : glossary.getId();
    EntityUtil.addNavbarDomainFilter(
        securityContext,
        filter,
        Entity.GLOSSARY_TERM,
        () -> termListParent(parentTermParam, listGlossaryId, parentTermFQNParam));

    ResultList<GlossaryTerm> page =
        readableListPage(uriInfo, securityContext, fields, filter, limitParam, before, after);
    retainViewableReferences(securityContext, fields, page.getData());
    return addPermissions(uriInfo, securityContext, addHref(uriInfo, page));
  }

  @GET
  @Path("/search")
  @Operation(
      operationId = "searchGlossaryTerms",
      summary = "Search glossary terms with pagination",
      description =
          "Search glossary terms by name, display name, or description with server-side pagination. "
              + "This endpoint provides efficient search functionality for glossaries with large numbers of terms.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of matching glossary terms",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = GlossaryTermList.class)))
      })
  public ResultList<GlossaryTerm> searchGlossaryTerms(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Search query for term names, display names, or descriptions")
          @QueryParam("q")
          String query,
      @Parameter(description = "Filter by glossary ID") @QueryParam("glossary") UUID glossaryId,
      @Parameter(description = "Filter by glossary FQN") @QueryParam("glossaryFqn")
          String glossaryFqn,
      @Parameter(description = "Filter by parent term ID") @QueryParam("parent") UUID parentId,
      @Parameter(description = "Filter by parent term FQN") @QueryParam("parentFqn")
          String parentFqn,
      @Parameter(description = "Limit the number of terms returned (1 to 1000, default = 50)")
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
              description = "Fields requested in the returned terms",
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
                  "Filter by entity status (comma-separated: Approved,Draft,In Review,Rejected,Deprecated,Unprocessed)")
          @QueryParam("entityStatus")
          String entityStatus,
      @Parameter(
              description =
                  "Only terms from this provider, such as `automation` for the terms an AI agent proposed")
          @QueryParam("provider")
          String provider,
      @Parameter(description = "Leave out the terms from this provider")
          @QueryParam("excludeProvider")
          String excludeProvider) {

    Fields fields = getFields(fieldsParam);
    ResourceContextInterface glossaryResourceContext = new ResourceContext<>(GLOSSARY);
    OperationContext glossaryOperationContext =
        new OperationContext(GLOSSARY, getViewOperations(fields));
    OperationContext glossaryTermOperationContext =
        new OperationContext(entityType, getViewOperations(fields));
    ResourceContextInterface glossaryTermResourceContext = new ResourceContext<>(GLOSSARY_TERM);

    List<AuthRequest> authRequests =
        List.of(
            new AuthRequest(glossaryOperationContext, glossaryResourceContext),
            new AuthRequest(glossaryTermOperationContext, glossaryTermResourceContext));
    authorizer.authorizeRequests(securityContext, authRequests, AuthorizationLogic.ANY);

    TermSearch search =
        new TermSearch(
            query,
            limitParam,
            offsetParam,
            fieldsParam,
            include,
            entityStatus,
            providerValue(provider),
            providerValue(excludeProvider));
    ResultList<GlossaryTerm> result;
    if (glossaryId != null) {
      result = repository.searchGlossaryTermsById(glossaryId, search);
    } else if (glossaryFqn != null) {
      result = repository.searchGlossaryTermsByFQN(glossaryFqn, search);
    } else if (parentId != null) {
      result = repository.searchGlossaryTermsByParentId(parentId, search);
    } else if (parentFqn != null) {
      result = repository.searchGlossaryTermsByParentFQN(parentFqn, search);
    } else {
      // Search across all glossary terms without parent filter
      // Uses efficient database-level search and pagination
      result = repository.searchGlossaryTermsByParentFQN(null, search);
    }
    retainReadableRows(securityContext, fields, result);
    retainViewableReferences(securityContext, fields, result.getData());
    return addPermissions(uriInfo, securityContext, addHref(uriInfo, result));
  }

  // An unknown provider is a bad request rather than a filter that silently matches nothing.
  private static String providerValue(String provider) {
    return nullOrEmpty(provider) ? null : ProviderType.fromValue(provider).value();
  }

  @GET
  @Path("/relationTypes/usage")
  @Operation(
      operationId = "getRelationTypeUsageCounts",
      summary = "Get usage counts for all relation types",
      description =
          "Get typed relation definitions and the count of glossary term relations using each. "
              + "Useful for determining if a relation type can be safely deleted.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Relationship type usage counts",
            content =
                @Content(
                    mediaType = "application/json",
                    array =
                        @ArraySchema(
                            schema = @Schema(implementation = RelationshipTypeUsage.class))))
      })
  public Response getRelationTypeUsageCounts(
      @Context UriInfo uriInfo, @Context SecurityContext securityContext) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.VIEW_ALL);
    authorizer.authorize(securityContext, operationContext, getResourceContext());
    List<RelationshipTypeUsage> result = repository.getRelationTypeUsageCounts();
    return Response.ok(result).build();
  }

  @GET
  @Path("/ontology/summary")
  @Operation(
      operationId = "getOntologySummary",
      summary = "Get the bounded ontology health summary",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Ontology health summary",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = OntologySummary.class)))
      })
  public OntologySummary getOntologySummary(
      @Context SecurityContext securityContext,
      @QueryParam("parent") String parent,
      @DefaultValue("5") @Min(1) @Max(20) @QueryParam("limit") int limit,
      @DefaultValue("0") @Min(0) @Max(10000) @QueryParam("offset") int offset) {
    authorizeOntologyView(securityContext);
    return repository.getOntologySummary(parent, limit, offset);
  }

  @GET
  @Path("/ontology/data")
  @Operation(
      operationId = "getOntologyDataGraph",
      summary = "Get a bounded page of ontology data clusters",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Ontology data graph",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = OntologyDataGraph.class)))
      })
  public OntologyDataGraph getOntologyDataGraph(
      @Context SecurityContext securityContext, @Valid @BeanParam OntologyDataQuery query) {
    authorizeOntologyView(securityContext);
    GlossaryTermRepository.OntologyDataGraphRequest request = query.toRequest();
    return repository.getOntologyDataGraph(
        request, DefaultAuthorizer.getSubjectContext(securityContext));
  }

  public static final class OntologyDataQuery {
    @QueryParam("parent")
    private String parent;

    @DefaultValue("12")
    @Min(1)
    @Max(12)
    @QueryParam("limit")
    private int limit;

    @DefaultValue("0")
    @Min(0)
    @Max(48)
    @QueryParam("offset")
    private int offset;

    @DefaultValue("4")
    @Min(1)
    @Max(4)
    @QueryParam("assetPreviewSize")
    private int assetPreviewSize;

    @Parameter(description = "Maximum connected context clusters to include")
    @DefaultValue("48")
    @Min(0)
    @Max(48)
    @QueryParam("connectedTermLimit")
    private int connectedTermLimit;

    @Parameter(description = "Maximum semantic and hierarchy edges to inspect")
    @DefaultValue("100")
    @Min(1)
    @Max(500)
    @QueryParam("edgeLimit")
    protected int edgeLimit;

    @Parameter(description = "Maximum observed lineage edges to return")
    @DefaultValue("100")
    @Min(1)
    @Max(500)
    @QueryParam("lineageEdgeLimit")
    private int lineageEdgeLimit;

    private GlossaryTermRepository.OntologyDataGraphRequest toRequest() {
      GlossaryTermRepository.OntologyDataGraphLimits limits =
          new GlossaryTermRepository.OntologyDataGraphLimits(
              connectedTermLimit, edgeLimit, lineageEdgeLimit);
      return new GlossaryTermRepository.OntologyDataGraphRequest(
          parent, limit, offset, assetPreviewSize, limits);
    }
  }

  private void authorizeOntologyView(SecurityContext securityContext) {
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, MetadataOperation.VIEW_ALL),
        getResourceContext());
  }

  @GET
  @Path("/assets/counts")
  @Operation(
      operationId = "getAllGlossaryTermsWithAssetsCount",
      summary = "Get all glossary terms with their asset counts",
      description =
          "Get a map of glossary term fully qualified names to their asset counts using search aggregation.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Map of glossary term FQN to asset count",
            content = @Content(mediaType = "application/json"))
      })
  public Response getAllGlossaryTermsWithAssetsCount(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description =
                  "Filter by parent glossary or glossary term FQN. "
                      + "When provided, only returns asset counts for children whose FQN starts with this value.")
          @QueryParam("parent")
          String parent) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.VIEW_ALL);
    authorizer.authorize(securityContext, operationContext, getResourceContext());
    java.util.Map<String, Integer> result =
        repository.getAllGlossaryTermsWithAssetsCount(
            parent, DefaultAuthorizer.getSubjectContext(securityContext));
    return Response.ok(result).build();
  }

  @GET
  @Path("/{id}")
  @Operation(
      operationId = "getGlossaryTermByID",
      summary = "Get a glossary term by Id",
      description = "Get a glossary term by `Id`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The glossary term",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = GlossaryTerm.class))),
        @ApiResponse(
            responseCode = "404",
            description = "Glossary term for instance {id} is not found")
      })
  public GlossaryTerm get(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the glossary term", schema = @Schema(type = "UUID"))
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
  @Path("/byIds")
  @Operation(
      operationId = "getGlossaryTermsByIds",
      summary = "Get multiple glossary terms by Ids",
      description =
          "Get multiple glossary terms in a single request by passing a comma-separated list of UUIDs. "
              + "Exists to eliminate the per-Id round-trip pattern when hydrating related-term "
              + "graphs in the UI. Ids that are missing, deleted, or not visible to the caller "
              + "are silently omitted from the response, so callers should compare the response "
              + "size against the input.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of glossary terms (may be shorter than the input ids list)",
            content =
                @Content(
                    mediaType = "application/json",
                    array = @ArraySchema(schema = @Schema(implementation = GlossaryTerm.class)))),
        @ApiResponse(responseCode = "400", description = "Invalid ids parameter")
      })
  public List<GlossaryTerm> getByIds(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description =
                  "Comma-separated list of glossary term Ids (UUIDs). Max 100 per call. "
                      + "Omit or pass blank to receive an empty list.",
              schema = @Schema(type = "string"))
          @QueryParam("ids")
          String idsParam,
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
    List<UUID> ids = parseIdsParam(idsParam);
    List<GlossaryTerm> result = new ArrayList<>(ids.size());
    for (UUID id : ids) {
      try {
        result.add(
            getInternal(uriInfo, securityContext, id, fieldsParam, include, includeRelations));
      } catch (EntityNotFoundException | AuthorizationException ex) {
        // Expected per-id misses — silently omit so a single bad Id doesn't
        // 404/403 the whole batch. Matches the documented contract and the
        // old Promise.allSettled semantics on the client.
        LOG.debug("byIds: glossary term {} not found or not visible — {}", id, ex.getMessage());
      } catch (RuntimeException ex) {
        // Unexpected per-id failure (validation, downstream 5xx surfaced as
        // WebApplicationException, etc.). Keep the batch best-effort —
        // dropping one term beats failing the whole request — but log at
        // WARN so a real bug isn't silently swallowed.
        LOG.warn("byIds: unexpected error hydrating glossary term {}", id, ex);
      }
    }
    return result;
  }

  private List<UUID> parseIdsParam(String idsParam) {
    if (idsParam == null || idsParam.isBlank()) {
      return List.of();
    }
    List<UUID> ids;
    try {
      ids =
          Arrays.stream(idsParam.split(","))
              .map(String::trim)
              .filter(s -> !s.isEmpty())
              .map(UUID::fromString)
              .toList();
    } catch (IllegalArgumentException ex) {
      throw new IllegalArgumentException("ids parameter contains an invalid UUID");
    }
    if (ids.size() > MAX_BATCH_BY_IDS) {
      throw new IllegalArgumentException(
          String.format(
              "Too many ids: %d (max %d). Split the request into multiple batches.",
              ids.size(), MAX_BATCH_BY_IDS));
    }
    return ids;
  }

  @GET
  @Path("/name/{fqn}")
  @Operation(
      operationId = "getGlossaryTermByFQN",
      summary = "Get a glossary term by fully qualified name",
      description = "Get a glossary term by `fullyQualifiedName`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The glossary term",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = GlossaryTerm.class))),
        @ApiResponse(
            responseCode = "404",
            description = "Glossary term for instance {fqn} is not found")
      })
  public GlossaryTerm getByName(
      @Context UriInfo uriInfo,
      @Parameter(
              description = "Fully qualified name of the glossary term",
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
  @Path("/{id}/versions")
  @Operation(
      operationId = "listAllGlossaryTermVersion",
      summary = "List glossary term versions",
      description = "Get a list of all the versions of a glossary terms identified by `id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of glossary term versions",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntityHistory.class)))
      })
  public EntityHistory listVersions(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the glossary term", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    return super.listVersionsInternal(securityContext, id);
  }

  @GET
  @Path("/{id}/versions/{version}")
  @Operation(
      operationId = "getSpecificGlossaryTermVersion",
      summary = "Get a version of the glossary term",
      description = "Get a version of the glossary term by given `Id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The glossary term",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = GlossaryTerm.class))),
        @ApiResponse(
            responseCode = "404",
            description = "Glossary term for instance {id} and version {version} is not found")
      })
  public GlossaryTerm getVersion(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the glossary term", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(
              description = "glossary term version number in the form `major`.`minor`",
              schema = @Schema(type = "string", example = "0.1 or 1.1"))
          @PathParam("version")
          String version) {
    return super.getVersionInternal(securityContext, id, version);
  }

  @POST
  @Operation(
      operationId = "createGlossaryTerm",
      summary = "Create a glossary term",
      description = "Create a new glossary term.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The glossary term",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = GlossaryTerm.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response create(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateGlossaryTerm create) {
    GlossaryTerm term = mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    return create(uriInfo, securityContext, term);
  }

  @POST
  @Path("/createMany")
  @Operation(
      operationId = "createManyGlossaryTerm",
      summary = "Create multiple glossary terms at once",
      description =
          "Create glossary terms and return an ordered outcome for every input, with created,"
              + " skipped, and failed counts when onConflict is specified. Without onConflict, the"
              + " legacy created-entity array and validation errors are preserved. onConflict=skip"
              + " skips existing and repeated"
              + " FQNs; onConflict=fail reports them as failed. Both policies create other valid"
              + " inputs and preserve existing and soft-deleted terms. Validation failures include"
              + " a reason and message. Unexpected server failures remain HTTP errors; earlier"
              + " transaction chunks may already have committed.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description =
                "Per-input outcomes when onConflict is specified; otherwise newly created entities",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(oneOf = {BulkCreateResult.class, GlossaryTerm[].class}))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response createMany(
      @Context SecurityContext securityContext,
      @NotNull @Valid List<@NotNull CreateGlossaryTerm> creates,
      @Parameter(
              description =
                  "Opt into per-input outcomes; conflicts skip or fail while other inputs continue.",
              schema = @Schema(implementation = BulkCreateConflictPolicy.class))
          @QueryParam("onConflict")
          String onConflict) {
    final BulkCreateConflictPolicy conflictPolicy =
        onConflict == null ? null : BulkCreateConflictPolicy.fromValue(onConflict);
    final Function<CreateGlossaryTerm, GlossaryTerm> toEntity =
        create -> {
          final GlossaryTerm term =
              mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
          final CreateResourceContext<GlossaryTerm> context =
              new CreateResourceContext<>(entityType, term);
          final OperationContext operation =
              new OperationContext(entityType, MetadataOperation.CREATE);
          limits.enforceLimits(securityContext, context, operation);
          authorizer.authorize(securityContext, operation, context);
          authorizeCreateOrUpdate(securityContext, term, null);
          return term;
        };
    return Response.ok(
            conflictPolicy == null
                ? repository.createMany(null, creates.stream().map(toEntity).toList())
                : repository.createMany(creates, toEntity, conflictPolicy))
        .build();
  }

  @PATCH
  @Path("/{id}")
  @Operation(
      operationId = "patchGlossaryTerm",
      summary = "Update a glossary term",
      description = "Update an existing glossary term using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response patch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the glossary term", schema = @Schema(type = "UUID"))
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
      operationId = "patchGlossaryTerm",
      summary = "Update a glossary term by name.",
      description = "Update an existing glossary term using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response patch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Name of the glossary term", schema = @Schema(type = "string"))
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
      operationId = "createOrUpdateGlossaryTerm",
      summary = "Create or update a glossary term",
      description =
          "Create a new glossary term, if it does not exist or update an existing glossary term.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The glossary",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = GlossaryTerm.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response createOrUpdate(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreateGlossaryTerm create) {
    GlossaryTerm term = mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    return createOrUpdate(uriInfo, securityContext, term);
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

  @PUT
  @Path("/{id}/assets/add")
  @Operation(
      operationId = "bulkAddGlossaryTermToAssets",
      summary = "Bulk Add Glossary Term to Assets",
      description = "Bulk Add Glossary Term to Assets",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "OK",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BulkOperationResult.class))),
        @ApiResponse(responseCode = "404", description = "model for instance {id} is not found")
      })
  public Response bulkAddGlossaryToAssets(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Entity", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Valid AddGlossaryToAssetsRequest request) {
    return ApprovalGate.bulkResponse(
        repository.bulkAddAndValidateGlossaryToAssets(
            id, request, PatchRequester.fromRequest(securityContext, authorizer)),
        Boolean.TRUE.equals(request.getDryRun()));
  }

  @PUT
  @Path("/{id}/tags/validate")
  @Operation(
      operationId = "validateGlossaryTermTagsAddition",
      summary = "Validate Tags Addition to Glossary Term",
      description = "Validate Tags Addition to Glossary Term",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "OK",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = BulkOperationResult.class))),
        @ApiResponse(responseCode = "404", description = "model for instance {id} is not found")
      })
  public Response validateGlossaryTermTagsAddition(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Entity", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Valid ValidateGlossaryTagsRequest request) {
    // Validation lists the term's tagged assets, so it is for callers who may change its tags.
    ResourceContext<GlossaryTerm> termContext = getResourceContextById(id);
    authorizer.authorizeRequests(
        securityContext,
        List.of(
            new AuthRequest(
                new OperationContext(entityType, MetadataOperation.EDIT_TAGS), termContext),
            new AuthRequest(
                new OperationContext(entityType, MetadataOperation.EDIT_GLOSSARY_TERMS),
                termContext)),
        AuthorizationLogic.ANY);
    BulkOperationResult result = repository.validateGlossaryTagsAddition(id, request);
    return Response.ok()
        .entity(repository.viewableRowsOnly(securityContext, viewPermissionFilter, result))
        .build();
  }

  @PUT
  @Path("/{id}/assets/remove")
  @Operation(
      operationId = "bulkRemoveGlossaryTermFromAssets",
      summary = "Bulk Remove Glossary Term from Assets",
      description = "Bulk Remove Glossary Term from Assets",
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
  public Response bulkRemoveGlossaryFromAssets(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Entity", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Valid AddGlossaryToAssetsRequest request) {
    return ApprovalGate.bulkResponse(
        repository.bulkRemoveGlossaryToAssets(
            id, request, PatchRequester.fromRequest(securityContext, authorizer)),
        Boolean.TRUE.equals(request.getDryRun()));
  }

  @GET
  @Path("/{id}/pendingAssets")
  @Operation(
      operationId = "listGlossaryTermPendingAssets",
      summary = "List assets this glossary term is pending on",
      description =
          "A write that applies a glossary term that is not Approved holds the term back as pending."
              + " This lists the assets its approval will show it on: each asset holding a pending"
              + " target, its own or one of its fields'. Pass the after cursor a page returns to get"
              + " the next.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Assets the term is pending on",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntityReference.class))),
        @ApiResponse(
            responseCode = "404",
            description = "Glossary term for instance {id} is not found")
      })
  public ResultList<EntityReference> listGlossaryTermPendingAssets(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the glossary term", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(description = "Number of pending targets to read for the page (1 to 1000)")
          @DefaultValue("100")
          @Min(1)
          @Max(1000)
          @QueryParam("limit")
          int limit,
      @Parameter(description = "Cursor the previous page returned") @QueryParam("after")
          String after) {
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, MetadataOperation.VIEW_BASIC),
        getResourceContextById(id));
    GlossaryTerm term = repository.get(uriInfo, id, repository.getFields(""));
    ResultList<EntityReference> page =
        GlossaryTermPendingLabels.pendingAssets(term.getFullyQualifiedName(), after, limit);
    // A term can be pending on assets the caller may not see; only the viewable ones are listed.
    Set<UUID> viewable = viewPermissionFilter.viewableIds(securityContext, page.getData());
    List<EntityReference> shown =
        page.getData().stream().filter(asset -> viewable.contains(asset.getId())).toList();
    return new ResultList<>(shown, null, page.getPaging().getAfter(), shown.size());
  }

  @GET
  @Path("/{id}/assets")
  @Operation(
      operationId = "listGlossaryTermAssets",
      summary = "List assets tagged with this glossary term",
      description =
          "Get a paginated list of assets that have this glossary term applied. "
              + "Use limit and offset query params for pagination.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of assets",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntityReference.class))),
        @ApiResponse(
            responseCode = "404",
            description = "Glossary term for instance {id} is not found")
      })
  public Response listGlossaryTermAssets(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the glossary term", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(description = "Limit the number of assets returned. (1 to 1000, default = 100)")
          @DefaultValue("10")
          @Min(1)
          @Max(1000)
          @QueryParam("limit")
          int limit,
      @Parameter(description = "Offset for pagination (default = 0)")
          @DefaultValue("0")
          @Min(0)
          @QueryParam("offset")
          int offset) {
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, MetadataOperation.VIEW_BASIC),
        getResourceContextById(id));
    return Response.ok(
            repository.getGlossaryTermAssets(
                id, limit, offset, DefaultAuthorizer.getSubjectContext(securityContext)))
        .build();
  }

  @GET
  @Path("/{id}/propertyDefinitions/{name}/impact")
  @Operation(
      operationId = "getGlossaryTermPropertyImpact",
      summary = "Preview the effect of changing a term property",
      description =
          "Counts the terms below the declaring term that store a value for one of its "
              + "properties and the live terms that store none, with a sample of up to 20 of "
              + "each. Deleting the property or turning off its inheritance removes those "
              + "values, and making it required blocks writes of the terms that lack one. A name "
              + "the term does not declare yet is previewed as an inheritable property.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The terms that hold a value and the terms that lack one",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = GlossaryTermPropertyImpact.class))),
        @ApiResponse(responseCode = "404", description = "The term is not found")
      })
  public GlossaryTermPropertyImpact getPropertyImpact(
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the declaring glossary term", schema = @Schema(type = "UUID"))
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

  @GET
  @Path("/name/{fqn}/assets")
  @Operation(
      operationId = "listGlossaryTermAssetsByName",
      summary = "List assets tagged with this glossary term by fully qualified name",
      description =
          "Get a paginated list of assets that have this glossary term applied. "
              + "Use limit and offset query params for pagination.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of assets",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntityReference.class))),
        @ApiResponse(
            responseCode = "404",
            description = "Glossary term for instance {fqn} is not found")
      })
  public Response listGlossaryTermAssetsByName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fully qualified name of the glossary term",
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn,
      @Parameter(description = "Limit the number of assets returned. (1 to 1000, default = 100)")
          @DefaultValue("10")
          @Min(1)
          @Max(1000)
          @QueryParam("limit")
          int limit,
      @Parameter(description = "Offset for pagination (default = 0)")
          @DefaultValue("0")
          @Min(0)
          @QueryParam("offset")
          int offset) {
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, MetadataOperation.VIEW_BASIC),
        getResourceContextByName(fqn));
    return Response.ok(
            repository.getGlossaryTermAssetsByName(
                fqn, limit, offset, DefaultAuthorizer.getSubjectContext(securityContext)))
        .build();
  }

  @PUT
  @Path("/{id}/moveAsync")
  @Operation(
      operationId = "moveGlossaryTerm",
      summary = "Move a glossary term to a new parent or glossary",
      description =
          "Move a glossary term to a new parent term or glossary. Only parent or glossary can be changed.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The moved glossary term",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = GlossaryTerm.class)))
      })
  @Consumes(MediaType.APPLICATION_JSON)
  public Response moveGlossaryTerm(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the glossary term", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @RequestBody(
              description = "MoveGlossaryTermRequest with new parent or glossary",
              required = true,
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON,
                      schema = @Schema(implementation = MoveGlossaryTermRequest.class)))
          MoveGlossaryTermRequest moveRequest) {
    requireParent(moveRequest);
    // A move is authorized and admitted as the PATCH of parent and glossary that makes it
    // (ADR:2026-10-30-a-glossary-term-move-is-authorized-and-held-as-the-patch-that-makes-it).
    MovePlan plan = repository.planMove(id, moveRequest);
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, plan.patch()),
        getResourceContextById(id, ResourceContextInterface.Operation.PATCH));
    // Validate the move operation synchronously before submitting to async executor
    // This will throw IllegalArgumentException if circular reference detected
    repository.validateMoveOperation(id, moveRequest);
    return repository
        .submitHeldMove(plan, ChangeActor.fromRequest(securityContext))
        .map(changeRequestId -> heldMoveResponse(plan.original(), changeRequestId))
        .orElseGet(() -> startMove(uriInfo, securityContext, id, moveRequest));
  }

  @POST
  @Path("/{id}/moveCheck")
  @Operation(
      operationId = "checkGlossaryTermMove",
      summary = "Check a glossary term move without making it",
      description =
          "Report which properties of the term and the terms below it stop a move to a new parent term or glossary. Nothing is moved or held. An empty list of problems means the move is allowed.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The problems that stop the move, empty when it is allowed",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = GlossaryTermMoveCheck.class))),
        @ApiResponse(responseCode = "400", description = "The parent is not a valid place to move"),
        @ApiResponse(responseCode = "403", description = "Not allowed to move the term")
      })
  @Consumes(MediaType.APPLICATION_JSON)
  public GlossaryTermMoveCheck checkGlossaryTermMove(
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the glossary term", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @RequestBody(
              description = "MoveGlossaryTermRequest with new parent or glossary",
              required = true,
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON,
                      schema = @Schema(implementation = MoveGlossaryTermRequest.class)))
          MoveGlossaryTermRequest moveRequest) {
    requireParent(moveRequest);
    MovePlan plan = repository.planMove(id, moveRequest);
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, plan.patch()),
        getResourceContextById(id, ResourceContextInterface.Operation.PATCH));
    return repository.checkMoveProblems(id, moveRequest);
  }

  // The parent is resolved by id and type before the move is authorized, so a reference missing
  // either is refused here rather than failing the lookup.
  private static void requireParent(MoveGlossaryTermRequest moveRequest) {
    EntityReference parent = moveRequest == null ? null : moveRequest.getParent();
    if (parent == null || parent.getId() == null || parent.getType() == null) {
      throw new BadRequestException("A move needs the parent the term moves under");
    }
  }

  // A held move is not started: the term stays where it is until the change request is approved.
  private static Response heldMoveResponse(GlossaryTerm term, UUID changeRequestId) {
    return Response.accepted()
        .header(RestUtil.PENDING_CHANGE_HEADER, changeRequestId.toString())
        .entity(
            new MoveGlossaryTermResponse(
                null, ApprovalGate.pendingMessage(changeRequestId), term.getName()))
        .build();
  }

  private Response startMove(
      UriInfo uriInfo,
      SecurityContext securityContext,
      UUID id,
      MoveGlossaryTermRequest moveRequest) {
    String jobId = UUID.randomUUID().toString();
    GlossaryTerm glossaryTerm =
        repository.get(uriInfo, id, repository.getFields("name"), Include.ALL, false);
    String userName = securityContext.getUserPrincipal().getName();

    AsyncService.getInstance()
        .executeDatabaseTask(
            DatabaseOperation.ENTITY_DELETE_RESTORE,
            jobId,
            ImpersonationContext.propagate(
                () -> {
                  try {
                    GlossaryTerm movedGlossaryTerm =
                        repository.moveGlossaryTerm(id, moveRequest, userName);
                    WebsocketNotificationHandler.sendMoveOperationCompleteNotification(
                        jobId, securityContext, movedGlossaryTerm);
                  } catch (Exception e) {
                    WebsocketNotificationHandler.sendMoveOperationFailedNotification(
                        jobId, securityContext, glossaryTerm, e.getMessage());
                  }
                }));

    return Response.accepted()
        .entity(
            new MoveGlossaryTermResponse(
                jobId,
                "Move operation initiated for " + glossaryTerm.getName(),
                glossaryTerm.getName()))
        .build();
  }

  @DELETE
  @Path("/{id}")
  @Operation(
      summary = "Delete a glossary term by Id",
      description = "Delete a glossary term by `Id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(
            responseCode = "404",
            description = "glossaryTerm for instance {id} is not found")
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
      @Parameter(description = "Id of the glossary term", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    return delete(uriInfo, securityContext, id, recursive, hardDelete);
  }

  @DELETE
  @Path("/async/{id}")
  @Operation(
      summary = "Asynchronously delete a glossary term by Id",
      description = "Asynchronously delete a glossary term by `Id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(
            responseCode = "404",
            description = "glossaryTerm for instance {id} is not found")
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
      @Parameter(description = "Id of the glossary term", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    return deleteByIdAsync(uriInfo, securityContext, id, recursive, hardDelete);
  }

  @DELETE
  @Path("/name/{fqn}")
  @Operation(
      operationId = "deleteGlossaryTermByName",
      summary = "Delete a glossary term by fully qualified name",
      description = "Delete a glossary term by `fullyQualifiedName`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(
            responseCode = "404",
            description = "glossaryTerm for instance {fqn} is not found")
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
      @Parameter(
              description = "Fully qualified name of the glossary term",
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn) {
    return deleteByName(uriInfo, securityContext, fqn, recursive, hardDelete);
  }

  @PUT
  @Path("/restore")
  @Operation(
      operationId = "restore",
      summary = "Restore a soft deleted glossary term",
      description = "Restore a soft deleted glossary term.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully restored the Chart ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = GlossaryTerm.class)))
      })
  public Response restoreTable(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid RestoreEntity restore) {
    return restoreEntity(uriInfo, securityContext, restore.getId());
  }

  @POST
  @Path("/{id}/relations")
  @Operation(
      operationId = "addTermRelation",
      summary = "Add a typed relation to another glossary term",
      description =
          "Add a typed semantic relation (e.g., broader, narrower, synonym) from this glossary term to another.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The updated glossary term",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = GlossaryTerm.class))),
        @ApiResponse(responseCode = "404", description = "Glossary term not found")
      })
  public Response addTermRelation(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the glossary term", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Valid TermRelation termRelation) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_ALL);
    authorizer.authorize(
        securityContext,
        operationContext,
        getResourceContextById(id, ResourceContextInterface.Operation.PUT));
    return repository
        .addTermRelation(uriInfo, securityContext.getUserPrincipal().getName(), id, termRelation)
        .toResponse();
  }

  @DELETE
  @Path("/{id}/relations/{toTermId}")
  @Operation(
      operationId = "removeTermRelation",
      summary = "Remove a relation to another glossary term",
      description = "Remove a relation from this glossary term to another term.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The updated glossary term",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = GlossaryTerm.class))),
        @ApiResponse(responseCode = "404", description = "Glossary term not found")
      })
  public Response removeTermRelation(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the glossary term", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(
              description = "Id of the related glossary term to remove",
              schema = @Schema(type = "UUID"))
          @PathParam("toTermId")
          UUID toTermId,
      @Parameter(
              description =
                  "Type of relation to remove (optional, removes all types if not specified)")
          @QueryParam("relationType")
          String relationType) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_ALL);
    authorizer.authorize(
        securityContext,
        operationContext,
        getResourceContextById(id, ResourceContextInterface.Operation.PUT));
    return repository
        .removeTermRelation(
            uriInfo, securityContext.getUserPrincipal().getName(), id, toTermId, relationType)
        .toResponse();
  }

  @PUT
  @Path("/{id}/relations/{toTermId}")
  @Operation(
      operationId = "updateTermRelation",
      summary = "Change the type or metadata of an existing typed relation",
      description =
          "Change the relation type (e.g., broader to narrower) or the provenance/status of an existing typed relation to another glossary term. The inverse relation is updated automatically.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The updated glossary term",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = GlossaryTerm.class))),
        @ApiResponse(responseCode = "404", description = "Glossary term or relation not found")
      })
  public Response updateTermRelation(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the glossary term", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(
              description = "Id of the related glossary term whose relation is being changed",
              schema = @Schema(type = "UUID"))
          @PathParam("toTermId")
          UUID toTermId,
      @Valid TermRelation termRelation) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_ALL);
    authorizer.authorize(
        securityContext,
        operationContext,
        getResourceContextById(id, ResourceContextInterface.Operation.PUT));
    return repository
        .updateTermRelation(
            uriInfo, securityContext.getUserPrincipal().getName(), id, toTermId, termRelation)
        .toResponse();
  }

  @DELETE
  @Path("/{id}/relations/id/{relationshipId}")
  @Operation(
      operationId = "removeTermRelationById",
      summary = "Remove one glossary-term relationship by its stable ID",
      responses = {
        @ApiResponse(responseCode = "200", description = "The updated glossary term"),
        @ApiResponse(responseCode = "404", description = "Relationship not found")
      })
  public Response removeTermRelationById(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @PathParam("relationshipId") final UUID relationshipId) {
    authorizeRelationMutation(securityContext, id);
    return repository
        .removeTermRelationById(
            uriInfo, securityContext.getUserPrincipal().getName(), id, relationshipId)
        .toResponse();
  }

  @PUT
  @Path("/{id}/relations/id/{relationshipId}")
  @Operation(
      operationId = "updateTermRelationById",
      summary = "Update one glossary-term relationship by its stable ID",
      responses = {
        @ApiResponse(responseCode = "200", description = "The updated glossary term"),
        @ApiResponse(responseCode = "400", description = "Invalid or inferred relationship"),
        @ApiResponse(responseCode = "404", description = "Relationship not found")
      })
  public Response updateTermRelationById(
      @Context final UriInfo uriInfo,
      @Context final SecurityContext securityContext,
      @PathParam("id") final UUID id,
      @PathParam("relationshipId") final UUID relationshipId,
      @Valid final UpdateTermRelation request) {
    authorizeRelationMutation(securityContext, id);
    return repository
        .updateTermRelationById(
            uriInfo, securityContext.getUserPrincipal().getName(), id, relationshipId, request)
        .toResponse();
  }

  private void authorizeRelationMutation(
      final SecurityContext securityContext, final UUID glossaryTermId) {
    final OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_ALL);
    authorizer.authorize(
        securityContext,
        operationContext,
        getResourceContextById(glossaryTermId, ResourceContextInterface.Operation.PUT));
  }

  @GET
  @Path("/relationsGraph")
  @Operation(
      operationId = "getGlossaryRelationsGraph",
      summary = "Page readable glossary terms and their immediate neighbors",
      description =
          "Follow nextEdgeOffset with the same after cursor before advancing to paging.after. Edges can occur on both endpoints' pages. Merge by id.")
  public GlossaryTermRelationGraph getGlossaryRelationsGraph(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid @BeanParam GlossaryGraphQuery query) {
    CallerScope access = relationAccess(securityContext);
    authorizeListing(
        securityContext,
        new OperationContext(entityType, MetadataOperation.VIEW_ALL),
        getResourceContext(),
        access);
    ResultList<GlossaryTerm> page = graphSeeds(uriInfo, securityContext, query);
    return repository
        .relationPage(
            securityContext, viewPermissionFilter, query.toRequest(page.getData(), access))
        .withPaging(page.getPaging());
  }

  private CallerScope relationAccess(SecurityContext context) {
    return authorizer.listScope(context, entityType, List.of(MetadataOperation.VIEW_ALL));
  }

  private ResultList<GlossaryTerm> graphSeeds(
      UriInfo uriInfo, SecurityContext context, GlossaryGraphQuery query) {
    EntityReference glossary = repository.getGlossary(query.glossaryId.toString());
    ListFilter filter =
        new ListFilter(Include.NON_DELETED)
            .addQueryParam("parent", glossary.getFullyQualifiedName());
    EntityUtil.addNavbarDomainFilter(
        context, filter, GLOSSARY_TERM, () -> termListParent(null, query.glossaryId, null));
    return readableListPage(
        uriInfo, context, getFields(""), filter, query.limit, null, query.after);
  }

  public static final class GlossaryGraphQuery extends RelationPageQuery {
    @NotNull
    @QueryParam("glossary")
    private UUID glossaryId;

    @DefaultValue("100")
    @Min(1)
    @Max(100)
    @QueryParam("limit")
    private int limit;

    @QueryParam("after")
    private String after;
  }

  @GET
  @Path("/{id}/relationsGraph")
  @Operation(
      operationId = "getTermRelationGraph",
      summary = "Get the relation graph for a glossary term",
      description =
          "Get a graph of related terms up to a specified depth, optionally filtered by relation types.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Graph of related terms",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = GlossaryTermRelationGraph.class))),
        @ApiResponse(responseCode = "404", description = "Glossary term not found")
      })
  public GlossaryTermRelationGraph getTermRelationGraph(
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the glossary term", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @BeanParam RelationGraphQuery query) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.VIEW_ALL);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    query.validate();
    GlossaryTermRelationGraph result;
    if (query.includeHierarchy) {
      GlossaryTerm root =
          repository.get(null, id, repository.getFields(""), Include.NON_DELETED, false);
      result =
          repository.relationPage(
              securityContext,
              viewPermissionFilter,
              query.toRequest(List.of(root), relationAccess(securityContext)));
    } else {
      result = repository.getTermRelationGraph(id, query.depth, query.types(), query.limits());
    }
    return result;
  }

  public static final class RelationGraphQuery extends RelationPageQuery {
    @Parameter(
        description = "Page immediate parents, children and typed relations together (depth 1)")
    @QueryParam("includeHierarchy")
    private boolean includeHierarchy;

    @Parameter(description = "Depth of the graph (1-5, default = 1)")
    @DefaultValue("1")
    @Min(1)
    @Max(5)
    @QueryParam("depth")
    private int depth;

    @Parameter(description = "Comma-separated list of relationship type keys to include")
    @QueryParam("relationTypes")
    private String relationTypes;

    private List<String> types() {
      return nullOrEmpty(relationTypes) ? null : List.of(relationTypes.split(","));
    }

    private void validate() {
      if (includeHierarchy && (depth != 1 || !nullOrEmpty(relationTypes))) {
        throw new IllegalArgumentException(
            "Hierarchy pages support one hop and all relation types");
      }
      if (!includeHierarchy && edgeOffset != 0) {
        throw new IllegalArgumentException("edgeOffset requires includeHierarchy");
      }
    }
  }

  public static class RelationPageQuery {
    GraphLimits limits() {
      return new GraphLimits(nodeLimit, edgeLimit);
    }

    RelationPageRequest toRequest(List<GlossaryTerm> seeds, CallerScope access) {
      return new RelationPageRequest(seeds, limits(), edgeOffset, access);
    }

    @Min(0)
    @Max(Integer.MAX_VALUE - 10000)
    @DefaultValue("0")
    @QueryParam("edgeOffset")
    protected int edgeOffset;

    @Parameter(description = "Maximum nodes in the bounded graph slice")
    @DefaultValue("500")
    @Min(1)
    @Max(5000)
    @QueryParam("nodeLimit")
    protected int nodeLimit;

    @Parameter(description = "Maximum edges in the bounded graph slice")
    @DefaultValue("1000")
    @Min(1)
    @Max(10000)
    @QueryParam("edgeLimit")
    protected int edgeLimit;
  }

  @GET
  @Path("/name/{fqn}/export")
  @Produces(MediaType.TEXT_PLAIN)
  @Valid
  @Operation(
      operationId = "exportGlossaryTerm",
      summary = "Export glossary term in CSV format",
      description = "Export glossary term and its children in CSV format.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Exported csv with glossary terms",
            content = @Content(mediaType = "text/plain"))
      })
  public String exportCsv(
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fully qualified name of the glossary term",
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn)
      throws IOException {
    return exportCsvInternal(securityContext, fqn, false);
  }

  @GET
  @Path("/name/{fqn}/exportAsync")
  @Produces(MediaType.TEXT_PLAIN)
  @Valid
  @Operation(
      operationId = "exportGlossaryTermAsync",
      summary = "Export glossary term in CSV format asynchronously",
      description = "Export glossary term and its children in CSV format asynchronously.",
      responses = {
        @ApiResponse(
            responseCode = "202",
            description = "Export initiated successfully",
            content =
                @Content(
                    mediaType = "application/json",
                    schema =
                        @Schema(
                            implementation =
                                org.openmetadata.service.util.CSVExportResponse.class)))
      })
  public Response exportCsvAsync(
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fully qualified name of the glossary term",
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn) {
    return exportCsvInternalAsync(securityContext, fqn, false);
  }

  @PUT
  @Path("/name/{fqn}/import")
  @Consumes(MediaType.TEXT_PLAIN)
  @Valid
  @Operation(
      operationId = "importGlossaryTerm",
      summary = "Import glossary terms from CSV",
      description =
          "Import glossary terms from CSV to create, and update glossary terms. This is a synchronous API.",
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
      @Parameter(
              description = "Fully qualified name of the glossary term",
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn,
      @RequestBody(description = "CSV data to import", required = true) String csv,
      @Parameter(
              description =
                  "Dry-run when true is used for validating the CSV without really importing it. (default=true)",
              schema = @Schema(type = "boolean"))
          @DefaultValue("true")
          @QueryParam("dryRun")
          boolean dryRun)
      throws IOException {
    return importCsvInternal(uriInfo, securityContext, fqn, csv, dryRun, false);
  }

  @PUT
  @Path("/name/{fqn}/importAsync")
  @Consumes(MediaType.TEXT_PLAIN)
  @Produces(MediaType.APPLICATION_JSON)
  @Valid
  @Operation(
      operationId = "importGlossaryTermAsync",
      summary = "Import glossary term from CSV asynchronously",
      description =
          "Import glossary term and its children from CSV format asynchronously to create or update glossary terms.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Import initiated successfully",
            content =
                @Content(
                    mediaType = "application/json",
                    schema =
                        @Schema(
                            implementation =
                                org.openmetadata.service.util.CSVImportResponse.class)))
      })
  public Response importCsvAsync(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fully qualified name of the glossary term",
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn,
      @RequestBody(description = "CSV data to import", required = true) String csv,
      @Parameter(
              description =
                  "Dry-run when true is used for validating the CSV without really importing it. (default=true)",
              schema = @Schema(type = "boolean"))
          @QueryParam("dryRun")
          @DefaultValue("true")
          boolean dryRun) {
    return importCsvInternalAsync(uriInfo, securityContext, fqn, csv, dryRun, false);
  }

  // Terms inherit the domain of the parent term, else the glossary, they are listed under.
  private static ResourceContextInterface termListParent(
      UUID parentTermId, UUID glossaryId, String directChildrenOf) {
    if (parentTermId != null) {
      return new ResourceContext<>(Entity.GLOSSARY_TERM, parentTermId, null);
    }
    if (glossaryId != null) {
      return new ResourceContext<>(Entity.GLOSSARY, glossaryId, null);
    }
    if (nullOrEmpty(directChildrenOf)) {
      return null;
    }
    // directChildrenOf names either a glossary or a parent term.
    String parentType =
        Entity.findEntityByNameOrNull(Entity.GLOSSARY_TERM, directChildrenOf, Include.ALL) == null
            ? Entity.GLOSSARY
            : Entity.GLOSSARY_TERM;
    return new ResourceContext<>(parentType, null, directChildrenOf);
  }
}
