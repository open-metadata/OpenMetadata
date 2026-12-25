package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.apache.commons.codec.digest.DigestUtils;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.entity.data.OntologyAxiom;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.OntologyShape;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.OntologyAssetBinding;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyConceptBindings;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipRecord;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingPosition;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.ConceptAssetCount;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.LiveAsset;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.StoredBinding;
import org.openmetadata.service.jdbi3.RdfInfraDAOs.OntologyMemberDAO;
import org.openmetadata.service.ontology.OntologyClassHierarchy;
import org.openmetadata.service.ontology.OntologyWriteClosureLimits;
import org.openmetadata.service.util.FreshReadScope;
import org.openmetadata.service.util.JsonStorageUtils;

/**
 * Operational catalog associations share the ontology lock without advancing semantic revisions.
 * Bindings are {@code ontology_concept_binding} rows; the per-concept revision stays in the {@code
 * ontology.conceptBindings} extension document and is compared under the ontology lock.
 */
public final class OntologyConceptBindingStore {
  public static final String EXTENSION = "ontology.conceptBindings";

  /**
   * Rows one internal scan reads per statement, for the data graph and for cleanup under the lock
   * (ADR:2026-10-19-native-concept-bindings-remain-operational-metadata).
   */
  public static final int SCAN_PAGE_SIZE = 500;

  /** How an ontology points at its mapping source database. */
  public static final Relationship MAPPING_SOURCE_RELATION = Relationship.MAPPED_TO;

  private static final String SCHEMA = "ontologyConceptBindings";
  private static final String FIRST_PAGE = "";
  // A deleted row and a live one can hold the same IRI, so more than one row per IRI is read.
  private static final int WORKING_ROWS_PER_IRI = 8;
  private static final int MAX_ANCESTORS = OntologyWriteClosureLimits.BINDING_ANCESTORS;
  private final CollectionDAO dao;
  private final Function<OntologyBindingAssetType, String> assetTables;

  /** Runs under the ontology lock and returns the revision to commit; the current one is a no-op. */
  @FunctionalInterface
  public interface Mutation {
    long apply(OntologyConcept concept, OntologyConceptBindingStore locked, long currentRevision);
  }

  /** @param assetTables the entity table that holds each bindable asset type */
  public OntologyConceptBindingStore(
      final CollectionDAO dao, final Function<OntologyBindingAssetType, String> assetTables) {
    this.dao = dao;
    this.assetTables = assetTables;
  }

  /** The production resolver; the one composition point that reads the entity registry. */
  public static Function<OntologyBindingAssetType, String> registeredAssetTables() {
    return type -> Entity.getEntityRepository(type.value()).getDao().getTableName();
  }

  public long revision(final UUID conceptId) {
    final String json = dao.entityExtensionDAO().getExtension(conceptId, EXTENSION);
    return json == null
        ? 0L
        : JsonUtils.readValue(json, OntologyConceptBindings.class).getRevision();
  }

  public Map<UUID, Long> revisions(final Collection<UUID> conceptIds) {
    final Map<UUID, Long> revisions = new HashMap<>();
    conceptIds.forEach(id -> revisions.put(id, 0L));
    if (!conceptIds.isEmpty()) {
      dao.entityExtensionDAO()
          .getExtensionBatch(conceptIds.stream().map(UUID::toString).toList(), EXTENSION)
          .forEach(
              extension ->
                  revisions.put(
                      extension.id(),
                      JsonUtils.readValue(extension.extensionJson(), OntologyConceptBindings.class)
                          .getRevision()));
    }
    return revisions;
  }

  public void requireLiveOntology(final OntologyConcept concept) {
    dao.ontologyEntityDAO().findEntityById(concept.getOntology().getId());
  }

  public BindingRow find(final UUID conceptId, final UUID assetId) {
    return dao.ontologyConceptBindingDAO().find(conceptId, assetId);
  }

