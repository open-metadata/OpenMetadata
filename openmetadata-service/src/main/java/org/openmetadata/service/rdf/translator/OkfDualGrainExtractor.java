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

package org.openmetadata.service.rdf.translator;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.rdf.translator.OkfSignalSupport.OM_NS;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.apache.jena.rdf.model.Resource;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnConstraint;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.TableConstraint;

/**
 * Detects dual-grain entity tables (unique row key paired with a repeated natural entity label in
 * the tightened 1.01–2.0x band, ADR:2027-01-01-rdf-okf-signals-live-in-a-dedicated-named-graph).
 */
final class OkfDualGrainExtractor {
  private static final long MIN_DUAL_GRAIN_ROWS = 15L;
  private static final long LARGE_TABLE_ROWS = 100L;
  private static final double MIN_DUAL_GRAIN_RATIO = 1.01d;
  private static final double MAX_DUAL_GRAIN_RATIO = 2.0d;
  private static final double LARGE_TABLE_MIN_RATIO = 1.3d;
  private static final double LARGE_TABLE_MAX_DISTINCT_SHARE = 0.75d;
  private static final double MIN_LABEL_NON_NULL_SHARE = 0.85d;

  private static final Set<String> LOCALIZED_COLUMNS = Set.of("language", "lang", "locale");
  private static final Set<String> DUAL_GRAIN_LABEL_COLUMNS =
      Set.of(
          "name",
          "title",
          "event_name",
          "school",
          "displayname",
          "display_name",
          "full_name",
          "fullname",
          "card_name",
          "product_name",
          "item_name");
  private static final Set<String> EVENT_LEDGER_EXCLUDED_TABLES =
      Set.of(
          "match",
          "matches",
          "trans",
          "transaction",
          "transactions",
          "order",
          "orders",
          "payment",
          "payments",
          "vote",
          "votes",
          "comment",
          "comments",
          "post",
          "posts",
          "loan",
          "loans",
          "race",
          "races",
          "result",
          "results",
          "lap",
          "laps",
          "laptimes",
          "pitstop",
          "pitstops",
          "events",
          "expense",
          "expenses",
          "income",
          "attendance",
          "log",
          "logs",
          "audit",
          "execution",
          "executions",
          "session",
          "sessions",
          "interaction",
          "interactions",
          "shipment",
          "shipments",
          "reading",
          "readings",
          "alert",
          "alerts",
          "posthistory",
          "postlinks",
          "badges",
          "qualifying",
          "standings",
          "driverstandings",
          "constructorstandings",
          "constructorresults",
          "yearmonth",
          "transactions_1k",
          "laboratory",
          "examination");

  void emitDualGrainEntity(final Table table, final long rowCount, final Resource tableResource) {
    final String message = detectDualGrainEntity(table, rowCount);
    if (message != null) {
      tableResource.addProperty(
          tableResource.getModel().createProperty(OM_NS, "dualGrainEntity"), message);
    }
  }

  private String detectDualGrainEntity(final Table table, final long rowCount) {
    String message = null;
    if (isDualGrainCandidateTable(table, rowCount)) {
      final Column rowGrain = resolveUniqueRowKey(table, rowCount);
      if (rowGrain != null) {
        message = findDualGrainMessage(table, rowCount, rowGrain);
      }
    }
    return message;
  }

  private boolean isDualGrainCandidateTable(final Table table, final long rowCount) {
    final String lowerTable =
        table.getName() == null ? "" : table.getName().toLowerCase(Locale.ROOT);
    final boolean hasLocalizedCol =
        listOrEmpty(table.getColumns()).stream()
            .map(Column::getName)
            .filter(name -> !nullOrEmpty(name))
            .map(name -> name.toLowerCase(Locale.ROOT))
            .anyMatch(LOCALIZED_COLUMNS::contains);
    return rowCount >= MIN_DUAL_GRAIN_ROWS
        && !EVENT_LEDGER_EXCLUDED_TABLES.contains(lowerTable)
        && !hasLocalizedCol;
  }

  private Column resolveUniqueRowKey(final Table table, final long rowCount) {
    final List<Column> columns = listOrEmpty(table.getColumns());
    final String primaryName = singlePrimaryKeyName(table, columns);
    Column candidate =
        primaryName != null
            ? findColumnIgnoreCase(columns, primaryName)
            : findFallbackIdColumn(columns);
    if (candidate != null && !isVerifiedRowUnique(candidate, rowCount)) {
      candidate = null;
    }
    final Column uuidSibling = findUniqueUuidSibling(columns, candidate, rowCount);
    return uuidSibling != null ? uuidSibling : candidate;
  }

  private String singlePrimaryKeyName(final Table table, final List<Column> columns) {
    List<String> pkNames =
        columns.stream()
            .filter(col -> col.getConstraint() == ColumnConstraint.PRIMARY_KEY)
            .map(Column::getName)
            .filter(name -> !nullOrEmpty(name))
            .toList();
    if (pkNames.isEmpty()) {
      for (final TableConstraint constraint : listOrEmpty(table.getTableConstraints())) {
        if (constraint.getConstraintType() == TableConstraint.ConstraintType.PRIMARY_KEY) {
          pkNames = listOrEmpty(constraint.getColumns());
          break;
        }
      }
    }
    return pkNames.size() == 1 ? pkNames.getFirst() : null;
  }

