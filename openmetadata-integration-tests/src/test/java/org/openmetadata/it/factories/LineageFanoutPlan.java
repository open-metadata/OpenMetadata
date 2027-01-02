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

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;

/**
 * Every entity and edge {@link LineageFanoutLoader} creates, decided before anything is sent, so the
 * IT knows the exact answer each lineage request must return: which nodes a filter keeps, which a
 * search matches, which a restricted user may not see.
 *
 * <p>A pure function of the spec and the service names: the same inputs always plan the same graph.
 */
public final class LineageFanoutPlan {

  public static final String ROOT_SCHEMA = "DW_Main";
  public static final String UPSTREAM_SCHEMA = "Sources_Administration_Gen2";
  public static final String EDGE_CASE_SCHEMA = "GEO_Ref";
  public static final String WIDE_SCHEMA = "ANL_Sandbox";
  public static final String SAME_NAME = "orders_summary";
  public static final List<String> SAME_NAME_SCHEMAS =
      List.of("FIN_Marts", "PAY_Marts", "OPS_Staging");
  public static final List<String> DOWNSTREAM_SCHEMAS =
      List.of(
          "DE_ETL_Objects",
          "DW_Others",
          "DE_Manual",
          "DA_Comp",
          "BI_Reports",
          "DS_Features",
          "FIN_Marts",
          "RISK_Marts",
          "OPS_Staging",
          "CRM_Core",
          "PAY_Core",
          "PAY_Marts",
          "KYC_Core",
          "MKT_Marts",
          "SUP_Ops",
          "HR_People",
          "PRD_Usage",
          "GEO_Ref",
          "ACC_Ledger",
          "TRS_Treasury",
          "CMP_Compliance",
          WIDE_SCHEMA,
          "EXT_Partners",
          "z_archive_2024");
  public static final String LOOKER_VIEW_DISPLAY_NAME = "view_dim_countries_entities";
  public static final String TIER_HIDDEN_FROM_RESTRICTED = "Tier.Tier3";
  public static final String PII_TAG = "PII.Sensitive";
  public static final List<String> TERMS =
      List.of("Country", "Payment", "Merchant", "Settlement", "Chargeback", "Calendar");

  /** Only the wide root's hit carries it, so a glossary filter selects exactly that node. */
  public static final String WIDE_HIT_TERM = "Calendar";

  public static final int OWNERS = 6;

  /** Names that stress case folding, the keyword field's length limit and wildcard characters. */
  public static final List<EdgeCase> EDGE_CASES =
      List.of(
          new EdgeCase("laender_uebersicht", "Länder_Übersicht", List.of("übersicht", "LÄNDER")),
          new EdgeCase("istanbul_view", "İstanbul_Görünüm", List.of("istanbul")),
          new EdgeCase("strasse_dim", "STRASSE_ß_dim", List.of("straße", "STRASSE")),
          new EdgeCase(
              "x".repeat(240) + "_very_long_name", "very long fqn node", List.of("very_long_name")),
          new EdgeCase("weird_star_q_name", "rpt*Weird?Name", List.of("rpt*weird", "weird?name")));

  private static final List<String> PREFIXES =
      List.of(
          "pre_",
          "stg_",
          "View_",
          "Fact_",
          "Dim_",
          "MView_",
          "tmp_",
          "agg_",
          "rpt_",
          "Team_-_Ops_-_");
  private static final List<String> SUBJECTS =
      List.of(
          "Countries",
          "Customer_360",
          "Payments",
          "Holidays",
          "Contact_History",
          "Merchants",
          "Payouts",
          "FX_Rates",
          "Risk_Scores",
          "Accounts",
          "Transactions",
          "KYC",
          "Chargebacks",
          "Fees",
          "Settlements",
          "Invoices",
          "Partners",
          "Campaigns",
          "Sessions",
          "Tickets",
          "CJ_First_Contact",
          "Regions");
  private static final List<String> SUFFIXES =
      List.of("", "_v2", "_daily", "_monthly", "_eu", "_us", "_snapshot", "_hist");
  private static final List<String> BASE_COLUMNS =
      List.of(
          "country_id",
          "country_code",
          "country_name",
          "continent",
          "region",
          "currency",
          "is_active",
          "updated_at",
          "created_at",
          "iso2",
          "iso3",
          "phone_prefix",
          "eu_member",
          "risk_level");
  private static final List<String> OTHER_MODELS =
      List.of(
          "countries_lookup",
          "country_risk",
          "country_payouts",
          "country_fees",
          "geo_rollup",
          "eu_countries",
          "country_kyc",
          "country_merchants");
  private static final int MAX_MAPPED_COLUMNS = 9;

