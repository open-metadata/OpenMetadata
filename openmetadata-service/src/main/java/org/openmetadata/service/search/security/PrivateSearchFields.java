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

package org.openmetadata.service.search.security;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChart;
import org.openmetadata.schema.dataInsight.custom.LineChart;
import org.openmetadata.schema.dataInsight.custom.LineChartMetric;
import org.openmetadata.schema.dataInsight.custom.SummaryCard;
import org.openmetadata.schema.dataInsight.custom.SummaryChartMetric;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exception.SearchException;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.DataInsightSystemChartRepository;
import org.openmetadata.service.search.SearchAggregation;
import org.openmetadata.service.search.SearchAggregationNode;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * How search treats the fields only admins and bots read. A user's email is masked on every other
 * read, so for anyone else a search that can reach user documents neither returns it nor matches
 * on it (ADR:2026-11-03-search-applies-the-same-access-rules-as-entity-reads). No subject means the
 * server searching for itself.
 */
public final class PrivateSearchFields {
  public static final String BOUND_ASSETS = "boundAssets";
  public static final String TOP_HITS_SOURCE_EXCLUDES_PARAM = "source_excludes";
  private static final String TOP_HITS_TYPE = "top_hits";
  private static final Pattern FORMULA_FUNC_PATTERN =
      Pattern.compile(DataInsightSystemChartRepository.FORMULA_FUNC_REGEX);
  private static final String EMAIL = "email";
  private static final String ALL_INDICES = "_all";
  private static final String REFUSED =
      "Only admins and bots can search, sort or aggregate on user emails: this search names an"
          + " email field, searches every field, runs a script, or has a filter that is not plain"
          + " JSON";

  private PrivateSearchFields() {}

  public static boolean readsPrivateFields(SubjectContext subject) {
    return subject == null || subject.isAdmin() || subject.isBot();
  }

  /** Whether a search of {@code index} by {@code subject} may return and match private fields. */
  public static boolean matchesPrivateFields(SubjectContext subject, String index) {
    return readsPrivateFields(subject) || !targetsUserDocuments(index);
  }

  /** The source fields to leave out of the hits: those asked for, and what the caller may not read. */
  public static List<String> sourceExcludes(
      SubjectContext subject, String index, List<String> requested) {
    List<String> excludes = new ArrayList<>(listOrEmpty(requested));
    if (!matchesPrivateFields(subject, index) && !excludes.contains(EMAIL)) {
      excludes.add(EMAIL);
    }
    if (subject != null
        && !subject.isAdmin()
        && !excludes.contains(BOUND_ASSETS)
        && targetsDocuments(index, Entity.ONTOLOGY_CONCEPT)) {
      excludes.add(BOUND_ASSETS);
    }
    return Collections.unmodifiableList(excludes);
  }

  public static void refuseReferences(SubjectContext subject, SearchRequest request) {
    refuseReferences(subject, request.getIndex(), request);
  }

  /** Refuses a search of {@code index} whose query, filters or sort name a private field. */
  public static void refuseReferences(SubjectContext subject, String index, SearchRequest request) {
    if (!matchesPrivateFields(subject, index) && namesPrivateField(request)) {
      throw refused();
    }
  }

  /** Refuses an aggregation on, or scoped by a query naming, a private field. */
  public static void refuseReferences(SubjectContext subject, AggregationRequest request) {
    if (!matchesPrivateFields(subject, request.getIndex()) && namesPrivateField(request)) {
      throw refused();
    }
  }

  public static void refuseFieldReference(SubjectContext subject, String index, String field) {
    if (!matchesPrivateFields(subject, index) && PrivateFieldReferences.isPrivateField(field)) {
      throw refused();
    }
  }

  /** Refuses a raw query/filter string on {@code index} that references a private field. */
  public static void refuseQueryReference(SubjectContext subject, String index, String query) {
    if (!matchesPrivateFields(subject, index) && !nullOrEmpty(query)) {
      boolean referencesPrivate =
          query.trim().startsWith("{")
              ? PrivateFieldReferences.inQueryDsl(query)
              : PrivateFieldReferences.inLuceneQuery(query);
      if (referencesPrivate) {
        throw refused();
      }
    }
  }

  /**
   * Refuses a {@link SearchAggregation} tree whose nested aggregation fields, sort fields,
   * requested {@code top_hits} source fields, filter queries, or scripts reference a private field.
   */
  public static void refuseReferences(
      SubjectContext subject, String index, SearchAggregation aggregation) {
    if (!matchesPrivateFields(subject, index)
        && aggregation != null
        && namesPrivateField(aggregation)) {
      throw refused();
    }
  }

