package org.openmetadata.service.jdbi3;

import static org.openmetadata.service.jdbi3.locator.ConnectionType.MYSQL;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.POSTGRES;

import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.customizer.BindMethods;
import org.jdbi.v3.sqlobject.customizer.Define;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.OntologyReference;
import org.openmetadata.schema.type.OntologyReferenceRole;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlQuery;
import org.openmetadata.service.util.jdbi.BindUUID;

public interface OntologyReferenceDAO {
  String TARGET = " FROM ontology_reference WHERE ontologyId = :ontologyId AND iriHash = :iriHash ";
  String AFTER =
      " AND (sourceType > :afterType OR (sourceType = :afterType AND "
          + "(sourceId > :afterId OR (sourceId = :afterId AND role > :afterRole)))) "
          + "ORDER BY sourceType, sourceId, role LIMIT :limit";

  record AxiomPosition(String name, String id) {
    public static final AxiomPosition FIRST = new AxiomPosition("", "");

    public boolean hasAfter() {
      return !id.isEmpty();
    }
  }

  record EdgeAxiomRow(String name, UUID id, String json) {
    public AxiomPosition position() {
      return new AxiomPosition(name, id.toString());
    }
  }

  @SqlUpdate(
      "INSERT INTO ontology_reference (ontologyId, sourceType, sourceId, role, iri, iriHash) "
          + "VALUES (:ontologyId, :sourceType, :sourceId, :role, :iri, :iriHash)")
  void insert(
      @BindUUID("ontologyId") UUID ontologyId,
      @Bind("sourceType") String sourceType,
      @BindUUID("sourceId") UUID sourceId,
      @Bind("role") String role,
      @Bind("iri") String iri,
      @Bind("iriHash") String iriHash);

  default void insert(OntologyReference reference, String iriHash) {
    insert(
        reference.getOntologyId(),
        reference.getSource().getType(),
        reference.getSource().getId(),
        reference.getRole().value(),
        reference.getIri().toString(),
        iriHash);
  }

  @SqlUpdate(
      "DELETE FROM ontology_reference WHERE sourceType = :sourceType AND sourceId = :sourceId")
  void delete(@Bind("sourceType") String sourceType, @BindUUID("sourceId") UUID sourceId);

  @ConnectionAwareSqlQuery(
      value = "SELECT *" + TARGET + "AND BINARY iri = BINARY :iri" + AFTER,
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value = "SELECT *" + TARGET + "AND iri = :iri" + AFTER,
      connectionType = POSTGRES)
  @RegisterRowMapper(ReferenceMapper.class)
  List<OntologyReference> list(
      @BindUUID("ontologyId") UUID ontologyId,
      @Bind("iriHash") String iriHash,
      @Bind("iri") String iri,
      @Bind("afterType") String afterType,
      @Bind("afterId") String afterId,
      @Bind("afterRole") String afterRole,
      @Bind("limit") int limit);

  @ConnectionAwareSqlQuery(
      value = "SELECT COUNT(*)" + TARGET + "AND BINARY iri = BINARY :iri",
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value = "SELECT COUNT(*)" + TARGET + "AND iri = :iri",
      connectionType = POSTGRES)
  int count(
      @BindUUID("ontologyId") UUID ontologyId,
      @Bind("iriHash") String iriHash,
      @Bind("iri") String iri);

  @SqlQuery(
      "SELECT * FROM ontology_reference WHERE ontologyId = :ontologyId AND iriHash IN (<iriHashes>) "
          + "ORDER BY sourceType, sourceId, role LIMIT :limit")
  @RegisterRowMapper(ReferenceMapper.class)
  List<OntologyReference> referencingForUpdate(
      @BindUUID("ontologyId") UUID ontologyId,
      @BindList("iriHashes") List<String> iriHashes,
      @Bind("limit") int limit);

