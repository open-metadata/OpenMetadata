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

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.auth0.jwk.InvalidPublicKeyException;
import com.auth0.jwk.Jwk;
import com.auth0.jwt.algorithms.Algorithm;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Set;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.api.security.jwt.JWTTokenConfiguration;
import org.openmetadata.service.security.AuthenticationException;
import org.openmetadata.service.security.jwt.MlDsaJwtAlgorithm.Variant;

/**
 * Loads, serializes, validates, and classifies OpenMetadata's own JWT signing keys (RSA or RFC 9964
 * ML-DSA).
 */
public final class JwtSigningKey {
  public static final String AKP_KEY_TYPE = "AKP";
  public static final String AKP_PUBLIC_KEY_PARAM = "pub";
  static final String SHIPPED_DEFAULT_PUBLIC_KEY_SHA256 =
      "5ef1fe95ce866280ed426e40f6aca6bb30324fff024d4d5402b5bb1bc970a0d8";
  static final int MINIMUM_RECOMMENDED_RSA_BITS = 3072;

  private static final String ML_DSA_KEY_FACTORY = "ML-DSA";
  private static final String RSA_KEY_FACTORY = "RSA";
  private static final Set<String> OWN_RSA_ALGORITHMS =
      Set.of(
          AuthenticationConfiguration.TokenValidationAlgorithm.RS_256.value(),
          AuthenticationConfiguration.TokenValidationAlgorithm.RS_384.value(),
          AuthenticationConfiguration.TokenValidationAlgorithm.RS_512.value());
  private static final String NO_KEY_MESSAGE =
      "JWT signing key is not configured. Configure an ML-DSA-65 or RSA-3072+ key pair (see"
          + " docs/jwt-signing-key-rotation.md).";
  private static final String DEFAULT_KEY_WARNING =
      "Tokens are signed with the default JWT signing key shipped with OpenMetadata. Generate"
          + " your own ML-DSA-65 or RSA-3072+ key pair and rotate tokens (see"
          + " docs/jwt-signing-key-rotation.md).";

  public record KeyPairBundle(PrivateKey privateKey, PublicKey publicKey, String signingAlgorithm) {
    public boolean isMlDsa() {
      return Variant.fromJwsName(signingAlgorithm).isPresent();
    }
  }

  /** Health-check and startup diagnostic view of the active signing key. */
  public record KeyHealth(
      boolean passed, String message, String startupWarning, boolean severeWarning) {
    public Optional<String> warning() {
      return Optional.ofNullable(startupWarning);
    }
  }

  private JwtSigningKey() {}

  public static String resolvePrivateKeyPath(JWTTokenConfiguration configuration) {
    return !nullOrEmpty(configuration.getPrivateKeyFilePath())
        ? configuration.getPrivateKeyFilePath()
        : configuration.getRsaprivateKeyFilePath();
  }

  public static String resolvePublicKeyPath(JWTTokenConfiguration configuration) {
    return !nullOrEmpty(configuration.getPublicKeyFilePath())
        ? configuration.getPublicKeyFilePath()
        : configuration.getRsapublicKeyFilePath();
  }

  public static KeyPairBundle loadFromFiles(String privateKeyPath, String publicKeyPath)
      throws IOException, GeneralSecurityException {
    byte[] privateBytes = Files.readAllBytes(Paths.get(privateKeyPath));
    byte[] publicBytes = Files.readAllBytes(Paths.get(publicKeyPath));
    PrivateKey privateKey = parsePrivateKey(privateBytes);
    PublicKey publicKey = parsePublicKey(publicBytes);
    String privateAlgorithm = signingAlgorithmOf(privateKey);
    String publicAlgorithm = signingAlgorithmOf(publicKey);
    if (!privateAlgorithm.equals(publicAlgorithm)) {
      throw new IllegalArgumentException(
          String.format(
              "JWT private key algorithm (%s) does not match public key algorithm (%s)",
              privateAlgorithm, publicAlgorithm));
    }
    return new KeyPairBundle(privateKey, publicKey, publicAlgorithm);
  }

