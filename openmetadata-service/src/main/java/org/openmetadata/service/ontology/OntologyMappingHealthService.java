package org.openmetadata.service.ontology;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.OntologyMappingHealth;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingPosition;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;
import org.openmetadata.service.ontology.OntologyMappingHealthRules.BoundTable;
import org.openmetadata.service.ontology.OntologyMappingHealthRules.Context;
import org.openmetadata.service.ontology.OntologyMappingHealthRules.Identity;
import org.openmetadata.service.ontology.OntologyMappingHealthRules.Progress;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.util.FreshReadScope;
import org.openmetadata.service.util.RestUtil;

/**
 * Reads one page of an ontology's table bindings with the catalog metadata the mapping health
 * rules need. It loads tables, classes and properties through their repositories under the
 * caller's policies and never opens a connection to a bound table.
 */
public final class OntologyMappingHealthService {
  public static final int MAX_PAGE_SIZE = 100;

  /** The cursor remembers this many databases. A wider span is reported again on later pages. */
  static final int MAX_CURSOR_DATABASES = 8;

  private static final int MAX_CURSOR_LENGTH = 1024;
  private static final String INVALID_CURSOR = "Invalid ontology mapping health cursor";
  private final OntologyConceptBindingStore store;
  private final OntologyBindingAccess targets;

  public OntologyMappingHealthService(
      final OntologyConceptBindingStore store,
      final Authorizer authorizer,
      final Function<String, EntityRepository<?>> repositories) {
    this.store = store;
    this.targets = new OntologyBindingAccess(authorizer, repositories);
  }

  /** {@code ontology} is one the caller may view, read with its mapping source. */
  public OntologyMappingHealth page(
      final Access access, final Ontology ontology, final String after, final int limit) {
    final Cursor cursor = Cursor.decode(after);
    try (final var ignored = FreshReadScope.enter()) {
      final List<BindingRow> scanned =
          store.tableRows(ontology.getId(), cursor.position(), limit + 1);
      final List<BindingRow> rows = scanned.subList(0, Math.min(limit, scanned.size()));
      final List<BoundTable> tables = boundTables(access, rows);
      final var page =
          OntologyMappingHealthRules.check(
              tables, context(access, ontology, tables), progress(access, cursor));
      return new OntologyMappingHealth()
          .withMappingSource(ontology.getMappingSource())
          .withEntries(page.entries())
          .withAfter(scanned.size() > limit ? Cursor.next(rows.getLast(), page.progress()) : null);
    }
  }

  /** The rows whose table and class are both live and viewable. Every other row says nothing. */
  private List<BoundTable> boundTables(final Access access, final List<BindingRow> rows) {
    final Map<UUID, Table> tables = viewableTables(access, rows, Set.of(Entity.FIELD_TAGS));
    final var concepts =
        targets.viewable(
            access,
            Entity.ONTOLOGY_CONCEPT,
            rows.stream()
                .filter(row -> tables.containsKey(row.assetId()))
                .map(BindingRow::conceptId)
                .toList());
    return rows.stream()
        .filter(row -> tables.containsKey(row.assetId()) && concepts.containsKey(row.conceptId()))
        .map(
            row ->
                new BoundTable(
                    row,
                    concepts.get(row.conceptId()).getEntityReference(),
                    tables.get(row.assetId())))
        .toList();
  }

  private Context context(
      final Access access, final Ontology ontology, final List<BoundTable> tables) {
    final List<OntologyColumnBinding> columns =
        tables.stream().flatMap(bound -> listOrEmpty(bound.row().columns()).stream()).toList();
    return new Context(
        ontology.getMappingSource(),
        identities(access, tables),
        typed(
            targets.viewable(
                access,
                Entity.ONTOLOGY_PROPERTY,
                columns.stream().map(OntologyColumnBinding::getPropertyId).toList()),
            OntologyProperty.class),
        typed(
            targets.viewable(
                access,
                Entity.TABLE,
                columns.stream()
                    .map(OntologyColumnBinding::getJoin)
                    .filter(Objects::nonNull)
                    .map(join -> join.getTargetAssetId())
                    .toList()),
            Table.class));
  }

