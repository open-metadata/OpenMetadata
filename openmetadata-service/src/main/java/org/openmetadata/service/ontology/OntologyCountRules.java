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

package org.openmetadata.service.ontology;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.api.data.NativeOntologyCount;
import org.openmetadata.schema.api.data.NativeOntologyCount.State;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnConstraint;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyJoinColumnPair;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.ontology.OntologyRelationPath.Lookup;

/**
 * When the stored profiles of a table give the exact number of a class's records or of a
 * relation's links, and when they do not. A count is exact or it is absent. A profile's table row
 * count is never read, because the profiler may take it from the engine's catalog, where it can be
 * an estimate (ADR:2026-11-22-a-count-is-exact-or-absent). The column metrics {@code valuesCount},
 * {@code nullCount} and {@code distinctCount} are counted over the rows the profiler read, which
 * can be the whole table, a sample, a partition window or the result of a query.
 *
 * <p>Nothing here reads a database or a policy. Callers pass what they read.
 */
final class OntologyCountRules {
  /**
   * The identity row first, then the other table rows of a class, at most {@value #ROWS_PER_CLASS}
   * in all, so that the response of a page of classes is read with rows well inside one scan page.
   * A class that holds a relation onto a table and whose rows hold no confirmed join onto it is
   * read again in full, as {@link #JOIN_HOLDERS_PER_CLASS} rows, so that its state is the one the
   * statements of the mapping give.
   */
  static final int ROWS_PER_CLASS = 5;

  /**
   * The identity row and the contributing rows that the statements of the mapping read, one more
   * than they accept, so that a class over the limit is told from a class at it.
   */
  static final int JOIN_HOLDERS_PER_CLASS = OntologyMappingReader.MAX_CONTRIBUTING_TABLES + 2;

  /**
   * Maximum gap between the table profile timestamp (captured when profiling starts) and a column
   * profile timestamp (captured when that column's queries finish) for both to belong to the same
   * profile run. Five minutes accommodates per-column query duration while rejecting a column
   * profile written by a separate later run.
   */
  static final long MAX_PROFILE_RUN_GAP_MS = 5L * 60L * 1000L;

  /**
   * The engines that check a declared primary or unique key, so a duplicate row cannot exist
   * beside one. Snowflake, BigQuery, Redshift, Databricks, Unity Catalog, Synapse and Fabric store
   * a declared key and never check it, so a table there can hold a duplicate that its declared key
   * says is impossible, and no count may rest on the declaration.
   */
  private static final Set<String> ENGINES_THAT_ENFORCE_KEYS =
      Set.of(
          "Postgres",
          "Timescale",
          "Cockroach",
          "Greenplum",
          "Mysql",
          "MariaDB",
          "SingleStore",
          "Mssql",
          "AzureSQL",
          "Oracle",
          "Db2",
          "SQLite");

  private static final Set<ColumnDataType> SQL_SERVER_TRUNCATED_TEXT =
      EnumSet.of(ColumnDataType.TEXT, ColumnDataType.MEDIUMTEXT, ColumnDataType.NTEXT);

  private static final Set<ColumnDataType> SQL_SERVER_TRUNCATED_BINARY =
      EnumSet.of(ColumnDataType.IMAGE);

  private static final Set<ColumnDataType> ORACLE_LENGTH_COUNTED =
      EnumSet.of(
          ColumnDataType.BYTES,
          ColumnDataType.BYTEA,
          ColumnDataType.BINARY,
          ColumnDataType.VARBINARY,
          ColumnDataType.BLOB);

