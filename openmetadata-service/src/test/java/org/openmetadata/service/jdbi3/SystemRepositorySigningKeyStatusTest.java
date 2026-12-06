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

class SystemRepositorySigningKeyStatusTest {
  private static final String SIGNING_KEY = "Signing Key";
  @TempDir Path tempDir;

  @AfterEach
  void restoreTestKey() throws Exception {
    Path priv =
        Path.of(
            Thread.currentThread().getContextClassLoader().getResource("private_key.der").toURI());
    Path pub =
        Path.of(
            Thread.currentThread().getContextClassLoader().getResource("public_key.der").toURI());
    initWith(priv, pub, "restored-key");
  }

  @Test
  void failsWhenUsingShippedDefaultKey() {
    Path shippedPrivate = resolveConfFile("private_key.der");
    Path shippedPublic = resolveConfFile("public_key.der");
    initWith(shippedPrivate, shippedPublic, "default-key");

    StepValidation entry = signingKeyEntry();

    assertFalse(entry.getPassed());
    assertTrue(entry.getMessage().contains("default JWT signing key"));
    assertNotNull(entry.getDescription());
  }

  @Test
  void passesWithOwnMlDsa65Key() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("ML-DSA", new BouncyCastleProvider());
    generator.initialize(MLDSAParameterSpec.ml_dsa_65);
    KeyPair pair = generator.generateKeyPair();
    Path priv = Files.write(tempDir.resolve("mldsa.priv.der"), pair.getPrivate().getEncoded());
    Path pub = Files.write(tempDir.resolve("mldsa.pub.der"), pair.getPublic().getEncoded());
    initWith(priv, pub, "own-mldsa-65");

    StepValidation entry = signingKeyEntry();

    assertTrue(entry.getPassed());
    assertTrue(entry.getMessage().contains("ML-DSA-65"));
  }

  private static void initWith(Path priv, Path pub, String kid) {
    JWTTokenGenerator.getInstance()
        .init(
            new AuthenticationConfiguration(),
            new JWTTokenConfiguration()
                .withPrivateKeyFilePath(priv.toString())
                .withPublicKeyFilePath(pub.toString())
                .withJwtissuer("open-metadata.org")
                .withKeyId(kid));
  }

  private static Path resolveConfFile(String name) {
    Path parentConf = Path.of("../conf/" + name);
    return Files.exists(parentConf) ? parentConf : Path.of("conf/" + name);
  }

  private static StepValidation signingKeyEntry() {
    ValidationResponse validation = new ValidationResponse();
    SystemRepository.addSigningKeyValidation(validation);
    return assertInstanceOf(
        StepValidation.class, validation.getAdditionalProperties().get(SIGNING_KEY));
  }
}
