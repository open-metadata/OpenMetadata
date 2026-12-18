package org.openmetadata.service.config;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class ObjectStorageConfiguration {

  @JsonProperty("enabled")
  private boolean enabled = false;

  @JsonProperty("maxFileSize")
  private long maxFileSize = 5 * 1024 * 1024; // 5MB in bytes

  /**
   * Provider can be "s3", "azure", or "noop" (for local testing).
   */
  @JsonProperty("provider")
  @NotNull
  private String provider;

  @JsonProperty("s3")
  private S3Configuration s3Configuration;

  @JsonProperty("azure")
  private AzureConfiguration azureConfiguration;

  // Only the active provider's block is validated; an inactive block may be left at its defaults.
  @JsonIgnore
  @Valid
  public S3Configuration getActiveS3Configuration() {
    return isProvider("s3") ? s3Configuration : null;
  }

  @JsonIgnore
  @Valid
  public AzureConfiguration getActiveAzureConfiguration() {
    return isProvider("azure") ? azureConfiguration : null;
  }

  private boolean isProvider(String name) {
    return provider != null && name.equalsIgnoreCase(provider.trim());
  }
}