  public static PrivateKey parsePrivateKey(byte[] pkcs8Der) throws GeneralSecurityException {
    PrivateKeyInfo keyInfo = PrivateKeyInfo.getInstance(pkcs8Der);
    ASN1ObjectIdentifier oid = keyInfo.getPrivateKeyAlgorithm().getAlgorithm();
    PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(pkcs8Der);
    return keyFactoryForOid(oid).generatePrivate(spec);
  }

  public static PublicKey parsePublicKey(byte[] spkiDer) throws GeneralSecurityException {
    SubjectPublicKeyInfo keyInfo = SubjectPublicKeyInfo.getInstance(spkiDer);
    ASN1ObjectIdentifier oid = keyInfo.getAlgorithm().getAlgorithm();
    X509EncodedKeySpec spec = new X509EncodedKeySpec(spkiDer);
    return keyFactoryForOid(oid).generatePublic(spec);
  }

  private static KeyFactory keyFactoryForOid(ASN1ObjectIdentifier oid)
      throws GeneralSecurityException {
    KeyFactory factory;
    if (PKCSObjectIdentifiers.rsaEncryption.equals(oid)) {
      factory = KeyFactory.getInstance(RSA_KEY_FACTORY);
    } else if (Variant.fromOid(oid).isPresent()) {
      factory = KeyFactory.getInstance(ML_DSA_KEY_FACTORY, MlDsaJwtAlgorithm.BC_PROVIDER);
    } else {
      throw new IllegalArgumentException("Unsupported JWT signing key algorithm OID: " + oid);
    }
    return factory;
  }

  public static String signingAlgorithmOf(PrivateKey privateKey) {
    String algorithm;
    if (privateKey instanceof RSAPrivateKey) {
      algorithm = JWTTokenGenerator.SIGNING_ALGORITHM.value();
    } else {
      algorithm = mlDsaVariantOf(privateKey).jwsName();
    }
    return algorithm;
  }

  public static String signingAlgorithmOf(PublicKey publicKey) {
    String algorithm;
    if (publicKey instanceof RSAPublicKey) {
      algorithm = JWTTokenGenerator.SIGNING_ALGORITHM.value();
    } else {
      algorithm = mlDsaVariantOf(publicKey).jwsName();
    }
    return algorithm;
  }

  public static Algorithm signingAlgorithm(PrivateKey privateKey) {
    Algorithm algorithm;
    if (privateKey instanceof RSAPrivateKey rsaPrivateKey) {
      algorithm = Algorithm.RSA256(null, rsaPrivateKey);
    } else {
      algorithm = MlDsaJwtAlgorithm.forSigning(mlDsaVariantOf(privateKey), privateKey);
    }
    return algorithm;
  }

  public static Algorithm verificationAlgorithm(PublicKey publicKey) {
    Algorithm algorithm;
    if (publicKey instanceof RSAPublicKey rsaPublicKey) {
      algorithm = Algorithm.RSA256(rsaPublicKey, null);
    } else {
      algorithm = MlDsaJwtAlgorithm.forVerification(mlDsaVariantOf(publicKey), publicKey);
    }
    return algorithm;
  }

  public static Algorithm ownTokenVerificationAlgorithm(
      String headerAlgorithm, PublicKey ownPublicKey) {
    Algorithm algorithm;
    if (ownPublicKey instanceof RSAPublicKey) {
      algorithm = rsaVerificationAlgorithm(headerAlgorithm, ownPublicKey);
    } else {
      Variant expectedVariant = mlDsaVariantOf(ownPublicKey);
      if (!expectedVariant.jwsName().equals(headerAlgorithm)) {
        throw AuthenticationException.getInvalidTokenException(
            "Invalid token. Unsupported signing algorithm.");
      }
      algorithm = MlDsaJwtAlgorithm.forVerification(expectedVariant, ownPublicKey);
    }
    return algorithm;
  }

