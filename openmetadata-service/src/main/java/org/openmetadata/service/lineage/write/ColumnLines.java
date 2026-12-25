package org.openmetadata.service.lineage.write;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Adds what a source now says about the columns of an edge to what it said before. A source that
 * reads one query at a time sees some of the columns each time, and never all of them.
 */
final class ColumnLines {
  /** Which columns make another one, and with which function if that is known. */
  record Line<C>(C to, Set<C> from, String function) {}

  private record Ends<C>(C to, Set<C> from) {}

  private record Pair<C>(C to, C from) {}

  private ColumnLines() {}

  /**
   * Every line of both. For a line both have, the reported function counts, or the stored one if
   * none was reported. A stored line without a function goes when all it says is reported with one:
   * the source has since learned to tell apart what makes the column.
   */
  static <C> List<Line<C>> join(final List<Line<C>> stored, final List<Line<C>> reported) {
    final Map<Ends<C>, String> functions = new LinkedHashMap<>();
    stored.forEach(line -> functions.put(new Ends<>(line.to(), line.from()), line.function()));
    final Set<Pair<C>> explained = new HashSet<>();
    for (final Line<C> line : reported) {
      final Ends<C> ends = new Ends<>(line.to(), line.from());
      functions.put(ends, line.function() == null ? functions.get(ends) : line.function());
      if (line.function() != null) {
        line.from().forEach(from -> explained.add(new Pair<>(line.to(), from)));
      }
    }
    final List<Line<C>> joined = new ArrayList<>();
    functions.forEach(
        (ends, function) -> {
          final boolean superseded =
              function == null
                  && ends.from().stream()
                      .allMatch(from -> explained.contains(new Pair<>(ends.to(), from)));
          if (!superseded) {
            joined.add(new Line<>(ends.to(), ends.from(), function));
          }
        });
    return joined;
  }
}
