package org.openmetadata.service.resources.lineage;

import static org.openmetadata.service.security.DefaultAuthorizer.getSubjectContext;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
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
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.StreamingOutput;
import java.io.IOException;
import java.util.UUID;
import org.openmetadata.schema.api.lineage.ImpactOwners;
import org.openmetadata.schema.api.lineage.LineageAnswer;
import org.openmetadata.schema.api.lineage.LineageBisectRequest;
import org.openmetadata.schema.api.lineage.LineageBisection;
import org.openmetadata.schema.api.lineage.LineageCheck;
import org.openmetadata.schema.api.lineage.LineageCheckRequest;
import org.openmetadata.schema.api.lineage.LineageCompareRequest;
import org.openmetadata.schema.api.lineage.LineageComparison;
import org.openmetadata.schema.api.lineage.LineageDirectCounts;
import org.openmetadata.schema.api.lineage.LineageDirectCountsRequest;
import org.openmetadata.schema.api.lineage.LineageOverview;
import org.openmetadata.schema.api.lineage.LineagePaths;
import org.openmetadata.schema.api.lineage.LineagePathsRequest;
import org.openmetadata.schema.api.lineage.LineageQuery;
import org.openmetadata.schema.api.lineage.OverviewBy;
import org.openmetadata.schema.api.lineage.SaveLineageAnalysis;
import org.openmetadata.schema.api.lineage.SavedLineageAnalyses;
import org.openmetadata.schema.api.lineage.SavedLineageAnalysis;
import org.openmetadata.schema.api.lineage.UnusedAssets;
import org.openmetadata.schema.api.lineage.UnusedAssetsRequest;
import org.openmetadata.service.lineage.analysis.ImpactCsv;
import org.openmetadata.service.lineage.analysis.LineageAnalyses;
import org.openmetadata.service.lineage.analysis.LineageOverviews;
import org.openmetadata.service.lineage.analysis.SavedAnalyses;
import org.openmetadata.service.resources.Collection;
import org.openmetadata.service.security.Authorizer;

/**
 * What a change to some assets reaches, or what they depend on. Every endpoint takes the same query,
 * so the screen, its CSV, an agent and a build ask one question and get one answer. Nobody is told
 * of an asset they may not view.
 */
@Path("/v1/lineage/impact")
@Tag(name = "Lineage", description = "APIs related to lineage of data assets.")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Collection(name = "lineageImpact")
public class LineageImpactResource {
  private static final String CSV = "text/csv; charset=UTF-8";

  private final Authorizer authorizer;

  public LineageImpactResource(final Authorizer authorizer) {
    this.authorizer = authorizer;
  }

