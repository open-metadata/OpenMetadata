package org.openmetadata.service.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.openmetadata.schema.security.credentials.AWSBaseConfig;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.StsClientBuilder;
import software.amazon.awssdk.services.sts.model.AssumeRoleRequest;
import software.amazon.awssdk.services.sts.model.AssumeRoleResponse;
import software.amazon.awssdk.services.sts.model.Credentials;

class AwsCredentialsUtilTest {

  @Test
  void testBuildCredentialsProviderWithStaticCredentials() {
    AWSBaseConfig config = new AWSBaseConfig();
    config.setRegion("us-east-1");
    config.setAccessKeyId("AKIAIOSFODNN7EXAMPLE");
    config.setSecretAccessKey("wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY");

    AwsCredentialsProvider provider = AwsCredentialsUtil.buildCredentialsProvider(config);

    assertNotNull(provider);
    assertInstanceOf(StaticCredentialsProvider.class, provider);
  }

  @Test
  void testBuildCredentialsProviderWithSessionCredentials() {
    AWSBaseConfig config = new AWSBaseConfig();
    config.setRegion("us-east-1");
    config.setAccessKeyId("AKIAIOSFODNN7EXAMPLE");
    config.setSecretAccessKey("wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY");
    config.setSessionToken("FwoGZXIvYXdzEBYaDKT...");

    AwsCredentialsProvider provider = AwsCredentialsUtil.buildCredentialsProvider(config);

    assertNotNull(provider);
    assertInstanceOf(StaticCredentialsProvider.class, provider);
  }

  @Test
  void testBuildCredentialsProviderWithNoCredentials() {
    AWSBaseConfig config = new AWSBaseConfig();
    config.setRegion("us-east-1");
    config.setEnabled(true);

    AwsCredentialsProvider provider = AwsCredentialsUtil.buildCredentialsProvider(config);

    assertNotNull(provider);
    assertInstanceOf(DefaultCredentialsProvider.class, provider);
  }

  @Test
  void testBuildCredentialsProviderWithOnlyAccessKey() {
    AWSBaseConfig config = new AWSBaseConfig();
    config.setRegion("us-east-1");
    config.setAccessKeyId("AKIAIOSFODNN7EXAMPLE");
    config.setEnabled(true);

    AwsCredentialsProvider provider = AwsCredentialsUtil.buildCredentialsProvider(config);

    assertNotNull(provider);
    assertInstanceOf(DefaultCredentialsProvider.class, provider);
  }

  @Test
  void testBuildCredentialsProviderWithEmptyCredentials() {
    AWSBaseConfig config = new AWSBaseConfig();
    config.setRegion("us-east-1");
    config.setAccessKeyId("");
    config.setSecretAccessKey("");
    config.setEnabled(true);

    AwsCredentialsProvider provider = AwsCredentialsUtil.buildCredentialsProvider(config);

    assertNotNull(provider);
    assertInstanceOf(DefaultCredentialsProvider.class, provider);
  }

  @Test
  void testIsAwsConfiguredWithRegion() {
    AWSBaseConfig config = new AWSBaseConfig();
    config.setRegion("us-east-1");

    assertTrue(AwsCredentialsUtil.isAwsConfigured(config));
  }

  @Test
  void testIsAwsConfiguredWithoutRegion() {
    AWSBaseConfig config = new AWSBaseConfig();

    assertFalse(AwsCredentialsUtil.isAwsConfigured(config));
  }

  @Test
  void testIsAwsConfiguredWithEmptyRegion() {
    AWSBaseConfig config = new AWSBaseConfig();
    config.setRegion("");

    assertFalse(AwsCredentialsUtil.isAwsConfigured(config));
  }

  @Test
  void testIsAwsConfiguredWithNullConfig() {
    assertFalse(AwsCredentialsUtil.isAwsConfigured(null));
  }

  @Test
  void testGetRegionWithValidRegion() {
    AWSBaseConfig config = new AWSBaseConfig();
    config.setRegion("us-west-2");

    Region region = AwsCredentialsUtil.getRegion(config);

    assertNotNull(region);
    assertEquals(Region.US_WEST_2, region);
  }

  @Test
  void testGetRegionWithEmptyRegion() {
    AWSBaseConfig config = new AWSBaseConfig();
    config.setRegion("");

    Region region = AwsCredentialsUtil.getRegion(config);

    assertNull(region);
  }

  @Test
  void testGetRegionWithNullRegion() {
    AWSBaseConfig config = new AWSBaseConfig();

    Region region = AwsCredentialsUtil.getRegion(config);

    assertNull(region);
  }

