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

package org.openmetadata.service.resources.search;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.jdbi3.RoleRepository.DOMAIN_ONLY_ACCESS_ROLE;
import static org.openmetadata.service.security.DefaultAuthorizer.getSubjectContext;

import es.co.elastic.clients.elasticsearch.core.SearchResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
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
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.StreamingOutput;
import jakarta.ws.rs.core.UriInfo;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.search.OrphanCleanupResponse;
import org.openmetadata.schema.api.search.SearchStatsResponse;
import org.openmetadata.schema.api.search.SearchStatsResponse$IndexStats;
import org.openmetadata.schema.api.search.SearchStatsResponse$OrphanIndex;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.search.PreviewSearchRequest;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.searchIndex.OrphanedIndexCleaner;
import org.openmetadata.service.apps.scheduler.AppScheduler;
import org.openmetadata.service.cache.CachedSearchLayer;
import org.openmetadata.service.csv.CsvAsyncJob;
import org.openmetadata.service.csv.CsvAsyncJobArgs;
import org.openmetadata.service.csv.CsvAsyncJobManager;
import org.openmetadata.service.exception.UnhandledServerException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.monitoring.LatencyPhase;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.search.IndexManagementClient.IndexStats;
import org.openmetadata.service.search.OntologyTermSearch;
import org.openmetadata.service.search.ReadOperation;
import org.openmetadata.service.search.SearchAccessDecision;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchGateway;
import org.openmetadata.service.search.SearchHealthStatus;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.SearchResultCsvExporter;
import org.openmetadata.service.search.SearchUtils;
import org.openmetadata.service.search.indexes.SearchIndex;
import org.openmetadata.service.search.lineage.SearchHitLineageFilter;
import org.openmetadata.service.search.security.ContainerSearchNames;
import org.openmetadata.service.search.security.ContextMemorySearchEvidence;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.mask.TestCaseSearchMasker;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.AsyncService;
import org.openmetadata.service.util.AsyncService.DatabaseOperation;
import org.openmetadata.service.util.CSVExportResponse;
import org.openmetadata.service.workflows.searchIndex.ReindexingUtil;
import org.quartz.JobExecutionContext;
import org.quartz.JobKey;
import org.quartz.SchedulerException;
import os.org.opensearch.client.opensearch.core.search.Suggest;

@Slf4j
@Path("/v1/search")
@Tag(name = "Search", description = "APIs related to search and suggest.")
@Produces(MediaType.APPLICATION_JSON)
@Collection(name = "search")
@LatencyPhase
public class SearchResource {
  private static final String MUST_BE_NON_NEGATIVE = "must be greater than or equal to 0";
  private final SearchRepository searchRepository;
  private final Authorizer authorizer;
  private final ContextMemorySearchEvidence memoryEvidence;
  private final ContainerSearchNames containerNames;

  public SearchResource(Authorizer authorizer) {
    this.searchRepository = Entity.getSearchRepository();
    this.authorizer = authorizer;
    this.memoryEvidence = new ContextMemorySearchEvidence(Entity::getAuthorizer);
    this.containerNames = new ContainerSearchNames(authorizer);
  }

