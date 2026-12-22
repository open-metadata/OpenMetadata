package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseServiceTestFactory;
import org.openmetadata.it.factories.PipelineServiceTestFactory;
import org.openmetadata.it.util.RbacPreferencesFixture;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateContextFile;
import org.openmetadata.schema.api.data.CreateFolder;
import org.openmetadata.schema.api.data.CreatePipeline;
import org.openmetadata.schema.api.data.CreateQuery;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.policies.CreatePolicy;
import org.openmetadata.schema.api.teams.CreateRole;
import org.openmetadata.schema.api.teams.CreateUser;
import org.openmetadata.schema.api.tests.CreateLogicalTestCases;
import org.openmetadata.schema.api.tests.CreateTestSuite;
import org.openmetadata.schema.auth.JWTAuthMechanism;
import org.openmetadata.schema.auth.JWTTokenExpiry;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Folder;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.Query;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.entity.services.PipelineService;
import org.openmetadata.schema.entity.teams.AuthenticationMechanism;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.Task;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.exceptions.ForbiddenException;
import org.openmetadata.sdk.fluent.builders.TestCaseBuilder;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.sdk.network.RequestOptions;
import org.openmetadata.sdk.services.drives.FolderService;
import org.openmetadata.service.Entity;
import org.openmetadata.service.util.ListCursors;

/**
 * A listing returns only the rows its caller may read, and a tag condition sees the tags of an
 * entity's inline children (columns, tasks). Each test restricts its own user with a deny rule on
 * a tag of its own classification, so nothing else in the run is affected.
 */
@Execution(ExecutionMode.CONCURRENT)
@ExtendWith(TestNamespaceExtension.class)
public class ListRowAuthorizationIT {

  @Test
  void aTableListingLeavesOutRowsADenyRuleRefusesAndStillFillsThePage(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String secret = secretTag(ns, "listing");
    OpenMetadataClient restricted = restrictedUser(ns, "listing", secret, Entity.TABLE);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    List<String> hidden = new ArrayList<>();
    for (int i = 1; i <= 3; i++) {
      hidden.add(
          createTable(admin, schema, "a_hidden_" + i, List.of(tag(secret)), List.of()).getName());
    }
    for (int i = 1; i <= 3; i++) {
      createTable(admin, schema, "b_visible_" + i, List.of(), List.of());
    }

    JsonNode firstPage = listTables(restricted, schema, "&limit=2");
    assertEquals(List.of("b_visible_1", "b_visible_2"), names(firstPage));
    // Nothing lies before the first page, so it offers no way back.
    assertNull(firstPage.path("paging").path("before").asText(null), firstPage.toString());
    String after = firstPage.path("paging").path("after").asText(null);
    assertNotNull(after, firstPage.toString());
    for (String name : hidden) {
      assertFalse(cursorText(after).contains(name), "cursor names a hidden row: " + after);
    }
    JsonNode secondPage =
        listTables(
            restricted,
            schema,
            "&limit=2&after=" + URLEncoder.encode(after, StandardCharsets.UTF_8));
    assertEquals(List.of("b_visible_3"), names(secondPage));
  }

  @Test
  void aFileListingOrderedByUpdateTimeLeavesOutAndDoesNotCountRowsADenyRuleRefuses(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String secret = secretTag(ns, "files");
    OpenMetadataClient restricted = restrictedUser(ns, "files", secret, Entity.CONTEXT_FILE);
    Folder folder =
        new FolderService(admin.getHttpClient())
            .create(new CreateFolder().withName(ns.prefix("lraFiles")));
    admin
        .contextFiles()
        .create(
            new CreateContextFile()
                .withName(ns.prefix("hiddenFile"))
                .withFolder(folder.getFullyQualifiedName())
                .withTags(List.of(tag(secret))));
    ContextFile visible =
        admin
            .contextFiles()
            .create(
                new CreateContextFile()
                    .withName(ns.prefix("visibleFile"))
                    .withFolder(folder.getFullyQualifiedName()));

    JsonNode ordered =
        list(
            restricted,
            "/v1/contextCenter/drive/files?orderBy=DESC&limit=10&folderId=" + folder.getId());
    assertEquals(List.of(visible.getName()), names(ordered));
    assertEquals(1, ordered.path("paging").path("total").asInt(), ordered.toString());
    JsonNode badge =
        list(
            restricted,
            "/v1/contextCenter/drive/folders/" + folder.getId() + "?fields=childrenCount");
    assertEquals(1, badge.path("childrenCount").asInt(), badge.toString());
  }

