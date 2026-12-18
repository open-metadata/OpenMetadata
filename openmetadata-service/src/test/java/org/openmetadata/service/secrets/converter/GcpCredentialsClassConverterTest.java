/*
 *  Copyright 2021 Collate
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

package org.openmetadata.service.secrets.converter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.security.credentials.GCPCredentials;
import org.openmetadata.schema.security.credentials.GCPCredentialsPath;
import org.openmetadata.schema.security.credentials.GCPExternalAccount;
import org.openmetadata.schema.security.credentials.GCPValues;
import org.openmetadata.schema.services.connections.database.datalake.GCSConfig;

/**
 * {@link GcpCredentialsClassConverter} re-types the {@code gcpConfig} {@code oneOf}. The {@code
 * type} discriminator must keep the branch the user chose: an ADC payload used to bind into {@link
 * GCPValues} (violating its {@code const: "service_account"} and injecting four Google endpoint
 * defaults). The {@code gcp_adc} branch has no generated POJO, so it is left as the untyped {@link
 * LinkedHashMap} the user submitted; {@code service_account}, {@code gcp_credential_path} and
 * {@code external_account} each have a generated POJO and are typed into it.
 */
class GcpCredentialsClassConverterTest {

  private static final String PRIVATE_KEY =
      "-----BEGIN PRIVATE KEY-----\nsecret\n-----END PRIVATE KEY-----";

  private final GcpCredentialsClassConverter converter = new GcpCredentialsClassConverter();

  /**
   * The {@code service_account} branch is the one the old converter handled; it must keep typing
   * into {@link GCPValues} so the password masker can mask {@code privateKey}.
   */
  @Test
  void convertServiceAccountTypesIntoGcpValues() {
    final Map<String, Object> gcpConfig =
        new LinkedHashMap<>(
            Map.of(
                "type", "service_account",
                "projectId", "my-project",
                "privateKey", PRIVATE_KEY,
                "clientEmail", "sa@my-project.iam.gserviceaccount.com"));

    final Object result = converter.convert(Map.of("gcpConfig", gcpConfig));

    final GCPCredentials credentials = assertInstanceOf(GCPCredentials.class, result);
    final GCPValues values = assertInstanceOf(GCPValues.class, credentials.getGcpConfig());
    assertEquals("service_account", values.getType());
    assertEquals("my-project", values.getProjectId());
    assertEquals(PRIVATE_KEY, values.getPrivateKey());
  }

  /**
   * The reported bug: an ADC payload binds into {@link GCPValues} and has four synthetic Google
   * endpoint defaults injected. After the fix it stays an untyped {@link LinkedHashMap} holding
   * exactly what the user submitted.
   */
  @Test
  void convertAdcLeavesUntypedMapWithoutInjectedDefaults() {
    final Map<String, Object> gcpConfig =
        new LinkedHashMap<>(Map.of("type", "gcp_adc", "projectId", "my-project"));

    final Object result = converter.convert(Map.of("gcpConfig", gcpConfig));

    final GCPCredentials credentials = assertInstanceOf(GCPCredentials.class, result);
    assertFalse(
        credentials.getGcpConfig() instanceof GCPValues, "ADC must not bind into GCPValues");
    final Map<?, ?> gcpConfigMap = assertInstanceOf(Map.class, credentials.getGcpConfig());
    // Exactly the user's payload -- no injected Google endpoint defaults.
    assertEquals(Map.of("type", "gcp_adc", "projectId", "my-project"), gcpConfigMap);
    assertFalse(gcpConfigMap.containsKey("authUri"));
    assertFalse(gcpConfigMap.containsKey("tokenUri"));
    assertFalse(gcpConfigMap.containsKey("authProviderX509CertUrl"));
    assertFalse(gcpConfigMap.containsKey("universeDomain"));
  }

  /**
   * The {@code gcp_credential_path} branch has its own generated POJO ({@link GCPCredentialsPath}),
   * so it is typed into it; the old converter tried {@link GCPValues} first, failed on the unknown
   * {@code path} field and left it untyped by accident.
   */
  @Test
  void convertCredentialsPathTypesIntoGcpCredentialsPath() {
    final Map<String, Object> gcpConfig =
        new LinkedHashMap<>(
            Map.of("type", "gcp_credential_path", "path", "/tmp/creds.json", "projectId", "p"));

    final Object result = converter.convert(Map.of("gcpConfig", gcpConfig));

    final GCPCredentials credentials = assertInstanceOf(GCPCredentials.class, result);
    final GCPCredentialsPath path =
        assertInstanceOf(GCPCredentialsPath.class, credentials.getGcpConfig());
    assertEquals("gcp_credential_path", path.getType());
    assertEquals("/tmp/creds.json", path.getPath());
    assertEquals("p", path.getProjectId());
  }

  /** The {@code external_account} branch has a generated POJO and must be typed into it. */
  @Test
  void convertExternalAccountTypesIntoGcpExternalAccount() {
    final Map<String, Object> gcpConfig =
        new LinkedHashMap<>(
            Map.of(
                "type", "external_account",
                "audience",
                    "//iam.googleapis.com/projects/123/locations/global/workloadIdentityPools/p/providers/g",
                "subjectTokenType", "urn:ietf:params:oauth:token-type:jwt",
                "tokenURL", "https://sts.googleapis.com/v1/token",
                "credentialSource", Map.of("file", "/tmp/token")));

    final Object result = converter.convert(Map.of("gcpConfig", gcpConfig));

    final GCPCredentials credentials = assertInstanceOf(GCPCredentials.class, result);
    final GCPExternalAccount external =
        assertInstanceOf(GCPExternalAccount.class, credentials.getGcpConfig());
    assertEquals("external_account", external.getType());
    assertEquals(
        "//iam.googleapis.com/projects/123/locations/global/workloadIdentityPools/p/providers/g",
        external.getAudience());
    assertEquals("urn:ietf:params:oauth:token-type:jwt", external.getSubjectTokenType());
    assertEquals("https://sts.googleapis.com/v1/token", external.getTokenURL());
  }

