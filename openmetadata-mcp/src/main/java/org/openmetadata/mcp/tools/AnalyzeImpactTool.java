package org.openmetadata.mcp.tools;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.service.security.DefaultAuthorizer.getSubjectContext;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.openmetadata.mcp.util.McpParams;
import org.openmetadata.schema.api.lineage.ImpactConsequence;
import org.openmetadata.schema.api.lineage.ImpactGroup;
import org.openmetadata.schema.api.lineage.ImpactGroupCount;
import org.openmetadata.schema.api.lineage.ImpactGroupCounts;
import org.openmetadata.schema.api.lineage.ImpactResult;
import org.openmetadata.schema.api.lineage.ImpactedAsset;
import org.openmetadata.schema.api.lineage.ImpactedColumn;
import org.openmetadata.schema.api.lineage.LineageAnswer;
import org.openmetadata.schema.api.lineage.LineageChange;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.LineageMatch;
import org.openmetadata.schema.api.lineage.LineageQuery;
import org.openmetadata.schema.api.lineage.LineageRoot;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.lineage.analysis.LineageAnalyses;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.auth.CatalogSecurityContext;

/**
 * Says what a change affects, however deep the lineage is: exact counts first, then a page of
 * assets. It sends the query the impact analysis screen sends, so both give the same answer.
 */
public class AnalyzeImpactTool implements TypedMcpTool<AnalyzeImpactTool.Result> {
  private static final int DEFAULT_LIMIT = 25;
  private static final int MAX_LIMIT = 200;
  private static final List<String> DEFAULT_GROUPS = List.of("entityType", "service", "tier");
  private static final int VALUES_IN_A_GROUP = 20;

  @JsonInclude(JsonInclude.Include.NON_EMPTY)
  public record Asset(
      String fqn,
      String type,
      int depth,
      ImpactResult result,
      ImpactConsequence consequence,
      Boolean endpoint,
      List<String> owners,
      String tier,
      List<String> columns) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Result(
      int total,
      Map<String, Integer> results,
      Integer totalColumns,
      Map<Integer, Integer> assetsByDepth,
      Map<String, Map<String, Integer>> groups,
      List<Asset> assets,
      Integer unmappedEdges,
      Integer hiddenAssets,
      String truncatedBy,
      boolean hasMore,
      Integer nextOffset,
      String message) {}

  @Override
  public Result execute(
      final Authorizer authorizer,
      final CatalogSecurityContext securityContext,
      final Map<String, Object> params)
      throws IOException {
    final LineageQuery query = query(params);
    final LineageAnswer answer =
        LineageAnalyses.ask(
            getSubjectContext(securityContext), analyses -> analyses.analysis().answer(query));
    return result(answer, query);
  }

  @Override
  public Result execute(
      final Authorizer authorizer,
      final Limits limits,
      final CatalogSecurityContext securityContext,
      final Map<String, Object> params)
      throws IOException {
    return execute(authorizer, securityContext, params);
  }

  static LineageQuery query(final Map<String, Object> params) {
    final McpToolParameters parameters = McpToolParameters.from(params);
    final int depth = parameters.integer("maxDepth", 0);
    return new LineageQuery()
        .withRoots(
            List.of(
                new LineageRoot()
                    .withType(parameters.requiredString("entityType"))
                    .withFullyQualifiedName(parameters.requiredString("fqn"))
                    .withColumns(McpParams.getStringList(params, "columns"))))
        .withChange(change(parameters.optionalString("change")))
        .withDirection(
            LineageDirection.UPSTREAM
                    .value()
                    .equalsIgnoreCase(parameters.optionalString("direction"))
                ? LineageDirection.UPSTREAM
                : LineageDirection.DOWNSTREAM)
        .withToDepth(depth > 0 ? depth : null)
        .withEndpointsOnly(parameters.booleanValue("endpointsOnly"))
        .withMatch(match(McpParams.getStringList(params, "entityTypes")))
        .withGroupBy(groups(McpParams.getStringList(params, "groupBy")))
        .withOffset(Math.max(0, parameters.integer("offset", 0)))
        .withLimit(Math.clamp(parameters.integer("limit", DEFAULT_LIMIT), 0, MAX_LIMIT));
  }

