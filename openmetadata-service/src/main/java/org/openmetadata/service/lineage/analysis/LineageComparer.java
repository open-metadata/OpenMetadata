package org.openmetadata.service.lineage.analysis;

import jakarta.ws.rs.BadRequestException;
import java.io.IOException;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openmetadata.schema.api.lineage.ImpactDifference;
import org.openmetadata.schema.api.lineage.ImpactDifferenceKind;
import org.openmetadata.schema.api.lineage.LineageCompareRequest;
import org.openmetadata.schema.api.lineage.LineageComparison;
import org.openmetadata.schema.api.lineage.LineageQuery;
import org.openmetadata.service.lineage.model.LineageNode;

/** Says what differs between two answers: of one query at two times, or of two queries. */
public final class LineageComparer {
  private record Compared(LineageNode asset, ReachedAsset before, ReachedAsset after) {
    ImpactDifferenceKind kind() {
      final ImpactDifferenceKind either =
          before == null ? ImpactDifferenceKind.ADDED : ImpactDifferenceKind.CHANGED;
      return after == null ? ImpactDifferenceKind.REMOVED : either;
    }

    boolean differs() {
      return before == null
          || after == null
          || before.depth() != after.depth()
          || before.result() != after.result();
    }

    ImpactDifference difference() {
      return new ImpactDifference()
          .withAsset(asset.reference())
          .withKind(kind())
          .withDepthBefore(before == null ? null : before.depth())
          .withDepthAfter(after == null ? null : after.depth())
          .withResultBefore(before == null ? null : before.result())
          .withResultAfter(after == null ? null : after.result());
    }
  }

  private static final Comparator<Compared> ORDER =
      Comparator.comparing(Compared::kind).thenComparing(Compared::asset, LineageNode.BY_NAME);

  private final LineageAnalysis analysis;

  LineageComparer(final LineageAnalysis analysis) {
    this.analysis = analysis;
  }

  public LineageComparison compare(final LineageCompareRequest request) throws IOException {
    final Impact before = before(request);
    final LineageQuery query = request.getQuery();
    final Impact after = analysis.find(query, new StepTimer()).matching();
    final Set<Integer> either = new HashSet<>(before.reached().keySet());
    either.addAll(after.reached().keySet());
    final List<Compared> differences =
        either.stream()
            .map(node -> compared(node, before, after))
            .filter(Compared::differs)
            .sorted(ORDER)
            .toList();
    return new LineageComparison()
        .withRemoved(count(differences, ImpactDifferenceKind.REMOVED))
        .withAdded(count(differences, ImpactDifferenceKind.ADDED))
        .withChanged(count(differences, ImpactDifferenceKind.CHANGED))
        .withUnchanged(either.size() - differences.size())
        .withHiddenAssets(before.hidden() + after.hidden())
        .withTruncatedBy(before.truncation().or(after::truncation).orElse(null))
        .withData(
            differences.stream()
                .skip(query.getOffset())
                .limit(query.getLimit())
                .map(Compared::difference)
                .toList());
  }

  private Impact before(final LineageCompareRequest request) throws IOException {
    final boolean dated = request.getAsOf() != null;
    if (dated == (request.getBefore() != null)) {
      throw new BadRequestException("Compare with one of asOf and before");
    }
    if (dated && namesColumns(request.getQuery())) {
      throw new BadRequestException(
          "Only the lineage between assets is remembered, so columns cannot be compared with a date");
    }
    return dated
        ? analysis.asOf(request.getAsOf()).find(request.getQuery(), new StepTimer()).matching()
        : analysis.find(request.getBefore(), new StepTimer()).matching();
  }

  private static boolean namesColumns(final LineageQuery query) {
    return query.getRoots().stream()
        .anyMatch(root -> root.getColumns() != null && !root.getColumns().isEmpty());
  }

  private static Compared compared(final int node, final Impact before, final Impact after) {
    final Map<Integer, LineageNode> named =
        after.nodes().containsKey(node) ? after.nodes() : before.nodes();
    return new Compared(named.get(node), before.reached().get(node), after.reached().get(node));
  }

  private static int count(final List<Compared> differences, final ImpactDifferenceKind kind) {
    return (int) differences.stream().filter(difference -> difference.kind() == kind).count();
  }
}