  /**
   * A payload that omits {@code type} defaults to {@code service_account} (the {@code
   * gcpValues.json} schema default), preserving the legacy binding for service-account configs.
   */
  @Test
  void convertMissingTypeDefaultsToServiceAccount() {
    final Map<String, Object> gcpConfig =
        new LinkedHashMap<>(Map.of("projectId", "my-project", "privateKey", PRIVATE_KEY));

    final Object result = converter.convert(Map.of("gcpConfig", gcpConfig));

    final GCPCredentials credentials = assertInstanceOf(GCPCredentials.class, result);
    final GCPValues values = assertInstanceOf(GCPValues.class, credentials.getGcpConfig());
    assertEquals("service_account", values.getType());
    assertEquals("my-project", values.getProjectId());
  }

  /**
   * An unrecognised {@code type} is neither {@code gcp_adc} nor {@code gcp_credential_path}, so it
   * falls back to {@link GCPValues} -- the {@code gcpValues.json} default. This keeps a {@code
   * service_account} payload's {@code privateKey} reachable by the password masker even when the
   * discriminator is absent or non-standard, and matches the legacy binding.
   */
  @Test
  void convertUnrecognisedTypeFallsBackToGcpValues() {
    final Map<String, Object> gcpConfig =
        new LinkedHashMap<>(
            Map.of("type", "not_a_real_branch", "projectId", "p", "privateKey", PRIVATE_KEY));

    final Object result = converter.convert(Map.of("gcpConfig", gcpConfig));

    final GCPCredentials credentials = assertInstanceOf(GCPCredentials.class, result);
    final GCPValues values = assertInstanceOf(GCPValues.class, credentials.getGcpConfig());
    assertEquals("not_a_real_branch", values.getType());
    assertEquals("p", values.getProjectId());
    assertEquals(PRIVATE_KEY, values.getPrivateKey());
  }

  /** A {@code null} {@code gcpConfig} is a no-op (no {@code NullPointerException}). */
  @Test
  void convertNullGcpConfigIsNoOp() {
    final Object result = converter.convert(Map.of());

    final GCPCredentials credentials = assertInstanceOf(GCPCredentials.class, result);
    assertNull(credentials.getGcpConfig());
  }

  /**
   * The datalake GCS storage path -- {@link GCPConfigClassConverter} typing {@code
   * GCSConfig.securityConfig} -- must also keep an ADC {@code gcpConfig} untyped instead of
   * rewriting it into {@link GCPValues}. This reproduces the wrapper from the bug report.
   */
  @Test
  void datalakeGcsConfigKeepsAdcUntyped() {
    final Map<String, Object> gcpConfig =
        new LinkedHashMap<>(Map.of("type", "gcp_adc", "projectId", "my-project"));
    final Map<String, Object> securityConfig = Map.of("gcpConfig", gcpConfig);

    final Object result =
        ClassConverterFactory.getConverter(GCSConfig.class)
            .convert(Map.of("securityConfig", securityConfig));

    final GCSConfig gcs = assertInstanceOf(GCSConfig.class, result);
    final GCPCredentials credentials =
        assertInstanceOf(GCPCredentials.class, gcs.getSecurityConfig());
    assertFalse(
        credentials.getGcpConfig() instanceof GCPValues, "ADC must not bind into GCPValues");
    final Map<?, ?> gcpConfigMap = assertInstanceOf(Map.class, credentials.getGcpConfig());
    assertEquals(Map.of("type", "gcp_adc", "projectId", "my-project"), gcpConfigMap);
    assertFalse(gcpConfigMap.containsKey("authUri"));
    assertFalse(gcpConfigMap.containsKey("tokenUri"));
    assertFalse(gcpConfigMap.containsKey("authProviderX509CertUrl"));
    assertFalse(gcpConfigMap.containsKey("universeDomain"));
  }

  /**
   * The datalake GCS storage path keeps the {@code service_account} branch typed into {@link
   * GCPValues}, guarding against a regression in the wrapper converter.
   */
  @Test
  void datalakeGcsConfigTypesServiceAccount() {
    final Map<String, Object> gcpConfig =
        new LinkedHashMap<>(
            Map.of(
                "type", "service_account", "projectId", "my-project", "privateKey", PRIVATE_KEY));
    final Map<String, Object> securityConfig = Map.of("gcpConfig", gcpConfig);

    final Object result =
        ClassConverterFactory.getConverter(GCSConfig.class)
            .convert(Map.of("securityConfig", securityConfig));

    final GCSConfig gcs = assertInstanceOf(GCSConfig.class, result);
    final GCPCredentials credentials =
        assertInstanceOf(GCPCredentials.class, gcs.getSecurityConfig());
    final GCPValues values = assertInstanceOf(GCPValues.class, credentials.getGcpConfig());
    assertEquals(PRIVATE_KEY, values.getPrivateKey());
  }
}
