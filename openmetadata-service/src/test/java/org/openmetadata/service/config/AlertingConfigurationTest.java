package org.openmetadata.service.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.dropwizard.configuration.EnvironmentVariableSubstitutor;
import io.dropwizard.configuration.FileConfigurationSourceProvider;
import io.dropwizard.configuration.SubstitutingSourceProvider;
import io.dropwizard.configuration.YamlConfigurationFactory;
import io.dropwizard.jackson.Jackson;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.events.AuditExcludeFilterFactory;
import org.openmetadata.service.events.AuditOnlyFilterFactory;
import org.openmetadata.service.logging.SwitchableAccessLayoutFactory;
import org.openmetadata.service.logging.SwitchableEventLayoutFactory;

/**
 * Every alerting setting of an earlier release is retired: a file that still sets them starts the
 * server, and the server names each one it ignores.
 */
class AlertingConfigurationTest {

  private static final String SHIPPED_CONFIG = "../conf/openmetadata.yaml";
  private static final Validator VALIDATOR =
      Validation.buildDefaultValidatorFactory().getValidator();

  @Test
  void theShippedFileSetsNoAlertingSetting() throws Exception {
    assertEquals(
        List.of(), parse("").getAlertingConfiguration().retiredSettingsInUse(), "retired in use");
  }

  @Test
  void aFileFromTheLastReleaseStillStartsTheServerAndItsAlertingSettingsAreNamed()
      throws Exception {
    AlertingConfiguration older =
        parse(
                """
                alerting:
                  tickTimeBudgetSeconds: 60
                  skipUnreachableTargetWithinTick: false
                  honourWebhookMethod: false
                  awaitEmailOutcome: true
                  targetSendConcurrency: 1
                """)
            .getAlertingConfiguration();

    assertEquals(
        List.of(
            "tickTimeBudgetSeconds",
            "skipUnreachableTargetWithinTick",
            "honourWebhookMethod",
            "awaitEmailOutcome",
            "targetSendConcurrency"),
        older.retiredSettingsInUse(),
        "retired in use");
  }

  // The shipped file with {@code extraBlock} appended at the top level.
  private static OpenMetadataApplicationConfig parse(String extraBlock) throws Exception {
    ObjectMapper objectMapper = Jackson.newObjectMapper();
    objectMapper.registerSubtypes(
        AuditExcludeFilterFactory.class,
        AuditOnlyFilterFactory.class,
        SwitchableEventLayoutFactory.class,
        SwitchableAccessLayoutFactory.class);
    YamlConfigurationFactory<OpenMetadataApplicationConfig> factory =
        new YamlConfigurationFactory<>(
            OpenMetadataApplicationConfig.class, VALIDATOR, objectMapper, "dw");
    Path withTheBlock = Files.createTempFile("alerting-config-", ".yaml");
    try {
      Files.writeString(
          withTheBlock, Files.readString(Path.of(SHIPPED_CONFIG)) + "\n" + extraBlock);
      return factory.build(
          new SubstitutingSourceProvider(
              new FileConfigurationSourceProvider(),
              new EnvironmentVariableSubstitutor(false, true)),
          withTheBlock.toString());
    } finally {
      Files.deleteIfExists(withTheBlock);
    }
  }
}
