package org.openmetadata.service.resources.apps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.secrets.masker.PasswordEntityMasker.PASSWORD_MASK;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.app.App;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.fernet.Fernet;

class AppResourceSnapshotRedactionTest {
  private static final String TEST_FERNET_KEY = "GhtAEzEb5WD6bTLvwa24JA6ePHxfVLDjb8X4hMShmVY=";

  @Test
  void rawSnapshotWithSecretsGetsRedacted() {
    String snapshot =
        """
        {"name":"myapp","openMetadataServerConnection":{"securityConfig":{"jwtToken":"secret"}},\
        "privateConfiguration":{"token":"abc"},"appConfiguration":{"keep":"me"}}""";

    JsonNode result =
        JsonUtils.readTree((String) AppResource.redactRuntimeSecretsFromRawSnapshot(snapshot));

    assertFalse(result.has("openMetadataServerConnection"));
    assertFalse(result.has("privateConfiguration"));
    assertTrue(result.has("appConfiguration"));
    assertEquals("myapp", result.get("name").asText());
  }

  @Test
  void rawSnapshotWithoutSecretsIsPreserved() {
    String snapshot = "{\"name\":\"myapp\",\"appConfiguration\":{\"keep\":\"me\"}}";

    JsonNode result =
        JsonUtils.readTree((String) AppResource.redactRuntimeSecretsFromRawSnapshot(snapshot));

    assertEquals("myapp", result.get("name").asText());
    assertTrue(result.has("appConfiguration"));
  }

  @Test
  void aSnapshotIsReturnedWithItsConfigurationSecretsMasked() {
    Fernet.getInstance().setFernetKey(TEST_FERNET_KEY);
    try {
      App app =
          new App()
              .withName("passwordApp")
              .withClassName(PasswordTestApp.class.getName())
              .withAppConfiguration(
                  Map.of("host", "db", "password", Fernet.getInstance().encrypt("secret")));

      JsonNode result =
          JsonUtils.readTree((String) AppResource.maskedSnapshot(JsonUtils.pojoToJson(app)));

      assertEquals(PASSWORD_MASK, result.at("/appConfiguration/password").asText());
      assertEquals("db", result.at("/appConfiguration/host").asText());
    } finally {
      Fernet.getInstance().setFernetKey((String) null);
    }
  }

  @Test
  void aSnapshotThatIsNotAnAppIsReturnedWithoutItsBody() {
    assertEquals("{}", AppResource.maskedSnapshot("not-json"));
    assertEquals("{}", AppResource.maskedSnapshot(Map.of("name", "myapp")));
  }

  @Test
  void unparseableSnapshotFailsClosed() {
    Object result = AppResource.redactRuntimeSecretsFromRawSnapshot("not-json");

    assertEquals("{}", result);
  }
}
