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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.auth0.jwt.JWT;
import com.auth0.jwt.interfaces.DecodedJWT;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.openmetadata.schema.TokenInterface;
import org.openmetadata.schema.api.security.AuthenticationConfiguration;
import org.openmetadata.schema.api.security.jwt.JWTTokenConfiguration;
import org.openmetadata.schema.auth.PersonalAccessToken;
import org.openmetadata.schema.auth.ServiceTokenType;
import org.openmetadata.schema.auth.TokenType;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Include;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.TokenRepository;
import org.openmetadata.service.jdbi3.UserRepository;
import org.openmetadata.service.security.jwt.BotTokenRegenerator.Scope;
import org.openmetadata.service.security.jwt.MlDsaJwtAlgorithm.Variant;
import org.openmetadata.service.security.jwt.PersonalAccessTokenRegenerator.Outcome;
import org.openmetadata.service.security.jwt.PersonalAccessTokenRegenerator.TokenResult;
import org.openmetadata.service.util.EntityUtil.Fields;

class PersonalAccessTokenRegeneratorTest {
  private static final Instant NOW =
      Instant.now().plus(1, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS);
  private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  @TempDir static Path dir;
  private static KeyPair rsaPair;
  private static KeyPair mlDsaPair;

  private TokenRepository tokenRepository;
  private UserRepository userRepository;
  private JWTTokenGenerator generator;
  private PersonalAccessTokenRegenerator regenerator;

  @BeforeAll
  static void generateKeys() throws Exception {
    KeyPairGenerator rsaGen = KeyPairGenerator.getInstance("RSA");
    rsaGen.initialize(2048);
    rsaPair = rsaGen.generateKeyPair();
    mlDsaPair = MlDsaJwtSigningTest.generateMlDsaKeyPair(Variant.ML_DSA_65);
  }

  @BeforeEach
  void setUp() throws Exception {
    tokenRepository = mock(TokenRepository.class);
    userRepository = mock(UserRepository.class);
    when(userRepository.getFields(anyString())).thenReturn(Fields.EMPTY_FIELDS);
    generator = newTokenGenerator();
    regenerator =
        new PersonalAccessTokenRegenerator(tokenRepository, userRepository, generator, FIXED_CLOCK);
  }

  @Test
  void rotatesRsaUserPatToMlDsaWhilePreservingOriginalExpiryAndTokenIdentity() throws Exception {
    configure(rsaPair, "rsa-old");
    User alice = user("alice", "alice@example.com", false);
    long futureExpiryMs = NOW.plusSeconds(86400 * 7).toEpochMilli();
    String oldJwt = mintPat(alice, new Date(futureExpiryMs));
    UUID patId = UUID.randomUUID();
    PersonalAccessToken storedPat = pat(patId, "ci-token", alice.getId(), oldJwt, futureExpiryMs);

    configure(mlDsaPair, "mldsa-new");
    when(tokenRepository.findPageByType(
            eq(TokenType.PERSONAL_ACCESS_TOKEN.value()), eq(""), anyInt()))
        .thenReturn(List.of(storedPat));
    when(userRepository.get(any(), eq(alice.getId()), any(), eq(Include.NON_DELETED), anyBoolean()))
        .thenReturn(alice);
    when(tokenRepository.replacePersonalAccessToken(eq("alice"), eq(patId.toString()), any()))
        .thenReturn(true);

    List<TokenResult> results = regenerator.regenerateAll(Scope.STALE);

    assertEquals(1, results.size());
    assertEquals(Outcome.REGENERATED, results.getFirst().outcome());
    assertEquals("alice", results.getFirst().userName());
    assertEquals("ci-token", results.getFirst().tokenName());

    ArgumentCaptor<PersonalAccessToken> captor = ArgumentCaptor.forClass(PersonalAccessToken.class);
    verify(tokenRepository)
        .replacePersonalAccessToken(eq("alice"), eq(patId.toString()), captor.capture());
    PersonalAccessToken replaced = captor.getValue();
    assertNotNull(replaced.getToken());
    assertNotEquals(patId, replaced.getToken());
    assertEquals("ci-token", replaced.getTokenName());
    assertEquals(futureExpiryMs, replaced.getExpiryDate());

    DecodedJWT decoded = JWT.decode(replaced.getJwtToken());
    assertEquals("ML-DSA-65", decoded.getAlgorithm());
    assertEquals("mldsa-new", decoded.getKeyId());
    assertEquals(futureExpiryMs / 1000, decoded.getExpiresAt().toInstant().getEpochSecond());
    assertTrue(regenerator.isCurrent(replaced.getJwtToken()));
  }

