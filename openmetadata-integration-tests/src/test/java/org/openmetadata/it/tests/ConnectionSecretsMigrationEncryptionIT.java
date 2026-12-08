package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.it.tests.ConnectionSecretsMigrationFixtures.assertRepairRecorded;
import static org.openmetadata.it.tests.ConnectionSecretsMigrationFixtures.configureEncryption;
import static org.openmetadata.it.tests.ConnectionSecretsMigrationFixtures.preserveUpgradeState;
import static org.openmetadata.it.tests.ConnectionSecretsMigrationFixtures.runNormalUpgrade;
import static org.openmetadata.it.tests.ConnectionSecretsMigrationFixtures.seedServices;
import static org.openmetadata.it.tests.ConnectionSecretsMigrationFixtures.storedServices;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.it.tests.ConnectionSecretsMigrationFixtures.LegacyService;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.it.util.TestTags;

/**
 * The 2.0.8 upgrade repairs connection secrets with encryption switched on and off.
 *
 * <p>Runs alone: it clears the key of the process-wide {@code Fernet} singleton the server uses for
 * every secret it reads or writes, deletes and restores the 2.0.8 rows of {@code
 * SERVER_CHANGE_LOG} and {@code SERVER_MIGRATION_SQL_LOGS}, and runs the whole 2.0.8 migration
 * workflow over the shared database. None of that can be limited to this test's services.
 */
@Tag(TestTags.SERIAL)
@ExtendWith(TestNamespaceExtension.class)
class ConnectionSecretsMigrationEncryptionIT {
  @TempDir Path migrationRoot;

  @ParameterizedTest
  @CsvSource({"true,true", "true,false", "false,true", "false,false"})
  void normalUpgradeHonorsEncryptionConfiguration(
      final boolean mlflow, final boolean encryptionEnabled, final TestNamespace ns)
      throws Exception {
    final var services = seedServices(mlflow, ns);
    final var plaintext = storedServices(services);
    try (final var state = preserveUpgradeState()) {
      state.resetLogs();
      configureEncryption(encryptionEnabled);
      runNormalUpgrade(migrationRoot, encryptionEnabled);
      assertRepairRecorded();
      assertUpgradeResult(services, plaintext, encryptionEnabled);
      assertRepeatUpgrade(services, encryptionEnabled);
    }
  }

  private void assertUpgradeResult(
      final List<LegacyService> services,
      final List<List<String>> plaintext,
      final boolean encryptionEnabled) {
    if (encryptionEnabled) {
      services.forEach(ConnectionSecretsMigrationFixtures::assertLegacyEncrypted);
    } else {
      assertEquals(plaintext, storedServices(services));
    }
  }

  private void assertRepeatUpgrade(
      final List<LegacyService> services, final boolean encryptionEnabled) throws Exception {
    final var migrated = storedServices(services);
    runNormalUpgrade(migrationRoot, encryptionEnabled);
    assertEquals(migrated, storedServices(services));
    if (!encryptionEnabled) {
      configureEncryption(true);
      runNormalUpgrade(migrationRoot, true);
      assertEquals(migrated, storedServices(services));
    }
  }
}
