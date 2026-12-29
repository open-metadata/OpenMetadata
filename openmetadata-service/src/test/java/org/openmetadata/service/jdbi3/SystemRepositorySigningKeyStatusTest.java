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

package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import org.bouncycastle.jcajce.spec.MLDSAParameterSpec;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.api.security.jwt.JWTTokenConfiguration;
import org.openmetadata.schema.system.StepValidation;
import org.openmetadata.schema.system.ValidationResponse;
import org.openmetadata.service.security.jwt.JWTTokenGenerator;
import org.openmetadata.service.security.jwt.MlDsaJwtAlgorithm.Variant;

class SystemRepositorySigningKeyStatusTest {
  private static final String SIGNING_KEY = "Signing Key";
  private static final String DEFAULT_KEY_MESSAGE_FRAGMENT = "default JWT signing key";
  private static final String ML_DSA_KEY_ALGORITHM = "ML-DSA";
  private static final String ISSUER = "open-metadata.org";
  private static final String RESTORED_KEY_ID = "restored-key";
  private static final String DEFAULT_KEY_ID = "default-key";
  private static final String OWN_ML_DSA_KEY_ID = "own-mldsa-65";
  private static final String PRIVATE_KEY_FILE = "private_key.der";
  private static final String PUBLIC_KEY_FILE = "public_key.der";

  @TempDir Path tempDir;

  @AfterEach
  void restoreTestKey() throws Exception {
    final Path priv =
        Path.of(
            Thread.currentThread().getContextClassLoader().getResource(PRIVATE_KEY_FILE).toURI());
    final Path pub =
        Path.of(
            Thread.currentThread().getContextClassLoader().getResource(PUBLIC_KEY_FILE).toURI());
    initWith(priv, pub, RESTORED_KEY_ID);
  }

  @Test
  void failsWhenUsingShippedDefaultKey() {
    final Path shippedPrivate = resolveConfFile(PRIVATE_KEY_FILE);
    final Path shippedPublic = resolveConfFile(PUBLIC_KEY_FILE);
    initWith(shippedPrivate, shippedPublic, DEFAULT_KEY_ID);

    final StepValidation entry = signingKeyEntry();

    assertFalse(entry.getPassed());
    assertTrue(entry.getMessage().contains(DEFAULT_KEY_MESSAGE_FRAGMENT));
    assertNotNull(entry.getDescription());
  }

  @Test
  void passesWithOwnMlDsa65Key() throws Exception {
    final KeyPairGenerator generator =
        KeyPairGenerator.getInstance(ML_DSA_KEY_ALGORITHM, new BouncyCastleProvider());
    generator.initialize(MLDSAParameterSpec.ml_dsa_65);
    final KeyPair pair = generator.generateKeyPair();
    final Path priv =
        Files.write(tempDir.resolve("mldsa.priv.der"), pair.getPrivate().getEncoded());
    final Path pub = Files.write(tempDir.resolve("mldsa.pub.der"), pair.getPublic().getEncoded());
    initWith(priv, pub, OWN_ML_DSA_KEY_ID);

    final StepValidation entry = signingKeyEntry();

    assertTrue(entry.getPassed());
    assertTrue(entry.getMessage().contains(Variant.ML_DSA_65.jwsName()));
  }

  private static void initWith(final Path priv, final Path pub, final String kid) {
    JWTTokenGenerator.getInstance()
        .init(
            new AuthenticationConfiguration(),
            new JWTTokenConfiguration()
                .withPrivateKeyFilePath(priv.toString())
                .withPublicKeyFilePath(pub.toString())
                .withJwtissuer(ISSUER)
                .withKeyId(kid));
  }

  private static Path resolveConfFile(final String name) {
    final Path parentConf = Path.of("../conf/" + name);
    return Files.exists(parentConf) ? parentConf : Path.of("conf/" + name);
  }

  private static StepValidation signingKeyEntry() {
    final ValidationResponse validation = new ValidationResponse();
    SystemRepository.addSigningKeyValidation(validation);
    return assertInstanceOf(
        StepValidation.class, validation.getAdditionalProperties().get(SIGNING_KEY));
  }
}
