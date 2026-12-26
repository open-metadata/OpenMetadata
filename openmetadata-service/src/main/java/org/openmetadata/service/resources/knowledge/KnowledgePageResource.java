package org.openmetadata.service.resources.knowledge;

import static org.openmetadata.service.Entity.BOT;
import static org.openmetadata.service.Entity.TEST_CASE;
import static org.openmetadata.service.Entity.TEST_SUITE;
import static org.openmetadata.service.Entity.USER;
import static org.openmetadata.service.jdbi3.KnowledgePageRepository.KNOWLEDGE_PAGE_ENTITY;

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
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.api.VoteRequest;
import org.openmetadata.schema.api.data.CreatePage;
import org.openmetadata.schema.api.data.RestoreEntity;
import org.openmetadata.schema.api.feed.CreateAccessRequest;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.PageHierarchy;
import org.openmetadata.schema.entity.data.PageType;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.authoring.AccessRequests;
import org.openmetadata.service.authoring.ArticleMarkdownService;
import org.openmetadata.service.context.center.MemoryExtractionState;
import org.openmetadata.service.context.center.PageContextProcessingEngineHolder;
import org.openmetadata.service.events.ChangeEventHandler;
import org.openmetadata.service.jdbi3.DaoListFilter;
import org.openmetadata.service.jdbi3.Filter;
import org.openmetadata.service.jdbi3.KnowledgePageRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.resources.ContainedEntityView;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.resources.SingleReferenceField;
import org.openmetadata.service.resources.context.MemoryExtractionAccess;
import org.openmetadata.service.search.SearchListFilter;
import org.openmetadata.service.search.SearchSortFilter;
import org.openmetadata.service.security.AuthRequest;
import org.openmetadata.service.security.AuthorizationLogic;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.EntityUtil;

@Slf4j
@Tag(
    name = "Context Center Pages",
    description = "APIs related to Context Center pages (articles and quick links).")
@Path("/v1/contextCenter/pages")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "contextCenterPages")
public class KnowledgePageResource extends EntityResource<Page, KnowledgePageRepository> {
  private static final SingleReferenceField<Page> PARENT =
      new SingleReferenceField<>("parent", Page::getParent, Page::setParent);
  private static final ReferenceListField<Page> RELATED_ENTITIES =
      new ReferenceListField<>(
          KnowledgePageRepository.RELATED_ENTITIES,
          Page::getRelatedEntities,
          Page::setRelatedEntities);

  /** For callers that read a page past this resource. */
  public static final ContainedEntityView<Page> VIEW =
      new ContainedEntityView<>(Page.class, PARENT, RELATED_ENTITIES);

  public static final String INVALID_ENTITY_MSG =
      "Given Entity Type : %s does not support Knowledge Pages.";
  public static final Set<String> EXCLUDED_ENTITIES = Set.of(USER, BOT, TEST_SUITE, TEST_CASE);
  public static final String COLLECTION_PATH = "v1/contextCenter/pages";
  public static final String FIELDS =
      "owners,tags,followers,votes,page,parent,childrenCount,relatedEntities,relatedArticles,attachments,domains,dataProducts,extension";
  private static final String EXTRACTION_RESPONSE_FIELDS =
      Entity.FIELD_OWNERS + "," + MemoryExtractionState.NEVER_EXTRACTED;
  private static final String MARKDOWN = "text/markdown";
  private static final String MARKDOWN_FIELDS =
      Entity.FIELD_OWNERS + "," + KnowledgePageRepository.RELATED_ENTITIES;
  private final KnowledgePageMapper mapper = new KnowledgePageMapper();
  private final ArticleMarkdownService markdown;
  private final AccessRequests accessRequests = new AccessRequests();

  public KnowledgePageResource(Authorizer authorizer, Limits limits) {
    super(KNOWLEDGE_PAGE_ENTITY, authorizer, limits);
    this.markdown = new ArticleMarkdownService(viewPermissionFilter);
  }

