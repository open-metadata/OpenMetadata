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

import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.SignatureGenerationException;
import com.auth0.jwt.exceptions.SignatureVerificationException;
import com.auth0.jwt.interfaces.DecodedJWT;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.PublicKey;
import java.security.Signature;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.bouncycastle.asn1.ASN1ObjectIdentifier;
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

/** RFC 9964 pure ML-DSA JWS signing and verification for {@code com.auth0.jwt}. */
public final class MlDsaJwtAlgorithm extends Algorithm {
  static final Provider BC_PROVIDER = new BouncyCastleProvider();
  private static final byte HEADER_PAYLOAD_SEPARATOR = (byte) '.';

  public enum Variant {
    ML_DSA_44("ML-DSA-44", NISTObjectIdentifiers.id_ml_dsa_44),
    ML_DSA_65("ML-DSA-65", NISTObjectIdentifiers.id_ml_dsa_65),
    ML_DSA_87("ML-DSA-87", NISTObjectIdentifiers.id_ml_dsa_87);

    private static final Map<String, Variant> BY_JWS_NAME =
        Map.of(
            ML_DSA_44.jwsName, ML_DSA_44,
            ML_DSA_65.jwsName, ML_DSA_65,
            ML_DSA_87.jwsName, ML_DSA_87);
    private static final Map<ASN1ObjectIdentifier, Variant> BY_OID =
        Map.of(
            ML_DSA_44.oid, ML_DSA_44,
            ML_DSA_65.oid, ML_DSA_65,
            ML_DSA_87.oid, ML_DSA_87);

    private final String jwsName;
    private final ASN1ObjectIdentifier oid;

    Variant(String jwsName, ASN1ObjectIdentifier oid) {
      this.jwsName = jwsName;
      this.oid = oid;
    }

    public String jwsName() {
      return jwsName;
    }

    public ASN1ObjectIdentifier oid() {
      return oid;
    }

    public static Optional<Variant> fromJwsName(String jwsName) {
      return Optional.ofNullable(jwsName == null ? null : BY_JWS_NAME.get(jwsName));
    }

    public static Optional<Variant> fromOid(ASN1ObjectIdentifier oid) {
      return Optional.ofNullable(oid == null ? null : BY_OID.get(oid));
    }
  }

  private final Variant variant;
  private final PublicKey publicKey;
  private final PrivateKey privateKey;

  private MlDsaJwtAlgorithm(Variant variant, PublicKey publicKey, PrivateKey privateKey) {
    super(variant.jwsName(), variant.jwsName());
    this.variant = Objects.requireNonNull(variant, "variant");
    this.publicKey = publicKey;
    this.privateKey = privateKey;
  }

  public static MlDsaJwtAlgorithm forSigning(Variant variant, PrivateKey privateKey) {
    return new MlDsaJwtAlgorithm(variant, null, Objects.requireNonNull(privateKey, "privateKey"));
  }

  public static MlDsaJwtAlgorithm forVerification(Variant variant, PublicKey publicKey) {
    return new MlDsaJwtAlgorithm(variant, Objects.requireNonNull(publicKey, "publicKey"), null);
  }

  @Override
  public void verify(DecodedJWT jwt) throws SignatureVerificationException {
    if (publicKey == null) {
      throw new SignatureVerificationException(this);
    }
    try {
      byte[] signingInput =
          (jwt.getHeader() + "." + jwt.getPayload()).getBytes(StandardCharsets.UTF_8);
      byte[] signatureBytes = Base64.getUrlDecoder().decode(jwt.getSignature());
      Signature verifier = Signature.getInstance(variant.jwsName(), BC_PROVIDER);
      verifier.initVerify(publicKey);
      verifier.update(signingInput);
      if (!verifier.verify(signatureBytes)) {
        throw new SignatureVerificationException(this);
      }
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      throw new SignatureVerificationException(this, e);
    }
  }

  @Override
  public byte[] sign(byte[] headerBytes, byte[] payloadBytes) throws SignatureGenerationException {
    if (privateKey == null) {
      throw new SignatureGenerationException(
          this, new IllegalStateException("Private key is required for signing"));
    }
    try {
      Signature signer = Signature.getInstance(variant.jwsName(), BC_PROVIDER);
      signer.initSign(privateKey);
      signer.update(headerBytes);
      signer.update(HEADER_PAYLOAD_SEPARATOR);
      signer.update(payloadBytes);
      return signer.sign();
    } catch (GeneralSecurityException e) {
      throw new SignatureGenerationException(this, e);
    }
  }

  @Override
  public byte[] sign(byte[] contentBytes) throws SignatureGenerationException {
    if (privateKey == null) {
      throw new SignatureGenerationException(
          this, new IllegalStateException("Private key is required for signing"));
    }
    try {
      Signature signer = Signature.getInstance(variant.jwsName(), BC_PROVIDER);
      signer.initSign(privateKey);
      signer.update(contentBytes);
      return signer.sign();
    } catch (GeneralSecurityException e) {
      throw new SignatureGenerationException(this, e);
    }
  }
}
