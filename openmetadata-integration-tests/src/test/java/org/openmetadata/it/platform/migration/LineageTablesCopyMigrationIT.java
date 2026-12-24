package org.openmetadata.it.platform.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v220.lineage.LineageRowCopier;
import org.openmetadata.service.migration.utils.v220.lineage.LineageRowCopier.Mode;
import org.openmetadata.service.migration.utils.v220.lineage.LineageRowCopier.Result;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * The 2.2.0 step that copies {@code entity_relationship} lineage into the lineage tables. Each test
 * owns every row of its scratch database, so the full walk visits this test's edges alone.
 */
@ExtendWith(TestNamespaceExtension.class)
class LineageTablesCopyMigrationIT {

  private static final String[] TABLES = {
    "entity_relationship",
    "table_entity",
    "pipeline_entity",
    "dashboard_entity",
    "storage_container_entity",
    "bot_entity",
    "lineage_node",
    "lineage_edge",
    "lineage_edge_detail",
    "lineage_column",
    "lineage_column_edge",
    "lineage_text"
  };
  private static final Map<String, String> ASSET_TABLES =
      Map.of(
          "table", "table_entity",
          "pipeline", "pipeline_entity",
          "dashboard", "dashboard_entity",
          "container", "storage_container_entity");

  private static final String FACTS =
      """
      SELECT CONCAT_WS('|', e.source, COALESCE(v.entity_id, '-'), COALESCE(q.body, '-'),
                       COALESCE(n.body, '-'), COALESCE(d.temp_tables, '-'), e.created_at)
      FROM lineage_edge e
      LEFT JOIN lineage_node v ON v.node_key = e.via_key
      LEFT JOIN lineage_edge_detail d ON d.edge_key = e.edge_key
      LEFT JOIN lineage_text q ON q.text_key = d.sql_key
      LEFT JOIN lineage_text n ON n.text_key = d.description_key
      ORDER BY e.source, e.via_key
      """;
  private static final String MAPPINGS =
      """
      SELECT CONCAT(f.name, ' -', COALESCE(x.body, ''), '-> ', t.name, ' #', m.mapping_no)
      FROM lineage_column_edge m
      JOIN lineage_column f ON f.column_key = m.from_column_key
      JOIN lineage_column t ON t.column_key = m.to_column_key
      LEFT JOIN lineage_text x ON x.text_key = m.function_key
      ORDER BY t.name, m.mapping_no, f.name
      """;

  private record Asset(String type, String id, String fqn) {}

  @Test
  void everyPartOfAnEdgeIsCopied() {
    inScratch(
        db -> {
          Asset orders = db.asset("table", "svc.db.s.orders");
          Asset daily = db.asset("table", "svc.db.s.daily");
          Asset job = db.asset("pipeline", "airflow.job");
          db.edge(
              orders,
              daily,
              """
              {"source":"PipelineLineage","sqlQuery":"insert into daily","description":"nightly",
               "pipeline":{"id":"%s","type":"pipeline"},"createdAt":5,"updatedAt":9,
               "tempLineageTables":[{"fromEntity":"a","toEntity":"b"}],
               "columnsLineage":[
                 {"fromColumns":["svc.db.s.orders.a","svc.db.s.orders.b"],
                  "toColumn":"svc.db.s.daily.total","function":"concat(a, b)"},
                 {"fromColumns":["svc.db.s.orders.c"],"toColumn":"svc.db.s.daily.total"}]}
              """
                  .formatted(job.id()));

          assertEquals(new Result(1, 1, 0), db.run(Mode.REPAIR));

          assertEquals(
              List.of(
                  "4|"
                      + job.id()
                      + "|insert into daily|nightly|[{\"fromEntity\":\"a\",\"toEntity\":\"b\"}]|5"),
              db.read(FACTS));
          assertEquals(
              List.of("c --> total #0", "a -concat(a, b)-> total #1", "b -concat(a, b)-> total #1"),
              db.read(MAPPINGS));
          assertTrue(db.run(Mode.REPORT).agreed(), "the copy says what the row says");
        });
  }

