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

package org.openmetadata.service.security.jwt;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.ADMIN_ROLE;
import static org.openmetadata.service.security.JwtFilter.EMAIL_CLAIM_KEY;
import static org.openmetadata.service.security.JwtFilter.USERNAME_CLAIM_KEY;
import static org.openmetadata.service.security.SecurityUtil.buildPrincipalClaimsMapping;
import static org.openmetadata.service.util.UserUtil.getRoleListFromUser;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTCreator;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTCreationException;
import com.auth0.jwt.exceptions.JWTDecodeException;
import com.auth0.jwt.interfaces.Claim;
import com.auth0.jwt.interfaces.DecodedJWT;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.api.security.jwt.JWTTokenConfiguration;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.auth.ServiceTokenType;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.service.security.AuthenticationException;

@Slf4j
public class JWTTokenGenerator {
  public static final String ROLES_CLAIM = "roles";
  public static final String SUBJECT_CLAIM = "sub";
  private static final String EMAIL_CLAIM = "email";
  private static final String IS_BOT_CLAIM = "isBot";
  public static final String TOKEN_TYPE = "tokenType";
  public static final String PREFERRED_USERNAME = "preferred_username";
  public static final String USERNAME = "username";
  public static final String SESSION_ID_CLAIM = "sessionId";

  /** The MCP OAuth client an access token was issued to (RFC 9068); only MCP tokens carry it. */
  public static final String CLIENT_ID_CLAIM = "client_id";

  public static final String SCOPE_CLAIM = "scope";
  private static final String INTERNAL_TOKEN_CONFIGURATION_ERROR =
      "Internal action tokens require valid values for "
          + "jwtTokenConfiguration.rsaprivateKeyFilePath, "
          + "jwtTokenConfiguration.rsapublicKeyFilePath, "
          + "jwtTokenConfiguration.jwtissuer, and jwtTokenConfiguration.keyId";
  private static final JWTTokenGenerator INSTANCE = new JWTTokenGenerator();

  /**
   * What OpenMetadata signs its own tokens with, its key being RSA. tokenValidationAlgorithm is the
   * identity provider's algorithm, so changing it must leave every bot, personal access and session
   * token we issued valid (ADR:2026-11-12-openmetadata-signs-its-own-tokens-with-rs256).
   */
  public static final AuthenticationConfiguration.TokenValidationAlgorithm SIGNING_ALGORITHM =
      AuthenticationConfiguration.TokenValidationAlgorithm.RS_256;

  /**
   * The algorithms a token carrying our key id may name. Releases before the ADR above signed with
   * the configured tokenValidationAlgorithm, so tokens they issued under RS384 or RS512 stay valid.
   * Only RSA signatures verify against our key; an HMAC or unsigned token is refused.
   */
  private static final Set<String> OWN_TOKEN_ALGORITHMS =
      Set.of(
          AuthenticationConfiguration.TokenValidationAlgorithm.RS_256.value(),
          AuthenticationConfiguration.TokenValidationAlgorithm.RS_384.value(),
          AuthenticationConfiguration.TokenValidationAlgorithm.RS_512.value());

  private RSAPrivateKey privateKey;
  @Getter private RSAPublicKey publicKey;
  @Getter private String issuer;
  @Getter private String kid;
  private List<String> principalClaims = List.of();
  private Map<String, String> principalClaimsMapping = Map.of();
  private String emailClaim;

  private JWTTokenGenerator() {
    /* Private constructor for singleton */
  }

  public static JWTTokenGenerator getInstance() {
    return INSTANCE;
  }

  Algorithm internalSigningAlgorithm() {
    requireInitialized();
    return getAlgorithm(SIGNING_ALGORITHM, null, privateKey);
  }

  Algorithm internalVerificationAlgorithm() {
    requireInitialized();
    return getAlgorithm(SIGNING_ALGORITHM, publicKey, null);
  }

