package org.openmetadata.it.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import org.awaitility.Awaitility;
import org.openmetadata.schema.configuration.PolicyEnforcementToggle;
import org.openmetadata.schema.configuration.RbacPreferences;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.OpenMetadataException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;

/**
 * Reads and switches the enforcement toggles of {@code /v1/rbac/preferences}. A class that switches
 * one holds the {@link SharedResourceLocks} lock of that surface.
 */
public final class RbacPreferencesFixture {
  public static final String PATH = "/v1/rbac/preferences";

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final int PRECONDITION_FAILED = 412;
  private static final Duration SWITCH_TIMEOUT = Duration.ofSeconds(30);

  /** A toggle in {@code policyEnforcement}, named by its JSON property. */
  public enum Surface {
    SEARCH("search"),
    KNOWLEDGE_GRAPH("knowledgeGraph"),
    LIST_APIS("listApis");

    private final String property;

    Surface(String property) {
      this.property = property;
    }

    public String property() {
      return property;
    }
  }

  private RbacPreferencesFixture() {}

  public static RbacPreferences read(OpenMetadataClient admin) {
    try {
      String json =
          admin
              .getHttpClient()
              .executeForString(HttpMethod.GET, PATH, null, RequestOptions.builder().build());
      return MAPPER.readValue(json, RbacPreferences.class);
    } catch (Exception e) {
      throw new IllegalStateException("Could not read " + PATH, e);
    }
  }

  public static boolean isEnforced(OpenMetadataClient admin, Surface surface) {
    PolicyEnforcementToggle toggle =
        switch (surface) {
          case SEARCH -> read(admin).getPolicyEnforcement().getSearch();
          case KNOWLEDGE_GRAPH -> read(admin).getPolicyEnforcement().getKnowledgeGraph();
          case LIST_APIS -> read(admin).getPolicyEnforcement().getListApis();
        };
    return toggle != null && Boolean.TRUE.equals(toggle.getEnabled());
  }

  /** Switches {@code surface} and returns whether it was enforced before. */
  public static boolean enforce(OpenMetadataClient admin, Surface surface, boolean enabled) {
    AtomicBoolean previous = new AtomicBoolean();
    Awaitility.await("switch of " + surface + " to " + enabled)
        .atMost(SWITCH_TIMEOUT)
        .pollDelay(Duration.ZERO)
        .pollInterval(Duration.ofMillis(100))
        .until(
            () -> {
              previous.set(isEnforced(admin, surface));
              return trySwitch(admin, surface, enabled);
            });
    return previous.get();
  }

  // The toggles share one stored document, and the lock covers one surface. A class switching
  // another
  // surface at the same time makes this write fail with a 412 that asks to read and retry.
  private static boolean trySwitch(OpenMetadataClient admin, Surface surface, boolean enabled) {
    boolean switched = true;
    ArrayNode patch = MAPPER.createArrayNode();
    patch
        .addObject()
        .put("op", "replace")
        .put("path", "/policyEnforcement/" + surface.property() + "/enabled")
        .put("value", enabled);
    try {
      admin
          .getHttpClient()
          .executeForString(
              HttpMethod.PATCH,
              PATH,
              patch.toString(),
              RequestOptions.builder()
                  .header("Content-Type", "application/json-patch+json")
                  .build());
    } catch (OpenMetadataException e) {
      if (e.getStatusCode() != PRECONDITION_FAILED) {
        throw new IllegalStateException("Could not switch " + surface + " to " + enabled, e);
      }
      switched = false;
    }
    return switched;
  }

  /** Switches {@code surface} on and returns the action that restores its previous value. */
  public static Runnable enforceUntilRestored(OpenMetadataClient admin, Surface surface) {
    boolean previous = enforce(admin, surface, true);
    return () -> enforce(admin, surface, previous);
  }
}
