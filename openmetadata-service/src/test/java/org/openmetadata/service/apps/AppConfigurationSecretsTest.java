package org.openmetadata.service.apps;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.secrets.masker.PasswordEntityMasker.PASSWORD_MASK;

import jakarta.json.Json;
import jakarta.json.JsonPatchBuilder;
import jakarta.ws.rs.BadRequestException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.services.connections.metadata.OpenMetadataConnection;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.resources.apps.PasswordTestApp;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.security.Authorizer;

class AppConfigurationSecretsTest {
  private static final String TEST_FERNET_KEY = "GhtAEzEb5WD6bTLvwa24JA6ePHxfVLDjb8X4hMShmVY=";

  @BeforeEach
  void setUp() {
    Fernet.getInstance().setFernetKey(TEST_FERNET_KEY);
  }

  @AfterEach
  void tearDown() {
    Fernet.getInstance().setFernetKey((String) null);
  }

  @Test
  void peopleReadEachValueTheAppEncryptsAsTheMask() {
    App app =
        app(
            Map.of(
                "host",
                "db.example.com",
                "password",
                "stored-before-encryption",
                "auth",
                Map.of("password", encrypt("nested-secret")),
                "replicas",
                List.of(Map.of("host", "replica", "password", encrypt("replica-secret")))));

    Map<String, Object> masked =
        JsonUtils.getMap(AppConfigurationSecrets.asPerson(app).getAppConfiguration());

    assertEquals("db.example.com", masked.get("host"));
    assertEquals(PASSWORD_MASK, masked.get("password"));
    assertEquals(Map.of("password", PASSWORD_MASK), masked.get("auth"));
    assertEquals(
        List.of(Map.of("host", "replica", "password", PASSWORD_MASK)), masked.get("replicas"));
  }

  /** An app that cannot say which values it encrypts is read with every string masked. */
  @ParameterizedTest(name = "{0}")
  @MethodSource("appsThatCannotEncrypt")
  void everyStringIsMaskedWhenTheAppCannotSayWhatItEncrypts(String name, String className) {
    App app =
        app(Map.of("token", encrypt("secret"), "channel", "general", "batchSize", 100))
            .withClassName(className);

    Map<String, Object> masked =
        JsonUtils.getMap(AppConfigurationSecrets.asPerson(app).getAppConfiguration());

    assertEquals(
        Map.of("token", PASSWORD_MASK, "channel", PASSWORD_MASK, "batchSize", 100), masked);
  }

  static Stream<Arguments> appsThatCannotEncrypt() {
    return Stream.of(
        Arguments.of("its class cannot be loaded", "org.example.MissingApp"),
        Arguments.of("its construction throws", UnbuildableApp.class.getName()),
        Arguments.of("its encryption throws", FailingEncryptionApp.class.getName()));
  }

  /**
   * Every value of an app that cannot be built reads as the mask, so a caller who cannot read stored
   * secrets saves a change by entering every value again; an unchanged save, or an admin's, keeps
   * the stored values.
   */
  @Test
  void anAppThatCannotBeBuiltIsSavedWithEveryValueEnteredAgain() {
    App stored =
        app(Map.of("host", "db", "password", encrypt("secret"))).withClassName("org.example.Gone");
    Map<String, Object> retyped = Map.of("host", "elsewhere", "password", "secret");

    assertEquals(Map.of("host", PASSWORD_MASK, "password", PASSWORD_MASK), maskedConfig(stored));
    assertThrows(
        BadRequestException.class,
        () -> savedByEditor(stored, config -> with(config, "host", "elsewhere")));
    assertEquals(retyped, savedByEditor(stored, config -> retyped));
    assertEquals(
        JsonUtils.getMap(stored.getAppConfiguration()), savedByEditor(stored, config -> config));
    assertEquals(
        with(JsonUtils.getMap(stored.getAppConfiguration()), "host", "elsewhere"),
        savedByAdmin(stored, config -> with(config, "host", "elsewhere")));
  }