  /**
   * The column types whose distinct values the profiler counts after a transform, by service type,
   * so that {@code distinctCount} can be below the number of distinct values. The profiler's
   * {@code DistinctCount} is {@code count(distinct(CountFn(col)))}, and {@code CountFn}
   * ({@code ingestion/src/metadata/profiler/orm/functions/count.py}) compiles to:
   *
   * <ul>
   *   <li>on the {@code mssql} dialect, which Mssql, AzureSQL, Synapse and MicrosoftFabric all
   *       use ({@code mssql+pyodbc}), {@code cast(col as [nvarchar])} for a column of the
   *       SQLAlchemy type {@code TEXT} or {@code NVARCHAR}, which are the types TEXT, MEDIUMTEXT
   *       and NTEXT (XML is a {@code TEXT} subclass, and the profiler computes no metric for it).
   *       A cast with no length keeps 30 characters, so two values that share their first 30
   *       characters count once;
   *   <li>on the same dialect, {@code cast(col as [varbinary])} for the type IMAGE, which keeps 30
   *       bytes, so two values that share their first 30 bytes count once;
   *   <li>on the {@code oracle} dialect, {@code DBMS_LOB.GETLENGTH(col)} for the {@code
   *       HexByteString} types, which are BYTES, BYTEA, BINARY, VARBINARY and BLOB, so the count
   *       is the number of distinct lengths.
   * </ul>
   *
   * No other dialect function of {@code CountFn} exists, and no other metric function in {@code
   * profiler/metrics/static} or {@code profiler/orm/functions} transforms a value before it is
   * counted. On the SQL path {@code valuesCount} is {@code count(CountFn(col))} and {@code
   * nullCount} is a sum of {@code col IS NULL}: a cast or a length of a null is null and of a value
   * is never null, so neither changes with a transform, and a link count, which reads only those
   * two and tests {@code distinctCount == valuesCount} (a count too low can only fail that test),
   * is not affected there. The dataframe path is different ({@link #PROFILED_FROM_DATAFRAMES}).
   */
  private static final Map<String, Set<ColumnDataType>> TRANSFORMED_BEFORE_DISTINCT_COUNT =
      Map.of(
          "Mssql", union(SQL_SERVER_TRUNCATED_TEXT, SQL_SERVER_TRUNCATED_BINARY),
          "AzureSQL", union(SQL_SERVER_TRUNCATED_TEXT, SQL_SERVER_TRUNCATED_BINARY),
          "Synapse", union(SQL_SERVER_TRUNCATED_TEXT, SQL_SERVER_TRUNCATED_BINARY),
          "MicrosoftFabric", union(SQL_SERVER_TRUNCATED_TEXT, SQL_SERVER_TRUNCATED_BINARY),
          "Oracle", ORACLE_LENGTH_COUNTED);

  /**
   * The service types whose tables are profiled through a dataframe, so that a column's metrics
   * are not counted over the rows as stored. The profiler interface of each reads the table in
   * chunks and casts every chunk to the column types of the catalog before any metric
   * ({@code PandasProfilerInterface._type_casted_dataset}, {@code
   * ingestion/src/metadata/profiler/interface/pandas/profiler_interface.py:121-141}, with the
   * mapping in {@code utils/datalake/datalake_utils.py:337-350}). A null in a string column becomes
   * the text {@code 'None'} or {@code 'nan'}, in a bytes column {@code b'None'}, and in a boolean
   * column {@code True}, so {@code nullCount} falls to 0 and {@code valuesCount} and {@code
   * distinctCount} count the nulls. The service types, with the profiler that each names:
   *
   * <ul>
   *   <li>{@code Datalake}: {@code profiler_class=PandasProfilerInterface}, {@code
   *       ingestion/source/database/datalake/service_spec.py:14}; the class is declared at {@code
   *       profiler/interface/pandas/profiler_interface.py:61};
   *   <li>{@code BurstIQ}: {@code profiler_class=BurstIQProfilerInterface}, {@code
   *       ingestion/source/database/burstiq/service_spec.py:16}; the class extends {@code
   *       PandasProfilerInterface} at {@code
   *       profiler/interface/pandas/burstiq/profiler_interface.py:49}.
   * </ul>
   *
   * No other service type names a profiler that extends {@code PandasProfilerInterface}. The NoSQL
   * service types (Cassandra, DynamoDB, MongoDB) compute no distinct, values or null count at all,
   * so they store no column profile to read.
   */
  private static final Set<String> PROFILED_FROM_DATAFRAMES = Set.of("Datalake", "BurstIQ");

