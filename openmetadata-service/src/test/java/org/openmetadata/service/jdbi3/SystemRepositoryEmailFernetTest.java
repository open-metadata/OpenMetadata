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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.macasaet.fernet.IllegalTokenException;
import com.macasaet.fernet.Key;
import jakarta.json.Json;
import jakarta.ws.rs.core.Response;
import java.util.Base64;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.openmetadata.schema.configuration.ConfigSourceConfiguration;
import org.openmetadata.schema.configuration.ConfigSourceMode;
import org.openmetadata.schema.email.SmtpSettings;
import org.openmetadata.schema.settings.Settings;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.config.source.DeploymentConfig;
import org.openmetadata.service.config.source.DeploymentConfigReconciler;
import org.openmetadata.service.config.source.DeploymentSetting;
import org.openmetadata.service.config.source.DeploymentTemplate;
import org.openmetadata.service.config.source.DualSourceSetting;
import org.openmetadata.service.config.source.StoredSettingRow;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.jdbi3.SystemTokenDAOs.SystemDAO;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;
import org.slf4j.LoggerFactory;

/**
 * Exercises the Fernet encryption paths for {@code EMAIL_CONFIGURATION}, which the codebase already
 * guards for {@code AUTHENTICATION_CONFIGURATION} via {@code SettingsSecrets.rejectForeignEncryptedSecrets}
 * but had no equivalent of for email settings. A user-entered SMTP password that merely starts with
 * the prefix {@code fernet:} used to bypass encryption (stored as plaintext) and then brick every
 * later decrypt — silently disabling email on read and failing every save on write.
 */
class SystemRepositoryEmailFernetTest {
  private static final String EMAIL_SETTING_NAME = SettingsType.EMAIL_CONFIGURATION.value();
  private static final String PLAIN_PASSWORD = "s3cret-password";
  private static final String FERNET_PREFIXED = "fernet:rocks";
  private static final String CORRUPT_FERNET_TOKEN = "fernet:corrupt-garbage";
  private static final String ENCRYPTED_VALUE_ERROR = "encrypted value";
  private static final String CANNOT_BE_DECRYPTED_ERROR = "cannot be decrypted";

  private final SystemDAO systemDAO = mock(SystemDAO.class);
  private List<Key> originalKeys;
  private SystemRepository systemRepository;

  @BeforeEach
  void setup() {
    originalKeys = Fernet.getInstance().getCachedKeys();
    Fernet.getInstance().setFernetKey(Key.generateKey().serialise());
    systemRepository = repositoryWith(systemDAO);
  }

  private static SystemRepository repositoryWith(SystemDAO dao) {
    final CollectionDAO collection = mock(CollectionDAO.class);
    when(collection.systemDAO()).thenReturn(dao);
    // The constructor reads and registers with Entity. Limit both changes to construction.
    final CollectionDAO previousCollection = Entity.getCollectionDAO();
    final SystemRepository previousRepository = Entity.getSystemRepository();
    final SystemRepository repository;
    try {
      Entity.setCollectionDAO(collection);
      repository = new SystemRepository();
    } finally {
      Entity.setSystemRepository(previousRepository);
      Entity.setCollectionDAO(previousCollection);
    }
    return repository;
  }

  @AfterEach
  void tearDown() {
    Fernet.getInstance()
        .setFernetKey(
            originalKeys == null
                ? null
                : originalKeys.stream().map(Key::serialise).collect(Collectors.joining(",")));
  }