  public static class UnbuildableApp extends AbstractNativeApplication {
    public UnbuildableApp(CollectionDAO collectionDAO, SearchRepository searchRepository) {
      super(collectionDAO, searchRepository);
      throw new IllegalStateException("cannot be built");
    }
  }

  public static class FailingEncryptionApp extends AbstractNativeApplication {
    public FailingEncryptionApp(CollectionDAO collectionDAO, SearchRepository searchRepository) {
      super(collectionDAO, searchRepository);
    }

    @Override
    public Map<String, Object> encryptConfiguration(Map<String, Object> appConfig) {
      throw new IllegalStateException("cannot encrypt");
    }
  }

  @Test
  void aPersonIsShownTheSecretsMaskedAndABotAsStoredNeitherWithTheRuntimeValues() {
    String secret = encrypt("secret");

    App person = AppConfigurationSecrets.view(caller(true), null, appWithRuntimeValues(secret));
    App bot = AppConfigurationSecrets.view(caller(false), null, appWithRuntimeValues(secret));

    assertEquals(
        Map.of("host", "db", "password", PASSWORD_MASK),
        JsonUtils.getMap(person.getAppConfiguration()));
    assertEquals(
        Map.of("host", "db", "password", secret), JsonUtils.getMap(bot.getAppConfiguration()));
    for (App shown : List.of(person, bot)) {
      assertNull(shown.getOpenMetadataServerConnection());
      assertNull(shown.getPrivateConfiguration());
    }
  }

  @Test
  void aPatchThatCopiesMovesOrTestsASecretReadsIt() {
    String secret = encrypt("secret");
    App stored = app(Map.of("host", "db", "password", secret));

    assertTrue(readsSecret(stored, patch().copy("/description", "/appConfiguration/password")));
    assertTrue(readsSecret(stored, patch().move("/description", "/appConfiguration/password")));
    assertTrue(readsSecret(stored, patch().test("/appConfiguration/password", PASSWORD_MASK)));
    assertTrue(readsSecret(stored, patch().test("/appConfiguration/password", secret)));
  }

  @Test
  void aPatchOfOtherValuesOrOfASecretAtItsOwnPathReadsNoSecret() {
    App stored = app(Map.of("host", "db", "password", encrypt("secret")));

    assertFalse(readsSecret(stored, patch().replace("/appConfiguration/password", "rotated")));
    assertFalse(readsSecret(stored, patch().replace("/appConfiguration/password", PASSWORD_MASK)));
    assertFalse(readsSecret(stored, patch().replace("/appConfiguration/host", "elsewhere")));
    assertFalse(readsSecret(stored, patch().copy("/description", "/appConfiguration/host")));
    assertFalse(readsSecret(stored, patch().add("/description", "a description")));
  }

  private static boolean readsSecret(App stored, JsonPatchBuilder patch) {
    return AppConfigurationSecrets.readsSecret(stored, patch.build());
  }

  private static JsonPatchBuilder patch() {
    return Json.createPatchBuilder();
  }

  private static Authorizer caller(boolean masked) {
    Authorizer authorizer = mock(Authorizer.class);
    when(authorizer.shouldMaskPasswords(null)).thenReturn(masked);
    return authorizer;
  }

  private static App appWithRuntimeValues(String secret) {
    return app(Map.of("host", "db", "password", secret))
        .withOpenMetadataServerConnection(new OpenMetadataConnection())
        .withPrivateConfiguration(Map.of("token", "runtime"));
  }

  @Test
  void aMaskSentBackKeepsTheStoredSecret() {
    String stored = encrypt("secret");
    App storedApp = app(Map.of("host", "db", "auth", Map.of("password", stored)));
    App incoming = app(Map.of("host", "db", "auth", Map.of("password", PASSWORD_MASK)));

    AppConfigurationSecrets.restoreMasked(incoming, storedApp);

    assertEquals(
        Map.of("host", "db", "auth", Map.of("password", stored)),
        JsonUtils.getMap(incoming.getAppConfiguration()));
  }