  /**
   * The service types whose column counts come from a catalog's statistics instead of a count over
   * the rows, either because the profiler can read them from the catalog or because the connector
   * writes the profile itself. The stored profile does not say which path made it, a pipeline's
   * {@code useStatistics} can change after a run, and a run can come from outside a pipeline, so no
   * table of these service types gives an exact count. Every profiler that reads catalog statistics
   * extends {@code ProfilerWithStatistics} ({@code
   * profiler/interface/sqlalchemy/stored_statistics_profiler.py:49}), which replaces the counts
   * when {@code useStatistics} is set (lines 69 and 104), and implements the {@code
   * StoredStatisticsSource} of its engine (line 37). Two do:
   *
   * <ul>
   *   <li>{@code Trino}: {@code profiler_class=TrinoProfilerInterface}, {@code
   *       ingestion/source/database/trino/service_spec.py:18}, declared at {@code
   *       profiler/interface/sqlalchemy/trino/profiler_interface.py:37}. {@code distinctCount} is
   *       {@code SHOW STATS} {@code distinct_values_count} ({@code
   *       ingestion/source/database/trino/profiler/system_tables_profiler.py:80}) and {@code
   *       nullCount} is {@code int(row_count * nulls_fraction)} (lines 166-168);
   *   <li>{@code StarRocks}: {@code profiler_class=StarRocksProfilerInterface}, {@code
   *       ingestion/source/database/starrocks/service_spec.py:28}, declared at {@code
   *       profiler/interface/sqlalchemy/starrocks/profiler_interface.py:33}. {@code distinctCount}
   *       is {@code HLL_CARDINALITY(ndv)}, a HyperLogLog estimate ({@code
   *       ingestion/source/database/starrocks/profiler/system_tables_profiler.py:82}).
   * </ul>
   *
   * One connector writes the column profiles itself, from the catalog's statistics: {@code SAS}
   * ({@code ingestion/source/database/sas/metadata.py:468-488}). Its {@code missingCount} becomes
   * {@code nullCount}, its {@code cardinalityCount} becomes {@code distinctCount}, and the table's
   * {@code rowCount} becomes {@code valuesCount}, so {@code valuesCount} counts the null rows.
   *
   * <p>No other profiler or sampler computes a distinct, values or null count other than over the
   * rows it read: the approximate functions of the dialects are percentiles ({@code
   * profiler/orm/functions/median.py}), and a sampled or windowed read is recorded by the profile's
   * sample, the table's partition and the profiler configuration, which the rule already reads.
   */
  private static final Set<String> PROFILED_FROM_STATISTICS = Set.of("Trino", "StarRocks", "SAS");

  private static final double WHOLE_PERCENTAGE = 100d;

  private OntologyCountRules() {}

  /**
   * False for a table whose service type profiles through a dataframe or from catalog statistics:
   * none of the counts of its profiles is exact.
   */
  private static boolean countsOverTheRows(final Table table) {
    if (table.getServiceType() == null) {
      return true;
    }
    final String serviceType = table.getServiceType().value();
    return !PROFILED_FROM_DATAFRAMES.contains(serviceType)
        && !PROFILED_FROM_STATISTICS.contains(serviceType);
  }

  private static Set<ColumnDataType> union(
      final Set<ColumnDataType> first, final Set<ColumnDataType> second) {
    final Set<ColumnDataType> all = EnumSet.copyOf(first);
    all.addAll(second);
    return Set.copyOf(all);
  }

  /**
   * The table bindings of one class, as {@link
   * org.openmetadata.service.jdbi3.OntologyConceptBindingStore#identityFirstTables} reads them.
   *
   * @param rows the identity row first when the class has one, then other table rows, hidden and
   *     deleted tables included
   * @param truncated true when {@code rows} may lack a table that the statements of the mapping
   *     read: a class that is read as {@link #ROWS_PER_CLASS} rows and whose rows hold no
   *     confirmed join is read again in full, and after that it is truncated only when it binds
   *     more contributing tables than a statement accepts, so that none is run
   */
  record ClassRows(UUID id, List<BindingRow> rows, boolean truncated) {
    BindingRow identity() {
      return rows.stream().filter(OntologyCountRules::isIdentity).findFirst().orElse(null);
    }

