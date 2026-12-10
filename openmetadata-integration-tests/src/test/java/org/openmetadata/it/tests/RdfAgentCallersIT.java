package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.util.NamespaceCleanup;
import org.openmetadata.it.util.RbacPreferencesFixture;
import org.openmetadata.it.util.RdfAccessFixtures;
import org.openmetadata.it.util.RdfGraphAssertions;
import org.openmetadata.it.util.RdfTestUtils;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.classification.CreateClassification;
import org.openmetadata.schema.api.classification.CreateTag;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.api.rdf.AgentSparqlBinding;
import org.openmetadata.schema.api.rdf.AgentSparqlCompletenessStatus;
import org.openmetadata.schema.api.rdf.AgentSparqlQuery;
import org.openmetadata.schema.api.rdf.AgentSparqlResponse;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.Role;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.rdf.RdfRepository;

/**
 * What {@code POST /v1/rdf/sparql/agent} returns to each kind of caller, over real HTTP with real
 * credentials, a real Fuseki and the real projection of two tables, one of which carries a tag
 * that a deny policy refuses.
 *
 * <p>The callers are a user whose policy denies the tag, an administrator, a bot whose policy
 * denies the tag, an administrator bot, a bot that is allowed to impersonate and sends the
 * impersonation header naming the restricted user, and that same bot acting as itself.
 */
@Isolated
@Execution(ExecutionMode.SAME_THREAD)
class RdfAgentCallersIT {
  private static final String AGENT_PATH = "/v1/rdf/sparql/agent";
  private static final String IMPERSONATE_HEADER = "X-Impersonate-User";
  private static final String PREFIXES = "PREFIX om: <https://open-metadata.org/ontology/>\n";
  private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(60);

  private static final TestNamespace NAMESPACE = new TestNamespace("RdfAgentCallersIT");
  private static final RdfAccessFixtures FIXTURES = new RdfAccessFixtures("rdfcaller");
  private static final String SUFFIX = FIXTURES.suffix();
  private static final String CANARY = "qvxcanary" + SUFFIX;

  private static Runnable restoreEnforcement;
  private static String schemaFqn;
  private static String tagFqn;
  private static Table visibleTable;
  private static Table refusedTable;
  private static List<Caller> callers;

  /**
   * One credential, plus the header the call carries. {@code seesRefusedTable} is the expectation
   * the tests check the server against.
   */
  private record Caller(
      String label,
      String token,
      String impersonatedUser,
      String effectiveUser,
      boolean isBot,
      boolean isAdmin,
      boolean seesRefusedTable) {
    @Override
    public String toString() {
      return label;
    }

    Set<String> expectedTableFqns() {
      return seesRefusedTable
          ? Set.of(visibleTable.getFullyQualifiedName(), refusedTable.getFullyQualifiedName())
          : Set.of(visibleTable.getFullyQualifiedName());
    }

    Set<String> expectedTaggedTableFqns() {
      return seesRefusedTable ? Set.of(refusedTable.getFullyQualifiedName()) : Set.of();
    }
  }

  @BeforeAll
  static void seedTheGraphAndTheCallers() {
    assumeTrue(RdfTestUtils.isRdfEnabled(), "Requires the RDF integration-test profile");
    assertTrue(
        RdfRepository.getInstanceOrNull() != null && RdfRepository.getInstanceOrNull().isEnabled(),
        "The RDF test profile must start the server with RDF enabled");
    NAMESPACE.setMethodId("fixture");
    seedTables();
    callers = createCallers();
    FIXTURES.markProjectionReady();
    awaitProjectionOf(visibleTable, refusedTable);
    restoreEnforcement =
        RbacPreferencesFixture.enforceUntilRestored(
            SdkClients.adminClient(), RbacPreferencesFixture.Surface.KNOWLEDGE_GRAPH);
  }

  @AfterAll
  static void removeTheFixtures() {
    if (restoreEnforcement != null) {
      restoreEnforcement.run();
    }
    FIXTURES.close();
    NamespaceCleanup.deleteRoots(NAMESPACE.drainTrackedRoots());
  }

  static Stream<Caller> allCallers() {
    return callers.stream();
  }

  static Stream<Caller> restrictedCallers() {
    return callers.stream().filter(caller -> !caller.seesRefusedTable());
  }

  static Stream<Caller> privilegedCallers() {
    return callers.stream().filter(Caller::seesRefusedTable);
  }

