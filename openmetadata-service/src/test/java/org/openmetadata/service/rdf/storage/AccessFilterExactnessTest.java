/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.rdf.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcement;
import org.openmetadata.service.security.policyenforcement.PolicyEnforcementStubs;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/** Guards ADR:2026-12-22-graph-reads-say-when-the-access-filter-may-hide-rows. */
class AccessFilterExactnessTest {
  private static final String BODY = "rows";
  private static final AccessScope FILTERED =
      AccessScope.forUser(
          new SubjectContext(new User().withName("alice").withIsAdmin(false), null));
  private static final AccessScope UNFILTERED =
      AccessScope.system(AccessScope.SystemReason.UNIT_TEST);

  private AutoCloseable enforcement;

  @BeforeEach
  void enforceTheKnowledgeGraph() {
    enforcement = PolicyEnforcementStubs.storing(PolicyEnforcement.Surface.KNOWLEDGE_GRAPH);
  }

  @AfterEach
  void restoreEnforcement() throws Exception {
    enforcement.close();
  }

  @Test
  void aFilteredReadThatNothingReportedIsNotExact() {
    SparqlReadResult read = AccessFilterExactness.observe(FILTERED, () -> BODY);

    assertEquals(BODY, read.body());
    assertFalse(read.exact());
  }

  @Test
  void anUnfilteredReadIsExactWithoutAReport() {
    assertTrue(AccessFilterExactness.observe(UNFILTERED, () -> BODY).exact());
  }

  /** One inexact request is enough to leave rows out of the answer, whatever its position. */
  @ParameterizedTest
  @CsvSource({"true,true,true", "true,false,false", "false,true,false", "false,false,false"})
  void aReadIsExactOnlyWhenEveryRequestBehindItWas(boolean first, boolean second, boolean exact) {
    SparqlReadResult read =
        AccessFilterExactness.observe(
            FILTERED,
            () -> {
              AccessFilterExactness.report(first);
              AccessFilterExactness.report(second);
              return BODY;
            });

    assertEquals(exact, read.exact());
  }

  /** A report from a thread the caller does not observe is lost, and lost is not exact. */
  @Test
  void aReportFromAnotherThreadDoesNotMakeTheReadExact() {
    SparqlReadResult read =
        AccessFilterExactness.observe(
            FILTERED,
            () -> {
              // On the common pool, join() from a parallel JUnit worker may run the task itself.
              CompletableFuture.runAsync(
                      () -> AccessFilterExactness.report(true), Thread::startVirtualThread)
                  .join();
              return BODY;
            });

    assertFalse(read.exact());
  }

  @Test
  void aFailedReadLeavesNothingForTheNextOneOnItsThread() {
    assertThrows(
        IllegalStateException.class,
        () ->
            AccessFilterExactness.observe(
                FILTERED,
                () -> {
                  AccessFilterExactness.report(true);
                  throw new IllegalStateException("store is down");
                }));
    AccessFilterExactness.report(true);

    assertFalse(AccessFilterExactness.observe(FILTERED, () -> BODY).exact());
  }

  @Test
  void observationsDoNotNest() {
    assertThrows(
        IllegalStateException.class,
        () ->
            AccessFilterExactness.observe(
                FILTERED, () -> AccessFilterExactness.observe(FILTERED, () -> BODY).body()));
  }
}
