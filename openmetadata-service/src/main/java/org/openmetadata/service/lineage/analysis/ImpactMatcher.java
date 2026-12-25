package org.openmetadata.service.lineage.analysis;

import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.io.IOException;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntPredicate;
import org.openmetadata.schema.api.lineage.LineageMatch;
import org.openmetadata.schema.api.lineage.LineageQuery;
import org.openmetadata.schema.api.lineage.LineageRoot;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.TestCaseRepository;
import org.openmetadata.service.lineage.model.LineageColumn;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.read.LineageReads;
import org.openmetadata.service.lineage.sql.SqlColumnStore;
import org.openmetadata.service.search.lineage.LineageDocuments;

/** Chooses which of the reached assets answer a query. What was followed is settled by then. */
final class ImpactMatcher {
  private final LineageReads reads;
  private final SqlColumnStore columns;
  private final LineageDocuments documents;

  ImpactMatcher(
      final LineageReads reads, final SqlColumnStore columns, final LineageDocuments documents) {
    this.reads = reads;
    this.columns = columns;
    this.documents = documents;
  }

  Impact matching(final Impact impact, final LineageQuery query, final ImpactQuestion question)
      throws IOException {
    Impact left = narrowed(impact, query);
    if (Boolean.TRUE.equals(query.getEndpointsOnly())) {
      left = left.only(endpoints(left, question));
    }
    final LineageMatch match = query.getMatch();
    if (match != null) {
      left = onTheWay(left, match, question);
      left = withColumn(left, match.getColumn());
      left = withFilter(left, match.getFilter());
      left = Boolean.TRUE.equals(match.getFailingTests()) ? failing(left) : left;
    }
    return left;
  }

  private static Impact narrowed(final Impact impact, final LineageQuery query) {
    final Set<String> passed = Set.copyOf(listOrEmpty(query.getPassThrough()));
    final LineageMatch match = query.getMatch();
    final Set<?> results = match == null ? Set.of() : Set.copyOf(listOrEmpty(match.getResults()));
    final IntPredicate kept =
        node -> {
          final ReachedAsset asset = impact.reached().get(node);
          return asset.depth() >= query.getFromDepth()
              && !passed.contains(impact.nodes().get(node).entityType())
              && (results.isEmpty() || results.contains(asset.result()));
        };
    return impact.only(impact.reached().keySet().stream().filter(kept::test).collect(toSet()));
  }

  /** Those of the reached assets that nothing visible lies behind. */
  Set<Integer> endpoints(final Impact impact, final ImpactQuestion question) {
    return endpointsAmong(impact.reached().keySet(), impact, question);
  }

  Set<Integer> endpointsAmong(
      final Collection<Integer> nodes, final Impact impact, final ImpactQuestion question) {
    final Reachability walked = new Reachability(impact.edges(), question.direction());
    final Set<Integer> open =
        nodes.stream().filter(node -> !walked.goesOnFrom(node)).collect(toSet());
    // The walk did not leave an asset at its last depth or at a boundary, so those are looked up.
    final Set<Integer> endpoints = new HashSet<>(open);
    endpoints.removeAll(reads.goingOn(open, question.direction(), question.visibility()));
    return endpoints;
  }

  private Impact onTheWay(
      final Impact impact, final LineageMatch match, final ImpactQuestion question) {
    final Set<Integer> roots = new HashSet<>();
    question.assets().forEach(root -> roots.add(root.nodeKey()));
    question.columns().keySet().forEach(root -> roots.add(root.nodeKey()));
    question.carried().forEach(edge -> roots.add(edge.near(question.direction())));
    final Reachability walked = new Reachability(impact.edges(), question.direction());
    Impact left = impact;
    if (match.getThrough() != null) {
      final int through = keyOf(match.getThrough());
      final Set<Integer> behind = walked.from(Set.of(through), Set.of());
      left = left.only(impact.nodes().containsKey(through) ? behind : Set.of());
    }
    if (match.getAvoiding() != null) {
      left = left.only(walked.from(roots, Set.of(keyOf(match.getAvoiding()))));
    }
    return left;
  }

  private int keyOf(final LineageRoot asset) {
    return reads.nodeOf(QuestionReader.reference(asset, Include.ALL)).nodeKey();
  }

  private Impact withColumn(final Impact impact, final String text) {
    Impact left = impact;
    if (!nullOrEmpty(text)) {
      final String wanted = text.toLowerCase(Locale.ROOT);
      final Set<Integer> reachedColumns =
          impact.reached().values().stream()
              .flatMap(asset -> asset.columns().keySet().stream())
              .collect(toSet());
      left =
          left.only(
              columns.read(reachedColumns).values().stream()
                  .filter(column -> column.name().toLowerCase(Locale.ROOT).contains(wanted))
                  .map(LineageColumn::nodeKey)
                  .collect(toSet()));
    }
    return left;
  }

  private Impact withFilter(final Impact impact, final String filter) throws IOException {
    Impact left = impact;
    if (!nullOrEmpty(filter) && !impact.reached().isEmpty()) {
      final Map<UUID, Integer> byId = byId(impact);
      left =
          impact.only(
              documents.matching(byId.keySet(), filter).stream().map(byId::get).collect(toSet()));
    }
    return left;
  }

  static Map<UUID, Integer> byId(final Impact impact) {
    return impact.reached().keySet().stream()
        .collect(toMap(node -> impact.nodes().get(node).entityId(), node -> node));
  }

  private static Impact failing(final Impact impact) throws IOException {
    final Map<String, Integer> byFqn =
        impact.reached().keySet().stream()
            .map(impact.nodes()::get)
            .collect(toMap(LineageNode::fqn, LineageNode::nodeKey, (first, second) -> first));
    return impact.only(withFailingTests(byFqn.keySet()).stream().map(byFqn::get).collect(toSet()));
  }

  static Set<String> withFailingTests(final Collection<String> fqns) throws IOException {
    final TestCaseRepository testCases =
        (TestCaseRepository) Entity.getEntityRepository(Entity.TEST_CASE);
    return fqns.isEmpty()
        ? Set.of()
        : testCases.getEntitiesWithFailingTests(List.copyOf(fqns), Include.NON_DELETED);
  }
}
