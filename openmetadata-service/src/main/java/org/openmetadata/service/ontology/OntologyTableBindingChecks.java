package org.openmetadata.service.ontology;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyAssetBinding;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyColumnJoin;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;
import org.openmetadata.service.ontology.sql.TypedRowFilter;
import org.openmetadata.service.ontology.sql.TypedValues;

/**
 * What a table binding must satisfy before it is saved. Every check runs under the ontology lock,
 * after the rows of deleted assets are gone, so it reads the state the write commits against.
 */
final class OntologyTableBindingChecks {
  static final String OUTSIDE_MAPPING_SOURCE =
      "Once an ontology names a mapping source, every table binding must sit in that database";
  static final String SECOND_IDENTITY_TABLE =
      "A class has at most one identity table. Change the role of the current one or remove its binding first";
  static final String MISSING_KEY_COLUMN = "Every subject key column must exist in the bound table";
  static final String MISSING_FILTER_COLUMN = "A row filter column must exist in the bound table";
  static final String JOIN_OUTSIDE_DATABASE =
      "A join target must be a table in the same database as the bound table";
  static final String MISSING_JOIN_COLUMN =
      "Join columns must exist: each child in the bound table and each parent in the target table";

  private final OntologyBindingAccess targets;

  /** One table binding write: the stored row it replaces, if any, and the table it binds. */
  record Write(
      Access access,
      OntologyConcept concept,
      OntologyConceptBindingStore locked,
      BindingRow existing,
      OntologyAssetBinding asset,
      Table table) {}

  OntologyTableBindingChecks(final OntologyBindingAccess targets) {
    this.targets = targets;
  }

  void check(final Write write) {
    requireInsideMappingSource(write);
    requireKeyColumns(write);
    requireSingleIdentity(write);
    requireRowFilter(write);
  }

  /** A join added or changed by this write. One already stored is left as it is. */
  void checkJoin(final Write write, final OntologyColumnJoin join) {
    final var target =
        (Table)
            targets.authorized(
                write.access(),
                Entity.TABLE,
                join.getTargetAssetId(),
                MetadataOperation.VIEW_BASIC);
    if (!databaseOf(target).equals(databaseOf(write.table()))) {
      throw new BadRequestException(JOIN_OUTSIDE_DATABASE);
    }
    final boolean resolved =
        join.getOn().stream()
            .allMatch(
                pair ->
                    OntologyBindingRules.resolveColumn(write.table(), pair.getChild()) != null
                        && OntologyBindingRules.resolveColumn(target, pair.getParent()) != null);
    if (!resolved) {
      throw new BadRequestException(MISSING_JOIN_COLUMN);
    }
  }

  private static void requireInsideMappingSource(final Write write) {
    final UUID source = write.locked().mappingSource(write.concept().getOntology().getId());
    if (source != null && !source.equals(databaseOf(write.table()))) {
      throw new BadRequestException(OUTSIDE_MAPPING_SOURCE);
    }
  }

  private static void requireKeyColumns(final Write write) {
    final List<List<String>> key = listOrEmpty(write.asset().getSubjectKey());
    final boolean changed =
        write.existing() == null || !key.equals(listOrEmpty(write.existing().subjectKey()));
    if (changed
        && key.stream()
            .anyMatch(path -> OntologyBindingRules.resolveColumn(write.table(), path) == null)) {
      throw new BadRequestException(MISSING_KEY_COLUMN);
    }
  }

  private static void requireSingleIdentity(final Write write) {
    if (write.asset().getRole() != OntologyBindingRole.IDENTITY) {
      return;
    }
    final boolean taken =
        write.locked().identityRows(List.of(write.concept().getId())).stream()
            .anyMatch(row -> !row.assetId().equals(write.asset().getAssetId()));
    if (taken) {
      throw new BadRequestException(SECOND_IDENTITY_TABLE);
    }
  }

  /**
   * A row filter is a question about the rows of a table, so setting or changing one takes the
   * right that reads those rows. Its column must exist and each value must parse as the data type
   * of that column. Removing a filter, or sending the stored one back, asks nothing.
   */
  private void requireRowFilter(final Write write) {
    final var filter = write.asset().getRowFilter();
    final boolean unchanged =
        write.existing() != null && Objects.equals(filter, write.existing().rowFilter());
    if (filter == null || unchanged) {
      return;
    }
    typedRowFilter(write.table(), filter);
    targets.require(
        write.access(), Entity.TABLE, write.table(), MetadataOperation.VIEW_SAMPLE_DATA);
  }

  /**
   * The filter with each value parsed as the data type of its column, or a 400 that names what
   * fails. A write runs it, and so does every statement built over the binding, because the column
   * can change after the binding is saved.
   */
  static TypedRowFilter typedRowFilter(final Table table, final OntologyRowFilter filter) {
    final Column column = OntologyBindingRules.resolveColumn(table, filter.getColumn());
    if (column == null) {
      throw new BadRequestException(MISSING_FILTER_COLUMN);
    }
    return TypedValues.rowFilter(column, filter);
  }

  /**
   * The stored row filter of a binding, parsed again for a statement that reads the table, or null
   * when the binding has none. The filter column may have changed its data type or left the table
   * since the binding was saved, and a filter that no longer applies is a 400 that names the table.
   */
  static TypedRowFilter storedRowFilter(final Table table, final OntologyRowFilter filter) {
    if (filter == null) {
      return null;
    }
    try {
      return typedRowFilter(table, filter);
    } catch (final BadRequestException refused) {
      throw new BadRequestException(
          String.format(
              "The row filter of %s no longer applies. %s",
              table.getFullyQualifiedName(), refused.getMessage()));
    }
  }

  private static UUID databaseOf(final Table table) {
    return table.getDatabase().getId();
  }
}