  /**
   * The algorithm that verifies a token carrying our key id against {@code ownPublicKey}: the RSA
   * algorithm its header names, if it is one we have signed with.
   */
  public static Algorithm ownTokenVerificationAlgorithm(
      String headerAlgorithm, PublicKey ownPublicKey) {
    if (headerAlgorithm == null || !OWN_TOKEN_ALGORITHMS.contains(headerAlgorithm)) {
      throw AuthenticationException.getInvalidTokenException(
          "Invalid token. Unsupported signing algorithm.");
    }
    return getAlgorithmFromPublicKey(
        AuthenticationConfiguration.TokenValidationAlgorithm.fromValue(headerAlgorithm),
        ownPublicKey);
  }

  private void requireInitialized() {
    if (privateKey == null
        || publicKey == null
        || nullOrEmpty(issuer)
        || issuer.isBlank()
        || nullOrEmpty(kid)
        || kid.isBlank()) {
      throw new IllegalStateException(INTERNAL_TOKEN_CONFIGURATION_ERROR);
    }
  }

  /** Called at application start and again whenever the security configuration is reloaded. */
  public void init(
      AuthenticationConfiguration authenticationConfiguration,
      JWTTokenConfiguration jwtTokenConfiguration) {
    principalClaims = listOrEmpty(authenticationConfiguration.getJwtPrincipalClaims());
    principalClaimsMapping =
        buildPrincipalClaimsMapping(authenticationConfiguration.getJwtPrincipalClaimsMapping());
    emailClaim = authenticationConfiguration.getEmailClaim();
    try {
      if (jwtTokenConfiguration.getRsaprivateKeyFilePath() != null
          && !jwtTokenConfiguration.getRsaprivateKeyFilePath().isEmpty()
          && jwtTokenConfiguration.getRsapublicKeyFilePath() != null
          && !jwtTokenConfiguration.getRsapublicKeyFilePath().isEmpty()) {
        byte[] privateKeyBytes =
            Files.readAllBytes(Paths.get(jwtTokenConfiguration.getRsaprivateKeyFilePath()));
        PKCS8EncodedKeySpec privateSpec = new PKCS8EncodedKeySpec(privateKeyBytes);
        KeyFactory privateKF = KeyFactory.getInstance("RSA");
        privateKey = (RSAPrivateKey) privateKF.generatePrivate(privateSpec);
        byte[] publicKeyBytes =
            Files.readAllBytes(Paths.get(jwtTokenConfiguration.getRsapublicKeyFilePath()));
        X509EncodedKeySpec spec = new X509EncodedKeySpec(publicKeyBytes);
        KeyFactory kf = KeyFactory.getInstance("RSA");
        publicKey = (RSAPublicKey) kf.generatePublic(spec);
        issuer = jwtTokenConfiguration.getJwtissuer();
        kid = jwtTokenConfiguration.getKeyId();
      }
    } catch (Exception ex) {
      LOG.error("Failed to initialize JWTTokenGenerator ", ex);
    }
  }

  /**
   * Compatibility overload for callers that predate {@link #init(AuthenticationConfiguration,
   * JWTTokenConfiguration)} - openmetadata-collate's {@code SupportAwareAuthenticatorTest} at the
   * time of writing. It carries no principal-claim configuration, so tokens minted afterwards hold
   * only the standard identity claims. Remove once no downstream caller is left.
   */
  @Deprecated(forRemoval = true)
  public void init(
      AuthenticationConfiguration.TokenValidationAlgorithm algorithm,
      JWTTokenConfiguration jwtTokenConfiguration) {
    LOG.warn(
        "JWTTokenGenerator initialized without an AuthenticationConfiguration; "
            + "minted tokens carry only the standard identity claims");
    init(
        new AuthenticationConfiguration().withTokenValidationAlgorithm(algorithm),
        jwtTokenConfiguration);
  }

