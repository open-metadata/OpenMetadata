package org.openmetadata.service.ontology;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.net.URI;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.openmetadata.schema.api.data.OntologyMappingHealthEntry;
import org.openmetadata.schema.api.data.OntologyMappingHealthEntryType;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.security.mask.PIIMasker;

/**
 * What the table bindings of an ontology still need before their rows can be read as records. The
 * rules read the catalog metadata handed to them and nothing else, so they never reach a bound
 * table, and every table, class and property they are handed is one the caller may view.
 */
public final class OntologyMappingHealthRules {
  /** Types that compare and join with each other. A type in no group pairs only with itself. */
  private static final List<Set<ColumnDataType>> FAMILIES =
      List.of(
          EnumSet.of(
              ColumnDataType.NUMBER,
              ColumnDataType.TINYINT,
              ColumnDataType.SMALLINT,
              ColumnDataType.INT,
              ColumnDataType.BIGINT,
              ColumnDataType.BYTEINT,
              ColumnDataType.LONG,
              ColumnDataType.LARGEINT,
              ColumnDataType.UINT,
              ColumnDataType.FLOAT,
              ColumnDataType.DOUBLE,
              ColumnDataType.DECIMAL,
              ColumnDataType.NUMERIC,
              ColumnDataType.MONEY),
          EnumSet.of(
              ColumnDataType.STRING,
              ColumnDataType.CHAR,
              ColumnDataType.VARCHAR,
              ColumnDataType.TEXT,
              ColumnDataType.MEDIUMTEXT,
              ColumnDataType.NTEXT,
              ColumnDataType.CLOB),
          EnumSet.of(ColumnDataType.TIMESTAMP, ColumnDataType.TIMESTAMPZ, ColumnDataType.DATETIME),
          EnumSet.of(
              ColumnDataType.BINARY,
              ColumnDataType.VARBINARY,
              ColumnDataType.BYTES,
              ColumnDataType.BYTEA,
              ColumnDataType.BLOB,
              ColumnDataType.MEDIUMBLOB,
              ColumnDataType.LONGBLOB));

  private OntologyMappingHealthRules() {}

  /** One table binding of a class, with the class and the table as the caller may read them. */
  public record BoundTable(BindingRow row, EntityReference concept, Table table) {}

  /** The identity binding of a class. {@code table} is null when the caller may not view it. */
  public record Identity(BindingRow row, Table table) {}

  /**
   * An OBJECT property whose domain class ({@code conceptId}) and range class both have an identity
   * table (ADR:2026-12-26-mapping-health-flags-unmapped-relations-between-mapped-classes). {@code
   * targetIdentity.table()} is null when the caller may not view the target table. {@code
   * hasBindingOrJoin} is true when a table binding of the domain class already joins to the target
   * identity table on {@code property} or already binds {@code property} without a join (which
   * {@link OntologyMappingHealthEntryType#RELATION_COLUMN_WITHOUT_JOIN} reports on that column).
   */
  public record MappedRelation(
      UUID conceptId,
      OntologyProperty property,
      Identity targetIdentity,
      boolean hasBindingOrJoin) {}

  /** The catalog state a page of bound tables is checked against. */
  public record Context(
      EntityReference mappingSource,
      Map<UUID, Identity> identities,
      Map<UUID, OntologyProperty> properties,
      Map<UUID, Table> joinTargets,
      List<MappedRelation> relations) {
    public Context(
        final EntityReference mappingSource,
        final Map<UUID, Identity> identities,
        final Map<UUID, OntologyProperty> properties,
        final Map<UUID, Table> joinTargets) {
      this(mappingSource, identities, properties, joinTargets, List.of());
    }
  }

  /**
   * What the pages before this one settled: the classes already checked for an identity table,
   * and one table for each database the bound tables were found in.
   */
  public record Progress(Set<UUID> settledConcepts, List<Table> databaseWitnesses) {
    public static Progress start() {
      return new Progress(Set.of(), List.of());
    }
  }

  public record Page(List<OntologyMappingHealthEntry> entries, Progress progress) {}

  /** The findings for {@code tables}, in the order given, and the progress the next page takes. */
  public static Page check(
      final List<BoundTable> tables, final Context context, final Progress earlier) {
    final List<OntologyMappingHealthEntry> entries = new ArrayList<>();
    final Set<UUID> settled = new HashSet<>(earlier.settledConcepts());
    for (final BoundTable bound : tables) {
      final UUID conceptId = bound.row().conceptId();
      if (settled.add(conceptId)) {
        final Identity identity = context.identities().get(conceptId);
        if (identity == null) {
          entries.add(
              entry(OntologyMappingHealthEntryType.NO_IDENTITY_TABLE).withConcept(bound.concept()));
        } else {
          entries.addAll(unmappedRelationEntries(bound.concept(), identity, context.relations()));
        }
      }
      entries.addAll(tableEntries(bound, context));
    }
    final List<Table> witnesses = databaseWitnesses(tables, earlier.databaseWitnesses());
    if (spansDatabases(context, witnesses, earlier.databaseWitnesses())) {
      entries.add(
          entry(OntologyMappingHealthEntryType.MULTIPLE_DATABASES)
              .withDatabases(witnesses.stream().map(Table::getDatabase).toList()));
    }
    return new Page(entries, new Progress(settled, witnesses));
  }