  @Test
  void aMaskWithNoStoredSecretIsRefused() {
    App incoming = app(Map.of("password", PASSWORD_MASK));
    App storedWithoutSecret = app(Map.of("host", "db"));

    assertThrows(
        BadRequestException.class, () -> AppConfigurationSecrets.restoreMasked(incoming, null));
    assertThrows(
        BadRequestException.class,
        () -> AppConfigurationSecrets.restoreMasked(incoming, storedWithoutSecret));
  }

  @Test
  void changingTheConfigurationWhileKeepingTheStoredSecretAsksForItAgain() {
    String secret = encrypt("secret");
    App stored = app(Map.of("host", "db", "password", secret));

    BadRequestException refused =
        assertThrows(
            BadRequestException.class,
            () ->
                AppConfigurationSecrets.requireSecretsReenteredOnChange(
                    app(Map.of("host", "elsewhere", "password", secret)), stored));
    assertEquals(AppConfigurationSecrets.SECRETS_REQUIRED, refused.getMessage());
  }

  @Test
  void aChangeWithTheSecretEnteredAgainOrNoChangeIsAccepted() {
    App stored = app(Map.of("host", "db", "password", encrypt("secret")));

    assertDoesNotThrow(
        () ->
            AppConfigurationSecrets.requireSecretsReenteredOnChange(
                app(Map.of("host", "elsewhere", "password", "entered-again")), stored));
    assertDoesNotThrow(
        () ->
            AppConfigurationSecrets.requireSecretsReenteredOnChange(
                app(Map.of("host", "db", "password", encrypt("secret"))), stored));
    assertDoesNotThrow(
        () ->
            AppConfigurationSecrets.requireSecretsReenteredOnChange(
                app(Map.of("host", "db", "password", "rotated")), stored));
  }

  /** Typing the stored secret again is entering it, as the refusal asks; sending the mask is not. */
  @Test
  void aChangeIsAcceptedWithTheStoredSecretTypedAgainButNotWithTheMaskSentBack() {
    App stored = app(Map.of("host", "db", "password", encrypt("secret")));

    assertDoesNotThrow(
        () ->
            AppConfigurationSecrets.requireSecretsReenteredOnChange(
                app(Map.of("host", "elsewhere", "password", "secret")), stored));
    assertThrows(
        BadRequestException.class,
        () ->
            AppConfigurationSecrets.requireSecretsReenteredOnChange(
                app(Map.of("host", "elsewhere", "password", PASSWORD_MASK)), stored));
  }

  /**
   * A row stored before the app encrypted its secrets holds the plaintext. People still read it
   * masked, and typing that same text again with a change is entering it, not keeping it.
   */
  @Test
  void aSecretStoredInPlaintextTypedAgainWithAChangeIsAccepted() {
    App stored = app(Map.of("host", "db", "password", "secret"));

    assertEquals(PASSWORD_MASK, maskedConfig(stored).get("password"));
    assertEquals(
        Map.of("host", "elsewhere", "password", "secret"),
        savedByEditor(stored, config -> with(config, "host", "elsewhere", "password", "secret")));
    assertThrows(
        BadRequestException.class,
        () -> savedByEditor(stored, config -> with(config, "host", "elsewhere")));
    assertEquals(Map.of("host", "db", "password", "secret"), savedByEditor(stored, c -> c));
  }