  String REF_MYSQL = "FROM ontology_reference r FORCE INDEX (ontology_reference_target_index) ";
  String SIBLINGS_SELECT = "SELECT p.json ";
  String SIBLINGS_FROM_PG = "FROM ontology_property_entity p JOIN ontology_reference r ";
  String SIBLINGS_FROM_MYSQL = REF_MYSQL + "STRAIGHT_JOIN ontology_property_entity p ";
  String SIBLINGS_JOIN_ON =
      "ON r.sourceId = p.id AND r.ontologyId = p.ontologyId "
          + "WHERE p.ontologyId = :ontologyId AND p.deleted = FALSE AND ";
  String SIBLINGS_WHERE =
      " AND r.sourceType = 'ontologyProperty' AND r.role = 'DOMAIN' AND r.iriHash IN (<iriHashes>) "
          + "ORDER BY p.id LIMIT :limit";

  /**
   * The undeleted properties flagged as a display name whose domain includes one of the classes,
   * in one read, whatever else references those classes. A property with several matching domain
   * classes comes back once per match, and the caller drops the repeats.
   */
  // Two pins keep the read inside the ontology's rows on MySQL: the target index starts with
  // ontologyId and STRAIGHT_JOIN drives from ontology_reference so MySQL does not scan every
  // ontology's entity table. Callers run at READ COMMITTED under the ontology_state lock, so
  // plain SELECTs read the latest committed rows without secondary-index gap locks.
  @ConnectionAwareSqlQuery(
      value =
          SIBLINGS_SELECT
              + SIBLINGS_FROM_MYSQL
              + SIBLINGS_JOIN_ON
              + "JSON_UNQUOTE(JSON_EXTRACT(p.json, '$.isDisplayName')) = 'true'"
              + SIBLINGS_WHERE,
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          SIBLINGS_SELECT
              + SIBLINGS_FROM_PG
              + SIBLINGS_JOIN_ON
              + "p.json ->> 'isDisplayName' = 'true'"
              + SIBLINGS_WHERE,
      connectionType = POSTGRES)
  List<String> displayNameSiblings(
      @BindUUID("ontologyId") UUID ontologyId,
      @BindList("iriHashes") List<String> iriHashes,
      @Bind("limit") int limit);

  String SHAPES_NAMING_TAIL =
      "ON r.sourceId = s.id AND r.ontologyId = s.ontologyId "
          + "WHERE r.ontologyId = :ontologyId AND s.ontologyId = :ontologyId AND s.deleted = FALSE "
          + "AND r.sourceType = 'ontologyShape' AND r.iriHash = :iriHash "
          + "ORDER BY s.name, s.id LIMIT :limit <locking>";

  @ConnectionAwareSqlQuery(
      value =
          "SELECT s.name "
              + REF_MYSQL
              + "STRAIGHT_JOIN ontology_shape_entity s "
              + SHAPES_NAMING_TAIL,
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT s.name FROM ontology_shape_entity s JOIN ontology_reference r "
              + SHAPES_NAMING_TAIL,
      connectionType = POSTGRES)
  List<String> shapesNaming(
      @BindUUID("ontologyId") UUID ontologyId,
      @Bind("iriHash") String iriHash,
      @Bind("limit") int limit,
      @Define("locking") String locking);

  @SqlQuery(
      "SELECT s.json FROM ontology_shape_entity s JOIN ontology_reference r "
          + "ON r.sourceId = s.id AND r.ontologyId = s.ontologyId "
          + "WHERE s.ontologyId = :ontologyId AND s.deleted = FALSE "
          + "AND r.sourceType = 'ontologyShape' AND r.role = 'CLASS_EXPRESSION' "
          + "AND r.iriHash = :iriHash ORDER BY s.name, s.id LIMIT :limit")
  List<String> shapesNamingClass(
      @BindUUID("ontologyId") UUID ontologyId,
      @Bind("iriHash") String iriHash,
      @Bind("limit") int limit);

