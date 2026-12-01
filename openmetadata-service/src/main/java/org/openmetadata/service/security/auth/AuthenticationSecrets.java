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
package org.openmetadata.service.security.auth;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Function;
import org.openmetadata.catalog.type.SamlSecurityConfig;
import org.openmetadata.catalog.type.ServiceProviderConfig;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.auth.ldapTrustStoreConfig.CustomTrustManagerConfig;
import org.openmetadata.schema.auth.ldapTrustStoreConfig.TruststoreConfig;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;

/**
 * The secrets of the authentication configuration. An admin reads them masked and sends them back
 * masked; {@link TestLoginCandidates} decides when a masked one may stand for the stored value.
 */
public final class AuthenticationSecrets {
  private record Secret(
      String pointer,
      Function<AuthenticationConfiguration, String> reader,
      BiConsumer<AuthenticationConfiguration, String> writer) {}

  private static final List<Secret> SECRETS =
      List.of(
          new Secret(
              "/oidcConfiguration/secret",
              auth ->
                  auth.getOidcConfiguration() == null
                      ? null
                      : auth.getOidcConfiguration().getSecret(),
              (auth, value) -> auth.getOidcConfiguration().setSecret(value)),
          new Secret(
              "/ldapConfiguration/dnAdminPassword",
              auth ->
                  auth.getLdapConfiguration() == null
                      ? null
                      : auth.getLdapConfiguration().getDnAdminPassword(),
              (auth, value) -> auth.getLdapConfiguration().setDnAdminPassword(value)),
          new Secret(
              "/ldapConfiguration/trustStoreConfig/customTrustManagerConfig/trustStoreFilePassword",
              auth ->
                  customTrustStore(auth) == null
                      ? null
                      : customTrustStore(auth).getTrustStoreFilePassword(),
              (auth, value) -> customTrustStore(auth).setTrustStoreFilePassword(value)),
          new Secret(
              "/samlConfiguration/sp/spPrivateKey",
              auth ->
                  serviceProvider(auth) == null ? null : serviceProvider(auth).getSpPrivateKey(),
              (auth, value) -> serviceProvider(auth).setSpPrivateKey(value)),
          new Secret(
              "/samlConfiguration/security/keyStorePassword",
              auth -> samlSecurity(auth) == null ? null : samlSecurity(auth).getKeyStorePassword(),
              (auth, value) -> samlSecurity(auth).setKeyStorePassword(value)));

  private AuthenticationSecrets() {}

  /** Replaces every secret that is set with the mask. */
  public static void maskInPlace(AuthenticationConfiguration authentication) {
    for (Secret secret : SECRETS) {
      if (!nullOrEmpty(secret.reader().apply(authentication))) {
        secret.writer().accept(authentication, PasswordEntityMasker.PASSWORD_MASK);
      }
    }
  }

  /** The pointers, under the authentication configuration, of the secrets holding the mask. */
  public static List<String> maskedSecrets(AuthenticationConfiguration authentication) {
    return SECRETS.stream()
        .filter(
            secret ->
                PasswordEntityMasker.PASSWORD_MASK.equals(secret.reader().apply(authentication)))
        .map(Secret::pointer)
        .toList();
  }

  private static CustomTrustManagerConfig customTrustStore(AuthenticationConfiguration auth) {
    TruststoreConfig trustStore =
        auth.getLdapConfiguration() == null
            ? null
            : auth.getLdapConfiguration().getTrustStoreConfig();
    return trustStore == null ? null : trustStore.getCustomTrustManagerConfig();
  }

  private static ServiceProviderConfig serviceProvider(AuthenticationConfiguration auth) {
    return auth.getSamlConfiguration() == null ? null : auth.getSamlConfiguration().getSp();
  }

  private static SamlSecurityConfig samlSecurity(AuthenticationConfiguration auth) {
    return auth.getSamlConfiguration() == null ? null : auth.getSamlConfiguration().getSecurity();
  }
}