  /**
   * A file listing counts the files it lists under any policy. With ViewBasic on every file but
   * ViewAll only on untagged ones, a page asking for a field that needs ViewAll leaves the tagged
   * file out, and so must its total. The caller is a bot: a user also holds the organization's
   * unconditional ViewAll through their team, while a bot holds only its own roles.
   */
  @Test
  void aFileListingNeedingViewAllCountsOnlyTheFilesAConditionalViewAllLists(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String secret = secretTag(ns, "viewAll");
    OpenMetadataClient restricted = botViewingAllOnlyUntagged(ns, secret);
    Folder folder =
        new FolderService(admin.getHttpClient())
            .create(new CreateFolder().withName(ns.prefix("lraViewAll")));
    admin
        .contextFiles()
        .create(
            new CreateContextFile()
                .withName(ns.prefix("hiddenFile"))
                .withFolder(folder.getFullyQualifiedName())
                .withTags(List.of(tag(secret))));
    ContextFile visible =
        admin
            .contextFiles()
            .create(
                new CreateContextFile()
                    .withName(ns.prefix("visibleFile"))
                    .withFolder(folder.getFullyQualifiedName()));

    String files =
        "/v1/contextCenter/drive/files?limit=10&fields=memoryCount&folderId=" + folder.getId();
    for (String listing : List.of(files, files + "&orderBy=DESC")) {
      JsonNode page = list(restricted, listing);
      assertEquals(List.of(visible.getName()), names(page), listing);
      assertEquals(1, page.path("paging").path("total").asInt(), listing + " " + page);
    }
  }

  @Test
  void aFolderContentsLeavesOutAndDoesNotCountFilesADenyRuleRefuses(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String secret = secretTag(ns, "contents");
    OpenMetadataClient restricted = restrictedUser(ns, "contents", secret, Entity.CONTEXT_FILE);
    FolderService folders = new FolderService(admin.getHttpClient());
    Folder parent = folders.create(new CreateFolder().withName(ns.prefix("lraParent")));
    Folder child =
        folders.create(
            new CreateFolder()
                .withName(ns.prefix("lraChild"))
                .withParent(parent.getFullyQualifiedName()));
    admin
        .contextFiles()
        .create(
            new CreateContextFile()
                .withName(ns.prefix("hiddenFile"))
                .withFolder(child.getFullyQualifiedName())
                .withTags(List.of(tag(secret))));
    ContextFile visible =
        admin
            .contextFiles()
            .create(
                new CreateContextFile()
                    .withName(ns.prefix("visibleFile"))
                    .withFolder(child.getFullyQualifiedName()));

    JsonNode parentContents = list(restricted, contentsPath(parent));
    assertEquals(
        1,
        parentContents.path("folders").path(0).path("childrenCount").asInt(),
        parentContents.toString());
    JsonNode childContents = list(restricted, contentsPath(child));
    assertEquals(List.of(visible.getName()), names(childContents.path("files")));
    assertEquals(1, childContents.path("childrenFileCount").asInt(), childContents.toString());
  }

  @Test
  void aFolderContentsLeavesOutSubfoldersADenyRuleRefuses(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String secret = secretTag(ns, "subfolders");
    OpenMetadataClient restricted = restrictedUser(ns, "subfolders", secret, Entity.FOLDER);
    FolderService folders = new FolderService(admin.getHttpClient());
    Folder parent = folders.create(new CreateFolder().withName(ns.prefix("lraSubParent")));
    folders.create(
        new CreateFolder()
            .withName(ns.prefix("hiddenSub"))
            .withParent(parent.getFullyQualifiedName())
            .withTags(List.of(tag(secret))));
    Folder visible =
        folders.create(
            new CreateFolder()
                .withName(ns.prefix("visibleSub"))
                .withParent(parent.getFullyQualifiedName()));
    folders.create(
        new CreateFolder()
            .withName(ns.prefix("hiddenGrandchild"))
            .withParent(visible.getFullyQualifiedName())
            .withTags(List.of(tag(secret))));

    JsonNode contents = list(restricted, contentsPath(parent));
    assertEquals(List.of(visible.getName()), names(contents.path("folders")));
    assertEquals(List.of(), names(contents.path("folders").path(0).path("children")));
    assertEquals(1, contents.path("childrenFolderCount").asInt(), contents.toString());
    assertEquals(List.of(visible.getName()), names(contents.path("folder").path("children")));
    JsonNode got = list(restricted, folderPath(parent) + "?fields=children");
    assertEquals(List.of(visible.getName()), names(got.path("children")));
    JsonNode listed = listedFolder(restricted, parent);
    assertEquals(List.of(visible.getName()), names(listed.path("children")));
  }

