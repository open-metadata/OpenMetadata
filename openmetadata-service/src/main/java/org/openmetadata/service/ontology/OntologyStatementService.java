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

import jakarta.ws.rs.core.SecurityContext;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.OntologyFindStatementRequest;
import org.openmetadata.schema.api.data.OntologyOpenStatementRequest;
import org.openmetadata.schema.api.data.OntologyStatementBindingRevision;
import org.openmetadata.schema.api.data.OntologyStatementEngineFamily;
import org.openmetadata.schema.api.data.OntologyStatementKind;
import org.openmetadata.schema.api.data.OntologyStatementPlan;
import org.openmetadata.schema.api.data.OntologyStatementVersion;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.RecordStatement;
import org.openmetadata.service.ontology.OntologyMappingReader.Bindings;
import org.openmetadata.service.ontology.OntologyMappingReader.Tables;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedClass;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedTable;
import org.openmetadata.service.ontology.sql.FinishedStatement;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.util.FreshReadScope;

/**
 * Answers two statements about the records of a class: find and open
 * (ADR:2026-11-22-record-statements-start-from-the-identity-table). Each answer is one SELECT with
 * a column plan. A call reads the ontology, the bindings and the catalog. It writes nothing and
 * runs nothing.
 *
 * <p>A call makes a fixed number of batched reads whatever the class binds: the class, the binding
 * rows between two revision reads, the tables twice (which exist, then the ones the reader may
 * view), the bound properties, and the release members when it reads a release.
 */
public final class OntologyStatementService {
  /** Refuses with a 403 a caller who may not read the working draft of an ontology. */
  @FunctionalInterface
  public interface DraftGate {
    void require(SecurityContext context, UUID ontologyId);
  }

  private final OntologyConceptBindingStore store;
  private final CollectionDAO dao;
  private final OntologyBindingAccess catalog;
  private final OntologyMappingReader mapping;
  private final DraftGate draftGate;

  public OntologyStatementService(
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
   * The class a statement is about, as the version it reads declares it.
   *
   * @param ontology the ontology of the class, as its working row names it
   */
  private record Subject(OntologyConcept type, EntityReference ontology, OntologyVersion version) {
    UUID id() {
      return type.getId();
    }

    URI iri() {
      return type.getIri();
    }

    UUID ontologyId() {
      return ontology.getId();
    }
  }

  public OntologyStatementPlan find(
      final Access access, final UUID classId, final OntologyFindStatementRequest request) {
    final OntologyFindStatementRequest asked =
        request == null ? new OntologyFindStatementRequest() : request;
    try (final var ignored = FreshReadScope.enter()) {
      final Subject subject = subject(access, classId, asked.getVersion());
      final Bindings bindings = mapping.bindings(List.of(classId), List.of());
      final Tables tables = mapping.tables(access, bindings.rows());
      final MappedClass type =
          mapped(access, subject, identity(subject, bindings, tables), List.of());
      return plan(
              OntologyStatementKind.FIND,
              OntologyConceptSqlGenerator.find(type, asked.getMatchText()))
          .withVersion(subject.version().read())
          .withBindingRevisions(revisions(bindings, Map.of(subject.id(), subject.iri())));
    }
  }

  public OntologyStatementPlan open(
      final Access access, final UUID classId, final OntologyOpenStatementRequest request) {
    try (final var ignored = FreshReadScope.enter()) {
      final Subject subject = subject(access, classId, request.getVersion());
      final Bindings bindings = mapping.bindings(List.of(classId), List.of(classId));
      final Tables tables = mapping.tables(access, bindings.rows());
      final MappedTable identity = identity(subject, bindings, tables);
      final List<BindingRow> contributing =
          OntologyMappingReader.contributing(
                  subject.iri(), bindings.contributing().get(classId), tables)
              .stream()
              .filter(tables::shows)
              .toList();
      final RecordStatement statement =
          OntologyConceptSqlGenerator.open(
              mapped(access, subject, identity, contributing),
              contributing.stream().map(tables::mapped).toList(),
              request.getKey());
      return plan(OntologyStatementKind.OPEN, statement)
          .withVersion(subject.version().read())
          .withBindingRevisions(revisions(bindings, Map.of(subject.id(), subject.iri())));
    }
  }

  private Subject subject(
      final Access access, final UUID classId, final OntologyStatementVersion asked) {
    final OntologyConcept working = viewed(access, Entity.ONTOLOGY_CONCEPT, classId);
    store.requireLiveOntology(working);
    final OntologyVersion version;
    if (asked == OntologyStatementVersion.DRAFT) {
      draftGate.require(access.securityContext(), working.getOntology().getId());
      version = OntologyVersion.draft(dao, working.getOntology());
    } else {
      version = OntologyVersion.release(dao, working.getOntology());
    }
    return new Subject(version.type(working), working.getOntology(), version);
  }

  private static MappedTable identity(
      final Subject subject, final Bindings bindings, final Tables tables) {
    return OntologyMappingReader.identity(
        subject.iri(), bindings.identity().get(subject.id()), tables);
  }

  /** The class with the properties that the columns of its identity and other tables may name. */
  private MappedClass mapped(
      final Access access,
      final Subject subject,
      final MappedTable identity,
      final List<BindingRow> contributing) {
    final List<BindingRow> read = new ArrayList<>(List.of(identity.row()));
    read.addAll(contributing);
    return new MappedClass(
        subject.id(), subject.iri(), identity, properties(access, subject.version(), read));
  }

  /**
   * The properties that the rows bind, as the version declares them. A property the reader may
   * not view is left out, so no plan names it.
   */
  private Map<UUID, OntologyProperty> properties(
      final Access access, final OntologyVersion version, final List<BindingRow> rows) {
    final Set<UUID> ids =
        rows.stream()
            .flatMap(row -> listOrEmpty(row.columns()).stream())
            .map(OntologyColumnBinding::getPropertyId)
            .collect(Collectors.toSet());
    return version.properties(
        catalog.viewable(access, Entity.ONTOLOGY_PROPERTY, ids).values().stream()
            .map(OntologyProperty.class::cast)
            .toList());
  }

  @SuppressWarnings("unchecked")
  private <T extends EntityInterface<?>> T viewed(
      final Access access, final String type, final UUID id) {
    return (T) catalog.authorized(access, type, id, MetadataOperation.VIEW_BASIC);
  }

  private static OntologyStatementPlan plan(
      final OntologyStatementKind kind, final RecordStatement statement) {
    final FinishedStatement text = statement.family().finish(statement.text());
    final MappedTable first = statement.read().getFirst();
    return new OntologyStatementPlan()
        .withStatement(kind)
        .withSql(text.sql())
        .withEscapedSql(text.escapedSql())
        .withFamily(
            OntologyStatementEngineFamily.fromValue(
                statement.family().name().toLowerCase(Locale.ROOT)))
        .withDialect(statement.family().dialect())
        .withService(first.database().getFirst())
        .withServiceType(first.serviceType())
        .withTables(statement.read().stream().map(MappedTable::fullyQualifiedName).toList())
        .withColumns(statement.columns())
        .withRowCap(statement.rowCap())
        .withExtraRow(statement.extraRow());
  }

  private static List<OntologyStatementBindingRevision> revisions(
      final Bindings bindings, final Map<UUID, URI> classes) {
    return classes.entrySet().stream()
        .map(
            type ->
                new OntologyStatementBindingRevision()
                    .withConceptId(type.getKey())
                    .withClassIri(type.getValue())
                    .withRevision(bindings.revisions().get(type.getKey())))
        .toList();
  }
}