  /**
   * Returns a copy of {@code aggregation} whose {@code top_hits} nodes carry the private-field
   * {@code _source} exclusions for {@code subject} and {@code index}, without mutating the caller's
   * tree.
   */
  public static SearchAggregation withTopHitsSourceExcludes(
      SubjectContext subject, String index, SearchAggregation aggregation) {
    List<String> excludes = sourceExcludes(subject, index, null);
    SearchAggregation result = aggregation;
    if (aggregation != null && aggregation.getAggregationTree() != null && !excludes.isEmpty()) {
      SearchAggregationNode copiedTree =
          copyWithTopHitsExcludes(
              aggregation.getAggregationTree(),
              excludes,
              Collections.newSetFromMap(new IdentityHashMap<>()));
      result = new SearchAggregation(copiedTree, aggregation.getRawAggregationMetadata());
    }
    return result;
  }

  /**
   * Refuses a {@link DataInsightCustomChart} whose resolved target index can reach user documents
   * and whose axis, grouping, metric field, filter, or formula references a private field (or runs
   * an unqualified formula query on a user-targeting index). Preserves admin and bot exemptions.
   */
  public static void refuseReferences(
      SubjectContext subject, DataInsightCustomChart diChart, boolean live) {
    if (!readsPrivateFields(subject) && diChart != null && diChart.getChartDetails() != null) {
      Object details = diChart.getChartDetails();
      String chartType = chartTypeOf(details);
      if (LineChart.Type.LINE_CHART.value().equals(chartType) || details instanceof LineChart) {
        LineChart lineChart =
            details instanceof LineChart lc ? lc : JsonUtils.convertValue(details, LineChart.class);
        String resolvedIndex = resolveChartIndexName(lineChart.getSearchIndex(), live);
        if (!matchesPrivateFields(subject, resolvedIndex) && namesPrivateField(lineChart)) {
          throw refused();
        }
      } else if (SummaryCard.Type.SUMMARY_CARD.value().equals(chartType)
          || details instanceof SummaryCard) {
        SummaryCard summaryCard =
            details instanceof SummaryCard sc
                ? sc
                : JsonUtils.convertValue(details, SummaryCard.class);
        String resolvedIndex = resolveChartIndexName(null, live);
        if (!matchesPrivateFields(subject, resolvedIndex) && namesPrivateField(summaryCard)) {
          throw refused();
        }
      } else if (details instanceof Map<?, ?> mapDetails) {
        String rawIndex = mapDetails.get("searchIndex") instanceof String s ? s : null;
        String resolvedIndex = resolveChartIndexName(rawIndex, live);
        if (!matchesPrivateFields(subject, resolvedIndex)
            && PrivateFieldReferences.inQueryDsl(JsonUtils.pojoToJson(mapDetails))) {
          throw refused();
        }
      }
    }
  }

  private static String chartTypeOf(Object details) {
    String type = null;
    if (details instanceof Map<?, ?> map && map.get("type") instanceof String t) {
      type = t;
    } else if (details instanceof LineChart) {
      type = LineChart.Type.LINE_CHART.value();
    } else if (details instanceof SummaryCard) {
      type = SummaryCard.Type.SUMMARY_CARD.value();
    }
    return type;
  }

  /** Resolves the target search index for a Data Insight chart (live or snapshot). */
  public static String resolveChartIndex(DataInsightCustomChart diChart, boolean live) {
    String configured = null;
    if (diChart != null && diChart.getChartDetails() != null) {
      Object details = diChart.getChartDetails();
      String chartType = chartTypeOf(details);
      if (LineChart.Type.LINE_CHART.value().equals(chartType) || details instanceof LineChart) {
        LineChart lineChart =
            details instanceof LineChart lc ? lc : JsonUtils.convertValue(details, LineChart.class);
        configured = lineChart.getSearchIndex();
      } else if (details instanceof Map<?, ?> mapDetails
          && mapDetails.get("searchIndex") instanceof String idx) {
        configured = idx;
      }
    }
    return resolveChartIndexName(configured, live);
  }

  private static String resolveChartIndexName(String configuredSearchIndex, boolean live) {
    SearchRepository repository = Entity.getSearchRepository();
    String resolved;
    if (repository != null) {
      resolved =
          live
              ? DataInsightSystemChartRepository.getLiveSearchIndex(configuredSearchIndex)
              : DataInsightSystemChartRepository.getDataInsightsSearchIndex();
    } else {
      resolved =
          live
              ? (nullOrEmpty(configuredSearchIndex)
                  ? DataInsightSystemChartRepository.ALL_SEARCH_INDEX
                  : configuredSearchIndex)
              : "di-data-assets-*";
    }
    return resolved;
  }

