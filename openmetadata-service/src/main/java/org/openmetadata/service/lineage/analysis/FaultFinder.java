package org.openmetadata.service.lineage.analysis;

import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openmetadata.schema.api.lineage.LineageBisectRequest;
import org.openmetadata.schema.api.lineage.LineageBisection;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.LineageQuery;
import org.openmetadata.schema.api.lineage.LineageRoot;
import org.openmetadata.schema.api.lineage.LineageSuspect;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.lineage.model.LineageNode;
import org.openmetadata.service.lineage.read.LineageReads;

/** Looks upstream of a broken asset for the first one that is wrong. */
public final class FaultFinder {
  private static final int MAX_SUSPECTS_SHOWN = 100;

  private final LineageReads reads;
  private final LineageAnalysis analysis;

  public FaultFinder(final LineageReads reads, final LineageAnalysis analysis) {
    this.reads = reads;
    this.analysis = analysis;
  }

  public LineageBisection narrow(final LineageBisectRequest request) throws IOException {
    final Impact upstream = upstreamOf(request);
    final LineageNode broken = keyOf(request.getBroken());
    final List<Integer> assets = new ArrayList<>(List.of(broken.nodeKey()));
    upstream.reached().entrySet().stream()
        .sorted(Map.Entry.comparingByValue(Comparator.comparingInt(ReachedAsset::depth)))
        .forEach(asset -> assets.add(asset.getKey()));
    final Set<Integer> bad = keysOf(request.getBad());
    bad.add(broken.nodeKey());
    final Set<Integer> good = keysOf(request.getGood());
    final LineageBisector bisector = new LineageBisector(assets, edgesInto(upstream));
    final Set<Integer> failing =
        Boolean.TRUE.equals(request.getUseTests()) ? failing(upstream, broken) : Set.of();
    final Set<Integer> known = new HashSet<>(bad);
    known.addAll(failing);
    LineageBisector.Suspects suspects = bisector.suspects(known, good);
    if (suspects.assets().isEmpty()) {
      // Tests can fail for reasons of their own. Then only what a person checked counts.
      suspects = bisector.suspects(bad, good);
    }
    return bisection(suspects, upstream, broken, known);
  }

  private Impact upstreamOf(final LineageBisectRequest request) throws IOException {
    final LineageQuery query =
        new LineageQuery()
            .withRoots(List.of(request.getBroken()))
            .withDirection(LineageDirection.UPSTREAM)
            .withToDepth(request.getMaxDepth());
    return analysis.find(query, new StepTimer()).all();
  }

  private static LineageBisection bisection(
      final LineageBisector.Suspects suspects,
      final Impact upstream,
      final LineageNode broken,
      final Set<Integer> bad) {
    final Map<Integer, LineageNode> nodes = new HashMap<>(upstream.nodes());
    nodes.put(broken.nodeKey(), broken);
    final int left = suspects.assets().size();
    return new LineageBisection()
        .withSuspects(left)
        .withFound(left == 1 ? nodes.get(suspects.assets().getFirst()).reference() : null)
        .withNext(suspects.next() == null ? null : nodes.get(suspects.next()).reference())
        .withChecksLeft(Integer.SIZE - Integer.numberOfLeadingZeros(Math.max(0, left - 1)))
        .withHiddenAssets(upstream.hidden())
        .withTruncatedBy(upstream.truncation().orElse(null))
        .withData(
            suspects.assets().stream()
                .limit(MAX_SUSPECTS_SHOWN)
                .map(
                    node ->
                        new LineageSuspect()
                            .withAsset(nodes.get(node).reference())
                            .withDepth(
                                node == broken.nodeKey() ? 0 : upstream.reached().get(node).depth())
                            .withBad(bad.contains(node)))
                .toList());
  }

  private static Map<Integer, List<Integer>> edgesInto(final Impact upstream) {
    final Map<Integer, List<Integer>> into = new HashMap<>();
    upstream
        .edges()
        .forEach(
            edge ->
                into.computeIfAbsent(edge.toKey(), key -> new ArrayList<>()).add(edge.fromKey()));
    return into;
  }

  private static Set<Integer> failing(final Impact upstream, final LineageNode broken)
      throws IOException {
    final Map<String, Integer> byFqn =
        upstream.reached().keySet().stream()
            .map(upstream.nodes()::get)
            .filter(node -> node.nodeKey() != broken.nodeKey())
            .collect(toMap(LineageNode::fqn, LineageNode::nodeKey, (one, two) -> one));
    return ImpactMatcher.withFailingTests(byFqn.keySet()).stream().map(byFqn::get).collect(toSet());
  }

  private Set<Integer> keysOf(final Collection<LineageRoot> assets) {
    final Set<Integer> keys = new HashSet<>();
    assets.forEach(asset -> keys.add(keyOf(asset).nodeKey()));
    return keys;
  }

  private LineageNode keyOf(final LineageRoot asset) {
    return reads.nodeOf(QuestionReader.reference(asset, Include.ALL));
  }
}
