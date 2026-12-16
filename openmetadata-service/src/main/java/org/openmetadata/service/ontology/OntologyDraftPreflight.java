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

import com.google.common.collect.Lists;
import jakarta.ws.rs.BadRequestException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.OntologyBindingChange;
import org.openmetadata.schema.type.OntologyChangeOperation;
import org.openmetadata.schema.type.OntologyChangeOperationType;
import org.openmetadata.schema.type.OntologyColumnBindingChange;
import org.openmetadata.schema.type.OntologyJoinChange;
import org.openmetadata.schema.type.OntologyJoinColumnPair;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.rdf.OwlEntityDeclarations;

/**
 * What the binding and shape operations of a draft must satisfy when the draft is saved: the class
 * and properties each one names exist in the ontology or are created by an earlier operation, and
 * the table and columns a binding names exist in the catalog. It reads stored state only and asks
 * nothing about the caller, whose rights are checked when the draft is applied.
 */
public final class OntologyDraftPreflight {
  private static final int DECLARATION_BATCH = 500;
  private static final String CLASS = "class";
  private static final String PROPERTY = "property";

  private final Declarations declarations;
  private final TableLoader tables;

  /** The subset of these IRIs that the live classes, or properties, of an ontology declare. */
  public interface Declarations {
    Set<String> classes(UUID ontologyId, Set<String> iris);

    Set<String> properties(UUID ontologyId, Set<String> iris);
  }

  /** The live table with its columns, or null when the catalog holds none with this id. */
  @FunctionalInterface
  public interface TableLoader {
    Table load(UUID id);
  }

  public OntologyDraftPreflight(final Declarations declarations, final TableLoader tables) {
    this.declarations = declarations;
    this.tables = tables;
  }

  /** Reads the ontology and the catalog as they are stored. */
  public static OntologyDraftPreflight production() {
    return new OntologyDraftPreflight(
        new StoredDeclarations(),
        id -> Entity.getEntityOrNull(Entity.TABLE, id, Entity.FIELD_COLUMNS, Include.NON_DELETED));
  }

  public void validate(final UUID ontologyId, final List<OntologyChangeOperation> operations) {
    requireDeclared(ontologyId, listOrEmpty(operations));
    final Map<UUID, Optional<Table>> loaded = new HashMap<>();
    listOrEmpty(operations).stream()
        .filter(OntologyBindingChanges::isBinding)
        .forEach(operation -> requireResolved(operation, loaded));
  }

  /** One class or property an operation needs before it can be applied. */
  private record Need(OntologyChangeOperation operation, String kind, String iri) {}

  /**
   * Walks the draft in order, so a need is met only by an operation that comes before it. What no
   * earlier operation creates is then looked up in the ontology, each kind in one read.
   */
  private void requireDeclared(
      final UUID ontologyId, final List<OntologyChangeOperation> operations) {
    final Map<String, Set<String>> created =
        Map.of(CLASS, new HashSet<>(), PROPERTY, new HashSet<>());
    final List<Need> pending = new ArrayList<>();
    for (final OntologyChangeOperation operation : operations) {
      needs(operation)
          .filter(need -> !created.get(need.kind()).contains(need.iri()))
          .forEach(pending::add);
      rememberCreated(operation, created);
    }
    final Map<String, Set<String>> declared =
        Map.of(
            CLASS, declarations.classes(ontologyId, iris(pending, CLASS)),
            PROPERTY, declarations.properties(ontologyId, iris(pending, PROPERTY)));
    pending.stream()
        .filter(need -> !declared.get(need.kind()).contains(need.iri()))
        .findFirst()
        .ifPresent(OntologyDraftPreflight::refuse);
  }

  private static void refuse(final Need need) {
    throw new BadRequestException(
        "Ontology operation '"
            + need.operation().getId()
            + "' needs the "
            + need.kind()
            + " "
            + need.iri()
            + ", which the ontology does not declare and no earlier operation creates");
  }

  private static Set<String> iris(final List<Need> needs, final String kind) {
    return needs.stream()
        .filter(need -> kind.equals(need.kind()))
        .map(Need::iri)
        .collect(Collectors.toSet());
  }

  /**
   * A binding is a row of its class, so that class is always needed. A shape may target a
   * vocabulary class, which no ontology declares, as any concept an operation lists may be one.
   */
  private static Stream<Need> needs(final OntologyChangeOperation operation) {
    final Stream<URI> listed = listOrEmpty(operation.getRequiresConceptIris()).stream();
    return switch (operation.getOperationType()) {
      case UPSERT_BINDING -> Stream.of(
              Stream.of(
                  new Need(operation, CLASS, operation.getBinding().getClassIri().toString())),
              declarable(operation, listed),
              OntologyBindingChanges.propertyIris(operation.getBinding()).stream()
                  .map(iri -> new Need(operation, PROPERTY, iri.toString())))
          .flatMap(Function.identity());
      case UPSERT_SHAPE -> declarable(
          operation, Stream.concat(Stream.of(operation.getShape().getTargetConcept()), listed));
      default -> Stream.empty();
    };
  }

