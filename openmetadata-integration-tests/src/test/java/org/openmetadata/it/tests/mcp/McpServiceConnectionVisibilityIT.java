package org.openmetadata.it.tests.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.services.DatabaseConnection;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.services.connections.database.MysqlConnection;
import org.openmetadata.schema.services.connections.database.common.basicAuth;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.service.Entity;
import org.openmetadata.service.secrets.masker.PasswordEntityMasker;

@Execution(ExecutionMode.CONCURRENT)
class McpServiceConnectionVisibilityIT extends McpTestBase {
  private static final String HOST = "localhost:3306";
  private static final String PASSWORD = "service-visibility-test-password";

  @Test
  void sameCallerGetsAMaskedConnectionOnlyForTheServiceTheyCanEdit() throws Exception {
    initAuth();
    final String suffix = UUID.randomUUID().toString().substring(0, 8);
    final DatabaseService editable = createService("mcp_editable_" + suffix);
    final DatabaseService viewOnly = createService("mcp_view_only_" + suffix);
    final User caller = createCaller(suffix, editable.getName());
    final String token = "Bearer " + tokenFor(caller.getName());

    final JsonNode editableDetails = readService(editable, token);
    final JsonNode viewOnlyDetails = readService(viewOnly, token);

    assertThat(editableDetails.path("name").asText()).isEqualTo(editable.getName());
    assertThat(editableDetails.at("/connection/config/hostPort").asText()).isEqualTo(HOST);
    assertThat(editableDetails.at("/connection/config/authType/password").asText())
        .isEqualTo(PasswordEntityMasker.PASSWORD_MASK);
    assertThat(viewOnlyDetails.path("name").asText()).isEqualTo(viewOnly.getName());
    assertThat(viewOnlyDetails.has("connection")).isFalse();
    assertThat(viewOnlyDetails.toString()).doesNotContain(HOST, PASSWORD);
    assertThat(editableDetails.toString()).doesNotContain(PASSWORD);
  }

  private JsonNode readService(final DatabaseService service, final String token) throws Exception {
    final JsonNode response =
        executeMcpRequest(
            McpTestUtils.createGetEntityToolCall(
                Entity.DATABASE_SERVICE, service.getFullyQualifiedName()),
            token);
    assertThat(response.path("result").path("isError").asBoolean(false))
        .as(response.toString())
        .isFalse();
    return OBJECT_MAPPER.readTree(
        response.path("result").path("content").get(0).path("text").asText());
  }

  private static DatabaseService createService(final String name) throws Exception {
    final DatabaseConnection connection =
        new DatabaseConnection()
            .withConfig(
                new MysqlConnection()
                    .withHostPort(HOST)
                    .withUsername("etl")
                    .withAuthType(new basicAuth().withPassword(PASSWORD)));
    return post(
        "services/databaseServices",
        new CreateDatabaseService()
            .withName(name)
            .withServiceType(CreateDatabaseService.DatabaseServiceType.Mysql)
            .withConnection(connection),
        DatabaseService.class);
  }

  private static User createCaller(final String suffix, final String editableService)
      throws Exception {
    final Rule readServices =
        new Rule()
            .withName("ReadServices")
            .withResources(List.of(Entity.DATABASE_SERVICE))
            .withOperations(List.of(MetadataOperation.VIEW_BASIC, MetadataOperation.VIEW_ALL))
            .withEffect(Rule.Effect.ALLOW);
    final Rule editOneService =
        new Rule()
            .withName("EditOneService")
            .withResources(List.of(Entity.DATABASE_SERVICE))
            .withOperations(List.of(MetadataOperation.EDIT_ALL))
            .withCondition("matchAnyServiceName('%s')".formatted(editableService))
            .withEffect(Rule.Effect.ALLOW);
    final Policy policy =
        post(
            "policies",
            new CreatePolicy()
                .withName("mcp_service_policy_" + suffix)
                .withRules(List.of(readServices, editOneService)),
            Policy.class);
    final Role role =
        post(
            "roles",
            new CreateRole()
                .withName("mcp_service_role_" + suffix)
                .withPolicies(List.of(policy.getFullyQualifiedName())),
            Role.class);
    final String name = "mcp_service_reader_" + suffix;
    return post(
        "users",
        new CreateUser()
            .withName(name)
            .withEmail(name + "@test.openmetadata.org")
            .withRoles(List.of(role.getId())),
        User.class);
  }
}
