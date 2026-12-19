package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.openmetadata.it.util.RbacPreferencesFixture;
import org.openmetadata.it.util.RbacPreferencesFixture.Surface;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.schema.configuration.RbacPreferences;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * {@code /v1/rbac/preferences} holds one enforcement toggle per surface, admin only
 * (ADR:2026-12-04-rbac-preferences-hold-one-enforcement-toggle-per-surface). Every listing, search
 * and knowledge-graph read on the server follows these toggles, so the class runs alone.
 */
@Isolated("Switches the enforcement toggles every listing, search and SPARQL read follows")
class RbacPreferencesResourceIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private final OpenMetadataClient admin = SdkClients.adminClient();
  private RbacPreferences original;

  @BeforeEach
  void rememberPreferences() {
    original = RbacPreferencesFixture.read(admin);
  }

  @AfterEach
  void restorePreferences() throws Exception {
    put(admin, original);
  }

  @Test
  void getReturnsEverySurface() {
    RbacPreferences preferences = RbacPreferencesFixture.read(admin);

    assertNotNull(preferences.getPolicyEnforcement().getSearch().getEnabled());
    assertNotNull(preferences.getPolicyEnforcement().getKnowledgeGraph().getEnabled());
    assertNotNull(preferences.getPolicyEnforcement().getListApis().getEnabled());
  }

  @Test
  void patchSwitchesOneSurfaceAndLeavesTheOthers() {
    for (Surface surface : Surface.values()) {
      boolean before = RbacPreferencesFixture.isEnforced(admin, surface);
      RbacPreferences others = RbacPreferencesFixture.read(admin);

      RbacPreferencesFixture.enforce(admin, surface, !before);

      assertEquals(!before, RbacPreferencesFixture.isEnforced(admin, surface), surface.name());
      for (Surface other : Surface.values()) {
        if (other != surface) {
          assertEquals(
              enabled(others, other),
              RbacPreferencesFixture.isEnforced(admin, other),
              other.name());
        }
      }
      RbacPreferencesFixture.enforce(admin, surface, before);
    }
  }

  @Test
  void putLeavingASurfaceOutSwitchesItOff() throws Exception {
    RbacPreferencesFixture.enforce(admin, Surface.LIST_APIS, true);

    send(admin, HttpMethod.PUT, "{\"policyEnforcement\":{\"search\":{\"enabled\":true}}}");

    assertTrue(RbacPreferencesFixture.isEnforced(admin, Surface.SEARCH));
    assertFalse(RbacPreferencesFixture.isEnforced(admin, Surface.LIST_APIS));
    assertFalse(RbacPreferencesFixture.isEnforced(admin, Surface.KNOWLEDGE_GRAPH));
  }

  @Test
  void anUnknownSurfaceIsRefused() {
    OpenMetadataException refused =
        assertThrows(
            OpenMetadataException.class,
            () ->
                send(
                    admin,
                    HttpMethod.PUT,
                    "{\"policyEnforcement\":{\"reports\":{\"enabled\":true}}}"));

    assertEquals(400, refused.getStatusCode());
  }

  @Test
  void aNonAdminCanNeitherReadNorChangeThePreferences() {
    OpenMetadataClient user = SdkClients.user1Client();

    IllegalStateException read =
        assertThrows(IllegalStateException.class, () -> RbacPreferencesFixture.read(user));
    OpenMetadataException write =
        assertThrows(
            OpenMetadataException.class,
            () ->
                send(
                    user,
                    HttpMethod.PUT,
                    "{\"policyEnforcement\":{\"search\":{\"enabled\":false}}}"));

    assertEquals(403, ((OpenMetadataException) read.getCause()).getStatusCode());
    assertEquals(403, write.getStatusCode());
  }

  private static boolean enabled(RbacPreferences preferences, Surface surface) {
    return Boolean.TRUE.equals(
        switch (surface) {
          case SEARCH -> preferences.getPolicyEnforcement().getSearch().getEnabled();
          case KNOWLEDGE_GRAPH -> preferences
              .getPolicyEnforcement()
              .getKnowledgeGraph()
              .getEnabled();
          case LIST_APIS -> preferences.getPolicyEnforcement().getListApis().getEnabled();
        });
  }

  private static void put(OpenMetadataClient client, RbacPreferences preferences) throws Exception {
    send(client, HttpMethod.PUT, MAPPER.writeValueAsString(preferences));
  }

  private static void send(OpenMetadataClient client, HttpMethod method, String body) {
    client
        .getHttpClient()
        .executeForString(
            method,
            RbacPreferencesFixture.PATH,
            body,
            RequestOptions.builder().header("Content-Type", "application/json").build());
  }
}