  @Test
  void aManualEdgeKeepsAPersonsRankOnlyWhenNoBotWroteIt() {
    inScratch(
        db -> {
          db.bot("ingestion-bot");
          Asset source = db.asset("table", "svc.db.s.source");
          db.edge(
              source,
              db.asset("table", "svc.db.s.by_person"),
              "{\"source\":\"Manual\",\"updatedBy\":\"ana\",\"description\":\"person\"}");
          db.edge(
              source,
              db.asset("table", "svc.db.s.by_bot"),
              "{\"source\":\"Manual\",\"updatedBy\":\"ingestion-bot\",\"description\":\"bot\"}");
          db.edge(source, db.asset("table", "svc.db.s.no_details"), null);

          db.run(Mode.REPAIR);

          assertEquals(
              List.of("0|-|-|-|-|0", "0|-|-|bot|-|0", "1|-|-|person|-|0"),
              db.read(FACTS).stream().sorted().toList());
        });
  }

  @Test
  void rollupsAndEdgesOfAssetsThatAreGoneAreNotCopied() {
    inScratch(
        db -> {
          Asset table = db.asset("table", "svc.db.s.t");
          db.edge(table, new Asset("table", UUID.randomUUID().toString(), "gone"), "{}");
          db.edge(
              new Asset("domain", UUID.randomUUID().toString(), "a"),
              new Asset("domain", UUID.randomUUID().toString(), "b"),
              "{\"source\":\"ChildAssets\",\"assetEdges\":3}");

          assertEquals(new Result(0, 0, 0), db.run(Mode.REPAIR));
          assertEquals(List.of(), db.read(FACTS));
        });
  }

  @Test
  void aColumnIsNamedByItsPlaceInsideTheAsset() {
    inScratch(
        db -> {
          Asset moved = db.asset("container", "s3.new_parent.events");
          Asset dashboard = db.asset("dashboard", "looker.sales");
          db.edge(
              moved,
              dashboard,
              """
              {"columnsLineage":[{"fromColumns":["s3.old_parent.events.user.\\"first.name\\""],
                                  "toColumn":"looker.top_customers"}]}
              """);

          db.run(Mode.REPAIR);

          assertEquals(
              List.of("user.\"first.name\" --> looker.top_customers #0"), db.read(MAPPINGS));
          assertTrue(db.run(Mode.REPORT).agreed());
        });
  }

  @Test
  void aLaterRunRepairsOnlyWhatDiffers() {
    inScratch(
        db -> {
          Asset source = db.asset("table", "svc.db.s.source");
          Asset changed = db.asset("table", "svc.db.s.changed");
          Asset deleted = db.asset("table", "svc.db.s.deleted");
          db.edge(source, changed, "{\"source\":\"ViewLineage\",\"sqlQuery\":\"v1\"}");
          db.edge(source, deleted, "{\"source\":\"ViewLineage\",\"sqlQuery\":\"gone\"}");
          db.edge(
              source,
              db.asset("table", "svc.db.s.same"),
              "{\"source\":\"QueryLineage\",\"sqlQuery\":\"same\"}");
          db.run(Mode.REPAIR);

          db.edge(source, changed, "{\"source\":\"ViewLineage\",\"sqlQuery\":\"v2\"}");
          db.deleteEdge(source, deleted);

          assertEquals(new Result(2, 1, 1), db.run(Mode.REPORT));
          assertEquals(new Result(2, 1, 1), db.run(Mode.REPAIR), "a report changes nothing");
          assertEquals(List.of("2|-|v2|-|-|0", "3|-|same|-|-|0"), db.read(FACTS));
          assertTrue(db.run(Mode.REPORT).agreed());
        });
  }

