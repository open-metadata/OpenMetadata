package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.catalog.security.client.SamlSSOClientConfig;
import org.openmetadata.catalog.type.IdentityProviderConfig;
import org.openmetadata.catalog.type.SamlSecurityConfig;
import org.openmetadata.catalog.type.ServiceProviderConfig;
import org.openmetadata.it.util.OssTestServer;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.auth.LdapConfiguration;
import org.openmetadata.schema.auth.ldapTrustStoreConfig.CustomTrustManagerConfig;
import org.openmetadata.schema.auth.ldapTrustStoreConfig.TruststoreConfig;
import org.openmetadata.schema.configuration.SecurityConfiguration;
import org.openmetadata.schema.security.client.OidcClientConfig;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;
import org.openmetadata.service.security.auth.SecurityConfigurationManager;

/**
 * The stored secrets of the security configuration: an admin reads every one masked, and a save
 * puts a masked one back only while the settings it is used with are unchanged. Otherwise the save
 * is refused and the secret has to be entered again.
 */
@Isolated
@Execution(ExecutionMode.SAME_THREAD)
class SecuritySettingsSecretsIT {
  private static final String PATH = "/v1/system/security/config";
  private static final String MASK = PasswordEntityMasker.PASSWORD_MASK;
  private static final String CLIENT_SECRET = "stored-client-secret-value";
  private static final String BIND_PASSWORD = "stored-bind-password";
  private static final String TRUST_STORE_PASSWORD = "stored-trust-store-password";
  private static final String SP_PRIVATE_KEY = "stored-sp-private-key";
  private static final String KEY_STORE_PASSWORD = "stored-key-store-password";
  private static final String DISCOVERY_URI =
      "https://idp.secrets-it.invalid/.well-known/openid-configuration";
  private static final String LDAP_HOST = "ldap.secrets-it.invalid";
  private static final String SSO_LOGIN_URL = "https://saml.secrets-it.invalid/sso";

  private static SecurityConfiguration original;

  @BeforeAll
  static void storeASecretForEveryProvider() {
    assumeFalse(OssTestServer.isExternalMode(), "Reconfigures the embedded server");
    original = live();
    SecurityConfiguration withSecrets = JsonUtils.deepCopy(original, SecurityConfiguration.class);
    withSecrets
        .getAuthenticationConfiguration()
        .withOidcConfiguration(
            new OidcClientConfig()
                .withId("secrets-it-client")
                .withSecret(CLIENT_SECRET)
                .withDiscoveryUri(DISCOVERY_URI))
        .withLdapConfiguration(
            new LdapConfiguration()
                .withHost(LDAP_HOST)
                .withPort(636)
                .withDnAdminPrincipal("cn=secrets-it")
                .withDnAdminPassword(BIND_PASSWORD)
                .withUserBaseDN("ou=people,dc=secrets-it")
                .withMailAttributeName("mail")
                .withSslEnabled(true)
                .withTruststoreConfigType(LdapConfiguration.TruststoreConfigType.CUSTOM_TRUST_STORE)
                .withTrustStoreConfig(
                    new TruststoreConfig()
                        .withCustomTrustManagerConfig(
                            new CustomTrustManagerConfig()
                                .withTrustStoreFilePath("/etc/secrets-it/truststore.jks")
                                .withTrustStoreFileFormat("JKS")
                                .withTrustStoreFilePassword(TRUST_STORE_PASSWORD))))
        .withSamlConfiguration(
            new SamlSSOClientConfig()
                .withIdp(
                    new IdentityProviderConfig()
                        .withEntityId("https://saml.secrets-it.invalid")
                        .withSsoLoginUrl(SSO_LOGIN_URL))
                .withSp(
                    new ServiceProviderConfig()
                        .withEntityId("secrets-it-sp")
                        .withSpPrivateKey(SP_PRIVATE_KEY))
                .withSecurity(
                    new SamlSecurityConfig()
                        .withKeyStoreFilePath("/etc/secrets-it/keystore.jks")
                        .withKeyStoreAlias("secrets-it")
                        .withKeyStorePassword(KEY_STORE_PASSWORD)));
    put(withSecrets);
  }

  @AfterAll
  static void restoreTheLiveConfiguration() {
    if (original != null) {
      put(original);
    }
  }