  /** One page of an asset's bindings in concept id order, after the given concept. */
  public List<BindingRow> forAssetAfter(final UUID assetId, final UUID after, final int limit) {
    return dao.ontologyConceptBindingDAO()
        .listForAssetAfter(assetId, after == null ? FIRST_PAGE : after.toString(), limit);
  }

  /** The first {@code perAsset} bindings of each of these assets in concept id order. */
  public List<BindingRow> firstForAssets(final Collection<UUID> assetIds, final int perAsset) {
    return assetIds.isEmpty()
        ? List.of()
        : EntityDAO.queryInChunks(
            assetIds.stream().map(UUID::toString).distinct().toList(),
            chunk -> dao.ontologyConceptBindingDAO().listFirstForAssets(chunk, perAsset));
  }

  public List<BindingRow> page(final UUID conceptId, final UUID after, final int limit) {
    return dao.ontologyConceptBindingDAO()
        .listAfter(conceptId, after == null ? FIRST_PAGE : after.toString(), limit);
  }

  public List<BindingRow> page(
      final Collection<UUID> conceptIds, final BindingPosition after, final int limit) {
    return conceptIds.isEmpty()
        ? List.of()
        : dao.ontologyConceptBindingDAO()
            .listForConceptsAfter(
                conceptIds.stream().map(UUID::toString).toList(),
                after != null,
                after == null ? FIRST_PAGE : after.conceptId().toString(),
                after == null ? FIRST_PAGE : after.assetId().toString(),
                limit);
  }

  /** The live properties of one ontology declared with these IRIs, in one statement. */
  public List<OntologyProperty> liveProperties(final UUID ontologyId, final Collection<URI> iris) {
    return declared(dao.ontologyPropertyDAO(), ontologyId, iris);
  }

  /** All live object properties of one ontology, in name then id order. */
  public List<OntologyProperty> listObjectProperties(final UUID ontologyId) {
    final int pageSize = 200;
    final List<OntologyProperty> properties = new ArrayList<>();
    OntologyProperty last = null;
    List<OntologyProperty> page;
    do {
      page =
          dao
              .ontologyPropertyDAO()
              .listObjectProperties(
                  ontologyId,
                  last == null ? "" : last.getName(),
                  last == null ? "" : last.getId().toString(),
                  pageSize)
              .stream()
              .map(json -> JsonUtils.readValue(json, OntologyProperty.class))
              .toList();
      properties.addAll(page);
      last = page.isEmpty() ? null : page.getLast();
    } while (page.size() == pageSize);
    return properties;
  }

  /** The live concepts of one ontology declared with these IRIs, in one statement. */
  public List<OntologyConcept> liveConcepts(final UUID ontologyId, final Collection<URI> iris) {
    return declared(dao.ontologyConceptDAO(), ontologyId, iris);
  }

  private static <T extends OntologyDefinition> List<T> declared(
      final OntologyMemberDAO<T> members, final UUID ontologyId, final Collection<URI> iris) {
    return iris.isEmpty()
        ? List.of()
        : members
            .findDeclarations(
                members.getTableName(),
                ontologyId,
                iris.stream().map(iri -> DigestUtils.md5Hex(iri.toString())).toList(),
                iris.size(),
                "")
            .stream()
            .map(json -> JsonUtils.readValue(json, members.getEntityClass()))
            .toList();
  }

  /** The identity table rows of these concepts, whether or not their tables still exist. */
  public List<BindingRow> identityRows(final Collection<UUID> conceptIds) {
    return conceptIds.isEmpty()
        ? List.of()
        : EntityDAO.queryInChunks(
            conceptIds.stream().map(UUID::toString).distinct().toList(),
            chunk -> dao.ontologyConceptBindingDAO().listIdentityRows(chunk));
  }

  /** The first {@code limit} contributing table rows of one concept, in asset id order. */
  public List<BindingRow> contributingRows(final UUID conceptId, final int limit) {
    return dao.ontologyConceptBindingDAO().listContributingRows(conceptId, limit);
  }

