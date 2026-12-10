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

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.api.data.OntologyStatementVersion;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.ontology.OntologyBindingAccess.TableViews;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;
import org.openmetadata.service.ontology.OntologyStatementService.DraftGate;
import org.openmetadata.service.ontology.OntologyTableMappingRules.Facts;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.util.FreshReadScope;

/**
 * Reads the table mapping of a whole version of an ontology as one value, for code in this server
 * (ADR:2026-12-04-the-table-mapping-of-a-version-is-one-read). There is no endpoint. A caller that
 * needs the whole mapping checks the three counts of the answer: a part the caller may not view is
 * counted, never named, and never makes the read fail.
 *
 * <p>A call makes a fixed number of batched reads whatever the version holds: the ontology, its
 * state and release, the ids of the classes, the binding revisions twice around the binding rows,
 * the tables, the classes, the properties and, when a relation declares a range, the class
 * hierarchy. A list of ids longer than one IN list is read in chunks.
 */
@Slf4j
public final class OntologyTableMappings {
  private static final String CHANGED =
      "The table bindings changed while the mapping was read. Ask again";

  private final OntologyConceptBindingStore store;
  private final CollectionDAO dao;
  private final OntologyBindingAccess catalog;
  private final OntologyMappingReader mapping;
  private final DraftGate draftGate;

  public OntologyTableMappings(
      final OntologyConceptBindingStore store,
      final CollectionDAO dao,
      final Authorizer authorizer,
      final Function<String, EntityRepository<?>> repositories,
      final DraftGate draftGate) {
    this.store = store;
    this.dao = dao;
    this.catalog = new OntologyBindingAccess(authorizer, repositories);
    this.mapping = new OntologyMappingReader(store, catalog);
    this.draftGate = draftGate;
  }

  /**
   * The table mapping of {@code version} of an ontology as {@code access} may see it.
   *
   * @param version the version to read. Null means the active release, which a 404 refuses when
   *     the ontology has none. The draft needs the right to read the working draft, and a 403
   *     refuses a caller without it.
   * @throws jakarta.ws.rs.ClientErrorException with 409 when the bindings keep changing while they
   *     are read
   */
  public OntologyTableMapping read(
      final Access access, final UUID ontologyId, final OntologyStatementVersion version) {
    try (final var ignored = FreshReadScope.enter()) {
      final EntityReference ontology = ontology(access, ontologyId);
      final OntologyVersion read =
          version == OntologyStatementVersion.DRAFT
              ? draft(access, ontology)
              : OntologyVersion.release(dao, ontology);
      final OntologyTableMapping mapped = mapped(access, ontologyId, read);
      LOG.debug(
          "Read the table mapping of ontology {}: {} classes, {} hidden tables, {} hidden classes,"
              + " {} hidden properties",
          ontologyId,
          mapped.classes().size(),
          mapped.hiddenTables(),
          mapped.hiddenClasses(),
          mapped.hiddenProperties());
      return mapped;
    }
  }

  private EntityReference ontology(final Access access, final UUID ontologyId) {
    return ((Ontology)
            catalog.authorized(access, Entity.ONTOLOGY, ontologyId, MetadataOperation.VIEW_BASIC))
        .getEntityReference();
  }

  private OntologyVersion draft(final Access access, final EntityReference ontology) {
    draftGate.require(access.securityContext(), ontology.getId());
    return OntologyVersion.draft(dao, ontology);
  }

  private OntologyTableMapping mapped(
      final Access access, final UUID ontologyId, final OntologyVersion version) {
    final List<BindingRow> rows = rows(version, ontologyId);
    final TableViews tables = catalog.tableViews(access, tableIds(rows));
    final Set<UUID> bound =
        rows.stream()
            .filter(row -> tables.live().containsKey(row.assetId()))
            .map(BindingRow::conceptId)
            .collect(Collectors.toSet());
    final Map<UUID, OntologyConcept> classes =
        byId(version.classes(store, ontologyId, bound), OntologyConcept::getId);
    final Map<UUID, OntologyProperty> properties =
        byId(
            version.properties(store, ontologyId, propertyIds(rows, tables)),
            OntologyProperty::getId);
    return OntologyTableMappingRules.build(
        new Facts(
            version.read(),
            rows,
            tables.live(),
            tables.viewable(),
            classes,
            version.viewable(
                catalog, access, Entity.ONTOLOGY_CONCEPT, List.copyOf(classes.values())),
            properties,
            version.viewable(
                catalog, access, Entity.ONTOLOGY_PROPERTY, List.copyOf(properties.values())),
            parents(version, ontologyId, classes, properties)));
  }

  /**
   * The table rows of the classes that bind tables. A class set that moves while the rows are read
   * is read again, as a binding revision that moves is, so the rows and the set are one state.
   */
  private List<BindingRow> rows(final OntologyVersion version, final UUID ontologyId) {
    for (int attempt = 0; attempt < OntologyMappingReader.BINDING_READ_ATTEMPTS; attempt++) {
      final Set<UUID> candidates = version.boundClassIds(store, ontologyId);
      final List<BindingRow> rows =
          mapping.between(candidates, CHANGED, revisions -> store.allTableRows(candidates));
      if (version.fixedClassSet() || candidates.equals(version.boundClassIds(store, ontologyId))) {
        return rows;
      }
    }
    throw conflict(CHANGED);
  }

  /** The tables that the rows bind and that their columns join. */
  private static Set<UUID> tableIds(final List<BindingRow> rows) {
    final Set<UUID> ids = new HashSet<>();
    for (final BindingRow row : rows) {
      ids.add(row.assetId());
      listOrEmpty(row.columns()).stream()
          .filter(column -> column.getJoin() != null)
          .forEach(column -> ids.add(column.getJoin().getTargetAssetId()));
    }
    return ids;
  }

  private static Set<UUID> propertyIds(final List<BindingRow> rows, final TableViews tables) {
    return rows.stream()
        .filter(row -> tables.live().containsKey(row.assetId()))
        .flatMap(row -> listOrEmpty(row.columns()).stream())
        .map(OntologyColumnBinding::getPropertyId)
        .collect(Collectors.toSet());
  }

  /** The class hierarchy, read only when a relation of the mapping declares a range. */
  private Map<String, Set<String>> parents(
      final OntologyVersion version,
      final UUID ontologyId,
      final Map<UUID, OntologyConcept> classes,
      final Map<UUID, OntologyProperty> properties) {
    final boolean ranged =
        properties.values().stream()
            .anyMatch(
                property ->
                    property.getKind() == OntologyPropertyKind.OBJECT
                        && !listOrEmpty(property.getRange()).isEmpty());
    if (!ranged) {
      return Map.of();
    }
    return version.namedParents(
        store,
        ontologyId,
        classes.values().stream().map(type -> type.getIri().toString()).toList());
  }

  private static <T extends OntologyDefinition> Map<UUID, T> byId(
      final List<T> definitions, final Function<T, UUID> id) {
    return definitions.stream()
        .collect(Collectors.toMap(id, Function.identity(), (first, second) -> first));
  }
}
