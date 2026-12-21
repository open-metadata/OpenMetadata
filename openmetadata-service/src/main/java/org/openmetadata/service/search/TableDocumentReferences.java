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

package org.openmetadata.service.search;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.search.lineage.UpstreamLineageEntries;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * The fields of a table's search document that name other tables by the fully qualified name of a
 * column: the foreign keys of its constraints and of its AI context, the columns those keys
 * target, and the columns it is frequently joined with. A name stays only when the table it
 * belongs to is kept; a name that does not resolve to a table is not kept.
 */
final class TableDocumentReferences {
  private static final String TABLE_CONSTRAINTS = "tableConstraints";
  private static final String REFERRED_COLUMNS = "referredColumns";
  private static final String AI_CONTEXT = "aiContext";
  private static final String TABLE = "table";
  private static final String FOREIGN_KEYS = "foreignKeys";
  private static final String FREQUENT_JOINS = "frequentJoins";
  private static final String JOINED_WITH = "joinedWith";
  private static final String UPSTREAM_LINEAGE = "upstreamLineage";
  private static final String FOREIGN_KEY_TARGETS = "aiContextForeignKeyTargets";

  private TableDocumentReferences() {}

  /** The tables the document's column names belong to. */
  static Set<String> targetTables(Map<?, ?> document) {
    Set<String> tables = new HashSet<>();
    columnNames(document).forEach(column -> addIfPresent(tables, tableOf(column)));
    return tables;
  }

  /** The assets the document's lineage entries name, to be decided in the same batch. */
  static void addLineageReferences(Map<?, ?> document, Map<UUID, EntityReference> into) {
    UpstreamLineageEntries.addReferencesOf(document, into);
  }

  /**
   * A copy of {@code document} naming only tables {@code keepsTable} accepts and only assets in
   * {@code keptIds}.
   */
  static Map<String, Object> restrict(
      Map<?, ?> document, Predicate<String> keepsTable, Set<UUID> keptIds) {
    Predicate<String> keepsColumn = column -> keepsColumn(column, keepsTable);
    Map<String, Object> cleaned = copyOf(document);
    restrictList(cleaned, TABLE_CONSTRAINTS, entry -> withKeptReferredColumns(entry, keepsColumn));
    restrictList(cleaned, FOREIGN_KEY_TARGETS, name -> keptName(name, keepsColumn));
    if (cleaned.get(AI_CONTEXT) instanceof Map<?, ?> aiContext) {
      cleaned.put(AI_CONTEXT, restrictAiContext(aiContext, keepsColumn));
    }
    if (cleaned.containsKey(UPSTREAM_LINEAGE)) {
      UpstreamLineageEntries.retainViewable(cleaned, keptIds);
    }
    return cleaned;
  }

  private static Map<String, Object> copyOf(Map<?, ?> source) {
    Map<String, Object> copy = new LinkedHashMap<>();
    source.forEach((key, value) -> copy.put(String.valueOf(key), value));
    return copy;
  }

  private static Map<String, Object> restrictAiContext(
      Map<?, ?> aiContext, Predicate<String> keepsColumn) {
    Map<String, Object> cleaned = copyOf(aiContext);
    if (cleaned.get(TABLE) instanceof Map<?, ?> table) {
      Map<String, Object> cleanedTable = copyOf(table);
      restrictList(
          cleanedTable, FOREIGN_KEYS, entry -> withKeptReferredColumns(entry, keepsColumn));
      restrictList(cleanedTable, FREQUENT_JOINS, entry -> joinedWithKept(entry, keepsColumn));
      cleaned.put(TABLE, cleanedTable);
    }
    return cleaned;
  }

  private static void restrictList(
      Map<String, Object> holder, String field, UnaryOperator<Object> keep) {
    if (holder.get(field) instanceof List<?> entries) {
      holder.put(field, entries.stream().map(keep).filter(Objects::nonNull).toList());
    } else {
      holder.remove(field);
    }
  }

  private static Object withKeptReferredColumns(Object entry, Predicate<String> keepsColumn) {
    Object result = null;
    if (entry instanceof Map<?, ?> constraint) {
      if (!constraint.containsKey(REFERRED_COLUMNS)) {
        result = constraint;
      } else if (constraint.get(REFERRED_COLUMNS) instanceof List<?> referred) {
        List<?> kept = referred.stream().filter(c -> isKeptName(c, keepsColumn)).toList();
        result = kept.isEmpty() && !referred.isEmpty() ? null : withReferred(constraint, kept);
      }
    }
    return result;
  }

  private static Map<String, Object> withReferred(Map<?, ?> constraint, List<?> kept) {
    Map<String, Object> copy = copyOf(constraint);
    copy.put(REFERRED_COLUMNS, kept);
    return copy;
  }

  private static Object joinedWithKept(Object entry, Predicate<String> keepsColumn) {
    return entry instanceof Map<?, ?> join && isKeptName(join.get(JOINED_WITH), keepsColumn)
        ? entry
        : null;
  }

  private static Object keptName(Object name, Predicate<String> keepsColumn) {
    return isKeptName(name, keepsColumn) ? name : null;
  }

  private static boolean isKeptName(Object name, Predicate<String> keepsColumn) {
    return name instanceof String column && keepsColumn.test(column);
  }

  private static boolean keepsColumn(String column, Predicate<String> keepsTable) {
    String table = tableOf(column);
    return table != null && keepsTable.test(table);
  }

  private static List<String> columnNames(Map<?, ?> document) {
    List<String> names = new ArrayList<>();
    addNames(names, document.get(FOREIGN_KEY_TARGETS));
    entriesOf(document.get(TABLE_CONSTRAINTS))
        .forEach(entry -> addNames(names, entry.get(REFERRED_COLUMNS)));
    if (document.get(AI_CONTEXT) instanceof Map<?, ?> aiContext
        && aiContext.get(TABLE) instanceof Map<?, ?> table) {
      entriesOf(table.get(FOREIGN_KEYS))
          .forEach(entry -> addNames(names, entry.get(REFERRED_COLUMNS)));
      entriesOf(table.get(FREQUENT_JOINS))
          .forEach(entry -> addNames(names, entry.get(JOINED_WITH)));
    }
    return names;
  }

  private static List<Map<?, ?>> entriesOf(Object value) {
    List<Map<?, ?>> entries = new ArrayList<>();
    if (value instanceof List<?> list) {
      list.forEach(
          entry -> {
            if (entry instanceof Map<?, ?> map) {
              entries.add(map);
            }
          });
    }
    return entries;
  }

  private static void addNames(List<String> names, Object value) {
    if (value instanceof String name) {
      names.add(name);
    } else if (value instanceof List<?> list) {
      list.forEach(item -> addNames(names, item));
    }
  }

  private static void addIfPresent(Set<String> tables, String table) {
    if (table != null) {
      tables.add(table);
    }
  }

  private static String tableOf(String columnFqn) {
    String table = null;
    try {
      table = FullyQualifiedName.getTableFQN(columnFqn);
    } catch (IllegalArgumentException e) {
      table = null;
    }
    return table;
  }
}
