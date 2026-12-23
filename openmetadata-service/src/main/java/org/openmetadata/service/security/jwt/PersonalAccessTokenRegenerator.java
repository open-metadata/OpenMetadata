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

import static org.openmetadata.service.util.UserUtil.getRoleListFromUser;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTVerifier;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.DecodedJWT;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.TokenInterface;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.PersonalAccessToken;
import org.openmetadata.schema.auth.ServiceTokenType;
import org.openmetadata.schema.auth.TokenType;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.TokenRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.security.AuthenticationException;
import org.openmetadata.service.security.jwt.BotTokenRegenerator.Scope;

/**
 * Re-signs stored user Personal Access Tokens under the configured signing key while preserving
 * each token's name, user, and original expiry timestamp. Pages {@code user_tokens} by token UUID
 * in batches of {@link #PAGE_SIZE}; each replacement receives a fresh row UUID so {@code
 * CredentialVerifier}'s key-id fingerprint detects the rotation within {@code maxStaleness}, and
 * replacement ids issued in the same run are skipped via {@code newlyIssuedTokenIds}
 * (ADR:2026-12-05-openmetadata-supports-ml-dsa-jwt-signing-keys). Already-expired tokens are never
 * resurrected, and results never expose token values or exception messages.
 */
@Slf4j
public class PersonalAccessTokenRegenerator {
  public enum Outcome {
    REGENERATED,
    ALREADY_CURRENT,
    SKIPPED,
    FAILED
  }

  public record TokenResult(String userName, String tokenName, Outcome outcome, String detail) {}

  record SigningContext(JWTTokenGenerator generator, Clock clock, Supplier<UUID> tokenIdGenerator) {
    SigningContext {
      Objects.requireNonNull(generator, "generator");
      Objects.requireNonNull(clock, "clock");
      Objects.requireNonNull(tokenIdGenerator, "tokenIdGenerator");
    }
  }

  static final int PAGE_SIZE = 200;
  static final String TOKEN_EXPIRED = "Token expired";
  static final String USER_NOT_FOUND = "User not found or deleted";
  static final String BOT_USER = "Bot user";
  static final String CHANGED_CONCURRENTLY = "changed concurrently, re-run";
  static final String KEY_PAIR_MISMATCH = "Private key does not match the public key";
  private static final String USER_FIELDS = "roles,email,isBot";
  private static final String TOKEN_ALREADY_CURRENT = "Token already current";
  private static final String TOKEN_REGENERATED = "Token regenerated";

  private final TokenRepository tokenRepository;
  private final UserRepository userRepository;
  private final SigningContext signingContext;

  public PersonalAccessTokenRegenerator(
      final TokenRepository tokenRepository, final UserRepository userRepository) {
    this(
        tokenRepository,
        userRepository,
        new SigningContext(JWTTokenGenerator.getInstance(), Clock.systemUTC(), UUID::randomUUID));
  }

  PersonalAccessTokenRegenerator(
      final TokenRepository tokenRepository,
      final UserRepository userRepository,
      final JWTTokenGenerator generator,
      final Clock clock) {
    this(tokenRepository, userRepository, new SigningContext(generator, clock, UUID::randomUUID));
  }

  PersonalAccessTokenRegenerator(
      final TokenRepository tokenRepository,
      final UserRepository userRepository,
      final SigningContext signingContext) {
    this.tokenRepository = Objects.requireNonNull(tokenRepository, "tokenRepository");
    this.userRepository = Objects.requireNonNull(userRepository, "userRepository");
    this.signingContext = Objects.requireNonNull(signingContext, "signingContext");
  }

  public List<TokenResult> regenerateAll(final Scope scope) {
    Objects.requireNonNull(scope, "scope");
    final List<TokenResult> results = new ArrayList<>();
    final Set<UUID> newlyIssuedTokenIds = new HashSet<>();
    List<TokenInterface> page = fetchPage("");
    while (!page.isEmpty()) {
      processPage(page, scope, newlyIssuedTokenIds, results);
      page = fetchNextPage(page);
    }
    return List.copyOf(results);
  }

  private void processPage(
      final List<TokenInterface> page,
      final Scope scope,
      final Set<UUID> newlyIssuedTokenIds,
      final List<TokenResult> results) {
    for (final TokenInterface entry : page) {
      if (entry instanceof PersonalAccessToken pat && !newlyIssuedTokenIds.remove(pat.getToken())) {
        results.add(regenerateOne(pat, scope, newlyIssuedTokenIds));
      }
    }
  }

  private List<TokenInterface> fetchNextPage(final List<TokenInterface> previousPage) {
    return previousPage.size() < PAGE_SIZE
        ? List.of()
        : fetchPage(previousPage.getLast().getToken().toString());
  }

  private List<TokenInterface> fetchPage(final String afterToken) {
    return tokenRepository.findPageByType(
        TokenType.PERSONAL_ACCESS_TOKEN.value(), afterToken, PAGE_SIZE);
  }

  private TokenResult regenerateOne(
      final PersonalAccessToken pat, final Scope scope, final Set<UUID> newlyIssuedTokenIds) {
    TokenResult result;
    final String tokenLabel =
        pat.getTokenName() != null ? pat.getTokenName() : String.valueOf(pat.getToken());
    try {
      result = regenerateToken(pat, tokenLabel, scope, newlyIssuedTokenIds);
    } catch (RuntimeException e) {
      LOG.error("Failed to regenerate personal access token {}", pat.getToken(), e);
      result =
          new TokenResult(
              String.valueOf(pat.getUserId()),
              tokenLabel,
              Outcome.FAILED,
              e.getClass().getSimpleName() + ", see the log");
    }
    return result;
  }