  public JWTAuthMechanism generateJWTToken(User user, JWTTokenExpiry expiry) {
    return getJwtAuthMechanism(
        user.getName(),
        getRoleListFromUser(user),
        user.getIsAdmin(),
        user.getEmail(),
        true,
        ServiceTokenType.BOT,
        getExpiryDate(expiry),
        expiry);
  }

  public JWTAuthMechanism generateJWTToken(
      String userName,
      Set<String> roles,
      boolean isAdmin,
      String email,
      long expiryInSeconds,
      boolean isBot,
      ServiceTokenType tokenType) {
    return generateJWTToken(
        userName, roles, isAdmin, email, expiryInSeconds, isBot, tokenType, null);
  }

  public JWTAuthMechanism generateJWTToken(
      String userName,
      Set<String> roles,
      boolean isAdmin,
      String email,
      long expiryInSeconds,
      boolean isBot,
      ServiceTokenType tokenType,
      List<String> scopes) {
    return generateJWTToken(
        userName, roles, isAdmin, email, expiryInSeconds, isBot, tokenType, scopes, null);
  }

  public JWTAuthMechanism generateJWTToken(
      String userName,
      Set<String> roles,
      boolean isAdmin,
      String email,
      long expiryInSeconds,
      boolean isBot,
      ServiceTokenType tokenType,
      List<String> scopes,
      String clientId) {
    return generateJWTToken(
        userName, roles, isAdmin, email, expiryInSeconds, isBot, tokenType, scopes, clientId, null);
  }

  public JWTAuthMechanism generateJWTToken(
      String userName,
      Set<String> roles,
      boolean isAdmin,
      String email,
      long expiryInSeconds,
      boolean isBot,
      ServiceTokenType tokenType,
      List<String> scopes,
      String clientId,
      String audience) {
    return getJwtAuthMechanism(
        userName,
        roles,
        isAdmin,
        email,
        isBot,
        tokenType,
        getCustomExpiryDate(expiryInSeconds),
        null,
        scopes,
        null,
        clientId,
        audience);
  }

  public JWTAuthMechanism generateJWTTokenForSession(
      String userName,
      Set<String> roles,
      boolean isAdmin,
      String email,
      long expiryInSeconds,
      ServiceTokenType tokenType,
      String sessionId) {
    return getJwtAuthMechanism(
        userName,
        roles,
        isAdmin,
        email,
        false,
        tokenType,
        getCustomExpiryDate(expiryInSeconds),
        null,
        null,
        sessionId);
  }

  public JWTAuthMechanism getJwtAuthMechanism(
      String userName,
      Set<String> roles,
      boolean isAdmin,
      String email,
      boolean isBot,
      ServiceTokenType tokenType,
      Date expires,
      JWTTokenExpiry expiry) {
    return getJwtAuthMechanism(
        userName, roles, isAdmin, email, isBot, tokenType, expires, expiry, null);
  }

  public JWTAuthMechanism getJwtAuthMechanism(
      String userName,
      Set<String> roles,
      boolean isAdmin,
      String email,
      boolean isBot,
      ServiceTokenType tokenType,
      Date expires,
      JWTTokenExpiry expiry,
      List<String> scopes) {
    return getJwtAuthMechanism(
        userName, roles, isAdmin, email, isBot, tokenType, expires, expiry, scopes, null);
  }

  public JWTAuthMechanism getJwtAuthMechanism(
      String userName,
      Set<String> roles,
      boolean isAdmin,
      String email,
      boolean isBot,
      ServiceTokenType tokenType,
      Date expires,
      JWTTokenExpiry expiry,
      List<String> scopes,
      String sessionId) {
    return getJwtAuthMechanism(
        userName, roles, isAdmin, email, isBot, tokenType, expires, expiry, scopes, sessionId,
        null);
  }

