package org.openmetadata.service.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class ObjectStorageConfigurationTest {

  private static final Validator VALIDATOR =
      Validation.buildDefaultValidatorFactory().getValidator();

  @Test
  void s3ProviderIgnoresAnIncompleteAzureBlock() {
    ObjectStorageConfiguration config = storage("s3", validS3(), new AzureConfiguration());

    assertTrue(VALIDATOR.validate(config).isEmpty());
  }

  @Test
  void azureProviderIgnoresAnIncompleteS3Block() {
    ObjectStorageConfiguration config = storage("azure", new S3Configuration(), validAzure());

    assertTrue(VALIDATOR.validate(config).isEmpty());
  }

  @Test
  void azureProviderNeedsNoCredentialFields() {
    AzureConfiguration azure = validAzure();
    azure.setBlobEndpoint("https://account.blob.core.windows.net");

    assertTrue(VALIDATOR.validate(storage("azure", null, azure)).isEmpty());
  }

  @Test
  void activeProviderBlockIsStillValidated() {
    S3Configuration s3WithoutBucket = new S3Configuration();
    s3WithoutBucket.setUseIamRole(true);

    assertEquals(
        Set.of("activeS3Configuration.bucketName", "activeS3Configuration.region"),
        violationPaths(storage(" S3 ", s3WithoutBucket, null)));
    assertEquals(
        Set.of("activeAzureConfiguration.containerName"),
        violationPaths(storage("azure", null, new AzureConfiguration())));
  }

  private static Set<String> violationPaths(ObjectStorageConfiguration config) {
    return VALIDATOR.validate(config).stream()
        .map(ConstraintViolation::getPropertyPath)
        .map(Object::toString)
        .collect(Collectors.toSet());
  }

  private static ObjectStorageConfiguration storage(
      String provider, S3Configuration s3, AzureConfiguration azure) {
    ObjectStorageConfiguration config = new ObjectStorageConfiguration();
    config.setProvider(provider);
    config.setS3Configuration(s3);
    config.setAzureConfiguration(azure);
    return config;
  }

  private static S3Configuration validS3() {
    S3Configuration s3 = new S3Configuration();
    s3.setBucketName("bucket");
    s3.setRegion("us-east-2");
    s3.setUseIamRole(true);
    return s3;
  }

  private static AzureConfiguration validAzure() {
    AzureConfiguration azure = new AzureConfiguration();
    azure.setContainerName("container");
    return azure;
  }
}
