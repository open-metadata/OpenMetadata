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
import static org.openmetadata.service.ontology.OntologyRecordMapping.conflict;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyShapeConstraint;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.ontology.OntologyBindingAccess.TableViews;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedTable;
import org.openmetadata.service.ontology.OntologyShapeCheckAnswer.Hidden;
import org.openmetadata.service.ontology.OntologyShapeCheckFacts.Subject;
import org.openmetadata.service.ontology.OntologyShapeCheckFacts.Target;

/**
 * Reads what the shape check compile needs
 * (ADR:2026-11-23-a-shape-check-is-exact-or-it-is-not-offered). Each kind is read once for the
 * whole answer, whatever the number of shapes and constraints. The kinds are the shapes that
 * target the class, the properties their constraints are about, the classes their {@code class}
 * parts name, the binding rows between two reads of the binding revisions, and the tables those
 * rows name.
 *
 * <p>The caller's right to view is checked once for the shapes, once for the properties, once for
 * the classes that {@code class} parts name and once for the tables. A shape that the caller may not view is left out before anything is read for
 * it. A property and a table are read whoever asks, because the compile is the same for every
 * caller, and what the caller may not view of them is masked afterwards.
 *
 * <p>Two questions cost further reads, and only when a constraint asks them. A relation that the
 * class binds nowhere is looked for on its declared inverse. A class that a {@code class} part
 * names, and whose identity binding has a row filter, is checked for a subclass with an identity
 * binding on the same table.
 */
final class OntologyShapeCheckReader {
  /** An answer reads at most this many table bindings of the class, whatever their role. */
  static final int MOST_TABLES = OntologyConceptQueryService.TABLE_BINDINGS_READ;

  private static final int BINDING_READ_ATTEMPTS = 3;

  /** The rows of each class that can hold the inverse of a relation: one statement reads them. */
  private static final int JOIN_HOLDERS_READ = OntologyMappingReader.MAX_CONTRIBUTING_TABLES + 1;

  /** The classes bound to one table that are looked at for a subclass of a class. */
  private static final int MOST_CLASSES_ON_A_TABLE = 100;

  private final OntologyConceptBindingStore store;
  private final OntologyBindingAccess catalog;

  OntologyShapeCheckReader(
      final OntologyConceptBindingStore store, final OntologyBindingAccess catalog) {
    this.store = store;
    this.catalog = catalog;
  }

  /** The class an answer is about, in the version that is read. */
  record Asked(UUID id, URI iri, UUID ontologyId, OntologyVersion version) {}

  /**
   * Everything one answer reads.
   *
   * @param shapes the shapes that target the class and that the caller may view, in name order
   */
  record Read(List<OntologyShape> shapes, OntologyShapeCheckFacts facts, Hidden hidden) {}

  /**
   * The binding rows of one answer.
   *
   * @param subject the table rows of the class, its identity table first
   * @param targets the identity table row of each class a {@code class} part names, by class id
   */
  private record Rows(
      Map<UUID, Long> revisions, List<BindingRow> subject, Map<UUID, BindingRow> targets) {}

  /**
   * What the rows of other classes say about the class.
   *
   * @param inverseHolders the tables that bind the declared inverse of a relation, by the id of
   *     the relation, for each relation the class binds nowhere
   * @param sharing the ids of the classes a {@code class} part names that have a subclass with an
   *     identity binding on their own identity table
   */
  private record Others(Map<UUID, Set<UUID>> inverseHolders, Set<UUID> sharing) {}

