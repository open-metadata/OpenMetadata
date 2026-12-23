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

package org.openmetadata.service.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmetadata.service.secrets.SecretNamespace;
import org.openmetadata.service.secrets.SecretPathMigration;
import org.openmetadata.service.util.OpenMetadataOperations.SecretPathOptions;
import picocli.CommandLine;

class OpenMetadataOperationsMigrateSecretPathsTest {

  @Test
  void theOldPrefixDefaultsToTheCurrentOne() {
    assertEquals(
        new SecretNamespace("current", "old"), parse("--from-cluster", "old").from("current"));
  }

  @Test
  void theOldPrefixCanBeGivenOrLeftOut() {
    assertEquals(
        new SecretNamespace("before", "old"),
        parse("--from-cluster", "old", "--from-prefix", "before").from("current"));
    assertEquals(
        new SecretNamespace(null, "old"),
        parse("--from-cluster", "old", "--from-no-prefix").from("current"));
  }

  @Test
  void anOldPrefixAndNoPrefixCannotBothBeGiven() {
    assertThrows(
        CommandLine.ParameterException.class,
        () -> parse("--from-cluster", "old", "--from-prefix", "before", "--from-no-prefix"));
  }

  @Test
  void theOldClusterNameIsRequired() {
    assertThrows(CommandLine.ParameterException.class, () -> parse("--apply"));
  }

  @Test
  void flagsBecomeTheMigrationOptions() {
    SecretPathMigration.Options report = parse("--from-cluster", "old").toMigrationOptions("p");
    SecretPathMigration.Options apply =
        parse("--from-cluster", "old", "--apply", "--yes", "--delete-old").toMigrationOptions("p");

    assertEquals(SecretPathMigration.Mode.REPORT, report.mode());
    assertFalse(report.deleteOld());
    assertEquals(SecretPathMigration.Mode.APPLY, apply.mode());
    assertTrue(apply.deleteOld());
    assertTrue(apply.confirmed().getAsBoolean());
  }

  @Test
  void theCommandIsRegistered() {
    CommandLine commandLine = new CommandLine(new OpenMetadataOperations());

    assertTrue(commandLine.getSubcommands().containsKey("migrate-secret-paths"));
  }

  private static SecretPathOptions parse(String... args) {
    return CommandLine.populateCommand(new SecretPathOptions(), args);
  }
}
