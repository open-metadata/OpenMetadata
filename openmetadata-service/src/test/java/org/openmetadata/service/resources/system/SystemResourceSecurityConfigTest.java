/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.service.resources.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.BadRequestException;
import org.junit.jupiter.api.Test;
import org.openmetadata.catalog.security.client.SamlSSOClientConfig;
import org.openmetadata.catalog.type.IdentityProviderConfig;
import org.openmetadata.catalog.type.SamlSecurityConfig;
import org.openmetadata.catalog.type.ServiceProviderConfig;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.auth.LdapConfiguration;
import org.openmetadata.schema.auth.ldapTrustStoreConfig.CustomTrustManagerConfig;
import org.openmetadata.schema.auth.ldapTrustStoreConfig.TruststoreConfig;
import org.openmetadata.schema.configuration.SecurityConfiguration;
import org.openmetadata.schema.security.client.OidcClientConfig;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;

class SystemResourceSecurityConfigTest {
  private static final String MASK = PasswordEntityMasker.PASSWORD_MASK;
  private static final String OIDC_SECRET = "oidc-secret";
  private static final String LDAP_PASSWORD = "ldap-password";
  private static final String TRUST_STORE_PASSWORD = "trust-store-password";
  private static final String SP_PRIVATE_KEY = "sp-private-key";
  private static final String KEY_STORE_PASSWORD = "key-store-password";

  @Test
  void preservesMaskedOidcAndLdapSecrets() {
    SecurityConfiguration original = securityConfiguration(OIDC_SECRET, LDAP_PASSWORD);
    SecurityConfiguration updated = securityConfiguration(MASK, MASK);

    SystemResource.preserveMaskedSecuritySecrets(updated, original);

    assertEquals(OIDC_SECRET, oidcSecret(updated));
    assertEquals(LDAP_PASSWORD, ldapPassword(updated));
  }

  @Test
  void keepsReplacementOidcAndLdapSecrets() {
    SecurityConfiguration original = securityConfiguration(OIDC_SECRET, LDAP_PASSWORD);
    SecurityConfiguration updated = securityConfiguration("new-oidc-secret", "new-ldap-password");

    SystemResource.preserveMaskedSecuritySecrets(updated, original);

    assertEquals("new-oidc-secret", oidcSecret(updated));
    assertEquals("new-ldap-password", ldapPassword(updated));
  }

  @Test
  void aMaskedBindPasswordIsNotRestoredForAnotherDirectory() {
    SecurityConfiguration original = securityConfiguration(OIDC_SECRET, LDAP_PASSWORD);
    original.getAuthenticationConfiguration().getLdapConfiguration().setHost("ldap.corp.example");
    SecurityConfiguration updated = securityConfiguration(OIDC_SECRET, MASK);
    updated
        .getAuthenticationConfiguration()
        .getLdapConfiguration()
        .setHost("ldap.elsewhere.example");

    BadRequestException refused =
        assertThrows(
            BadRequestException.class,
            () -> SystemResource.preserveMaskedSecuritySecrets(updated, original));

    assertTrue(refused.getMessage().contains("dnAdminPassword"), refused.getMessage());
  }

  @Test
  void aMaskedClientSecretIsNotRestoredForAnotherProvider() {
    SecurityConfiguration original = securityConfiguration(OIDC_SECRET, LDAP_PASSWORD);
    original
        .getAuthenticationConfiguration()
        .getOidcConfiguration()
        .setDiscoveryUri("https://idp.corp.example/.well-known/openid-configuration");
    SecurityConfiguration updated = securityConfiguration(MASK, LDAP_PASSWORD);
    updated
        .getAuthenticationConfiguration()
        .getOidcConfiguration()
        .setDiscoveryUri("https://idp.elsewhere.example/.well-known/openid-configuration");

    BadRequestException refused =
        assertThrows(
            BadRequestException.class,
            () -> SystemResource.preserveMaskedSecuritySecrets(updated, original));

    assertTrue(refused.getMessage().contains("/oidcConfiguration/secret"), refused.getMessage());
  }

  @Test
  void readingTheConfigurationMasksEverySecret() {
    SecurityConfiguration stored = withSamlAndTrustStore(OIDC_SECRET, LDAP_PASSWORD);

    SecurityConfiguration read = SystemResource.maskedCopy(stored);

    assertEquals(MASK, oidcSecret(read));
    assertEquals(MASK, ldapPassword(read));
    assertEquals(MASK, trustStorePassword(read));
    assertEquals(MASK, saml(read).getSp().getSpPrivateKey());
    assertEquals(MASK, saml(read).getSecurity().getKeyStorePassword());
    assertEquals(SP_PRIVATE_KEY, saml(stored).getSp().getSpPrivateKey(), "the stored copy");
  }