  /**
   * Every save a person can make from the configuration as read, secrets masked: what a caller
   * who cannot read stored secrets (neither admin nor bot) gets, and what an admin gets.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("saves")
  void aSaveFromTheMaskedConfiguration(
      String name, UnaryOperator<Map<String, Object>> edit, Outcome editor, Outcome admin) {
    App stored = app(storedConfig());
    Map<String, Object> expected = edit.apply(plaintextConfig());

    assertOutcome(editor, expected, () -> savedByEditor(stored, edit));
    assertOutcome(admin, expected, () -> savedByAdmin(stored, edit));
  }

  enum Outcome {
    SAVED,
    SECRETS_REQUIRED,
    NO_STORED_SECRET
  }

  static Stream<Arguments> saves() {
    return Stream.of(
        save("no change, every secret masked", c -> c, Outcome.SAVED),
        save("keys in another order", AppConfigurationSecretsTest::reversed, Outcome.SAVED),
        save("host changed, secrets masked", c -> with(c, "host", "h2"), Outcome.SECRETS_REQUIRED),
        save(
            "host changed, one of three secrets typed again",
            c -> with(c, "host", "h2", "password", "s1"),
            Outcome.SECRETS_REQUIRED),
        save(
            "host changed, every secret typed again",
            c -> retypedAll(with(c, "host", "h2"), "s1", "s2", "s3"),
            Outcome.SAVED),
        save(
            "host changed, every secret new",
            c -> retypedAll(with(c, "host", "h2"), "n1", "n2", "n3"),
            Outcome.SAVED),
        save("only a secret changed", c -> with(c, "password", "n1"), Outcome.SAVED),
        save(
            "only a nested secret changed",
            c -> with(c, "auth", Map.of("password", "n2")),
            Outcome.SAVED),
        save(
            "a secret in a list changed",
            c -> with(c, "replicas", List.of(Map.of("host", "r1", "password", "n3"))),
            Outcome.SAVED),
        save("a secret cleared", c -> with(c, "password", ""), Outcome.SECRETS_REQUIRED),
        save("a secret removed", c -> without(c, "password"), Outcome.SECRETS_REQUIRED),
        save(
            "a host in a list changed, its secret masked",
            c -> with(c, "replicas", List.of(Map.of("host", "r2", "password", replicaPassword(c)))),
            Outcome.SECRETS_REQUIRED),
        save(
            "a new secret where none was stored",
            c -> with(c, "extra", Map.of("password", "n4")),
            Outcome.SECRETS_REQUIRED),
        Arguments.of(
            "the mask where no secret was stored",
            (UnaryOperator<Map<String, Object>>)
                c -> with(c, "extra", Map.of("password", PASSWORD_MASK)),
            Outcome.NO_STORED_SECRET,
            Outcome.NO_STORED_SECRET));
  }

  private static Arguments save(
      String name, UnaryOperator<Map<String, Object>> edit, Outcome editor) {
    return Arguments.of(name, edit, editor, Outcome.SAVED);
  }

  private static void assertOutcome(
      Outcome outcome, Map<String, Object> expected, ThrowingSave save) {
    switch (outcome) {
      case SAVED -> assertEquals(expected, decrypted(assertDoesNotThrow(save::run)));
      case SECRETS_REQUIRED -> assertEquals(
          AppConfigurationSecrets.SECRETS_REQUIRED,
          assertThrows(BadRequestException.class, save::run).getMessage());
      case NO_STORED_SECRET -> assertEquals(
          AppConfigurationSecrets.NO_STORED_SECRET,
          assertThrows(BadRequestException.class, save::run).getMessage());
    }
  }

  @FunctionalInterface
  private interface ThrowingSave {
    Map<String, Object> run();
  }

  /** A PUT from a caller who cannot read the stored secrets, as {@code AppResource} handles it. */
  private static Map<String, Object> savedByEditor(
      App stored, UnaryOperator<Map<String, Object>> edit) {
    App incoming = app(edit.apply(maskedConfig(stored))).withClassName(stored.getClassName());
    AppConfigurationSecrets.requireSecretsReenteredOnChange(incoming, stored);
    AppConfigurationSecrets.restoreMasked(incoming, stored);
    return JsonUtils.getMap(incoming.getAppConfiguration());
  }

  private static Map<String, Object> savedByAdmin(
      App stored, UnaryOperator<Map<String, Object>> edit) {
    App incoming = app(edit.apply(maskedConfig(stored))).withClassName(stored.getClassName());
    AppConfigurationSecrets.restoreMasked(incoming, stored);
    return JsonUtils.getMap(incoming.getAppConfiguration());
  }