  public enum Domain {
    BUSINESS_APPLICATION("Business Application"),
    FINANCE("Finance"),
    RISK("Risk");

    private final String label;

    Domain(final String label) {
      this.label = label;
    }

    public String label() {
      return label;
    }
  }

  public record EdgeCase(String name, String displayName, List<String> searches) {}

  /** {@code owner} indexes the plan's owners; {@code null} fields mean "not set". */
  public record Governance(Domain domain, Integer owner, String tier, String term, boolean pii) {
    static final Governance NONE = new Governance(null, null, null, null, false);

    public boolean hiddenFromRestricted() {
      return TIER_HIDDEN_FROM_RESTRICTED.equals(tier);
    }
  }

  public record Column(String name, String dataType, boolean pii) {}

  public record PlannedTable(
      String fqn,
      String schema,
      String name,
      String displayName,
      List<Column> columns,
      Governance governance,
      String viewSql) {}

  public record PlannedDataModel(
      String fqn, String name, String displayName, Governance governance) {}

  public record PlannedDashboard(String fqn, String name, String displayName) {}

  /** {@code heavy} edges carry column mappings and SQL, like a real view edge. */
  public record PlannedEdge(
      String fromType,
      String fromFqn,
      String toType,
      String toFqn,
      boolean carried,
      boolean heavy) {}

  public record Names(
      String databaseService, String database, String lookerService, String pipelineService) {

    String table(final String schema, final String name) {
      return databaseService + "." + database + "." + schema + "." + name;
    }

    String dataModel(final String name) {
      return lookerService + ".model." + name;
    }

    String dashboard(final String name) {
      return lookerService + "." + name;
    }
  }

  private final Names names;
  private final Random random;
  private final Map<String, PlannedTable> tables = new LinkedHashMap<>();
  private final Map<String, PlannedDataModel> dataModels = new LinkedHashMap<>();
  private final Map<String, PlannedDashboard> dashboards = new LinkedHashMap<>();
  private final Set<PlannedEdge> edges = new LinkedHashSet<>();
  private final Set<String> usedNames = new HashSet<>();

  private final String root;
  private final List<String> upstream = new ArrayList<>();
  private final List<String> depth1Tables = new ArrayList<>();
  private final List<String> sameNameTables = new ArrayList<>();
  private final List<String> edgeCaseTables = new ArrayList<>();
  private final List<String> lookerCopies = new ArrayList<>();
  private final List<String> depth2Tables = new ArrayList<>();
  private final List<String> depth3Tables = new ArrayList<>();
  private final List<String> wideChildren = new ArrayList<>();
  private final List<String> softDeleted;
  private final String wideRoot;
  private final String wideHit;
  private final String fanInRoot;
  private final String pipelineFqn;

