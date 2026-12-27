package org.openmetadata.it.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.openmetadata.it.util.UriTestUtils.encodeURIComponent;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.util.RbacPreferencesFixture;
import org.openmetadata.it.util.RestrictedCallers;
import org.openmetadata.it.util.RestrictedCallers.Caller;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.SharedResourceLocks;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateTable;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/**
 * The entity relationship graph of a table or a schema lists only the tables the caller may view,
 * with the edges between them, and its total counts only those.
 *
 * <p>The fixture: the table {@code root} refers to a viewable and to a denied table, and is
 * referred to by a viewable and a denied one. One table is reachable only through a denied table
 * on each side:
 *
 * <pre>
 * behindUp <- deniedUp <- root <- deniedDown <- behindDown ... (root refers to deniedUp)
 * viewableUp <- root <- viewableDown
 * </pre>
 *
 * <p>The schema route searches the schema's tables with the caller's search access, which follows
 * the Search enforcement switch, so the class holds that switch.
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
@ResourceLock(value = SharedResourceLocks.SEARCH_SETTINGS, mode = ResourceAccessMode.READ_WRITE)
class EntityRelationshipVisibilityIT {

  private static final String PII_SENSITIVE = "PII.Sensitive";
  private static final String TAG_DENY = "matchAnyTag('" + PII_SENSITIVE + "')";
  private static final String TABLE_ROUTE = "/v1/tables/entityRelationship";
  private static final Duration INDEXING_TIMEOUT = Duration.ofSeconds(120);
  private static final int SCHEMA_PAGE_LIMIT = 2;
  private static final int SCHEMA_DENIED_TABLES = 4;
  private static final int SCHEMA_VIEWABLE_TABLES = 3;

  private record Fixture(
      DatabaseSchema schema,
      Table root,
      Table viewableUp,
      Table deniedUp,
      Table behindUp,
      Table viewableDown,
      Table deniedDown,
      Table behindDown) {

    Set<String> deniedTables() {
      return fqns(deniedUp, deniedDown);
    }

    /** Tables only reachable from the root through a denied table. */
    Set<String> tablesBehindDenied() {
      return fqns(behindUp, behindDown);
    }
  }

  @Test
  void tagPolicy_everyCallerSeesOnlyTablesItMayView(TestNamespace ns) {
    Fixture f = fixture(ns, create -> create.withTags(List.of(piiSensitive())), x -> x);
    User restricted = RestrictedCallers.userDenied(ns, "ertag", Entity.TABLE, TAG_DENY);
    User impersonated =
        RestrictedCallers.userDenied(ns, "erimp", Entity.TABLE, "isImpersonated() && " + TAG_DENY);
    List<Caller> limited =
        List.of(
            RestrictedCallers.of(restricted),
            RestrictedCallers.restrictedBot(ns, Entity.TABLE, TAG_DENY),
            RestrictedCallers.impersonating(ns, impersonated));

    List<Caller> unrestricted = List.of(RestrictedCallers.ordinary(ns), RestrictedCallers.admin());
    for (boolean enforced : List.of(true, false)) {
      whileSearchEnforced(
          enforced,
          () -> {
            limited.forEach(caller -> assertRestricted(caller, f, enforced));
            unrestricted.forEach(caller -> assertSeesEverything(caller, f));
          });
    }
  }

  @Test
  void ownerPolicy_restrictedUserSeesOnlyOwnedTables(TestNamespace ns) {
    User restricted = RestrictedCallers.userDenied(ns, "erowner", Entity.TABLE, "!isOwner()");
    EntityReference owner = restricted.getEntityReference();
    Fixture f = fixture(ns, x -> x, create -> create.withOwners(List.of(owner)));

    for (boolean enforced : List.of(true, false)) {
      whileSearchEnforced(
          enforced,
          () -> {
            assertRestricted(RestrictedCallers.of(restricted), f, enforced);
            assertSeesEverything(RestrictedCallers.admin(), f);
          });
    }
  }

  @Test
  void domainPolicy_restrictedUserSeesOnlyItsDomain(TestNamespace ns) {
    Domain own = RestrictedCallers.domain(ns, "er_own");
    Domain other = RestrictedCallers.domain(ns, "er_other");
    User restricted = RestrictedCallers.domainOnlyUser(ns, own);
    Fixture f =
        fixture(
            ns,
            create -> create.withDomains(List.of(other.getFullyQualifiedName())),
            create -> create.withDomains(List.of(own.getFullyQualifiedName())));

    for (boolean enforced : List.of(true, false)) {
      whileSearchEnforced(
          enforced,
          () -> {
            assertRestricted(RestrictedCallers.of(restricted), f, enforced);
            assertSeesEverything(RestrictedCallers.admin(), f);
          });
    }
  }

  /**
   * Tables the caller may not view sort ahead of those it may, so the test fails if the pages or
   * the total count them. With Search enforced, the pages and the total count only the tables the caller may view. With it
   * off, the caller's search reaches every table, as {@code /v1/search/query} does: the total
   * counts them all, the tables it may not view are still left out, and paging up to the total
   * still reaches every table it may view.
   */
  @Test
  void schemaPages_countOnlyTablesTheCallerMayView(TestNamespace ns) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    UnaryOperator<CreateTable> tagged = create -> create.withTags(List.of(piiSensitive()));
    Set<String> viewable = new TreeSet<>();
    Set<String> all = new TreeSet<>();
    for (int i = 1; i <= SCHEMA_DENIED_TABLES; i++) {
      all.add(table(ns, schema, "er_page_a_denied_" + i, tagged).getFullyQualifiedName());
    }
    for (int i = 1; i <= SCHEMA_VIEWABLE_TABLES; i++) {
      String fqn = table(ns, schema, "er_page_b_viewable_" + i, x -> x).getFullyQualifiedName();
      viewable.add(fqn);
      all.add(fqn);
    }
    awaitSchemaIndexed(schema, all.size());
    User restricted = RestrictedCallers.userDenied(ns, "erpage", Entity.TABLE, TAG_DENY);

    List<Caller> limited =
        List.of(
            RestrictedCallers.of(restricted),
            RestrictedCallers.restrictedBot(ns, Entity.TABLE, TAG_DENY),
            RestrictedCallers.impersonating(ns, restricted));
    List<Caller> unrestricted = List.of(RestrictedCallers.ordinary(ns), RestrictedCallers.admin());

    whileSearchEnforced(
        true,
        () -> {
          limited.forEach(caller -> assertPages(caller, schema, viewable, viewable.size(), true));
          unrestricted.forEach(caller -> assertPages(caller, schema, all, all.size(), true));
        });
    whileSearchEnforced(
        false,
        () -> {
          limited.forEach(caller -> assertPages(caller, schema, viewable, all.size(), false));
          unrestricted.forEach(caller -> assertPages(caller, schema, all, all.size(), true));
        });
  }

  private static void whileSearchEnforced(boolean enforced, Runnable assertions) {
    OpenMetadataClient admin = SdkClients.adminClient();
    boolean previous =
        RbacPreferencesFixture.enforce(admin, RbacPreferencesFixture.Surface.SEARCH, enforced);
    try {
      assertions.run();
    } finally {
      RbacPreferencesFixture.enforce(admin, RbacPreferencesFixture.Surface.SEARCH, previous);
    }
  }

  /**
   * Pages the schema route up to its total: the total is {@code total} on every page, the tables
   * reached are exactly {@code expected}, and, when {@code fullPages}, every page but the last is
   * full.
   */
  private static void assertPages(
      Caller caller, DatabaseSchema schema, Set<String> expected, int total, boolean fullPages) {
    String label = caller.label();
    Set<String> reached = new TreeSet<>();
    List<Integer> pageSizes = new ArrayList<>();
    Set<Integer> totals = new TreeSet<>();
    int offset = 0;
    int pageTotal = Integer.MAX_VALUE;
    while (offset < pageTotal && pageSizes.size() <= total) {
      JsonNode page = get(caller, schemaPage(schema, offset));
      Set<String> tables = nodes(page.path("data"));
      pageTotal = page.path("paging").path("total").asInt();
      totals.add(pageTotal);
      pageSizes.add(tables.size());
      reached.addAll(tables);
      offset += SCHEMA_PAGE_LIMIT;
    }
    assertThat(totals).as(label + " totals").containsExactly(total);
    assertThat(reached).as(label + " tables").isEqualTo(expected);
    if (fullPages) {
      assertThat(pageSizes.subList(0, pageSizes.size() - 1))
          .as(label + " page sizes " + pageSizes)
          .allMatch(size -> size == SCHEMA_PAGE_LIMIT);
    }
  }

  private static String schemaPage(DatabaseSchema schema, int offset) {
    return "/v1/databaseSchemas/entityRelationship?fqn="
        + encodeURIComponent(schema.getFullyQualifiedName())
        + "&limit="
        + SCHEMA_PAGE_LIMIT
        + "&offset="
        + offset;
  }

  private static void awaitSchemaIndexed(DatabaseSchema schema, int tables) {
    Caller admin = RestrictedCallers.admin();
    await()
        .atMost(INDEXING_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .ignoreExceptions()
        .untilAsserted(
            () ->
                assertThat(get(admin, schemaPage(schema, 0)).path("paging").path("total").asInt())
                    .isEqualTo(tables));
  }

  /** The graph an admin gets, which shows the fixture is indexed and what the others are cut from. */
  private void assertRestricted(Caller caller, Fixture f, boolean searchEnforced) {
    String label = caller.label();
    Caller admin = RestrictedCallers.admin();
    for (String route : List.of("", "/Upstream", "/Downstream")) {
      String path = TABLE_ROUTE + route + query(f.root());
      JsonNode everything = get(admin, path);
      assertForeignKeysAreNamedInFull("admin " + path, everything, f);
      Set<String> reachable = new TreeSet<>(nodes(everything));
      reachable.removeAll(f.deniedTables());
      reachable.removeAll(f.tablesBehindDenied());

      JsonNode graph = get(caller, path);
      assertThat(nodes(graph)).as(label + " " + path).isEqualTo(reachable);
      assertThat(edges(graph)).as(label + " " + path).isEqualTo(edgesAmong(everything, reachable));
      assertNothingDeniedIsNamed(label, graph, f);
      assertCountsFollowWhatIsReturned(label + " " + path, graph);
    }

    JsonNode everything = get(admin, schemaRoute(f));
    assertForeignKeysAreNamedInFull("admin schema", everything, f);
    Set<String> kept = new TreeSet<>(nodes(everything.path("data")));
    kept.removeAll(f.deniedTables());
    JsonNode schema = get(caller, schemaRoute(f));
    assertThat(nodes(schema.path("data"))).as(label).isEqualTo(kept);
    assertThat(edges(schema.path("data")))
        .as(label)
        .isEqualTo(edgesAmong(everything.path("data"), kept));
    assertThat(schema.path("paging").path("total").asInt())
        .as(label)
        .isEqualTo(
            everything.path("paging").path("total").asInt()
                - (searchEnforced ? f.deniedTables().size() : 0));
    assertNothingDeniedIsNamed(label, schema, f);
  }

  private void assertSeesEverything(Caller caller, Fixture f) {
    String label = caller.label();
    Caller admin = RestrictedCallers.admin();
    for (String path : List.of(TABLE_ROUTE + query(f.root()), schemaRoute(f))) {
      JsonNode expected = get(admin, path);
      JsonNode actual = get(caller, path);
      assertThat(nodes(actual.has("data") ? actual.path("data") : actual))
          .as(label + " " + path)
          .isEqualTo(nodes(expected.has("data") ? expected.path("data") : expected));
      assertThat(actual.path("paging").path("total").asInt())
          .as(label)
          .isEqualTo(expected.path("paging").path("total").asInt());
      assertThat(relationshipEntries(actual.has("data") ? actual.path("data") : actual))
          .as(label + " " + path)
          .isEqualTo(relationshipEntries(expected.has("data") ? expected.path("data") : expected));
      assertThat(foreignKeyFields(actual.has("data") ? actual.path("data") : actual))
          .as(label + " " + path + " foreign keys")
          .isEqualTo(foreignKeyFields(expected.has("data") ? expected.path("data") : expected));
    }
  }

  private static Map<String, String> relationshipEntries(JsonNode graph) {
    Map<String, String> entries = new TreeMap<>();
    graph
        .path("nodes")
        .fields()
        .forEachRemaining(
            node ->
                entries.put(
                    node.getKey(),
                    node.getValue().path("entity").path("upstreamEntityRelationship").toString()));
    return entries;
  }

  private static Map<String, List<JsonNode>> foreignKeyFields(JsonNode graph) {
    Map<String, List<JsonNode>> fields = new TreeMap<>();
    graph
        .path("nodes")
        .fields()
        .forEachRemaining(
            node -> {
              JsonNode entity = node.getValue().path("entity");
              fields.put(
                  node.getKey(),
                  List.of(
                      entity.path("tableConstraints"),
                      entity.path("aiContext"),
                      entity.path("aiContextForeignKeyTargets")));
            });
    return fields;
  }

  /** A node never reports more neighbours than the graph and its own document still show. */
  private static void assertCountsFollowWhatIsReturned(String label, JsonNode graph) {
    JsonNode data = graph.has("data") ? graph.path("data") : graph;
    data.path("nodes")
        .fields()
        .forEachRemaining(
            node -> {
              String fqn = node.getKey();
              JsonNode paging = node.getValue().path("paging");
              Set<String> upstream = new TreeSet<>();
              Set<String> downstream = new TreeSet<>();
              for (String[] ends : directedEdges(data)) {
                if (ends[1].equals(fqn)) {
                  upstream.add(ends[0]);
                }
                if (ends[0].equals(fqn)) {
                  downstream.add(ends[1]);
                }
              }
              node.getValue()
                  .path("entity")
                  .path("upstreamEntityRelationship")
                  .forEach(
                      entry ->
                          upstream.add(entry.path("entity").path("fullyQualifiedName").asText()));
              assertThat(paging.path("entityUpstreamCount").asInt(0))
                  .as(label + " upstream count of " + fqn)
                  .isLessThanOrEqualTo(upstream.size());
              assertThat(paging.path("entityDownstreamCount").asInt(0))
                  .as(label + " downstream count of " + fqn)
                  .isLessThanOrEqualTo(downstream.size());
            });
  }

  private static List<String[]> directedEdges(JsonNode graph) {
    List<String[]> edges = new ArrayList<>();
    for (String side : List.of("upstreamEdges", "downstreamEdges")) {
      graph
          .path(side)
          .forEach(
              edge ->
                  edges.add(
                      new String[] {
                        edge.path("entity").path("fullyQualifiedName").asText(),
                        edge.path("relatedEntity").path("fullyQualifiedName").asText()
                      }));
    }
    return edges;
  }

  private static Set<String> edgesAmong(JsonNode graph, Set<String> kept) {
    Set<String> among = new TreeSet<>();
    for (String edge : edges(graph)) {
      String[] ends = edge.split("\\|");
      if (kept.contains(ends[0]) && kept.contains(ends[1])) {
        among.add(edge);
      }
    }
    return among;
  }

  /**
   * The whole response, with every kept node's document: no table the caller may not view, and no
   * column of one, is named anywhere in it.
   */
  private static void assertNothingDeniedIsNamed(String label, JsonNode graph, Fixture f) {
    String response = graph.toString();
    f.deniedTables()
        .forEach(
            denied -> assertThat(response).as(label + " names " + denied).doesNotContain(denied));
  }

  private static void assertForeignKeysAreNamedInFull(String label, JsonNode graph, Fixture f) {
    String response = graph.toString();
    assertThat(response).as(label).contains(f.deniedUp().getFullyQualifiedName() + ".id");
  }

  private static Set<String> nodeNames(JsonNode graph) {
    return nodes(graph);
  }

  private static String query(Table root) {
    return "?fqn=" + encodeURIComponent(root.getFullyQualifiedName());
  }

  private static String schemaRoute(Fixture f) {
    return "/v1/databaseSchemas/entityRelationship?fqn="
        + encodeURIComponent(f.schema().getFullyQualifiedName())
        + "&limit=50";
  }

  private static JsonNode get(Caller caller, String path) {
    return JsonUtils.readTree(
        caller.client().getHttpClient().executeForString(HttpMethod.GET, path, null));
  }

  private static Set<String> nodes(JsonNode graph) {
    Set<String> nodes = new TreeSet<>();
    graph.path("nodes").fieldNames().forEachRemaining(nodes::add);
    return nodes;
  }

  private static Set<String> edges(JsonNode graph) {
    Set<String> edges = new TreeSet<>();
    for (String side : List.of("upstreamEdges", "downstreamEdges")) {
      graph
          .path(side)
          .forEach(
              edge ->
                  edges.add(
                      pair(
                          edge.path("entity").path("fullyQualifiedName").asText(),
                          edge.path("relatedEntity").path("fullyQualifiedName").asText())));
    }
    return edges;
  }

  private Fixture fixture(
      TestNamespace ns, UnaryOperator<CreateTable> hidden, UnaryOperator<CreateTable> visible) {
    DatabaseSchema schema = DatabaseSchemaTestFactory.createSimple(ns);
    Table behindUp = table(ns, schema, "er_behind_up", visible);
    Table viewableUp = table(ns, schema, "er_viewable_up", visible);
    Table deniedUp = table(ns, schema, "er_denied_up", hidden, behindUp);
    Table root = table(ns, schema, "er_root", visible, viewableUp, deniedUp);
    Table viewableDown = table(ns, schema, "er_viewable_down", visible, root);
    Table deniedDown = table(ns, schema, "er_denied_down", hidden, root);
    Table behindDown = table(ns, schema, "er_behind_down", visible, deniedDown);
    Fixture f =
        new Fixture(
            schema, root, viewableUp, deniedUp, behindUp, viewableDown, deniedDown, behindDown);
    awaitIndexed(f);
    return f;
  }

  private void awaitIndexed(Fixture f) {
    Caller admin = RestrictedCallers.admin();
    await()
        .atMost(INDEXING_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .ignoreExceptions()
        .untilAsserted(
            () -> {
              assertThat(nodes(get(admin, TABLE_ROUTE + "/Upstream" + query(f.root()))))
                  .contains(
                      f.viewableUp().getFullyQualifiedName(), f.deniedUp().getFullyQualifiedName());
              assertThat(nodes(get(admin, TABLE_ROUTE + "/Downstream" + query(f.root()))))
                  .contains(
                      f.viewableDown().getFullyQualifiedName(),
                      f.deniedDown().getFullyQualifiedName());
              assertThat(nodes(get(admin, schemaRoute(f)).path("data")))
                  .contains(
                      f.deniedUp().getFullyQualifiedName(), f.behindDown().getFullyQualifiedName());
            });
  }

  private static Table table(
      TestNamespace ns,
      DatabaseSchema schema,
      String name,
      UnaryOperator<CreateTable> marks,
      Table... referredTables) {
    List<TableConstraint> constraints = new ArrayList<>();
    for (Table referred : referredTables) {
      if (referred != null) {
        constraints.add(
            new TableConstraint()
                .withConstraintType(TableConstraint.ConstraintType.FOREIGN_KEY)
                .withColumns(List.of("id"))
                .withReferredColumns(List.of(referred.getFullyQualifiedName() + ".id")));
      }
    }
    return SdkClients.adminClient()
        .tables()
        .create(
            marks.apply(
                new CreateTable()
                    .withName(ns.prefix(name))
                    .withDatabaseSchema(schema.getFullyQualifiedName())
                    .withTableConstraints(constraints)
                    .withColumns(
                        List.of(new Column().withName("id").withDataType(ColumnDataType.BIGINT)))));
  }

  private static Set<String> fqns(Table... tables) {
    Set<String> names = new TreeSet<>();
    for (Table table : tables) {
      names.add(table.getFullyQualifiedName());
    }
    return names;
  }

  private static String pair(String first, String second) {
    return first.compareTo(second) < 0 ? first + "|" + second : second + "|" + first;
  }

  private static TagLabel piiSensitive() {
    return new TagLabel()
        .withTagFQN(PII_SENSITIVE)
        .withSource(TagLabel.TagSource.CLASSIFICATION)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }
}