  @Test
  void testAwsConfigInheritance() {
    // Test that AwsConfiguration (which extends AWSBaseConfig) works with the utility
    org.openmetadata.schema.service.configuration.elasticsearch.AwsConfiguration awsConfig =
        new org.openmetadata.schema.service.configuration.elasticsearch.AwsConfiguration();
    awsConfig.setRegion("eu-west-1");
    awsConfig.setAccessKeyId("AKIAIOSFODNN7EXAMPLE");
    awsConfig.setSecretAccessKey("wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY");
    awsConfig.setServiceName("es");

    // AwsConfiguration extends AWSBaseConfig, so it should work with the utility
    assertTrue(AwsCredentialsUtil.isAwsConfigured(awsConfig));
    AwsCredentialsProvider provider = AwsCredentialsUtil.buildCredentialsProvider(awsConfig);
    assertNotNull(provider);
    assertInstanceOf(StaticCredentialsProvider.class, provider);
    assertEquals("es", awsConfig.getServiceName());
  }

  @ParameterizedTest
  @CsvSource({"TestSession, TestSession", "'', collate-bedrock"})
  void assumesConfiguredRoleAndReusesSessionUntilClientCloses(
      String sessionName, String expectedSessionName) {
    final AWSBaseConfig config =
        new AWSBaseConfig()
            .withRegion("us-east-1")
            .withAccessKeyId("source-key")
            .withSecretAccessKey("source-secret")
            .withAssumeRoleArn("arn:aws:iam::123456789012:role/CrossAccountRole")
            .withAssumeRoleExternalId("customer-external-id")
            .withAssumeRoleSessionName(sessionName);
    final StsClient sts = mock(StsClient.class);
    final StsClientBuilder builder = mock(StsClientBuilder.class, RETURNS_SELF);
    when(builder.build()).thenReturn(sts);
    when(sts.assumeRole(any(AssumeRoleRequest.class))).thenReturn(assumedRoleResponse());

    try (var stsFactory = mockStatic(StsClient.class)) {
      stsFactory.when(StsClient::builder).thenReturn(builder);
      try (var client = AwsCredentialsUtil.buildBedrockRuntimeClient(config)) {
        final var identity = client.serviceClientConfiguration().credentialsProvider();
        final AwsSessionCredentials credentials =
            assertInstanceOf(AwsSessionCredentials.class, identity.resolveIdentity().join());
        assertEquals("target-key", credentials.accessKeyId());
        assertEquals("target-token", credentials.sessionToken());
        assertEquals("target-key", identity.resolveIdentity().join().accessKeyId());
      }
    }

    final var request = ArgumentCaptor.forClass(AssumeRoleRequest.class);
    verify(sts).assumeRole(request.capture());
    assertEquals("arn:aws:iam::123456789012:role/CrossAccountRole", request.getValue().roleArn());
    assertEquals("customer-external-id", request.getValue().externalId());
    assertEquals(expectedSessionName, request.getValue().roleSessionName());
    verify(builder).region(Region.US_EAST_1);
    verify(sts).close();
  }

  @Test
  void rejectsExternalIdWithoutRole() {
    final AWSBaseConfig config =
        new AWSBaseConfig()
            .withEnabled(true)
            .withAssumeRoleArn("")
            .withAssumeRoleExternalId("customer-external-id");

    final var error =
        assertThrows(
            IllegalArgumentException.class,
            () -> AwsCredentialsUtil.buildCredentialsProvider(config));

    assertTrue(error.getMessage().contains("assumeRoleExternalId requires assumeRoleArn"));
  }

  @Test
  void rejectsWhitespaceOnlyRoleInsteadOfUsingSourceCredentials() {
    final AWSBaseConfig config = new AWSBaseConfig().withEnabled(true).withAssumeRoleArn(" ");

    final var error =
        assertThrows(
            IllegalArgumentException.class,
            () -> AwsCredentialsUtil.buildCredentialsProvider(config));

    assertTrue(error.getMessage().contains("assumeRoleArn must be a nonblank IAM role ARN"));
  }

  private static AssumeRoleResponse assumedRoleResponse() {
    return AssumeRoleResponse.builder()
        .credentials(
            Credentials.builder()
                .accessKeyId("target-key")
                .secretAccessKey("target-secret")
                .sessionToken("target-token")
                .expiration(Instant.now().plusSeconds(3600))
                .build())
        .build();
  }

  @Test
  void testEndpointUrlConfiguration() {
    AWSBaseConfig config = new AWSBaseConfig();
    config.setRegion("us-east-1");
    config.setEndpointUrl(URI.create("http://localhost:4566"));

    assertEquals(URI.create("http://localhost:4566"), config.getEndpointUrl());
    assertTrue(AwsCredentialsUtil.isAwsConfigured(config));
  }

  @Test
  void testThrottleResilientOverrideRetriesBeyondSdkDefault() {
    ClientOverrideConfiguration override =
        AwsCredentialsUtil.throttleResilientOverrideConfiguration();

    assertTrue(override.retryStrategy().isPresent());
    assertEquals(10, override.retryStrategy().get().maxAttempts());
  }

  @Test
  void testBuildCredentialsProviderThrowsWhenNotConfigured() {
    AWSBaseConfig config = new AWSBaseConfig();
    config.setRegion("us-east-1");

    IllegalArgumentException exception =
        assertThrows(
            IllegalArgumentException.class,
            () -> AwsCredentialsUtil.buildCredentialsProvider(config));

    assertTrue(exception.getMessage().contains("AWS credentials not configured"));
  }
}