  private static List<OntologyMappingHealthEntry> unmappedRelationEntries(
      final EntityReference concept,
      final Identity identity,
      final List<MappedRelation> relations) {
    final List<OntologyMappingHealthEntry> entries = new ArrayList<>();
    for (final MappedRelation relation : listOrEmpty(relations)) {
      if (concept.getId().equals(relation.conceptId()) && !relation.hasBindingOrJoin()) {
        final OntologyMappingHealthEntry finding =
            entry(OntologyMappingHealthEntryType.RELATION_WITHOUT_JOIN)
                .withConcept(concept)
                .withProperty(relation.property().getEntityReference());
        if (identity.table() != null) {
          finding.withAsset(identity.table().getEntityReference());
        }
        if (relation.targetIdentity().table() != null) {
          finding.withRelatedAsset(relation.targetIdentity().table().getEntityReference());
        }
        entries.add(finding);
      }
    }
    return entries;
  }

  /** Reported on each page that finds a database no earlier page found, once two are known. */
  private static boolean spansDatabases(
      final Context context, final List<Table> witnesses, final List<Table> earlier) {
    return context.mappingSource() == null
        && witnesses.size() > 1
        && witnesses.size() > earlier.size();
  }

  private static List<Table> databaseWitnesses(
      final List<BoundTable> tables, final List<Table> earlier) {
    final Map<UUID, Table> byDatabase = new LinkedHashMap<>();
    earlier.forEach(table -> byDatabase.putIfAbsent(table.getDatabase().getId(), table));
    tables.forEach(
        bound -> byDatabase.putIfAbsent(bound.table().getDatabase().getId(), bound.table()));
    return List.copyOf(byDatabase.values());
  }

  private static List<OntologyMappingHealthEntry> tableEntries(
      final BoundTable bound, final Context context) {
    final List<OntologyMappingHealthEntry> entries = new ArrayList<>();
    if (bound.row().role() == null) {
      entries.add(entry(OntologyMappingHealthEntryType.UNASSIGNED_BINDING, bound));
    }
    final EntityReference source = context.mappingSource();
    if (source != null && !source.getId().equals(bound.table().getDatabase().getId())) {
      entries.add(
          entry(OntologyMappingHealthEntryType.OUTSIDE_MAPPING_SOURCE, bound)
              .withDatabases(List.of(bound.table().getDatabase())));
    }
    entries.addAll(keyEntries(bound, context.identities().get(bound.row().conceptId())));
    listOrEmpty(bound.row().columns())
        .forEach(column -> entries.addAll(columnEntries(bound, column, context)));
    entries.addAll(sensitiveKeyEntries(bound));
    listOrEmpty(bound.row().columns())
        .forEach(column -> typeFitEntry(bound, column, context).ifPresent(entries::add));
    return entries;
  }

  /** A key column whose sample data and profile are masked, in key order. */
  private static List<OntologyMappingHealthEntry> sensitiveKeyEntries(final BoundTable bound) {
    if (bound.row().role() == null) {
      return List.of();
    }
    return listOrEmpty(bound.row().subjectKey()).stream()
        .filter(path -> masked(bound.table(), path))
        .map(
            path ->
                entry(OntologyMappingHealthEntryType.SENSITIVE_KEY_COLUMN, bound)
                    .withColumnPath(path))
        .toList();
  }

  private static boolean masked(final Table table, final List<String> path) {
    final List<Column> resolved = OntologyBindingRules.resolveColumnPath(table, path);
    return !resolved.isEmpty() && PIIMasker.isColumnMasked(table, resolved);
  }

  /** A column bound to a DATA property whose one XSD datatype the column's type cannot hold. */
  private static Optional<OntologyMappingHealthEntry> typeFitEntry(
      final BoundTable bound, final OntologyColumnBinding column, final Context context) {
    final OntologyProperty property = context.properties().get(column.getPropertyId());
    final Column resolved =
        OntologyBindingRules.resolveColumn(bound.table(), column.getColumnPath());
    if (property == null
        || resolved == null
        || property.getKind() != OntologyPropertyKind.DATA
        || listOrEmpty(property.getRange()).size() != 1) {
      return Optional.empty();
    }
    final URI datatype = property.getRange().getFirst();
    return OntologyColumnTypeFit.mismatched(datatype, resolved.getDataType())
        ? Optional.of(
            entry(OntologyMappingHealthEntryType.COLUMN_TYPE_MISMATCH, bound)
                .withProperty(property.getEntityReference())
                .withColumnPath(column.getColumnPath())
                .withDataType(resolved.getDataType())
                .withPropertyDatatype(datatype))
        : Optional.empty();
  }