  @ParameterizedTest
  @MethodSource("allCallers")
  void credentialBelongsToTheCallerItIsMeantFor(final Caller caller) throws Exception {
    final HttpResponse<String> response = send("GET", "/v1/users/loggedInUser", caller, null);

    assertEquals(200, response.statusCode(), response.body());
    final User loggedIn = JsonUtils.readValue(response.body(), User.class);
    assertEquals(caller.effectiveUser(), loggedIn.getName());
    assertEquals(caller.isBot(), Boolean.TRUE.equals(loggedIn.getIsBot()));
    assertEquals(caller.isAdmin(), Boolean.TRUE.equals(loggedIn.getIsAdmin()));
  }

  @ParameterizedTest
  @MethodSource("allCallers")
  void tableQueryBindingsAreTheTablesTheCallerMayView(final Caller caller) throws Exception {
    final AgentSparqlResponse response = query(caller, tablesQuery());

    assertEquals(caller.expectedTableFqns(), fqnsOf(response));
    assertEquals(
        caller.expectedTableFqns().size(),
        response.getResults().getBindings().size(),
        "duplicates");
  }

  @ParameterizedTest
  @MethodSource("allCallers")
  void countQueryAgreesWithTheTableBindings(final Caller caller) throws Exception {
    final AgentSparqlResponse bindings = query(caller, tablesQuery());
    final AgentSparqlResponse count = query(caller, countQuery());

    final List<AgentSparqlBinding> rows = count.getResults().getBindings();
    assertEquals(1, rows.size());
    assertEquals(String.valueOf(fqnsOf(bindings).size()), valueOf(rows.getFirst(), "total"));
    assertEquals(
        String.valueOf(caller.expectedTableFqns().size()), valueOf(rows.getFirst(), "total"));
  }

  /** The tables are reached only as the subject of a tag match: no {@code om:Table} pattern. */
  @ParameterizedTest
  @MethodSource("allCallers")
  void tagMatchWithoutATablePatternReturnsTheVisibleTaggedTables(final Caller caller)
      throws Exception {
    final AgentSparqlResponse response = query(caller, taggedTablesQuery());

    assertEquals(caller.expectedTaggedTableFqns(), fqnsOf(response));
  }

  @ParameterizedTest
  @MethodSource("restrictedCallers")
  void refusedTableIsNamedNowhereInTheResponses(final Caller caller) throws Exception {
    for (final String sparql : everyQueryShape()) {
      final String body = body(caller, sparql);

      final Set<String> leaked =
          refusedForms().stream()
              .filter(form -> body.toLowerCase(Locale.ROOT).contains(form.toLowerCase(Locale.ROOT)))
              .collect(Collectors.toSet());
      assertEquals(Set.of(), leaked, caller + " leaked through: " + sparql);
    }
  }

  /** The scan above only proves something if a caller who may see the table does get its names. */
  @ParameterizedTest
  @MethodSource("privilegedCallers")
  void refusedTableIsInTheResponsesOfCallersWhoMayView(final Caller caller) throws Exception {
    final String body = body(caller, tablesQuery()) + body(caller, taggedTablesQuery());

    assertTrue(body.contains(refusedTable.getFullyQualifiedName()), body);
    assertTrue(body.contains(refusedTable.getId().toString()), body);
  }

  @ParameterizedTest
  @MethodSource("allCallers")
  void everyResponseIsComplete(final Caller caller) throws Exception {
    for (final String sparql : everyQueryShape()) {
      final AgentSparqlResponse response = parse(body(caller, sparql));

      assertEquals(
          AgentSparqlCompletenessStatus.COMPLETE,
          response.getMetadata().getCompleteness().getStatus(),
          sparql);
    }
  }

  /**
   * The documented bypass: with graph enforcement off a caller is not filtered. It shows the other
   * tests see the per-caller filter and not some other reason the table is missing.
   */
  @Test
  void switchingGraphEnforcementOffLetsTheRestrictedCallerSeeTheRefusedTable() throws Exception {
    final Caller restricted = callers.getFirst();
    final boolean wasEnforced =
        RbacPreferencesFixture.enforce(
            SdkClients.adminClient(), RbacPreferencesFixture.Surface.KNOWLEDGE_GRAPH, false);
    try {
      assertEquals(
          Set.of(visibleTable.getFullyQualifiedName(), refusedTable.getFullyQualifiedName()),
          fqnsOf(query(restricted, tablesQuery())));
    } finally {
      RbacPreferencesFixture.enforce(
          SdkClients.adminClient(), RbacPreferencesFixture.Surface.KNOWLEDGE_GRAPH, wasEnforced);
    }

    assertEquals(
        Set.of(visibleTable.getFullyQualifiedName()), fqnsOf(query(restricted, tablesQuery())));
  }