  private static Map<String, Object> maskedConfig(App stored) {
    return JsonUtils.getMap(
        AppConfigurationSecrets.asPerson(JsonUtils.deepCopy(stored, App.class))
            .getAppConfiguration());
  }

  private static Map<String, Object> plaintextConfig() {
    Map<String, Object> config = new LinkedHashMap<>();
    config.put("host", "h1");
    config.put("password", "s1");
    config.put("auth", Map.of("password", "s2"));
    config.put("replicas", List.of(Map.of("host", "r1", "password", "s3")));
    return config;
  }

  private static Map<String, Object> storedConfig() {
    return encryptedPasswords(plaintextConfig());
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> encryptedPasswords(Map<String, Object> config) {
    Map<String, Object> result = new LinkedHashMap<>();
    config.forEach(
        (key, value) ->
            result.put(
                key,
                switch (value) {
                  case Map<?, ?> map -> encryptedPasswords((Map<String, Object>) map);
                  case List<?> list -> list.stream()
                      .map(item -> encryptedPasswords((Map<String, Object>) item))
                      .toList();
                  default -> "password".equals(key) ? encrypt((String) value) : value;
                }));
    return result;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> decrypted(Map<String, Object> config) {
    Map<String, Object> result = new LinkedHashMap<>();
    config.forEach(
        (key, value) ->
            result.put(
                key,
                switch (value) {
                  case Map<?, ?> map -> decrypted((Map<String, Object>) map);
                  case List<?> list -> list.stream()
                      .map(item -> decrypted((Map<String, Object>) item))
                      .toList();
                  case String text -> Fernet.getInstance().decryptIfApplies(text);
                  default -> value;
                }));
    return result;
  }

  /** The replica's password as the caller read it: the mask, or the secret when unmasked. */
  @SuppressWarnings("unchecked")
  private static Object replicaPassword(Map<String, Object> config) {
    return ((List<Map<String, Object>>) config.get("replicas")).getFirst().get("password");
  }

  private static Map<String, Object> with(Map<String, Object> config, Object... entries) {
    Map<String, Object> result = new LinkedHashMap<>(config);
    for (int i = 0; i < entries.length; i += 2) {
      result.put((String) entries[i], entries[i + 1]);
    }
    return result;
  }

  private static Map<String, Object> without(Map<String, Object> config, String key) {
    Map<String, Object> result = new LinkedHashMap<>(config);
    result.remove(key);
    return result;
  }

  private static Map<String, Object> retypedAll(
      Map<String, Object> config, String password, String authPassword, String replicaPassword) {
    return with(
        config,
        "password",
        password,
        "auth",
        Map.of("password", authPassword),
        "replicas",
        List.of(Map.of("host", "r1", "password", replicaPassword)));
  }

  private static Map<String, Object> reversed(Map<String, Object> config) {
    List<String> keys = new ArrayList<>(config.keySet());
    Map<String, Object> result = new LinkedHashMap<>();
    for (int i = keys.size() - 1; i >= 0; i--) {
      result.put(keys.get(i), config.get(keys.get(i)));
    }
    return result;
  }

  @Test
  void aConfigurationWithoutSecretsCanChangeFreely() {
    App stored = app(Map.of("batchSize", 100));

    assertDoesNotThrow(
        () ->
            AppConfigurationSecrets.requireSecretsReenteredOnChange(
                app(Map.of("batchSize", 200)), stored));
    assertEquals(
        Map.of("batchSize", 100),
        JsonUtils.getMap(AppConfigurationSecrets.asPerson(stored).getAppConfiguration()));
  }

  private static App app(Map<String, Object> config) {
    return new App()
        .withName("passwordApp")
        .withClassName(PasswordTestApp.class.getName())
        .withAppConfiguration(JsonUtils.deepCopy(config, Map.class));
  }

  private static String encrypt(String value) {
    return Fernet.getInstance().encrypt(value);
  }
}