  /** The classes among these that an ontology has to declare, as when a draft is applied. */
  private static Stream<Need> declarable(
      final OntologyChangeOperation operation, final Stream<URI> iris) {
    return iris.map(URI::toString)
        .filter(
            iri ->
                !OntologyClassHierarchy.isVocabularyClass(iri)
                    && !OwlEntityDeclarations.isDatatype(iri))
        .map(iri -> new Need(operation, CLASS, iri));
  }

  private static void rememberCreated(
      final OntologyChangeOperation operation, final Map<String, Set<String>> created) {
    if (operation.getOperationType() == OntologyChangeOperationType.UPSERT_CONCEPT
        && operation.getConcept() != null
        && operation.getConcept().getIri() != null) {
      created.get(CLASS).add(operation.getConcept().getIri().toString());
    }
    if (operation.getOperationType() == OntologyChangeOperationType.UPSERT_PROPERTY
        && operation.getProperty() != null
        && operation.getProperty().getIri() != null) {
      created.get(PROPERTY).add(operation.getProperty().getIri().toString());
    }
  }

  private void requireResolved(
      final OntologyChangeOperation operation, final Map<UUID, Optional<Table>> loaded) {
    final OntologyBindingChange change = operation.getBinding();
    final Table table = requireTable(operation, change.getTableId(), "table", loaded);
    ownColumns(change).forEach(path -> requireColumn(operation, table, path));
    for (final OntologyJoinChange join : joins(change)) {
      final Table target =
          requireTable(operation, join.getTargetAssetId(), "join target table", loaded);
      for (final OntologyJoinColumnPair pair : join.getOn()) {
        requireColumn(operation, table, pair.getChild());
        requireColumn(operation, target, pair.getParent());
      }
    }
  }

  /** The columns of the bound table that the binding names outside its joins. */
  private static List<List<String>> ownColumns(final OntologyBindingChange change) {
    final List<List<String>> paths = new ArrayList<>(listOrEmpty(change.getSubjectKey()));
    if (change.getRowFilter() != null) {
      paths.add(change.getRowFilter().getColumn());
    }
    listOrEmpty(change.getColumns()).stream()
        .map(OntologyColumnBindingChange::getColumnPath)
        .forEach(paths::add);
    return paths;
  }

  private static List<OntologyJoinChange> joins(final OntologyBindingChange change) {
    return listOrEmpty(change.getColumns()).stream()
        .map(OntologyColumnBindingChange::getJoin)
        .filter(Objects::nonNull)
        .toList();
  }

  private Table requireTable(
      final OntologyChangeOperation operation,
      final UUID id,
      final String role,
      final Map<UUID, Optional<Table>> loaded) {
    return loaded
        .computeIfAbsent(id, missing -> Optional.ofNullable(tables.load(missing)))
        .orElseThrow(
            () ->
                new BadRequestException(
                    "Ontology operation '"
                        + operation.getId()
                        + "' names the "
                        + role
                        + " "
                        + id
                        + ", which does not exist"));
  }

  private static void requireColumn(
      final OntologyChangeOperation operation, final Table table, final List<String> path) {
    if (OntologyBindingRules.resolveColumn(table, path) == null) {
      throw new BadRequestException(
          "Ontology operation '"
              + operation.getId()
              + "' names the column "
              + String.join(".", path)
              + ", which table "
              + table.getId()
              + " does not have");
    }
  }

  /** The declarations as the ontology stores them, read in batches the database accepts. */
  private static final class StoredDeclarations implements Declarations {
    @Override
    public Set<String> classes(final UUID ontologyId, final Set<String> iris) {
      return OntologyChangeApplicationService.declaredConcepts(ontologyId, iris);
    }

    @Override
    public Set<String> properties(final UUID ontologyId, final Set<String> iris) {
      final OntologyConceptBindingStore store =
          new OntologyConceptBindingStore(
              Entity.getCollectionDAO(), OntologyConceptBindingStore.registeredAssetTables());
      final Set<String> declared = new HashSet<>();
      Lists.partition(iris.stream().map(URI::create).toList(), DECLARATION_BATCH)
          .forEach(
              batch ->
                  store
                      .liveProperties(ontologyId, batch)
                      .forEach(property -> declared.add(property.getIri().toString())));
      return declared;
    }
  }
}