  @Test
  void encryptEmailSettingPassesThroughWhenNoKeyDefined() {
    Fernet.getInstance().setFernetKey((String) null);
    SmtpSettings settings = new SmtpSettings().withPassword(PLAIN_PASSWORD);

    SmtpSettings result = SystemRepository.encryptEmailSetting(settings);

    assertEquals(PLAIN_PASSWORD, result.getPassword());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void createOrUpdateRejectsFernetPrefixedEmailPassword(boolean validToken) {
    final String password =
        validToken ? Fernet.getInstance().encrypt(PLAIN_PASSWORD) : FERNET_PREFIXED;
    final Settings setting = emailSetting(password, "admin@example.com");

    BadRequestException ex =
        assertThrows(BadRequestException.class, () -> systemRepository.createOrUpdate(setting));

    assertTrue(ex.getMessage().contains(ENCRYPTED_VALUE_ERROR));
    verify(systemDAO, never()).insertSettings(anyString(), anyString());
  }

  @Test
  void createOrUpdateEncryptsAndPersistsNormalPassword() {
    Settings setting = emailSetting(PLAIN_PASSWORD, "admin@example.com");

    Response response = systemRepository.createOrUpdate(setting);

    assertEquals(Response.Status.CREATED.getStatusCode(), response.getStatus());
    ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
    verify(systemDAO).insertSettings(eq(EMAIL_SETTING_NAME), json.capture());
    SmtpSettings persisted = JsonUtils.readValue(json.getValue(), SmtpSettings.class);
    assertTrue(Fernet.isTokenized(persisted.getPassword()));
    assertEquals(PLAIN_PASSWORD, Fernet.getInstance().decrypt(persisted.getPassword()));
    Settings responseSettings = (Settings) response.getEntity();
    SmtpSettings responseConfig = (SmtpSettings) responseSettings.getConfigValue();
    assertEquals(PasswordEntityMasker.PASSWORD_MASK, responseConfig.getPassword());
  }

  @Test
  void patchSettingRejectsFernetPrefixedPassword() {
    withStoredEmailSetting(encryptedEmailJson(PLAIN_PASSWORD, "before@example.com"));

    BadRequestException ex =
        assertThrows(
            BadRequestException.class,
            () ->
                systemRepository.patchSetting(
                    EMAIL_SETTING_NAME,
                    Json.createPatchBuilder().replace("/password", FERNET_PREFIXED).build()));

    assertTrue(ex.getMessage().contains(ENCRYPTED_VALUE_ERROR));
    verify(systemDAO, never()).updateSettingsIfCurrent(anyString(), anyString(), anyString());
  }

  @Test
  void patchSettingPreservesMaskedPasswordAndRoundTrips() {
    String storedJson = encryptedEmailJson(PLAIN_PASSWORD, "before@example.com");
    when(systemDAO.getConfigJsonWithKey(EMAIL_SETTING_NAME)).thenReturn(storedJson);
    when(systemDAO.updateSettingsIfCurrent(eq(EMAIL_SETTING_NAME), eq(storedJson), anyString()))
        .thenReturn(1);

    Response response =
        systemRepository.patchSetting(
            EMAIL_SETTING_NAME,
            Json.createPatchBuilder().replace("/senderMail", "after@example.com").build());

    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
    verify(systemDAO)
        .updateSettingsIfCurrent(eq(EMAIL_SETTING_NAME), eq(storedJson), json.capture());
    SmtpSettings persisted =
        SystemRepository.decryptEmailSetting(
            JsonUtils.readValue(json.getValue(), SmtpSettings.class));
    assertEquals(PLAIN_PASSWORD, persisted.getPassword());
    assertEquals("after@example.com", persisted.getSenderMail());
    Settings responseSettings = (Settings) response.getEntity();
    SmtpSettings responseConfig = (SmtpSettings) responseSettings.getConfigValue();
    assertEquals(PasswordEntityMasker.PASSWORD_MASK, responseConfig.getPassword());
  }

  @Test
  void automaticDeploymentChangeLeavesCorruptSmtpSettingsAvailableForRepair() {
    final DeploymentConfig deployment =
        emailDeployment(ConfigSourceMode.AUTO, CORRUPT_FERNET_TOKEN, null);
    final DeploymentConfigReconciler reconciler =
        new DeploymentConfigReconciler(systemDAO, systemRepository, "2.0.0");
    final List<ILoggingEvent> errors =
        captureErrors(DeploymentConfigReconciler.class, () -> reconciler.reconcileAll(deployment));

    assertEquals(1, errors.size());
    final ILoggingEvent failure = errors.getFirst();
    assertTrue(failure.getFormattedMessage().contains(EMAIL_SETTING_NAME));
    assertEquals(BadRequestException.class.getName(), failure.getThrowableProxy().getClassName());
    verify(systemDAO, never())
        .updateSettingsWithSnapshotIfCurrent(anyString(), anyString(), anyString(), anyString());
    verify(systemDAO, never())
        .updateDeploymentSnapshotIfCurrent(anyString(), anyString(), any(), anyString());
  }

  @Test
  void envDeploymentRejectsInvalidSmtpPasswordBeforeWriting() {
    final DeploymentConfig deployment =
        emailDeployment(ConfigSourceMode.ENV, null, FERNET_PREFIXED);
    final DeploymentConfigReconciler reconciler =
        new DeploymentConfigReconciler(systemDAO, systemRepository, "2.0.0");
    final IllegalStateException failure =
        assertThrows(IllegalStateException.class, () -> reconciler.reconcileAll(deployment));
    assertInstanceOf(BadRequestException.class, failure.getCause());
    assertTrue(failure.getMessage().contains(EMAIL_SETTING_NAME));
    verify(systemDAO, never())
        .updateSettingsWithSnapshotIfCurrent(anyString(), anyString(), anyString(), anyString());
  }

  private DeploymentConfig emailDeployment(
      ConfigSourceMode mode, String storedPassword, String deploymentPassword) {
    final var stored = new SmtpSettings().withPassword(storedPassword);
    when(systemDAO.getStoredSettingRow(EMAIL_SETTING_NAME))
        .thenReturn(new StoredSettingRow(JsonUtils.pojoToJson(stored), null));
    final DeploymentTemplate template =
        DeploymentTemplate.parse(
            """
        email:
          serverPort: ${SMTP_SERVER_PORT:-25}
          password: ${SMTP_PASSWORD:-""}
        """,
            "/email");
    final var value = new SmtpSettings().withServerPort(587).withPassword(deploymentPassword);
    final var setting =
        new DeploymentSetting(DualSourceSetting.EMAIL, JsonUtils.valueToTree(value), template);
    return DeploymentConfig.of(List.of(setting), new ConfigSourceConfiguration().withEmail(mode));
  }

  private static String corruptPassword(boolean invalidTimestamp) {
    String password = CORRUPT_FERNET_TOKEN;
    if (invalidTimestamp) {
      final byte[] token =
          Base64.getUrlDecoder()
              .decode(
                  Fernet.getInstance()
                      .encrypt(PLAIN_PASSWORD)
                      .substring(Fernet.FERNET_PREFIX.length()));
      // An out-of-range timestamp fails before token validation.
      token[1] = 0x7f;
      password = Fernet.FERNET_PREFIX + Base64.getUrlEncoder().encodeToString(token);
    }
    return password;
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void preserveEmailSettingsFailsGracefullyWhenStoredPasswordIsCorruptAndMaskIsSent(
      boolean invalidTimestamp) {
    String corruptJson =
        JsonUtils.pojoToJson(
            new SmtpSettings()
                .withPassword(corruptPassword(invalidTimestamp))
                .withSenderMail("before@example.com"));
    when(systemDAO.getConfigJsonWithKey(EMAIL_SETTING_NAME)).thenReturn(corruptJson);

    BadRequestException ex =
        assertThrows(
            BadRequestException.class,
            () ->
                systemRepository.patchSetting(
                    EMAIL_SETTING_NAME,
                    Json.createPatchBuilder().replace("/senderMail", "after@example.com").build()));

    assertTrue(
        ex.getMessage().contains(CANNOT_BE_DECRYPTED_ERROR),
        "error should tell the admin to enter the password again: " + ex.getMessage());
    verify(systemDAO, never()).updateSettingsIfCurrent(anyString(), anyString(), anyString());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void preserveEmailSettingsAllowsReplacingCorruptStoredPasswordWithNewPassword(
      boolean invalidTimestamp) {
    String corruptJson =
        JsonUtils.pojoToJson(
            new SmtpSettings()
                .withPassword(corruptPassword(invalidTimestamp))
                .withSenderMail("before@example.com"));
    when(systemDAO.getConfigJsonWithKey(EMAIL_SETTING_NAME)).thenReturn(corruptJson);
    when(systemDAO.updateSettingsIfCurrent(eq(EMAIL_SETTING_NAME), eq(corruptJson), anyString()))
        .thenReturn(1);

    Response response =
        systemRepository.patchSetting(
            EMAIL_SETTING_NAME,
            Json.createPatchBuilder()
                .replace("/password", PLAIN_PASSWORD)
                .replace("/senderMail", "after@example.com")
                .build());

    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
    verify(systemDAO)
        .updateSettingsIfCurrent(eq(EMAIL_SETTING_NAME), eq(corruptJson), json.capture());
    SmtpSettings persisted = JsonUtils.readValue(json.getValue(), SmtpSettings.class);
    assertTrue(Fernet.isTokenized(persisted.getPassword()));
    assertEquals(PLAIN_PASSWORD, Fernet.getInstance().decrypt(persisted.getPassword()));
    assertEquals("after@example.com", persisted.getSenderMail());
  }

  @Test
  void getEmailConfigInternalReturnsNullWhenNoRowStored() {
    when(systemDAO.getConfigWithKey(EMAIL_SETTING_NAME)).thenReturn(null);

    assertTrue(readMissingOrCorruptEmailSettings().isEmpty());
  }

  @Test
  void getEmailConfigInternalDecryptsStoredEmailSetting() {
    String encryptedPassword = Fernet.getInstance().encrypt(PLAIN_PASSWORD);
    Settings stored =
        new Settings()
            .withConfigType(SettingsType.EMAIL_CONFIGURATION)
            .withConfigValue(
                new SmtpSettings().withPassword(encryptedPassword).withSenderMail("a@b.com"));
    when(systemDAO.getConfigWithKey(EMAIL_SETTING_NAME)).thenReturn(stored);

    Settings result = systemRepository.getEmailConfigInternal();

    assertEquals(SettingsType.EMAIL_CONFIGURATION, result.getConfigType());
    SmtpSettings emailConfig = (SmtpSettings) result.getConfigValue();
    assertEquals(PLAIN_PASSWORD, emailConfig.getPassword());
    assertEquals("a@b.com", emailConfig.getSenderMail());
  }

  @Test
  void getEmailConfigInternalReturnsNullWhenStoredPasswordIsCorrupt() {
    Settings stored =
        new Settings()
            .withConfigType(SettingsType.EMAIL_CONFIGURATION)
            .withConfigValue(
                new SmtpSettings().withPassword(CORRUPT_FERNET_TOKEN).withSenderMail("a@b.com"));
    when(systemDAO.getConfigWithKey(EMAIL_SETTING_NAME)).thenReturn(stored);

    final List<ILoggingEvent> errors = readMissingOrCorruptEmailSettings();

    assertEquals(1, errors.size());
    assertEquals(
        IllegalTokenException.class.getName(),
        errors.getFirst().getThrowableProxy().getClassName());
  }

  private List<ILoggingEvent> readMissingOrCorruptEmailSettings() {
    return captureErrors(
        SystemRepository.class, () -> assertNull(systemRepository.getEmailConfigInternal()));
  }

  private static List<ILoggingEvent> captureErrors(Class<?> source, Runnable action) {
    final Logger logger = (Logger) LoggerFactory.getLogger(source);
    final ListAppender<ILoggingEvent> events = new ListAppender<>();
    events.start();
    logger.addAppender(events);
    try {
      action.run();
    } finally {
      logger.detachAppender(events);
      events.stop();
    }
    return events.list.stream().filter(event -> event.getLevel() == Level.ERROR).toList();
  }

  /** Encrypts the given password and returns the JSON that would be stored in the DB. */
  private String encryptedEmailJson(String plainPassword, String senderMail) {
    return JsonUtils.pojoToJson(
        new SmtpSettings()
            .withPassword(Fernet.getInstance().encrypt(plainPassword))
            .withSenderMail(senderMail));
  }

  private void withStoredEmailSetting(String storedJson) {
    when(systemDAO.getConfigJsonWithKey(EMAIL_SETTING_NAME)).thenReturn(storedJson);
    when(systemDAO.updateSettingsIfCurrent(eq(EMAIL_SETTING_NAME), eq(storedJson), anyString()))
        .thenReturn(1);
  }

  private Settings emailSetting(String password, String senderMail) {
    return new Settings()
        .withConfigType(SettingsType.EMAIL_CONFIGURATION)
        .withConfigValue(new SmtpSettings().withPassword(password).withSenderMail(senderMail));
  }
}