  private static Algorithm rsaVerificationAlgorithm(
      String headerAlgorithm, PublicKey ownPublicKey) {
    if (headerAlgorithm == null || !OWN_RSA_ALGORITHMS.contains(headerAlgorithm)) {
      throw AuthenticationException.getInvalidTokenException(
          "Invalid token. Unsupported signing algorithm.");
    }
    return JWTTokenGenerator.getAlgorithmFromPublicKey(
        AuthenticationConfiguration.TokenValidationAlgorithm.fromValue(headerAlgorithm),
        ownPublicKey);
  }

  public static JWKSKey toJwksKey(String kid, PublicKey publicKey) {
    JWKSKey jwksKey = new JWKSKey();
    if (publicKey instanceof RSAPublicKey rsaPublicKey) {
      jwksKey.setKid(kid);
      jwksKey.setKty(rsaPublicKey.getAlgorithm());
      jwksKey.setAlg(JWTTokenGenerator.SIGNING_ALGORITHM.value());
      jwksKey.setN(Base64.getUrlEncoder().encodeToString(rsaPublicKey.getModulus().toByteArray()));
      jwksKey.setE(
          Base64.getUrlEncoder().encodeToString(rsaPublicKey.getPublicExponent().toByteArray()));
    } else if (publicKey != null) {
      Variant variant = mlDsaVariantOf(publicKey);
      jwksKey.setKid(kid);
      jwksKey.setKty(AKP_KEY_TYPE);
      jwksKey.setAlg(variant.jwsName());
      jwksKey.setPub(
          Base64.getUrlEncoder().withoutPadding().encodeToString(rawMlDsaPublicKey(publicKey)));
    }
    return jwksKey;
  }

  public static PublicKey publicKeyFromJwk(Jwk jwk) throws InvalidPublicKeyException {
    PublicKey key;
    if (AKP_KEY_TYPE.equals(jwk.getType())) {
      key = parseAkpJwk(jwk);
    } else {
      key = jwk.getPublicKey();
    }
    return key;
  }

  private static PublicKey parseAkpJwk(Jwk jwk) throws InvalidPublicKeyException {
    Variant variant =
        Variant.fromJwsName(jwk.getAlgorithm())
            .orElseThrow(
                () ->
                    new InvalidPublicKeyException(
                        "Unsupported AKP JWK algorithm: " + jwk.getAlgorithm(), null));
    Object rawPub = jwk.getAdditionalAttributes().get(AKP_PUBLIC_KEY_PARAM);
    if (!(rawPub instanceof String encodedPub) || encodedPub.isBlank()) {
      throw new InvalidPublicKeyException("AKP JWK is missing required 'pub' parameter", null);
    }
    try {
      byte[] publicKeyBytes = Base64.getUrlDecoder().decode(encodedPub);
      SubjectPublicKeyInfo spki =
          new SubjectPublicKeyInfo(new AlgorithmIdentifier(variant.oid()), publicKeyBytes);
      return parsePublicKey(spki.getEncoded());
    } catch (IOException | GeneralSecurityException | IllegalArgumentException e) {
      throw new InvalidPublicKeyException("Failed to decode AKP ML-DSA public key", e);
    }
  }

  public static boolean jwksEntryMatches(JsonNode jwk, String kid, PublicKey expectedKey) {
    boolean matches = false;
    if (kid != null && kid.equals(jwk.path("kid").asText())) {
      if (expectedKey instanceof RSAPublicKey rsaKey) {
        matches = rsaJwkMatches(jwk, rsaKey);
      } else if (expectedKey != null) {
        matches = akpJwkMatches(jwk, expectedKey);
      }
    }
    return matches;
  }

