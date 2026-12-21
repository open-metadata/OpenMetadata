package org.openmetadata.service.apps;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.openmetadata.service.secrets.masker.PasswordEntityMasker.PASSWORD_MASK;

import jakarta.ws.rs.BadRequestException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.search.SearchRepository;

class AppConfigurationSecretsTest {
  private static final String TEST_FERNET_KEY = "GhtAEzEb5WD6bTLvwa24JA6ePHxfVLDjb8X4hMShmVY=";

  /** An app that keeps every {@code password} of its configuration encrypted, at any depth. */
  public static class PasswordApp extends AbstractNativeApplication {
    public PasswordApp(CollectionDAO collectionDAO, SearchRepository searchRepository) {
      super(collectionDAO, searchRepository);
    }

    @Override
    protected Map<String, Object> encryptConfiguration(Map<String, Object> appConfig) {
      Map<String, Object> result = new LinkedHashMap<>();
      appConfig.forEach((key, value) -> result.put(key, encrypted(key, value)));
      return result;
    }

    @SuppressWarnings("unchecked")
    private Object encrypted(String key, Object value) {
      if (value instanceof Map<?, ?> map) {
        return encryptConfiguration((Map<String, Object>) map);
      }
      if (value instanceof List<?> list) {
        return list.stream().map(item -> encrypted(key, item)).toList();
      }
      return value instanceof String text && "password".equals(key)
          ? Fernet.getInstance().encryptIfApplies(text)
          : value;
    }
  }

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
        JsonUtils.getMap(AppConfigurationSecrets.masked(app).getAppConfiguration());

    assertEquals("db.example.com", masked.get("host"));
    assertEquals(PASSWORD_MASK, masked.get("password"));
    assertEquals(Map.of("password", PASSWORD_MASK), masked.get("auth"));
    assertEquals(
        List.of(Map.of("host", "replica", "password", PASSWORD_MASK)), masked.get("replicas"));
  }

  @Test
  void anEncryptedValueIsMaskedEvenWhenTheAppClassCannotBeLoaded() {
    App app =
        app(Map.of("token", encrypt("secret"), "channel", "general"))
            .withClassName("org.example.MissingApp");

    Map<String, Object> masked =
        JsonUtils.getMap(AppConfigurationSecrets.masked(app).getAppConfiguration());

    assertEquals(Map.of("token", PASSWORD_MASK, "channel", "general"), masked);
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
    App typedAgain = app(Map.of("host", "elsewhere", "password", "secret"));
    App maskSentBack = app(Map.of("host", "elsewhere", "password", PASSWORD_MASK));
    AppConfigurationSecrets.restoreMasked(typedAgain, stored);
    AppConfigurationSecrets.restoreMasked(maskSentBack, stored);

    assertDoesNotThrow(
        () -> AppConfigurationSecrets.requireSecretsReenteredOnChange(typedAgain, stored));
    assertThrows(
        BadRequestException.class,
        () -> AppConfigurationSecrets.requireSecretsReenteredOnChange(maskSentBack, stored));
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
        JsonUtils.getMap(AppConfigurationSecrets.masked(stored).getAppConfiguration()));
  }

  private static App app(Map<String, Object> config) {
    return new App()
        .withName("passwordApp")
        .withClassName(PasswordApp.class.getName())
        .withAppConfiguration(JsonUtils.deepCopy(config, Map.class));
  }

  private static String encrypt(String value) {
    return Fernet.getInstance().encrypt(value);
  }
}
