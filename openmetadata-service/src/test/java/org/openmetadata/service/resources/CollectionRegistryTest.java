/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.resources;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.lang.reflect.Constructor;
import java.util.List;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.openmetadata.schema.configuration.StartupChecksums;
import org.openmetadata.schema.settings.Settings;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.config.StartupConfiguration;
import org.openmetadata.service.jdbi3.SystemRepository;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.resources.CollectionRegistry.CollectionDetails;
import org.openmetadata.service.resources.policies.PolicyResource;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.auth.AuthenticatorHandler;
import org.openmetadata.service.seeding.SeedDataGate;

class CollectionRegistryTest {
  private static final List<String> HIGH_ORDER_ONTOLOGY_COLLECTIONS =
      List.of("/v1/ontology/bulk", "/v1/ontology/reasoning");

  @Test
  void resolvesKnownConstructorSignaturesInExistingPrecedenceOrder() throws Exception {
    assertSignature(AllSignaturesResource.class, OpenMetadataApplicationConfig.class, Limits.class);
    assertSignature(AuthorizerSignaturesResource.class, Authorizer.class, Limits.class);
    assertSignature(AuthorizerOnlyResource.class, Authorizer.class);
    assertSignature(
        AuthorizerAndFallbackSignaturesResource.class,
        Authorizer.class,
        Limits.class,
        AuthenticatorHandler.class);
    assertSignature(JdbiAndFallbackSignaturesResource.class, Jdbi.class, Authorizer.class);
    assertSignature(LimitsAndNoArgsResource.class, Limits.class);
    assertSignature(NoArgsResource.class);
  }

  @Test
  void startupDoesNotRewriteSeededPolicies() throws Exception {
    // The registry calls upgrade() on every resource at each start; an override that edits seeded
    // policies would undo an admin's changes on every restart
    // (ADR:2026-11-03-seeded-policies-are-not-reset-on-startup).
    assertEquals(
        EntityResource.class, PolicyResource.class.getMethod("upgrade").getDeclaringClass());
  }

  @Test
  void rejectsUnknownAndNonPublicNoArgsConstructors() {
    assertThrows(
        NoSuchMethodException.class,
        () -> CollectionRegistry.resolveConstructor(UnknownSignatureResource.class));
    assertThrows(
        NoSuchMethodException.class,
        () -> CollectionRegistry.resolveConstructor(NonPublicNoArgsResource.class));
  }

  @Test
  void onlyAResourceThatFailsToStartKeepsSeedDataReloading() {
    assertNotNull(seedFingerprintStoredAfterRegistering(UnknownSignatureResource.class));
    assertNull(seedFingerprintStoredAfterRegistering(FailingResource.class));
  }

  private static String seedFingerprintStoredAfterRegistering(Class<?> resourceClass) {
    SystemRepository repository = mock(SystemRepository.class);
    SeedDataGate gate = SeedDataGate.getInstance();
    try {
      gate.configure(new StartupConfiguration(), repository);
      gate.recordSearchTemplateFingerprint("templates");
      CollectionRegistry.registerResource(
          new CollectionDetails(null, resourceClass.getName(), 0, false),
          null,
          null,
          null,
          null,
          null,
          null);
      gate.stampIfClean();
    } finally {
      gate.reset();
    }
    ArgumentCaptor<Settings> stored = ArgumentCaptor.forClass(Settings.class);
    verify(repository).updateSetting(stored.capture());
    return ((StartupChecksums) stored.getValue().getConfigValue()).getSeedDataFingerprint();
  }

  @Test
  void registersCollectionsAboveTheLegacyOrderCeiling() {
    final CollectionRegistry registry = CollectionRegistry.getInstance();

    HIGH_ORDER_ONTOLOGY_COLLECTIONS.forEach(
        path -> assertTrue(registry.hasCollection(path), () -> "Missing collection " + path));
  }

  @Test
  void doesNotRegisterRetiredGlossaryModelingCollections() {
    final CollectionRegistry registry = CollectionRegistry.getInstance();

    for (String path :
        List.of("/v1/ontology/subsets", "/v1/ontology/structure", "/v1/ontology/modeling")) {
      assertFalse(registry.hasCollection(path), () -> "Retired collection " + path);
    }
  }

  private static void assertSignature(Class<?> resourceClass, Class<?>... parameterTypes)
      throws Exception {
    Constructor<?> constructor = CollectionRegistry.resolveConstructor(resourceClass);
    assertArrayEquals(parameterTypes, constructor.getParameterTypes());
  }

  private static class AllSignaturesResource {
    public AllSignaturesResource() {}

    AllSignaturesResource(OpenMetadataApplicationConfig config, Limits limits) {}

    AllSignaturesResource(Authorizer authorizer, Limits limits) {}

    AllSignaturesResource(Authorizer authorizer) {}

    AllSignaturesResource(
        Authorizer authorizer, Limits limits, AuthenticatorHandler authenticatorHandler) {}

    AllSignaturesResource(Jdbi jdbi, Authorizer authorizer) {}

    AllSignaturesResource(Limits limits) {}
  }

  private static class AuthorizerSignaturesResource {
    public AuthorizerSignaturesResource() {}

    AuthorizerSignaturesResource(Authorizer authorizer, Limits limits) {}

    AuthorizerSignaturesResource(Authorizer authorizer) {}
  }

  private static class AuthorizerAndFallbackSignaturesResource {
    public AuthorizerAndFallbackSignaturesResource() {}

    AuthorizerAndFallbackSignaturesResource(
        Authorizer authorizer, Limits limits, AuthenticatorHandler authenticatorHandler) {}

    AuthorizerAndFallbackSignaturesResource(Jdbi jdbi, Authorizer authorizer) {}

    AuthorizerAndFallbackSignaturesResource(Limits limits) {}
  }

  private static class AuthorizerOnlyResource {
    public AuthorizerOnlyResource() {}

    AuthorizerOnlyResource(Authorizer authorizer) {}

    AuthorizerOnlyResource(
        Authorizer authorizer, Limits limits, AuthenticatorHandler authenticatorHandler) {}
  }

  private static class JdbiAndFallbackSignaturesResource {
    public JdbiAndFallbackSignaturesResource() {}

    JdbiAndFallbackSignaturesResource(Jdbi jdbi, Authorizer authorizer) {}

    JdbiAndFallbackSignaturesResource(Limits limits) {}
  }

  private static class LimitsAndNoArgsResource {
    public LimitsAndNoArgsResource() {}

    LimitsAndNoArgsResource(Limits limits) {}
  }

  private static class NoArgsResource {
    public NoArgsResource() {}
  }

  private static class UnknownSignatureResource {
    UnknownSignatureResource(String value) {}
  }

  private static class FailingResource {
    public FailingResource() {
      throw new IllegalStateException("cannot start");
    }
  }

  private static class NonPublicNoArgsResource {
    private NonPublicNoArgsResource() {}
  }
}