  private static String folderPath(Folder folder) {
    return "/v1/contextCenter/drive/folders/" + folder.getId();
  }

  /** {@code folder} as the folder listing returns it, paging until it appears. */
  private static JsonNode listedFolder(OpenMetadataClient client, Folder folder) throws Exception {
    String after = null;
    do {
      String query =
          "?fields=children&limit=100"
              + (after == null ? "" : "&after=" + URLEncoder.encode(after, StandardCharsets.UTF_8));
      JsonNode page = list(client, "/v1/contextCenter/drive/folders" + query);
      for (JsonNode row : page.path("data")) {
        if (folder.getId().toString().equals(row.path("id").asText())) {
          return row;
        }
      }
      after = page.path("paging").path("after").asText(null);
    } while (after != null);
    throw new AssertionError("folder " + folder.getName() + " is not listed");
  }

  private static String contentsPath(Folder folder) {
    return "/v1/contextCenter/drive/folders/" + folder.getId() + "/contents";
  }

  @Test
  void aColumnTagDeniesTheTableWhateverFieldsAreRequested(TestNamespace ns) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String secret = secretTag(ns, "column");
    OpenMetadataClient restricted = restrictedUser(ns, "column", secret, Entity.TABLE);
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table table = createTable(admin, schema, "column_tagged", List.of(), List.of(tag(secret)));