  private LineageFanoutPlan(final LineageFanoutSpec spec, final Names names) {
    this.names = names;
    this.random = new Random(spec.seed());
    this.pipelineFqn = names.pipelineService() + ".dim_countries_fanout";

    final String up1 =
        addTable(
            names.table("DW_Others", "Dim_Countries"),
            "DW_Others",
            "Dim_Countries",
            40,
            tier("Tier.Tier1"),
            null);
    upstream.add(up1);
    upstream.add(
        addTable(
            names.table("DW_Others", "Dim_Countries_Continents"),
            "DW_Others",
            "Dim_Countries_Continents",
            9,
            Governance.NONE,
            null));
    upstream.add(
        addTable(
            names.table(UPSTREAM_SCHEMA, "full_CountriesTbl_Current"),
            UPSTREAM_SCHEMA,
            "full_CountriesTbl_Current",
            29,
            Governance.NONE,
            null));
    root =
        addTable(
            names.table(ROOT_SCHEMA, "View_Dim_Countries"),
            ROOT_SCHEMA,
            "View_Dim_Countries",
            38,
            tier("Tier.Tier1"),
            viewSql(up1));
    edges.add(edge("table", up1, "table", root, false, true));
    edges.add(edge("table", upstream.get(1), "table", up1, false, true));
    edges.add(edge("table", upstream.get(2), "table", up1, false, true));

    planDepth1(spec);
    planDepth2(spec);
    planDepth3(spec);
    planLooker(spec);
    wideRoot =
        addTable(
            names.table(ROOT_SCHEMA, "Dim_Calendar"),
            ROOT_SCHEMA,
            "Dim_Calendar",
            12,
            tier("Tier.Tier1"),
            null);
    wideHit = planWideRoot(spec);
    fanInRoot =
        addTable(
            names.table(ROOT_SCHEMA, "Fact_Fanin"),
            ROOT_SCHEMA,
            "Fact_Fanin",
            30,
            tier("Tier.Tier1"),
            null);
    for (final String parent : sample(depth2Tables, spec.fanInParents())) {
      edges.add(edge("table", parent, "table", fanInRoot, false, true));
    }
    softDeleted =
        List.copyOf(sample(depth1Tables.subList(0, depth1Tables.size()), spec.softDeleted()));
  }

  public static LineageFanoutPlan of(final LineageFanoutSpec spec, final Names names) {
    return new LineageFanoutPlan(spec, names);
  }

  // ---------------- planning ----------------

  private void planDepth1(final LineageFanoutSpec spec) {
    for (int i = 0; i < spec.depth1Tables(); i++) {
      final String schema = pick(DOWNSTREAM_SCHEMAS);
      final String name = uniqueName();
      depth1Tables.add(
          addTable(
              names.table(schema, name),
              schema,
              name,
              between(20, 60),
              randomGovernance(0.08),
              random.nextDouble() < 0.6 ? viewSql(root) : null));
    }
    for (final String schema : SAME_NAME_SCHEMAS) {
      sameNameTables.add(
          addTable(
              names.table(schema, SAME_NAME),
              schema,
              SAME_NAME,
              24,
              randomGovernance(0.08),
              viewSql(root)));
    }
    for (final EdgeCase edgeCase : EDGE_CASES) {
      final String fqn = names.table(EDGE_CASE_SCHEMA, edgeCase.name());
      tables.put(
          fqn,
          new PlannedTable(
              fqn,
              EDGE_CASE_SCHEMA,
              edgeCase.name(),
              edgeCase.displayName(),
              columns(1, 0, false),
              Governance.NONE,
              null));
      edgeCaseTables.add(fqn);
    }
    final int carried = spec.pipelineCarried();
    for (int i = 0; i < depth1Tables.size(); i++) {
      edges.add(edge("table", root, "table", depth1Tables.get(i), i < carried, true));
    }
    for (final String fqn : sameNameTables) {
      edges.add(edge("table", root, "table", fqn, false, true));
    }
    for (final String fqn : edgeCaseTables) {
      edges.add(edge("table", root, "table", fqn, false, false));
    }
  }

  /** Skewed: a few depth-1 tables feed many, most feed none; 15% of depth-2 tables have a second parent. */
  private void planDepth2(final LineageFanoutSpec spec) {
    final double[] weights =
        IntStream.range(0, depth1Tables.size())
            .mapToDouble(rank -> 1.0 / Math.pow(rank + 1, 0.8))
            .toArray();
    final double total = java.util.Arrays.stream(weights).sum();
    for (int i = 0; i < spec.depth2Tables(); i++) {
      final String parent = depth1Tables.get(weightedIndex(weights, total));
      final String schema = pick(DOWNSTREAM_SCHEMAS);
      final String name = uniqueName();
      final String fqn =
          addTable(
              names.table(schema, name),
              schema,
              name,
              between(15, 45),
              randomGovernance(0.08),
              random.nextDouble() < 0.5 ? viewSql(parent) : null);
      depth2Tables.add(fqn);
      edges.add(edge("table", parent, "table", fqn, false, true));
      if (random.nextDouble() < 0.15) {
        edges.add(edge("table", pick(depth1Tables), "table", fqn, false, true));
      }
    }
  }