  @Test
  void rotatesRsaPatToNewRsaKeyAndSupportsMlDsaRollbackToRsa() throws Exception {
    KeyPairGenerator rsaGen = KeyPairGenerator.getInstance("RSA");
    rsaGen.initialize(3072);
    KeyPair rsa3072Pair = rsaGen.generateKeyPair();

    configure(rsaPair, "rsa-2048");
    User alice = user("alice", "alice@example.com", false);
    long futureExpiryMs = NOW.plusSeconds(86400 * 30).toEpochMilli();
    UUID patId = UUID.randomUUID();
    PersonalAccessToken rsaPat =
        pat(
            patId,
            "rsa-pat",
            alice.getId(),
            mintPat(alice, new Date(futureExpiryMs)),
            futureExpiryMs);

    configure(rsa3072Pair, "rsa-3072");
    when(tokenRepository.findPageByType(
            eq(TokenType.PERSONAL_ACCESS_TOKEN.value()), eq(""), anyInt()))
        .thenReturn(List.of(rsaPat));
    when(userRepository.get(any(), eq(alice.getId()), any(), eq(Include.NON_DELETED), anyBoolean()))
        .thenReturn(alice);
    when(tokenRepository.replacePersonalAccessToken(eq("alice"), eq(patId.toString()), any()))
        .thenReturn(true);

    List<TokenResult> rsaUpgradeResults = regenerator.regenerateAll(Scope.STALE);
    assertEquals(Outcome.REGENERATED, rsaUpgradeResults.getFirst().outcome());

    ArgumentCaptor<PersonalAccessToken> captor = ArgumentCaptor.forClass(PersonalAccessToken.class);
    verify(tokenRepository)
        .replacePersonalAccessToken(eq("alice"), eq(patId.toString()), captor.capture());
    DecodedJWT upgraded = JWT.decode(captor.getValue().getJwtToken());
    assertEquals("RS256", upgraded.getAlgorithm());
    assertEquals("rsa-3072", upgraded.getKeyId());
    assertTrue(regenerator.isCurrent(captor.getValue().getJwtToken()));

    configure(mlDsaPair, "mldsa-65");
    PersonalAccessToken mlDsaPat =
        pat(
            patId,
            "rsa-pat",
            alice.getId(),
            mintPat(alice, new Date(futureExpiryMs)),
            futureExpiryMs);
    configure(rsa3072Pair, "rsa-3072");
    when(tokenRepository.findPageByType(
            eq(TokenType.PERSONAL_ACCESS_TOKEN.value()), eq(""), anyInt()))
        .thenReturn(List.of(mlDsaPat));

    List<TokenResult> rollbackResults = regenerator.regenerateAll(Scope.STALE);
    assertEquals(Outcome.REGENERATED, rollbackResults.getFirst().outcome());

    ArgumentCaptor<PersonalAccessToken> allCaptor =
        ArgumentCaptor.forClass(PersonalAccessToken.class);
    verify(tokenRepository, times(2))
        .replacePersonalAccessToken(eq("alice"), eq(patId.toString()), allCaptor.capture());
    PersonalAccessToken rolledBack = allCaptor.getAllValues().get(1);
    assertNotEquals(patId, rolledBack.getToken());
    DecodedJWT rolledBackJwt = JWT.decode(rolledBack.getJwtToken());
    assertEquals("RS256", rolledBackJwt.getAlgorithm());
    assertEquals("rsa-3072", rolledBackJwt.getKeyId());
    assertTrue(regenerator.isCurrent(rolledBack.getJwtToken()));
  }

  @Test
  void skipsPatExpiringWithinCurrentSecond() throws Exception {
    configure(mlDsaPair, "mldsa-key");
    User alice = user("alice", "alice@example.com", false);
    long subSecondExpiryMs = NOW.toEpochMilli() + 500;
    PersonalAccessToken almostExpired =
        pat(UUID.randomUUID(), "expiring-now", alice.getId(), "old", subSecondExpiryMs);
    when(tokenRepository.findPageByType(
            eq(TokenType.PERSONAL_ACCESS_TOKEN.value()), eq(""), anyInt()))
        .thenReturn(List.of(almostExpired));
    when(userRepository.get(any(), eq(alice.getId()), any(), eq(Include.NON_DELETED), anyBoolean()))
        .thenReturn(alice);

    List<TokenResult> results = regenerator.regenerateAll(Scope.ALL);

    assertEquals(1, results.size());
    assertEquals(Outcome.SKIPPED, results.getFirst().outcome());
    assertEquals(PersonalAccessTokenRegenerator.TOKEN_EXPIRED, results.getFirst().detail());
    verify(tokenRepository, never()).replacePersonalAccessToken(any(), any(), any());
  }