  /**
   * The working rows of one ontology declared with these IRIs, soft-deleted ones included, in one
   * statement. A release answers for a class that was deleted from the draft after it was sealed.
   */
  public List<OntologyConcept> workingConcepts(final UUID ontologyId, final Collection<URI> iris) {
    return working(dao.ontologyConceptDAO(), ontologyId, iris);
  }

  /** The working property rows of one ontology, as {@link #workingConcepts} reads class rows. */
  public List<OntologyProperty> workingProperties(
      final UUID ontologyId, final Collection<URI> iris) {
    return working(dao.ontologyPropertyDAO(), ontologyId, iris);
  }

  private static <T extends OntologyDefinition> List<T> working(
      final OntologyMemberDAO<T> members, final UUID ontologyId, final Collection<URI> iris) {
    return iris.isEmpty()
        ? List.of()
        : members
            .findDeclarationsIncludingDeleted(
                members.getTableName(),
                ontologyId,
                iris.stream().map(iri -> DigestUtils.md5Hex(iri.toString())).toList(),
                WORKING_ROWS_PER_IRI * iris.size())
            .stream()
            .map(json -> JsonUtils.readValue(json, members.getEntityClass()))
            .toList();
  }

  /**
   * The live shapes of one ontology that name the class as their target or in a constraint, in
   * name order, in one statement.
   */
  public List<OntologyShape> shapesNamingClass(
      final UUID ontologyId, final URI classIri, final int limit) {
    return dao
        .ontologyReferenceDAO()
        .shapesNamingClass(ontologyId, DigestUtils.sha256Hex(classIri.toString()), limit)
        .stream()
        .map(json -> JsonUtils.readValue(json, OntologyShape.class))
        .toList();
  }

  /** The live properties with these ids, in one statement. */
  public List<OntologyProperty> liveProperties(final Collection<UUID> ids) {
    return ids.isEmpty()
        ? List.of()
        : dao.ontologyPropertyDAO().findEntitiesByIds(List.copyOf(ids), Include.NON_DELETED);
  }

  /**
   * Every table row of these concepts, whether or not the table exists, in one statement for each
   * chunk of ids. A concept's rows are never cut short.
   */
  public List<BindingRow> allTableRows(final Collection<UUID> conceptIds) {
    return conceptIds.isEmpty()
        ? List.of()
        : EntityDAO.queryInChunks(
            conceptIds.stream().map(UUID::toString).distinct().toList(),
            chunk ->
                dao.ontologyConceptBindingDAO()
                    .listFirstTablesForConcepts(chunk, Integer.MAX_VALUE));
  }

  /** The live classes with these ids, in one statement. */
  public List<OntologyConcept> liveConcepts(final Collection<UUID> ids) {
    return ids.isEmpty()
        ? List.of()
        : dao.ontologyConceptDAO().findEntitiesByIds(List.copyOf(ids), Include.NON_DELETED);
  }

  /** One page of an ontology's table rows in concept then asset id order, after a position. */
  public List<BindingRow> tableRows(
      final UUID ontologyId, final BindingPosition after, final int limit) {
    return dao.ontologyConceptBindingDAO()
        .listTablesForOntologyAfter(
            ontologyId,
            after != null,
            after == null ? FIRST_PAGE : after.conceptId().toString(),
            after == null ? FIRST_PAGE : after.assetId().toString(),
            limit);
  }

  /**
   * The database an ontology names as its mapping source, or null when it names none. A binding
   * write reads it under the ontology lock that a change of the mapping source also takes.
   */
  public UUID mappingSource(final UUID ontologyId) {
    return mappingSource(dao, ontologyId);
  }

  /** The stored mapping source of an ontology, read from its relationship row. */
  public static UUID mappingSource(final CollectionDAO dao, final UUID ontologyId) {
    return dao
        .relationshipDAO()
        .findTo(ontologyId, Entity.ONTOLOGY, MAPPING_SOURCE_RELATION.ordinal(), Entity.DATABASE)
        .stream()
        .map(EntityRelationshipRecord::getId)
        .findFirst()
        .orElse(null);
  }

