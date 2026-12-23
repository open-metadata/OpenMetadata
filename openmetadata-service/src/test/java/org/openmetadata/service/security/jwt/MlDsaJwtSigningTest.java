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

package org.openmetadata.service.security.jwt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.SignatureVerificationException;
import com.auth0.jwt.interfaces.Claim;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bouncycastle.jcajce.spec.MLDSAParameterSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.api.security.AuthorizerConfiguration;
import org.openmetadata.schema.api.security.jwt.JWTTokenConfiguration;
import org.openmetadata.schema.auth.ServiceTokenType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.security.AuthenticationException;
import org.openmetadata.service.security.JwtFilter;
import org.openmetadata.service.security.jwt.MlDsaJwtAlgorithm.Variant;

class MlDsaJwtSigningTest {
  @TempDir Path tempDir;

  @AfterEach
  void restoreDefaultSingleton() throws Exception {
    Path privateKey =
        Path.of(
            Thread.currentThread().getContextClassLoader().getResource("private_key.der").toURI());
    Path publicKey =
        Path.of(
            Thread.currentThread().getContextClassLoader().getResource("public_key.der").toURI());
    JWTTokenGenerator.getInstance()
        .init(
            new AuthenticationConfiguration()
                .withTokenValidationAlgorithm(
                    AuthenticationConfiguration.TokenValidationAlgorithm.RS_256),
            new JWTTokenConfiguration()
                .withRsaprivateKeyFilePath(privateKey.toString())
                .withRsapublicKeyFilePath(publicKey.toString())
                .withJwtissuer("open-metadata.org")
                .withKeyId("restored-test-key"));
  }

  @ParameterizedTest
  @EnumSource(Variant.class)
  void mlDsaTokensSignPublishRfc9964JwksAndVerifyThroughJwtFilter(final Variant variant)
      throws Exception {
    final String expectedKid = "mldsa-" + variant.jwsName();
    final AuthenticationConfiguration authConfig = initMlDsaGenerator(variant, expectedKid);
    final JWTTokenGenerator generator = JWTTokenGenerator.getInstance();

    assertEquals(variant.jwsName(), generator.getSigningAlgorithm());
    assertNull(generator.getPublicKey());
    assertNotNull(generator.getSigningPublicKey());
    assertAkpJwks(generator.getJWKSResponse(), variant, expectedKid);
    assertMlDsaTokenVerifies(generator, authConfig, variant, expectedKid);
  }

  private AuthenticationConfiguration initMlDsaGenerator(final Variant variant, final String kid)
      throws Exception {
    final KeyPair pair = generateMlDsaKeyPair(variant);
    final Path privatePath =
        Files.write(
            tempDir.resolve(variant.jwsName() + ".priv.der"), pair.getPrivate().getEncoded());
    final Path publicPath =
        Files.write(tempDir.resolve(variant.jwsName() + ".pub.der"), pair.getPublic().getEncoded());
    final JWTTokenConfiguration config =
        new JWTTokenConfiguration()
            .withPrivateKeyFilePath(privatePath.toString())
            .withPublicKeyFilePath(publicPath.toString())
            .withJwtissuer("open-metadata.org")
            .withKeyId(kid);
    final AuthenticationConfiguration authConfig =
        new AuthenticationConfiguration()
            .withPublicKeyUrls(List.of())
            .withTokenValidationAlgorithm(
                AuthenticationConfiguration.TokenValidationAlgorithm.RS_256)
            .withJwtPrincipalClaims(List.of("email", "preferred_username", "sub"));
    JWTTokenGenerator.getInstance().init(authConfig, config);
    return authConfig;
  }

  private static void assertAkpJwks(
      final JWKSResponse jwks, final Variant variant, final String expectedKid) {
    assertEquals(1, jwks.getJwsKeys().size());
    final JsonNode jwkJson = JsonUtils.readTree(JsonUtils.pojoToJson(jwks)).path("keys").get(0);
    assertEquals(JwtSigningKey.AKP_KEY_TYPE, jwkJson.path("kty").asText());
    assertEquals(variant.jwsName(), jwkJson.path("alg").asText());
    assertEquals(expectedKid, jwkJson.path("kid").asText());
    assertFalse(jwkJson.path(JwtSigningKey.AKP_PUBLIC_KEY_PARAM).asText().isEmpty());
    assertTrue(jwkJson.path("n").isMissingNode());
    assertTrue(jwkJson.path("e").isMissingNode());
  }