  Read read(final Access access, final Asked asked) {
    final List<OntologyShape> shapes = shapes(access, asked);
    final Map<URI, OntologyProperty> properties =
        byIri(
            asked
                .version()
                .propertiesNamed(
                    store, asked.ontologyId(), named(shapes, OntologyShapeConstraint::getPath)),
            OntologyProperty::getIri);
    final Map<URI, OntologyConcept> classes =
        byIri(
            asked
                .version()
                .classesNamed(
                    store, asked.ontologyId(), named(shapes, OntologyShapeConstraint::getClassIri)),
            OntologyConcept::getIri);
    final Rows rows = rows(asked, classes.values().stream().map(OntologyConcept::getId).toList());
    final Others others =
        new Others(
            inverseHolders(asked, properties.values(), rows.subject()),
            sharing(asked, classes.values(), rows.targets()));
    final TableViews tables = catalog.tableViews(access, assets(rows, others));
    return new Read(
        shapes,
        new OntologyShapeCheckFacts(
            subject(asked, rows, tables),
            properties,
            targets(classes, rows, others, tables),
            boundOnInverse(others, tables),
            rows.revisions()),
        new Hidden(
            hidden(tables),
            hiddenIris(access, asked, Entity.ONTOLOGY_PROPERTY, properties),
            hiddenIris(access, asked, Entity.ONTOLOGY_CONCEPT, classes)));
  }

  private List<OntologyShape> shapes(final Access access, final Asked asked) {
    final List<OntologyShape> targeting =
        asked.version().shapesTargeting(store, asked.ontologyId(), asked.iri());
    final Set<UUID> viewable =
        asked.version().viewable(catalog, access, Entity.ONTOLOGY_SHAPE, targeting);
    return targeting.stream()
        .filter(shape -> viewable.contains(shape.getId()))
        .sorted(Comparator.comparing(OntologyShape::getName).thenComparing(OntologyShape::getId))
        .toList();
  }

  /**
   * The IRIs among {@code definitions} that the caller may not view, judged on the definitions as
   * this version holds them. One batch answers for all of one type.
   */
  private Set<URI> hiddenIris(
      final Access access,
      final Asked asked,
      final String entityType,
      final Map<URI, ? extends OntologyDefinition> definitions) {
    final Set<UUID> viewable =
        asked.version().viewable(catalog, access, entityType, List.copyOf(definitions.values()));
    return definitions.entrySet().stream()
        .filter(definition -> !viewable.contains(definition.getValue().getId()))
        .map(Map.Entry::getKey)
        .collect(Collectors.toSet());
  }

  /** The IRIs that the constraints of the shapes name in one of their fields. */
  private static Set<URI> named(
      final List<OntologyShape> shapes, final Function<OntologyShapeConstraint, URI> field) {
    return shapes.stream()
        .flatMap(shape -> listOrEmpty(shape.getConstraints()).stream())
        .map(field)
        .filter(Objects::nonNull)
        .collect(Collectors.toCollection(LinkedHashSet::new));
  }

  private static <T> Map<URI, T> byIri(final List<T> definitions, final Function<T, URI> iri) {
    final Map<URI, T> byIri = new LinkedHashMap<>();
    definitions.forEach(definition -> byIri.putIfAbsent(iri.apply(definition), definition));
    return byIri;
  }

  /**
   * Reads the binding rows between two reads of the binding revisions. A binding write commits its
   * rows and its revision in one transaction, so two equal revision reads mean that no write
   * landed between them, and every row belongs to the revision that is returned with it.
   */
  private Rows rows(final Asked asked, final List<UUID> targets) {
    final Set<UUID> classes = new LinkedHashSet<>(targets);
    classes.add(asked.id());
    for (int attempt = 0; attempt < BINDING_READ_ATTEMPTS; attempt++) {
      final Map<UUID, Long> revisions = store.revisions(classes);
      final List<BindingRow> subject =
          store.identityFirstTables(List.of(asked.id()), MOST_TABLES + 1);
      final Map<UUID, BindingRow> identity =
          store.identityRows(targets).stream()
              .collect(Collectors.toMap(BindingRow::conceptId, Function.identity()));
      if (revisions.equals(store.revisions(classes))) {
        return new Rows(revisions, identityFirst(asked, subject), identity);
      }
    }
    throw conflict("The table bindings changed while the answer was built. Ask again");
  }