  private static Column findFallbackIdColumn(final List<Column> columns) {
    return columns.stream()
        .filter(
            col ->
                !nullOrEmpty(col.getName())
                    && ("uuid".equalsIgnoreCase(col.getName())
                        || "id".equalsIgnoreCase(col.getName())))
        .findFirst()
        .orElse(null);
  }

  private static Column findUniqueUuidSibling(
      final List<Column> columns, final Column rowKey, final long rowCount) {
    return rowKey == null
        ? null
        : columns.stream()
            .filter(
                col ->
                    !nullOrEmpty(col.getName())
                        && !col.getName().equalsIgnoreCase(rowKey.getName())
                        && ("uuid".equalsIgnoreCase(col.getName())
                            || "guid".equalsIgnoreCase(col.getName()))
                        && isVerifiedRowUnique(col, rowCount))
            .findFirst()
            .orElse(null);
  }

  private static boolean isVerifiedRowUnique(final Column column, final long rowCount) {
    final ColumnProfile profile = column.getProfile();
    final Long distinct =
        profile == null ? null : OkfSignalSupport.wholeNonNegativeLong(profile.getDistinctCount());
    return distinct != null && distinct == rowCount;
  }

  private String findDualGrainMessage(
      final Table table, final long rowCount, final Column rowGrain) {
    String message = null;
    for (final Column column : listOrEmpty(table.getColumns())) {
      if (isDualGrainLabelCandidate(column, rowGrain)) {
        message = evaluateDualGrainLabel(column, rowCount, rowGrain.getName());
        if (message != null) {
          break;
        }
      }
    }
    return message;
  }

  private static boolean isDualGrainLabelCandidate(final Column column, final Column rowGrain) {
    final String name = column.getName();
    return !nullOrEmpty(name)
        && OkfSignalSupport.isStringType(column.getDataType())
        && DUAL_GRAIN_LABEL_COLUMNS.contains(name.toLowerCase(Locale.ROOT))
        && !name.equalsIgnoreCase(rowGrain.getName());
  }

  private static String evaluateDualGrainLabel(
      final Column labelColumn, final long rowCount, final String rowGrainName) {
    final ColumnProfile profile = labelColumn.getProfile();
    final Long distinct =
        profile == null ? null : OkfSignalSupport.wholeNonNegativeLong(profile.getDistinctCount());
    final Long nonNull = profile == null ? null : nonNullCount(profile, rowCount);
    final String message;
    if (qualifiesDualGrain(rowCount, distinct, nonNull)) {
      message =
          String.format(
              Locale.ROOT,
              "row_grain=%s (%d rows) vs natural_entity=%s (%d distinct); "
                  + "when filtering on row-specific/edition-specific attributes "
                  + "(e.g. external SKU/vendor/edition IDs or release-specific columns), "
                  + "preserve row/edition grain (COUNT(*) / COUNT(DISTINCT %s)); "
                  + "only use COUNT(DISTINCT %s) when the question asks for distinct conceptual "
                  + "entities/titles/names without edition-specific filters",
              rowGrainName,
              rowCount,
              labelColumn.getName(),
              distinct,
              rowGrainName,
              labelColumn.getName());
    } else {
      message = null;
    }
    return message;
  }

  private static boolean qualifiesDualGrain(
      final long rowCount, final Long distinct, final Long nonNull) {
    boolean qualifies = false;
    if (distinct != null
        && nonNull != null
        && nonNull >= rowCount * MIN_LABEL_NON_NULL_SHARE
        && distinct >= 5L
        && distinct < nonNull) {
      final double ratio = (double) rowCount / distinct;
      if (ratio > MIN_DUAL_GRAIN_RATIO && ratio < MAX_DUAL_GRAIN_RATIO) {
        qualifies =
            rowCount >= LARGE_TABLE_ROWS
                ? distinct <= LARGE_TABLE_MAX_DISTINCT_SHARE * rowCount
                    && ratio >= LARGE_TABLE_MIN_RATIO
                : (nonNull - distinct) >= 2L;
      }
    }
    return qualifies;
  }

  private static Long nonNullCount(final ColumnProfile profile, final long rowCount) {
    final Long valuesCount = OkfSignalSupport.wholeNonNegativeLong(profile.getValuesCount());
    final Long nullCount = OkfSignalSupport.wholeNonNegativeLong(profile.getNullCount());
    final Long result;
    if (valuesCount != null) {
      result = valuesCount;
    } else if (nullCount != null && nullCount <= rowCount) {
      result = rowCount - nullCount;
    } else {
      result = rowCount;
    }
    return result;
  }

  private static Column findColumnIgnoreCase(final List<Column> columns, final String name) {
    return columns.stream()
        .filter(col -> name.equalsIgnoreCase(col.getName()))
        .findFirst()
        .orElse(null);
  }
}