  @Test
  void multiPageRotationRotatesEachOriginalPatOnceWithoutReRotatingReplacementRows()
      throws Exception {
    final int totalOriginalPats = PersonalAccessTokenRegenerator.PAGE_SIZE + 5;
    configure(rsaPair, "rsa-old");
    final User alice = user("alice", "alice@example.com", false);
    final NavigableMap<String, PersonalAccessToken> table = new TreeMap<>();
    final Set<UUID> originalIds = new HashSet<>();
    final Set<String> expectedNames = new HashSet<>();
    seedOriginalPats(alice, totalOriginalPats, table, originalIds, expectedNames);

    configure(mlDsaPair, "mldsa-new");
    final AtomicInteger replaceCalls = new AtomicInteger(0);
    final AtomicInteger pageCalls = new AtomicInteger(0);
    wirePaginatedRepository(alice, table, pageCalls, replaceCalls);
    final PersonalAccessTokenRegenerator paginatedRegenerator = newRegeneratorWithSplitCursorIds();

    final List<TokenResult> results = paginatedRegenerator.regenerateAll(Scope.ALL);

    assertAllOriginalPatsRotatedOnce(
        totalOriginalPats,
        pageCalls.get(),
        replaceCalls.get(),
        results,
        table,
        originalIds,
        expectedNames,
        paginatedRegenerator);
  }

  private void seedOriginalPats(
      final User owner,
      final int count,
      final NavigableMap<String, PersonalAccessToken> table,
      final Set<UUID> originalIds,
      final Set<String> expectedNames) {
    final long futureExpiryMs = NOW.plusSeconds(86400 * 7).toEpochMilli();
    for (int i = 1; i <= count; i++) {
      // Originals live in the middle prefix "5000..." so replacements can land strictly before
      // ("1000...") or strictly after ("f000...") the page-1 cursor.
      final UUID originalId = UUID.fromString(String.format("50000000-0000-0000-0000-%012d", i));
      final String name = "pat-" + i;
      originalIds.add(originalId);
      expectedNames.add(name);
      table.put(
          originalId.toString(),
          pat(
              originalId,
              name,
              owner.getId(),
              mintPat(owner, new Date(futureExpiryMs)),
              futureExpiryMs));
    }
  }

  private void wirePaginatedRepository(
      final User owner,
      final NavigableMap<String, PersonalAccessToken> table,
      final AtomicInteger pageCalls,
      final AtomicInteger replaceCalls) {
    when(userRepository.get(any(), eq(owner.getId()), any(), eq(Include.NON_DELETED), anyBoolean()))
        .thenReturn(owner);
    when(tokenRepository.findPageByType(
            eq(TokenType.PERSONAL_ACCESS_TOKEN.value()), anyString(), anyInt()))
        .thenAnswer(
            invocation -> {
              pageCalls.incrementAndGet();
              final String after = invocation.getArgument(1);
              final int limit = invocation.getArgument(2);
              return table.tailMap(after, false).values().stream()
                  .limit(limit)
                  .map(TokenInterface.class::cast)
                  .toList();
            });
    when(tokenRepository.replacePersonalAccessToken(eq(owner.getName()), anyString(), any()))
        .thenAnswer(
            invocation -> {
              replaceCalls.incrementAndGet();
              final String oldId = invocation.getArgument(1);
              final PersonalAccessToken replacement = invocation.getArgument(2);
              final PersonalAccessToken removed = table.remove(oldId);
              final boolean updated = removed != null;
              if (updated) {
                table.put(replacement.getToken().toString(), replacement);
              }
              return updated;
            });
  }

  private PersonalAccessTokenRegenerator newRegeneratorWithSplitCursorIds() {
    final AtomicInteger replacementSeq = new AtomicInteger(0);
    final PersonalAccessTokenRegenerator.SigningContext context =
        new PersonalAccessTokenRegenerator.SigningContext(
            generator,
            FIXED_CLOCK,
            () -> {
              final int seq = replacementSeq.incrementAndGet();
              // Even replacements sort after the page-1 cursor ("f000...") and appear on later
              // pages; odd replacements sort before ("1000...").
              final String prefix = (seq % 2 == 0) ? "f0000000" : "10000000";
              return UUID.fromString(String.format("%s-0000-0000-0000-%012d", prefix, seq));
            });
    return new PersonalAccessTokenRegenerator(tokenRepository, userRepository, context);
  }

