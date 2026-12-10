package org.openmetadata.service.secrets.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.security.credentials.AWSCredentials;
import org.openmetadata.schema.security.credentials.AzureCredentials;
import org.openmetadata.schema.services.connections.pipeline.LobsterConnection;
import org.openmetadata.schema.services.connections.storage.ADLSConnection;
import org.openmetadata.schema.services.connections.storage.S3Connection;
import org.openmetadata.schema.utils.JsonUtils;

class LobsterConnectionClassConverterTest {

  private final ClassConverter converter =
      ClassConverterFactory.getConverter(LobsterConnection.class);

  private LobsterConnection roundTrip(final Object exportConnection) {
    final LobsterConnection input = new LobsterConnection().withExportConnection(exportConnection);
    final Object rawInput = JsonUtils.readValue(JsonUtils.pojoToJson(input), Object.class);
    return (LobsterConnection) converter.convert(rawInput);
  }

  @Test
  void testConvertsS3ExportConnection() {
    final S3Connection s3 =
        new S3Connection()
            .withAwsConfig(
                new AWSCredentials()
                    .withAwsRegion("us-east-1")
                    .withAwsSecretAccessKey("aws-secret-key"))
            .withBucketNames(List.of("lobster-exports"));

    final S3Connection result =
        assertInstanceOf(S3Connection.class, roundTrip(s3).getExportConnection());
    assertEquals(List.of("lobster-exports"), result.getBucketNames());
    assertEquals("aws-secret-key", result.getAwsConfig().getAwsSecretAccessKey());
  }

  @Test
  void testConvertsAdlsExportConnection() {
    final ADLSConnection adls =
        new ADLSConnection()
            .withContainerName("lobster-exports")
            .withCredentials(
                new AzureCredentials()
                    .withClientId("client-id")
                    .withClientSecret("client-secret")
                    .withTenantId("tenant-id")
                    .withAccountName("account"));

    final ADLSConnection result =
        assertInstanceOf(ADLSConnection.class, roundTrip(adls).getExportConnection());
    assertEquals("lobster-exports", result.getContainerName());
    assertEquals("client-secret", result.getCredentials().getClientSecret());
  }

  @Test
  void testConvertsLocalPathExportConnection() {
    assertEquals("/opt/lobster/exports", roundTrip("/opt/lobster/exports").getExportConnection());
  }
}