    assertThrows(ForbiddenException.class, () -> restricted.tables().get(table.getId().toString()));
    assertThrows(
        ForbiddenException.class,
        () -> restricted.tables().get(table.getId().toString(), "owners"));
    assertEquals(List.of(), names(listTables(restricted, schema, "&limit=10")));
  }

  @Test
  void aTaskTagDeniesThePipeline(TestNamespace ns) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String secret = secretTag(ns, "task");
    OpenMetadataClient restricted = restrictedUser(ns, "task", secret, Entity.PIPELINE);
    PipelineService service = PipelineServiceTestFactory.createAirflow(ns);
    Pipeline pipeline =
        admin
            .pipelines()
            .create(
                new CreatePipeline()
                    .withName(ns.prefix("taskTagged"))
                    .withService(service.getFullyQualifiedName())
                    .withTasks(
                        List.of(new Task().withName("extract").withTags(List.of(tag(secret))))));

    assertThrows(
        ForbiddenException.class, () -> restricted.pipelines().get(pipeline.getId().toString()));
  }

  @Test
  void aTestSuiteListingLeavesOutTestCasesTheirItemEndpointRefuses(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String secret = secretTag(ns, "suite");
    OpenMetadataClient restricted = cleanedUpRestrictedUser(ns, "suite", secret, Entity.TABLE);
    // A table's basic suite is named after its FQN, which the namespace prefix pushes past the
    // column limit.
    String shortId = ns.uniqueShortId();
    DatabaseSchema schema =
        DatabaseSchemaTestFactory.createSimpleWithName(
            "s_" + shortId,
            ns,
            DatabaseServiceTestFactory.createPostgresWithName("lra_" + shortId, ns));
    TestCase hidden =
        tableTest(ns, createTable(admin, schema, "suite_secret", List.of(tag(secret)), List.of()));
    TestCase shown = tableTest(ns, createTable(admin, schema, "suite_open", List.of(), List.of()));
    TestSuite suite =
        ns.trackRoot(
            Entity.TEST_SUITE,
            admin
                .testSuites()
                .create(new CreateTestSuite().withName("lra_suite_" + ns.uniqueShortId())));
    admin
        .testCases()
        .addToLogicalTestSuite(
            new CreateLogicalTestCases()
                .withTestSuiteId(suite.getId())
                .withTestCaseIds(List.of(hidden.getId(), shown.getId())));

    assertThrows(
        ForbiddenException.class, () -> restricted.testCases().get(hidden.getId().toString()));
    assertEquals(
        List.of(shown.getName()),
        names(
            list(
                restricted,
                "/v1/dataQuality/testCases?testSuiteId="
                    + suite.getId()
                    + "&fields=testCaseResult&limit=10")));
  }

  @Test
  void aQueryListingOfATableLeavesOutQueriesTheirItemEndpointRefuses(TestNamespace ns)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String secret = secretTag(ns, "query");
    OpenMetadataClient restricted = cleanedUpRestrictedUser(ns, "query", secret, Entity.QUERY);
    DatabaseService service = DatabaseServiceTestFactory.createPostgres(ns);
    Table table =
        createTable(
            admin,
            DatabaseSchemaTestFactory.createSimple(ns, service),
            "queried",
            List.of(),
            List.of());
    Query hidden = queryOn(ns, service, table, List.of(tag(secret)));
    Query shown = queryOn(ns, service, table, List.of());

    assertThrows(
        ForbiddenException.class, () -> restricted.queries().get(hidden.getId().toString()));
    assertEquals(
        List.of(shown.getName()),
        names(
            list(
                restricted,
                "/v1/queries?entityId=" + table.getId() + "&entityType=table&limit=10")));
  }

  private static TestCase tableTest(TestNamespace ns, Table table) {
    return TestCaseBuilder.create(SdkClients.adminClient())
        .name("lra_test_" + ns.uniqueShortId())
        .forTable(table)
        .testDefinition("tableRowCountToEqual")
        .parameter("value", "100")
        .create();
  }

  private static Query queryOn(
      TestNamespace ns, DatabaseService service, Table table, List<TagLabel> tags) {
    String name = "lra_query_" + ns.uniqueShortId();
    return SdkClients.adminClient()
        .queries()
        .create(
            new CreateQuery()
                .withName(name)
                .withQuery("SELECT id FROM " + table.getFullyQualifiedName() + " -- " + name)
                .withService(service.getFullyQualifiedName())
                .withQueryUsedIn(List.of(table.getEntityReference()))
                .withQueryDate(System.currentTimeMillis())
                .withTags(tags));
  }

  private static JsonNode list(OpenMetadataClient client, String path) throws Exception {
    return JsonUtils.readTree(client.getHttpClient().executeForString(HttpMethod.GET, path, null));
  }

  private static String secretTag(TestNamespace ns, String suffix) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Classification classification =
        admin
            .classifications()
            .create(
                new CreateClassification()
                    .withName("lra_" + suffix + "_" + UUID.randomUUID().toString().substring(0, 8))
                    .withDescription("Classification for row authorization tests"));
    ns.trackRoot(Entity.CLASSIFICATION, classification);
    Tag tag =
        admin
            .tags()
            .create(
                new CreateTag()
                    .withName("secret")
                    .withDescription("Tag a deny rule hides")
                    .withClassification(classification.getFullyQualifiedName()));
    return tag.getFullyQualifiedName();
  }

  private static OpenMetadataClient restrictedUser(
      TestNamespace ns, String suffix, String secretTag, String resource) {
    return userWithRole(ns, suffix, denySecretRole(ns, suffix, secretTag, resource).role());
  }

  /** {@link #restrictedUser} whose policy and role are deleted after the test as well. */
  private static OpenMetadataClient cleanedUpRestrictedUser(
      TestNamespace ns, String suffix, String secretTag, String resource) {
    DenySecretRole denySecret = denySecretRole(ns, suffix, secretTag, resource);
    ns.trackRoot(Entity.POLICY, denySecret.policy());
    ns.trackRoot(Entity.ROLE, denySecret.role());
    return userWithRole(ns, suffix, denySecret.role());
  }

  private record DenySecretRole(Policy policy, Role role) {}

  private static DenySecretRole denySecretRole(
      TestNamespace ns, String suffix, String secretTag, String resource) {
    OpenMetadataClient admin = SdkClients.adminClient();
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(ns.prefix(suffix + "DenySecret"))
                    .withDescription("Hides what carries the secret tag")
                    .withRules(
                        List.of(
                            new Rule()
                                .withName("denySecret")
                                .withResources(List.of(resource))
                                .withOperations(List.of(MetadataOperation.ALL))
                                .withEffect(Rule.Effect.DENY)
                                .withCondition("matchAnyTag('" + secretTag + "')"))));
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.prefix(suffix + "DenySecretRole"))
                    .withDescription("Role hiding the secret tag")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    return new DenySecretRole(policy, role);
  }

  private static OpenMetadataClient userWithRole(TestNamespace ns, String suffix, Role role) {
    OpenMetadataClient admin = SdkClients.adminClient();
    String name = "lra_" + suffix + "_" + UUID.randomUUID().toString().substring(0, 8);
    String email = name + "@test.openmetadata.org";
    ns.trackRoot(
        Entity.USER,
        admin
            .users()
            .create(
                new CreateUser().withName(name).withEmail(email).withRoles(List.of(role.getId()))));
    return SdkClients.createClient(email, email, new String[] {});
  }

  /**
   * A bot whose only role grants ViewBasic on every file and ViewAll on files without {@code
   * secretTag}. A bot is created with the default bot role, which grants ViewAll on everything, so
   * its roles are replaced by this one afterwards.
   */
  private static OpenMetadataClient botViewingAllOnlyUntagged(TestNamespace ns, String secretTag)
      throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    Policy policy =
        admin
            .policies()
            .create(
                new CreatePolicy()
                    .withName(ns.prefix("viewAllUntagged"))
                    .withDescription("ViewBasic on every file, ViewAll on untagged ones")
                    .withRules(
                        List.of(
                            fileRule("viewBasic", MetadataOperation.VIEW_BASIC, null),
                            fileRule(
                                "viewAllUntagged",
                                MetadataOperation.VIEW_ALL,
                                "!matchAnyTag('" + secretTag + "')"))));
    ns.trackRoot(Entity.POLICY, policy);
    Role role =
        admin
            .roles()
            .create(
                new CreateRole()
                    .withName(ns.prefix("viewAllUntaggedRole"))
                    .withDescription("Role viewing all of untagged files only")
                    .withPolicies(List.of(policy.getFullyQualifiedName())));
    ns.trackRoot(Entity.ROLE, role);
    return botWithOnlyRole(ns, role);
  }

  private static OpenMetadataClient botWithOnlyRole(TestNamespace ns, Role role) throws Exception {
    OpenMetadataClient admin = SdkClients.adminClient();
    String name = "lra_bot_" + UUID.randomUUID().toString().substring(0, 8);
    String email = name + "@test.openmetadata.org";
    User bot =
        admin
            .users()
            .create(
                new CreateUser()
                    .withName(name)
                    .withEmail(email)
                    .withIsBot(true)
                    .withAuthenticationMechanism(
                        new AuthenticationMechanism()
                            .withAuthType(AuthenticationMechanism.AuthType.JWT)
                            .withConfig(
                                new JWTAuthMechanism()
                                    .withJWTTokenExpiry(JWTTokenExpiry.Unlimited)))
                    .withRoles(List.of(role.getId())));
    ns.trackRoot(Entity.USER, bot.getId());
    admin
        .getHttpClient()
        .executeForString(
            HttpMethod.PATCH,
            "/v1/users/" + bot.getId(),
            "[{\"op\":\"replace\",\"path\":\"/roles\",\"value\":[{\"id\":\""
                + role.getId()
                + "\",\"type\":\"role\"}]}]",
            RequestOptions.builder().header("Content-Type", "application/json-patch+json").build());
    return SdkClients.createClient(email, email, new String[] {});
  }

  @Test
  @ResourceLock(SharedResourceLocks.RBAC_LIST_APIS)
  void tagConditionalRegistryGrantCountsOnlyReadableSkillsInBothDirections(TestNamespace ns)
      throws Exception {
    final var admin = SdkClients.adminClient();
    final String allowedTag = secretTag(ns, "registry");
    final var rule =
        new Rule()
            .withName("viewTaggedSkills")
            .withResources(List.of(Entity.AI_SKILL))
            .withOperations(List.of(MetadataOperation.VIEW_BASIC))
            .withEffect(Rule.Effect.ALLOW)
            .withCondition("matchAnyTag('" + allowedTag + "')");
    final var readSource =
        new Rule()
            .withName("viewSource")
            .withResources(List.of(Entity.TABLE))
            .withOperations(List.of(MetadataOperation.VIEW_BASIC))
            .withEffect(Rule.Effect.ALLOW);
    final var schema = DatabaseSchemaTestFactory.createSimple(ns);
    final var source = createTable(admin, schema, ns.shortPrefix("source"), List.of(), List.of());
    final Policy policy =
        ns.trackRoot(
            Entity.POLICY,
            admin
                .policies()
                .create(
                    new CreatePolicy()
                        .withName(ns.prefix("tagPolicy"))
                        .withRules(List.of(rule, readSource))));
    final Role role =
        ns.trackRoot(
            Entity.ROLE,
            admin
                .roles()
                .create(
                    new CreateRole()
                        .withName(ns.prefix("tagRole"))
                        .withPolicies(List.of(policy.getFullyQualifiedName()))));
    final var reader = botWithOnlyRole(ns, role);
    final List<String> visible = new ArrayList<>();
    final String prefix = ns.shortPrefix("skill");
    for (int i = 0; i < 5; i++) {
      final String name = prefix + i;
      final var request =
          Map.of(
              "name",
              name,
              "instructions",
              "metadata readers cannot read this",
              "dataSources",
              List.of(source.getEntityReference()),
              "tags",
              i % 2 == 1 ? List.of(tag(allowedTag)) : List.of());
      final JsonNode skill =
          admin.getHttpClient().execute(HttpMethod.POST, "/v1/aiSkills", request, JsonNode.class);
      final String path = "/v1/aiSkills/" + skill.get("id").asText();
      ns.trackRoot(Entity.AI_SKILL, UUID.fromString(skill.get("id").asText()));
      if (i % 2 == 1) {
        assertEquals(name, registryGet(reader, path).get("name").asText());
        visible.add(name);
      } else {
        assertThrows(ForbiddenException.class, () -> registryGet(reader, path));
      }
    }
    admin.tables().delete(source.getId().toString());
    final var surface = RbacPreferencesFixture.Surface.LIST_APIS;
    final boolean original = RbacPreferencesFixture.isEnforced(admin, surface);
    try {
      for (boolean enabled : List.of(false, true)) {
        RbacPreferencesFixture.enforce(admin, surface, enabled);
        assertEquals(2, registryGet(reader, "/v1/aiSkills?limit=0").at("/paging/total").asInt(-1));
        final String list = "/v1/aiSkills?limit=1";
        final String withSources = list + "&fields=dataSources";
        assertEquals(0, registryGet(reader, withSources).at("/data/0/dataSources").size());
        final var deletedSource =
            registryGet(reader, withSources + "&include=all").at("/data/0/dataSources/0");
        assertEquals(source.getId().toString(), deletedSource.path("id").asText());
        assertTrue(deletedSource.path("deleted").asBoolean());
        assertReadableSkillPages(reader, list, visible);
        assertThrows(ForbiddenException.class, () -> registryGet(reader, list + "&fields=files"));
      }
      admin
          .getHttpClient()
          .executeForString(HttpMethod.DELETE, "/v1/aiSkills/name/" + visible.getLast(), null);
      assertSparseSkillPages(reader, prefix, visible);
    } finally {
      RbacPreferencesFixture.enforce(admin, surface, original);
    }
  }

  private static void assertSparseSkillPages(
      OpenMetadataClient reader, String prefix, List<String> visible) {
    final var dao = Entity.getCollectionDAO().aiSkillDAO();
    // Place more than the generic refill budget between the two readable skills.
    final var hidden = deletedUntaggedSkills(prefix + "2_hidden_");
    try {
      dao.insertMany(hidden);
      final String all = "/v1/aiSkills?include=all";
      final var count = registryGet(reader, all + "&limit=0");
      assertEquals(List.of(), names(count));
      assertEquals(2, count.at("/paging/total").asInt(-1));
      assertNull(count.at("/paging/before").textValue());
      assertNull(count.at("/paging/after").textValue());
      assertReadableSkillPages(reader, all + "&limit=1", visible);
      final var deleted = registryGet(reader, "/v1/aiSkills?include=deleted&limit=1");
      assertEquals(List.of(visible.getLast()), names(deleted));
      assertEquals(1, deleted.at("/paging/total").asInt(-1));
      final var live = registryGet(reader, "/v1/aiSkills?limit=1");
      assertEquals(List.of(visible.getFirst()), names(live));
      assertEquals(1, live.at("/paging/total").asInt(-1));
    } finally {
      dao.deleteByIds(hidden.stream().map(EntityInterface::getId).toList());
    }
  }

  private static List<EntityInterface<?>> deletedUntaggedSkills(String prefix) {
    final List<EntityInterface<?>> hidden = new ArrayList<>();
    for (int i = 0; i < 1001; i++) {
      final String name = prefix + i;
      hidden.add(
          new AISkill()
              .withId(UUID.randomUUID())
              .withName(name)
              .withFullyQualifiedName(name)
              .withInstructions("Hidden skill")
              .withUpdatedBy("admin")
              .withUpdatedAt(1L)
              .withDeleted(true));
    }
    return hidden;
  }

  private static void assertReadableSkillPages(
      OpenMetadataClient reader, String list, List<String> visible) {
    final var first = registryGet(reader, list);
    assertEquals(List.of(visible.getFirst()), names(first));
    assertEquals(visible.size(), first.at("/paging/total").asInt(-1));
    assertNull(first.at("/paging/before").textValue());
    final var last = registryGet(reader, list + "&after=" + skillCursor(first, "after"));
    assertEquals(List.of(visible.getLast()), names(last));
    assertEquals(visible.size(), last.at("/paging/total").asInt(-1));
    assertNull(last.at("/paging/after").textValue());
    final var back = registryGet(reader, list + "&before=" + skillCursor(last, "before"));
    assertEquals(names(first), names(back));
    assertEquals(visible.size(), back.at("/paging/total").asInt(-1));
    assertNull(back.at("/paging/before").textValue());
    assertNotNull(back.at("/paging/after").textValue());
  }

  private static String skillCursor(JsonNode page, String direction) {
    final String cursor = page.at("/paging/" + direction).textValue();
    assertNotNull(cursor);
    if (!ListCursors.isSealed(cursor)) {
      final var key = JsonUtils.readTree(cursorText(cursor));
      assertEquals(page.at("/data/0/name"), key.path("name"));
      assertEquals(page.at("/data/0/id"), key.path("id"));
    }
    return URLEncoder.encode(cursor, StandardCharsets.UTF_8);
  }

  private static JsonNode registryGet(OpenMetadataClient client, String path) {
    return client.getHttpClient().execute(HttpMethod.GET, path, null, JsonNode.class);
  }

  private static Rule fileRule(String name, MetadataOperation operation, String condition) {
    return new Rule()
        .withName(name)
        .withResources(List.of(Entity.CONTEXT_FILE))
        .withOperations(List.of(operation))
        .withEffect(Rule.Effect.ALLOW)
        .withCondition(condition);
  }

  private static Table createTable(
      OpenMetadataClient admin,
      DatabaseSchema schema,
      String name,
      List<TagLabel> tableTags,
      List<TagLabel> columnTags) {
    return admin
        .tables()
        .create(
            new CreateTable()
                .withName(name)
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withTags(tableTags)
                .withColumns(
                    List.of(
                        new Column()
                            .withName("id")
                            .withDataType(ColumnDataType.INT)
                            .withTags(columnTags))));
  }

  private static TagLabel tag(String fqn) {
    return new TagLabel()
        .withTagFQN(fqn)
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  private static JsonNode listTables(OpenMetadataClient client, DatabaseSchema schema, String query)
      throws Exception {
    String path =
        "/v1/tables?databaseSchema="
            + URLEncoder.encode(schema.getFullyQualifiedName(), StandardCharsets.UTF_8)
            + query;
    return JsonUtils.readTree(client.getHttpClient().executeForString(HttpMethod.GET, path, null));
  }

  private static List<String> names(JsonNode page) {
    JsonNode rows = page.isArray() ? page : page.path("data");
    List<String> names = new ArrayList<>();
    rows.forEach(row -> names.add(row.path("name").asText()));
    return names;
  }

  /** The text a cursor carries: a sealed cursor carries none. */
  private static String cursorText(String cursor) {
    try {
      return new String(java.util.Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException sealed) {
      return "";
    }
  }
}