  /**
   * A class has an identity table when a live one is stored, whether or not the caller may view
   * it, so a hidden identity table never reads as a missing one.
   */
  private Map<UUID, Identity> identities(final Access access, final List<BoundTable> tables) {
    final List<BindingRow> rows =
        store.identityRows(tables.stream().map(bound -> bound.row().conceptId()).toList());
    final Set<UUID> live = store.liveAssets(rows).keySet();
    final Map<UUID, Table> viewable = viewableTables(access, rows, Set.of());
    final Map<UUID, Identity> identities = new HashMap<>();
    rows.stream()
        .filter(row -> live.contains(row.assetId()))
        .forEach(
            row ->
                identities.putIfAbsent(
                    row.conceptId(), new Identity(row, viewable.get(row.assetId()))));
    return identities;
  }

  private Map<UUID, Table> viewableTables(
      final Access access, final List<BindingRow> rows, final Set<String> extra) {
    final Set<UUID> live = store.liveAssets(rows).keySet();
    return typed(
        targets.viewable(
            access,
            Entity.TABLE,
            rows.stream().map(BindingRow::assetId).filter(live::contains).toList(),
            extra),
        Table.class);
  }

  /**
   * The cursor names one table for each database found so far. Each is read again under the
   * caller's policies, so a cursor can only name what its holder may already view.
   */
  private Progress progress(final Access access, final Cursor cursor) {
    final Map<UUID, Table> witnesses =
        typed(targets.viewable(access, Entity.TABLE, cursor.databaseWitnesses()), Table.class);
    return new Progress(
        cursor.settled() ? Set.of(cursor.position().conceptId()) : Set.of(),
        cursor.databaseWitnesses().stream().map(witnesses::get).filter(Objects::nonNull).toList());
  }

  private static <T> Map<UUID, T> typed(
      final Map<UUID, EntityInterface<?>> entities, final Class<T> type) {
    final Map<UUID, T> typed = new HashMap<>();
    entities.forEach((id, entity) -> typed.put(id, type.cast(entity)));
    return typed;
  }

  /**
   * Where the next page starts and what the pages before it settled: whether the class at the
   * position was already checked for an identity table, and one table per database found.
   */
  record Cursor(BindingPosition position, boolean settled, List<UUID> databaseWitnesses) {
    private static final Cursor START = new Cursor(null, false, List.of());
    private static final String SEPARATOR = "|";
    private static final String LIST_SEPARATOR = ",";
    private static final String SETTLED = "1";
    private static final String UNSETTLED = "0";
    private static final int PARTS = 4;

    static String next(final BindingRow last, final Progress progress) {
      final String witnesses =
          String.join(
              LIST_SEPARATOR,
              progress.databaseWitnesses().stream()
                  .limit(MAX_CURSOR_DATABASES)
                  .map(table -> table.getId().toString())
                  .toList());
      return RestUtil.encodeCursor(
          String.join(
              SEPARATOR,
              last.conceptId().toString(),
              last.assetId().toString(),
              progress.settledConcepts().contains(last.conceptId()) ? SETTLED : UNSETTLED,
              witnesses));
    }

    static Cursor decode(final String after) {
      if (after == null || after.isEmpty()) {
        return START;
      }
      if (after.length() > MAX_CURSOR_LENGTH) {
        throw new BadRequestException(INVALID_CURSOR);
      }
      try {
        return parse(RestUtil.decodeCursor(after).split("\\" + SEPARATOR, -1));
      } catch (final IllegalArgumentException invalid) {
        throw new BadRequestException(INVALID_CURSOR, invalid);
      }
    }

    private static Cursor parse(final String[] parts) {
      if (parts.length != PARTS || !Set.of(SETTLED, UNSETTLED).contains(parts[2])) {
        throw new IllegalArgumentException(INVALID_CURSOR);
      }
      final List<UUID> witnesses =
          parts[3].isEmpty()
              ? List.of()
              : Arrays.stream(parts[3].split(LIST_SEPARATOR, -1)).map(UUID::fromString).toList();
      if (witnesses.size() > MAX_CURSOR_DATABASES) {
        throw new IllegalArgumentException(INVALID_CURSOR);
      }
      return new Cursor(
          new BindingPosition(UUID.fromString(parts[0]), UUID.fromString(parts[1])),
          SETTLED.equals(parts[2]),
          witnesses);
    }
  }
}