  /** A contributing table's key pairs with the identity table's key column by column. */
  private static List<OntologyMappingHealthEntry> keyEntries(
      final BoundTable bound, final Identity identity) {
    if (bound.row().role() != OntologyBindingRole.CONTRIBUTING
        || identity == null
        || identity.table() == null) {
      return List.of();
    }
    final List<List<String>> own = listOrEmpty(bound.row().subjectKey());
    final List<List<String>> other = listOrEmpty(identity.row().subjectKey());
    if (own.size() != other.size()) {
      return List.of(
          entry(OntologyMappingHealthEntryType.KEY_LENGTH_MISMATCH, bound)
              .withRelatedAsset(identity.table().getEntityReference())
              .withKeyLength(own.size())
              .withRelatedKeyLength(other.size()));
    }
    return IntStream.range(0, own.size())
        .mapToObj(i -> ColumnPair.of(bound.table(), own.get(i), identity.table(), other.get(i)))
        .filter(ColumnPair::mismatched)
        .map(pair -> pair.entry(OntologyMappingHealthEntryType.KEY_TYPE_MISMATCH, bound))
        .toList();
  }

  private static List<OntologyMappingHealthEntry> columnEntries(
      final BoundTable bound, final OntologyColumnBinding column, final Context context) {
    final OntologyProperty property = context.properties().get(column.getPropertyId());
    final EntityReference propertyRef = property == null ? null : property.getEntityReference();
    if (column.getJoin() == null) {
      return property != null && property.getKind() == OntologyPropertyKind.OBJECT
          ? List.of(
              entry(OntologyMappingHealthEntryType.RELATION_COLUMN_WITHOUT_JOIN, bound)
                  .withProperty(propertyRef)
                  .withColumnPath(column.getColumnPath()))
          : List.of();
    }
    final List<OntologyMappingHealthEntry> entries = new ArrayList<>();
    final Table target = context.joinTargets().get(column.getJoin().getTargetAssetId());
    if (column.getJoin().getStatus() != OntologyJoinStatus.CONFIRMED) {
      entries.add(
          entry(OntologyMappingHealthEntryType.JOIN_NOT_CONFIRMED, bound)
              .withRelatedAsset(target == null ? null : target.getEntityReference())
              .withProperty(propertyRef)
              .withColumnPath(column.getColumnPath()));
    }
    entries.addAll(joinTypeEntries(bound, column, target, propertyRef));
    return entries;
  }

  private static List<OntologyMappingHealthEntry> joinTypeEntries(
      final BoundTable bound,
      final OntologyColumnBinding column,
      final Table target,
      final EntityReference property) {
    if (target == null) {
      return List.of();
    }
    return listOrEmpty(column.getJoin().getOn()).stream()
        .map(pair -> ColumnPair.of(bound.table(), pair.getChild(), target, pair.getParent()))
        .filter(ColumnPair::mismatched)
        .map(
            pair ->
                pair.entry(OntologyMappingHealthEntryType.JOIN_TYPE_MISMATCH, bound)
                    .withProperty(property))
        .toList();
  }

  /**
   * Two columns that must hold the same kind of data: a key column and the identity table's key
   * column at the same position, or the two sides of a join pair. A column that no longer exists
   * is no type finding.
   */
  private record ColumnPair(
      List<String> path, Column column, EntityReference relatedTable, RelatedColumn related) {
    private record RelatedColumn(List<String> path, Column column) {}

    private static ColumnPair of(
        final Table table,
        final List<String> path,
        final Table relatedTable,
        final List<String> relatedPath) {
      return new ColumnPair(
          path,
          OntologyBindingRules.resolveColumn(table, path),
          relatedTable.getEntityReference(),
          new RelatedColumn(
              relatedPath, OntologyBindingRules.resolveColumn(relatedTable, relatedPath)));
    }

    private boolean mismatched() {
      return column != null
          && related.column() != null
          && !sameFamily(column.getDataType(), related.column().getDataType());
    }

    private OntologyMappingHealthEntry entry(
        final OntologyMappingHealthEntryType type, final BoundTable bound) {
      return OntologyMappingHealthRules.entry(type, bound)
          .withRelatedAsset(relatedTable)
          .withColumnPath(path)
          .withRelatedColumnPath(related.path())
          .withDataType(column.getDataType())
          .withRelatedDataType(related.column().getDataType());
    }
  }

  static boolean sameFamily(final ColumnDataType left, final ColumnDataType right) {
    return left == right
        || FAMILIES.stream().anyMatch(family -> family.contains(left) && family.contains(right));
  }

  private static OntologyMappingHealthEntry entry(final OntologyMappingHealthEntryType type) {
    return new OntologyMappingHealthEntry().withType(type);
  }

  private static OntologyMappingHealthEntry entry(
      final OntologyMappingHealthEntryType type, final BoundTable bound) {
    return entry(type).withConcept(bound.concept()).withAsset(bound.table().getEntityReference());
  }
}
