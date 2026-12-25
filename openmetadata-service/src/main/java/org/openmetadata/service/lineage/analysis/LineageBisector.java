package org.openmetadata.service.lineage.analysis;

import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

/**
 * Narrows down which asset broke first. The cause is every bad asset's own or lies upstream of it,
 * and nothing at or upstream of a good asset is the cause. The next asset to check is the one whose
 * answer, good or bad, leaves the fewest suspects.
 */
final class LineageBisector {
  /** Above this many suspects only as many candidates are compared, spread over all of them. */
  private static final int MAX_CANDIDATES = 2_000;

  /** What is left to suspect. {@code next} is null once only one suspect is left. */
  record Suspects(List<Integer> assets, Integer next) {}

  private final List<Integer> assets;
  private final Map<Integer, Integer> positions = new HashMap<>();
  private final Map<Integer, List<Integer>> upstreamOf;

  /** {@code upstreamOf} gives the assets directly upstream of each one. */
  LineageBisector(final List<Integer> assets, final Map<Integer, List<Integer>> upstreamOf) {
    this.assets = assets;
    this.upstreamOf = upstreamOf;
    for (int i = 0; i < assets.size(); i++) {
      positions.put(assets.get(i), i);
    }
  }

  Suspects suspects(final Collection<Integer> bad, final Collection<Integer> good) {
    final BitSet left = new BitSet();
    left.set(0, assets.size());
    bad.stream().filter(positions::containsKey).forEach(asset -> left.and(atOrUpstreamOf(asset)));
    good.stream()
        .filter(positions::containsKey)
        .forEach(asset -> left.andNot(atOrUpstreamOf(asset)));
    final List<Integer> suspects = left.stream().mapToObj(assets::get).toList();
    return new Suspects(suspects, next(left, suspects, Set.copyOf(bad)));
  }

  private Integer next(final BitSet left, final List<Integer> suspects, final Set<Integer> bad) {
    final int step = Math.max(1, suspects.size() / MAX_CANDIDATES);
    Integer best = null;
    int fewest = suspects.size();
    for (int i = 0; i < suspects.size(); i += step) {
      final int candidate = suspects.get(i);
      if (!bad.contains(candidate)) {
        final int leftAfter = worstCase(candidate, left, suspects.size());
        if (leftAfter < fewest) {
          best = candidate;
          fewest = leftAfter;
        }
      }
    }
    return best;
  }

  private int worstCase(final int candidate, final BitSet left, final int suspects) {
    final BitSet ifBad = atOrUpstreamOf(candidate);
    ifBad.and(left);
    final int kept = ifBad.cardinality();
    return Math.max(kept, suspects - kept);
  }

  private BitSet atOrUpstreamOf(final int asset) {
    final BitSet found = new BitSet(assets.size());
    final int[] stack = new int[assets.size()];
    int size = 1;
    stack[0] = positions.get(asset);
    found.set(stack[0]);
    while (size > 0) {
      final int current = stack[--size];
      final int[] before =
          upstreamOf.getOrDefault(assets.get(current), List.of()).stream()
              .filter(positions::containsKey)
              .mapToInt(positions::get)
              .filter(position -> !found.get(position))
              .distinct()
              .toArray();
      IntStream.of(before).forEach(found::set);
      System.arraycopy(before, 0, stack, size, before.length);
      size += before.length;
    }
    return found;
  }
}