  private static boolean rsaJwkMatches(JsonNode jwk, RSAPublicKey rsaKey) {
    String n = jwk.path("n").asText("");
    String e = jwk.path("e").asText("");
    return !n.isEmpty()
        && !e.isEmpty()
        && rsaKey.getModulus().equals(decodeJwkNumber(n))
        && rsaKey.getPublicExponent().equals(decodeJwkNumber(e));
  }

  private static boolean akpJwkMatches(JsonNode jwk, PublicKey expectedKey) {
    Variant variant = mlDsaVariantOf(expectedKey);
    String pub = jwk.path(AKP_PUBLIC_KEY_PARAM).asText("");
    boolean matches = false;
    if (AKP_KEY_TYPE.equals(jwk.path("kty").asText())
        && variant.jwsName().equals(jwk.path("alg").asText())
        && !pub.isEmpty()) {
      try {
        matches = Arrays.equals(rawMlDsaPublicKey(expectedKey), Base64.getUrlDecoder().decode(pub));
      } catch (IllegalArgumentException ignored) {
        matches = false;
      }
    }
    return matches;
  }

  public static KeyHealth evaluateHealth(PublicKey publicKey) {
    KeyHealth health;
    if (publicKey == null) {
      health = new KeyHealth(false, NO_KEY_MESSAGE, NO_KEY_MESSAGE, true);
    } else if (isShippedDefaultKey(publicKey)) {
      health = new KeyHealth(false, DEFAULT_KEY_WARNING, DEFAULT_KEY_WARNING, true);
    } else if (publicKey instanceof RSAPublicKey rsaPublicKey) {
      health = evaluateRsaHealth(rsaPublicKey);
    } else {
      String alg = signingAlgorithmOf(publicKey);
      health =
          new KeyHealth(
              true,
              String.format("Tokens are signed with an %s key of this deployment's own.", alg),
              null,
              false);
    }
    return health;
  }

  private static KeyHealth evaluateRsaHealth(RSAPublicKey rsaPublicKey) {
    int bits = rsaPublicKey.getModulus().bitLength();
    KeyHealth health;
    if (bits < MINIMUM_RECOMMENDED_RSA_BITS) {
      String notice =
          String.format(
              "Tokens are signed with an RSA-%d key of this deployment's own. Consider rotating"
                  + " to ML-DSA-65 or RSA-3072+ (see docs/jwt-signing-key-rotation.md).",
              bits);
      health = new KeyHealth(true, notice, notice, false);
    } else {
      health =
          new KeyHealth(
              true,
              String.format("Tokens are signed with an RSA-%d key of this deployment's own.", bits),
              null,
              false);
    }
    return health;
  }

  public static boolean isShippedDefaultKey(PublicKey publicKey) {
    return publicKey != null
        && SHIPPED_DEFAULT_PUBLIC_KEY_SHA256.equals(sha256Hex(publicKey.getEncoded()));
  }

  static Variant mlDsaVariantOf(PrivateKey privateKey) {
    ASN1ObjectIdentifier oid =
        PrivateKeyInfo.getInstance(privateKey.getEncoded()).getPrivateKeyAlgorithm().getAlgorithm();
    return Variant.fromOid(oid)
        .orElseThrow(
            () -> new IllegalArgumentException("Unsupported private key algorithm OID: " + oid));
  }

  static Variant mlDsaVariantOf(PublicKey publicKey) {
    ASN1ObjectIdentifier oid =
        SubjectPublicKeyInfo.getInstance(publicKey.getEncoded()).getAlgorithm().getAlgorithm();
    return Variant.fromOid(oid)
        .orElseThrow(
            () -> new IllegalArgumentException("Unsupported public key algorithm OID: " + oid));
  }

  static byte[] rawMlDsaPublicKey(PublicKey publicKey) {
    return SubjectPublicKeyInfo.getInstance(publicKey.getEncoded()).getPublicKeyData().getBytes();
  }

  private static BigInteger decodeJwkNumber(String encoded) {
    return new BigInteger(1, Base64.getUrlDecoder().decode(encoded));
  }

  private static String sha256Hex(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }
}
