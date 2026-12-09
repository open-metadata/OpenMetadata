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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.OntologyAggregateStatementRequest;
import org.openmetadata.schema.api.data.OntologyCheckedShape;
import org.openmetadata.schema.api.data.OntologyExpandStatementRequest;
import org.openmetadata.schema.api.data.OntologyFindStatementRequest;
import org.openmetadata.schema.api.data.OntologyOpenStatementRequest;
import org.openmetadata.schema.api.data.OntologyShapeChecks;
import org.openmetadata.schema.api.data.OntologyStatementBindingRevision;
import org.openmetadata.schema.api.data.OntologyStatementDirection;
import org.openmetadata.schema.api.data.OntologyStatementEngineFamily;
import org.openmetadata.schema.api.data.OntologyStatementKind;
import org.openmetadata.schema.api.data.OntologyStatementMeasure;
import org.openmetadata.schema.api.data.OntologyStatementPlan;
import org.openmetadata.schema.api.data.OntologyStatementRelation;
import org.openmetadata.schema.api.data.OntologyStatementVersion;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyReleaseMember.MemberKind;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.EntityNotFoundException;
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
import org.openmetadata.service.ontology.OntologyRelationPath.End;
import org.openmetadata.service.ontology.OntologyRelationPath.Ends;
import org.openmetadata.service.ontology.OntologyRelationPath.Held;
import org.openmetadata.service.ontology.OntologyShapeCheckReader.Asked;
import org.openmetadata.service.ontology.OntologyShapeCheckReader.Read;
import org.openmetadata.service.ontology.OntologyVersion.Wanted;
import org.openmetadata.service.ontology.sql.FinishedStatement;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.util.FreshReadScope;

/**
 * Answers the four statements about the records of a class: find, open, expand and aggregate
 * (ADR:2026-11-22-record-statements-start-from-the-identity-table). Each answer is one SELECT with
 * a column plan. A call reads the ontology, the bindings and the catalog. It writes nothing and
 * runs nothing.
 *
 * <p>A call makes a fixed number of batched reads whatever the class binds: the class and the
 * relation, the binding rows between two revision reads, the tables twice (which exist, then the
 * ones the reader may view), the bound properties, and the release members when it reads a
 * release.
 *
 * <p>It also says how the shapes that target a class are checked on the tables the class binds
 * (ADR:2026-11-23-a-shape-check-is-exact-or-it-is-not-offered), from the same class and version.
 */
public final class OntologyStatementService {
  private static final String CLASS = "Class";
  private static final String RELATION = "Relation";
  private static final String MEASURE_OF_A_RELATION =
      "A measure belongs to a relation. A count of the class takes no measure";
  private static final String RELATION_OR_COUNT =
      "An aggregate over a relation takes the relation and the direction together. A count of the"
          + " class takes neither, and no related class";

  /** Refuses with a 403 a caller who may not read the working draft of an ontology. */
  @FunctionalInterface
  public interface DraftGate {
    void require(SecurityContext context, UUID ontologyId);
  }

  private final OntologyConceptBindingStore store;
  private final CollectionDAO dao;
  private final OntologyBindingAccess catalog;
  private final OntologyMappingReader mapping;
  private final OntologyShapeCheckReader shapes;
  private final OntologyCheckProposals proposals;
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
    this.shapes = new OntologyShapeCheckReader(store, catalog);
    this.proposals = new OntologyCheckProposals(dao, catalog);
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