  private static LineageChange change(final String name) {
    return McpToolParameters.isBlank(name)
        ? LineageChange.UNSPECIFIED
        : LineageChange.fromValue(name);
  }

  private static List<ImpactGroup> groups(final List<String> names) {
    final List<String> wanted = listOrEmpty(names).isEmpty() ? DEFAULT_GROUPS : names;
    return wanted.stream().map(ImpactGroup::fromValue).toList();
  }

  private static LineageMatch match(final List<String> entityTypes) {
    return listOrEmpty(entityTypes).isEmpty()
        ? null
        : new LineageMatch()
            .withFilter(
                JsonUtils.pojoToJson(
                    Map.of("query", Map.of("terms", Map.of("entityType", entityTypes)))));
  }

  static Result result(final LineageAnswer answer, final LineageQuery query) {
    final int shown = query.getOffset() + answer.getData().size();
    final boolean more = shown < answer.getTotal();
    final Map<Integer, Integer> depths = new LinkedHashMap<>();
    listOrEmpty(answer.getDepths())
        .forEach(depth -> depths.put(depth.getDepth(), depth.getAssets()));
    final Map<String, Map<String, Integer>> groups = new LinkedHashMap<>();
    listOrEmpty(answer.getGroups())
        .forEach(group -> groups.put(group.getBy().value(), largest(group)));
    return new Result(
        answer.getTotal(),
        answer.getResults(),
        query.getRoots().getFirst().getColumns() == null ? null : answer.getTotalColumns(),
        depths,
        groups,
        answer.getData().stream().map(AnalyzeImpactTool::asset).toList(),
        answer.getUnmappedEdges(),
        answer.getHiddenAssets(),
        answer.getTruncatedBy() == null ? null : answer.getTruncatedBy().value(),
        more,
        more ? shown : null,
        message(answer));
  }

  private static Map<String, Integer> largest(final ImpactGroupCounts group) {
    final Map<String, Integer> counts = new LinkedHashMap<>();
    for (final ImpactGroupCount value :
        group.getValues().stream().limit(VALUES_IN_A_GROUP).toList()) {
      counts.put(value.getValue(), value.getAssets());
    }
    if (group.getWithout() != null && group.getWithout() > 0) {
      counts.put("(none)", group.getWithout());
    }
    return counts;
  }

  private static Asset asset(final ImpactedAsset row) {
    final Map<String, Object> asset = row.getAsset();
    return new Asset(
        text(asset.get("fullyQualifiedName")),
        text(asset.get("entityType")),
        row.getDepth(),
        row.getResult(),
        row.getConsequence(),
        Boolean.TRUE.equals(row.getEndpoint()) ? Boolean.TRUE : null,
        names(asset.get("owners")),
        asset.get("tier") instanceof Map<?, ?> tier ? text(tier.get("tagFQN")) : null,
        listOrEmpty(row.getColumns()).stream().map(ImpactedColumn::getName).toList());
  }

  private static List<String> names(final Object references) {
    return references instanceof Collection<?> all
        ? all.stream()
            .map(owner -> owner instanceof Map<?, ?> named ? text(named.get("name")) : null)
            .filter(Objects::nonNull)
            .toList()
        : List.of();
  }

  private static String text(final Object value) {
    return value == null ? null : value.toString();
  }

  /** What a reader would get wrong without being told. */
  private static String message(final LineageAnswer answer) {
    final List<String> notes = new ArrayList<>();
    if (answer.getTruncatedBy() != null) {
      notes.add(
          "The lineage is larger than one request may follow, so the counts are a lower bound.");
    }
    if (answer.getUnmappedEdges() != null && answer.getUnmappedEdges() > 0) {
      notes.add(
          "%d edge(s) record no columns. What lies behind them is 'possiblyAffected': nobody can tell, which is not the same as unaffected."
              .formatted(answer.getUnmappedEdges()));
    }
    if (answer.getHiddenAssets() != null && answer.getHiddenAssets() > 0) {
      notes.add(
          "%d asset(s) were met that you may not view. They are not listed, and what lies behind them was not followed."
              .formatted(answer.getHiddenAssets()));
    }
    return notes.isEmpty() ? null : String.join(" ", notes);
  }
}