  /**
   * A class that binds more tables than one answer reads gets no answer, because a binding left
   * out could hold a property and change what a count over its values must read.
   */
  private static List<BindingRow> identityFirst(final Asked asked, final List<BindingRow> rows) {
    if (rows.size() > MOST_TABLES) {
      throw conflict("Class %s binds more than %d tables", asked.iri(), MOST_TABLES);
    }
    return rows.stream()
        .sorted(Comparator.comparing(row -> row.role() != OntologyBindingRole.IDENTITY))
        .toList();
  }

  /**
   * For each relation of the constraints that the class binds in no table, the tables in which a
   * class of the domain of its declared inverse, or of its own range, binds that inverse. Only an
   * identity table or a contributing table counts, as only those hold a join that is read.
   */
  private Map<UUID, Set<UUID>> inverseHolders(
      final Asked asked,
      final Collection<OntologyProperty> properties,
      final List<BindingRow> subject) {
    final List<OntologyProperty> unbound =
        properties.stream().filter(property -> isUnboundWithInverse(property, subject)).toList();
    if (unbound.isEmpty()) {
      return Map.of();
    }
    final Map<URI, OntologyProperty> inverses =
        byIri(
            asked
                .version()
                .propertiesNamed(
                    store,
                    asked.ontologyId(),
                    unbound.stream().map(OntologyProperty::getInverse).distinct().toList()),
            OntologyProperty::getIri);
    final List<BindingRow> rows =
        store.joinHolderTables(
            classIds(asked, unbound.stream().flatMap(relation -> ends(relation, inverses))),
            JOIN_HOLDERS_READ);
    final Map<UUID, Set<UUID>> holders = new HashMap<>();
    for (final OntologyProperty relation : unbound) {
      final OntologyProperty inverse = inverses.get(relation.getInverse());
      if (inverse != null && inverse.getKind() == OntologyPropertyKind.OBJECT) {
        holders.put(relation.getId(), binding(rows, inverse.getId()));
      }
    }
    return holders;
  }

  private static boolean isUnboundWithInverse(
      final OntologyProperty property, final List<BindingRow> subject) {
    return property.getKind() == OntologyPropertyKind.OBJECT
        && property.getInverse() != null
        && !property.getInverse().equals(property.getIri())
        && binding(subject, property.getId()).isEmpty();
  }

  /** The classes that can bind the inverse of a relation: its domain, or the range of the relation. */
  private static Stream<URI> ends(
      final OntologyProperty relation, final Map<URI, OntologyProperty> inverses) {
    final OntologyProperty inverse = inverses.get(relation.getInverse());
    return inverse == null
        ? Stream.empty()
        : Stream.concat(
            listOrEmpty(inverse.getDomain()).stream(), listOrEmpty(relation.getRange()).stream());
  }

  private List<UUID> classIds(final Asked asked, final Stream<URI> iris) {
    return asked
        .version()
        .classesNamed(store, asked.ontologyId(), iris.distinct().toList())
        .stream()
        .map(OntologyConcept::getId)
        .toList();
  }

  /** The ids of the tables among {@code rows} that bind the property in a column. */
  private static Set<UUID> binding(final List<BindingRow> rows, final UUID propertyId) {
    return rows.stream()
        .filter(
            row ->
                listOrEmpty(row.columns()).stream()
                    .map(OntologyColumnBinding::getPropertyId)
                    .anyMatch(propertyId::equals))
        .map(BindingRow::assetId)
        .collect(Collectors.toSet());
  }