  @POST
  @Operation(
      operationId = "analyzeLineageImpact",
      summary = "Analyze the impact of a change",
      description =
          "Answers with counts of every asset the change reaches, by depth and by the asked groups,"
              + " and with one page of them.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "What the change reaches",
            content = @Content(schema = @Schema(implementation = LineageAnswer.class))),
        @ApiResponse(responseCode = "403", description = "The caller may not view a root"),
        @ApiResponse(responseCode = "404", description = "A root does not exist")
      })
  public LineageAnswer analyze(
      @Context final SecurityContext securityContext, @Valid @NotNull final LineageQuery query)
      throws IOException {
    if (Boolean.TRUE.equals(query.getExplain())) {
      authorizer.authorizeAdmin(securityContext);
    }
    return ask(securityContext, analyses -> analyses.analysis().answer(query));
  }

  @POST
  @Path("/paths")
  @Operation(
      operationId = "findLineagePaths",
      summary = "Find why an asset is affected",
      description = "Answers with the ways that lead to an asset from the roots, shortest first.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The paths, none if the asset is not reached",
            content = @Content(schema = @Schema(implementation = LineagePaths.class)))
      })
  public LineagePaths paths(
      @Context final SecurityContext securityContext,
      @Valid @NotNull final LineagePathsRequest request)
      throws IOException {
    return ask(securityContext, analyses -> analyses.analysis().paths(request));
  }

  @POST
  @Path("/bisect")
  @Operation(
      operationId = "bisectLineage",
      summary = "Find the first broken asset upstream",
      description =
          "Suggests which asset to check next. Ask again with what you found, until one is left.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The assets that can still be the cause",
            content = @Content(schema = @Schema(implementation = LineageBisection.class)))
      })
  public LineageBisection bisect(
      @Context final SecurityContext securityContext,
      @Valid @NotNull final LineageBisectRequest request)
      throws IOException {
    return ask(securityContext, analyses -> analyses.faults().narrow(request));
  }

  @POST
  @Path("/csv")
  @Produces("text/csv")
  @Operation(
      operationId = "exportLineageImpact",
      summary = "Export an analysis as CSV",
      description = "Writes every matching asset, not only one page, in the order of the query.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "One line for each asset, or for each column when columns were followed",
            content = @Content(mediaType = "text/csv"))
      })
  public Response export(
      @Context final SecurityContext securityContext, @Valid @NotNull final LineageQuery query)
      throws IOException {
    final ImpactCsv csv = ask(securityContext, analyses -> analyses.analysis().csv(query));
    return Response.ok((StreamingOutput) csv::writeTo, CSV)
        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"impact-analysis.csv\"")
        .build();
  }

  @POST
  @Path("/counts")
  @Operation(
      operationId = "countDirectLineage",
      summary = "Count direct neighbours of many assets",
      description = "Answers in one request what a ranking or a coverage report needs.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The counts, in the order of the ids",
            content = @Content(schema = @Schema(implementation = LineageDirectCounts.class)))
      })
  public LineageDirectCounts count(
      @Context final SecurityContext securityContext,
      @Valid @NotNull final LineageDirectCountsRequest request)
      throws IOException {
    return ask(securityContext, analyses -> analyses.directCounts(request.getIds()));
  }

  @POST
  @Path("/compare")
  @Operation(
      operationId = "compareLineage",
      summary = "Compare two analyses",
      description = "Says what was added, removed or changed since a date, or between two queries.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The differences",
            content = @Content(schema = @Schema(implementation = LineageComparison.class)))
      })
  public LineageComparison compare(
      @Context final SecurityContext securityContext,
      @Valid @NotNull final LineageCompareRequest request)
      throws IOException {
    return ask(securityContext, analyses -> analyses.comparer().compare(request));
  }

  @POST
  @Path("/check")
  @Operation(
      operationId = "checkLineageChange",
      summary = "Check a change against rules",
      description = "For a build: passes unless the change reaches more assets than a rule allows.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Whether every rule holds",
            content = @Content(schema = @Schema(implementation = LineageCheck.class)))
      })
  public LineageCheck check(
      @Context final SecurityContext securityContext,
      @Valid @NotNull final LineageCheckRequest request)
      throws IOException {
    return ask(securityContext, analyses -> analyses.checker().check(request));
  }

  @POST
  @Path("/owners")
  @Operation(
      operationId = "getLineageImpactOwners",
      summary = "Find the owners of the affected assets",
      description = "Counts the affected assets of each owner, to tell each of them once.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The owners",
            content = @Content(schema = @Schema(implementation = ImpactOwners.class)))
      })
  public ImpactOwners owners(
      @Context final SecurityContext securityContext, @Valid @NotNull final LineageQuery request)
      throws IOException {
    return ask(securityContext, analyses -> analyses.owners().ownersOf(request));
  }

  @POST
  @Path("/unused")
  @Operation(
      operationId = "findUnusedAssets",
      summary = "Find assets that can probably be removed",
      description = "Lists assets with nothing recorded downstream and no use in the last 30 days.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The assets, by name",
            content = @Content(schema = @Schema(implementation = UnusedAssets.class)))
      })
  public UnusedAssets unused(
      @Context final SecurityContext securityContext,
      @Valid @NotNull final UnusedAssetsRequest request)
      throws IOException {
    return ask(securityContext, analyses -> analyses.unused().find(request));
  }

  @GET
  @Path("/saved")
  @Operation(
      operationId = "listSavedLineageAnalyses",
      summary = "List your saved analyses",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "Your analyses, by name",
            content = @Content(schema = @Schema(implementation = SavedLineageAnalyses.class)))
      })
  public SavedLineageAnalyses saved(@Context final SecurityContext securityContext) {
    return savedBy(securityContext).all();
  }

  @POST
  @Path("/saved")
  @Operation(
      operationId = "saveLineageAnalysis",
      summary = "Save an analysis",
      description = "Keeps the query for you, under a name.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The saved analysis",
            content = @Content(schema = @Schema(implementation = SavedLineageAnalysis.class)))
      })
  public SavedLineageAnalysis save(
      @Context final SecurityContext securityContext,
      @Valid @NotNull final SaveLineageAnalysis analysis) {
    return savedBy(securityContext).save(analysis);
  }

  @PUT
  @Path("/saved/{id}/seen")
  @Operation(
      operationId = "seeSavedLineageAnalysis",
      summary = "Note that you looked at a saved analysis",
      description = "What changes from now on is new to you.",
      responses = {@ApiResponse(responseCode = "204", description = "Noted")})
  public void see(
      @Context final SecurityContext securityContext,
      @Parameter(description = "Id of the saved analysis") @PathParam("id") final UUID id) {
    savedBy(securityContext).see(id);
  }

  @DELETE
  @Path("/saved/{id}")
  @Operation(
      operationId = "deleteSavedLineageAnalysis",
      summary = "Delete a saved analysis",
      responses = {@ApiResponse(responseCode = "204", description = "Deleted")})
  public void delete(
      @Context final SecurityContext securityContext,
      @Parameter(description = "Id of the saved analysis") @PathParam("id") final UUID id) {
    savedBy(securityContext).delete(id);
  }

  private static SavedAnalyses savedBy(final SecurityContext securityContext) {
    return new SavedAnalyses(
        getSubjectContext(securityContext).user().getId(), System::currentTimeMillis);
  }

  @GET
  @Path("/overview/{by}")
  @Operation(
      operationId = "getLineageOverview",
      summary = "See how services, domains, data products or layers depend on each other",
      description =
          "Counts the edges between the assets of each two groups. It covers the whole catalog, so"
              + " it is for admins; the lineage map shows everyone else what they may see.",
      responses = {
        @ApiResponse(
            responseCode = "200",
            description = "The groups and the edges between them",
            content = @Content(schema = @Schema(implementation = LineageOverview.class)))
      })
  public LineageOverview overview(
      @Context final SecurityContext securityContext,
      @Parameter(description = "What to group the assets by") @PathParam("by") final OverviewBy by,
      @Parameter(description = "Count again, even if the last count is only minutes old")
          @QueryParam("refresh")
          @DefaultValue("false")
          final boolean refresh)
      throws IOException {
    authorizer.authorizeAdmin(securityContext);
    return ask(securityContext, analyses -> LineageOverviews.by(by, refresh));
  }

  private static <T> T ask(
      final SecurityContext securityContext, final LineageAnalyses.Question<T> question)
      throws IOException {
    return LineageAnalyses.ask(getSubjectContext(securityContext), question);
  }
}