  public List<BindingRow> firstTables(final Collection<UUID> conceptIds, final int perConcept) {
    return conceptIds.isEmpty()
        ? List.of()
        : dao.ontologyConceptBindingDAO()
            .listFirstTablesForConcepts(
                conceptIds.stream().map(UUID::toString).toList(), perConcept);
  }

  /**
   * The identity table row of each concept, when it has one, then its other table rows in asset id
   * order, up to {@code perConcept} rows in all. One statement reads up to {@link
   * #SCAN_PAGE_SIZE} rows, so the concepts go in groups that keep it there, and a page of
   * concepts is one statement.
   */
  public List<BindingRow> identityFirstTables(
      final Collection<UUID> conceptIds, final int perConcept) {
    return grouped(
        conceptIds,
        perConcept,
        dao.ontologyConceptBindingDAO()::listIdentityFirstTablesForConcepts);
  }

  /**
   * The identity table row of each concept, when it has one, then its contributing table rows in
   * asset id order, up to {@code perConcept} rows in all, grouped as {@link #identityFirstTables}.
   */
  public List<BindingRow> joinHolderTables(
      final Collection<UUID> conceptIds, final int perConcept) {
    return grouped(
        conceptIds, perConcept, dao.ontologyConceptBindingDAO()::listJoinHoldersForConcepts);
  }

  @FunctionalInterface
  private interface RankedRead {
    List<BindingRow> read(List<String> conceptIds, int perConcept, int limit);
  }

  private static List<BindingRow> grouped(
      final Collection<UUID> conceptIds, final int perConcept, final RankedRead read) {
    final List<String> ids = conceptIds.stream().map(UUID::toString).distinct().toList();
    final int group = Math.max(1, SCAN_PAGE_SIZE / perConcept);
    final List<BindingRow> rows = new ArrayList<>();
    for (int from = 0; from < ids.size(); from += group) {
      final List<String> chunk = ids.subList(from, Math.min(ids.size(), from + group));
      rows.addAll(read.read(chunk, perConcept, chunk.size() * perConcept));
    }
    return rows;
  }

  public List<ConceptAssetCount> boundConcepts(
      final UUID ontologyId, final int limit, final int offset) {
    return dao.ontologyConceptBindingDAO().listBoundConcepts(ontologyId, limit, offset);
  }

  public int countBoundConcepts(final UUID ontologyId) {
    return dao.ontologyConceptBindingDAO().countBoundConcepts(ontologyId);
  }

  /** The assets of {@code rows} that are not deleted, with their service type, one query per type. */
  public Map<UUID, LiveAsset> liveAssets(final List<BindingRow> rows) {
    final Map<UUID, LiveAsset> live = new HashMap<>();
    BindingRow.assetIdsByType(rows)
        .forEach(
            (type, ids) -> {
              final String table = assetTables.apply(type);
              EntityDAO.queryInChunks(
                      ids.stream().map(UUID::toString).distinct().toList(),
                      chunk -> dao.ontologyConceptBindingDAO().findLiveAssets(table, chunk))
                  .forEach(asset -> live.put(asset.id(), asset));
            });
    return live;
  }

  public long update(final OntologyConcept concept, final Mutation mutation) {
    return dao.inTransaction(
        transaction ->
            new OntologyConceptBindingStore(transaction, assetTables)
                .updateLocked(concept, mutation));
  }

  private long updateLocked(final OntologyConcept concept, final Mutation mutation) {
    final UUID ontologyId = concept.getOntology().getId();
    dao.ontologyStateDAO().initialize(ontologyId);
    dao.ontologyStateDAO().lock(ontologyId);
    try (final var ignored = FreshReadScope.enter()) {
      final var currentConcept = dao.ontologyConceptDAO().findEntityById(concept.getId());
      requireLiveOntology(currentConcept);
      final long current = revision(currentConcept.getId());
      final long next = mutation.apply(currentConcept, this, current);
      if (next != current) {
        dao.entityExtensionDAO()
            .insert(
                currentConcept.getId(),
                EXTENSION,
                SCHEMA,
                JsonUtils.pojoToJson(new OntologyConceptBindings().withRevision(next)));
      }
      return next;
    }
  }