    End end() {
      return new End(id(), iri());
    }
  }

  /** The relation a request follows from its class. */
  private record Along(UUID relation, OntologyStatementDirection direction, UUID relatedClass) {
    boolean isForward() {
      return direction == OntologyStatementDirection.FORWARD;
    }
  }

  /** A relation path with the bindings it was built from. */
  private record Route(OntologyRelationPath path, Bindings bindings) {
    OntologyStatementRelation relation() {
      return new OntologyStatementRelation()
          .withPropertyIri(path.relation().getIri())
          .withDirection(path.direction())
          .withRelatedClassIri(path.related().iri());
    }

    List<OntologyStatementBindingRevision> revisions() {
      final Map<UUID, URI> classes = new LinkedHashMap<>();
      classes.put(path.start().id(), path.start().iri());
      classes.put(path.related().id(), path.related().iri());
      return OntologyStatementService.revisions(bindings, classes);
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
              OntologyConceptSqlGenerator.find(
                  type, asked.getMatchText(), OntologyStatementMasks.of(asked.getMask())))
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
              request.getKey(),
              OntologyStatementMasks.of(request.getMask()));
      return plan(OntologyStatementKind.OPEN, statement)
          .withVersion(subject.version().read())
          .withBindingRevisions(revisions(bindings, Map.of(subject.id(), subject.iri())));
    }
  }

  public OntologyStatementPlan expand(
      final Access access, final UUID classId, final OntologyExpandStatementRequest request) {
    try (final var ignored = FreshReadScope.enter()) {
      final Subject start = subject(access, classId, request.getVersion());
      final Route route =
          route(
              access,
              start,
              new Along(request.getRelation(), request.getDirection(), request.getRelatedClass()));
      return plan(
              OntologyStatementKind.EXPAND,
              OntologyConceptSqlGenerator.expand(
                  route.path(),
                  request.getKey(),
                  request.getAfter(),
                  OntologyStatementMasks.of(request.getMask())))
          .withRelation(route.relation())
          .withVersion(start.version().read())
          .withBindingRevisions(route.revisions());
    }
  }

  /**
   * The number of records of the class when the request names no relation. With a relation and a
   * direction, the records of the class that relate to the most records along it, or with the
   * measure {@code linkCount} the number of links of the relation.
   */
  public OntologyStatementPlan aggregate(
      final Access access, final UUID classId, final OntologyAggregateStatementRequest request) {
    final OntologyAggregateStatementRequest asked =
        request == null ? new OntologyAggregateStatementRequest() : request;
    final boolean overRelation = asked.getRelation() != null && asked.getDirection() != null;
    final boolean overClass =
        asked.getRelation() == null
            && asked.getDirection() == null
            && asked.getRelatedClass() == null;
    if (!overRelation && !overClass) {
      throw new BadRequestException(RELATION_OR_COUNT);
    }
    if (overClass && asked.getMeasure() != null) {
      throw new BadRequestException(MEASURE_OF_A_RELATION);
    }
    try (final var ignored = FreshReadScope.enter()) {
      final Subject subject = subject(access, classId, asked.getVersion());
      return overRelation ? top(access, subject, asked) : count(access, subject);
    }
  }

  /**
   * How each part of each constraint of the shapes that target the class is checked on the tables
   * the class binds. The answer creates no test and runs no statement.
   */
  public OntologyShapeChecks shapeChecks(
      final Access access, final UUID classId, final OntologyStatementVersion version) {
    try (final var ignored = FreshReadScope.enter()) {
      final Subject subject = subject(access, classId, version);
      final Read read =
          shapes.read(
              access,
              new Asked(subject.id(), subject.iri(), subject.ontologyId(), subject.version()));
      return new OntologyShapeChecks()
          .withConceptId(subject.id())
          .withClassIri(subject.iri())
          .withVersion(subject.version().read())
          .withShapes(marked(access, subject.id(), read));
    }
  }

  private List<OntologyCheckedShape> marked(
      final Access access, final UUID classId, final Read read) {
    final List<OntologyCheckedShape> answer =
        OntologyShapeCheckAnswer.shapes(read.facts(), read.shapes(), read.hidden());
    proposals.mark(access, classId, answer);
    return answer;
  }

  private OntologyStatementPlan count(final Access access, final Subject subject) {
    final Bindings bindings = mapping.bindings(List.of(subject.id()), List.of());
    final Tables tables = mapping.tables(access, bindings.rows());
    final MappedClass type =
        new MappedClass(subject.id(), subject.iri(), identity(subject, bindings, tables), Map.of());
    return plan(OntologyStatementKind.AGGREGATE, OntologyConceptSqlGenerator.count(type))
        .withVersion(subject.version().read())
        .withBindingRevisions(revisions(bindings, Map.of(subject.id(), subject.iri())));
  }

  private OntologyStatementPlan top(
      final Access access, final Subject start, final OntologyAggregateStatementRequest asked) {
    final Route route =
        route(
            access,
            start,
            new Along(asked.getRelation(), asked.getDirection(), asked.getRelatedClass()));
    final boolean links = asked.getMeasure() == OntologyStatementMeasure.LINK_COUNT;
    return plan(
            OntologyStatementKind.AGGREGATE,
            links
                ? OntologyConceptSqlGenerator.links(route.path())
                : OntologyConceptSqlGenerator.top(route.path()))
        .withRelation(route.relation())
        .withMeasure(
            links ? OntologyStatementMeasure.LINK_COUNT : OntologyStatementMeasure.TOP_RECORDS)
        .withVersion(start.version().read())
        .withBindingRevisions(route.revisions());
  }

  private Subject subject(
      final Access access, final UUID classId, final OntologyStatementVersion asked) {
    return asked == OntologyStatementVersion.DRAFT
        ? draftSubject(access, classId)
        : releaseSubject(access, classId);
  }

  private Subject draftSubject(final Access access, final UUID classId) {
    final OntologyConcept working = viewed(access, Entity.ONTOLOGY_CONCEPT, classId);
    store.requireLiveOntology(working);
    draftGate.require(access.securityContext(), working.getOntology().getId());
    return new Subject(
        working, working.getOntology(), OntologyVersion.draft(dao, working.getOntology()));
  }

  /**
   * The class as the active release declares it. The working row, deleted or not, only says which
   * ontology the class belongs to, so the release answers as it was released whatever the draft
   * lost since.
   */
  private Subject releaseSubject(final Access access, final UUID classId) {
    final OntologyConcept row =
        (OntologyConcept) catalog.working(access, Entity.ONTOLOGY_CONCEPT, classId);
    store.requireLiveOntology(row);
    final OntologyVersion version = activeRelease(access, row);
    final OntologyConcept declared =
        (OntologyConcept)
            version.declared(
                catalog,
                access,
                new Wanted(
                    Entity.ONTOLOGY_CONCEPT,
                    MemberKind.CONCEPT,
                    CLASS,
                    row.getOntology().getId(),
                    other -> new IllegalStateException("A class belongs to its own ontology")),
                classId);
    return new Subject(declared, row.getOntology(), version);
  }

  /**
   * The active release of the ontology of {@code row}. An ontology with none is a 404 for a reader
   * who may view the class, and the refusal of the right comes first for one who may not.
   */
  private OntologyVersion activeRelease(final Access access, final OntologyConcept row) {
    try {
      return OntologyVersion.release(dao, row.getOntology());
    } catch (final EntityNotFoundException noRelease) {
      catalog.authorizedWorking(
          access, Entity.ONTOLOGY_CONCEPT, row.getId(), MetadataOperation.VIEW_BASIC);
      throw noRelease;
    }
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
   * The path of a relation between the identity tables of two classes. The class that binds the
   * relation stores the join, on its identity table or on a contributing table that links the two
   * classes, and only a confirmed join is followed.
   */
  private Route route(final Access access, final Subject start, final Along along) {
    final OntologyProperty relation = relation(access, start, along.relation());
    final Subject related =
        new Subject(
            relatedClass(access, start, relation, along), start.ontology(), start.version());
    final Subject subject = along.isForward() ? start : related;
    final Subject object = along.isForward() ? related : start;
    final Bindings bindings =
        mapping.bindings(
            Stream.of(start.id(), related.id()).distinct().toList(), List.of(subject.id()));
    final Tables tables = mapping.tables(access, bindings.rows());
    final MappedTable startTable = identity(start, bindings, tables);
    final MappedTable relatedTable = identity(related, bindings, tables);
    final Held held =
        OntologyMappingReader.join(
            new Ends(relation.getId(), relation.getIri(), subject.end(), object.end()),
            bindings,
            tables);
    final Map<UUID, OntologyProperty> properties =
        properties(access, start.version(), List.of(startTable.row(), relatedTable.row()));
    return new Route(
        OntologyRelationPath.of(
            relation,
            along.direction(),
            new MappedClass(start.id(), start.iri(), startTable, properties),
            new MappedClass(related.id(), related.iri(), relatedTable, properties),
            held),
        bindings);
  }

  private OntologyProperty relation(
      final Access access, final Subject start, final UUID relationId) {
    final OntologyProperty declared =
        (OntologyProperty)
            start
                .version()
                .declared(
                    catalog,
                    access,
                    new Wanted(
                        Entity.ONTOLOGY_PROPERTY,
                        MemberKind.PROPERTY,
                        RELATION,
                        start.ontologyId(),
                        other -> notAnObjectProperty(((OntologyProperty) other).getIri(), start)),
                    relationId);
    if (declared.getKind() != OntologyPropertyKind.OBJECT) {
      throw notAnObjectProperty(declared.getIri(), start);
    }
    return declared;
  }

  private static BadRequestException notAnObjectProperty(final URI iri, final Subject start) {
    return new BadRequestException(
        String.format(
            "Relation %s is not an object property of the ontology of class %s", iri, start.iri()));
  }

  private OntologyConcept relatedClass(
      final Access access,
      final Subject start,
      final OntologyProperty relation,
      final Along along) {
    final UUID id =
        along.relatedClass() == null ? namedClass(start, relation, along) : along.relatedClass();
    return (OntologyConcept)
        start
            .version()
            .declared(
                catalog,
                access,
                new Wanted(
                    Entity.ONTOLOGY_CONCEPT,
                    MemberKind.CONCEPT,
                    CLASS,
                    start.ontologyId(),
                    other ->
                        new BadRequestException(
                            String.format(
                                "Class %s is not a class of the ontology of class %s",
                                ((OntologyConcept) other).getIri(), start.iri()))),
                id);
  }

  /** The one class a relation names at its far end: its range forward, its domain going back. */
  private UUID namedClass(final Subject start, final OntologyProperty relation, final Along along) {
    final List<URI> named =
        listOrEmpty(along.isForward() ? relation.getRange() : relation.getDomain());
    if (named.size() != 1) {
      throw new BadRequestException(
          String.format(
              "Relation %s names %d classes in its %s, so the request must name the related class",
              relation.getIri(), named.size(), along.isForward() ? "range" : "domain"));
    }
    return start
        .version()
        .classNamed(store, start.ontologyId(), named)
        .orElseThrow(
            () ->
                EntityNotFoundException.byMessage(
                    String.format(
                        "Class %s is not a class of ontology %s",
                        named.getFirst(), start.ontology().getFullyQualifiedName())));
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
    return version.viewableProperties(catalog, access, ids);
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
        .withExtraRow(statement.extraRow())
        .withOrderedBy(statement.orderedBy());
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
