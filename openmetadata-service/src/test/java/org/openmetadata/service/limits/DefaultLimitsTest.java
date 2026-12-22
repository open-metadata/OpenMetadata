package org.openmetadata.service.limits;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmetadata.schema.configuration.LimitsConfiguration;
import org.openmetadata.service.OpenMetadataApplicationConfig;

class DefaultLimitsTest {
  @Test
  void limitsAreDisabledWhenConfigurationIsAbsent() {
    DefaultLimits limits = new DefaultLimits();
    limits.init(new OpenMetadataApplicationConfig(), null);

    assertFalse(limits.getLimitsConfig().getEnable());
  }

  @Test
  void reportsExplicitlyEnabledLimits() {
    OpenMetadataApplicationConfig config = new OpenMetadataApplicationConfig();
    config.setLimitsConfiguration(new LimitsConfiguration().withEnable(true));
    DefaultLimits limits = new DefaultLimits();
    limits.init(config, null);

    assertTrue(limits.getLimitsConfig().getEnable());
  }
}
