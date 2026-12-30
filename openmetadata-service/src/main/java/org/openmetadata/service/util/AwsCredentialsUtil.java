package org.openmetadata.service.util;

import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.openmetadata.schema.security.credentials.AWSBaseConfig;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.auth.StsAssumeRoleCredentialsProvider;
import software.amazon.awssdk.services.sts.model.AssumeRoleRequest;
import software.amazon.awssdk.utils.IoUtils;
import software.amazon.awssdk.utils.SdkAutoCloseable;

@Slf4j
public class AwsCredentialsUtil {

  private static final int MAX_RETRY_ATTEMPTS = 10;
  private static final String DEFAULT_BEDROCK_ROLE_SESSION = "collate-bedrock";

  private AwsCredentialsUtil() {}

  /**
   * Client override that retries throttling errors (HTTP 429 / ThrottlingException) with
   * exponential backoff and full jitter. Bedrock returns 429 when several OpenMetadata clusters
   * share the same regional quota, and the SDK's default of 4 attempts is often not enough under
   * that contention.
   */
  public static ClientOverrideConfiguration throttleResilientOverrideConfiguration() {
    return ClientOverrideConfiguration.builder()
        .retryStrategy(
            AwsRetryStrategy.standardRetryStrategy().toBuilder()
                .maxAttempts(MAX_RETRY_ATTEMPTS)
                .build())
        .build();
  }

  public static AwsCredentialsProvider buildCredentialsProvider(AWSBaseConfig config) {
    return buildCredentialsProvider(config, new AWSBaseConfig().getAssumeRoleSessionName());
  }

  public static BedrockRuntimeClient buildBedrockRuntimeClient(AWSBaseConfig config) {
    final AwsCredentialsProvider provider =
        buildCredentialsProvider(config, DEFAULT_BEDROCK_ROLE_SESSION);
    final BedrockRuntimeClient client;
    try {
      client =
          BedrockRuntimeClient.builder()
              .credentialsProvider(provider)
              .region(Region.of(config.getRegion()))
              .overrideConfiguration(throttleResilientOverrideConfiguration())
              .build();
    } catch (RuntimeException e) {
      IoUtils.closeIfCloseable(provider, LOG);
      throw e;
    }
    return client;
  }

  private static AwsCredentialsProvider buildCredentialsProvider(
      AWSBaseConfig config, String defaultSessionName) {
    final String roleArn = config.getAssumeRoleArn();
    final boolean assumeRole = StringUtils.isNotEmpty(roleArn);
    if (assumeRole && roleArn.isBlank()) {
      throw new IllegalArgumentException("assumeRoleArn must be a nonblank IAM role ARN");
    }
    if (!assumeRole && StringUtils.isNotBlank(config.getAssumeRoleExternalId())) {
      throw new IllegalArgumentException("assumeRoleExternalId requires assumeRoleArn");
    }

    final AwsCredentialsProvider baseProvider = buildBaseProvider(config);
    return assumeRole
        ? buildAssumeRoleProvider(config, baseProvider, defaultSessionName)
        : baseProvider;
  }

  private static AwsCredentialsProvider buildBaseProvider(AWSBaseConfig config) {
    if (StringUtils.isNotEmpty(config.getAccessKeyId())
        && StringUtils.isNotEmpty(config.getSecretAccessKey())) {
      if (StringUtils.isNotEmpty(config.getSessionToken())) {
        LOG.info("Using AWS session credentials (temporary credentials)");
        return StaticCredentialsProvider.create(
            AwsSessionCredentials.create(
                config.getAccessKeyId(), config.getSecretAccessKey(), config.getSessionToken()));
      }
      LOG.info("Using AWS static credentials (access key/secret key)");
      return StaticCredentialsProvider.create(
          AwsBasicCredentials.create(config.getAccessKeyId(), config.getSecretAccessKey()));
    }
    if (Boolean.TRUE.equals(config.getEnabled())) {
      LOG.info("Using AWS default credential provider chain (IAM role, environment, etc.)");
      return DefaultCredentialsProvider.builder().build();
    }
    throw new IllegalArgumentException(
        "AWS credentials not configured. Either provide accessKeyId/secretAccessKey "
            + "or set enabled=true to use IAM authentication via the default credential provider chain.");
  }

  private static AwsCredentialsProvider buildAssumeRoleProvider(
      AWSBaseConfig config, AwsCredentialsProvider baseProvider, String defaultSessionName) {
    final AssumeRoleRequest request =
        AssumeRoleRequest.builder()
            .roleArn(config.getAssumeRoleArn())
            .roleSessionName(
                StringUtils.defaultIfBlank(config.getAssumeRoleSessionName(), defaultSessionName))
            .externalId(StringUtils.defaultIfBlank(config.getAssumeRoleExternalId(), null))
            .build();
    LOG.info("Using STS assume role authentication");
    final StsClient stsClient =
        StsClient.builder()
            .credentialsProvider(baseProvider)
            .region(Region.of(config.getRegion()))
            .build();
    return new AssumedRoleCredentialsProvider(stsClient, request);
  }

  private static final class AssumedRoleCredentialsProvider
      implements AwsCredentialsProvider, SdkAutoCloseable {
    private final StsClient stsClient;
    private final StsAssumeRoleCredentialsProvider delegate;
    private final AtomicBoolean closed = new AtomicBoolean();

    private AssumedRoleCredentialsProvider(StsClient stsClient, AssumeRoleRequest request) {
      this.stsClient = stsClient;
      this.delegate =
          StsAssumeRoleCredentialsProvider.builder()
              .stsClient(stsClient)
              .refreshRequest(request)
              .build();
    }

    @Override
    public AwsCredentials resolveCredentials() {
      return delegate.resolveCredentials();
    }

    @Override
    public void close() {
      // The SDK can close the same provider through both credential and identity options.
      if (closed.compareAndSet(false, true)) {
        try (stsClient) {
          delegate.close();
        }
      }
    }
  }

  public static Region getRegion(AWSBaseConfig config) {
    return StringUtils.isNotEmpty(config.getRegion()) ? Region.of(config.getRegion()) : null;
  }

  public static boolean isAwsConfigured(AWSBaseConfig config) {
    return config != null && StringUtils.isNotEmpty(config.getRegion());
  }

  public static boolean isAwsIamAuthEnabled(AWSBaseConfig config) {
    return config != null
        && Boolean.TRUE.equals(config.getEnabled())
        && StringUtils.isNotEmpty(config.getRegion());
  }

  public static boolean hasStaticCredentials(AWSBaseConfig config) {
    return config != null
        && StringUtils.isNotEmpty(config.getAccessKeyId())
        && StringUtils.isNotEmpty(config.getSecretAccessKey());
  }
}