  String AXIOMS_MYSQL_FROM =
      "SELECT a.json " + REF_MYSQL + "STRAIGHT_JOIN ontology_axiom_entity a ";
  String AXIOMS_PG_FROM = "SELECT a.json FROM ontology_axiom_entity a JOIN ontology_reference r ";
  String AXIOMS_JOIN_ON =
      "ON r.sourceId = a.id AND r.ontologyId = a.ontologyId "
          + "WHERE r.ontologyId = :ontologyId AND a.ontologyId = :ontologyId AND a.deleted = FALSE ";
  String AXIOMS_SUBJECT_TAIL =
      "AND r.sourceType = 'ontologyAxiom' AND r.role = 'AXIOM_SUBJECT' AND r.iriHash IN (<iriHashes>) "
          + "ORDER BY a.name, a.id LIMIT :limit <locking>";

  @ConnectionAwareSqlQuery(
      value =
          AXIOMS_MYSQL_FROM
              + AXIOMS_JOIN_ON
              + "AND a.axiomType = 'SUBCLASS_OF' "
              + AXIOMS_SUBJECT_TAIL,
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          AXIOMS_PG_FROM
              + AXIOMS_JOIN_ON
              + "AND a.axiomType = 'SUBCLASS_OF' "
              + AXIOMS_SUBJECT_TAIL,
      connectionType = POSTGRES)
  List<String> ancestors(
      @BindUUID("ontologyId") UUID ontologyId,
      @BindList("iriHashes") List<String> iriHashes,
      @Bind("limit") int limit,
      @Define("locking") String locking);

  @ConnectionAwareSqlQuery(
      value =
          AXIOMS_MYSQL_FROM
              + AXIOMS_JOIN_ON
              + "AND a.axiomType = 'DISJOINT_WITH' "
              + AXIOMS_SUBJECT_TAIL,
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          AXIOMS_PG_FROM
              + AXIOMS_JOIN_ON
              + "AND a.axiomType = 'DISJOINT_WITH' "
              + AXIOMS_SUBJECT_TAIL,
      connectionType = POSTGRES)
  List<String> disjointAxioms(
      @BindUUID("ontologyId") UUID ontologyId,
      @BindList("iriHashes") List<String> iriHashes,
      @Bind("limit") int limit,
      @Define("locking") String locking);

  @ConnectionAwareSqlQuery(
      value = AXIOMS_MYSQL_FROM + AXIOMS_JOIN_ON + AXIOMS_SUBJECT_TAIL,
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value = AXIOMS_PG_FROM + AXIOMS_JOIN_ON + AXIOMS_SUBJECT_TAIL,
      connectionType = POSTGRES)
  List<String> axiomsOfSubjects(
      @BindUUID("ontologyId") UUID ontologyId,
      @BindList("iriHashes") List<String> iriHashes,
      @Bind("limit") int limit,
      @Define("locking") String locking);

  String INCOMING_INVERSES_TAIL =
      "ON r.sourceId = p.id AND r.ontologyId = p.ontologyId "
          + "WHERE r.ontologyId = :ontologyId AND p.ontologyId = :ontologyId AND p.deleted = FALSE "
          + "AND r.sourceType = 'ontologyProperty' AND r.role = 'INVERSE' AND r.iriHash IN (<iriHashes>) "
          + "ORDER BY p.name, p.id LIMIT :limit <locking>";

  @ConnectionAwareSqlQuery(
      value =
          "SELECT p.json "
              + REF_MYSQL
              + "STRAIGHT_JOIN ontology_property_entity p "
              + INCOMING_INVERSES_TAIL,
      connectionType = MYSQL)
  @ConnectionAwareSqlQuery(
      value =
          "SELECT p.json FROM ontology_property_entity p JOIN ontology_reference r "
              + INCOMING_INVERSES_TAIL,
      connectionType = POSTGRES)
  List<String> incomingInverses(
      @BindUUID("ontologyId") UUID ontologyId,
      @BindList("iriHashes") List<String> iriHashes,
      @Bind("limit") int limit,
      @Define("locking") String locking);