  /**
   * The classes of the {@code class} parts whose records a test would cut short: the identity
   * binding has a row filter, and a subclass has its identity binding on the same table. A table
   * that more classes bind than are looked at counts as shared, which only ever withholds a test.
   */
  private Set<UUID> sharing(
      final Asked asked,
      final Collection<OntologyConcept> classes,
      final Map<UUID, BindingRow> identity) {
    final List<OntologyConcept> filtered =
        classes.stream()
            .filter(type -> identity.get(type.getId()) != null)
            .filter(type -> identity.get(type.getId()).rowFilter() != null)
            .toList();
    final Map<UUID, List<BindingRow>> byTable =
        store
            .firstForAssets(
                filtered.stream().map(type -> identity.get(type.getId()).assetId()).toList(),
                MOST_CLASSES_ON_A_TABLE + 1)
            .stream()
            .collect(Collectors.groupingBy(BindingRow::assetId));
    final Set<UUID> sharing = new HashSet<>();
    final Map<URI, List<UUID>> asking = new HashMap<>();
    for (final OntologyConcept type : filtered) {
      final List<BindingRow> onTable =
          byTable.getOrDefault(identity.get(type.getId()).assetId(), List.of());
      if (onTable.size() > MOST_CLASSES_ON_A_TABLE) {
        sharing.add(type.getId());
      } else {
        final List<UUID> others = identityOthers(onTable, type.getId());
        if (!others.isEmpty()) {
          asking.put(type.getIri(), others);
        }
      }
    }
    final Set<URI> subclassed =
        asking.isEmpty()
            ? Set.of()
            : asked.version().withSubclassAmong(store, asked.ontologyId(), asking);
    filtered.stream()
        .filter(type -> subclassed.contains(type.getIri()))
        .forEach(type -> sharing.add(type.getId()));
    return sharing;
  }

  private static List<UUID> identityOthers(final List<BindingRow> onTable, final UUID self) {
    return onTable.stream()
        .filter(other -> other.role() == OntologyBindingRole.IDENTITY)
        .map(BindingRow::conceptId)
        .filter(id -> !id.equals(self))
        .toList();
  }

  /** The id of every table an answer can rest on or name. */
  private static Set<UUID> assets(final Rows rows, final Others others) {
    final Set<UUID> assets = new LinkedHashSet<>();
    for (final BindingRow row : rows.subject()) {
      assets.add(row.assetId());
      listOrEmpty(row.columns()).stream()
          .map(OntologyColumnBinding::getJoin)
          .filter(join -> join != null && join.getTargetAssetId() != null)
          .forEach(join -> assets.add(join.getTargetAssetId()));
    }
    rows.targets().values().forEach(row -> assets.add(row.assetId()));
    others.inverseHolders().values().forEach(assets::addAll);
    return assets;
  }

  /** A binding whose table no longer exists is no binding of the class here. */
  private static Subject subject(final Asked asked, final Rows rows, final TableViews tables) {
    final List<MappedTable> mapped = new ArrayList<>();
    for (final BindingRow row : rows.subject()) {
      if (tables.live().containsKey(row.assetId())) {
        mapped.add(new MappedTable(tables.live().get(row.assetId()), row));
      }
    }
    return new Subject(asked.id(), asked.iri(), List.copyOf(mapped));
  }

  private static Map<URI, Target> targets(
      final Map<URI, OntologyConcept> classes,
      final Rows rows,
      final Others others,
      final TableViews tables) {
    final Map<URI, Target> targets = new HashMap<>();
    classes.forEach(
        (iri, type) -> {
          final BindingRow row = rows.targets().get(type.getId());
          final boolean held = row != null && tables.live().containsKey(row.assetId());
          targets.put(
              iri,
              new Target(
                  type.getId(),
                  held ? new MappedTable(tables.live().get(row.assetId()), row) : null,
                  others.sharing().contains(type.getId())));
        });
    return targets;
  }

  private static Set<UUID> boundOnInverse(final Others others, final TableViews tables) {
    return others.inverseHolders().entrySet().stream()
        .filter(holders -> holders.getValue().stream().anyMatch(tables.live()::containsKey))
        .map(Map.Entry::getKey)
        .collect(Collectors.toSet());
  }

  private static Set<UUID> hidden(final TableViews tables) {
    return tables.live().keySet().stream()
        .filter(id -> !tables.viewable().contains(id))
        .collect(Collectors.toSet());
  }
}