  @GET
  @Path("/query")
  @Operation(
      operationId = "searchEntitiesWithQuery",
      summary = "Search entities",
      description =
          "Search entities using query text. Use query params `from` and `size` for pagination. Use "
              + "`sort_field` to sort the results in `sort_order`.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "search response",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchResponse.class)))
      })
  public Response search(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(
              description =
                  "Search Query Text, Pass *text* for substring match; "
                      + "Pass without wildcards for exact match. <br/> "
                      + "1. For listing all tables or topics pass q=* <br/>"
                      + "2. For search tables or topics pass q=*search_term* <br/>"
                      + "3. For searching field names such as search by columnNames "
                      + "pass q=columnNames:address , for searching deleted entities, use q=deleted:true <br/> "
                      + "4. For searching by tag names pass q=tags.tagFQN:user.email <br/>"
                      + "5. When user selects a filter pass q=query_text AND q=tags.tagFQN:user.email "
                      + "AND platform:MYSQL <br/>"
                      + "6. Search with multiple values of same filter q=tags.tagFQN:user.email "
                      + "AND tags.tagFQN:user.address <br/> "
                      + "7. Search by service version and type q=service.type:databaseService AND version:0.1 <br/> "
                      + "8. Search Tables with Specific Constraints q=tableConstraints.constraintType.keyword:PRIMARY_KEY AND NOT tier.tagFQN:Tier.Tier1 <br/> "
                      + "9. Search with owners q=owner.displayName.keyword:owner_name <br/> "
                      + "NOTE: logic operators such as AND, OR and NOT must be in uppercase ",
              required = true)
          @DefaultValue("*")
          @QueryParam("q")
          String query,
      @Parameter(description = "ElasticSearch Index name, defaults to table_search_index")
          @DefaultValue("table")
          @QueryParam("index")
          String index,
      @Parameter(description = "Filter documents by deleted param. By default deleted is false")
          @QueryParam("deleted")
          @Deprecated(forRemoval = true)
          Boolean deleted,
      @Parameter(description = "From field to paginate the results, defaults to 0")
          @DefaultValue("0")
          @Min(value = 0, message = MUST_BE_NON_NEGATIVE)
          @QueryParam("from")
          int from,
      @Parameter(description = "Size field to limit the no.of results returned, defaults to 10")
          @DefaultValue("10")
          @Min(value = 0, message = MUST_BE_NON_NEGATIVE)
          @QueryParam("size")
          int size,
      @Parameter(
              description =
                  "Pagination cursor. Repeat once per sort value: "
                      + "?search_after=v1&search_after=v2. Each value carried as its own "
                      + "parameter so values containing ',' (e.g. a glossary term FQN) are safe.")
          @QueryParam("search_after")
          List<String> searchAfter,
      @Parameter(
              description =
                  "Sort the search results by field, available fields to "
                      + "sort weekly_stats"
                      + " , daily_stats, monthly_stats, last_updated_timestamp")
          @DefaultValue("_score")
          @QueryParam("sort_field")
          String sortFieldParam,
      @Parameter(
              description = "Sort order asc for ascending or desc for descending, defaults to desc")
          @DefaultValue("desc")
          @QueryParam("sort_order")
          String sortOrder,
      @Parameter(description = "Track Total Hits")
          @DefaultValue("false")
          @QueryParam("track_total_hits")
          boolean trackTotalHits,
      @Parameter(
              description =
                  "Elasticsearch query that will be combined with the query_string query generator from the `query` argument")
          @QueryParam("query_filter")
          String queryFilter,
      @Parameter(description = "Elasticsearch query that will be used as a post_filter")
          @QueryParam("post_filter")
          String postFilter,
      @Parameter(description = "Get document body for each hit")
          @DefaultValue("true")
          @QueryParam("fetch_source")
          boolean fetchSource,
      @Parameter(
              description =
                  "Get only selected fields of the document body for each hit. Empty value will return all fields")
          @QueryParam("include_source_fields")
          List<String> includeSourceFields,
      @Parameter(
              description =
                  "Exclude specified fields from the document body for each hit. Use this to exclude heavy fields like 'columns' for better performance")
          @QueryParam("exclude_source_fields")
          List<String> excludeSourceFields,
      @Parameter(
              description =
                  "Fetch search results in hierarchical order of children elements. By default hierarchy is not fetched. Currently only supported for glossary_term_search_index.")
          @DefaultValue("false")
          @QueryParam("getHierarchy")
          boolean getHierarchy,
      @Parameter(
              description =
                  "Explain the results of the query. Defaults to false. Only for debugging purposes.")
          @DefaultValue("false")
          @QueryParam("explain")
          boolean explain,
      @Parameter(
              description =
                  "Include aggregations in the search response. Defaults to true. Set to false to skip aggregations for faster response times when only search results are needed.")
          @DefaultValue("true")
          @QueryParam("include_aggregations")
          boolean includeAggregations)
      throws IOException {

    if (nullOrEmpty(query)) {
      query = "*";
    }
    // Add Domain Filter
    List<EntityReference> domains = new ArrayList<>();
    SubjectContext subjectContext = getSubjectContext(securityContext);
    if (!subjectContext.isAdmin()) {
      domains = subjectContext.getUserDomains();
    }

    SearchRequest request =
        new SearchRequest()
            .withQuery(query)
            .withSize(size)
            .withIndex(Entity.getSearchRepository().getIndexOrAliasName(index))
            .withFrom(from)
            .withQueryFilter(queryFilter)
            .withPostFilter(postFilter)
            .withFetchSource(fetchSource)
            .withTrackTotalHits(trackTotalHits)
            .withSortFieldParam(sortFieldParam)
            .withDeleted(deleted)
            .withSortOrder(sortOrder)
            .withIncludeSourceFields(includeSourceFields)
            .withExcludeSourceFields(excludeSourceFields)
            .withIsHierarchy(getHierarchy)
            .withDomains(domains)
            .withApplyDomainFilter(
                !subjectContext.isAdmin() && subjectContext.hasAnyRole(DOMAIN_ONLY_ACCESS_ROLE))
            .withSearchAfter(SearchUtils.searchAfter(searchAfter))
            .withExplain(explain)
            .withIncludeAggregations(includeAggregations);

    final SearchAccessDecision decision = SearchAccessDecision.capture();
    return filterSearchResponses(
        memoryEvidence.redact(cachedSearch(request, subjectContext, decision), subjectContext),
        securityContext,
        request,
        subjectContext,
        decision);
  }

  @POST
  @Path("/query")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(
      operationId = "searchEntitiesWithQueryPost",
      summary = "Search entities using a request body",
      description =
          "Same search as GET /v1/search/query but accepting inputs in the request body, so "
              + "large query filters (e.g. metrics that filter by hundreds of linked asset ids) do "
              + "not blow past the request-line size limit. The domain scope and access filters "
              + "are derived from the caller's security context and override any client-supplied "
              + "values, matching the GET contract.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "search response",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchResponse.class)))
      })
  public Response searchPost(
      @Context final SecurityContext securityContext,
      @RequestBody(description = "Search request body", required = true) @Valid
          final SearchRequest body)
      throws IOException {
    // The GET route validates pagination with @Min on its params; the body has no such annotations.
    requireNonNegative("from", body.getFrom());
    requireNonNegative("size", body.getSize());
    final SubjectContext subjectContext = getSubjectContext(securityContext);
    final boolean isAdmin = subjectContext.isAdmin();
    // Authorization-relevant fields never come from the body: the domain scope is the caller's,
    // and the index resolves to its alias exactly as the GET route does.
    final SearchRequest request =
        new SearchRequest()
            .withQuery(nullOrEmpty(body.getQuery()) ? "*" : body.getQuery())
            .withSize(body.getSize())
            .withIndex(Entity.getSearchRepository().getIndexOrAliasName(body.getIndex()))
            .withFrom(body.getFrom())
            .withQueryFilter(body.getQueryFilter())
            .withPostFilter(body.getPostFilter())
            .withFetchSource(body.getFetchSource())
            .withTrackTotalHits(body.getTrackTotalHits())
            .withSortFieldParam(body.getSortFieldParam())
            .withDeleted(body.getDeleted())
            .withSortOrder(body.getSortOrder())
            .withIncludeSourceFields(body.getIncludeSourceFields())
            .withExcludeSourceFields(body.getExcludeSourceFields())
            .withIsHierarchy(body.getIsHierarchy())
            .withDomains(isAdmin ? new ArrayList<>() : subjectContext.getUserDomains())
            .withApplyDomainFilter(!isAdmin && subjectContext.hasAnyRole(DOMAIN_ONLY_ACCESS_ROLE))
            .withSearchAfter(body.getSearchAfter())
            .withExplain(body.getExplain())
            .withIncludeAggregations(body.getIncludeAggregations());
    final SearchAccessDecision decision = SearchAccessDecision.capture();
    return filterSearchResponses(
        memoryEvidence.redact(cachedSearch(request, subjectContext, decision), subjectContext),
        securityContext,
        request,
        subjectContext,
        decision);
  }

  /**
   * The search response as the caller may see it. {@code decision} is the Search enforcement
   * decision the hits were read under, so what the hits name follows the same decision.
   */
  private Response filterSearchResponses(
      Response response,
      SecurityContext securityContext,
      SearchRequest request,
      SubjectContext subject,
      SearchAccessDecision decision)
      throws IOException {
    final var filtered =
        SearchHitLineageFilter.filter(
            containerNames.redact(
                filterTestCaseResponses(response, securityContext, request),
                securityContext,
                request.getSortFieldParam()),
            authorizer,
            securityContext,
            subject,
            decision);
    return subject.isAdmin()
            && searchRepository
                .getEntityTypesForIndex(request.getIndex())
                .contains(Entity.ONTOLOGY_CONCEPT)
        ? OntologyTermSearch.withAdminBindingNames(filtered)
        : filtered;
  }

  private Response filterTestCaseResponses(
      Response response, SecurityContext securityContext, SearchRequest request) {
    return TestCaseSearchMasker.maskSearch(
        response, authorizer, securityContext, searchRepository, request);
  }

  private Response cachedSearch(
      SearchRequest request, SubjectContext subjectContext, SearchAccessDecision decision)
      throws IOException {
    return cachedSearch(request, subjectContext, CachedSearchLayer.Operation.QUERY, decision);
  }

  private Response cachedSearch(
      SearchRequest request,
      SubjectContext subjectContext,
      CachedSearchLayer.Operation operation,
      SearchAccessDecision decision)
      throws IOException {
    // Auth-aware response cache (Item 1). Bots bypass — they do bulk indexing reads with
    // cardinalities that would pollute the user-keyed cache. Uses the layer's loadOrCompute
    // to get single-flight semantics: 100 concurrent users hitting the same uncached query
    // collapse to one ES call instead of 100 (P2.3).
    org.openmetadata.service.cache.CachedSearchLayer searchCache =
        org.openmetadata.service.cache.CacheBundle.getCachedSearchLayer();
    String principal = subjectContext.user() != null ? subjectContext.user().getName() : null;
    boolean cacheable = searchCache != null && searchCache.enabled() && !subjectContext.isBot();
    if (!cacheable) {
      return executeSearch(request, subjectContext, operation, decision);
    }

    // Filter embedded references after reading the engine cache so each response checks current
    // access.
    //
    // The supplier captures the Response object into `capturedResponse[0]` so a non-cacheable
    // outcome (non-200 or non-String body) can be returned directly without a SECOND call to
    // searchRepository.search() — the previous implementation re-called search() on the error
    // path, doubling backend load for every error / non-200 response.
    final Response[] capturedResponse = new Response[1];
    final java.io.IOException[] thrown = new java.io.IOException[1];
    String body =
        searchCache.loadOrCompute(
            request,
            principal,
            operation,
            () -> {
              try {
                Response upstream = executeSearch(request, subjectContext, operation, decision);
                capturedResponse[0] = upstream;
                if (upstream.getStatus() != 200) {
                  return null; // don't cache non-200; loadOrCompute treats null as "no cache write"
                }
                Object entity = upstream.getEntity();
                return entity instanceof String s ? s : null;
              } catch (java.io.IOException ioe) {
                thrown[0] = ioe;
                return null;
              }
            });
    if (thrown[0] != null) {
      throw thrown[0];
    }
    if (body != null) {
      // Cache hit OR fresh write succeeded — return the cached/just-computed body.
      return Response.ok(body, MediaType.APPLICATION_JSON_TYPE).build();
    }
    if (capturedResponse[0] != null) {
      // The supplier ran for this caller and produced a non-cacheable response (non-200 or
      // non-String entity). Return it directly — no second backend call.
      return capturedResponse[0];
    }
    // Edge case: single-flight wait — another caller ran the supplier for our key and its
    // response was non-cacheable, so the cache stayed empty and we received body=null. Fall
    // through to a live call (this is rare and only affects the second+ caller of a query
    // that's currently returning errors).
    return executeSearch(request, subjectContext, operation, decision);
  }

  private Response executeSearch(
      SearchRequest request,
      SubjectContext subjectContext,
      CachedSearchLayer.Operation operation,
      SearchAccessDecision decision)
      throws IOException {
    SearchGateway gateway = searchRepository.getSearchGateway();
    AccessScope scope = AccessScope.forUser(subjectContext);
    return operation == CachedSearchLayer.Operation.ENTITY_TYPE_COUNTS
        ? gateway.countByType(request, request.getIndex(), scope)
        : gateway.search(request, scope, decision);
  }

  @GET
  @Path("/export")
  @Produces("text/csv; charset=utf-8")
  @Operation(
      operationId = "exportSearchResults",
      summary = "Export search results as CSV (streaming)",
      description =
          "Exports the current search results as a streaming CSV download. "
              + "The response is streamed directly to the client without buffering the entire result set in memory.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "CSV file stream",
            content = @Content(mediaType = "text/csv; charset=utf-8"))
      })
  public Response exportSearchResults(
      @Context SecurityContext securityContext,
      @Parameter(description = "Search Query Text") @DefaultValue("*") @QueryParam("q")
          String query,
      @Parameter(description = "ElasticSearch Index name, defaults to table")
          @DefaultValue("table")
          @QueryParam("index")
          String index,
      @Parameter(description = "Filter documents by deleted param. By default deleted is false")
          @QueryParam("deleted")
          Boolean deleted,
      @Parameter(
              description =
                  "Elasticsearch query that will be combined with the query_string query generator from the `query` argument")
          @QueryParam("query_filter")
          String queryFilter,
      @Parameter(description = "Elasticsearch query that will be used as a post_filter")
          @QueryParam("post_filter")
          String postFilter,
      @Parameter(description = "Sort the search results by field")
          @DefaultValue("_score")
          @QueryParam("sort_field")
          String sortFieldParam,
      @Parameter(
              description = "Sort order asc for ascending or desc for descending, defaults to desc")
          @DefaultValue("desc")
          @QueryParam("sort_order")
          String sortOrder,
      @Parameter(
              description =
                  "Maximum number of rows to export. When null, exports all matching results up to the hard cap.")
          @QueryParam("size")
          Integer size,
      @Parameter(
              description =
                  "Starting offset for export. Use with size to export a specific page of results (e.g., from=30&size=15 for page 3).")
          @DefaultValue("0")
          @QueryParam("from")
          int from)
      throws IOException {

    SubjectContext subjectContext = getSubjectContext(securityContext);
    SearchRequest request =
        buildExportSearchRequest(
            subjectContext,
            query,
            index,
            deleted,
            queryFilter,
            postFilter,
            sortFieldParam,
            sortOrder);

    int totalHits = searchRepository.countSearchResults(request, subjectContext);
    final int effectiveTotal =
        Math.max(
            (size != null && size > 0) ? Math.min(size, totalHits - from) : totalHits - from, 0);

    if (effectiveTotal > SearchResultCsvExporter.MAX_EXPORT_ROWS) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity(
              String.format(
                  "Results contain %d rows, max is %d. Please add filters to reduce the result set.",
                  effectiveTotal, SearchResultCsvExporter.MAX_EXPORT_ROWS))
          .type(MediaType.TEXT_PLAIN)
          .build();
    }

    StreamingOutput stream =
        output ->
            searchRepository.exportSearchResultsCsvStream(
                request, subjectContext, effectiveTotal, from, output);

    return Response.ok(stream)
        .header("Content-Disposition", "attachment; filename=\"search_export.csv\"")
        .build();
  }

  private SearchRequest buildExportSearchRequest(
      SubjectContext subjectContext,
      String query,
      String index,
      Boolean deleted,
      String queryFilter,
      String postFilter,
      String sortFieldParam,
      String sortOrder) {
    return SearchResultCsvExporter.buildExportSearchRequest(
        subjectContext, query, index, deleted, queryFilter, postFilter, sortFieldParam, sortOrder);
  }

  @GET
  @Path("/export/async")
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(
      operationId = "exportSearchResultsAsync",
      summary = "Export search results as a background CSV job",
      description =
          "Queues a background job that exports the matching search results to CSV. "
              + "Track it via /v1/csvAsyncJobs and download the file from "
              + "/v1/csvAsyncJobs/{jobId}/result once completed.",
      responses = {
        @ApiResponse(
            responseCode = "202",
            description = "Export job accepted",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = CSVExportResponse.class)))
      })
  public Response exportSearchResultsAsync(
      @Context SecurityContext securityContext,
      @Parameter(description = "Search Query Text") @DefaultValue("*") @QueryParam("q")
          String query,
      @Parameter(description = "ElasticSearch Index name, defaults to table")
          @DefaultValue("table")
          @QueryParam("index")
          String index,
      @Parameter(description = "Filter documents by deleted param. By default deleted is false")
          @QueryParam("deleted")
          Boolean deleted,
      @Parameter(description = "Elasticsearch query appended to the query string generator")
          @QueryParam("query_filter")
          String queryFilter,
      @Parameter(description = "Elasticsearch query that will be used as a post_filter")
          @QueryParam("post_filter")
          String postFilter,
      @Parameter(description = "Sort the search results by field")
          @DefaultValue("_score")
          @QueryParam("sort_field")
          String sortFieldParam,
      @Parameter(description = "Sort order asc or desc, defaults to desc")
          @DefaultValue("desc")
          @QueryParam("sort_order")
          String sortOrder,
      @Parameter(description = "Maximum number of rows to export") @QueryParam("size") Integer size,
      @Parameter(description = "Starting offset for the export")
          @DefaultValue("0")
          @QueryParam("from")
          int from) {
    SubjectContext subjectContext = getSubjectContext(securityContext);
    // The job searches later, so a search it would refuse is refused now rather than as a failed
    // job.
    searchRepository
        .getSearchGateway()
        .requireReadable(
            new ReadOperation.SearchForExport(
                buildExportSearchRequest(
                    subjectContext,
                    query,
                    index,
                    deleted,
                    queryFilter,
                    postFilter,
                    sortFieldParam,
                    sortOrder)),
            AccessScope.forUser(subjectContext));
    CsvAsyncJobArgs.SearchExportArgs searchExport =
        new CsvAsyncJobArgs.SearchExportArgs()
            .setQuery(query)
            .setIndex(index)
            .setDeleted(deleted)
            .setQueryFilter(queryFilter)
            .setPostFilter(postFilter)
            .setSortField(sortFieldParam)
            .setSortOrder(sortOrder)
            .setSize(size)
            .setFrom(from);
    CsvAsyncJob job =
        CsvAsyncJobManager.getInstance()
            .createSearchExportJob(index, subjectContext.user().getName(), searchExport);
    CSVExportResponse response =
        new CSVExportResponse(job.getJobId(), "Export initiated successfully.");
    return Response.accepted().entity(response).type(MediaType.APPLICATION_JSON).build();
  }

  @POST
  @Path("/preview")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Operation(
      operationId = "previewSearch",
      summary = "Preview Search Results",
      description =
          "Preview search results based on provided SearchSettings without saving changes.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Search preview response",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchResponse.class)))
      })
  public Response previewSearch(
      @Context SecurityContext securityContext,
      @RequestBody(description = "Preview request containing search settings", required = true)
          PreviewSearchRequest previewRequest)
      throws IOException {
    // Preview runs with caller-supplied search settings, which can be made expensive enough to
    // stall
    // the cluster; it is an admin tool for tuning those settings, so only admins may call it.
    authorizer.authorizeAdmin(securityContext);
    requireNonNegative("from", previewRequest.getFrom());
    requireNonNegative("size", previewRequest.getSize());

    SubjectContext subjectContext = getSubjectContext(securityContext);

    SearchRequest searchRequest =
        new SearchRequest()
            .withQuery(previewRequest.getQuery())
            .withSize(previewRequest.getSize())
            .withIndex(Entity.getSearchRepository().getIndexOrAliasName(previewRequest.getIndex()))
            .withFrom(previewRequest.getFrom())
            .withQueryFilter(previewRequest.getQueryFilter())
            .withPostFilter(previewRequest.getPostFilter())
            .withDeleted(previewRequest.getDeleted())
            .withFetchSource(previewRequest.getFetchSource())
            .withTrackTotalHits(previewRequest.getTrackTotalHits())
            .withSortFieldParam(previewRequest.getSortField())
            .withSortOrder(previewRequest.getSortOrder().value())
            .withIncludeSourceFields(previewRequest.getIncludeSourceFields())
            .withExplain(previewRequest.getExplain());

    return searchRepository
        .getSearchGateway()
        .previewSearch(
            searchRequest, previewRequest.getSearchSettings(), AccessScope.forUser(subjectContext));
  }

  private static void requireNonNegative(String fieldName, Integer value) {
    if (value != null && value < 0) {
      throw new BadRequestException(String.format("%s %s", fieldName, MUST_BE_NON_NEGATIVE));
    }
  }

  @GET
  @Path("/nlq/query")
  @Operation(
      operationId = "searchEntitiesWithNLQ",
      summary = "Search entities using Natural Language Query (NLQ)",
      description =
          "Search entities using Natural Language Queries (NLQ) with full search capabilities.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "NLQ search response",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchResponse.class)))
      })
  public Response searchWithNLQ(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "NLQ query string in natural language") @QueryParam("q")
          String nlqQuery,
      @Parameter(description = "ElasticSearch Index name, defaults to table_search_index")
          @DefaultValue("table")
          @QueryParam("index")
          String index,
      @Parameter(description = "Filter documents by deleted param. By default deleted is false")
          @DefaultValue("false")
          @QueryParam("deleted")
          boolean deleted,
      @Parameter(description = "From field to paginate the results, defaults to 0")
          @DefaultValue("0")
          @Min(value = 0, message = MUST_BE_NON_NEGATIVE)
          @QueryParam("from")
          int from,
      @Parameter(description = "Size field to limit the no.of results returned, defaults to 10")
          @DefaultValue("10")
          @Min(value = 0, message = MUST_BE_NON_NEGATIVE)
          @QueryParam("size")
          int size,
      @Parameter(
              description =
                  "Pagination cursor. Repeat once per sort value: "
                      + "?search_after=v1&search_after=v2.")
          @QueryParam("search_after")
          List<String> searchAfter,
      @Parameter(description = "Sort the search results by field")
          @DefaultValue("_score")
          @QueryParam("sort_field")
          String sortFieldParam,
      @Parameter(
              description = "Sort order asc for ascending or desc for descending, defaults to desc")
          @DefaultValue("desc")
          @QueryParam("sort_order")
          String sortOrder,
      @Parameter(description = "Track Total Hits")
          @DefaultValue("false")
          @QueryParam("track_total_hits")
          boolean trackTotalHits,
      @Parameter(description = "Additional filters to apply") @QueryParam("query_filter")
          String queryFilter,
      @Parameter(description = "Post-filters to apply") @QueryParam("post_filter")
          String postFilter,
      @Parameter(description = "Get document body for each hit")
          @DefaultValue("true")
          @QueryParam("fetch_source")
          boolean fetchSource,
      @Parameter(description = "Get only selected fields of the document body")
          @QueryParam("include_source_fields")
          List<String> includeSourceFields,
      @Parameter(description = "Exclude specified fields from the document body for each hit")
          @QueryParam("exclude_source_fields")
          List<String> excludeSourceFields,
      @Parameter(description = "Fetch results in hierarchical order")
          @DefaultValue("false")
          @QueryParam("getHierarchy")
          boolean getHierarchy,
      @Parameter(description = "Explain the results of the query")
          @DefaultValue("false")
          @QueryParam("explain")
          boolean explain)
      throws IOException {

    // Add Domain Filter
    List<EntityReference> domains = new ArrayList<>();
    SubjectContext subjectContext = getSubjectContext(securityContext);
    if (!subjectContext.isAdmin()) {
      domains = subjectContext.getUserDomains();
    }

    SearchRequest request =
        new SearchRequest()
            .withQuery(nlqQuery)
            .withSize(size)
            .withIndex(Entity.getSearchRepository().getIndexOrAliasName(index))
            .withFrom(from)
            .withQueryFilter(queryFilter)
            .withPostFilter(postFilter)
            .withFetchSource(fetchSource)
            .withTrackTotalHits(trackTotalHits)
            .withSortFieldParam(sortFieldParam)
            .withDeleted(deleted)
            .withSortOrder(sortOrder)
            .withIncludeSourceFields(includeSourceFields)
            .withExcludeSourceFields(excludeSourceFields)
            .withIsHierarchy(getHierarchy)
            .withDomains(domains)
            .withApplyDomainFilter(
                !subjectContext.isAdmin() && subjectContext.hasAnyRole(DOMAIN_ONLY_ACCESS_ROLE))
            .withSearchAfter(SearchUtils.searchAfter(searchAfter))
            .withExplain(explain);

    final SearchAccessDecision decision = SearchAccessDecision.capture();
    return filterSearchResponses(
        searchRepository.searchWithNLQ(request, subjectContext),
        securityContext,
        request,
        subjectContext,
        decision);
  }

  @GET
  @Path("/get/{index}/doc/{id}")
  @Operation(
      operationId = "searchEntityInEsIndexWithId",
      summary = "Search entities in ES index with Id",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "search response",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchResponse.class)))
      })
  public Response searchEntityInEsIndexWithId(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "document Id", schema = @Schema(type = "UUID")) @PathParam("id")
          UUID id,
      @Parameter(description = "Index Name", schema = @Schema(type = "string")) @PathParam("index")
          String indexName)
      throws IOException {
    // A raw document from any index, read by id with no policy filter; for admins and bots only.
    authorizer.authorizeAdminOrBot(securityContext);
    return searchRepository.getDocument(indexName, id);
  }

  @GET
  @Path("/fieldQuery")
  @Operation(
      operationId = "searchEntitiesWithSpecificFieldAndValue",
      summary = "Search entities",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "search response",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchResponse.class)))
      })
  public Response searchByField(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "field name") @QueryParam("fieldName") String fieldName,
      @Parameter(description = "field value") @QueryParam("fieldValue") String fieldValue,
      @Parameter(description = "Search Index name, defaults to table_search_index")
          @DefaultValue("table")
          @QueryParam("index")
          String index,
      @Parameter(description = "Filter documents by deleted param. By default deleted is false")
          @DefaultValue("false")
          @QueryParam("deleted")
          boolean deleted,
      @Parameter(description = "From field to paginate the results, defaults to 0")
          @DefaultValue("0")
          @Min(value = 0, message = MUST_BE_NON_NEGATIVE)
          @QueryParam("from")
          int from,
      @Parameter(description = "Size field to limit the no.of results returned, defaults to 10")
          @DefaultValue("10")
          @Min(value = 0, message = MUST_BE_NON_NEGATIVE)
          @QueryParam("size")
          int size)
      throws IOException {

    final var subject = getSubjectContext(securityContext);
    final SearchAccessDecision decision = SearchAccessDecision.capture();
    return filterSearchResponses(
        searchRepository
            .getSearchGateway()
            .searchByField(
                fieldName, fieldValue, index, deleted, from, size, AccessScope.forUser(subject)),
        securityContext,
        new SearchRequest().withIndex(index),
        subject,
        decision);
  }

  @GET
  @Path("/sourceUrl")
  @Operation(
      operationId = "searchEntitiesWithSourceUrl",
      summary = "Search entities",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "search response",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchResponse.class)))
      })
  public Response searchBySourceUrl(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "source url") @QueryParam("sourceUrl") String sourceUrl)
      throws IOException {

    final var subject = getSubjectContext(securityContext);
    final SearchAccessDecision decision = SearchAccessDecision.capture();
    return filterSearchResponses(
        searchRepository
            .getSearchGateway()
            .searchBySourceUrl(sourceUrl, AccessScope.forSecurityContext(securityContext)),
        securityContext,
        new SearchRequest().withIndex("all"),
        subject,
        decision);
  }

  @GET
  @Path("/aggregate")
  @Operation(
      operationId = "getAggregateFields",
      summary = "Get aggregated fields",
      description = "Get aggregated fields from entities.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Table Aggregate API",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = Suggest.class)))
      })
  public Response aggregate(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @DefaultValue("table") @QueryParam("index") String index,
      @Parameter(description = "Field in an entity.") @QueryParam("field") String fieldName,
      @Parameter(description = "value for searching in aggregation")
          @DefaultValue("")
          @QueryParam("value")
          String value,
      @Parameter(description = "List of fields to fetch from _source per bucket.")
          @QueryParam("sourceFields")
          String sourceFieldsParam,
      @Parameter(
              description =
                  "Search Query Text, Pass *text* for substring match; "
                      + "Pass without wildcards for exact match. <br/> "
                      + "1. For listing all tables or topics pass q=* <br/>"
                      + "2. For search tables or topics pass q=*search_term* <br/>"
                      + "3. For searching field names such as search by columnNames "
                      + "pass q=columnNames:address, for searching deleted entities, use q=deleted:true <br/>"
                      + "4. For searching by tag names pass q=tags.tagFQN:user.email <br/>"
                      + "5. When user selects a filter pass q=query_text AND tags.tagFQN:user.email "
                      + "AND platform:MYSQL <br/>"
                      + "6. Search with multiple values of same filter q=tags.tagFQN:user.email "
                      + "AND tags.tagFQN:user.address <br/>"
                      + "NOTE: logic operators such as AND, OR and NOT must be in uppercase ",
              required = true)
          @QueryParam("q")
          String query,
      @Parameter(description = "Size field to limit the no.of results returned, defaults to 10")
          @DefaultValue("10")
          @QueryParam("size")
          int size,
      @DefaultValue("false") @QueryParam("deleted") boolean deleted,
      @Parameter(description = "Free-text search query to scope aggregation results")
          @QueryParam("queryText")
          String queryText)
      throws IOException {

    AggregationRequest aggregationRequest =
        new AggregationRequest()
            .withQuery(query)
            .withSize(size)
            .withIndex(index)
            .withFieldName(fieldName)
            .withFieldValue(value)
            .withSourceFields(SearchUtils.sourceFields(sourceFieldsParam))
            .withDeleted(deleted)
            .withQueryText(queryText);

    return aggregateAsCallerMaySee(aggregationRequest, securityContext);
  }

  @POST
  @Path("/aggregate")
  @Operation(
      operationId = "aggregateSearchRequest",
      summary = "Get aggregated Search Request",
      description = "Get aggregated fields from entities.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Table Aggregate API",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchResponse.class)))
      })
  public Response aggregateSearchRequest(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Valid AggregationRequest aggregationRequest)
      throws IOException {
    return aggregateAsCallerMaySee(aggregationRequest, securityContext);
  }

  /** Bucket top hits return document sources, so what they name follows the caller's access. */
  private Response aggregateAsCallerMaySee(
      AggregationRequest aggregationRequest, SecurityContext securityContext) throws IOException {
    containerNames.requireGroupable(
        aggregationRequest.getFieldName(),
        searchRepository.getEntityTypesForIndex(aggregationRequest.getIndex()),
        securityContext);
    final SubjectContext subjectContext = getSubjectContext(securityContext);
    final SearchAccessDecision decision = SearchAccessDecision.capture();
    final String sortField =
        aggregationRequest.getTopHits() == null
            ? null
            : aggregationRequest.getTopHits().getSortField();
    return SearchHitLineageFilter.filter(
        containerNames.redact(
            TestCaseSearchMasker.maskAggregation(
                aggregationRequest,
                authorizer,
                securityContext,
                new TestCaseSearchMasker.AggregationContext(searchRepository, subjectContext)),
            securityContext,
            sortField),
        authorizer,
        securityContext,
        subjectContext,
        decision);
  }

  @GET
  @Path("/entityTypes")
  @Operation(
      operationId = "getIndexedEntityTypes",
      summary = "List the entity types that have a search index",
      description =
          "Entity types registered in the index mapping for this deployment, sorted. Includes "
              + "distribution-specific indexes (e.g. Collate-only entity types) because the "
              + "registry is merged from the classpath at startup. This is the same set that "
              + "reindexing expands \"all\" into, so clients can offer an entity picker without "
              + "hardcoding a list that goes stale.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Sorted list of entity types",
            content =
                @Content(
                    mediaType = "application/json",
                    array = @ArraySchema(schema = @Schema(type = "string")))),
        @ApiResponse(responseCode = "403", description = "No view permission on Application")
      })
  public List<String> getIndexedEntityTypes(@Context SecurityContext securityContext) {
    // Gate on Application view, not admin: SettingsRouter renders the app details page for
    // `isAdminUser || hasViewPermissions(APPLICATION)` and that page fetches the config schema on
    // every mount, so an admin-only check here would 403 a legitimate viewer on a request they
    // never triggered.
    OperationContext operationContext =
        new OperationContext(Entity.APPLICATION, MetadataOperation.VIEW_BASIC);
    authorizer.authorize(
        securityContext, operationContext, new ResourceContext<>(Entity.APPLICATION));

    return List.copyOf(searchRepository.getIndexedEntityTypes());
  }

  @GET
  @Path("/entityTypeCounts")
  @Operation(
      operationId = "getEntityTypeCounts",
      summary = "Get exact entity type counts",
      description =
          "Get exact counts of entities by type for a given search query. This endpoint provides accurate counts when searching across all entity types.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Entity type counts response",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchResponse.class)))
      })
  public Response getEntityTypeCounts(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Search query text", required = true) @QueryParam("q") String query,
      @Parameter(description = "Index to search in (all, dataAsset, table, etc.)")
          @DefaultValue("dataAsset")
          @QueryParam("index")
          String index,
      @Parameter(description = "Filter documents by deleted param. By default deleted is false")
          @QueryParam("deleted")
          Boolean deleted,
      @Parameter(
              description =
                  "Elasticsearch query that will be combined with the query_string query generator from the `query` argument")
          @QueryParam("query_filter")
          String queryFilter,
      @Parameter(description = "Elasticsearch query that will be used as a post_filter")
          @QueryParam("post_filter")
          String postFilter,
      @Parameter(description = "Include the global top hit as an Explore tab-selection hint")
          @DefaultValue("false")
          @QueryParam("include_top_hit")
          boolean includeTopHit)
      throws IOException {

    if (nullOrEmpty(query)) {
      query = "*";
    }

    List<EntityReference> domains = new ArrayList<>();
    SubjectContext subjectContext = getSubjectContext(securityContext);
    if (!subjectContext.isAdmin()) {
      domains = subjectContext.getUserDomains();
    }

    SearchRequest request =
        new SearchRequest()
            .withQuery(query)
            .withSize(includeTopHit ? 1 : 0)
            .withFrom(0)
            .withDeleted(deleted)
            .withFetchSource(false)
            .withTrackTotalHits(true)
            .withQueryFilter(queryFilter)
            .withPostFilter(postFilter)
            .withDomains(domains)
            .withApplyDomainFilter(
                !subjectContext.isAdmin() && subjectContext.hasAnyRole(DOMAIN_ONLY_ACCESS_ROLE))
            .withIncludeAggregations(false);

    request.setIndex(index);
    return cachedSearch(
        request,
        subjectContext,
        CachedSearchLayer.Operation.ENTITY_TYPE_COUNTS,
        SearchAccessDecision.capture());
  }

  @POST
  @Path("/reindexEntities")
  @Operation(
      operationId = "reindexOnlySelectedEntities.",
      summary = "Only Reindex the selected entities in Elasticsearch.",
      description =
          "Only Reindex the selected entities in Elasticsearch. Maximum 500 entities per request. Job timeout: 30 minutes.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Reindex process started.",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchResponse.class))),
        @ApiResponse(
            responseCode = "400",
            description = "Bad request - too many entities or invalid input.")
      })
  public Response reindexEntities(
      @Context UriInfo uriInfo,
      @Context SecurityContext securityContext,
      @Parameter(description = "Job timeout in minutes (default: 30, max: 60)")
          @DefaultValue("5")
          @QueryParam("timeoutMinutes")
          int timeoutMinutes,
      @Valid List<EntityReference> entities) {
    authorizer.authorizeAdminOrBot(securityContext);
    final int maxEntitiesPerRequest = 500;
    final int maxTimeoutMinutes = 10;

    if (entities == null || entities.isEmpty()) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity("Entity list cannot be empty")
          .build();
    }

    if (entities.size() > maxEntitiesPerRequest) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity(
              String.format(
                  "Too many entities requested: %d. Maximum allowed: %d",
                  entities.size(), maxEntitiesPerRequest))
          .build();
    }

    if (timeoutMinutes < 1 || timeoutMinutes > maxTimeoutMinutes) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity(
              String.format(
                  "Invalid timeout: %d minutes. Must be between 1 and %d",
                  timeoutMinutes, maxTimeoutMinutes))
          .build();
    }

    Future<?> future =
        AsyncService.getInstance()
            .submitCancellableDatabaseTask(
                DatabaseOperation.SEARCH_OPERATION,
                "entities:" + entities.size(),
                () -> {
                  int totalEntities = entities.size();
                  int successCount = 0;
                  int failureCount = 0;
                  int skippedCount = 0;
                  List<String> failures = new ArrayList<>();
                  long startTime = System.currentTimeMillis();

                  LOG.info(
                      "Starting reindex job for {} entities. Timeout: {} minutes",
                      totalEntities,
                      timeoutMinutes);

                  for (EntityReference ref : entities) {
                    try {
                      String entityId = ref.getId().toString();
                      String entityType = ref.getType();
                      IndexMapping indexMapping = searchRepository.getIndexMapping(entityType);

                      if (indexMapping == null) {
                        LOG.warn(
                            "Skipping entity {} ({}): No index mapping found for type {}",
                            ref.getFullyQualifiedName(),
                            entityId,
                            entityType);
                        skippedCount++;
                        continue;
                      }

                      if (OntologyTermSearch.isTerm(entityType)) {
                        searchRepository.reindexOntologyTerm(ref);
                        successCount++;
                        continue;
                      }

                      String fields =
                          String.join(",", ReindexingUtil.getSearchIndexFields(entityType));
                      EntityInterface<?> entity = Entity.getEntity(ref, fields, Include.ALL);

                      String indexName =
                          indexMapping.getIndexName(searchRepository.getClusterAlias());
                      SearchIndex searchIndex =
                          searchRepository.getSearchIndexFactory().buildIndex(entityType, entity);
                      String doc = JsonUtils.pojoToJson(searchIndex.buildSearchIndexDoc());

                      long docSizeBytes = doc.getBytes().length;
                      long maxContentLength = 100L * 1024 * 1024;

                      if (docSizeBytes > maxContentLength) {
                        LOG.warn(
                            "Entity {} ({}) size {} bytes exceeds http.max_content_length ({}). Attempting to reindex with reduced payload.",
                            ref.getFullyQualifiedName(),
                            entityId,
                            docSizeBytes,
                            maxContentLength);

                        EntityInterface<?> reducedEntity =
                            Entity.getEntity(
                                ref,
                                "id,name,fullyQualifiedName,displayName,description,owners,tags,deleted",
                                Include.NON_DELETED);
                        SearchIndex reducedSearchIndex =
                            searchRepository
                                .getSearchIndexFactory()
                                .buildIndex(entityType, reducedEntity);
                        doc = JsonUtils.pojoToJson(reducedSearchIndex.buildSearchIndexDoc());

                        long reducedSize = doc.getBytes().length;
                        if (reducedSize > maxContentLength) {
                          LOG.error(
                              "Even with reduced payload, entity {} ({}) size {} bytes exceeds limit. Skipping.",
                              ref.getFullyQualifiedName(),
                              entityId,
                              reducedSize);
                          failures.add(
                              String.format(
                                  "%s (%s): Document too large (%d bytes)",
                                  ref.getFullyQualifiedName(), entityId, reducedSize));
                          failureCount++;
                          continue;
                        }
                        LOG.info(
                            "Successfully reduced entity size from {} to {} bytes",
                            docSizeBytes,
                            reducedSize);
                      }

                      searchRepository.getSearchClient().deleteEntity(indexName, entityId);
                      LOG.debug(
                          "Deleted entity {} ({}) from index {}",
                          ref.getFullyQualifiedName(),
                          entityId,
                          indexName);
                      searchRepository.getSearchClient().createEntity(indexName, entityId, doc);
                      LOG.debug(
                          "Recreated entity {} ({}) in index {}",
                          ref.getFullyQualifiedName(),
                          entityId,
                          indexName);

                      successCount++;

                      if ((successCount + failureCount) % 10 == 0) {
                        LOG.info(
                            "Reindex progress: {}/{} completed (Success: {}, Failed: {}, Skipped: {})",
                            successCount + failureCount + skippedCount,
                            totalEntities,
                            successCount,
                            failureCount,
                            skippedCount);
                      }

                    } catch (Exception e) {
                      failureCount++;
                      String errorMsg =
                          String.format(
                              "%s (%s): %s",
                              ref.getFullyQualifiedName(), ref.getId(), e.getMessage());
                      failures.add(errorMsg);
                      LOG.error(
                          "Failed to reindex entity {} ({}): {}",
                          ref.getFullyQualifiedName(),
                          ref.getId(),
                          e.getMessage(),
                          e);
                    }
                  }

                  long durationMinutes = (System.currentTimeMillis() - startTime) / 60000;
                  LOG.info(
                      "Reindex job completed in {} minutes. Total: {}, Success: {}, Failed: {}, Skipped: {}",
                      durationMinutes,
                      totalEntities,
                      successCount,
                      failureCount,
                      skippedCount);

                  if (!failures.isEmpty()) {
                    LOG.warn("Failed entities: {}", String.join("; ", failures));
                  }
                  return null;
                });

    AsyncService.getInstance()
        .getExecutorService()
        .submit(
            () -> {
              try {
                future.get(timeoutMinutes, TimeUnit.MINUTES);
              } catch (TimeoutException e) {
                future.cancel(true);
                LOG.error(
                    "Reindex job timed out after {} minutes and was cancelled", timeoutMinutes);
              } catch (Exception e) {
                LOG.error("Reindex job failed with error: {}", e.getMessage(), e);
              }
            });

    return Response.ok()
        .entity(
            String.format(
                "Reindex process started for %d entities with %d minute timeout. Check logs for progress updates.",
                entities.size(), timeoutMinutes))
        .build();
  }

  private String formatBytes(long bytes) {
    if (bytes < 1024) return bytes + " B";
    if (bytes < 1024 * 1024) return String.format("%.2f KB", bytes / 1024.0);
    if (bytes < 1024 * 1024 * 1024) return String.format("%.2f MB", bytes / (1024.0 * 1024));
    return String.format("%.2f GB", bytes / (1024.0 * 1024 * 1024));
  }

  @GET
  @Path("/stats")
  @Operation(
      operationId = "getSearchStats",
      summary = "Get search cluster statistics",
      description =
          "Get statistics about the search cluster including indexes, shards, and orphan indexes.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Search statistics",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = SearchStatsResponse.class)))
      })
  public Response getSearchStats(@Context SecurityContext securityContext) throws IOException {
    authorizer.authorizeAdminOrBot(securityContext);
    SearchClient searchClient = searchRepository.getSearchClient();
    List<IndexStats> allIndexStats = searchClient.getAllIndexStats();
    SearchHealthStatus healthStatus = searchClient.getSearchHealthStatus();
    String clusterHealth = "healthy".equals(healthStatus.getStatus()) ? "GREEN" : "RED";

    long totalDocs = 0;
    long totalSize = 0;
    int totalPrimaryShards = 0;
    int totalReplicaShards = 0;
    List<SearchStatsResponse$IndexStats> indexStatsList = new java.util.ArrayList<>();

    for (IndexStats stats : allIndexStats) {
      totalDocs += stats.documents();
      totalSize += stats.sizeInBytes();
      totalPrimaryShards += stats.primaryShards();
      totalReplicaShards += stats.replicaShards();

      SearchStatsResponse$IndexStats indexStat = new SearchStatsResponse$IndexStats();
      indexStat.setName(stats.name());
      indexStat.setDocuments(stats.documents());
      indexStat.setPrimaryShards(stats.primaryShards());
      indexStat.setReplicaShards(stats.replicaShards());
      indexStat.setSizeInBytes(stats.sizeInBytes());
      indexStat.setSizeFormatted(formatBytes(stats.sizeInBytes()));
      indexStat.setHealth(stats.health());
      indexStat.setAliases(new java.util.ArrayList<>(stats.aliases()));
      indexStatsList.add(indexStat);
    }

    OrphanedIndexCleaner cleaner = new OrphanedIndexCleaner(Entity.getCollectionDAO());
    List<OrphanedIndexCleaner.OrphanedIndex> orphanedIndexes =
        cleaner.findOrphanedRebuildIndices(searchClient);

    List<SearchStatsResponse$OrphanIndex> orphanList =
        orphanedIndexes.stream()
            .map(
                oi -> {
                  SearchStatsResponse$OrphanIndex orphan = new SearchStatsResponse$OrphanIndex();
                  orphan.setName(oi.indexName());
                  long size =
                      allIndexStats.stream()
                          .filter(s -> s.name().equals(oi.indexName()))
                          .findFirst()
                          .map(IndexStats::sizeInBytes)
                          .orElse(0L);
                  orphan.setSizeInBytes(size);
                  orphan.setSizeFormatted(formatBytes(size));
                  return orphan;
                })
            .collect(Collectors.toList());

    SearchStatsResponse response = new SearchStatsResponse();
    response.setClusterHealth(clusterHealth);
    response.setTotalIndexes(allIndexStats.size());
    response.setTotalDocuments(totalDocs);
    response.setTotalSizeInBytes(totalSize);
    response.setTotalSizeFormatted(formatBytes(totalSize));
    response.setTotalPrimaryShards(totalPrimaryShards);
    response.setTotalReplicaShards(totalReplicaShards);
    response.setIndexes(indexStatsList);
    response.setOrphanIndexes(orphanList);
    response.setIsSearchIndexingRunning(isSearchIndexingRunning());

    Map<String, org.openmetadata.search.IndexMapping> indexMap =
        new HashMap<>(searchRepository.getEntityIndexMap());
    indexMap.keySet().removeIf(searchRepository::isIndexDisabled);
    List<String> missingIndexes = new java.util.ArrayList<>();
    for (Map.Entry<String, org.openmetadata.search.IndexMapping> entry : indexMap.entrySet()) {
      if (!searchRepository.indexExists(entry.getValue())) {
        missingIndexes.add(entry.getKey());
      }
    }
    response.setExpectedIndexCount(indexMap.size());
    response.setMissingIndexes(missingIndexes);

    return Response.ok(response).build();
  }

  @DELETE
  @Path("/stats/orphan")
  @Operation(
      operationId = "cleanOrphanIndexes",
      summary = "Clean orphan indexes",
      description =
          "Delete all orphan indexes (indexes with zero aliases) from the search cluster.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Cleanup result",
            content =
                @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = OrphanCleanupResponse.class))),
        @ApiResponse(
            responseCode = "409",
            description = "Conflict - Search indexing is currently running")
      })
  public Response cleanOrphanIndexes(@Context SecurityContext securityContext) {
    authorizer.authorizeAdminOrBot(securityContext);

    if (isSearchIndexingRunning()) {
      return Response.status(Response.Status.CONFLICT)
          .entity(
              "Cannot clean orphan indexes while search indexing is running. "
                  + "Please wait for the indexing job to complete.")
          .build();
    }

    SearchClient searchClient = searchRepository.getSearchClient();
    OrphanedIndexCleaner cleaner = new OrphanedIndexCleaner(Entity.getCollectionDAO());
    OrphanedIndexCleaner.CleanupResult result = cleaner.cleanupOrphanedIndices(searchClient);

    OrphanCleanupResponse response = new OrphanCleanupResponse();
    response.setDeletedIndexes(result.deletedIndices());
    response.setDeletedCount(result.deleted());

    return Response.ok(response).build();
  }

  @PUT
  @Path("/templates")
  @Operation(
      operationId = "syncAllIndexTemplates",
      summary = "Sync all index templates",
      description =
          "Create or update index templates for all entity types from indexMapping.json. "
              + "Templates ensure proper mappings when ES/OS auto-creates indices.",
      responses = {
        @ApiResponse(responseCode = "200", description = "Sync result"),
        @ApiResponse(responseCode = "403", description = "Admin only")
      })
  public Response syncAllIndexTemplates(@Context SecurityContext securityContext) {
    authorizer.authorizeAdminOrBot(securityContext);
    int success = 0;
    int failed = 0;
    List<String> failedEntities = new ArrayList<>();
    Map<String, IndexMapping> indexMap = searchRepository.getEntityIndexMap();

    for (String entityType : indexMap.keySet()) {
      try {
        searchRepository.createOrUpdateIndexTemplate(entityType);
        success++;
      } catch (Exception e) {
        failed++;
        failedEntities.add(entityType);
        LOG.warn("Failed to sync index template for {}: {}", entityType, e.getMessage());
      }
    }

    return Response.ok(
            Map.of(
                "total", indexMap.size(),
                "success", success,
                "failed", failed,
                "failedEntities", failedEntities))
        .build();
  }

  @PUT
  @Path("/templates/{entityType}")
  @Operation(
      operationId = "syncIndexTemplateByEntityType",
      summary = "Sync index template for a specific entity type",
      description =
          "Create or update index template for a specific entity type from indexMapping.json.",
      responses = {
        @ApiResponse(responseCode = "200", description = "Template synced"),
        @ApiResponse(responseCode = "400", description = "Invalid entity type"),
        @ApiResponse(responseCode = "403", description = "Admin only")
      })
  public Response syncIndexTemplate(
      @Context SecurityContext securityContext,
      @Parameter(description = "Entity type", schema = @Schema(type = "string"))
          @PathParam("entityType")
          String entityType) {
    authorizer.authorizeAdminOrBot(securityContext);
    try {
      searchRepository.createOrUpdateIndexTemplate(entityType);
      IndexMapping indexMapping = searchRepository.getEntityIndexMap().get(entityType);
      String indexName = indexMapping.getIndexName(searchRepository.getClusterAlias());
      return Response.ok(
              Map.of(
                  "entityType",
                  entityType,
                  "templateName",
                  "om_" + indexName,
                  "indexPattern",
                  indexName + "*",
                  "status",
                  "synced"))
          .build();
    } catch (IllegalArgumentException e) {
      return Response.status(Response.Status.BAD_REQUEST)
          .entity(Map.of("error", e.getMessage()))
          .build();
    } catch (Exception e) {
      LOG.error("Failed to sync index template for {}", entityType, e);
      return Response.serverError().entity(Map.of("error", e.getMessage())).build();
    }
  }

  private static final String SEARCH_INDEXING_APP_NAME = "SearchIndexingApplication";

  private boolean isSearchIndexingRunning() {
    return isQuartzJobRunning() || isDistributedJobRunning();
  }

  private boolean isQuartzJobRunning() {
    try {
      AppScheduler appScheduler = AppScheduler.getInstance();
      List<JobExecutionContext> currentJobs =
          appScheduler.getScheduler().getCurrentlyExecutingJobs();

      JobKey scheduledJobKey = new JobKey(SEARCH_INDEXING_APP_NAME, AppScheduler.APPS_JOB_GROUP);
      JobKey onDemandJobKey =
          new JobKey(
              String.format("%s-%s", SEARCH_INDEXING_APP_NAME, AppScheduler.ON_DEMAND_JOB),
              AppScheduler.APPS_JOB_GROUP);

      for (JobExecutionContext context : currentJobs) {
        JobKey runningJobKey = context.getJobDetail().getKey();
        if (runningJobKey.equals(scheduledJobKey) || runningJobKey.equals(onDemandJobKey)) {
          LOG.info("Search indexing Quartz job is currently running: {}", runningJobKey);
          return true;
        }
      }
      return false;
    } catch (UnhandledServerException e) {
      LOG.warn("AppScheduler not initialized, assuming no Quartz indexing job is running");
      return false;
    } catch (SchedulerException e) {
      LOG.error("Failed to check if Quartz search indexing is running", e);
      return false;
    }
  }

  private boolean isDistributedJobRunning() {
    try {
      List<String> activeStatuses =
          List.of("INITIALIZING", "READY", "RUNNING", "PROMOTING", "STOPPING");
      List<CollectionDAO.SearchIndexJobDAO.SearchIndexJobRecord> activeJobs =
          Entity.getCollectionDAO().searchIndexJobDAO().findByStatuses(activeStatuses);

      if (activeJobs != null && !activeJobs.isEmpty()) {
        LOG.info(
            "Distributed search indexing job is currently active: {} jobs with statuses: {}",
            activeJobs.size(),
            activeJobs.stream()
                .map(CollectionDAO.SearchIndexJobDAO.SearchIndexJobRecord::status)
                .toList());
        return true;
      }
      return false;
    } catch (Exception e) {
      LOG.warn("Failed to check distributed search indexing status: {}", e.getMessage());
      return false;
    }
  }
}
