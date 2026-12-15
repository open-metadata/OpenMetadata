package org.openmetadata.service.apps.bundles.dataContracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.datacontract.DataContractResult;
import org.openmetadata.schema.entity.datacontract.FailedRule;
import org.openmetadata.schema.entity.datacontract.SemanticsValidation;

class ResultsContractFreshnessTest {
  private static final long NOW = 1_800_000_000_000L;
  private static final long HOUR = 3_600_000L;

  @Test
  void aContractWithoutAResultIsChecked() {
    assertTrue(ResultsContractFreshness.isStale(null, NOW - HOUR, false, NOW));
  }

  @Test
  void aResultNewerThanEverythingItDependsOnIsKept() {
    assertFalse(ResultsContractFreshness.isStale(NOW - HOUR, NOW - 2 * HOUR, false, NOW));
  }

  @Test
  void aChangeAfterTheLatestResultIsChecked() {
    assertTrue(ResultsContractFreshness.isStale(NOW - 2 * HOUR, NOW - HOUR, false, NOW));
  }

  @Test
  void aParentWithAnSlaIsCheckedEveryRun() {
    assertTrue(ResultsContractFreshness.isStale(NOW - HOUR, NOW - 2 * HOUR, true, NOW));
  }

  @Test
  void aResultOlderThanTheMaximumAgeIsChecked() {
    long tooOld = NOW - ResultsContractFreshness.MAX_RESULT_AGE.toMillis() - 1;
    assertTrue(ResultsContractFreshness.isStale(tooOld, tooOld - HOUR, false, NOW));
  }

  @Test
  void aResultWithoutSemanticsHasNoFailedRules() {
    assertEquals(Set.of(), ResultsContractFreshness.failedRuleNames(null));
    assertEquals(Set.of(), ResultsContractFreshness.failedRuleNames(new DataContractResult()));
  }

  @Test
  void theFailedRulesOfAResultAreReadByName() {
    DataContractResult result =
        new DataContractResult()
            .withSemanticsValidation(
                new SemanticsValidation()
                    .withFailedRules(
                        List.of(
                            new FailedRule().withRuleName("Has an owner"),
                            new FailedRule().withRuleName("Has a description"))));

    assertEquals(
        Set.of("Has an owner", "Has a description"),
        ResultsContractFreshness.failedRuleNames(result));
  }
}