  private static void assertAllOriginalPatsRotatedOnce(
      final int expectedCount,
      final int pageCalls,
      final int replaceCalls,
      final List<TokenResult> results,
      final NavigableMap<String, PersonalAccessToken> table,
      final Set<UUID> originalIds,
      final Set<String> expectedNames,
      final PersonalAccessTokenRegenerator regenerator) {
    assertTrue(pageCalls >= 2, "must traverse multiple keyset pages");
    assertEquals(expectedCount, results.size(), "each original PAT appears once in results");
    assertEquals(
        expectedCount, replaceCalls, "replacement rows must never be rotated a second time");
    assertTrue(results.stream().allMatch(r -> r.outcome() == Outcome.REGENERATED));
    assertEquals(expectedCount, table.size());
    final Set<String> finalNames = new HashSet<>();
    for (final PersonalAccessToken finalPat : table.values()) {
      assertTrue(!originalIds.contains(finalPat.getToken()), "all original row UUIDs replaced");
      assertTrue(regenerator.isCurrent(finalPat.getJwtToken()));
      assertEquals(
          MlDsaJwtAlgorithm.Variant.ML_DSA_65.jwsName(),
          JWT.decode(finalPat.getJwtToken()).getAlgorithm());
      finalNames.add(finalPat.getTokenName());
    }
    assertEquals(expectedNames, finalNames);
  }

  @Test
  void preservesUnlimitedPatExpiryAndHonorsSkipCurrent() throws Exception {
    configure(mlDsaPair, "mldsa-current");
    User bob = user("bob", "bob@example.com", false);
    String currentJwt = mintPat(bob, null);
    UUID patId = UUID.randomUUID();
    PersonalAccessToken currentPat = pat(patId, "unlimited-pat", bob.getId(), currentJwt, null);

    when(tokenRepository.findPageByType(
            eq(TokenType.PERSONAL_ACCESS_TOKEN.value()), eq(""), anyInt()))
        .thenReturn(List.of(currentPat));
    when(userRepository.get(any(), eq(bob.getId()), any(), eq(Include.NON_DELETED), anyBoolean()))
        .thenReturn(bob);

    List<TokenResult> staleRun = regenerator.regenerateAll(Scope.STALE);
    assertEquals(Outcome.ALREADY_CURRENT, staleRun.getFirst().outcome());
    verify(tokenRepository, never()).replacePersonalAccessToken(any(), any(), any());

    when(tokenRepository.replacePersonalAccessToken(eq("bob"), eq(patId.toString()), any()))
        .thenReturn(true);
    List<TokenResult> allRun = regenerator.regenerateAll(Scope.ALL);
    assertEquals(Outcome.REGENERATED, allRun.getFirst().outcome());

    ArgumentCaptor<PersonalAccessToken> captor = ArgumentCaptor.forClass(PersonalAccessToken.class);
    verify(tokenRepository)
        .replacePersonalAccessToken(eq("bob"), eq(patId.toString()), captor.capture());
    assertNull(captor.getValue().getExpiryDate());
    assertNull(JWT.decode(captor.getValue().getJwtToken()).getExpiresAt());
  }

  @Test
  void skipsExpiredTokensDeletedUsersAndBots() throws Exception {
    configure(mlDsaPair, "mldsa-key");
    User active = user("alice", "alice@example.com", false);
    User bot = user("ingestion-bot", "bot@example.com", true);
    UUID missingUserId = UUID.randomUUID();

    PersonalAccessToken expiredPat =
        pat(
            UUID.randomUUID(),
            "expired",
            active.getId(),
            "old",
            NOW.minusSeconds(60).toEpochMilli());
    PersonalAccessToken botPat =
        pat(UUID.randomUUID(), "bot-pat", bot.getId(), "old", NOW.plusSeconds(3600).toEpochMilli());
    PersonalAccessToken deletedUserPat =
        pat(
            UUID.randomUUID(),
            "orphan",
            missingUserId,
            "old",
            NOW.plusSeconds(3600).toEpochMilli());

    when(tokenRepository.findPageByType(
            eq(TokenType.PERSONAL_ACCESS_TOKEN.value()), eq(""), anyInt()))
        .thenReturn(List.of(expiredPat, botPat, deletedUserPat));
    when(userRepository.get(
            any(), eq(active.getId()), any(), eq(Include.NON_DELETED), anyBoolean()))
        .thenReturn(active);
    when(userRepository.get(any(), eq(bot.getId()), any(), eq(Include.NON_DELETED), anyBoolean()))
        .thenReturn(bot);
    when(userRepository.get(any(), eq(missingUserId), any(), eq(Include.NON_DELETED), anyBoolean()))
        .thenThrow(new EntityNotFoundException("not found"));

    List<TokenResult> results = regenerator.regenerateAll(Scope.ALL);

    assertEquals(3, results.size());
    assertEquals(Outcome.SKIPPED, results.get(0).outcome());
    assertEquals(PersonalAccessTokenRegenerator.TOKEN_EXPIRED, results.get(0).detail());
    assertEquals(Outcome.SKIPPED, results.get(1).outcome());
    assertEquals(PersonalAccessTokenRegenerator.BOT_USER, results.get(1).detail());
    assertEquals(Outcome.SKIPPED, results.get(2).outcome());
    assertEquals(PersonalAccessTokenRegenerator.USER_NOT_FOUND, results.get(2).detail());
    verify(tokenRepository, never()).replacePersonalAccessToken(any(), any(), any());
  }

