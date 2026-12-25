package org.openmetadata.service.lineage.analysis;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.openmetadata.schema.api.lineage.LineageCheck;
import org.openmetadata.schema.api.lineage.LineageCheckRequest;
import org.openmetadata.schema.api.lineage.LineageRule;
import org.openmetadata.schema.api.lineage.LineageRuleResult;

/** Checks what a change reaches against rules, for a build to pass or fail. */
public final class ChangeChecker {
  private static final int ASSETS_NAMED = 20;

  private final LineageAnalysis analysis;

  ChangeChecker(final LineageAnalysis analysis) {
    this.analysis = analysis;
  }

  public LineageCheck check(final LineageCheckRequest request) throws IOException {
    final LineageAnalysis.Findings found = analysis.find(request.getQuery(), new StepTimer());
    final List<LineageRuleResult> results = new ArrayList<>();
    for (final LineageRule rule : request.getRules()) {
      results.add(result(rule, found));
    }
    final Impact reached = found.matching();
    final boolean complete = reached.truncation().isEmpty();
    return new LineageCheck()
        .withComplete(complete)
        .withPassed(complete && results.stream().allMatch(LineageRuleResult::getPassed))
        .withTotal(reached.reached().size())
        .withRules(results)
        .withHiddenAssets(reached.hidden())
        .withTruncatedBy(reached.truncation().orElse(null));
  }

  private LineageRuleResult result(final LineageRule rule, final LineageAnalysis.Findings found)
      throws IOException {
    final Impact covered = analysis.narrowed(found, rule.getMatch());
    final int assets = covered.reached().size();
    return new LineageRuleResult()
        .withName(rule.getName())
        .withPassed(assets <= rule.getMaxAssets())
        .withAssets(assets)
        .withMaxAssets(rule.getMaxAssets())
        .withData(analysis.firstOf(covered, found.query(), ASSETS_NAMED));
  }
}