  private static void assertMlDsaTokenVerifies(
      final JWTTokenGenerator generator,
      final AuthenticationConfiguration authConfig,
      final Variant variant,
      final String expectedKid) {
    final String token =
        generator
            .generateJWTToken(
                "alice",
                Set.of("DataSteward"),
                false,
                "alice@example.com",
                3600,
                false,
                ServiceTokenType.OM_USER)
            .getJWTToken();
    final DecodedJWT decoded = JWT.decode(token);
    assertEquals(variant.jwsName(), decoded.getAlgorithm());
    assertEquals(expectedKid, decoded.getKeyId());

    final JwtFilter filter = new JwtFilter(authConfig, new AuthorizerConfiguration());
    final Map<String, Claim> verified = filter.verifySignatureOnly(token);
    assertEquals("alice", verified.get("sub").asString());
  }

  @ParameterizedTest
  @ValueSource(ints = {2048, 3072})
  void rsaKeysContinueToSignPublishRsaJwksAndVerifyThroughJwtFilter(final int bits)
      throws Exception {
    final String expectedKid = "rsa-" + bits;
    final AuthenticationConfiguration authConfig = initRsaGenerator(bits, expectedKid);
    final JWTTokenGenerator generator = JWTTokenGenerator.getInstance();

    assertEquals(JWTTokenGenerator.SIGNING_ALGORITHM.value(), generator.getSigningAlgorithm());
    assertNotNull(generator.getPublicKey());
    assertEquals(bits, generator.getPublicKey().getModulus().bitLength());
    assertRsaJwks(generator.getJWKSResponse(), expectedKid);
    assertRsaTokenVerifies(generator, authConfig, expectedKid);
  }

  private AuthenticationConfiguration initRsaGenerator(final int bits, final String kid)
      throws Exception {
    final KeyPair pair = generateRsaKeyPair(bits);
    final Path privatePath =
        Files.write(tempDir.resolve(kid + ".priv.der"), pair.getPrivate().getEncoded());
    final Path publicPath =
        Files.write(tempDir.resolve(kid + ".pub.der"), pair.getPublic().getEncoded());
    final JWTTokenConfiguration config =
        new JWTTokenConfiguration()
            .withRsaprivateKeyFilePath(privatePath.toString())
            .withRsapublicKeyFilePath(publicPath.toString())
            .withJwtissuer("open-metadata.org")
            .withKeyId(kid);
    final AuthenticationConfiguration authConfig =
        new AuthenticationConfiguration()
            .withPublicKeyUrls(List.of())
            .withTokenValidationAlgorithm(
                AuthenticationConfiguration.TokenValidationAlgorithm.RS_256)
            .withJwtPrincipalClaims(List.of("email", "preferred_username", "sub"));
    JWTTokenGenerator.getInstance().init(authConfig, config);
    return authConfig;
  }

  private static void assertRsaJwks(final JWKSResponse jwks, final String expectedKid) {
    final JsonNode jwkJson = JsonUtils.readTree(JsonUtils.pojoToJson(jwks)).path("keys").get(0);
    assertEquals("RSA", jwkJson.path("kty").asText());
    assertEquals(JWTTokenGenerator.SIGNING_ALGORITHM.value(), jwkJson.path("alg").asText());
    assertEquals(expectedKid, jwkJson.path("kid").asText());
    assertFalse(jwkJson.path("n").asText().isEmpty());
    assertFalse(jwkJson.path("e").asText().isEmpty());
    assertTrue(jwkJson.path(JwtSigningKey.AKP_PUBLIC_KEY_PARAM).isMissingNode());
  }

  private static void assertRsaTokenVerifies(
      final JWTTokenGenerator generator,
      final AuthenticationConfiguration authConfig,
      final String expectedKid) {
    final String token =
        generator
            .generateJWTToken(
                "alice",
                Set.of("DataSteward"),
                false,
                "alice@example.com",
                3600,
                false,
                ServiceTokenType.OM_USER)
            .getJWTToken();
    final DecodedJWT decoded = JWT.decode(token);
    assertEquals(JWTTokenGenerator.SIGNING_ALGORITHM.value(), decoded.getAlgorithm());
    assertEquals(expectedKid, decoded.getKeyId());

    final JwtFilter filter = new JwtFilter(authConfig, new AuthorizerConfiguration());
    assertEquals("alice", filter.verifySignatureOnly(token).get("sub").asString());
  }