  private static boolean namesPrivateField(LineChart lineChart) {
    boolean names =
        PrivateFieldReferences.isPrivateField(lineChart.getxAxisField())
            || PrivateFieldReferences.isPrivateField(lineChart.getGroupBy());
    if (!names) {
      for (LineChartMetric metric : listOrEmpty(lineChart.getMetrics())) {
        if (metric != null
            && namesPrivateMetric(metric.getField(), metric.getFilter(), metric.getFormula())) {
          names = true;
        }
      }
    }
    return names;
  }

  private static boolean namesPrivateField(SummaryCard summaryCard) {
    boolean names = false;
    for (SummaryChartMetric metric : listOrEmpty(summaryCard.getMetrics())) {
      if (metric != null
          && namesPrivateMetric(metric.getField(), metric.getFilter(), metric.getFormula())) {
        names = true;
      }
    }
    return names;
  }

  private static boolean namesPrivateMetric(String field, String filter, String formula) {
    boolean names = PrivateFieldReferences.isPrivateField(field);
    if (!names && !nullOrEmpty(filter)) {
      names =
          filter.trim().startsWith("{")
              ? PrivateFieldReferences.inQueryDsl(filter)
              : PrivateFieldReferences.inLuceneQuery(filter)
                  || PrivateFieldReferences.hasUnqualifiedLuceneClause(filter);
    }
    if (!names && !nullOrEmpty(formula)) {
      Matcher matcher = FORMULA_FUNC_PATTERN.matcher(formula);
      while (matcher.find() && !names) {
        String formulaField = matcher.group(3);
        String formulaQuery = matcher.group(5);
        boolean badField = PrivateFieldReferences.isPrivateField(formulaField);
        boolean badQuery =
            !nullOrEmpty(formulaQuery)
                && (PrivateFieldReferences.inLuceneQuery(formulaQuery)
                    || PrivateFieldReferences.hasUnqualifiedLuceneClause(formulaQuery));
        if (badField || badQuery) {
          names = true;
        }
      }
    }
    return names;
  }

  /** Whether query DSL the server wrote for {@code subject}, an NLQ translation, names one. */
  public static boolean namesPrivateField(SubjectContext subject, String index, String queryDsl) {
    return !matchesPrivateFields(subject, index) && PrivateFieldReferences.inQueryDsl(queryDsl);
  }

  private static boolean namesPrivateField(SearchAggregation aggregation) {
    boolean names =
        aggregation.getAggregationTree() != null
            && namesPrivateField(
                aggregation.getAggregationTree(),
                Collections.newSetFromMap(new IdentityHashMap<>()));
    if (!names && aggregation.getRawAggregationMetadata() != null) {
      for (List<Map<String, String>> path : aggregation.getRawAggregationMetadata()) {
        if (path != null) {
          for (Map<String, String> entry : path) {
            if (entry != null && PrivateFieldReferences.isPrivateField(entry.get("field"))) {
              names = true;
            }
          }
        }
      }
    }
    return names;
  }

  private static boolean namesPrivateField(
      SearchAggregationNode node, Set<SearchAggregationNode> visited) {
    boolean names = false;
    if (node != null && visited.add(node)) {
      names = nodeParamsNamePrivateField(node.getValue());
      if (!names && node.getChildren() != null) {
        for (SearchAggregationNode child : node.getChildren()) {
          if (namesPrivateField(child, visited)) {
            names = true;
          }
        }
      }
    }
    return names;
  }

  private static boolean nodeParamsNamePrivateField(Map<String, String> params) {
    boolean names = false;
    if (params != null) {
      boolean namedField =
          PrivateFieldReferences.isPrivateField(params.get("field"))
              || PrivateFieldReferences.isPrivateField(params.get("path"))
              || PrivateFieldReferences.isPrivateField(params.get("sort_field"))
              || csvNamesPrivateField(params.get("source_fields"));
      String filterQuery = params.get("query");
      boolean namedInFilter =
          !nullOrEmpty(filterQuery) && PrivateFieldReferences.inQueryDsl(filterQuery);
      boolean hasScript = !nullOrEmpty(params.get("script"));
      names = namedField || namedInFilter || hasScript;
    }
    return names;
  }

  private static boolean csvNamesPrivateField(String csv) {
    boolean names = false;
    if (!nullOrEmpty(csv)) {
      for (String token : csv.split(",")) {
        if (PrivateFieldReferences.isPrivateField(token.trim())) {
          names = true;
        }
      }
    }
    return names;
  }

