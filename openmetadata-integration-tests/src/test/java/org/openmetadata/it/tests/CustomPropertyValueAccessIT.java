package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.factories.DashboardServiceTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDashboard;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.Type;
import org.openmetadata.schema.entity.data.Dashboard;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DashboardService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.entity.type.CustomProperty;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.exceptions.InvalidRequestException;
import org.openmetadata.sdk.network.HttpMethod;

/**
 * A caller whose policy denies ViewCustomFields reads an entity without its custom property values,
 * on every read that returns the entity, and without the change entries that carry them (#37845,
 * ADR:2026-12-03-custom-property-values-need-view-custom-fields). Each read is checked on the raw
 * response body, so a value left in a change entry or a stored version fails the test too.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
class CustomPropertyValueAccessIT {
  private static final String DASHBOARD = "dashboard";
  private static final String DASHBOARDS = "/v1/dashboards/";

  private final Deque<Runnable> fixtureCleanups = new ArrayDeque<>();

  @AfterEach
  void removeFixtures() {
    while (!fixtureCleanups.isEmpty()) {
      try {
        fixtureCleanups.pop().run();
      } catch (Exception ignored) {
        // Best-effort teardown: a cleanup failure must not mask the assertion result.
      }
    }
  }

  @Test
  void unconditionalDeny_hidesValuesOnEveryRead_andAdminStillSeesThem(TestNamespace ns)
      throws Exception {
    String property = addStringProperty(ns);
    Dashboard dashboard = dashboardWithChangedValue(ns, "plain", property, List.of());
    OpenMetadataClient denied = clientDenied(ns, "all", null);
    String value = secret(dashboard);

    for (String path : everyRead(dashboard)) {
      assertFalse(read(denied, path).contains(value), "value returned by " + path);
      assertTrue(read(SdkClients.adminClient(), path).contains(value), "admin reads " + path);
    }
  }

  @Test
  void tagConditionedDeny_hidesOnlyTheTaggedEntitysValues(TestNamespace ns) throws Exception {
    String property = addStringProperty(ns);
    DashboardService service = DashboardServiceTestFactory.createMetabase(ns);
    Dashboard tagged = dashboardWithChangedValue(ns, service, "pii", property, List.of(pii()));
    Dashboard plain = dashboardWithChangedValue(ns, service, "open", property, List.of());
    OpenMetadataClient denied = clientDenied(ns, "tag", "matchAnyTag('PII.Sensitive')");
    String listing =
        read(denied, DASHBOARDS + "?fields=extension&limit=50&service=" + service.getName());

    assertFalse(listing.contains(secret(tagged)), "tagged dashboard's value in the listing");
    assertTrue(listing.contains(secret(plain)), "untagged dashboard's value in the listing");
    assertFalse(read(denied, byId(tagged)).contains(secret(tagged)));
    assertTrue(read(denied, byId(plain)).contains(secret(plain)));
  }

  /** The decision reads the owners before the response is trimmed to the requested fields. */
  @Test
  void ownerConditionedDeny_hidesTheOwnedEntitysValues(TestNamespace ns) throws Exception {
    String property = addStringProperty(ns);
    Dashboard owned = dashboardWithChangedValue(ns, "owned", property, List.of());
    SdkClients.adminClient().dashboards().patch(owned.getId(), JsonUtils.readTree(ownerPatch()));
    OpenMetadataClient denied = clientDenied(ns, "own", "!noOwner()");

    assertFalse(read(denied, byId(owned)).contains(secret(owned)));
    assertFalse(read(denied, byName(owned)).contains(secret(owned)));
  }

  /**
   * A caller who may not view the values may not write them either, nor read them back through a
   * copy or test; a write of another field still succeeds and its response carries no value.
   */
  @Test
  void viewDenyWithEditAll_refusesValueWrites_andAllowsOtherEdits(TestNamespace ns)
      throws Exception {
    String property = addStringProperty(ns);
    Dashboard dashboard = dashboardWithChangedValue(ns, "edit", property, List.of());
    OpenMetadataClient denied = clientDenied(ns, "edit", null, true);
    String value = secret(dashboard);
    String at = "/extension/" + property;

    for (String patch :
        List.of(
            "[{\"op\":\"add\",\"path\":\"%s\",\"value\":\"x\"}]".formatted(at),
            "[{\"op\":\"remove\",\"path\":\"/extension\"}]",
            "[{\"op\":\"copy\",\"from\":\"%s\",\"path\":\"/description\"}]".formatted(at),
            "[{\"op\":\"test\",\"path\":\"%s\",\"value\":\"%s\"}]".formatted(at, value))) {
      assertThrows(
          ForbiddenException.class,
          () -> denied.dashboards().patch(dashboard.getId(), JsonUtils.readTree(patch)),
          patch);
    }
    assertThrows(
        ForbiddenException.class,
        () -> put(denied, dashboard, Map.of(property, "overwritten")),
        "PUT carrying extension");

    Dashboard edited =
        denied
            .dashboards()
            .patch(
                dashboard.getId(),
                JsonUtils.readTree(
                    "[{\"op\":\"add\",\"path\":\"/description\",\"value\":\"edited\"}]"));
    assertFalse(JsonUtils.pojoToJson(edited).contains(value), "PATCH response carries the value");
    assertFalse(put(denied, dashboard, null).contains(value), "PUT response carries the value");
    assertTrue(read(SdkClients.adminClient(), byId(dashboard)).contains(value), "value kept");
  }

  private static List<String> everyRead(Dashboard dashboard) {
    return List.of(
        byId(dashboard),
        byName(dashboard),
        DASHBOARDS + dashboard.getId(),
        DASHBOARDS + "?fields=extension&limit=50&service=" + dashboard.getService().getName(),
        DASHBOARDS + dashboard.getId() + "/versions",
        DASHBOARDS + dashboard.getId() + "/versions/0.2");
  }

  private static String byId(Dashboard dashboard) {
    return DASHBOARDS + dashboard.getId() + "?fields=extension";
  }

  private static String byName(Dashboard dashboard) {
    return DASHBOARDS + "name/" + dashboard.getFullyQualifiedName() + "?fields=extension";
  }

  /** The value a dashboard's property was changed to; the change entries carry it too. */
  private static String secret(Dashboard dashboard) {
    return "CC-" + dashboard.getName() + "-new";
  }

  private Dashboard dashboardWithChangedValue(
      TestNamespace ns, String name, String property, List<TagLabel> tags) throws Exception {
    return dashboardWithChangedValue(
        ns, DashboardServiceTestFactory.createMetabase(ns), name, property, tags);
  }

  private Dashboard dashboardWithChangedValue(
      TestNamespace ns, DashboardService service, String name, String property, List<TagLabel> tags)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String dashboardName = ns.prefix(name);
    Dashboard dashboard =
        admin
            .dashboards()
            .create(
                new CreateDashboard()
                    .withName(dashboardName)
                    .withService(service.getFullyQualifiedName())
                    .withTags(tags)
                    .withExtension(Map.of(property, "CC-" + dashboardName + "-old")));
    fixtureCleanups.push(() -> admin.dashboards().delete(dashboard.getId()));
    JsonNode change =
        JsonUtils.valueToTree(
            List.of(
                Map.of(
                    "op",
                    "replace",
                    "path",
                    "/extension/" + property,
                    "value",
                    "CC-" + dashboardName + "-new")));
    return admin.dashboards().patch(dashboard.getId(), change);
  }

  private static TagLabel pii() {
    return new TagLabel()
        .withTagFQN("PII.Sensitive")
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  private static String ownerPatch() {
    EntityReference admin =
        SdkClients.adminClient().users().getByName("admin").getEntityReference();
    return JsonUtils.pojoToJson(
        List.of(
            Map.of(
                "op",
                "add",
                "path",
                "/owners",
                "value",
                List.of(Map.of("id", admin.getId().toString(), "type", "user")))));
  }

  private static Rule allowEditAll(String prefix) {
    return new Rule()
        .withName(prefix + "EditAll")
        .withResources(List.of(DASHBOARD))
        .withOperations(List.of(MetadataOperation.EDIT_ALL))
        .withEffect(Rule.Effect.ALLOW);
  }

  private static String put(
      OpenMetadataClient client, Dashboard dashboard, Map<String, Object> extension)
      throws Exception {
    CreateDashboard request =
        new CreateDashboard()
            .withName(dashboard.getName())
            .withService(dashboard.getService().getFullyQualifiedName())
            .withDescription("put")
            .withExtension(extension);
    return client.getHttpClient().executeForString(HttpMethod.PUT, "/v1/dashboards", request);
  }

  private static String read(OpenMetadataClient client, String path) throws Exception {
    return client.getHttpClient().executeForString(HttpMethod.GET, path, null);
  }

  private OpenMetadataClient clientDenied(TestNamespace ns, String label, String condition) {
    return clientDenied(ns, label, condition, false);
  }

  private OpenMetadataClient clientDenied(
      TestNamespace ns, String label, String condition, boolean editAll) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String p = ns.shortPrefix() + "cpv" + label;
    Rule deny =
        new Rule()
            .withName(p + "Deny")
            .withResources(List.of(DASHBOARD))
            .withOperations(List.of(MetadataOperation.VIEW_CUSTOM_FIELDS))
            .withEffect(Rule.Effect.DENY)
            .withCondition(condition);
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(p + "_pol")
                    .withRules(editAll ? List.of(deny, allowEditAll(p)) : List.of(deny)));
    fixtureCleanups.push(() -> admin.policies().delete(policy.getId()));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(p + "_role")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    fixtureCleanups.push(() -> admin.roles().delete(role.getId()));
    String email = p + "_u@test.openmetadata.org";
    User user =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(p + "_u")
                    .withEmail(email)
                    .withRoles(List.of(role.getId())));
    fixtureCleanups.push(() -> admin.users().delete(user.getId()));
    return SdkClients.createClient(email, email, new String[] {});
  }

  private String addStringProperty(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String property = ns.shortPrefix() + "costCenter";
    CustomProperty customProperty =
        new CustomProperty()
            .withName(property)
            .withDescription("CustomPropertyValueAccessIT")
            .withPropertyType(typeByName(admin, "string").getEntityReference());
    admin
        .getHttpClient()
        .execute(
            HttpMethod.PUT,
            "/v1/metadata/types/" + typeByName(admin, DASHBOARD).getId(),
            customProperty,
            Type.class);
    fixtureCleanups.push(() -> deleteDashboardProperty(property));
    return property;
  }

  private static void deleteDashboardProperty(String property) {
    // Other tests edit the shared dashboard type, so guard the property index and retry if it
    // moves.
    Awaitility.await("delete custom property " + property)
        .atMost(Duration.ofSeconds(30))
        .ignoreException(InvalidRequestException.class)
        .untilAsserted(() -> removeDashboardPropertyAtItsCurrentIndex(property));
  }

  private static void removeDashboardPropertyAtItsCurrentIndex(String property) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Type type = typeByName(admin, DASHBOARD + "?fields=customProperties");
    List<CustomProperty> properties = type.getCustomProperties();
    for (int index = 0; index < properties.size(); index++) {
      if (property.equals(properties.get(index).getName())) {
        admin
            .getHttpClient()
            .execute(
                HttpMethod.PATCH,
                "/v1/metadata/types/" + type.getId(),
                JsonUtils.readTree(
                    """
                    [{"op":"test","path":"/customProperties/%1$d/name","value":"%2$s"},
                     {"op":"remove","path":"/customProperties/%1$d"}]
                    """
                        .formatted(index, property)),
                Type.class);
      }
    }
  }

  private static Type typeByName(OpenMetadataClient client, String name) throws Exception {
    String response =
        client
            .getHttpClient()
            .executeForString(HttpMethod.GET, "/v1/metadata/types/name/" + name, null);
    return JsonUtils.readValue(response, Type.class);
  }
}
