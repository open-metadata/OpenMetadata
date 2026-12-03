package org.openmetadata.service.clients.pipeline.config.types;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.metadataIngestion.ApplicationPipeline;
import org.openmetadata.schema.metadataIngestion.OpenMetadataAppConfig;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.fernet.Fernet;

/**
 * Builds the configuration a runner executes an application with. An app may keep values of its
 * configuration Fernet-encrypted in its pipeline; a runner holds no key, so what is built for it
 * carries them decrypted. The pipeline itself is left as it is.
 */
public class ApplicationWorkflowConfig {
  public OpenMetadataAppConfig buildOMApplicationConfig(IngestionPipeline ingestionPipeline) {

    ApplicationPipeline externalApplicationConfig =
        JsonUtils.convertValue(
            ingestionPipeline.getSourceConfig().getConfig(), ApplicationPipeline.class);

    return new OpenMetadataAppConfig()
        .withSourcePythonClass(externalApplicationConfig.getSourcePythonClass())
        .withAppConfig(decrypted(externalApplicationConfig.getAppConfig()))
        .withAppPrivateConfig(decrypted(externalApplicationConfig.getAppPrivateConfig()));
  }

  /**
   * A copy of {@code value} with every Fernet-encrypted string in it decrypted, or {@code value}
   * itself when this server has no Fernet key to decrypt with.
   */
  static Object decrypted(Object value) {
    return Fernet.getInstance().isKeyDefined() ? decryptedCopy(value) : value;
  }

  private static Object decryptedCopy(Object value) {
    return switch (value) {
      case null -> null;
      case Map<?, ?> map -> {
        Map<Object, Object> copy = new LinkedHashMap<>();
        map.forEach((key, item) -> copy.put(key, decryptedCopy(item)));
        yield copy;
      }
      case List<?> list -> {
        List<Object> copy = new ArrayList<>();
        list.forEach(item -> copy.add(decryptedCopy(item)));
        yield copy;
      }
      case String text -> Fernet.getInstance().decryptIfApplies(text);
      default -> value;
    };
  }
}
