package org.openmetadata.service.lineage.analysis;

import jakarta.ws.rs.ServiceUnavailableException;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.openmetadata.schema.api.lineage.LineageAssetCounts;
import org.openmetadata.schema.api.lineage.LineageDirectCounts;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.LineageStores;
import org.openmetadata.service.lineage.read.DirectLineageCounts;
import org.openmetadata.service.lineage.read.DirectLineageCounts.Counts;
import org.openmetadata.service.lineage.read.LineageReads;
import org.openmetadata.service.search.lineage.LineageDocuments;
import org.openmetadata.service.search.lineage.LineageGraphs;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/** The questions one caller can ask of lineage. */
public record LineageAnalyses(
    LineageAnalysis analysis,
    FaultFinder faults,
    LineageComparer comparer,
    ChangeChecker checker,
    OwnerCounter owners,
    UnusedAssetFinder unused,
    DirectLineageCounts counts) {

  /** One of the questions. */
  @FunctionalInterface
  public interface Question<T> {
    T ask(LineageAnalyses analyses) throws IOException;
  }

  /** The answer for {@code caller}. Only the lineage tables can give it. */
  public static <T> T ask(final SubjectContext caller, final Question<T> question)
      throws IOException {
    return LineageStores.ask(caller.isBot(), reads -> question.ask(of(reads, caller)))
        .orElseThrow(
            () ->
                new ServiceUnavailableException(
                    "Impact analysis reads the lineage tables, which this server does not use."
                        + " Set lineage.writeTables and lineage.readTables to true."));
  }

  private static LineageAnalyses of(final LineageReads reads, final SubjectContext caller) {
    final LineageDocuments documents =
        Entity.getSearchRepository().getSearchClient().lineageDocuments();
    final Function<List<EntityReference>, Set<UUID>> hidden = LineageGraphs.hiddenFrom(caller);
    final LineageAnalysis analysis = new LineageAnalysis(reads, documents, hidden);
    final DirectLineageCounts counts = new DirectLineageCounts(reads);
    return new LineageAnalyses(
        analysis,
        new FaultFinder(reads, analysis),
        new LineageComparer(analysis),
        new ChangeChecker(analysis),
        new OwnerCounter(analysis, documents),
        new UnusedAssetFinder(documents, counts, hidden),
        counts);
  }

  /** How many visible assets each of these is joined to directly, in the same order. */
  public LineageDirectCounts directCounts(final List<UUID> assetIds) {
    final Map<UUID, Counts> found = counts.of(assetIds, analysis.visibility(false));
    return new LineageDirectCounts()
        .withData(
            assetIds.stream()
                .map(
                    id -> {
                      final Counts asset = found.getOrDefault(id, Counts.NONE);
                      return new LineageAssetCounts()
                          .withId(id)
                          .withUpstream(asset.upstream())
                          .withDownstream(asset.downstream());
                    })
                .toList());
  }
}
