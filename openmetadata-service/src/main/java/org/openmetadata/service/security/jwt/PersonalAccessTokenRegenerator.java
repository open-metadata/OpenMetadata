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
 * each token's name, user, and original expiry timestamp. Each replacement receives a fresh row
 * UUID so {@code CredentialVerifier}'s key-id fingerprint detects the rotation within {@code
 * maxStaleness}. Already-expired tokens are never resurrected, and results never expose token
 * values or exception messages.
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

  static final int PAGE_SIZE = 200;
  static final String TOKEN_EXPIRED = "Token expired";
  static final String USER_NOT_FOUND = "User not found or deleted";
  static final String BOT_USER = "Bot user";
  static final String CHANGED_CONCURRENTLY = "changed concurrently, re-run";
  static final String KEY_PAIR_MISMATCH = "Private key does not match the public key";

  private final TokenRepository tokenRepository;
  private final UserRepository userRepository;
  private final JWTTokenGenerator generator;
  private final Clock clock;
  private final Supplier<UUID> tokenIdGenerator;

  public PersonalAccessTokenRegenerator(
      TokenRepository tokenRepository, UserRepository userRepository) {
    this(
        tokenRepository,
        userRepository,
        JWTTokenGenerator.getInstance(),
        Clock.systemUTC(),
        UUID::randomUUID);
  }

  PersonalAccessTokenRegenerator(
      TokenRepository tokenRepository,
      UserRepository userRepository,
      JWTTokenGenerator generator,
      Clock clock) {
    this(tokenRepository, userRepository, generator, clock, UUID::randomUUID);
  }

  PersonalAccessTokenRegenerator(
      TokenRepository tokenRepository,
      UserRepository userRepository,
      JWTTokenGenerator generator,
      Clock clock,
      Supplier<UUID> tokenIdGenerator) {
    this.tokenRepository = Objects.requireNonNull(tokenRepository, "tokenRepository");
    this.userRepository = Objects.requireNonNull(userRepository, "userRepository");
    this.generator = Objects.requireNonNull(generator, "generator");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.tokenIdGenerator = Objects.requireNonNull(tokenIdGenerator, "tokenIdGenerator");
  }

  public List<TokenResult> regenerateAll(Scope scope) {
    Objects.requireNonNull(scope, "scope");
    List<TokenResult> results = new ArrayList<>();
    Set<UUID> newlyIssuedTokenIds = new HashSet<>();
    String afterToken = "";
    List<TokenInterface> page =
        tokenRepository.findPageByType(
            TokenType.PERSONAL_ACCESS_TOKEN.value(), afterToken, PAGE_SIZE);
    while (!page.isEmpty()) {
      for (TokenInterface entry : page) {
        if (entry instanceof PersonalAccessToken pat
            && !newlyIssuedTokenIds.remove(pat.getToken())) {
          results.add(regenerateOne(pat, scope, newlyIssuedTokenIds));
        }
      }
      afterToken = page.getLast().getToken().toString();
      page =
          page.size() < PAGE_SIZE
              ? List.of()
              : tokenRepository.findPageByType(
                  TokenType.PERSONAL_ACCESS_TOKEN.value(), afterToken, PAGE_SIZE);
    }
    return List.copyOf(results);
  }

  private TokenResult regenerateOne(
      PersonalAccessToken pat, Scope scope, Set<UUID> newlyIssuedTokenIds) {
    TokenResult result;
    String tokenLabel =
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
      PersonalAccessToken pat, String tokenLabel, Scope scope, Set<UUID> newlyIssuedTokenIds) {
    Optional<User> user = findActiveUser(pat.getUserId());
    TokenResult result;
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
              user.get().getName(), tokenLabel, Outcome.ALREADY_CURRENT, "Token already current");
    } else {
      result = replaceToken(user.get(), pat, tokenLabel, newlyIssuedTokenIds);
    }
    return result;
  }

  private Optional<User> findActiveUser(UUID userId) {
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
                    userRepository.getFields("roles,email,isBot"),
                    Include.NON_DELETED,
                    false));
      } catch (EntityNotFoundException e) {
        found = Optional.empty();
      }
    }
    return found;
  }

  private boolean isExpired(PersonalAccessToken pat) {
    Long expiryDate = pat.getExpiryDate();
    return expiryDate != null
        && expiryDate > 0
        && Math.floorDiv(expiryDate, 1000L) <= clock.instant().getEpochSecond();
  }

  private TokenResult replaceToken(
      User user, PersonalAccessToken pat, String tokenLabel, Set<UUID> newlyIssuedTokenIds) {
    Long expiryDate = pat.getExpiryDate();
    Date expires = expiryDate != null && expiryDate > 0 ? new Date(expiryDate) : null;
    JWTAuthMechanism authMechanism =
        generator.getJwtAuthMechanism(
            user.getName(),
            getRoleListFromUser(user),
            Boolean.TRUE.equals(user.getIsAdmin()),
            user.getEmail(),
            false,
            ServiceTokenType.PERSONAL_ACCESS,
            expires,
            null);
    TokenResult result;
    if (!isCurrent(authMechanism.getJWTToken())) {
      result = new TokenResult(user.getName(), tokenLabel, Outcome.FAILED, KEY_PAIR_MISMATCH);
    } else {
      PersonalAccessToken updated =
          copyWithJwt(pat, tokenIdGenerator.get(), authMechanism.getJWTToken());
      boolean replaced =
          tokenRepository.replacePersonalAccessToken(
              user.getName(), pat.getToken().toString(), updated);
      if (replaced) {
        newlyIssuedTokenIds.add(updated.getToken());
      }
      result =
          replaced
              ? new TokenResult(
                  user.getName(), tokenLabel, Outcome.REGENERATED, "Token regenerated")
              : new TokenResult(user.getName(), tokenLabel, Outcome.FAILED, CHANGED_CONCURRENTLY);
    }
    return result;
  }

  private static PersonalAccessToken copyWithJwt(
      PersonalAccessToken source, UUID replacementTokenId, String jwtToken) {
    PersonalAccessToken updated = new PersonalAccessToken();
    updated.setToken(Objects.requireNonNull(replacementTokenId, "replacementTokenId"));
    updated.setTokenName(source.getTokenName());
    updated.setUserId(source.getUserId());
    updated.setTokenType(TokenType.PERSONAL_ACCESS_TOKEN);
    updated.setExpiryDate(source.getExpiryDate());
    updated.setJwtToken(jwtToken);
    return updated;
  }

  boolean isCurrent(String token) {
    boolean current = false;
    if (token != null && !token.isBlank()) {
      try {
        DecodedJWT decoded = JWT.decode(token);
        Algorithm algorithm =
            JWTTokenGenerator.ownTokenVerificationAlgorithm(
                decoded.getAlgorithm(), generator.getSigningPublicKey());
        DecodedJWT verified =
            ((JWTVerifier.BaseVerification) JWT.require(algorithm)).build(clock).verify(token);
        current = Objects.equals(generator.getKid(), verified.getKeyId());
      } catch (JWTVerificationException | AuthenticationException e) {
        current = false;
      }
    }
    return current;
  }
}
