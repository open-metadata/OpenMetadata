package org.openmetadata.it.tests;

import java.util.List;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateDatabase;
import org.openmetadata.schema.api.data.CreateDatabaseSchema;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.DatabaseServices;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;

/** Test cases and users with exact grants, for the test case authorization ITs. */
final class TestCaseAuthorizationFixtures {

  private TestCaseAuthorizationFixtures() {}

  /** View grants only, as the Playwright view-only policies give: no create, edit or delete. */
  static List<Rule> viewOnlyRules() {
    return List.of(
        allow(
            "viewTestCases", "testCase", MetadataOperation.VIEW_ALL, MetadataOperation.VIEW_BASIC),
        allow(
            "viewTableTests", "table", MetadataOperation.VIEW_TESTS, MetadataOperation.VIEW_BASIC),
        allow("viewBasicAll", "all", MetadataOperation.VIEW_BASIC));
  }

  static Rule allow(String name, String resource, MetadataOperation... operations) {
    return new Rule()
        .withName(name)
        .withEffect(Rule.Effect.ALLOW)
        .withOperations(List.of(operations))
        .withResources(List.of(resource));
  }

  static TestCase createTestCase(TestNamespace ns) {
    return TestCaseBuilder.create(SdkClients.adminClient())
        .name(ns.shortPrefix("tc"))
        .forTable(createTable(ns))
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();
  }

  /** Short unique names keep the test case FQN well within the 256-char limit. */
  static Table createTable(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String id = ns.uniqueShortId();
    DatabaseService service =
        DatabaseServices.builder()
            .name("pg_" + id)
            .connection(
                DatabaseServices.postgresConnection()
                    .hostPort("localhost:5432")
                    .username("test")
                    .build())
            .description("Test Postgres service")
            .create();
    Database database =
        admin
            .databases()
            .create(
                new CreateDatabase()
                    .withName("db_" + id)
                    .withService(service.getFullyQualifiedName()));
    DatabaseSchema schema =
        admin
            .databaseSchemas()
            .create(
                new CreateDatabaseSchema()
                    .withName("s_" + id)
                    .withDatabase(database.getFullyQualifiedName()));
    return admin
        .tables()
        .create(
            new CreateTable()
                .withName("t_" + id)
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(
                    List.of(new Column().withName("id").withDataType(ColumnDataType.INT))));
  }

  /** A user whose only role grants {@code rules}; closing it deletes the user, role and policy. */
  record Grantee(OpenMetadataClient client, String token, User user, Role role, Policy policy)
      implements AutoCloseable {

    static Grantee create(TestNamespace ns, List<Rule> rules) {
      OpenMetadataClient admin = SdkClients.adminClient();
      String id = ns.uniqueShortId();
      Policy policy =
          admin
              .policies()
              .create(
                  new CreatePolicy()
                      .withName("tca_pol_" + id)
                      .withDescription("Test case authorization grants")
                      .withRules(rules));
      Role role =
          admin
              .roles()
              .create(
                  new CreateRole()
                      .withName("tca_role_" + id)
                      .withPolicies(List.of(policy.getFullyQualifiedName())));
      String email = "tca_u_" + id + "@test.openmetadata.org";
      User user =
          admin
              .users()
              .create(
                  new CreateUser()
                      .withName("tca_u_" + id)
                      .withEmail(email)
                      .withRoles(List.of(role.getId())));
      String token = JwtAuthProvider.tokenFor(email, email, new String[] {}, 3600);
      return new Grantee(
          SdkClients.createClient(email, email, new String[] {}), token, user, role, policy);
    }

    @Override
    public void close() {
      OpenMetadataClient admin = SdkClients.adminClient();
      admin.users().delete(user.getId());
      admin.roles().delete(role.getId());
      admin.policies().delete(policy.getId());
    }
  }
}