  public static class PageList extends ResultList<Page> {
    /* Required for serde */
  }

  @Override
  protected List<MetadataOperation> getEntitySpecificOperations() {
    this.allowedFields.add("relatedArticles");
    addViewOperation(
        "pageType,page,parent,children,relatedEntities,relatedArticles",
        MetadataOperation.VIEW_BASIC);
    return List.of(
        MetadataOperation.COLLABORATE_ALL, MetadataOperation.COMMENT, MetadataOperation.SUGGEST);
  }

  @Override
  protected List<ReferenceListField<Page>> viewFilteredReferenceFields() {
    return List.of(RELATED_ENTITIES);
  }

  @Override
  protected void retainViewableValues(
      SecurityContext securityContext, EntityUtil.Fields fields, List<Page> entities) {
    clearHiddenReference(securityContext, entities, PARENT);
  }

  @Override
  protected Page viewableValues(SecurityContext securityContext, Page entity) {
    return withoutHiddenReference(securityContext, entity, PARENT);
  }

  /** A stored version names its parent as a read of the page does. */
  @Override
  protected Optional<UnaryOperator<Page>> snapshotRedaction(SecurityContext securityContext) {
    return withoutHiddenReferenceInSnapshots(securityContext, PARENT);
  }

  @Override
  public Page addHref(UriInfo uriInfo, Page entity) {
    super.addHref(uriInfo, entity);
    Entity.withHref(uriInfo, entity.getRelatedEntities());
    return entity;
  }