  @Test
  void moreEdgesThanOnePageHoldsAreAllCopied() {
    inScratch(
        db -> {
          Asset hub = db.asset("table", "svc.db.s.hub");
          for (int i = 0; i < 1203; i++) {
            db.edge(
                i % 2 == 0 ? hub : db.asset("table", "svc.db.s.up" + i),
                db.asset("table", "svc.db.s.down" + i),
                "{\"source\":\"ViewLineage\"}");
          }

          assertEquals(new Result(1203, 1203, 0), db.run(Mode.REPAIR));
          assertEquals(new Result(1203, 0, 0), db.run(Mode.REPORT));
        });
  }

  @Test
  void edgesTooLargeToShareAPageAreAllCopied() {
    inScratch(
        db -> {
          Asset hub = db.asset("table", "svc.db.s.hub");
          String sql = "select 1 ".repeat(600_000);
          for (int i = 0; i < 4; i++) {
            db.edge(
                hub,
                db.asset("table", "svc.db.s.wide" + i),
                "{\"source\":\"QueryLineage\",\"sqlQuery\":\"%s\"}".formatted(sql + i));
            db.edge(hub, db.asset("table", "svc.db.s.small" + i), "{\"source\":\"ViewLineage\"}");
          }

          assertEquals(new Result(8, 8, 0), db.run(Mode.REPAIR));
          assertEquals(new Result(8, 0, 0), db.run(Mode.REPORT));
        });
  }

  private static void inScratch(Consumer<Lineage> body) {
    ScratchDatabase.withDatabase(
        scratch -> {
          ScratchTables.create(scratch, TABLES);
          body.accept(new Lineage(scratch));
        });
  }

  private record Lineage(Handle handle) {

    Result run(Mode mode) {
      return LineageRowCopier.run(handle, ScratchDatabase.dialect(), mode);
    }

    List<String> read(String sql) {
      return handle.createQuery(sql).mapTo(String.class).list();
    }

    Asset asset(String type, String fqn) {
      Asset asset = new Asset(type, UUID.randomUUID().toString(), fqn);
      insertEntity(
          ASSET_TABLES.get(type),
          FullyQualifiedName.buildHash(fqn),
          Map.of("id", asset.id(), "name", fqn, "fullyQualifiedName", fqn));
      return asset;
    }

    void bot(String user) {
      insertEntity(
          "bot_entity",
          FullyQualifiedName.buildHash(user),
          Map.of(
              "id", UUID.randomUUID().toString(), "name", user, "botUser", Map.of("name", user)));
    }

    private void insertEntity(String table, String hash, Map<String, Object> fields) {
      Map<String, Object> entity = new HashMap<>(fields);
      entity.putAll(Map.of("updatedAt", 1, "updatedBy", "admin", "deleted", false));
      String key = "bot_entity".equals(table) ? "nameHash" : "fqnHash";
      handle
          .createUpdate(
              "INSERT INTO %s (json, %s) VALUES (%s, :hash)".formatted(table, key, json(":json")))
          .bind("json", JsonUtils.pojoToJson(entity))
          .bind("hash", hash)
          .execute();
    }

    void edge(Asset from, Asset to, String details) {
      deleteEdge(from, to);
      handle
          .createUpdate(
              "INSERT INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation, json)"
                  + " VALUES (:from, :to, :fromType, :toType, :upstream, %s)"
                      .formatted(json(":details")))
          .bind("from", from.id())
          .bind("to", to.id())
          .bind("fromType", from.type())
          .bind("toType", to.type())
          .bind("upstream", Relationship.UPSTREAM.ordinal())
          .bind("details", details)
          .execute();
    }

    void deleteEdge(Asset from, Asset to) {
      handle.execute(
          "DELETE FROM entity_relationship WHERE fromId = ? AND toId = ?", from.id(), to.id());
    }

    private static String json(String bind) {
      return ScratchDatabase.dialect() == ConnectionType.MYSQL
          ? bind
          : "CAST(%s AS jsonb)".formatted(bind);
    }
  }
}
