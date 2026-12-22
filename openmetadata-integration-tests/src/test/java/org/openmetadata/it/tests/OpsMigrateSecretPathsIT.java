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

package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.bootstrap.ForkedOperations;

/**
 * {@code migrate-secret-paths} as an operator runs it: in its own JVM, over the suite's whole
 * database. The command's moves are covered by {@code SecretPathMigrationIT}; this checks the
 * command around them. The forked command's in-memory secrets manager starts empty, so nothing it
 * reads is moved.
 */
class OpsMigrateSecretPathsIT {
  private static final String COMMAND = "migrate-secret-paths";
  private static final String OLD_CLUSTER = "ops-it-old-cluster";
  private static final Set<Integer> FINISHED = Set.of(0, 3);
  private static final Consumer<ObjectNode> EXTERNAL_MANAGER =
      config ->
          ((ObjectNode) config.path("secretsManagerConfiguration"))
              .put("secretsManager", "in-memory");

  @Test
  void aReportReadsEveryTableAndChangesNothing() {
    ForkedOperations.Outcome outcome =
        ForkedOperations.runCapturing(EXTERNAL_MANAGER, COMMAND, "--from-cluster", OLD_CLUSTER);

    assertTrue(FINISHED.contains(outcome.exitCode()), outcome.output());
    assertTrue(outcome.output().contains("Report only, nothing was changed"), outcome.output());
  }

  @Test
  void anAppliedRunWritesTheServerConnectionSecretsAtTheCurrentIds() {
    ForkedOperations.Outcome outcome =
        ForkedOperations.runCapturing(
            EXTERNAL_MANAGER, COMMAND, "--from-cluster", OLD_CLUSTER, "--apply", "--yes");

    assertTrue(FINISHED.contains(outcome.exitCode()), outcome.output());
    assertTrue(outcome.output().contains("Moved secrets this deployment wrote"), outcome.output());
    assertFalse(
        outcome.output().contains("server connection secrets were not written"), outcome.output());
  }

  @Test
  void aDeploymentThatKeepsSecretsInTheDatabaseIsRefused() {
    ForkedOperations.Outcome outcome =
        ForkedOperations.runCapturing(
            config -> {}, COMMAND, "--from-cluster", OLD_CLUSTER, "--apply", "--yes");

    assertEquals(2, outcome.exitCode(), outcome.output());
    assertTrue(outcome.output().contains("Nothing was changed."), outcome.output());
  }
}