  public void save(final UUID conceptId, final OntologyAssetBinding asset, final String fqnHash) {
    dao.ontologyConceptBindingDAO()
        .upsert(
            new StoredBinding(
                conceptId.toString(),
                asset.getAssetId().toString(),
                asset.getAssetType().value(),
                fqnHash,
                storedJson(listOrEmpty(asset.getColumns())),
                asset.getRole() == null ? null : asset.getRole().value(),
                nullOrEmpty(asset.getSubjectKey()) ? null : storedJson(asset.getSubjectKey()),
                asset.getRowFilter() == null ? null : storedJson(asset.getRowFilter())));
  }

  private static String storedJson(final Object value) {
    return JsonStorageUtils.sanitizeNulCharacters(JsonUtils.pojoToJson(value));
  }

  public void remove(final UUID conceptId, final UUID assetId) {
    dao.ontologyConceptBindingDAO().delete(conceptId, assetId);
  }

  public void remove(final UUID conceptId, final Collection<UUID> assetIds) {
    if (!assetIds.isEmpty()) {
      EntityDAO.updateInChunks(
          assetIds.stream().map(UUID::toString).distinct().toList(),
          chunk -> dao.ontologyConceptBindingDAO().deleteAssets(conceptId, chunk));
    }
  }

  public void deleteConcept(final UUID conceptId) {
    dao.ontologyConceptBindingDAO().deleteConcept(conceptId);
  }

  public Set<String> ancestors(final OntologyConcept concept) {
    final String start = concept.getIri().toString();
    final Set<String> reached =
        OntologyClassHierarchy.reachable(
            namedParentsAbove(concept.getOntology().getId(), Set.of(start)), Set.of(start));
    requireBound(reached.size());
    return reached;
  }

  /**
   * The named parents of every class that a walk up from {@code starts} reaches, by the IRI of the
   * class. One statement reads each level for the whole frontier, so the statements are one per
   * level whatever the number of starts, except that a first level longer than one IN list is read
   * in chunks, in the order of the starts. The walk is bound as a whole, chunks included, by the
   * classes it finds above the starts and by the axioms it reads. The starts themselves are not
   * counted.
   */
  public Map<String, Set<String>> namedParentsAbove(
      final UUID ontologyId, final Collection<String> starts) {
    final Map<String, Set<String>> parents = new HashMap<>();
    final Set<String> visited = new LinkedHashSet<>(starts);
    final int startCount = visited.size();
    Set<String> pending = new LinkedHashSet<>(visited);
    int traversed = 0;
    while (!pending.isEmpty()) {
      final var axioms =
          EntityDAO.queryInChunks(
              pending.stream().map(DigestUtils::sha256Hex).toList(),
              chunk ->
                  dao.ontologyReferenceDAO().ancestors(ontologyId, chunk, MAX_ANCESTORS + 1, ""));
      traversed += axioms.size();
      requireBound(Math.max(visited.size() - startCount, traversed));
      pending = levelAbove(axioms, pending, visited, parents);
      visited.addAll(pending);
    }
    return parents;
  }

  private static Set<String> levelAbove(
      final List<String> rows,
      final Set<String> pending,
      final Set<String> visited,
      final Map<String, Set<String>> parents) {
    final Set<String> result = new HashSet<>();
    for (final String json : rows) {
      final var axiom = JsonUtils.readValue(json, OntologyAxiom.class);
      final String subject = axiom.getSubjectIri().toString();
      if (pending.contains(subject)) {
        for (final URI parent : OntologyClassHierarchy.namedParents(axiom)) {
          parents.computeIfAbsent(subject, ignored -> new HashSet<>()).add(parent.toString());
          if (!visited.contains(parent.toString())) {
            result.add(parent.toString());
          }
        }
        requireBound(result.size());
      }
    }
    return result;
  }

  private static void requireBound(final int size) {
    if (size > MAX_ANCESTORS) {
      throw new BadRequestException("Binding property inheritance exceeds the 10000 axiom limit");
    }
  }
}