  @Test
  void everySecretIsReadMasked() {
    AuthenticationConfiguration read = read().getAuthenticationConfiguration();

    assertEquals(MASK, read.getOidcConfiguration().getSecret());
    assertEquals(MASK, read.getLdapConfiguration().getDnAdminPassword());
    assertEquals(MASK, trustStore(read).getTrustStoreFilePassword());
    assertEquals(MASK, read.getSamlConfiguration().getSp().getSpPrivateKey());
    assertEquals(MASK, read.getSamlConfiguration().getSecurity().getKeyStorePassword());
    assertTheStoredSecretsAreKept();
  }

  @Test
  void secretsSentBackMaskedAreKeptWhileTheirSettingsAreUnchanged() {
    put(read());

    assertTheStoredSecretsAreKept();
  }

  @Test
  void aMaskedClientSecretIsRefusedForAnotherProvider() {
    SecurityConfiguration moved = read();
    moved
        .getAuthenticationConfiguration()
        .getOidcConfiguration()
        .setDiscoveryUri("https://idp.elsewhere-it.invalid/.well-known/openid-configuration");

    OpenMetadataException refused = assertThrows(OpenMetadataException.class, () -> put(moved));

    assertEquals(400, refused.getStatusCode(), refused.getMessage());
    assertTrue(refused.getMessage().contains("/oidcConfiguration/secret"), refused.getMessage());
    assertEquals(
        DISCOVERY_URI,
        live().getAuthenticationConfiguration().getOidcConfiguration().getDiscoveryUri());
    assertTheStoredSecretsAreKept();
  }

  @Test
  void maskedSamlSecretsAreRefusedForAnotherIdentityProvider() {
    SecurityConfiguration moved = read();
    moved
        .getAuthenticationConfiguration()
        .getSamlConfiguration()
        .getIdp()
        .setSsoLoginUrl("https://saml.elsewhere-it.invalid/sso");

    OpenMetadataException refused = assertThrows(OpenMetadataException.class, () -> put(moved));

    assertEquals(400, refused.getStatusCode(), refused.getMessage());
    assertTrue(refused.getMessage().contains("spPrivateKey"), refused.getMessage());
    assertTrue(refused.getMessage().contains("keyStorePassword"), refused.getMessage());
    assertEquals(
        SSO_LOGIN_URL,
        live().getAuthenticationConfiguration().getSamlConfiguration().getIdp().getSsoLoginUrl());
  }

  @Test
  void aPatchMovingTheDirectoryNeedsTheBindPasswordAgain() {
    String patch =
        "[{\"op\":\"replace\",\"path\":\"/authenticationConfiguration/ldapConfiguration/host\","
            + "\"value\":\"ldap.elsewhere-it.invalid\"}]";

    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                SdkClients.adminClient()
                    .getHttpClient()
                    .executeForString(
                        HttpMethod.PATCH,
                        PATH,
                        patch,
                        RequestOptions.builder()
                            .header("Content-Type", "application/json-patch+json")
                            .build()));

    assertEquals(400, refused.getStatusCode(), refused.getMessage());
    assertTrue(refused.getMessage().contains("dnAdminPassword"), refused.getMessage());
    assertEquals(
        LDAP_HOST, live().getAuthenticationConfiguration().getLdapConfiguration().getHost());
  }

  private static void assertTheStoredSecretsAreKept() {
    AuthenticationConfiguration stored = live().getAuthenticationConfiguration();
    assertEquals(CLIENT_SECRET, stored.getOidcConfiguration().getSecret());
    assertEquals(BIND_PASSWORD, stored.getLdapConfiguration().getDnAdminPassword());
    assertEquals(TRUST_STORE_PASSWORD, trustStore(stored).getTrustStoreFilePassword());
    assertEquals(SP_PRIVATE_KEY, stored.getSamlConfiguration().getSp().getSpPrivateKey());
    assertEquals(
        KEY_STORE_PASSWORD, stored.getSamlConfiguration().getSecurity().getKeyStorePassword());
  }

  private static CustomTrustManagerConfig trustStore(AuthenticationConfiguration authentication) {
    return authentication
        .getLdapConfiguration()
        .getTrustStoreConfig()
        .getCustomTrustManagerConfig();
  }

  private static SecurityConfiguration read() {
    return JsonUtils.readValue(
        SdkClients.adminClient().getHttpClient().executeForString(HttpMethod.GET, PATH, null),
        SecurityConfiguration.class);
  }

  private static void put(SecurityConfiguration config) {
    SdkClients.adminClient()
        .getHttpClient()
        .executeForString(HttpMethod.PUT, PATH, JsonUtils.pojoToJson(config));
  }

  private static SecurityConfiguration live() {
    return JsonUtils.deepCopy(
        SecurityConfigurationManager.getInstance().getCurrentSecurityConfig(),
        SecurityConfiguration.class);
  }
}
