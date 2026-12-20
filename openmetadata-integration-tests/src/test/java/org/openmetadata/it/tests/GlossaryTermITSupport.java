package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInfo;
import org.openmetadata.it.auth.JwtAuthProvider;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateGlossary;
import org.openmetadata.schema.api.data.CreateGlossaryTerm;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.entity.data.Database;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.fluent.Databases;
import org.openmetadata.sdk.models.ListParams;
import org.openmetadata.sdk.models.ListResponse;
import org.openmetadata.service.Entity;

/**
 * What the glossary term IT classes split out of GlossaryTermResourceIT share: a glossary per
 * test class, the glossary term API calls, and the helpers more than one of them uses.
 */
abstract class GlossaryTermITSupport {
  private static final Map<Class<?>, TestNamespace> CLASS_NAMESPACES = new ConcurrentHashMap<>();
  private static final Map<Class<?>, Glossary> SHARED_GLOSSARIES = new ConcurrentHashMap<>();

  // Each test class gets one glossary for the terms its tests create without a glossary of their
  // own, as GlossaryTermResourceIT has. Keyed by class, so classes running at once never share one.
  @BeforeAll
  static void createSharedGlossary(TestInfo testInfo) {
    final Class<?> testClass = testInfo.getTestClass().orElseThrow();
    final TestNamespace classNamespace = new TestNamespace(testClass.getSimpleName());
    final CreateGlossary createGlossary =
        new CreateGlossary()
            .withName(classNamespace.prefix("shared_glossary"))
            .withDescription("Shared test glossary for " + testClass.getSimpleName());
    CLASS_NAMESPACES.put(testClass, classNamespace);
    SHARED_GLOSSARIES.put(
        testClass,
        classNamespace.trackRoot(
            Entity.GLOSSARY, SdkClients.adminClient().glossaries().create(createGlossary)));
  }

  @AfterAll
  static void deleteSharedGlossary(TestInfo testInfo) {
    final Class<?> testClass = testInfo.getTestClass().orElseThrow();
    SHARED_GLOSSARIES.remove(testClass);
    final TestNamespace classNamespace = CLASS_NAMESPACES.remove(testClass);
    if (classNamespace != null) {
      NamespaceCleanup.deleteRoots(classNamespace.drainTrackedRoots());
    }
  }

  Glossary resolveGlossary(final TestNamespace ns) {
    final Glossary glossary = SHARED_GLOSSARIES.get(getClass());
    return glossary != null && ns.belongsTo(getClass()) ? glossary : getOrCreateGlossary(ns);
  }

  User testUser1() {
    return SharedEntities.get().USER1;
  }

  User testUser2() {
    return SharedEntities.get().USER2;
  }

  protected CreateGlossaryTerm createRequest(final String name, final TestNamespace ns) {
    return new CreateGlossaryTerm()
        .withName(name)
        .withGlossary(resolveGlossary(ns).getFullyQualifiedName())
        .withDescription("Test glossary term");
  }

  static Glossary getOrCreateGlossary(TestNamespace ns) {
    String glossaryName = ns.prefix("glossary");
    Glossary glossary;
    try {
      glossary = SdkClients.adminClient().glossaries().getByName(glossaryName);
    } catch (Exception e) {
      CreateGlossary createGlossary =
          new CreateGlossary().withName(glossaryName).withDescription("Test glossary for terms");
      glossary =
          ns.trackRoot(
              Entity.GLOSSARY, SdkClients.adminClient().glossaries().create(createGlossary));
    }
    return glossary;
  }

  protected GlossaryTerm createEntity(CreateGlossaryTerm createRequest) {
    return SdkClients.adminClient().glossaryTerms().create(createRequest);
  }

  protected GlossaryTerm getEntity(String id) {
    return SdkClients.adminClient().glossaryTerms().get(id);
  }

  protected GlossaryTerm patchEntity(String id, GlossaryTerm entity) {
    return SdkClients.adminClient().glossaryTerms().update(id, entity);
  }

  protected void deleteEntity(String id) {
    SdkClients.adminClient().glossaryTerms().delete(id);
  }

  protected void hardDeleteEntity(String id) {
    Map<String, String> params = new HashMap<>();
    params.put("hardDelete", "true");
    SdkClients.adminClient().glossaryTerms().delete(id, params);
  }

  protected ListResponse<GlossaryTerm> listEntities(ListParams params) {
    return SdkClients.adminClient().glossaryTerms().list(params);
  }