    /**
     * The identity row, then the contributing rows: the rows that can hold a join. A table that
     * does not exist holds none.
     */
    List<BindingRow> holders(final Set<UUID> deleted) {
      return rows.stream()
          .filter(
              row ->
                  isIdentity(row)
                      || row.role() == OntologyBindingRole.CONTRIBUTING
                          && !deleted.contains(row.assetId()))
          .toList();
    }
  }

  /** A relation between two classes of a page, from the class that binds it to the one it reaches. */
  record Relation(UUID subject, UUID object, UUID propertyId) {}

  /**
   * What the catalog and the profiler store, for the tables the caller may view.
   *
   * @param tables the live tables the caller may view, by id
   * @param profileViewable the ids of the tables whose data profile the caller may view
   * @param tableProfiles the latest stored profile of a table, by table id
   * @param columnProfiles the latest stored profile of a column, by the column's fully qualified
   *     name
   * @param deleted the ids of the contributing tables that hold a join and do not exist
   */
  record Facts(
      Map<UUID, Table> tables,
      Set<UUID> profileViewable,
      Map<UUID, TableProfile> tableProfiles,
      Map<String, ColumnProfile> columnProfiles,
      Set<UUID> deleted) {
    Facts(
        final Map<UUID, Table> tables,
        final Set<UUID> profileViewable,
        final Map<UUID, TableProfile> tableProfiles,
        final Map<String, ColumnProfile> columnProfiles) {
      this(tables, profileViewable, tableProfiles, columnProfiles, Set.of());
    }

    Facts withDeleted(final Set<UUID> deleted) {
      return new Facts(tables, profileViewable, tableProfiles, columnProfiles, deleted);
    }
  }

  /** The records of a class, or null when the class binds no table. */
  static NativeOntologyCount records(final ClassRows binding, final Facts facts) {
    if (binding.rows().isEmpty()) {
      return null;
    }
    final Source source = source(binding, facts);
    if (source.refusal() != null) {
      return source.refusal();
    }
    return source.row().rowFilter() == null && !nullOrEmpty(source.row().subjectKey())
        ? recordCount(source)
        : notDerivable();
  }

  /**
   * The links of a relation, or null when the class that binds it binds no table or is not in
   * {@code classes}.
   */
  static NativeOntologyCount links(
      final Relation relation, final Map<UUID, ClassRows> classes, final Facts facts) {
    final Probe probe = probe(relation, classes, facts);
    if (probe.settled() != null || probe.lookup() == null) {
      return probe.settled();
    }
    final ClassRows subject = classes.get(relation.subject());
    return switch (probe.lookup()) {
      case Lookup.Missing ignored -> subject.truncated() ? notDerivable() : state(State.NO_JOIN);
      case Lookup.Unconfirmed ignored -> subject.truncated()
          ? notDerivable()
          : state(State.JOIN_NOT_CONFIRMED);
      case Lookup.Confirmed found -> linkCount(probe.source(), probe.target(), found.stored());
    };
  }

  /**
   * True when the class that binds {@code relation} is cut, so that the rows read hold no
   * confirmed join onto the target and the tables left unread could hold one. Its state depends on
   * those tables, so the class is read in full before its links are stated.
   */
  static boolean needsAFullRead(
      final Relation relation, final Map<UUID, ClassRows> classes, final Facts facts) {
    final Probe probe = probe(relation, classes, facts);
    return probe.lookup() != null
        && classes.get(relation.subject()).truncated()
        && !(probe.lookup() instanceof Lookup.Confirmed);
  }

  /**
   * Everything the links of a relation are decided by before the join is looked up.
   *
   * @param settled the count that those facts already give, or null when the join decides
   * @param lookup what the subject's rows store for the relation, or null when {@code settled}
   *     decides
   */
  private record Probe(
      NativeOntologyCount settled, Source source, BindingRow target, Lookup lookup) {
    static Probe settled(final NativeOntologyCount count) {
      return new Probe(count, null, null, null);
    }
  }