  @Test
  void theSecretsReadMaskedAreKeptWhileTheirSettingsAreUnchanged() {
    SecurityConfiguration stored = withSamlAndTrustStore(OIDC_SECRET, LDAP_PASSWORD);
    SecurityConfiguration sentBack = SystemResource.maskedCopy(stored);

    SystemResource.preserveMaskedSecuritySecrets(sentBack, stored);

    assertEquals(TRUST_STORE_PASSWORD, trustStorePassword(sentBack));
    assertEquals(SP_PRIVATE_KEY, saml(sentBack).getSp().getSpPrivateKey());
    assertEquals(KEY_STORE_PASSWORD, saml(sentBack).getSecurity().getKeyStorePassword());
  }

  @Test
  void maskedSamlSecretsAreNotRestoredForAnotherIdentityProvider() {
    SecurityConfiguration stored = withSamlAndTrustStore(OIDC_SECRET, LDAP_PASSWORD);
    SecurityConfiguration sentBack = SystemResource.maskedCopy(stored);
    saml(sentBack).getIdp().setSsoLoginUrl("https://idp.elsewhere.example/sso");
    sentBack.getAuthenticationConfiguration().getOidcConfiguration().setSecret(OIDC_SECRET);
    sentBack.getAuthenticationConfiguration().getLdapConfiguration().setDnAdminPassword("typed");
    customTrustStore(sentBack).setTrustStoreFilePassword("typed");

    BadRequestException refused =
        assertThrows(
            BadRequestException.class,
            () -> SystemResource.preserveMaskedSecuritySecrets(sentBack, stored));

    assertEquals(
        "Enter /samlConfiguration/sp/spPrivateKey, /samlConfiguration/security/keyStorePassword"
            + " again: the setting it is used with changed.",
        refused.getMessage());
  }

  @Test
  void aMaskedTrustStorePasswordIsNotRestoredForAnotherTrustStore() {
    SecurityConfiguration stored = withSamlAndTrustStore(OIDC_SECRET, LDAP_PASSWORD);
    SecurityConfiguration sentBack = SystemResource.maskedCopy(stored);
    customTrustStore(sentBack).setTrustStoreFilePath("/etc/elsewhere/truststore.jks");

    BadRequestException refused =
        assertThrows(
            BadRequestException.class,
            () -> SystemResource.preserveMaskedSecuritySecrets(sentBack, stored));

    assertTrue(refused.getMessage().contains("trustStoreFilePassword"), refused.getMessage());
  }

  private SecurityConfiguration securityConfiguration(String oidcSecret, String ldapPassword) {
    AuthenticationConfiguration authentication =
        new AuthenticationConfiguration()
            .withOidcConfiguration(new OidcClientConfig().withSecret(oidcSecret))
            .withLdapConfiguration(new LdapConfiguration().withDnAdminPassword(ldapPassword));
    return new SecurityConfiguration().withAuthenticationConfiguration(authentication);
  }

  private SecurityConfiguration withSamlAndTrustStore(String oidcSecret, String ldapPassword) {
    SecurityConfiguration configuration = securityConfiguration(oidcSecret, ldapPassword);
    AuthenticationConfiguration authentication = configuration.getAuthenticationConfiguration();
    authentication
        .getLdapConfiguration()
        .withTrustStoreConfig(
            new TruststoreConfig()
                .withCustomTrustManagerConfig(
                    new CustomTrustManagerConfig()
                        .withTrustStoreFilePath("/etc/openmetadata/truststore.jks")
                        .withTrustStoreFileFormat("JKS")
                        .withTrustStoreFilePassword(TRUST_STORE_PASSWORD)));
    authentication.withSamlConfiguration(
        new SamlSSOClientConfig()
            .withIdp(
                new IdentityProviderConfig()
                    .withEntityId("https://idp.corp.example")
                    .withSsoLoginUrl("https://idp.corp.example/sso"))
            .withSp(
                new ServiceProviderConfig()
                    .withEntityId("openmetadata")
                    .withSpPrivateKey(SP_PRIVATE_KEY))
            .withSecurity(
                new SamlSecurityConfig()
                    .withKeyStoreFilePath("/etc/openmetadata/keystore.jks")
                    .withKeyStoreAlias("openmetadata")
                    .withKeyStorePassword(KEY_STORE_PASSWORD)));
    return configuration;
  }

  private String oidcSecret(SecurityConfiguration configuration) {
    return configuration.getAuthenticationConfiguration().getOidcConfiguration().getSecret();
  }

  private String ldapPassword(SecurityConfiguration configuration) {
    return configuration
        .getAuthenticationConfiguration()
        .getLdapConfiguration()
        .getDnAdminPassword();
  }

  private CustomTrustManagerConfig customTrustStore(SecurityConfiguration configuration) {
    return configuration
        .getAuthenticationConfiguration()
        .getLdapConfiguration()
        .getTrustStoreConfig()
        .getCustomTrustManagerConfig();
  }

  private String trustStorePassword(SecurityConfiguration configuration) {
    return customTrustStore(configuration).getTrustStoreFilePassword();
  }

  private SamlSSOClientConfig saml(SecurityConfiguration configuration) {
    return configuration.getAuthenticationConfiguration().getSamlConfiguration();
  }
}