  @Test
  void jwksEntryMatchesReturnsFalseForMalformedBase64UrlFields() throws Exception {
    final RSAPublicKey rsaPublicKey = (RSAPublicKey) generateRsaKeyPair(2048).getPublic();
    final PublicKey mlDsaPublicKey = generateMlDsaKeyPair(Variant.ML_DSA_65).getPublic();
    final String kid = "malformed-kid";
    final String validModulus =
        Base64.getUrlEncoder().encodeToString(rsaPublicKey.getModulus().toByteArray());
    final JsonNode badModulus =
        JsonUtils.readTree(
            "{\"kty\":\"RSA\",\"kid\":\"malformed-kid\",\"n\":\"***not-base64***\",\"e\":\"AQAB\"}");
    final JsonNode badExponent =
        JsonUtils.readTree(
            "{\"kty\":\"RSA\",\"kid\":\"malformed-kid\",\"n\":\""
                + validModulus
                + "\",\"e\":\"***not-base64***\"}");
    final JsonNode badAkpPub =
        JsonUtils.readTree(
            "{\"kty\":\"AKP\",\"kid\":\"malformed-kid\",\"alg\":\"ML-DSA-65\",\"pub\":\"***not-base64***\"}");

    assertFalse(JwtSigningKey.jwksEntryMatches(badModulus, kid, rsaPublicKey));
    assertFalse(JwtSigningKey.jwksEntryMatches(badExponent, kid, rsaPublicKey));
    assertFalse(JwtSigningKey.jwksEntryMatches(badAkpPub, kid, mlDsaPublicKey));
  }

  @Test
  void legacyRsaConfigPathsAlsoLoadMlDsaKeys() throws Exception {
    KeyPair pair = generateMlDsaKeyPair(Variant.ML_DSA_65);
    Path privatePath =
        Files.write(tempDir.resolve("legacy-mldsa.priv.der"), pair.getPrivate().getEncoded());
    Path publicPath =
        Files.write(tempDir.resolve("legacy-mldsa.pub.der"), pair.getPublic().getEncoded());

    JWTTokenGenerator generator = newIsolatedGenerator();
    generator.init(
        new AuthenticationConfiguration(),
        new JWTTokenConfiguration()
            .withRsaprivateKeyFilePath(privatePath.toString())
            .withRsapublicKeyFilePath(publicPath.toString())
            .withJwtissuer("open-metadata.org")
            .withKeyId("legacy-path-kid"));

    assertEquals("ML-DSA-65", generator.getSigningAlgorithm());
    String token =
        generator
            .generateJWTToken(
                "bot", Set.of(), false, "bot@example.com", 3600, true, ServiceTokenType.BOT)
            .getJWTToken();
    Algorithm verifier =
        JWTTokenGenerator.ownTokenVerificationAlgorithm(
            "ML-DSA-65", generator.getSigningPublicKey());
    assertEquals("bot", JWT.require(verifier).build().verify(token).getSubject());
  }

  @Test
  void mlDsaRejectsTamperedTokenWrongKeyAndWrongAlgorithmHeader() throws Exception {
    KeyPair pairA = generateMlDsaKeyPair(Variant.ML_DSA_65);
    KeyPair pairB = generateMlDsaKeyPair(Variant.ML_DSA_65);
    String token =
        JWT.create()
            .withIssuer("open-metadata.org")
            .withSubject("alice")
            .sign(MlDsaJwtAlgorithm.forSigning(Variant.ML_DSA_65, pairA.getPrivate()));

    assertThrows(
        SignatureVerificationException.class,
        () ->
            JWT.require(MlDsaJwtAlgorithm.forVerification(Variant.ML_DSA_65, pairB.getPublic()))
                .build()
                .verify(token));

    String[] parts = token.split("\\.");
    String forgedPayload =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(
                "{\"iss\":\"open-metadata.org\",\"sub\":\"mallory\"}"
                    .getBytes(StandardCharsets.UTF_8));
    String tampered = parts[0] + "." + forgedPayload + "." + parts[2];
    assertThrows(
        SignatureVerificationException.class,
        () ->
            JWT.require(MlDsaJwtAlgorithm.forVerification(Variant.ML_DSA_65, pairA.getPublic()))
                .build()
                .verify(tampered));

    assertThrows(
        AuthenticationException.class,
        () -> JWTTokenGenerator.ownTokenVerificationAlgorithm("RS256", pairA.getPublic()));
    assertThrows(
        AuthenticationException.class,
        () -> JWTTokenGenerator.ownTokenVerificationAlgorithm("ML-DSA-87", pairA.getPublic()));
  }

