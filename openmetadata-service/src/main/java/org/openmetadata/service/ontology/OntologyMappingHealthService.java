package org.openmetadata.service.ontology;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.OntologyMappingHealth;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.EntityReference;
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
import org.openmetadata.service.ontology.OntologyMappingHealthRules.MappedRelation;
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

  /**
   * The ontology with the mapping source it names only when the caller may view that database. The
   * findings of a health page use the stored source whoever reads them.
   */
  public Ontology withViewableMappingSource(final Access access, final Ontology ontology) {
    final EntityReference source = ontology.getMappingSource();
    if (source != null && !targets.viewableEvenIfDeleted(access, Entity.DATABASE, source.getId())) {
      ontology.setMappingSource(null);
    }
    return ontology;
  }

  /** {@code ontology} is one the caller may view, read with its mapping source. */
  public OntologyMappingHealth page(
      final Access access, final Ontology ontology, final String after, final int limit) {
    final Cursor cursor = Cursor.decode(after);
    try (final var ignored = FreshReadScope.enter()) {
      final List<BindingRow> scanned =
          store.tableRows(ontology.getId(), cursor.position(), limit + 1);
      final List<BindingRow> rows = scanned.subList(0, Math.min(limit, scanned.size()));
      final Loaded loaded = load(access, rows);
      final Map<UUID, OntologyConcept> concepts = viewableConcepts(access, rows, loaded.tables());
      final List<BoundTable> tables = boundTables(rows, loaded.tables(), concepts);
      final var page =
          OntologyMappingHealthRules.check(
              tables,
              context(access, ontology, tables, loaded, concepts),
              progress(access, cursor));
      return new OntologyMappingHealth()
          .withMappingSource(withViewableMappingSource(access, copyOf(ontology)).getMappingSource())
          .withEntries(page.entries())
          .withAfter(scanned.size() > limit ? Cursor.next(rows.getLast(), page.progress()) : null);
    }
  }

  private static Ontology copyOf(final Ontology ontology) {
    return new Ontology().withMappingSource(ontology.getMappingSource());
  }

  private Map<UUID, OntologyConcept> viewableConcepts(
      final Access access, final List<BindingRow> rows, final Map<UUID, Table> tables) {
    return typed(
        targets.viewable(
            access,
            Entity.ONTOLOGY_CONCEPT,
            rows.stream()
                .filter(row -> tables.containsKey(row.assetId()))
                .map(BindingRow::conceptId)
                .toList()),
        OntologyConcept.class);
  }

  /** The rows whose table and class are both live and viewable. Every other row says nothing. */
  private static List<BoundTable> boundTables(
      final List<BindingRow> rows,
      final Map<UUID, Table> tables,
      final Map<UUID, OntologyConcept> concepts) {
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
      final Access access,
      final Ontology ontology,
      final List<BoundTable> tables,
      final Loaded loaded,
      final Map<UUID, OntologyConcept> concepts) {
    final Map<UUID, Identity> identities = identities(loaded);
    final List<OntologyColumnBinding> columns =
        tables.stream().flatMap(bound -> listOrEmpty(bound.row().columns()).stream()).toList();
    return new Context(
        ontology.getMappingSource(),
        identities,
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
            Table.class),
        mappedRelations(access, ontology.getId(), identities, concepts));
  }

  /**
   * Object properties whose domain is a mapped class on this page and whose range is also a class
   * with an identity table. Only properties viewable by the caller are included, and hidden target
   * identity tables stay null so nothing about them leaks.
   */
  private List<MappedRelation> mappedRelations(
      final Access access,
      final UUID ontologyId,
      final Map<UUID, Identity> identities,
      final Map<UUID, OntologyConcept> concepts) {
    final Map<URI, OntologyConcept> mappedByIri = new LinkedHashMap<>();
    for (final OntologyConcept concept : concepts.values()) {
      if (identities.containsKey(concept.getId()) && concept.getIri() != null) {
        mappedByIri.putIfAbsent(concept.getIri(), concept);
      }
    }
    if (mappedByIri.isEmpty()) {
      return List.of();
    }
    final List<OntologyProperty> candidates =
        store.listObjectProperties(ontologyId).stream()
            .filter(
                property ->
                    listOrEmpty(property.getDomain()).stream().anyMatch(mappedByIri::containsKey)
                        && !listOrEmpty(property.getRange()).isEmpty())
            .toList();
    if (candidates.isEmpty()) {
      return List.of();
    }
    final Map<UUID, OntologyProperty> viewableProperties =
        typed(
            targets.viewable(
                access,
                Entity.ONTOLOGY_PROPERTY,
                candidates.stream().map(OntologyProperty::getId).toList()),
            OntologyProperty.class);
    final Set<URI> rangeIris = new LinkedHashSet<>();
    for (final OntologyProperty property : candidates) {
      if (viewableProperties.containsKey(property.getId())) {
        rangeIris.addAll(listOrEmpty(property.getRange()));
      }
    }
    if (rangeIris.isEmpty()) {
      return List.of();
    }
    final List<OntologyConcept> rangeConcepts = store.liveConcepts(ontologyId, rangeIris);
    final Map<UUID, OntologyConcept> viewableRangeConcepts =
        typed(
            targets.viewable(
                access,
                Entity.ONTOLOGY_CONCEPT,
                rangeConcepts.stream().map(OntologyConcept::getId).toList()),
            OntologyConcept.class);
    final Map<URI, OntologyConcept> rangeByIri = new HashMap<>();
    for (final OntologyConcept target : rangeConcepts) {
      if (target.getIri() != null && viewableRangeConcepts.containsKey(target.getId())) {
        rangeByIri.putIfAbsent(target.getIri(), target);
      }
    }
    if (rangeByIri.isEmpty()) {
      return List.of();
    }
    final List<UUID> rangeConceptIds =
        rangeByIri.values().stream().map(OntologyConcept::getId).distinct().toList();
    final List<BindingRow> rangeIdentityRows = store.identityRows(rangeConceptIds);
    final Set<UUID> liveRangeAssets = store.liveAssets(rangeIdentityRows).keySet();
    final Map<UUID, Table> viewableRangeTables =
        typed(
            targets.viewable(
                access,
                Entity.TABLE,
                rangeIdentityRows.stream()
                    .map(BindingRow::assetId)
                    .filter(liveRangeAssets::contains)
                    .toList()),
            Table.class);
    final Map<UUID, Identity> rangeIdentities = new HashMap<>();
    rangeIdentityRows.stream()
        .filter(row -> liveRangeAssets.contains(row.assetId()))
        .forEach(
            row ->
                rangeIdentities.putIfAbsent(
                    row.conceptId(), new Identity(row, viewableRangeTables.get(row.assetId()))));
    if (rangeIdentities.isEmpty()) {
      return List.of();
    }
    final List<UUID> mappedConceptIds =
        mappedByIri.values().stream().map(OntologyConcept::getId).toList();
    final Map<UUID, List<BindingRow>> allRowsByConcept = new HashMap<>();
    for (final BindingRow row : store.allTableRows(mappedConceptIds)) {
      allRowsByConcept.computeIfAbsent(row.conceptId(), ignored -> new ArrayList<>()).add(row);
    }
    final List<MappedRelation> relations = new ArrayList<>();
    for (final OntologyProperty property : candidates) {
      final OntologyProperty viewable = viewableProperties.get(property.getId());
      if (viewable == null) {
        continue;
      }
      for (final URI domainIri : listOrEmpty(viewable.getDomain())) {
        final OntologyConcept source = mappedByIri.get(domainIri);
        if (source == null) {
          continue;
        }
        for (final URI rangeIri : listOrEmpty(viewable.getRange())) {
          final OntologyConcept target = rangeByIri.get(rangeIri);
          final Identity targetIdentity =
              target == null ? null : rangeIdentities.get(target.getId());
          if (targetIdentity == null) {
            continue;
          }
          final boolean hasBindingOrJoin =
              hasRelationBindingOrJoin(
                  allRowsByConcept.getOrDefault(source.getId(), List.of()),
                  viewable.getId(),
                  targetIdentity.row().assetId());
          relations.add(
              new MappedRelation(source.getId(), viewable, targetIdentity, hasBindingOrJoin));
        }
      }
    }
    return relations;
  }

  private static boolean hasRelationBindingOrJoin(
      final List<BindingRow> rows, final UUID propertyId, final UUID targetAssetId) {
    for (final BindingRow row : rows) {
      for (final OntologyColumnBinding column : listOrEmpty(row.columns())) {
        if (!propertyId.equals(column.getPropertyId())) {
          continue;
        }
        if (column.getJoin() == null || targetAssetId.equals(column.getJoin().getTargetAssetId())) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * The binding rows of a page and of the identity tables of their classes, with the live and
   * viewable tables they name, read in one pass. {@code tables} carries tags and columns, which
   * the sensitive key check reads, so no table is read again for its identity role.
   */
  private record Loaded(List<BindingRow> identityRows, Set<UUID> live, Map<UUID, Table> tables) {}

  private Loaded load(final Access access, final List<BindingRow> rows) {
    final List<BindingRow> identityRows =
        store.identityRows(rows.stream().map(BindingRow::conceptId).toList());
    final List<BindingRow> every = Stream.concat(rows.stream(), identityRows.stream()).toList();
    final Set<UUID> live = store.liveAssets(every).keySet();
    return new Loaded(
        identityRows,
        live,
        typed(
            targets.viewable(
                access,
                Entity.TABLE,
                every.stream().map(BindingRow::assetId).filter(live::contains).toList(),
                Set.of(Entity.FIELD_TAGS)),
            Table.class));
  }

  /**
   * A class has an identity table when a live one is stored, whether or not the caller may view
   * it, so a hidden identity table never reads as a missing one.
   */
  private static Map<UUID, Identity> identities(final Loaded loaded) {
    final Map<UUID, Identity> identities = new HashMap<>();
    loaded.identityRows().stream()
        .filter(row -> loaded.live().contains(row.assetId()))
        .forEach(
            row ->
                identities.putIfAbsent(
                    row.conceptId(), new Identity(row, loaded.tables().get(row.assetId()))));
    return identities;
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
