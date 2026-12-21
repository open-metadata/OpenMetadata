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
package org.openmetadata.service.util;

import static com.unboundid.util.ssl.cert.X509Certificate.generateSelfSignedCertificate;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.unboundid.ldap.sdk.DN;
import com.unboundid.ldap.sdk.LDAPConnectionOptions;
import com.unboundid.util.ssl.AggregateTrustManager;
import com.unboundid.util.ssl.HostNameSSLSocketVerifier;
import com.unboundid.util.ssl.HostNameTrustManager;
import com.unboundid.util.ssl.JVMDefaultTrustManager;
import com.unboundid.util.ssl.SSLSocketVerifier;
import com.unboundid.util.ssl.TrustAllSSLSocketVerifier;
import com.unboundid.util.ssl.cert.PublicKeyAlgorithmIdentifier;
import com.unboundid.util.ssl.cert.SignatureAlgorithmIdentifier;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.X509TrustManager;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.auth.LdapConfiguration;
import org.openmetadata.schema.auth.ldapTrustStoreConfig.HostNameConfig;
import org.openmetadata.schema.auth.ldapTrustStoreConfig.JVMDefaultConfig;
import org.openmetadata.schema.auth.ldapTrustStoreConfig.TrustAllConfig;
import org.openmetadata.schema.auth.ldapTrustStoreConfig.TruststoreConfig;

class LdapUtilTest {

  private static final String LDAP_HOST = "ldap.example.com";

  @Test
  void sslWithoutATrustStoreTypeIsRefusedWithTheReason() {
    LdapConfiguration ldaps = new LdapConfiguration().withSslEnabled(true);

    IllegalArgumentException refused =
        assertThrows(
            IllegalArgumentException.class,
            () -> new LdapUtil().getLdapSSLConnection(ldaps, new LDAPConnectionOptions()));

    assertTrue(
        refused.getMessage().toLowerCase(Locale.ROOT).contains("trust store"),
        refused.getMessage());
  }

  @Test
  void aTrustStoreTypeWithoutItsSettingsIsRefusedWithTheReason() {
    LdapConfiguration ldaps =
        new LdapConfiguration()
            .withSslEnabled(true)
            .withTruststoreConfigType(LdapConfiguration.TruststoreConfigType.TRUST_ALL)
            .withTrustStoreConfig(new TruststoreConfig());

    IllegalArgumentException refused =
        assertThrows(
            IllegalArgumentException.class,
            () -> new LdapUtil().getLdapSSLConnection(ldaps, new LDAPConnectionOptions()));

    assertTrue(refused.getMessage().contains("trust store settings"), refused.getMessage());
  }

  @Test
  void aCompleteTrustStoreBuildsATrustManager() {
    LdapConfiguration ldaps =
        new LdapConfiguration()
            .withSslEnabled(true)
            .withTruststoreConfigType(LdapConfiguration.TruststoreConfigType.TRUST_ALL)
            .withTrustStoreConfig(
                new TruststoreConfig()
                    .withTrustAllConfig(new TrustAllConfig().withExamineValidityDates(true)));

    assertNotNull(new LdapUtil().getLdapSSLConnection(ldaps, new LDAPConnectionOptions()));
  }

  @Test
  void theHostNameTrustStoreRequiresATrustedIssuerAndAListedName() throws Exception {
    LdapConfiguration ldaps =
        new LdapConfiguration()
            .withSslEnabled(true)
            .withTruststoreConfigType(LdapConfiguration.TruststoreConfigType.HOST_NAME)
            .withTrustStoreConfig(
                new TruststoreConfig()
                    .withHostNameConfig(
                        new HostNameConfig().withAcceptableHostNames(List.of(LDAP_HOST))));
    X509TrustManager trustManager =
        new LdapUtil().getLdapSSLConnection(ldaps, new LDAPConnectionOptions());
    X509Certificate[] listedName = {selfSignedCertificateFor(LDAP_HOST)};
    X509Certificate[] unlistedName = {selfSignedCertificateFor("other.example.com")};

    assertThrows(
        CertificateException.class, () -> trustManager.checkServerTrusted(listedName, "RSA"));

    // No test certificate chains to a JVM-trusted CA, so the name check is asserted on its own.
    AggregateTrustManager bothChecks = assertInstanceOf(AggregateTrustManager.class, trustManager);
    assertTrue(bothChecks.requireAllAccepted());
    List<X509TrustManager> checks = bothChecks.getAssociatedTrustManagers();
    assertEquals(2, checks.size());
    assertInstanceOf(JVMDefaultTrustManager.class, checks.get(0));
    HostNameTrustManager nameCheck = assertInstanceOf(HostNameTrustManager.class, checks.get(1));
    assertDoesNotThrow(() -> nameCheck.checkServerTrusted(listedName, "RSA"));
    assertThrows(
        CertificateException.class, () -> nameCheck.checkServerTrusted(unlistedName, "RSA"));
  }

  private static X509Certificate selfSignedCertificateFor(String hostName) throws Exception {
    long now = System.currentTimeMillis();
    return (X509Certificate)
        generateSelfSignedCertificate(
                SignatureAlgorithmIdentifier.SHA_256_WITH_RSA,
                PublicKeyAlgorithmIdentifier.RSA,
                2048,
                new DN("CN=" + hostName),
                now - TimeUnit.HOURS.toMillis(1),
                now + TimeUnit.DAYS.toMillis(1))
            .getFirst()
            .toCertificate();
  }

  @Test
  void theHostNameIsVerifiedOnlyWhenTheSettingTurnsItOn() {
    assertInstanceOf(
        HostNameSSLSocketVerifier.class,
        socketVerifierFor(new JVMDefaultConfig().withVerifyHostname(true)));
    assertInstanceOf(TrustAllSSLSocketVerifier.class, socketVerifierFor(new JVMDefaultConfig()));
    assertInstanceOf(
        TrustAllSSLSocketVerifier.class,
        socketVerifierFor(new JVMDefaultConfig().withVerifyHostname(null)));
    assertInstanceOf(
        TrustAllSSLSocketVerifier.class,
        socketVerifierFor(new JVMDefaultConfig().withVerifyHostname(false)));
  }

  private static SSLSocketVerifier socketVerifierFor(JVMDefaultConfig jvmDefaultConfig) {
    LdapConfiguration ldaps =
        new LdapConfiguration()
            .withSslEnabled(true)
            .withTruststoreConfigType(LdapConfiguration.TruststoreConfigType.JVM_DEFAULT)
            .withTrustStoreConfig(new TruststoreConfig().withJvmDefaultConfig(jvmDefaultConfig));
    LDAPConnectionOptions connectionOptions = new LDAPConnectionOptions();
    new LdapUtil().getLdapSSLConnection(ldaps, connectionOptions);
    return connectionOptions.getSSLSocketVerifier();
  }
}