  @SqlQuery(
      "SELECT a.json FROM ontology_axiom_entity a WHERE a.ontologyId IN (<ontologyIds>) "
          + "AND a.deleted = FALSE AND a.axiomType = 'SUBCLASS_OF' AND EXISTS "
          + "(SELECT 1 FROM ontology_reference r WHERE r.sourceId = a.id "
          + "AND r.sourceType = 'ontologyAxiom' AND r.role = :role AND r.iriHash IN (<iriHashes>)) "
          + "ORDER BY a.name, a.id LIMIT :limit")
  List<String> listHierarchyAxioms(
      @BindList("ontologyIds") List<String> ontologyIds,
      @BindList("iriHashes") List<String> iriHashes,
      @Bind("role") String role,
      @Bind("limit") int limit);

  String PROPERTY_EDGE_AXIOMS =
      "SELECT a.name, a.id, a.json FROM ontology_axiom_entity a WHERE a.ontologyId = :ontologyId "
          + "AND a.deleted = FALSE AND a.axiomType IN "
          + "('SUBCLASS_OF', 'EQUIVALENT_CLASS', 'OBJECT_PROPERTY_ASSERTION') AND EXISTS "
          + "(SELECT 1 FROM ontology_reference r WHERE r.sourceId = a.id "
          + "AND r.ontologyId = a.ontologyId AND r.sourceType = 'ontologyAxiom' "
          + "AND r.role = 'AXIOM_SUBJECT' AND r.iriHash IN (<iriHashes>)) ";

  @SqlQuery(
      PROPERTY_EDGE_AXIOMS
          + "AND (:after.hasAfter = FALSE OR a.name > :after.name "
          + "OR (a.name = :after.name AND (a.id > :after.id OR (:inclusive = TRUE AND a.id = :after.id)))) "
          + "ORDER BY a.name, a.id LIMIT :limit")
  @RegisterRowMapper(EdgeAxiomRowMapper.class)
  List<EdgeAxiomRow> listPropertyEdgeAxioms(
      @BindUUID("ontologyId") UUID ontologyId,
      @BindList("iriHashes") List<String> iriHashes,
      @BindMethods("after") AxiomPosition after,
      @Bind("limit") int limit,
      @Bind("inclusive") boolean inclusive);

  default List<EdgeAxiomRow> listPropertyEdgeAxioms(
      UUID ontologyId, List<String> iriHashes, AxiomPosition after, int limit) {
    return listPropertyEdgeAxioms(ontologyId, iriHashes, after, limit, false);
  }

  @SqlQuery(PROPERTY_EDGE_AXIOMS + "AND a.id = :id LIMIT 1")
  @RegisterRowMapper(EdgeAxiomRowMapper.class)
  EdgeAxiomRow findPropertyEdgeAxiomPosition(
      @BindUUID("ontologyId") UUID ontologyId,
      @BindList("iriHashes") List<String> iriHashes,
      @BindUUID("id") UUID id);

  class EdgeAxiomRowMapper implements RowMapper<EdgeAxiomRow> {
    @Override
    public EdgeAxiomRow map(final ResultSet rows, final StatementContext context)
        throws SQLException {
      return new EdgeAxiomRow(
          rows.getString("name"), UUID.fromString(rows.getString("id")), rows.getString("json"));
    }
  }

  class ReferenceMapper implements RowMapper<OntologyReference> {
    @Override
    public OntologyReference map(final ResultSet rows, final StatementContext context)
        throws SQLException {
      return new OntologyReference()
          .withOntologyId(UUID.fromString(rows.getString("ontologyId")))
          .withSource(
              new EntityReference()
                  .withType(rows.getString("sourceType"))
                  .withId(UUID.fromString(rows.getString("sourceId"))))
          .withRole(OntologyReferenceRole.fromValue(rows.getString("role")))
          .withIri(URI.create(rows.getString("iri")));
    }
  }
}
