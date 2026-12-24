package org.openmetadata.service.lineage;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.service.lineage.read.CallerVisibility;
import org.openmetadata.service.lineage.read.DirectLineageCounts;
import org.openmetadata.service.lineage.read.DirectLineageCounts.Counts;
import org.openmetadata.service.lineage.read.DirectLineageCounts.Joined;
import org.openmetadata.service.lineage.read.EdgeReasons;
import org.openmetadata.service.search.lineage.LineageGraphs;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * What code outside the lineage package asks about the direct lineage of many assets. Every answer
 * is empty while this server reads lineage from search, and the caller then does so too.
 */
public final class DirectLineage {
  // Reports and rankings run in the background, so they wait for their turn like a bot.
  private static final boolean AS_BOT = true;

  private DirectLineage() {}

  /** How many assets that are not deleted lead to each of these, and how many each leads to. */
  public static Optional<Map<UUID, Counts>> counts(final Collection<UUID> assetIds) {
    return LineageStores.ask(AS_BOT, reads -> new DirectLineageCounts(reads).of(assetIds));
  }

  /** The same counts, of the assets {@code caller} may view. */
  public static Optional<Map<UUID, Counts>> countsFor(
      final SubjectContext caller, final Collection<UUID> assetIds) {
    return LineageStores.ask(
        caller.isBot(),
        reads ->
            new DirectLineageCounts(reads)
                .of(
                    assetIds,
                    new CallerVisibility(reads.nodes(), false, LineageGraphs.hiddenFrom(caller))));
  }

  /** What each source says about why the first asset leads to the second, as the caller may see it. */
  public static Optional<List<LineageDetails>> reasons(
      final SubjectContext caller, final EntityReference from, final EntityReference to) {
    return LineageStores.ask(
        caller.isBot(),
        reads ->
            new EdgeReasons(
                    reads,
                    new CallerVisibility(reads.nodes(), true, LineageGraphs.hiddenFrom(caller)))
                .of(from, to));
  }

  /** The pairs among these assets that an edge joins. */
  public static Optional<Set<Joined>> among(final Collection<UUID> assetIds) {
    return LineageStores.ask(AS_BOT, reads -> new DirectLineageCounts(reads).among(assetIds));
  }

  /**
   * Whether every edge into an asset says how it comes about: by SQL, a pipeline, a description or
   * column mappings. An asset nothing leads to is left out.
   */
  public static Optional<Map<UUID, Boolean>> explained(final Collection<UUID> assetIds) {
    return LineageStores.ask(AS_BOT, reads -> new DirectLineageCounts(reads).explained(assetIds));
  }
}