  private static Probe probe(
      final Relation relation, final Map<UUID, ClassRows> classes, final Facts facts) {
    final ClassRows subject = classes.get(relation.subject());
    if (subject == null || subject.rows().isEmpty()) {
      return Probe.settled(null);
    }
    final Source source = source(subject, facts);
    if (source.refusal() != null) {
      return Probe.settled(source.refusal());
    }
    final ClassRows object = classes.get(relation.object());
    final BindingRow target = object == null ? null : object.identity();
    if (object == null || relation.propertyId() == null) {
      return Probe.settled(notDerivable());
    }
    if (target == null) {
      return Probe.settled(state(State.NO_JOIN));
    }
    if (!facts.tables().containsKey(target.assetId())) {
      return Probe.settled(state(State.IDENTITY_TABLE_HIDDEN));
    }
    return new Probe(
        null,
        source,
        target,
        OntologyRelationPath.lookup(
            relation.propertyId(), subject.holders(facts.deleted()), target.assetId()));
  }

  /** The column paths whose profiles a class's counts can read: its key and the children of joins. */
  static List<List<String>> profiledPaths(final BindingRow identity) {
    final List<List<String>> paths = new ArrayList<>(listOrEmpty(identity.subjectKey()));
    for (final OntologyColumnBinding column : listOrEmpty(identity.columns())) {
      if (column.getJoin() != null) {
        column.getJoin().getOn().stream().map(OntologyJoinColumnPair::getChild).forEach(paths::add);
      }
    }
    return paths;
  }

  private static NativeOntologyCount recordCount(final Source source) {
    final List<List<String>> key = source.row().subjectKey();
    if (key.size() == 1) {
      final Metrics metrics = source.metrics(key.getFirst());
      return metrics == null || source.distinctIsTransformed(key.getFirst())
          ? notDerivable()
          : exact(metrics.distinct(), source);
    }
    final List<Metrics> metrics = new ArrayList<>();
    for (final List<String> path : key) {
      metrics.add(source.metrics(path));
    }
    return source.isUnique(key) && metrics.stream().allMatch(Metrics::isComplete)
        ? valueOfAtMostOneNullable(metrics, source)
        : notDerivable();
  }

  /** The values of the one column that holds nulls, or of any column when none does. */
  private static NativeOntologyCount valueOfAtMostOneNullable(
      final List<Metrics> metrics, final Source source) {
    final List<Metrics> nullable = metrics.stream().filter(Metrics::hasNulls).toList();
    if (nullable.size() > 1) {
      return notDerivable();
    }
    return exact((nullable.isEmpty() ? metrics.getFirst() : nullable.getFirst()).values(), source);
  }

  private static NativeOntologyCount linkCount(
      final Source source, final BindingRow target, final OntologyRelationPath.StoredJoin stored) {
    final List<List<String>> key = source.row().subjectKey();
    final List<OntologyJoinColumnPair> on = listOrEmpty(stored.join().getOn());
    final boolean joined =
        !stored.isLink()
            && !on.isEmpty()
            && on.stream()
                .map(OntologyJoinColumnPair::getParent)
                .toList()
                .equals(target.subjectKey());
    if (!joined
        || source.row().rowFilter() != null
        || target.rowFilter() != null
        || nullOrEmpty(key)
        || !source.isUnique(key)
        || !key.stream().allMatch(source::hasNoNulls)) {
      return notDerivable();
    }
    final List<Metrics> children = new ArrayList<>();
    for (final OntologyJoinColumnPair pair : on) {
      children.add(source.metrics(pair.getChild()));
    }
    return children.stream().allMatch(Metrics::isComplete)
        ? valueOfAtMostOneNullable(children, source)
        : notDerivable();
  }

  /** The identity table of a class with its profile, or the count that says why there is none. */
  private static Source source(final ClassRows binding, final Facts facts) {
    final BindingRow row = binding.identity();
    if (row == null) {
      return Source.refused(state(State.NO_IDENTITY_TABLE));
    }
    final Table table = facts.tables().get(row.assetId());
    if (table == null) {
      return Source.refused(state(State.IDENTITY_TABLE_HIDDEN));
    }
    final TableProfile profile =
        facts.profileViewable().contains(table.getId())
            ? facts.tableProfiles().get(table.getId())
            : null;
    return profile == null
        ? Source.refused(state(State.NO_PROFILE))
        : new Source(row, table, profile, facts.columnProfiles(), null);
  }