  public JWTAuthMechanism getJwtAuthMechanism(
      String userName,
      Set<String> roles,
      boolean isAdmin,
      String email,
      boolean isBot,
      ServiceTokenType tokenType,
      Date expires,
      JWTTokenExpiry expiry,
      List<String> scopes,
      String sessionId,
      String clientId) {
    return getJwtAuthMechanism(
        userName, roles, isAdmin, email, isBot, tokenType, expires, expiry, scopes, sessionId,
        clientId, null);
  }

  public JWTAuthMechanism getJwtAuthMechanism(
      String userName,
      Set<String> roles,
      boolean isAdmin,
      String email,
      boolean isBot,
      ServiceTokenType tokenType,
      Date expires,
      JWTTokenExpiry expiry,
      List<String> scopes,
      String sessionId,
      String clientId,
      String audience) {
    try {
      if (isAdmin) {
        if (nullOrEmpty(roles)) {
          roles = Set.of(ADMIN_ROLE);
        } else {
          roles.add(ADMIN_ROLE);
        }
      }
      JWTAuthMechanism jwtAuthMechanism = new JWTAuthMechanism().withJWTTokenExpiry(expiry);
      Algorithm algorithm = getAlgorithm(SIGNING_ALGORITHM, null, privateKey);
      JWTCreator.Builder tokenBuilder = JWT.create();
      identityClaims(userName, email).forEach(tokenBuilder::withClaim);
      tokenBuilder
          .withIssuer(issuer)
          .withKeyId(kid)
          .withClaim(ROLES_CLAIM, roles.stream().toList())
          .withClaim(IS_BOT_CLAIM, isBot)
          .withClaim(TOKEN_TYPE, tokenType.value())
          // Two tokens minted in the same second for one principal would otherwise be identical,
          // and stored tokens are told apart by hash. RFC 9068 also asks for a jti on MCP access
          // tokens.
          .withJWTId(UUID.randomUUID().toString())
          .withIssuedAt(new Date(System.currentTimeMillis()))
          .withExpiresAt(expires);

      if (scopes != null && !scopes.isEmpty()) {
        tokenBuilder.withClaim(SCOPE_CLAIM, String.join(" ", scopes));
      }
      if (!nullOrEmpty(sessionId)) {
        tokenBuilder.withClaim(SESSION_ID_CLAIM, sessionId);
      }
      if (!nullOrEmpty(clientId)) {
        tokenBuilder.withClaim(CLIENT_ID_CLAIM, clientId);
      }
      if (!nullOrEmpty(audience) && !audience.isBlank()) {
        tokenBuilder.withAudience(audience);
      }

      String token = tokenBuilder.sign(algorithm);
      jwtAuthMechanism.setJWTToken(token);
      jwtAuthMechanism.setJWTTokenExpiresAt(expires != null ? expires.getTime() : null);
      return jwtAuthMechanism;
    } catch (Exception e) {
      throw new JWTCreationException(
          "Failed to generate JWT Token. Please check your OpenMetadata Configuration.", e);
    }
  }

  /**
   * Identity claims shaped the way {@code SecurityUtil.findUserNameFromClaims}, {@code
   * findEmailFromClaims}, {@code validateDomainEnforcement} and the email-first flow read them under
   * this deployment's principal-claim configuration, so a token we issue resolves to the user it was
   * minted for - the same (name, email) the identity provider's token yields for that user.
   *
   * <p>{@code preferred_username} carries the email because that is what identity providers put
   * there (Okta login, Azure UPN); a bare name there resolved to an empty domain under enforcement
   * and to a synthesized {@code name@principalDomain} email that contradicted the user's real one
   * (#29142). {@code sub} and {@code username} stay the bare name - the stable subject. Configured
   * claim-order handling is described in {@link #putConfiguredPrincipalClaims}.
   */
  private Map<String, String> identityClaims(String userName, String email) {
    String principal = nullOrEmpty(email) ? userName : email;
    Map<String, String> claims = new LinkedHashMap<>();
    claims.put(SUBJECT_CLAIM, userName);
    claims.put(USERNAME, userName);
    if (!nullOrEmpty(email)) {
      claims.put(EMAIL_CLAIM, email);
    }
    claims.put(PREFERRED_USERNAME, principal);
    putConfiguredPrincipalClaims(claims, userName, principal);
    putConfiguredEmailClaim(claims, email);
    return claims;
  }

