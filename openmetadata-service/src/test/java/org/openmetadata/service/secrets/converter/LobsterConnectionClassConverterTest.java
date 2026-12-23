package org.openmetadata.service.secrets.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.security.credentials.AWSCredentials;
import org.openmetadata.schema.security.credentials.AzureCredentials;
import org.openmetadata.schema.security.ssl.ValidateSSLClientConfig;
import org.openmetadata.schema.services.connections.database.MssqlConnection;
import org.openmetadata.schema.services.connections.pipeline.LobsterConnection;
import org.openmetadata.schema.services.connections.storage.ADLSConnection;
import org.openmetadata.schema.services.connections.storage.S3Connection;
import org.openmetadata.schema.utils.JsonUtils;

class LobsterConnectionClassConverterTest {

  private final ClassConverter converter =
      ClassConverterFactory.getConverter(LobsterConnection.class);

  private LobsterConnection roundTrip(final Object connection) {
    final LobsterConnection input = new LobsterConnection().withConnection(connection);
    final Object rawInput = JsonUtils.readValue(JsonUtils.pojoToJson(input), Object.class);
    return (LobsterConnection) converter.convert(rawInput);
  }

  @Test
  void testConvertsS3Connection() {
    final S3Connection s3 =
        new S3Connection()
            .withAwsConfig(
                new AWSCredentials()
                    .withAwsRegion("us-east-1")
                    .withAwsSecretAccessKey("aws-secret-key"))
            .withBucketNames(List.of("lobster-exports"));

    final S3Connection result = assertInstanceOf(S3Connection.class, roundTrip(s3).getConnection());
    assertEquals(List.of("lobster-exports"), result.getBucketNames());
    assertEquals("aws-secret-key", result.getAwsConfig().getAwsSecretAccessKey());
  }

  @Test
  void testConvertsAdlsConnection() {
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
        assertInstanceOf(ADLSConnection.class, roundTrip(adls).getConnection());
    assertEquals("lobster-exports", result.getContainerName());
    assertEquals("client-secret", result.getCredentials().getClientSecret());
  }

  @Test
  void testConvertsLocalPathConnection() {
    assertEquals("/opt/lobster/exports", roundTrip("/opt/lobster/exports").getConnection());
  }

  @Test
  void testConvertsDatabaseConnection() {
    final MssqlConnection database =
        new MssqlConnection()
            .withHostPort("lobster-db:1433")
            .withDatabase("lobster")
            .withUsername("reader")
            .withPassword("db-password")
            .withSslConfig(new ValidateSSLClientConfig().withCaCertificate("ca-certificate"));

    final MssqlConnection result =
        assertInstanceOf(MssqlConnection.class, roundTrip(database).getConnection());
    assertEquals("lobster", result.getDatabase());
    assertEquals("db-password", result.getPassword());
    final ValidateSSLClientConfig ssl =
        assertInstanceOf(ValidateSSLClientConfig.class, result.getSslConfig());
    assertEquals("ca-certificate", ssl.getCaCertificate());
  }
}