  private static void seedTables() {
    final var admin = SdkClients.adminClient();
    final DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(NAMESPACE);
    schemaFqn = schema.getFullyQualifiedName();
    final Classification classification =
        NAMESPACE.trackRoot(
            Entity.CLASSIFICATION,
            admin
                .classifications()
                .create(
                    new CreateClassification()
                        .withName("rdfcaller_" + SUFFIX)
                        .withDescription("Classification for per-caller graph tests")));
    tagFqn =
        admin
            .tags()
            .create(
                new CreateTag()
                    .withName("sensitive")
                    .withDescription("Tag a deny rule refuses")
                    .withClassification(classification.getFullyQualifiedName()))
            .getFullyQualifiedName();
    visibleTable = createTable(schema, "open_orders_" + SUFFIX, List.of(), "Order facts");
    refusedTable =
        createTable(
            schema,
            "refused_payroll_" + SUFFIX,
            List.of(
                new TagLabel().withTagFQN(tagFqn).withSource(TagLabel.TagSource.CLASSIFICATION)),
            "Payroll facts " + CANARY);
  }

  private static Table createTable(
      final DatabaseSchema schema,
      final String name,
      final List<TagLabel> tags,
      final String description) {
    final List<Column> columns =
        tags.isEmpty()
            ? List.of(new Column().withName("id").withDataType(ColumnDataType.INT))
            : List.of(
                new Column().withName("id").withDataType(ColumnDataType.INT),
                new Column().withName(CANARY + "_code").withDataType(ColumnDataType.INT));
    return SdkClients.adminClient()
        .tables()
        .create(
            new CreateTable()
                .withName(name)
                .withDescription(description)
                .withDatabaseSchema(schema.getFullyQualifiedName())
                .withColumns(columns)
                .withTags(tags));
  }

  private static List<Caller> createCallers() {
    final Role grant =
        FIXTURES.roleWithRules(
            "grant",
            List.of(
                RdfAccessFixtures.allowRule("viewEverything", MetadataOperation.VIEW_ALL, "All"),
                RdfAccessFixtures.allowRule(
                    "runSparql", MetadataOperation.EXECUTE_SPARQL_QUERY, Entity.RDF)));
    final Role denyTag =
        FIXTURES.denyRole(MetadataOperation.ALL, Entity.TABLE, "matchAnyTag('" + tagFqn + "')");
    final List<UUID> restrictedRoles = List.of(grant.getId(), denyTag.getId());

    final String restrictedUser = FIXTURES.userName("restricted");
    final String restrictedToken = FIXTURES.userToken("restricted", restrictedRoles);
    final String plainBotToken = FIXTURES.botToken("plainbot", restrictedRoles);
    final String adminBotToken = FIXTURES.botToken("adminbot", List.of(), true, false);
    final String agentBotToken = FIXTURES.botToken("agentbot", List.of(grant.getId()), false, true);
    final String agentBot = FIXTURES.botUserName("agentbot");
    return List.of(
        new Caller("restricted user", restrictedToken, null, restrictedUser, false, false, false),
        new Caller("admin", SdkClients.getAdminToken(), null, "admin", false, true, true),
        new Caller(
            "non-admin bot",
            plainBotToken,
            null,
            FIXTURES.botUserName("plainbot"),
            true,
            false,
            false),
        new Caller(
            "admin bot", adminBotToken, null, FIXTURES.botUserName("adminbot"), true, true, true),
        new Caller(
            "agent bot impersonating the restricted user",
            agentBotToken,
            restrictedUser,
            restrictedUser,
            false,
            false,
            false),
        new Caller("agent bot as itself", agentBotToken, null, agentBot, true, false, true));
  }

