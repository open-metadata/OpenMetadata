package org.openmetadata.service.lineage.analysis;

import java.util.Optional;
import org.openmetadata.service.Entity;
import org.openmetadata.service.lineage.LineageStores;
import org.openmetadata.service.lineage.read.LineageReads;
import org.openmetadata.service.search.lineage.LineageGraphs;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/** The questions one caller can ask of lineage. */
public record LineageAnalyses(LineageAnalysis analysis, FaultFinder faults) {

  /** Empty while this server does not read the lineage tables. */
  public static Optional<LineageAnalyses> as(final SubjectContext caller) {
    return LineageStores.reads().map(reads -> of(reads, caller));
  }

  private static LineageAnalyses of(final LineageReads reads, final SubjectContext caller) {
    final LineageAnalysis analysis =
        new LineageAnalysis(
            reads,
            Entity.getSearchRepository().getSearchClient().lineageDocuments(),
            LineageGraphs.hiddenFrom(caller));
    return new LineageAnalyses(analysis, new FaultFinder(reads, analysis));
  }
}