  private void planDepth3(final LineageFanoutSpec spec) {
    for (int i = 0; i < spec.depth3Tables(); i++) {
      final String parent = pick(depth2Tables);
      final String schema = pick(DOWNSTREAM_SCHEMAS);
      final String name = uniqueName();
      final String fqn =
          addTable(
              names.table(schema, name),
              schema,
              name,
              between(10, 30),
              randomGovernance(0.08),
              null);
      depth3Tables.add(fqn);
      edges.add(edge("table", parent, "table", fqn, false, true));
    }
  }

  /**
   * One LookML view repeated per LookML model, as the Looker connector emits it today: the same
   * display name on {@code lookerCopies} data models. The tenth copy always carries the Business
   * Application domain, so that domain filter always has a Looker match.
   */
  private void planLooker(final LineageFanoutSpec spec) {
    for (int i = 1; i <= spec.lookerCopies(); i++) {
      final String name =
          String.format(Locale.ROOT, "z_model_%02d_view_dim_countries_entities_view", i);
      final Governance governance =
          i == 10
              ? new Governance(Domain.BUSINESS_APPLICATION, null, null, null, false)
              : randomGovernance(0);
      addDataModel(name, LOOKER_VIEW_DISPLAY_NAME, governance);
      lookerCopies.add(names.dataModel(name));
    }
    for (int i = 0; i < spec.otherDataModels(); i++) {
      final String model =
          OTHER_MODELS.get(i % OTHER_MODELS.size()) + (i < OTHER_MODELS.size() ? "" : "_" + i);
      addDataModel("core_" + model + "_view", model, randomGovernance(0));
    }
    for (final PlannedDataModel model : List.copyOf(dataModels.values())) {
      edges.add(edge("table", root, "dashboardDataModel", model.fqn(), false, false));
      final int count = between(1, 3);
      for (int d = 0; d < count; d++) {
        final String name = model.name() + "_dash_" + d;
        final String fqn = names.dashboard(name);
        dashboards.put(
            fqn, new PlannedDashboard(fqn, name, model.displayName() + " dashboard " + d));
        edges.add(edge("dashboardDataModel", model.fqn(), "dashboard", fqn, false, false));
      }
    }
  }

  /** Light children (few columns, no mappings); the hit sits near the end, past the walk cap. */
  private String planWideRoot(final LineageFanoutSpec spec) {
    final int hitIndex = Math.max(0, spec.wideRootChildren() - 7);
    String hit = null;
    for (int i = 0; i < spec.wideRootChildren(); i++) {
      final String name = String.format(Locale.ROOT, "cal_consumer_%05d", i);
      final Governance governance =
          i == hitIndex
              ? new Governance(Domain.RISK, null, "Tier.Tier1", WIDE_HIT_TERM, false)
              : withoutTerm(randomGovernance(0.08));
      final String fqn =
          addTable(names.table(WIDE_SCHEMA, name), WIDE_SCHEMA, name, 5, governance, null);
      wideChildren.add(fqn);
      edges.add(edge("table", wideRoot, "table", fqn, false, false));
      if (i == hitIndex) {
        hit = fqn;
      }
    }
    return hit;
  }

  private String addTable(
      final String fqn,
      final String schema,
      final String name,
      final int columns,
      final Governance governance,
      final String viewSql) {
    if (tables.containsKey(fqn)) {
      return fqn;
    }
    tables.put(
        fqn,
        new PlannedTable(
            fqn,
            schema,
            name,
            null,
            columns(columns, tables.size(), governance.pii()),
            governance,
            viewSql));
    return fqn;
  }

  private void addDataModel(
      final String name, final String displayName, final Governance governance) {
    final String fqn = names.dataModel(name);
    dataModels.put(fqn, new PlannedDataModel(fqn, name, displayName, governance));
  }

