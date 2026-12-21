package org.openmetadata.service.resources.apps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.openmetadata.service.secrets.masker.PasswordEntityMasker.PASSWORD_MASK;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.services.connections.metadata.OpenMetadataConnection;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.apps.AppConfigurationSecrets;
import org.openmetadata.service.fernet.Fernet;
import org.openmetadata.service.resources.EntityResource;
import org.openmetadata.service.security.Authorizer;

/** An app version snapshot as the versions endpoint returns it, through the app's redaction. */
class AppResourceSnapshotRedactionTest {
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
  void aPersonReadsASnapshotWithItsSecretsMaskedAndABotAsStored() {
    String secret = Fernet.getInstance().encrypt("secret");
    String snapshot = snapshot(secret);

    JsonNode person = redacted(snapshot, true);
    JsonNode bot = redacted(snapshot, false);

    assertEquals(PASSWORD_MASK, person.at("/appConfiguration/password").asText());
    assertEquals(secret, bot.at("/appConfiguration/password").asText());
    for (JsonNode shown : List.of(person, bot)) {
      assertEquals("db", shown.at("/appConfiguration/host").asText());
      assertFalse(shown.has("openMetadataServerConnection"));
      assertFalse(shown.has("privateConfiguration"));
    }
  }

  @Test
  void aSnapshotThatCannotBeReadIsReturnedWithoutItsBody() {
    UnaryOperator<App> redaction = viewOf(true);

    assertEquals("{}", EntityResource.redactedVersion("not-json", App.class, redaction));
    assertEquals(
        "{}", EntityResource.redactedVersion(Map.of("name", "myapp"), App.class, redaction));
  }

  private static JsonNode redacted(String snapshot, boolean masked) {
    return JsonUtils.readTree(
        (String) EntityResource.redactedVersion(snapshot, App.class, viewOf(masked)));
  }

  private static UnaryOperator<App> viewOf(boolean masked) {
    Authorizer authorizer = mock(Authorizer.class);
    when(authorizer.shouldMaskPasswords(null)).thenReturn(masked);
    return app -> AppConfigurationSecrets.view(authorizer, null, app);
  }

  private static String snapshot(String secret) {
    return JsonUtils.pojoToJson(
        new App()
            .withName("passwordApp")
            .withClassName(PasswordTestApp.class.getName())
            .withAppConfiguration(Map.of("host", "db", "password", secret))
            .withOpenMetadataServerConnection(new OpenMetadataConnection())
            .withPrivateConfiguration(Map.of("token", "runtime")));
  }
}