  protected GlossaryTerm getVersion(UUID id, Double version) {
    return SdkClients.adminClient().glossaryTerms().getVersion(id.toString(), version);
  }

  static Glossary createGlossary(TestNamespace ns, String name) {
    return SdkClients.adminClient()
        .glossaries()
        .create(new CreateGlossary().withName(ns.prefix(name)).withDescription("Deep glossary"));
  }

  static CreateGlossaryTerm termIn(String name, Glossary glossary) {
    return new CreateGlossaryTerm()
        .withName(name)
        .withGlossary(glossary.getFullyQualifiedName())
        .withDescription("Relation end " + name);
  }

  // One schema per test (an instance is per method): each service is a tracked root whose
  // recursive hard delete the test waits for after it ends, so a service per table multiplied it.
  DatabaseSchema bareTableSchema;

  DatabaseSchema bareTableSchema(TestNamespace ns) {
    if (bareTableSchema == null) {
      DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
      Database database =
          Databases.create()
              .name(ns.shortPrefix("br_db"))
              .in(service.getFullyQualifiedName())
              .execute();
      bareTableSchema = DatabaseSchemaTestFactory.create(ns, database.getFullyQualifiedName());
    }
    return bareTableSchema;
  }

  Table createBareTable(TestNamespace ns, String suffix) {
    CreateTable createTable =
        new CreateTable()
            .withName(ns.shortPrefix("br_tbl_" + suffix))
            .withDatabaseSchema(bareTableSchema(ns).getFullyQualifiedName())
            .withColumns(List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT)));
    return SdkClients.adminClient().tables().create(createTable);
  }

  Table createTableTaggedWithTerm(TestNamespace ns, GlossaryTerm term, String suffix) {
    OpenMetadataClient client = SdkClients.adminClient();
    Table table = createBareTable(ns, suffix);

    TagLabel termLabel =
        new TagLabel()
            .withTagFQN(term.getFullyQualifiedName())
            .withSource(TagLabel.TagSource.GLOSSARY)
            .withLabelType(TagLabel.LabelType.MANUAL)
            .withState(TagLabel.State.CONFIRMED);

    Table fetched = client.tables().get(table.getId().toString(), "tags");
    fetched.setTags(List.of(termLabel));
    Table tagged = client.tables().update(table.getId().toString(), fetched);
    assertTrue(
        tableHasTag(client, table.getId(), term.getFullyQualifiedName()),
        "Patched table should already have the glossary term applied");
    return tagged;
  }

  boolean tableHasTag(OpenMetadataClient client, UUID tableId, String tagFqn) {
    Table refreshed = client.tables().get(tableId.toString(), "tags");
    return refreshed.getTags() != null
        && refreshed.getTags().stream().anyMatch(t -> tagFqn.equals(t.getTagFQN()));
  }

  String deniedGlossaryOperationToken(
      TestNamespace ns, String suffix, MetadataOperation operation) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String prefix = ns.shortPrefix("gtNoEdit_" + suffix);
    Rule deny =
        new Rule()
            .withName("DenyGlossaryTermEdit")
            .withResources(List.of("All"))
            .withOperations(List.of(operation))
            .withEffect(Rule.Effect.DENY);
    final List<Rule> rules = new ArrayList<>(List.of(deny));
    if (operation == MetadataOperation.VIEW_BASIC) {
      rules.add(
          new Rule()
              .withName("AllowGlossaryTermCreate")
              .withResources(List.of("glossaryTerm"))
              .withOperations(List.of(MetadataOperation.CREATE))
              .withEffect(Rule.Effect.ALLOW));
    }
    Policy policy =
        admin.policies().create(new CreatePolicy().withName(prefix + "_pol").withRules(rules));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(prefix + "_role")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    Team team =
        admin
            .teams()
            .create(
                new CreateTeam()
                    .withName(prefix + "_team")
                    .withTeamType(CreateTeam.TeamType.GROUP)
                    .withDefaultRoles(List.of(role.getId())));
    String email = prefix + "@test.openmetadata.org";
    User user =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(prefix)
                    .withEmail(email)
                    .withTeams(List.of(team.getId())));
    return JwtAuthProvider.tokenFor(user.getEmail(), user.getEmail(), new String[] {}, 3600);
  }

  static TagLabel glossaryLabel(GlossaryTerm term) {
    return new TagLabel()
        .withTagFQN(term.getFullyQualifiedName())
        .withSource(TagLabel.TagSource.GLOSSARY)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }
}