  private String uniqueName() {
    while (true) {
      final String name =
          pick(PREFIXES)
              + pick(SUBJECTS)
              + pick(SUFFIXES)
              + String.format(Locale.ROOT, "_%04d", random.nextInt(10_000));
      if (usedNames.add(name)) {
        return name;
      }
    }
  }

  private Governance randomGovernance(final double hiddenShare) {
    final double roll = random.nextDouble();
    final Domain domain =
        roll < 0.10
            ? Domain.BUSINESS_APPLICATION
            : roll < 0.40 ? Domain.FINANCE : roll < 0.50 ? Domain.RISK : null;
    final Integer owner = random.nextDouble() < 0.6 ? random.nextInt(OWNERS) : null;
    final String tier;
    if (random.nextDouble() < hiddenShare) {
      tier = TIER_HIDDEN_FROM_RESTRICTED;
    } else {
      tier = List.of("Tier.Tier1", "Tier.Tier2", "", "").get(random.nextInt(4));
    }
    final String term =
        random.nextDouble() < 0.05 ? TERMS.get(random.nextInt(TERMS.size() - 1)) : null;
    return new Governance(
        domain, owner, tier.isEmpty() ? null : tier, term, random.nextDouble() < 0.2);
  }

  private static Governance withoutTerm(final Governance governance) {
    return new Governance(
        governance.domain(), governance.owner(), governance.tier(), null, governance.pii());
  }

  private static Governance tier(final String tier) {
    return new Governance(null, null, tier, null, false);
  }

  /** The base columns first, so every edge can map the first {@value #MAX_MAPPED_COLUMNS}. */
  private List<Column> columns(final int count, final int seed, final boolean pii) {
    final Random columnRandom = new Random(seed);
    final List<String> dataTypes =
        List.of("STRING", "INT", "BIGINT", "NUMERIC", "TIMESTAMP", "DATE", "BOOLEAN", "FLOAT");
    final List<Column> columns = new ArrayList<>(count);
    for (int i = 0; i < count; i++) {
      final String name =
          i < BASE_COLUMNS.size()
              ? BASE_COLUMNS.get(i)
              : String.format(
                  Locale.ROOT,
                  "%s_%s_%d",
                  List.of("amt", "cnt", "flag", "dt", "id", "name", "pct", "code")
                      .get(columnRandom.nextInt(8)),
                  SUBJECTS.get(columnRandom.nextInt(SUBJECTS.size())).toLowerCase(Locale.ROOT),
                  i);
      final boolean piiColumn = pii && ("country_name".equals(name) || "phone_prefix".equals(name));
      columns.add(
          new Column(name, dataTypes.get(columnRandom.nextInt(dataTypes.size())), piiColumn));
    }
    return columns;
  }

  private String viewSql(final String source) {
    return "CREATE OR REPLACE VIEW AS\nWITH base AS (\n  SELECT "
        + String.join(", ", BASE_COLUMNS.subList(0, 12))
        + "\n  FROM `"
        + source
        + "` c\n"
        + "  WHERE c.is_active = TRUE AND c.updated_at >= TIMESTAMP_SUB(CURRENT_TIMESTAMP(), INTERVAL 400 DAY)\n)\n"
        + "SELECT b.*, CURRENT_TIMESTAMP() AS etl_loaded_at FROM base b\n";
  }

  private static PlannedEdge edge(
      final String fromType,
      final String from,
      final String toType,
      final String to,
      final boolean carried,
      final boolean heavy) {
    return new PlannedEdge(fromType, from, toType, to, carried, heavy);
  }

  private <T> T pick(final List<T> values) {
    return values.get(random.nextInt(values.size()));
  }

  private int between(final int min, final int max) {
    return min + random.nextInt(max - min + 1);
  }

  private int weightedIndex(final double[] weights, final double total) {
    double target = random.nextDouble() * total;
    for (int i = 0; i < weights.length; i++) {
      target -= weights[i];
      if (target <= 0) {
        return i;
      }
    }
    return weights.length - 1;
  }