  private TokenResult regenerateToken(
      final PersonalAccessToken pat,
      final String tokenLabel,
      final Scope scope,
      final Set<UUID> newlyIssuedTokenIds) {
    final Optional<User> user = findActiveUser(pat.getUserId());
    final TokenResult result;
    if (user.isEmpty()) {
      result =
          new TokenResult(
              String.valueOf(pat.getUserId()), tokenLabel, Outcome.SKIPPED, USER_NOT_FOUND);
    } else if (Boolean.TRUE.equals(user.get().getIsBot())) {
      result = new TokenResult(user.get().getName(), tokenLabel, Outcome.SKIPPED, BOT_USER);
    } else if (isExpired(pat)) {
      result = new TokenResult(user.get().getName(), tokenLabel, Outcome.SKIPPED, TOKEN_EXPIRED);
    } else if (scope == Scope.STALE && isCurrent(pat.getJwtToken())) {
      result =
          new TokenResult(
              user.get().getName(), tokenLabel, Outcome.ALREADY_CURRENT, TOKEN_ALREADY_CURRENT);
    } else {
      result = replaceToken(user.get(), pat, tokenLabel, newlyIssuedTokenIds);
    }
    return result;
  }

  private Optional<User> findActiveUser(final UUID userId) {
    Optional<User> found;
    if (userId == null) {
      found = Optional.empty();
    } else {
      try {
        found =
            Optional.of(
                userRepository.get(
                    null,
                    userId,
                    userRepository.getFields(USER_FIELDS),
                    Include.NON_DELETED,
                    false));
      } catch (EntityNotFoundException e) {
        found = Optional.empty();
      }
    }
    return found;
  }

  private boolean isExpired(final PersonalAccessToken pat) {
    final Long expiryDate = pat.getExpiryDate();
    return expiryDate != null
        && expiryDate > 0
        && Math.floorDiv(expiryDate, 1000L) <= signingContext.clock().instant().getEpochSecond();
  }

  private TokenResult replaceToken(
      final User user,
      final PersonalAccessToken pat,
      final String tokenLabel,
      final Set<UUID> newlyIssuedTokenIds) {
    final String replacementJwt = mintReplacement(user, pat);
    final TokenResult result;
    if (!isCurrent(replacementJwt)) {
      result = new TokenResult(user.getName(), tokenLabel, Outcome.FAILED, KEY_PAIR_MISMATCH);
    } else {
      final PersonalAccessToken updated =
          copyWithJwt(pat, signingContext.tokenIdGenerator().get(), replacementJwt);
      final boolean replaced =
          tokenRepository.replacePersonalAccessToken(
              user.getName(), pat.getToken().toString(), updated);
      if (replaced) {
        newlyIssuedTokenIds.add(updated.getToken());
      }
      result =
          replaced
              ? new TokenResult(user.getName(), tokenLabel, Outcome.REGENERATED, TOKEN_REGENERATED)
              : new TokenResult(user.getName(), tokenLabel, Outcome.FAILED, CHANGED_CONCURRENTLY);
    }
    return result;
  }

  private String mintReplacement(final User user, final PersonalAccessToken pat) {
    final Long expiryDate = pat.getExpiryDate();
    final Date expires = expiryDate != null && expiryDate > 0 ? new Date(expiryDate) : null;
    final JWTAuthMechanism authMechanism =
        signingContext
            .generator()
            .getJwtAuthMechanism(
                user.getName(),
                getRoleListFromUser(user),
                Boolean.TRUE.equals(user.getIsAdmin()),
                user.getEmail(),
                false,
                ServiceTokenType.PERSONAL_ACCESS,
                expires,
                null);
    return authMechanism.getJWTToken();
  }

  private static PersonalAccessToken copyWithJwt(
      final PersonalAccessToken source, final UUID replacementTokenId, final String jwtToken) {
    final PersonalAccessToken updated = new PersonalAccessToken();
    updated.setToken(Objects.requireNonNull(replacementTokenId, "replacementTokenId"));
    updated.setTokenName(source.getTokenName());
    updated.setUserId(source.getUserId());
    updated.setTokenType(TokenType.PERSONAL_ACCESS_TOKEN);
    updated.setExpiryDate(source.getExpiryDate());
    updated.setJwtToken(jwtToken);
    return updated;
  }

  boolean isCurrent(final String token) {
    boolean current = false;
    if (token != null && !token.isBlank()) {
      try {
        final DecodedJWT decoded = JWT.decode(token);
        final Algorithm algorithm =
            JWTTokenGenerator.ownTokenVerificationAlgorithm(
                decoded.getAlgorithm(), signingContext.generator().getSigningPublicKey());
        final DecodedJWT verified =
            ((JWTVerifier.BaseVerification) JWT.require(algorithm))
                .build(signingContext.clock())
                .verify(token);
        current = Objects.equals(signingContext.generator().getKid(), verified.getKeyId());
      } catch (JWTVerificationException | AuthenticationException e) {
        current = false;
      }
    }
    return current;
  }
}