  /**
   * A deployment may resolve principals from claims we do not otherwise mint ({@code upn}, {@code
   * mail}, ...). With a mapping, the username claim gets the bare name and the email claim the
   * email - the email wins if both map to one claim, which is how the provider's token looks too.
   * With an order, only an {@code email} claim gets the email. Other claims carry the stored
   * OpenMetadata username so email-local-part collisions cannot resolve an internally issued token
   * to a different account.
   */
  private void putConfiguredPrincipalClaims(
      Map<String, String> claims, String userName, String principal) {
    if (!principalClaimsMapping.isEmpty()) {
      String usernameClaim = principalClaimsMapping.get(USERNAME_CLAIM_KEY);
      String emailClaim = principalClaimsMapping.get(EMAIL_CLAIM_KEY);
      if (!nullOrEmpty(usernameClaim)) {
        claims.put(usernameClaim, userName);
      }
      if (!nullOrEmpty(emailClaim)) {
        claims.put(emailClaim, principal);
      }
    } else if (!principalClaims.isEmpty()) {
      String firstPrincipalClaim = principalClaims.getFirst();
      claims.put(
          firstPrincipalClaim, EMAIL_CLAIM.equals(firstPrincipalClaim) ? principal : userName);
    }
  }

  /**
   * The email-first flow reads the address from {@code emailClaim} alone, so a claim the provider
   * sends but we do not otherwise mint ({@code upn}, a custom claim) has to be in our tokens too.
   * That flow only runs without a principal-claims mapping, which otherwise owns these claim names.
   */
  private void putConfiguredEmailClaim(Map<String, String> claims, String email) {
    if (principalClaimsMapping.isEmpty() && !nullOrEmpty(emailClaim) && !nullOrEmpty(email)) {
      claims.put(emailClaim, email);
    }
  }

  /**
   * The stored user name a token we minted names, read back from {@link #identityClaims}: {@code
   * sub}, or {@code username} when the configured claims put the email into {@code sub}. Empty when
   * the token carries neither, so the caller falls back to the configured principal claims.
   */
  public static Optional<String> mintedUserName(Map<String, Claim> claims) {
    String subject = claimValue(claims, SUBJECT_CLAIM);
    String userName =
        subject == null || subject.equalsIgnoreCase(claimValue(claims, EMAIL_CLAIM))
            ? claimValue(claims, USERNAME)
            : subject;
    return Optional.ofNullable(userName).map(name -> name.toLowerCase(Locale.ROOT));
  }

  private static String claimValue(Map<String, Claim> claims, String claimName) {
    Claim claim = claims.get(claimName);
    String value = claim == null ? null : claim.asString();
    return nullOrEmpty(value) ? null : value;
  }

  public static Date getExpiryDate(JWTTokenExpiry jwtTokenExpiry) {
    LocalDateTime expiryDate =
        switch (jwtTokenExpiry) {
          case OneHour -> LocalDateTime.now().plusHours(1);
          case One -> LocalDateTime.now().plusDays(1);
          case Seven -> LocalDateTime.now().plusDays(7);
          case Thirty -> LocalDateTime.now().plusDays(30);
          case Sixty -> LocalDateTime.now().plusDays(60);
          case Ninety -> LocalDateTime.now().plusDays(90);
          case Unlimited -> null;
        };
    return expiryDate != null
        ? Date.from(expiryDate.atZone(ZoneId.systemDefault()).toInstant())
        : null;
  }