  private List<String> sample(final List<String> from, final int count) {
    final List<String> shuffled = new ArrayList<>(from);
    Collections.shuffle(shuffled, random);
    return shuffled.subList(0, Math.min(count, shuffled.size()));
  }

  // ---------------- what the IT reads ----------------

  public Names names() {
    return names;
  }

  public String root() {
    return root;
  }

  public List<String> upstream() {
    return List.copyOf(upstream);
  }

  public String wideRoot() {
    return wideRoot;
  }

  public String wideHit() {
    return wideHit;
  }

  public String fanInRoot() {
    return fanInRoot;
  }

  public String pipeline() {
    return pipelineFqn;
  }

  public Map<String, PlannedTable> tables() {
    return Collections.unmodifiableMap(tables);
  }

  public Map<String, PlannedDataModel> dataModels() {
    return Collections.unmodifiableMap(dataModels);
  }

  public Map<String, PlannedDashboard> dashboards() {
    return Collections.unmodifiableMap(dashboards);
  }

  public List<PlannedEdge> edges() {
    return List.copyOf(edges);
  }

  public List<String> lookerCopies() {
    return List.copyOf(lookerCopies);
  }

  public String lookerCopyWithDomain() {
    return lookerCopies.get(Math.min(9, lookerCopies.size() - 1));
  }

  public List<String> sameNameTables() {
    return List.copyOf(sameNameTables);
  }

  public List<String> edgeCaseTables() {
    return List.copyOf(edgeCaseTables);
  }

  public List<String> softDeleted() {
    return softDeleted;
  }

  public List<String> wideChildren() {
    return List.copyOf(wideChildren);
  }

  /**
   * The nodes a downstream walk from {@code start} first reaches at each depth (1-based), the way
   * the server walks it: a soft-deleted node is neither returned nor walked through.
   */
  public List<Set<String>> downstreamByDepth(final String start, final int maxDepth) {
    final Map<String, List<String>> children = new LinkedHashMap<>();
    for (final PlannedEdge edge : edges) {
      children.computeIfAbsent(edge.fromFqn(), key -> new ArrayList<>()).add(edge.toFqn());
    }
    final Set<String> deleted = new HashSet<>(softDeleted);
    final Set<String> seen = new HashSet<>(List.of(start));
    final List<Set<String>> levels = new ArrayList<>();
    Set<String> frontier = Set.of(start);
    for (int depth = 1; depth <= maxDepth; depth++) {
      final Set<String> next = new LinkedHashSet<>();
      for (final String node : frontier) {
        for (final String child : children.getOrDefault(node, List.of())) {
          if (!deleted.contains(child) && seen.add(child)) {
            next.add(child);
          }
        }
      }
      levels.add(next);
      frontier = next;
    }
    return levels;
  }

  /** Live nodes one level below the root. */
  public Set<String> liveDepth1() {
    return downstreamByDepth(root, 1).get(0);
  }

  public String depth1Sample() {
    return depth1Tables.get(depth1Tables.size() / 2);
  }

  public String depth2Sample() {
    return depth2Tables.get(depth2Tables.size() / 2);
  }

  public String depth3Sample() {
    return depth3Tables.get(depth3Tables.size() / 3);
  }

  public Governance governanceOf(final String fqn) {
    final PlannedTable table = tables.get(fqn);
    if (table != null) {
      return table.governance();
    }
    final PlannedDataModel model = dataModels.get(fqn);
    return model != null ? model.governance() : Governance.NONE;
  }

  /** Whether the restricted user's deny rule hides this node. */
  public boolean hiddenFromRestricted(final String fqn) {
    return governanceOf(fqn).hiddenFromRestricted();
  }

  public int mappedColumns(final PlannedEdge edge) {
    final int from = tables.get(edge.fromFqn()).columns().size();
    final int to = tables.get(edge.toFqn()).columns().size();
    return Math.min(MAX_MAPPED_COLUMNS, Math.min(from, to));
  }

  public List<String> mappedColumnNames(final PlannedEdge edge) {
    return BASE_COLUMNS.subList(0, mappedColumns(edge));
  }
}