  private static boolean isIdentity(final BindingRow row) {
    return row.role() == OntologyBindingRole.IDENTITY;
  }

  private static NativeOntologyCount state(final State state) {
    return new NativeOntologyCount().withState(state);
  }

  private static NativeOntologyCount notDerivable() {
    return state(State.NOT_DERIVABLE);
  }

  private static NativeOntologyCount exact(final Long value, final Source source) {
    return value == null
        ? notDerivable()
        : state(State.EXACT).withValue(value).withProfiledAt(source.profile().getTimestamp());
  }

  /** A non-negative whole number, or null for anything else. */
  private static Long whole(final Number number) {
    if (number == null) {
      return null;
    }
    final double value = number.doubleValue();
    return value >= 0 && value == Math.rint(value) && value < Long.MAX_VALUE ? (long) value : null;
  }

  /**
   * The metrics of one column, which covered the whole table.
   *
   * @param values the non-null values
   */
  private record Metrics(Long values, Long nulls, Long distinct) {
    /** True for metrics that exist and state both the values and the nulls. */
    static boolean isComplete(final Metrics metrics) {
      return metrics != null && metrics.values != null && metrics.nulls != null;
    }

    boolean hasNulls() {
      return nulls > 0;
    }
  }

  /**
   * The identity table of a class and what is stored about it.
   *
   * @param refusal the count that says why the table gives none, or null when it can give one
   */
  private record Source(
      BindingRow row,
      Table table,
      TableProfile profile,
      Map<String, ColumnProfile> columnProfiles,
      NativeOntologyCount refusal) {
    static Source refused(final NativeOntologyCount refusal) {
      return new Source(null, null, null, null, refusal);
    }

    /**
     * The metrics of the column at {@code path}, or null when they did not cover the table or the
     * table's service type gives no exact count.
     */
    Metrics metrics(final List<String> path) {
      if (!countsOverTheRows(table)) {
        return null;
      }
      final Column column = OntologyBindingRules.resolveColumn(table, path);
      final ColumnProfile stored =
          column == null || column.getFullyQualifiedName() == null
              ? null
              : columnProfiles.get(column.getFullyQualifiedName());
      return stored != null && coversWholeTable(stored)
          ? new Metrics(
              whole(stored.getValuesCount()),
              whole(stored.getNullCount()),
              whole(stored.getDistinctCount()))
          : null;
    }

    private boolean coversWholeTable(final ColumnProfile column) {
      final var config = table.getTableProfilerConfig();
      final boolean partitionedRead =
          !listOrEmpty(
                  table.getTablePartition() == null ? null : table.getTablePartition().getColumns())
              .isEmpty();
      final boolean queried = config != null && !nullOrEmpty(config.getProfileQuery());
      final boolean windowed =
          config != null
              && config.getPartitioning() != null
              && Boolean.TRUE.equals(config.getPartitioning().getEnablePartitioning());
      return sameProfileRun(column)
          && !partitionedRead
          && !queried
          && !windowed
          && readTheWholeTable(column);
    }

    /**
     * Table profiles are timestamped when profiling starts while column profiles are timestamped
     * as each column finishes, so same-run column timestamps sit at or shortly after the table
     * profile timestamp.
     */
    private boolean sameProfileRun(final ColumnProfile column) {
      final Long tableTs = profile.getTimestamp();
      final Long columnTs = column.getTimestamp();
      if (tableTs == null || columnTs == null) {
        return false;
      }
      final long delta = columnTs - tableTs;
      return delta >= 0 && delta <= MAX_PROFILE_RUN_GAP_MS;
    }

    /** No sample, a full percentage, or a row cap that the column's rows stay below. */
    private boolean readTheWholeTable(final ColumnProfile column) {
      final Number sample = profile.getProfileSample();
      if (sample == null) {
        return true;
      }
      if (profile.getProfileSampleType() == TableProfile.ProfileSampleType.ROWS) {
        final Long values = whole(column.getValuesCount());
        final Long nulls = whole(column.getNullCount());
        return values != null && nulls != null && values + nulls < sample.doubleValue();
      }
      return sample.doubleValue() >= WHOLE_PERCENTAGE;
    }

    /**
     * One row per key value. For a key of one column whose metrics covered the table, they decide
     * and the catalog is not asked. Otherwise a primary or unique key that the catalog declares on
     * some of the key's columns decides, on an engine that checks it.
     */
    boolean isUnique(final List<List<String>> key) {
      if (key.size() == 1) {
        final Metrics metrics = metrics(key.getFirst());
        if (metrics != null) {
          return metrics.values() != null && Objects.equals(metrics.distinct(), metrics.values());
        }
      }
      return enforcesKeys() && (declaresTableKey(key) || declaresColumnKey(key));
    }

    /**
     * No nulls in a key column. When the metrics covered the table they decide. Otherwise the
     * column is declared not null, or is part of a primary key on an engine that checks it.
     */
    boolean hasNoNulls(final List<String> path) {
      final Metrics metrics = metrics(path);
      if (metrics != null) {
        return metrics.nulls() != null && metrics.nulls() == 0;
      }
      final Column column = OntologyBindingRules.resolveColumn(table, path);
      return column != null
          && (column.getConstraint() == ColumnConstraint.NOT_NULL
              || enforcesKeys() && inPrimaryKey(column));
    }

    /** The profiler counted this column's distinct values after a transform on this engine. */
    boolean distinctIsTransformed(final List<String> path) {
      final Column column = OntologyBindingRules.resolveColumn(table, path);
      return column != null
          && column.getDataType() != null
          && table.getServiceType() != null
          && TRANSFORMED_BEFORE_DISTINCT_COUNT
              .getOrDefault(table.getServiceType().value(), Set.of())
              .contains(column.getDataType());
    }

    /**
     * A declared key decides only on an engine that checks it and whose table gives an exact count.
     * No answer reads a declared key of a table that gives none, because {@link #metrics} is null
     * there and every count needs metrics, so this refusal holds the line if a type reaches both
     * lists.
     */
    private boolean enforcesKeys() {
      return table.getServiceType() != null
          && countsOverTheRows(table)
          && ENGINES_THAT_ENFORCE_KEYS.contains(table.getServiceType().value());
    }

    /** A declared primary or unique key whose columns are all in the subject key. */
    private boolean declaresTableKey(final List<List<String>> key) {
      final Set<String> names = topLevelNames(key);
      return listOrEmpty(table.getTableConstraints()).stream()
          .filter(constraint -> isKey(constraint.getConstraintType()))
          .map(TableConstraint::getColumns)
          .anyMatch(columns -> !nullOrEmpty(columns) && names.containsAll(columns));
    }

    private boolean declaresColumnKey(final List<List<String>> key) {
      return key.stream()
          .map(path -> OntologyBindingRules.resolveColumn(table, path))
          .filter(Objects::nonNull)
          .map(Column::getConstraint)
          .anyMatch(
              constraint ->
                  constraint == ColumnConstraint.PRIMARY_KEY
                      || constraint == ColumnConstraint.UNIQUE);
    }

    private boolean inPrimaryKey(final Column column) {
      return column.getConstraint() == ColumnConstraint.PRIMARY_KEY
          || listOrEmpty(table.getTableConstraints()).stream()
              .filter(
                  constraint ->
                      constraint.getConstraintType() == TableConstraint.ConstraintType.PRIMARY_KEY)
              .anyMatch(
                  constraint -> listOrEmpty(constraint.getColumns()).contains(column.getName()));
    }

    private static boolean isKey(final TableConstraint.ConstraintType type) {
      return type == TableConstraint.ConstraintType.PRIMARY_KEY
          || type == TableConstraint.ConstraintType.UNIQUE;
    }

    /** The names of the key's columns that sit at the top of the table, which constraints name. */
    private static Set<String> topLevelNames(final List<List<String>> key) {
      return key.stream()
          .filter(path -> path.size() == 1)
          .map(List::getFirst)
          .collect(Collectors.toSet());
    }
  }
}