  private static SearchAggregationNode copyWithTopHitsExcludes(
      SearchAggregationNode node, List<String> excludes, Set<SearchAggregationNode> visited) {
    SearchAggregationNode copy = null;
    if (node != null && visited.add(node)) {
      Map<String, String> copiedParams =
          node.getValue() == null ? null : new HashMap<>(node.getValue());
      if (TOP_HITS_TYPE.equals(node.getType())) {
        if (copiedParams == null) {
          copiedParams = new HashMap<>();
        }
        Set<String> merged = new LinkedHashSet<>();
        String existing = copiedParams.get(TOP_HITS_SOURCE_EXCLUDES_PARAM);
        if (!nullOrEmpty(existing)) {
          Arrays.stream(existing.split(","))
              .map(String::trim)
              .filter(s -> !s.isEmpty())
              .forEach(merged::add);
        }
        merged.addAll(excludes);
        copiedParams.put(TOP_HITS_SOURCE_EXCLUDES_PARAM, String.join(",", merged));
      }
      copy = new SearchAggregationNode(node.getType(), node.getName(), copiedParams);
      if (node.getChildren() != null) {
        for (SearchAggregationNode child : node.getChildren()) {
          SearchAggregationNode copiedChild = copyWithTopHitsExcludes(child, excludes, visited);
          if (copiedChild != null) {
            copy.addChild(copiedChild);
          }
        }
      }
    }
    return copy;
  }

  private static boolean namesPrivateField(SearchRequest request) {
    return PrivateFieldReferences.inLuceneQuery(request.getQuery())
        || PrivateFieldReferences.inQueryDsl(request.getQueryFilter())
        || PrivateFieldReferences.inQueryDsl(request.getPostFilter())
        || PrivateFieldReferences.isPrivateField(request.getSortFieldParam());
  }

  // The aggregation managers read a query starting with '{' as DSL and any other as Lucene.
  private static boolean namesPrivateField(AggregationRequest request) {
    String query = request.getQuery();
    boolean queryNamesOne =
        query != null && query.trim().startsWith("{")
            ? PrivateFieldReferences.inQueryDsl(query)
            : PrivateFieldReferences.inLuceneQuery(query);
    return queryNamesOne
        || PrivateFieldReferences.isPrivateField(request.getFieldName())
        || PrivateFieldReferences.inLuceneQuery(request.getQueryText());
  }

  private static SearchException refused() {
    return SearchException.withStatus(Response.Status.BAD_REQUEST, REFUSED);
  }

  /** Whether {@code index} can reach user documents; naming no index searches every index. */
  static boolean targetsUserDocuments(String index) {
    return targetsDocuments(index, Entity.USER);
  }

  private static boolean targetsDocuments(String index, String type) {
    SearchRepository repository = Entity.getSearchRepository();
    IndexMapping mapping = repository == null ? null : repository.getIndexMapping(type);
    return mapping != null
        && (nullOrEmpty(index)
            || reaches(
                Objects.requireNonNullElse(repository.getIndexOrAliasName(index), index),
                namesOf(mapping, type),
                repository.getClusterAlias()));
  }

  private static Set<String> namesOf(IndexMapping mapping, String type) {
    Set<String> names = new HashSet<>(listOrEmpty(mapping.getParentAliases()));
    names.addAll(listOrEmpty(mapping.getChildAliases()));
    names.add(type);
    names.add(mapping.getIndexName());
    names.add(mapping.getAlias());
    names.remove(null);
    return names;
  }

  /**
   * Whether an index expression, resolved to index names, reaches one of {@code names}, which
   * carry no cluster prefix. A wildcard reaches every name it matches; an exclusion is ignored, so
   * the answer errs towards reaching.
   */
  static boolean reaches(String resolvedIndex, Set<String> names, String clusterAlias) {
    return Arrays.stream(resolvedIndex.split(","))
        .map(String::trim)
        .filter(token -> !token.isEmpty() && !token.startsWith("-"))
        .map(
            token ->
                withoutClusterPrefix(token.substring(token.lastIndexOf(':') + 1), clusterAlias))
        .anyMatch(
            name ->
                ALL_INDICES.equals(name)
                    || names.stream()
                        .anyMatch(known -> PrivateFieldReferences.matchesPattern(name, known)));
  }

  private static String withoutClusterPrefix(String token, String clusterAlias) {
    String prefix =
        nullOrEmpty(clusterAlias) ? "" : clusterAlias + IndexMapping.INDEX_NAME_SEPARATOR;
    return !prefix.isEmpty() && token.startsWith(prefix) ? token.substring(prefix.length()) : token;
  }
}