  @Test
  void rejectsMismatchedKeyPairWithoutWriting() throws Exception {
    KeyPair otherMlDsa = MlDsaJwtSigningTest.generateMlDsaKeyPair(Variant.ML_DSA_65);
    Path priv =
        Files.write(dir.resolve("mismatched.priv.der"), mlDsaPair.getPrivate().getEncoded());
    Path pub = Files.write(dir.resolve("mismatched.pub.der"), otherMlDsa.getPublic().getEncoded());
    generator.init(
        new AuthenticationConfiguration(),
        new JWTTokenConfiguration()
            .withPrivateKeyFilePath(priv.toString())
            .withPublicKeyFilePath(pub.toString())
            .withJwtissuer("open-metadata.org")
            .withKeyId("mismatched-kid"));

    User alice = user("alice", "alice@example.com", false);
    PersonalAccessToken storedPat =
        pat(
            UUID.randomUUID(),
            "my-pat",
            alice.getId(),
            "old",
            NOW.plusSeconds(3600).toEpochMilli());
    when(tokenRepository.findPageByType(
            eq(TokenType.PERSONAL_ACCESS_TOKEN.value()), eq(""), anyInt()))
        .thenReturn(List.of(storedPat));
    when(userRepository.get(any(), eq(alice.getId()), any(), eq(Include.NON_DELETED), anyBoolean()))
        .thenReturn(alice);

    List<TokenResult> results = regenerator.regenerateAll(Scope.ALL);

    assertEquals(1, results.size());
    assertEquals(Outcome.FAILED, results.getFirst().outcome());
    assertEquals(PersonalAccessTokenRegenerator.KEY_PAIR_MISMATCH, results.getFirst().detail());
    verify(tokenRepository, never()).replacePersonalAccessToken(any(), any(), any());
  }

  private void configure(KeyPair pair, String kid) throws Exception {
    Path priv = Files.write(dir.resolve(kid + ".priv.der"), pair.getPrivate().getEncoded());
    Path pub = Files.write(dir.resolve(kid + ".pub.der"), pair.getPublic().getEncoded());
    generator.init(
        new AuthenticationConfiguration(),
        new JWTTokenConfiguration()
            .withPrivateKeyFilePath(priv.toString())
            .withPublicKeyFilePath(pub.toString())
            .withJwtissuer("open-metadata.org")
            .withKeyId(kid));
  }

  private String mintPat(User user, Date expires) {
    return generator
        .getJwtAuthMechanism(
            user.getName(),
            Set.of(),
            false,
            user.getEmail(),
            false,
            ServiceTokenType.PERSONAL_ACCESS,
            expires,
            null)
        .getJWTToken();
  }

  private static User user(String name, String email, boolean isBot) {
    return new User().withId(UUID.randomUUID()).withName(name).withEmail(email).withIsBot(isBot);
  }

  private static PersonalAccessToken pat(
      UUID tokenId, String name, UUID userId, String jwt, Long expiryDate) {
    PersonalAccessToken pat = new PersonalAccessToken();
    pat.setToken(tokenId);
    pat.setTokenName(name);
    pat.setUserId(userId);
    pat.setTokenType(TokenType.PERSONAL_ACCESS_TOKEN);
    pat.setJwtToken(jwt);
    pat.setExpiryDate(expiryDate);
    return pat;
  }

  private static JWTTokenGenerator newTokenGenerator() throws Exception {
    Constructor<JWTTokenGenerator> constructor = JWTTokenGenerator.class.getDeclaredConstructor();
    constructor.setAccessible(true);
    return constructor.newInstance();
  }
}