  @GET
  @Operation(
      operationId = "listKnowledgePages",
      summary = "Get a list of Knowledge Pages",
      description =
          "Get a list of Knowledge Pages. Use `fields` "
              + "parameter to get only necessary fields. Use cursor-based pagination to limit the number "
              + "entries in the list using `limit` and `before` or `after` query params.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Get List of Knowledge Pages",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = PageList.class)))
      })
  public ResultList<Page> listKnowledgePage(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fields requested in the returned resource",
              schema = @Schema(type = "string", example = FIELDS))
          @QueryParam("fields")
          String fieldsParam,
      @Parameter(
              description = "Type of the entity for which to list the Knowledge Pages",
              schema = @Schema(type = "string"))
          @QueryParam("entityType")
          String entityType,
      @Parameter(description = "Knowledge Page Type", schema = @Schema(type = "string"))
          @QueryParam("pageType")
          PageType knowledgePageType,
      @Parameter(
              description = "UUID of the entity for which to list the Knowledge Pages",
              schema = @Schema(type = "UUID"))
          @QueryParam("entityId")
          UUID entityId,
      @Parameter(
              description =
                  "Limit the number Knowledge Pages returned. " + "(1 to 1000000, default = 10)")
          @DefaultValue("10")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(value = 1000000, message = "must be less than or equal to 1000000")
          @QueryParam("limit")
          int limitParam,
      @Parameter(
              description = "UUID of the entity for which to list the Knowledge Pages",
              schema = @Schema(type = "UUID"))
          @QueryParam("tagFQN")
          String tagFQN,
      @Parameter(
              description = "Returns list of Knowledge Pages before this cursor",
              schema = @Schema(type = "string"))
          @QueryParam("before")
          String before,
      @Parameter(
              description = "Returns list of Knowledge Pages after this cursor",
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
              description = "Field to sort by. Supported: name, displayName, createdAt, updatedAt.",
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {"name", "displayName", "createdAt", "updatedAt"}))
          @QueryParam("sortBy")
          String sortBy,
      @Parameter(
              description =
                  "Sort order. Supported: asc, desc. Defaults to desc when sortBy is set.",
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {"asc", "desc"}))
          @QueryParam("sortOrder")
          String sortOrder,
      @Parameter(description = "Offset for offset-based pagination when sortBy is used.")
          @QueryParam("offset")
          @DefaultValue("0")
          int offset)
      throws IOException {
    if (sortBy != null && !sortBy.isEmpty()) {
      if (before != null || after != null) {
        throw new IllegalArgumentException(
            "'sortBy' cannot be combined with cursor pagination ('before'/'after'). Use 'offset' and 'limit' instead.");
      }
      return listKnowledgePagesFromSearch(
          uriInfo,
          securityContext,
          fieldsParam,
          entityType,
          knowledgePageType,
          entityId,
          tagFQN,
          include,
          sortBy,
          sortOrder,
          limitParam,
          offset);
    }
    ListFilter filter = new ListFilter(include);
    if ((!CommonUtil.nullOrEmpty(entityId) && CommonUtil.nullOrEmpty(entityType))
        || (CommonUtil.nullOrEmpty(entityId) && !CommonUtil.nullOrEmpty(entityType))) {
      throw new IllegalArgumentException(
          "Query Param Entity Id and Entity Type both needs to be provided.");
    } else if (!CommonUtil.nullOrEmpty(entityId) && !CommonUtil.nullOrEmpty(entityType)) {
      filter.addQueryParam("entityType", entityType);
      List<String> fromIds = new ArrayList<>();
      // Add the User
      fromIds.add(entityId.toString());
      // Add team and domain if exists
      if (entityType.equals(USER)) {
        User user = Entity.getEntity(USER, entityId, "domains,teams", include);
        // Add Teams
        if (user.getTeams() != null) {
          user.getTeams().forEach(team -> fromIds.add(team.getId().toString()));
        }
        // Add Domains
        if (user.getDomains() != null) {
          user.getDomains().forEach(domain -> fromIds.add(domain.getId().toString()));
        }
      }
      filter.addQueryParam("entityId", getUsersFromIdList(fromIds));
    }
    addPageTypeParam(filter, knowledgePageType);

    if (!CommonUtil.nullOrEmpty(tagFQN)) {
      filter.addQueryParam("tagFQN", tagFQN);
    }
    return super.listInternal(
        uriInfo, securityContext, fieldsParam, filter, limitParam, before, after);
  }

  /** Folders only group articles, so a list holds them only when it asks for them by type. */
  private static void addPageTypeParam(Filter<?> filter, PageType pageType) {
    if (pageType != null) {
      filter.addQueryParam(Filter.PAGE_TYPE, pageType.value());
    } else {
      filter.addQueryParam(Filter.EXCLUDED_PAGE_TYPE, PageType.FOLDER.value());
    }
  }

  private ResultList<Page> listKnowledgePagesFromSearch(
      UriInfo uriInfo,
      SecurityContext securityContext,
      String fieldsParam,
      String entityType,
      PageType knowledgePageType,
      UUID entityId,
      String tagFQN,
      Include include,
      String sortBy,
      String sortOrder,
      int limit,
      int offset)
      throws IOException {
    if ((!CommonUtil.nullOrEmpty(entityId) && CommonUtil.nullOrEmpty(entityType))
        || (CommonUtil.nullOrEmpty(entityId) && !CommonUtil.nullOrEmpty(entityType))) {
      throw new IllegalArgumentException(
          "Query Param Entity Id and Entity Type both needs to be provided.");
    }
    SearchListFilter searchListFilter = new SearchListFilter(include);
    if (!CommonUtil.nullOrEmpty(entityType)) {
      searchListFilter.addQueryParam("entityType", entityType);
    }
    if (entityId != null) {
      searchListFilter.addQueryParam("entityId", entityId.toString());
    }
    addPageTypeParam(searchListFilter, knowledgePageType);
    if (!CommonUtil.nullOrEmpty(tagFQN)) {
      searchListFilter.addQueryParam("tagFQN", tagFQN);
    }

    SearchSortFilter searchSortFilter =
        new SearchSortFilter(resolveSortField(sortBy), resolveSortOrder(sortOrder), null, null);
    EntityUtil.Fields fields = getFields(fieldsParam);
    List<AuthRequest> authRequests = getAuthRequestsForListOps();
    return listInternalFromSearch(
        uriInfo,
        securityContext,
        fields,
        searchListFilter,
        limit,
        offset,
        searchSortFilter,
        null,
        null,
        authRequests);
  }

  private static String resolveSortField(String sortBy) {
    return switch (sortBy) {
      case "name" -> "name.keyword";
      case "displayName" -> "displayName.keyword";
      case "createdAt", "updatedAt" -> "updatedAt";
      default -> throw new IllegalArgumentException(
          "Unsupported sortBy value '"
              + sortBy
              + "'. Allowed: name, displayName, createdAt, updatedAt.");
    };
  }

  private static String resolveSortOrder(String sortOrder) {
    if (sortOrder == null || sortOrder.isEmpty()) {
      return "desc";
    }
    if (!"asc".equals(sortOrder) && !"desc".equals(sortOrder)) {
      throw new IllegalArgumentException(
          "Unsupported sortOrder value '" + sortOrder + "'. Allowed: asc, desc.");
    }
    return sortOrder;
  }

  private List<AuthRequest> getAuthRequestsForListOps() {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.VIEW_BASIC);
    return List.of(new AuthRequest(operationContext, getResourceContext()));
  }

  @GET
  @Path("/hierarchy")
  @Valid
  @Operation(
      operationId = "listPageHierarchy",
      summary = "List Page with hierarchy",
      description = "Get a list of pages with hierarchy.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of pages with hierarchy",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = KnowledgePageResource.PageList.class)))
      })
  public ResultList<PageHierarchy> listHierarchy(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Knowledge Page Type", schema = @Schema(type = "string"))
          @QueryParam("pageType")
          PageType knowledgePageType,
      @Parameter(description = "Limit the number of pages returned. (1 to 1000000, default = 10)")
          @DefaultValue("10000")
          @Min(value = 0, message = "must be greater than or equal to 0")
          @Max(value = 1000000, message = "must be less than or equal to 1000000")
          @QueryParam("limit")
          int limitParam) {
    authorizer.authorizeRequests(
        securityContext, getAuthRequestsForListOps(), AuthorizationLogic.ANY);
    DaoListFilter filter = new DaoListFilter(Include.NON_DELETED);
    if (knowledgePageType != null) {
      filter.addQueryParam("pageType", knowledgePageType.value());
    }
    EntityUtil.addDomainQueryParam(securityContext, filter, entityType);
    return new ResultList<>(
        repository.listHierarchy(filter, limitParam, securityContext, authorizer));
  }

  @GET
  @Path("/search/hierarchy")
  @Valid
  @Operation(
      operationId = "listPageHierarchySearch",
      summary = "List Page with hierarchy from Search",
      description = "Get a list of pages with hierarchy from Search.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of pages with hierarchy from Search",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = KnowledgePageResource.PageList.class)))
      })
  public ResultList<PageHierarchy> listHierarchyWithSearch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Knowledge Page Type", schema = @Schema(type = "string"))
          @QueryParam("pageType")
          PageType knowledgePageType,
      @Parameter(description = "Offset for pagination") @QueryParam("offset") @DefaultValue("0")
          int offset,
      @Parameter(description = "Limit the number of pages returned. (1 to 1000000, default = 10)")
          @DefaultValue("10")
          @QueryParam("limit")
          int limit,
      @Parameter(description = "Parent Fully Qualified Name") @QueryParam("parent") String parent,
      @Parameter(
              description =
                  "FQN of the active page to show the active page correctly in  the hierarchy , while showing other root nodes at level 1.")
          @QueryParam("activeFqn")
          String activeFqn,
      @Parameter(
              description = "Field to sort by. Supported: name, updatedAt.",
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {"name", "updatedAt"}))
          @QueryParam("sortBy")
          String sortBy,
      @Parameter(
              description = "Sort order. Supported: asc, desc. Defaults to desc.",
              schema =
                  @Schema(
                      type = "string",
                      allowableValues = {"asc", "desc"}))
          @QueryParam("sortOrder")
          String sortOrder) {
    authorizer.authorizeRequests(
        securityContext, getAuthRequestsForListOps(), AuthorizationLogic.ANY);
    SearchSortFilter sortFilter = buildHierarchySortFilter(sortBy, sortOrder);
    SubjectContext caller = DefaultAuthorizer.getSubjectContext(securityContext);
    return CommonUtil.nullOrEmpty(activeFqn)
        ? repository.getHierarchyWithSearch(
            parent, knowledgePageType, sortFilter, offset, limit, caller)
        : repository.getHierarchyWithSearchForActivePage(
            activeFqn, knowledgePageType, sortFilter, offset, limit, caller);
  }

  private static SearchSortFilter buildHierarchySortFilter(String sortBy, String sortOrder) {
    String effectiveSortBy = CommonUtil.nullOrEmpty(sortBy) ? "updatedAt" : sortBy;
    return new SearchSortFilter(
        resolveSortField(effectiveSortBy), resolveSortOrder(sortOrder), null, null);
  }

  @GET
  @Path("/{id}")
  @Operation(
      operationId = "getKnowledgePageById",
      summary = "Get a Knowledge Page",
      description = "Get a KnowledgePage by `id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "KnowledgePage",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Page.class))),
        @ApiResponse(
            responseCode = "404",
            description = "KnowledgePage for instance {id} is not found")
      })
  public Page getKnowledgePageById(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "KnowledgePage Id", schema = @Schema(type = "UUID")) @PathParam("id")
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
  @Path("/{id}/markdown")
  @Produces(MARKDOWN)
  @Operation(
      operationId = "getKnowledgePageMarkdown",
      summary = "Get a Knowledge Page as Markdown",
      description =
          "The published text as agents read it, without drafts, comments or suggestions. A catalog "
              + "item the caller may not view, or that was deleted, is given by id without its name.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The page as Markdown",
            content = @Content(mediaType = MARKDOWN)),
        @ApiResponse(
            responseCode = "404",
            description = "KnowledgePage for instance {id} is not found")
      })
  public String getKnowledgePageMarkdown(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "KnowledgePage Id", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id) {
    Page page =
        getInternal(uriInfo, securityContext, id, MARKDOWN_FIELDS, Include.NON_DELETED, null);
    return markdown.write(securityContext, page);
  }

  @GET
  @Path("/name/{fqn}")
  @Operation(
      operationId = "getKnowledgePageFqn",
      summary = "Get a KnowledgePage by name",
      description = "Get a KnowledgePage by fully qualified table name.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "KnowledgePage",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Page.class))),
        @ApiResponse(
            responseCode = "404",
            description = "KnowledgePage for instance {id} is not found")
      })
  public Page getKnowledgePageByName(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fully qualified name of the KnowledgePage",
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
  @Path("/name/{fqn}/accessRequests")
  @Operation(
      operationId = "requestKnowledgePageAccess",
      summary = "Ask for access to a KnowledgePage",
      description =
          "Asks the owners, or the domain's owners when it has none. The answer is the same when "
              + "there is no such page, so it never confirms that one exists.",
      responses = {@ApiResponse(responseCode = "202", description = "The request was taken")})
  public Response requestAccess(
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Fully qualified name of the KnowledgePage",
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn,
      @Valid CreateAccessRequest request) {
    EntityReference asker =
        Entity.getEntityReferenceByName(
            USER, securityContext.getUserPrincipal().getName(), Include.NON_DELETED);
    accessRequests.send(KNOWLEDGE_PAGE_ENTITY, fqn, asker, request.getReason());
    return Response.accepted().build();
  }

  @GET
  @Path("/{id}/versions")
  @Operation(
      operationId = "listAllKnowledgePageVersion",
      summary = "Get List of all KnowledgePage versions",
      description = "Get a list of all the versions of a KnowledgePage identified by `id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "List of KnowledgePage versions",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = EntityHistory.class)))
      })
  public EntityHistory listVersions(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "KnowledgePage Id", schema = @Schema(type = "string"))
          @PathParam("id")
          UUID id) {
    return super.listVersionsInternal(securityContext, id);
  }

  @GET
  @Path("/{id}/versions/{version}")
  @Operation(
      operationId = "getSpecificKnowledgePageVersion",
      summary = "Get a specific version of the KnowledgePage",
      description = "Get a version of the KnowledgePage by given `id`",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "KnowledgePage",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Page.class))),
        @ApiResponse(
            responseCode = "404",
            description = "KnowledgePage for instance {id} and version {version} is " + "not found")
      })
  public Page getVersion(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "KnowledgePage Id", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Parameter(
              description = "KnowledgePage version number in the form `major`.`minor`",
              schema = @Schema(type = "string", example = "0.1 or 1.1"))
          @PathParam("version")
          String version) {
    return super.getVersionInternal(securityContext, id, version);
  }

  @POST
  @Operation(
      operationId = "createKnowledgePage",
      summary = "Create a Knowledge Page",
      description = "Create a Knowledge Page.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The Knowledge Page",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Page.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response create(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreatePage create) {
    Page page = mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    return create(uriInfo, securityContext, page);
  }

  @PUT
  @Operation(
      operationId = "createOrUpdateKnowledgePage",
      summary = "Create or update a Knowledge Page",
      description =
          "Create a Knowledge Page, if it does not exist. If a knowledge page already exists, update the Knowledge Page.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The Knowledge Page",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Page.class))),
        @ApiResponse(responseCode = "400", description = "Bad request")
      })
  public Response createOrUpdate(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid CreatePage create) {
    Page page = mapper.createToEntity(create, securityContext.getUserPrincipal().getName());
    return createOrUpdate(uriInfo, securityContext, page);
  }

  @PATCH
  @Path("/{id}")
  @Operation(
      operationId = "patchKnowledgePage",
      summary = "Update a Knowledge Page",
      description = "Update an existing Knowledge Page using JsonPatch.",
      externalDocs =
          @ExternalDocumentation(
              description = "JsonPatch RFC",
              url = "https://tools.ietf.org/html/rfc6902"))
  @Consumes(MediaType.APPLICATION_JSON_PATCH_JSON)
  public Response patch(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Knowledge Page", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @RequestBody(
              description = "JsonPatch with array of operations",
              content =
                  @Content(
                      mediaType = MediaType.APPLICATION_JSON_PATCH_JSON,
                      examples = {
                        @ExampleObject(
                            "[" + "{op:remove, path:/a}," + "{op:add, path: /b, value: val}" + "]")
                      }))
          JsonPatch patch) {
    return patchInternal(uriInfo, securityContext, id, patch);
  }

  @PUT
  @Path("/{id}/followers")
  @Operation(
      operationId = "addFollower",
      summary = "Add a follower",
      description = "Add a user identified by `userId` as follower of this model",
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
  public Response addFollower(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Knowledge Page", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(
              description = "Id of the user to be added as follower",
              schema = @Schema(type = "UUID"))
          UUID userId) {
    return addFollowerInternal(securityContext, id, userId);
  }

  @PUT
  @Path("/{id}/vote")
  @Operation(
      operationId = "updateVote",
      summary = "Update Vote for a this entity",
      description = "Update vote for a entity",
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
      @Parameter(description = "Id of the Query", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Valid VoteRequest request) {
    return updateVoteInternal(securityContext, id, request);
  }

  @DELETE
  @Path("/{id}/followers/{userId}")
  @Operation(
      operationId = "deleteFollower",
      summary = "Remove a follower",
      description = "Remove the user identified `userId` as a follower of the model.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "OK",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = ChangeEvent.class))),
      })
  public Response deleteFollower(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Knowledge Page", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Parameter(
              description = "Id of the user being removed as follower",
              schema = @Schema(type = "UUID"))
          @PathParam("userId")
          UUID userId) {
    return deleteFollowerInternal(securityContext, id, userId);
  }

  @PUT
  @Path("/{id}/usage")
  @Operation(
      operationId = "addKnowledgePageUsage",
      summary = "Add Knowledge Page usage",
      description = "Add Knowledge Page usage",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "OK",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Page.class)))
      })
  public Response addKnowledgePageUsage(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Knowledge Page", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Valid List<EntityReference> entityIds) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_ALL);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    return usageResponse(
        securityContext,
        repository
            .addKnowledgePageUsage(
                uriInfo, securityContext.getUserPrincipal().getName(), id, entityIds)
            .toResponse());
  }

  @DELETE
  @Path("/{id}/usage")
  @Operation(
      operationId = "removeKnowledgePageUsage",
      summary = "remove Knowledge Page usage",
      description = "remove Knowledge Page Usage",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "OK",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Page.class)))
      })
  public Response removeKnowledgePageUsage(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the knowledge page", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id,
      @Valid List<EntityReference> entityIds) {
    OperationContext operationContext =
        new OperationContext(entityType, MetadataOperation.EDIT_ALL);
    authorizer.authorize(securityContext, operationContext, getResourceContextById(id));
    return usageResponse(
        securityContext,
        repository
            .removeKnowledgePageUsedIn(
                uriInfo, securityContext.getUserPrincipal().getName(), id, entityIds)
            .toResponse());
  }

  /** The change names the linked assets before and after, and the caller may not view them all. */
  private Response usageResponse(SecurityContext securityContext, Response written) {
    ChangeEvent event = (ChangeEvent) written.getEntity();
    FieldChange change = event.getChangeDescription().getFieldsUpdated().getFirst();
    List<EntityReference> before = referencesOf(change.getOldValue());
    List<EntityReference> after = referencesOf(change.getNewValue());
    Set<UUID> hidden =
        viewPermissionFilter.hiddenIds(
            securityContext, Stream.concat(before.stream(), after.stream()).toList());
    FieldChange shownChange =
        new FieldChange()
            .withName(change.getName())
            .withOldValue(without(hidden, before))
            .withNewValue(without(hidden, after));
    ChangeEvent shown =
        ChangeEventHandler.copyChangeEvent(event)
            .withEntity(
                VIEW.visibleTo(securityContext, viewPermissionFilter, (Page) event.getEntity()))
            .withChangeDescription(
                new ChangeDescription()
                    .withPreviousVersion(event.getPreviousVersion())
                    .withFieldsUpdated(List.of(shownChange)));
    return showing(written, shown);
  }

  private static List<EntityReference> referencesOf(Object value) {
    return value == null ? List.of() : JsonUtils.convertObjects(value, EntityReference.class);
  }

  private static List<EntityReference> without(Set<UUID> hidden, List<EntityReference> references) {
    return references.stream().filter(reference -> !hidden.contains(reference.getId())).toList();
  }

  @POST
  @Path("/{id}/extract")
  @Operation(
      operationId = "extractKnowledgePageMemories",
      summary = "Extract or retry an article's memories",
      description =
          "Queue memory extraction for an article whose extraction failed or never read its"
              + " current body. The article's owners, an owning team's members and admins only."
              + " Returns the article, Queued; the run starts once its quiet period has passed.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The article, now queued",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Page.class))),
        @ApiResponse(responseCode = "403", description = "Not an owner of the article or an admin"),
        @ApiResponse(responseCode = "404", description = "Knowledge Page not found"),
        @ApiResponse(
            responseCode = "409",
            description =
                "Already queued or being extracted, nothing to extract, or extraction unavailable"),
        @ApiResponse(
            responseCode = "503",
            description =
                "Memory extraction could not be queued. The article is left Failed to retry,"
                    + " unless concurrent writes keep that from being recorded: it then stays"
                    + " Queued, and a retry gets 409 until its body is next edited")
      })
  public Page requestExtraction(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Id of the Knowledge Page", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    MemoryExtractionAccess.requireOwnerOrAdmin(
        getInternal(uriInfo, securityContext, id, Entity.FIELD_OWNERS, Include.NON_DELETED),
        securityContext);
    PageContextProcessingEngineHolder.get().requestExtraction(id);
    EntityUtil.Fields fields = getFields(EXTRACTION_RESPONSE_FIELDS);
    return addHref(
        uriInfo,
        retainViewableReferences(
            securityContext,
            fields,
            repository.get(uriInfo, id, fields, Include.NON_DELETED, false)));
  }

  @PUT
  @Path("/restore")
  @Operation(
      operationId = "restore",
      summary = "Restore a soft deleted Knowledge Page",
      description = "Restore a soft deleted Knowledge Page.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Successfully restored the Knowledge Page ",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Page.class)))
      })
  public Response restoreQuery(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid RestoreEntity restore) {
    return restoreEntity(uriInfo, securityContext, restore.getId());
  }

  @DELETE
  @Path("/{id}")
  @Operation(
      operationId = "deleteKnowledgePage",
      summary = "Delete a Knowledge Page",
      description = "Delete a knowledge page by `id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(
            responseCode = "404",
            description = "Knowledge Page for instance {id} is not found")
      })
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Recursively delete this entity and it's children. (Default `false`)")
          @QueryParam("recursive")
          @DefaultValue("false")
          boolean recursive,
      @Parameter(
              description =
                  "Delete the page for good. (Default `true`) When `false`, the page and everything "
                      + "under it move to the archive, from where they can be restored.")
          @QueryParam("hardDelete")
          @DefaultValue("true")
          boolean hardDelete,
      @Parameter(description = "Id of the Knowledge Page", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    return delete(uriInfo, securityContext, id, recursive, hardDelete);
  }

  @DELETE
  @Path("/async/{id}")
  @Operation(
      operationId = "deleteKnowledgePageAsync",
      summary = "Asynchronously delete a Knowledge Page",
      description = "Asynchronously delete a knowledge page by `id`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(
            responseCode = "404",
            description = "Knowledge Page for instance {id} is not found")
      })
  public Response deleteByIdAsync(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Recursively delete this entity and it's children. (Default `false`)")
          @QueryParam("recursive")
          @DefaultValue("false")
          boolean recursive,
      @Parameter(
              description =
                  "Delete the page for good. (Default `true`) When `false`, the page and everything "
                      + "under it move to the archive, from where they can be restored.")
          @QueryParam("hardDelete")
          @DefaultValue("true")
          boolean hardDelete,
      @Parameter(description = "Id of the Knowledge Page", schema = @Schema(type = "UUID"))
          @PathParam("id")
          UUID id) {
    return deleteByIdAsync(uriInfo, securityContext, id, recursive, hardDelete);
  }

  @DELETE
  @Path("/name/{fqn}")
  @Operation(
      operationId = "deleteKnowledgePageByFQN",
      summary = "Delete a Knowledge Page",
      description = "Delete a KnowledgePage by `fullyQualifiedName`.",
      responses = {
        @ApiResponse(responseCode = "200", description = "OK"),
        @ApiResponse(
            responseCode = "404",
            description = "Knowledge Page for instance {fqn} is not found")
      })
  public Response delete(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description = "Recursively delete this entity and it's children. (Default `false`)")
          @QueryParam("recursive")
          @DefaultValue("false")
          boolean recursive,
      @Parameter(
              description =
                  "Delete the page for good. (Default `true`) When `false`, the page and everything "
                      + "under it move to the archive, from where they can be restored.")
          @QueryParam("hardDelete")
          @DefaultValue("true")
          boolean hardDelete,
      @Parameter(
              description = "Fully qualified name of the Knowledge Page",
              schema = @Schema(type = "string"))
          @PathParam("fqn")
          String fqn) {
    return deleteByName(uriInfo, securityContext, fqn, recursive, hardDelete);
  }

  private String getUsersFromIdList(List<String> fromIds) {
    return fromIds.stream().map(item -> "'" + item + "'").collect(Collectors.joining(","));
  }
}