  private static void awaitProjectionOf(final Table... tables) {
    for (final Table table : tables) {
      RdfGraphAssertions.awaitPresent(
          RdfGraphAssertions.iri(Entity.TABLE, table)
              + " a "
              + RdfGraphAssertions.om("Table")
              + " ; "
              + RdfGraphAssertions.om("fullyQualifiedName")
              + " \""
              + table.getFullyQualifiedName()
              + "\"");
    }
    RdfGraphAssertions.awaitPresent(
        RdfGraphAssertions.iri(Entity.TABLE, refusedTable)
            + " "
            + RdfGraphAssertions.om("hasTag")
            + " ?tag . ?tag "
            + RdfGraphAssertions.om("fullyQualifiedName")
            + " \""
            + tagFqn
            + "\"");
  }

  private static String tablesQuery() {
    return "SELECT DISTINCT ?table ?fqn WHERE { ?table a om:Table ; om:fullyQualifiedName ?fqn . "
        + inSchema()
        + " }";
  }

  private static String countQuery() {
    return "SELECT (COUNT(DISTINCT ?table) AS ?total) WHERE { ?table a om:Table ;"
        + " om:fullyQualifiedName ?fqn . "
        + inSchema()
        + " }";
  }

  private static String taggedTablesQuery() {
    return "SELECT DISTINCT ?table ?fqn WHERE { ?table om:hasTag ?tag ; om:fullyQualifiedName ?fqn ."
        + " ?tag om:fullyQualifiedName \""
        + tagFqn
        + "\" . "
        + inSchema()
        + " }";
  }

  /** Every statement whose subject is in the schema, so the schema's own edges are included. */
  private static String outgoingEdgesQuery() {
    return "SELECT ?s ?p ?o WHERE { ?s om:fullyQualifiedName ?fqn . ?s ?p ?o ."
        + " FILTER(STRSTARTS(?fqn, \""
        + schemaFqn
        + "\")) }";
  }

  /** Every statement whose object is a resource in the schema. */
  private static String incomingEdgesQuery() {
    return "SELECT ?s ?p ?o WHERE { ?s ?p ?o . ?o om:fullyQualifiedName ?fqn ."
        + " FILTER(STRSTARTS(?fqn, \""
        + schemaFqn
        + "\")) }";
  }

  private static List<String> everyQueryShape() {
    return List.of(
        tablesQuery(),
        countQuery(),
        taggedTablesQuery(),
        outgoingEdgesQuery(),
        incomingEdgesQuery());
  }

  private static String inSchema() {
    return "FILTER(STRSTARTS(?fqn, \"" + schemaFqn + ".\"))";
  }

  private static List<String> refusedForms() {
    final String id = refusedTable.getId().toString();
    return List.of(
        "entity/table/" + id,
        id,
        id.replace("-", ""),
        refusedTable.getName(),
        refusedTable.getFullyQualifiedName(),
        CANARY);
  }

  private static Set<String> fqnsOf(final AgentSparqlResponse response) {
    return response.getResults().getBindings().stream()
        .map(row -> valueOf(row, "fqn"))
        .collect(Collectors.toSet());
  }

  private static String valueOf(final AgentSparqlBinding row, final String variable) {
    return row.getAdditionalProperties().get(variable).getValue().toString();
  }

  private static AgentSparqlResponse query(final Caller caller, final String sparql)
      throws Exception {
    final AgentSparqlResponse response = parse(body(caller, sparql));
    assertEquals(
        AgentSparqlCompletenessStatus.COMPLETE,
        response.getMetadata().getCompleteness().getStatus(),
        sparql);
    return response;
  }

  private static AgentSparqlResponse parse(final String body) {
    return JsonUtils.readValue(body, AgentSparqlResponse.class);
  }

  private static String body(final Caller caller, final String sparql) throws Exception {
    final HttpResponse<String> response =
        send(
            "POST",
            AGENT_PATH,
            caller,
            JsonUtils.pojoToJson(new AgentSparqlQuery().withQuery(PREFIXES + sparql)));
    assertEquals(200, response.statusCode(), caller + ": " + response.body());
    return response.body();
  }

  private static HttpResponse<String> send(
      final String method, final String path, final Caller caller, final String body)
      throws Exception {
    final HttpRequest.Builder request =
        HttpRequest.newBuilder()
            .uri(URI.create(SdkClients.getServerUrl() + path))
            .timeout(REQUEST_TIMEOUT)
            .header("Authorization", "Bearer " + caller.token())
            .header("Content-Type", "application/json")
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body));
    if (caller.impersonatedUser() != null) {
      request.header(IMPERSONATE_HEADER, caller.impersonatedUser());
    }
    try (HttpClient client = HttpClient.newHttpClient()) {
      return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
  }
}