  public Date getCustomExpiryDate(long seconds) {
    LocalDateTime expiryDate = LocalDateTime.now().plusSeconds(seconds);
    return Date.from(expiryDate.atZone(ZoneId.systemDefault()).toInstant());
  }

  public JWKSResponse getJWKSResponse() {
    JWKSResponse jwksResponse = new JWKSResponse();
    JWKSKey jwksKey = new JWKSKey();
    if (publicKey != null) {
      jwksKey.setKid(kid);
      jwksKey.setKty(publicKey.getAlgorithm());
      jwksKey.setN(Base64.getUrlEncoder().encodeToString(publicKey.getModulus().toByteArray()));
      jwksKey.setE(
          Base64.getUrlEncoder().encodeToString(publicKey.getPublicExponent().toByteArray()));
    }
    jwksResponse.setJwsKeys(List.of(jwksKey));
    return jwksResponse;
  }

  /** The session a verified token is bound to, or null for a token minted without one. */
  public static String sessionIdOf(String verifiedToken) {
    return JWT.decode(verifiedToken).getClaim(SESSION_ID_CLAIM).asString();
  }

  public Date getTokenExpiryFromJWT(String token) {
    DecodedJWT jwt;
    try {
      jwt = JWT.decode(token);
    } catch (JWTDecodeException e) {
      throw new AuthenticationException("Invalid token", e);
    }

    // Check if expired
    // If expiresAt is set to null, treat it as never expiring token
    if (jwt.getExpiresAt() == null) {
      throw new AuthenticationException("Invalid Token, Expiry not present!");
    }

    return jwt.getExpiresAt();
  }

  public static Algorithm getAlgorithm(
      AuthenticationConfiguration.TokenValidationAlgorithm algorithm,
      RSAPublicKey rsaPublicKey,
      RSAPrivateKey rsaPrivateKey) {
    return switch (algorithm) {
      case RS_256 -> Algorithm.RSA256(rsaPublicKey, rsaPrivateKey);
      case RS_384 -> Algorithm.RSA384(rsaPublicKey, rsaPrivateKey);
      case RS_512 -> Algorithm.RSA512(rsaPublicKey, rsaPrivateKey);
      case ES_256, ES_384, ES_512 -> throw new IllegalArgumentException(
          "EC algorithms require ECPublicKey/ECPrivateKey. Use getAlgorithm(algorithm, ecPublicKey, ecPrivateKey) instead.");
    };
  }

  public static Algorithm getAlgorithm(
      AuthenticationConfiguration.TokenValidationAlgorithm algorithm,
      ECPublicKey ecPublicKey,
      ECPrivateKey ecPrivateKey) {
    return switch (algorithm) {
      case ES_256 -> Algorithm.ECDSA256(ecPublicKey, ecPrivateKey);
      case ES_384 -> Algorithm.ECDSA384(ecPublicKey, ecPrivateKey);
      case ES_512 -> Algorithm.ECDSA512(ecPublicKey, ecPrivateKey);
      case RS_256, RS_384, RS_512 -> throw new IllegalArgumentException(
          "RSA algorithms require RSAPublicKey/RSAPrivateKey. Use getAlgorithm(algorithm, rsaPublicKey, rsaPrivateKey) instead.");
    };
  }

  public static Algorithm getAlgorithmFromPublicKey(
      AuthenticationConfiguration.TokenValidationAlgorithm algorithm,
      java.security.PublicKey publicKey) {
    if (publicKey instanceof RSAPublicKey rsaPublicKey) {
      return getAlgorithm(algorithm, rsaPublicKey, null);
    } else if (publicKey instanceof ECPublicKey ecPublicKey) {
      return getAlgorithm(algorithm, ecPublicKey, null);
    } else {
      throw new IllegalArgumentException(
          "Unsupported public key type: "
              + publicKey.getClass().getSimpleName()
              + ". Only RSA and EC keys are supported.");
    }
  }
}