  @Test
  void internalActionTokenSignerWorksWithMlDsa() throws Exception {
    KeyPair pair = generateMlDsaKeyPair(Variant.ML_DSA_65);
    Path privatePath =
        Files.write(tempDir.resolve("action.priv.der"), pair.getPrivate().getEncoded());
    Path publicPath = Files.write(tempDir.resolve("action.pub.der"), pair.getPublic().getEncoded());

    JWTTokenGenerator.getInstance()
        .init(
            new AuthenticationConfiguration(),
            new JWTTokenConfiguration()
                .withPrivateKeyFilePath(privatePath.toString())
                .withPublicKeyFilePath(publicPath.toString())
                .withJwtissuer("open-metadata.org")
                .withKeyId("action-mldsa"));

    Instant now = Instant.parse("2026-12-05T12:00:00Z");
    InternalActionTokenSigner signer =
        InternalActionTokenSigner.createDefault(Clock.fixed(now, ZoneOffset.UTC));
    InternalActionTokenSigner.Claims claims =
        new InternalActionTokenSigner.Claims(
            "ontology-apply", "alice", "alice", "v1", "fp-1", now.plusSeconds(300));

    String token = signer.sign(claims);
    assertEquals("ML-DSA-65", JWT.decode(token).getAlgorithm());
    assertEquals(claims, signer.verify(token, "ontology-apply"));
  }

  @Test
  void mismatchedPrivateAndPublicKeyAlgorithmsFailToLoad() throws Exception {
    KeyPair mlDsa = generateMlDsaKeyPair(Variant.ML_DSA_65);
    KeyPair rsa = generateRsaKeyPair(2048);
    Path privatePath =
        Files.write(tempDir.resolve("mismatch.priv.der"), mlDsa.getPrivate().getEncoded());
    Path publicPath =
        Files.write(tempDir.resolve("mismatch.pub.der"), rsa.getPublic().getEncoded());

    assertThrows(
        IllegalArgumentException.class,
        () -> JwtSigningKey.loadFromFiles(privatePath.toString(), publicPath.toString()));
  }

  @Test
  void keyHealthDetectsShippedDefaultWeakRsaStrongRsaAndMlDsa() throws Exception {
    Path shippedPublicKey = Path.of("../conf/public_key.der");
    if (!Files.exists(shippedPublicKey)) {
      shippedPublicKey = Path.of("conf/public_key.der");
    }
    PublicKey shipped = JwtSigningKey.parsePublicKey(Files.readAllBytes(shippedPublicKey));
    JwtSigningKey.KeyHealth defaultHealth = JwtSigningKey.evaluateHealth(shipped);
    assertFalse(defaultHealth.passed());
    assertTrue(defaultHealth.severeWarning());
    assertTrue(defaultHealth.warning().isPresent());

    JwtSigningKey.KeyHealth rsa2048Health =
        JwtSigningKey.evaluateHealth(generateRsaKeyPair(2048).getPublic());
    assertTrue(rsa2048Health.passed());
    assertFalse(rsa2048Health.severeWarning());
    assertTrue(rsa2048Health.warning().isPresent());

    JwtSigningKey.KeyHealth rsa3072Health =
        JwtSigningKey.evaluateHealth(generateRsaKeyPair(3072).getPublic());
    assertTrue(rsa3072Health.passed());
    assertTrue(rsa3072Health.warning().isEmpty());

    JwtSigningKey.KeyHealth mlDsaHealth =
        JwtSigningKey.evaluateHealth(generateMlDsaKeyPair(Variant.ML_DSA_65).getPublic());
    assertTrue(mlDsaHealth.passed());
    assertTrue(mlDsaHealth.warning().isEmpty());
    assertTrue(mlDsaHealth.message().contains("ML-DSA-65"));
  }

  static KeyPair generateMlDsaKeyPair(Variant variant) throws Exception {
    KeyPairGenerator generator =
        KeyPairGenerator.getInstance("ML-DSA", MlDsaJwtAlgorithm.BC_PROVIDER);
    MLDSAParameterSpec spec =
        switch (variant) {
          case ML_DSA_44 -> MLDSAParameterSpec.ml_dsa_44;
          case ML_DSA_65 -> MLDSAParameterSpec.ml_dsa_65;
          case ML_DSA_87 -> MLDSAParameterSpec.ml_dsa_87;
        };
    generator.initialize(spec);
    return generator.generateKeyPair();
  }

  private static KeyPair generateRsaKeyPair(int bits) throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(bits);
    return generator.generateKeyPair();
  }

  private static JWTTokenGenerator newIsolatedGenerator() {
    return new JWTTokenGenerator();
  }
}
