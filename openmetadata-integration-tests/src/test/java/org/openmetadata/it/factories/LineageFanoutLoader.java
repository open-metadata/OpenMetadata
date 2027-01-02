/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.openmetadata.it.factories;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.awaitility.Awaitility;
import org.openmetadata.it.factories.LineageFanoutPlan.Domain;
import org.openmetadata.it.factories.LineageFanoutPlan.Governance;
import org.openmetadata.it.factories.LineageFanoutPlan.PlannedDashboard;
import org.openmetadata.it.factories.LineageFanoutPlan.PlannedDataModel;
import org.openmetadata.it.factories.LineageFanoutPlan.PlannedEdge;
import org.openmetadata.it.factories.LineageFanoutPlan.PlannedTable;
import org.openmetadata.it.search.IndexAliasInspector;
import org.openmetadata.it.search.SearchClient;
import org.openmetadata.it.server.ServerHandle;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Seeds a {@link LineageFanoutPlan} into a running server: governance first (domains, owners,
 * glossary, the restricted user's deny policy), then the assets, then the edges, then the soft
 * deletes. Returns once the search index holds every edge, so the IT measures a settled graph.
 *
 * <p>Creates go one at a time on a pool capped by {@code jpw.loader.maxWorkers}, like {@link
 * LineageGraphLoader}: the nightly cluster's create concurrency is budgeted across shards.
 */
public final class LineageFanoutLoader {

  private static final Logger LOG = LoggerFactory.getLogger(LineageFanoutLoader.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String MAX_WORKERS_PROPERTY = "jpw.loader.maxWorkers";
  private static final long TASK_TIMEOUT_SECONDS = 900;
  private static final Duration INDEX_TIMEOUT =
      Duration.ofMinutes(Integer.getInteger("jpw.lineageSearch.indexTimeoutMin", 30));
  private static final String UPSTREAM_ENTRY_FIELD =
      "upstreamLineage.fromEntity.fullyQualifiedName.keyword";

  /** Meets the default password policy; only test users on a throwaway cluster carry it. */
  static final String PASSWORD = "Lineage#Search2026";

  /** A user the IT logs in as. */
  public record Login(String email, String password) {}

  /** What the IT needs to address the seeded graph. */
  public record Graph(
      LineageFanoutPlan plan,
      Map<Domain, String> domainNames,
      Map<Domain, String> domainLabels,
      List<String> ownerLabels,
      String glossary,
      Login viewer,
      Login restricted,
      Map<String, Long> unindexedEdges,
      Map<String, Object> counters) {

    public String domainLabel(final Domain domain) {
      return domainLabels.get(domain);
    }

    /** A top-level domain's FQN is its name. */
    public String domainFqn(final Domain domain) {
      return domainNames.get(domain);
    }

    public String termFqn(final String term) {
      return glossary + "." + term;
    }
  }

  /** How long an index count may stay flat below its target before the wait gives up on it. */
  private static final Duration STALLED_AFTER = Duration.ofSeconds(90);

  private final OpenMetadataClient admin;
  private final ServerHandle server;
  private final TestNamespace namespace;
  private final LineageFanoutSpec spec;
  private final String run;
  private final Map<String, String> ids = new ConcurrentHashMap<>();
  private final Map<String, Object> counters = new LinkedHashMap<>();
  private final Map<Domain, String> domainNames = new EnumMap<>(Domain.class);
  private final Map<Domain, String> domainLabels = new EnumMap<>(Domain.class);
  private final List<String> ownerIds = new ArrayList<>();
  private final List<String> ownerLabels = new ArrayList<>();
  private final Map<String, Long> unindexedEdges = new LinkedHashMap<>();
  private String glossary;
  private String pipelineId;

  private LineageFanoutLoader(
      final ServerHandle server, final LineageFanoutSpec spec, final TestNamespace namespace) {
    this.server = server;
    this.admin = server.sdk();
    this.spec = spec;
    this.namespace = namespace;
    this.run = namespace.shortPrefix();
  }

  public static Graph load(
      final ServerHandle server, final LineageFanoutSpec spec, final TestNamespace namespace) {
    return new LineageFanoutLoader(server, spec, namespace).load();
  }

  public static LineageFanoutPlan.Names namesFor(final TestNamespace namespace) {
    final String prefix = "lnsearch_" + namespace.shortPrefix();
    return new LineageFanoutPlan.Names(
        prefix + "_bq", "prod-eu-svc-data", prefix + "_looker", prefix + "_airflow");
  }

  private Graph load() {
    final LineageFanoutPlan plan = LineageFanoutPlan.of(spec, namesFor(namespace));
    LOG.info(
        "Seeding lineage fan-out: {} tables, {} data models, {} dashboards, {} edges",
        plan.tables().size(),
        plan.dataModels().size(),
        plan.dashboards().size(),
        plan.edges().size());
    counters.put("plannedTables", plan.tables().size());
    counters.put("plannedEdges", plan.edges().size());
    final int workers = effectiveWorkers(spec.parallelWorkers());
    final ExecutorService executor = Executors.newFixedThreadPool(workers);
    try {
      timed("seedGovernanceSeconds", () -> createGovernance());
      final Login viewer = createUser("viewer", "Lineage Viewer", List.of());
      final Login restricted =
          createUser("restricted", "Lineage Restricted", List.of(createDenyTier3Role()));
      timed("seedContainersSeconds", () -> createContainers(plan));
      timed(
          "seedTablesSeconds",
          () ->
              submitAll(
                  executor, List.copyOf(plan.tables().values()), "tables", this::createTable));
      timed(
          "seedDataModelsSeconds",
          () ->
              submitAll(
                  executor,
                  List.copyOf(plan.dataModels().values()),
                  "data models",
                  this::createDataModel));
      timed(
          "seedDashboardsSeconds",
          () ->
              submitAll(
                  executor,
                  List.copyOf(plan.dashboards().values()),
                  "dashboards",
                  this::createDashboard));
      timed(
          "seedEdgesSeconds",
          () -> submitAll(executor, plan.edges(), "lineage edges", edge -> createEdge(plan, edge)));
      timed("indexEdgesSeconds", () -> awaitEdgesIndexed(plan));
      timed("softDeleteSeconds", () -> softDelete(plan));
      return new Graph(
          plan,
          Map.copyOf(domainNames),
          Map.copyOf(domainLabels),
          List.copyOf(ownerLabels),
          glossary,
          viewer,
          restricted,
          Map.copyOf(unindexedEdges),
          counters);
    } finally {
      executor.shutdownNow();
    }
  }

  // ---------------- governance ----------------

  private void createGovernance() {
    for (final Domain domain : Domain.values()) {
      final String name = run + "_" + domain.name().toLowerCase(Locale.ROOT);
      final String label = domain.label() + " " + run;
      final JsonNode created =
          put(
              "/v1/domains",
              object()
                  .put("name", name)
                  .put("displayName", label)
                  .put("domainType", "Aggregate")
                  .put("description", label + " domain."));
      namespace.trackRoot(Entity.DOMAIN, UUID.fromString(created.path("id").asText()));
      domainNames.put(domain, name);
      domainLabels.put(domain, label);
    }
    for (int i = 0; i < LineageFanoutPlan.OWNERS; i++) {
      final String label = "Owner " + i + " " + run;
      final JsonNode user = postUser(run + "_owner_" + i, label, List.of());
      ownerIds.add(user.path("id").asText());
      ownerLabels.add(label);
    }
    glossary = run + "_glossary";
    final JsonNode created =
        put(
            "/v1/glossaries",
            object().put("name", glossary).put("description", "Lineage search glossary."));
    namespace.trackRoot(Entity.GLOSSARY, UUID.fromString(created.path("id").asText()));
    for (final String term : LineageFanoutPlan.TERMS) {
      put(
          "/v1/glossaryTerms",
          object().put("glossary", glossary).put("name", term).put("description", term + " term."));
    }
  }

  /** Denies viewing any asset tagged Tier3: a row-dependent rule, so every node is evaluated. */
  private String createDenyTier3Role() {
    final ObjectNode rule =
        object()
            .put("name", "deny-tier3")
            .put("effect", "deny")
            .put(
                "condition",
                "matchAnyTag('" + LineageFanoutPlan.TIER_HIDDEN_FROM_RESTRICTED + "')");
    rule.putArray("resources").add("All");
    rule.putArray("operations").add("ViewAll").add("ViewBasic");
    final ObjectNode policy =
        object().put("name", run + "_deny_tier3").put("description", "Hides Tier3 assets.");
    policy.putArray("rules").add(rule);
    final JsonNode createdPolicy = put("/v1/policies", policy);
    final ObjectNode role =
        object().put("name", run + "_restricted").put("description", "Deny Tier3.");
    role.putArray("policies").add(createdPolicy.path("fullyQualifiedName").asText());
    final JsonNode createdRole = put("/v1/roles", role);
    namespace.trackRoot(Entity.ROLE, UUID.fromString(createdRole.path("id").asText()));
    namespace.trackRoot(Entity.POLICY, UUID.fromString(createdPolicy.path("id").asText()));
    return createdRole.path("id").asText();
  }

  private Login createUser(final String role, final String label, final List<String> roleIds) {
    final String name = run + "_" + role;
    final JsonNode user = postUser(name, label, roleIds);
    return new Login(user.path("email").asText(), PASSWORD);
  }

  /** POST with an admin-chosen password: only the create path applies one, and basic login needs it. */
  private JsonNode postUser(
      final String name, final String displayName, final List<String> roleIds) {
    final ObjectNode body =
        object()
            .put("name", name)
            .put("email", name.toLowerCase(Locale.ROOT) + "@open-metadata.org")
            .put("displayName", displayName)
            .put("password", PASSWORD)
            .put("confirmPassword", PASSWORD)
            .put("createPasswordType", "ADMIN_CREATE");
    final ArrayNode roles = body.putArray("roles");
    roleIds.forEach(roles::add);
    final JsonNode created = send(HttpMethod.POST, "/v1/users", body);
    namespace.trackRoot(Entity.USER, UUID.fromString(created.path("id").asText()));
    return created;
  }

  // ---------------- assets ----------------

  private void createContainers(final LineageFanoutPlan plan) {
    final LineageFanoutPlan.Names names = plan.names();
    trackService(
        Entity.DATABASE_SERVICE,
        put(
            "/v1/services/databaseServices",
            object()
                .put("name", names.databaseService())
                .put("displayName", "Prod Data")
                .put("serviceType", "BigQuery")));
    trackService(
        Entity.DASHBOARD_SERVICE,
        put(
            "/v1/services/dashboardServices",
            object().put("name", names.lookerService()).put("serviceType", "Looker")));
    trackService(
        Entity.PIPELINE_SERVICE,
        put(
            "/v1/services/pipelineServices",
            object().put("name", names.pipelineService()).put("serviceType", "Airflow")));
    put(
        "/v1/databases",
        object().put("name", names.database()).put("service", names.databaseService()));
    final String database = names.databaseService() + "." + names.database();
    plan.tables().values().stream()
        .map(PlannedTable::schema)
        .distinct()
        .forEach(
            schema ->
                put("/v1/databaseSchemas", object().put("name", schema).put("database", database)));
    final ObjectNode pipeline =
        object().put("name", "dim_countries_fanout").put("service", names.pipelineService());
    pipeline.putArray("tasks").addObject().put("name", "fanout").put("taskType", "PythonOperator");
    pipelineId = put("/v1/pipelines", pipeline).path("id").asText();
  }

  private void trackService(final String type, final JsonNode service) {
    namespace.trackRoot(type, UUID.fromString(service.path("id").asText()));
  }

  private void createTable(final PlannedTable table) {
    final ObjectNode body =
        object()
            .put("name", table.name())
            .put(
                "databaseSchema",
                table.fqn().substring(0, table.fqn().length() - table.name().length() - 1))
            .put("tableType", table.viewSql() != null ? "View" : "Regular")
            .put("description", table.name() + " in " + table.schema() + ".");
    if (table.displayName() != null) {
      body.put("displayName", table.displayName());
    }
    if (table.viewSql() != null) {
      body.put("schemaDefinition", table.viewSql());
    }
    final ArrayNode columns = body.putArray("columns");
    for (final LineageFanoutPlan.Column column : table.columns()) {
      final ObjectNode node =
          columns
              .addObject()
              .put("name", column.name())
              .put("dataType", column.dataType())
              .put("description", column.name() + " column.");
      if ("STRING".equals(column.dataType())) {
        node.put("dataLength", 255);
      }
      if (column.pii()) {
        tag(node.putArray("tags"), LineageFanoutPlan.PII_TAG, "Classification");
      }
    }
    governance(body, table.governance());
    ids.put(table.fqn(), put("/v1/tables", body).path("id").asText());
  }

  private void createDataModel(final PlannedDataModel model) {
    final ObjectNode body =
        object()
            .put("name", model.name())
            .put("displayName", model.displayName())
            .put("service", model.fqn().substring(0, model.fqn().indexOf(".model.")))
            .put("dataModelType", "LookMlView")
            .put("sql", "view: " + model.displayName() + " {}");
    final ArrayNode columns = body.putArray("columns");
    for (final String column : List.of("country_id", "country_name", "entity_id", "entity_name")) {
      columns.addObject().put("name", column).put("dataType", "STRING").put("dataLength", 255);
    }
    governance(body, model.governance());
    ids.put(model.fqn(), put("/v1/dashboard/datamodels", body).path("id").asText());
  }

  private void createDashboard(final PlannedDashboard dashboard) {
    final String service =
        dashboard.fqn().substring(0, dashboard.fqn().length() - dashboard.name().length() - 1);
    final ObjectNode body =
        object()
            .put("name", dashboard.name())
            .put("displayName", dashboard.displayName())
            .put("service", service);
    ids.put(dashboard.fqn(), put("/v1/dashboards", body).path("id").asText());
  }

  private void governance(final ObjectNode body, final Governance governance) {
    final ArrayNode tags = MAPPER.createArrayNode();
    if (governance.tier() != null) {
      tag(tags, governance.tier(), "Classification");
    }
    if (governance.term() != null) {
      tag(tags, glossary + "." + governance.term(), "Glossary");
    }
    if (!tags.isEmpty()) {
      body.set("tags", tags);
    }
    if (governance.domain() != null) {
      body.putArray("domains").add(domainNames.get(governance.domain()));
    }
    if (governance.owner() != null) {
      body.putArray("owners")
          .addObject()
          .put("id", ownerIds.get(governance.owner()))
          .put("type", "user");
    }
  }

  private static void tag(final ArrayNode tags, final String fqn, final String source) {
    tags.addObject()
        .put("tagFQN", fqn)
        .put("source", source)
        .put("labelType", "Manual")
        .put("state", "Confirmed");
  }

  // ---------------- lineage ----------------

  private void createEdge(final LineageFanoutPlan plan, final PlannedEdge edge) {
    final ObjectNode details =
        object().put("source", "table".equals(edge.toType()) ? "ViewLineage" : "DashboardLineage");
    if (edge.heavy()) {
      final ArrayNode mappings = details.putArray("columnsLineage");
      for (final String column : plan.mappedColumnNames(edge)) {
        final ObjectNode mapping =
            mappings.addObject().put("toColumn", edge.toFqn() + "." + column);
        mapping.putArray("fromColumns").add(edge.fromFqn() + "." + column);
      }
      details.put(
          "sqlQuery",
          "INSERT INTO `"
              + edge.toFqn()
              + "` SELECT "
              + String.join(", ", plan.mappedColumnNames(edge))
              + " FROM `"
              + edge.fromFqn()
              + "`");
    }
    if (edge.carried()) {
      details.putObject("pipeline").put("id", pipelineId).put("type", Entity.PIPELINE);
    }
    final ObjectNode body = object();
    final ObjectNode lineage = body.putObject("edge");
    lineage.putObject("fromEntity").put("id", id(edge.fromFqn())).put("type", edge.fromType());
    lineage.putObject("toEntity").put("id", id(edge.toFqn())).put("type", edge.toType());
    lineage.set("lineageDetails", details);
    send(HttpMethod.PUT, "/v1/lineage", body);
  }

  private String id(final String fqn) {
    final String id = ids.get(fqn);
    if (id == null) {
      throw new IllegalStateException("Not created, so no edge can reach it: " + fqn);
    }
    return id;
  }

  /**
   * Every edge should land as one upstreamLineage entry on its downstream document. Waits until it
   * has, or until a count stops growing: concurrent edges into one node have lost entries on their
   * way into the index (the database keeps them), and a wait for those would never end. What never
   * arrived is returned in {@link Graph#unindexedEdges()} for the IT to judge.
   */
  private void awaitEdgesIndexed(final LineageFanoutPlan plan) {
    final SearchClient search = new SearchClient(server);
    final IndexAliasInspector aliases = new IndexAliasInspector(server);
    final Map<String, Long> expected = new LinkedHashMap<>();
    for (final PlannedEdge edge : plan.edges()) {
      expected.merge(edge.toType(), 1L, Long::sum);
    }
    final Map<String, String> prefixes =
        Map.of(
            Entity.TABLE, plan.names().databaseService(),
            Entity.DASHBOARD_DATA_MODEL, plan.names().lookerService(),
            Entity.DASHBOARD, plan.names().lookerService());
    for (final Map.Entry<String, Long> entry : expected.entrySet()) {
      final String index = aliases.indexNameFor(entry.getKey());
      final String prefix = prefixes.get(entry.getKey()).toLowerCase(Locale.ROOT);
      final long indexed =
          awaitCount(
              entry.getKey(), entry.getValue(), () -> upstreamEntries(search, index, prefix));
      counters.put("indexedEdges/" + entry.getKey(), indexed + "/" + entry.getValue());
      if (indexed < entry.getValue()) {
        unindexedEdges.put(entry.getKey(), entry.getValue() - indexed);
        LOG.warn(
            "{} of {} {} edges never reached the search index",
            entry.getValue() - indexed,
            entry.getValue(),
            entry.getKey());
      }
    }
  }

  private static long awaitCount(
      final String what, final long target, final java.util.function.LongSupplier count) {
    final long deadline = System.nanoTime() + INDEX_TIMEOUT.toNanos();
    long last = -1;
    long lastGrowth = System.nanoTime();
    while (System.nanoTime() < deadline) {
      long now;
      try {
        now = count.getAsLong();
      } catch (final RuntimeException e) {
        now = last;
      }
      if (now >= target) {
        return now;
      }
      if (now > last) {
        last = now;
        lastGrowth = System.nanoTime();
      } else if (System.nanoTime() - lastGrowth > STALLED_AFTER.toNanos()) {
        LOG.warn("{}: index count stalled at {} of {}", what, last, target);
        return Math.max(last, 0);
      }
      sleep(Duration.ofSeconds(5));
    }
    return Math.max(last, 0);
  }

  private static void sleep(final Duration duration) {
    try {
      Thread.sleep(duration.toMillis());
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while waiting for the index", e);
    }
  }

  private static long upstreamEntries(
      final SearchClient search, final String index, final String prefix) {
    final ObjectNode body = object().put("size", 0);
    body.putObject("query").putObject("prefix").put("fullyQualifiedName", prefix);
    body.putObject("aggs")
        .putObject("entries")
        .putObject("value_count")
        .put("field", UPSTREAM_ENTRY_FIELD);
    return search
        .search(index, body.toString())
        .path("aggregations")
        .path("entries")
        .path("value")
        .asLong();
  }

  /** After the edges, as in production: soft-deleted views that still sit in other assets' lineage. */
  private void softDelete(final LineageFanoutPlan plan) {
    for (final String fqn : plan.softDeleted()) {
      send(HttpMethod.DELETE, "/v1/tables/" + id(fqn) + "?hardDelete=false&recursive=false", null);
    }
    final SearchClient search = new SearchClient(server);
    final String index = new IndexAliasInspector(server).indexNameFor(Entity.TABLE);
    final String prefix = plan.names().databaseService().toLowerCase(Locale.ROOT);
    Awaitility.await("soft deletes indexed")
        .atMost(INDEX_TIMEOUT)
        .pollInterval(Duration.ofSeconds(2))
        .ignoreExceptions()
        .until(() -> deletedDocs(search, index, prefix) >= plan.softDeleted().size());
  }

  private static long deletedDocs(
      final SearchClient search, final String index, final String prefix) {
    final ObjectNode query = object();
    final ObjectNode bool = query.putObject("query").putObject("bool");
    bool.putArray("must").addObject().putObject("prefix").put("fullyQualifiedName", prefix);
    bool.putArray("filter").addObject().putObject("term").put("deleted", true);
    return search.count(index, query.toString()).path("count").asLong();
  }

  // ---------------- plumbing ----------------

  private JsonNode put(final String path, final ObjectNode body) {
    return send(HttpMethod.PUT, path, body);
  }

  private JsonNode send(final HttpMethod method, final String path, final ObjectNode body) {
    try {
      final String response =
          admin
              .getHttpClient()
              .executeForString(method, path, body == null ? null : body.toString());
      return response == null || response.isBlank()
          ? MAPPER.createObjectNode()
          : MAPPER.readTree(response);
    } catch (final com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException(method + " " + path + " returned unreadable JSON", e);
    }
  }

  private static ObjectNode object() {
    return MAPPER.createObjectNode();
  }

  private void timed(final String counter, final Runnable step) {
    final long started = System.nanoTime();
    step.run();
    final long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started);
    counters.put(counter, seconds);
    LOG.info("{} = {}", counter, seconds);
  }

  private static int effectiveWorkers(final int requested) {
    final Integer cap = Integer.getInteger(MAX_WORKERS_PROPERTY);
    return (cap != null && cap > 0) ? Math.min(requested, cap) : requested;
  }

  @FunctionalInterface
  private interface Action<T> {
    void run(T item);
  }

  /**
   * Tolerates a few failed creates, as {@link LineageGraphLoader} does, but no more than 1%: the IT
   * asserts exact answers, and a graph missing more than that would fail them for the wrong reason.
   */
  private static <T> void submitAll(
      final ExecutorService executor,
      final List<T> items,
      final String what,
      final Action<T> action) {
    final List<Future<?>> futures = new ArrayList<>(items.size());
    for (final T item : items) {
      futures.add(executor.submit(() -> action.run(item)));
    }
    int failed = 0;
    Throwable first = null;
    for (final Future<?> future : futures) {
      try {
        future.get(TASK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("Interrupted while creating " + what, e);
      } catch (final ExecutionException | TimeoutException e) {
        failed++;
        first = first == null ? e : first;
      }
    }
    if (failed > 0) {
      LOG.warn("{}: {}/{} failed", what, failed, items.size(), first);
    }
    if (failed > items.size() / 100) {
      throw new IllegalStateException(
          failed + " of " + items.size() + " " + what + " failed", first);
    }
  }
}
