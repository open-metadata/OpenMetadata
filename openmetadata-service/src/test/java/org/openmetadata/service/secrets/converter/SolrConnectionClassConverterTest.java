package org.openmetadata.service.secrets.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.security.ssl.ValidateSSLClientConfig;
import org.openmetadata.schema.services.connections.search.SolrConnection;

class SolrConnectionClassConverterTest {

  private final ClassConverter converter = ClassConverterFactory.getConverter(SolrConnection.class);

  @Test
  void testConvertsSslConfigSoItsSecretsAreTyped() {
    final Map<String, Object> rawConnection =
        Map.of(
            "type", "Solr",
            "hostPort", "https://localhost:8983/solr",
            "verifySSL", "validate",
            "sslConfig",
                Map.of(
                    "caCertificate", "ca-pem",
                    "sslCertificate", "cert-pem",
                    "sslKey", "key-pem"));

    final SolrConnection result = (SolrConnection) converter.convert(rawConnection);

    final ValidateSSLClientConfig sslConfig =
        assertInstanceOf(ValidateSSLClientConfig.class, result.getSslConfig());
    assertEquals("ca-pem", sslConfig.getCaCertificate());
    assertEquals("cert-pem", sslConfig.getSslCertificate());
    assertEquals("key-pem", sslConfig.getSslKey());
  }
}
