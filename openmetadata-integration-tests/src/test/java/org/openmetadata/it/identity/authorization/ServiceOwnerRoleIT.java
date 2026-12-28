package org.openmetadata.it.identity.authorization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.factories.UserTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.services.DatabaseConnection;
import org.openmetadata.schema.api.services.ingestionPipelines.CreateIngestionPipeline;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.ingestionPipelines.AirflowConfig;
import org.openmetadata.schema.entity.services.ingestionPipelines.IngestionPipeline;
import org.openmetadata.schema.entity.services.ingestionPipelines.PipelineType;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.metadataIngestion.DatabaseServiceMetadataPipeline;
import org.openmetadata.schema.metadataIngestion.SourceConfig;
import org.openmetadata.schema.services.connections.database.PostgresConnection;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Permission;
import org.openmetadata.schema.type.ResourcePermission;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

@ExtendWith(TestNamespaceExtension.class)
class ServiceOwnerRoleIT {
  private static final String SERVICE_OWNER = "ServiceOwner";
  private static final List<MetadataOperation> CHANGES =
      List.of(
          MetadataOperation.EDIT_ALL,
          MetadataOperation.EDIT_OWNERS,
          MetadataOperation.DELETE,
          MetadataOperation.TRIGGER);

  @Test
  void seededRoleLinksOnlyTheServiceOwnerPolicyAndIsOptIn(TestNamespace ns) {
    final OpenMetadataClient admin = SdkClients.adminClient();
    final Role role = admin.roles().getByName(SERVICE_OWNER, "policies");
    assertThat(role.getPolicies())
        .extracting(EntityReference::getName)
        .containsExactly("ServiceOwnerPolicy");
    final User user = UserTestFactory.createUser(ns, "unassigned");
    final User stored = admin.users().get(user.getId().toString(), "roles");
    assertThat(listOrEmpty(stored.getRoles()))
        .extracting(EntityReference::getId)
        .doesNotContain(role.getId());
    assertThat(listOrEmpty(stored.getInheritedRoles()))
        .extracting(EntityReference::getId)
        .doesNotContain(role.getId());
  }

  @Test
  void serviceOwnerCannotCreateEvenASelfOwnedService(TestNamespace ns) {
    final User user = operator(ns, List.of(roleId(SERVICE_OWNER)));
    final OpenMetadataClient client = client(user);
    assertThrows(
        ForbiddenException.class,
        () -> client.databaseServices().create(service(ns.prefix("new"), user)));
  }

  @Test
  void stewardCanViewOtherServicesButCannotChangeThem(TestNamespace ns) throws Exception {
    final User user = steward(ns);
    final OpenMetadataClient client = client(user);
    final DatabaseService own = createService(ns, "own", user);
    final DatabaseService other =
        createService(ns, "other", UserTestFactory.createUser(ns, "another"));
    assertThat(client.databaseServices().get(own.getId()).getId()).isEqualTo(own.getId());
    assertThat(client.databaseServices().get(other.getId()).getId()).isEqualTo(other.getId());
    assertThat(operations(client, own.getEntityReference(), Permission.Access.ALLOW))
        .contains(MetadataOperation.VIEW_ALL)
        .containsAll(CHANGES);
    assertThat(operations(client, other.getEntityReference(), Permission.Access.ALLOW))
        .contains(MetadataOperation.VIEW_ALL);
    assertThat(operations(client, other.getEntityReference(), Permission.Access.DENY))
        .containsAll(CHANGES);
  }

  @Test
  void parentServiceControlsPipelineAccessEvenWithOppositePipelineOwners(TestNamespace ns)
      throws Exception {
    final User user = steward(ns);
    final User another = UserTestFactory.createUser(ns, "another");
    final OpenMetadataClient client = client(user);
    final DatabaseService own = createService(ns, "own", user);
    final DatabaseService other = createService(ns, "other", another);
    final IngestionPipeline ownPipeline =
        client.ingestionPipelines().create(pipeline(ns, own, another));
    final IngestionPipeline otherPipeline =
        SdkClients.adminClient().ingestionPipelines().create(pipeline(ns, other, user));

    assertThat(client.ingestionPipelines().get(ownPipeline.getId()).getId())
        .isEqualTo(ownPipeline.getId());
    assertThat(client.ingestionPipelines().get(otherPipeline.getId()).getId())
        .isEqualTo(otherPipeline.getId());
    assertThrows(
        ForbiddenException.class,
        () ->
            client
                .ingestionPipelines()
                .create(pipeline(ns, other, user).withName(ns.prefix("blocked"))));
    assertThat(operations(client, ownPipeline.getEntityReference(), Permission.Access.ALLOW))
        .contains(MetadataOperation.VIEW_ALL)
        .containsAll(CHANGES)
        .contains(MetadataOperation.DEPLOY);
    assertThat(operations(client, otherPipeline.getEntityReference(), Permission.Access.ALLOW))
        .contains(MetadataOperation.VIEW_ALL);
    assertThat(operations(client, otherPipeline.getEntityReference(), Permission.Access.DENY))
        .containsAll(CHANGES)
        .contains(MetadataOperation.DEPLOY);
  }

  private static List<MetadataOperation> operations(
      OpenMetadataClient client, EntityReference resource, Permission.Access access)
      throws Exception {
    final String response =
        client
            .getHttpClient()
            .executeForString(
                HttpMethod.GET,
                "/v1/permissions/" + resource.getType() + "/" + resource.getId(),
                null);
    return JsonUtils.readValue(response, ResourcePermission.class).getPermissions().stream()
        .filter(permission -> permission.getAccess() == access)
        .map(Permission::getOperation)
        .toList();
  }

  private static User steward(TestNamespace ns) {
    return operator(ns, List.of(roleId(SERVICE_OWNER), roleId("DataSteward")));
  }

  private static UUID roleId(String name) {
    return SdkClients.adminClient().roles().getByName(name).getId();
  }

  private static User operator(TestNamespace ns, List<UUID> roles) {
    final String name = ns.shortPrefix() + "operator";
    return ns.trackRoot(
        Entity.USER,
        SdkClients.adminClient()
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(name + "@test.openmetadata.org")
                    .withRoles(roles)));
  }

  private static OpenMetadataClient client(User user) {
    return SdkClients.createClient(user.getName(), user.getEmail(), new String[] {});
  }

  private static DatabaseService createService(TestNamespace ns, String suffix, User owner) {
    return ns.trackRoot(
        Entity.DATABASE_SERVICE,
        SdkClients.adminClient().databaseServices().create(service(ns.prefix(suffix), owner)));
  }

  private static CreateDatabaseService service(String name, User owner) {
    return new CreateDatabaseService()
        .withName(name)
        .withServiceType(CreateDatabaseService.DatabaseServiceType.Postgres)
        .withConnection(
            new DatabaseConnection()
                .withConfig(
                    new PostgresConnection().withHostPort("localhost:5432").withUsername("test")))
        .withOwners(List.of(owner.getEntityReference()));
  }

  private static CreateIngestionPipeline pipeline(
      TestNamespace ns, DatabaseService service, User owner) {
    return new CreateIngestionPipeline()
        .withName(ns.prefix("metadata"))
        .withPipelineType(PipelineType.METADATA)
        .withService(service.getEntityReference())
        .withOwners(List.of(owner.getEntityReference()))
        .withSourceConfig(new SourceConfig().withConfig(new DatabaseServiceMetadataPipeline()))
        .withAirflowConfig(new AirflowConfig().withStartDate(Date.from(Instant.EPOCH)));
  }
}
