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
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.jdbi3.OntologyConceptBindingStore.SCAN_PAGE_SIZE;

import jakarta.ws.rs.ServiceUnavailableException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.commons.codec.digest.DigestUtils;
import org.openmetadata.schema.api.data.NativeOntologyAssetCluster;
import org.openmetadata.schema.api.data.NativeOntologyClusterAsset;
import org.openmetadata.schema.api.data.NativeOntologyConceptEdge;
import org.openmetadata.schema.api.data.NativeOntologyDataGraph;
import org.openmetadata.schema.entity.data.OntologyAxiom;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.type.Edge;
import org.openmetadata.schema.type.EntityProfile;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.OntologyAxiomType;
import org.openmetadata.schema.type.OntologyConceptBindingsResponse;
import org.openmetadata.schema.type.OntologyExpression;
import org.openmetadata.schema.type.Paging;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingPosition;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.ConceptAssetCount;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.LiveAsset;
import org.openmetadata.service.jdbi3.OntologyConceptBindingStore;
import org.openmetadata.service.jdbi3.OntologyConceptRepository;
import org.openmetadata.service.jdbi3.OntologyReferenceDAO.AxiomPosition;
import org.openmetadata.service.jdbi3.OntologyReferenceDAO.EdgeAxiomRow;
import org.openmetadata.service.jdbi3.TimeSeriesDAOs.ProfilerDataTimeSeriesDAO;
import org.openmetadata.service.ontology.OntologyConceptBindingService.Access;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.RestUtil;

/**
 * One page of a native ontology's bound concepts, ranked by stored binding count, each with the
 * assets the caller may view. Concepts are joined by the object properties their axioms state and
 * returned assets by observed lineage. Lookups batch by entity type to avoid one read per binding.
 * Reads take no ontology lock.
 */
public final class NativeOntologyDataGraphService {
  private static final String PROPERTY_TABLE = "ontology_property_entity";
  private static final int AXIOM_SCAN_PAGE_SIZE = 500;

  public record Query(
      int limit, int offset, int assetsPerConcept, int edgeLimit, int lineageEdgeLimit) {}

  @FunctionalInterface
  public interface ReferenceLookup {
    List<EntityReference> byIds(String entityType, List<UUID> ids, Include include);
  }

  private final CollectionDAO dao;
  private final OntologyConceptBindingStore store;
  private final OntologyConceptRepository concepts;
  private final ViewPermissionFilter visibility;
  private final ReferenceLookup references;
  private final OntologyCountReader counts;

  public NativeOntologyDataGraphService(
      final CollectionDAO dao,
      final OntologyConceptBindingStore store,
      final OntologyConceptRepository concepts,
      final Authorizer authorizer,
      final ReferenceLookup references,
      final Function<String, EntityRepository<?>> repositories) {
    this.dao = dao;
    this.store = store;
    this.concepts = concepts;
    this.visibility = new ViewPermissionFilter(authorizer);
    this.references = references;
    this.counts =
        new OntologyCountReader(
            dao,
            store,
            new OntologyBindingAccess(authorizer, repositories),
            (access, refs, operation) -> viewableIds(access, refs, operation));
  }

  /** The caller's right to view the ontology itself is checked by the resource. */
  public NativeOntologyDataGraph graph(
      final Access access, final UUID ontologyId, final Query query) {
    final var clusters =
        clusters(
            access,
            store.boundConcepts(ontologyId, query.limit(), query.offset()),
            query.assetsPerConcept());
    addProfileFacts(access, clusters);
    final var responses = clusters.stream().map(Cluster::response).toList();
    final var edges = edges(access, ontologyId, clusters, query.edgeLimit());
    addCounts(access, responses, edges);
    return new NativeOntologyDataGraph()
        .withClusters(responses)
        .withEdges(edges)
        .withLineageEdges(lineage(clusters, query.lineageEdgeLimit()))
        .withPaging(
            new Paging()
                .withOffset(query.offset())
                .withLimit(query.limit())
                .withTotal(store.countBoundConcepts(ontologyId)));
  }

  /**
   * Ranking uses the stored row count so a page is stable for every reader; {@code assetCount} and
   * the assets are what this reader may view, and a concept with nothing viewable is left out.
   */
  List<Cluster> clusters(
      final Access access, final List<ConceptAssetCount> ranked, final int assetsPerConcept) {
    if (ranked.isEmpty()) {
      return List.of();
    }
    final var visibleConcepts =
        visibleConcepts(access, ranked.stream().map(ConceptAssetCount::conceptId).toList());
    final var summaries = visibleBindings(access, visibleConcepts.keySet(), assetsPerConcept);
    final var resolved = previewReferences(summaries);
    final List<Cluster> clusters = new ArrayList<>();
    for (final var count : ranked) {
      final var concept = visibleConcepts.get(count.conceptId());
      final var summary = summaries.get(count.conceptId());
      if (concept != null && summary.assetCount() > 0) {
        clusters.add(new Cluster(concept, summary.resolve(concept, resolved)));
      }
    }
    return List.copyOf(clusters);
  }

  /**
   * Tables the caller may view the data profile of gain the facts of their latest stored profile,
   * read for all tables of the page with one query. A table without a profile, or one the caller
   * may not profile-view, is left as it is.
   */
  void addProfileFacts(final Access access, final List<Cluster> clusters) {
    fillProfileFacts(
        access,
        clusters.stream()
            .flatMap(cluster -> cluster.response().getAssets().stream())
            .map(
                asset ->
                    new FactSlot(
                        asset.getAsset(),
                        facts ->
                            asset
                                .withRowCount(facts.rowCount())
                                .withProfiledAt(facts.profiledAt())
                                .withSampled(facts.sampled())))
            .toList());
  }

  /**
   * Gives each cluster the records of its class and each edge the links of its relation, as the
   * stored profiles of identity tables state them. The edges' classes are read whether or not they
   * have a cluster in this response. All of it is read once for the response, whatever its size.
   */
  void addCounts(
      final Access access,
      final List<NativeOntologyAssetCluster> clusters,
      final List<NativeOntologyConceptEdge> edges) {
    final var relations = edges.stream().map(NativeOntologyDataGraphService::relation).toList();
    final var read =
        counts.read(
            access,
            clusters.stream().map(cluster -> cluster.getConcept().getId()).toList(),
            relations);
    clusters.forEach(
        cluster -> cluster.withRecords(read.records().get(cluster.getConcept().getId())));
    for (int index = 0; index < edges.size(); index++) {
      edges.get(index).withLinks(read.links().get(relations.get(index)));
    }
  }

  private static OntologyCountRules.Relation relation(final NativeOntologyConceptEdge edge) {
    return new OntologyCountRules.Relation(
        edge.getFromConceptId(),
        edge.getToConceptId(),
        edge.getProperty() == null ? null : edge.getProperty().getId());
  }

  /** The same facts, under the same rules, for the tables of one page of a concept's bindings. */
  void addProfileFacts(final Access access, final OntologyConceptBindingsResponse page) {
    fillProfileFacts(
        access,
        page.getAssets().stream()
            .map(
                asset ->
                    new FactSlot(
                        asset.getAsset(),
                        facts ->
                            asset
                                .withRowCount(facts.rowCount())
                                .withProfiledAt(facts.profiledAt())
                                .withSampled(facts.sampled())))
            .toList());
  }

  private void fillProfileFacts(final Access access, final List<FactSlot> slots) {
    final Map<String, List<FactSlot>> tables = new LinkedHashMap<>();
    for (final var slot : slots) {
      final var reference = slot.reference();
      if (Entity.TABLE.equals(reference.getType())
          && !nullOrEmpty(reference.getFullyQualifiedName())) {
        tables
            .computeIfAbsent(
                FullyQualifiedName.buildHash(reference.getFullyQualifiedName()),
                hash -> new ArrayList<>())
            .add(slot);
      }
    }
    final var permitted =
        viewableIds(
            access,
            tables.values().stream().map(group -> group.getFirst().reference()).toList(),
            MetadataOperation.VIEW_DATA_PROFILE);
    final var fqns =
        tables.values().stream()
            .map(List::getFirst)
            .filter(slot -> permitted.contains(slot.reference().getId()))
            .map(slot -> slot.reference().getFullyQualifiedName())
            .toList();
    if (!fqns.isEmpty()) {
      latestProfileFacts(fqns)
          .forEach((hash, facts) -> tables.get(hash).forEach(slot -> slot.sink().accept(facts)));
    }
  }

  private Map<String, TableProfileFacts> latestProfileFacts(final List<String> fqns) {
    final Map<String, TableProfileFacts> facts = new HashMap<>();
    for (final var record :
        dao.profilerDataTimeSeriesDao()
            .getLatestExtensionsBatch(fqns, ProfilerDataTimeSeriesDAO.TABLE_PROFILE_EXTENSION)) {
      final var profile = JsonUtils.readValue(record.json(), EntityProfile.class);
      final var data =
          profile == null || profile.getProfileData() == null
              ? null
              : TableProfileFacts.from(
                  JsonUtils.convertValue(profile.getProfileData(), TableProfile.class));
      if (data != null) {
        facts.merge(record.entityFQNHash(), data, TableProfileFacts::latest);
      }
    }
    return facts;
  }

  private Map<UUID, VisibleSummary> visibleBindings(
      final Access access, final Set<UUID> conceptIds, final int previewSize) {
    final Map<UUID, VisibleSummary> summaries = new LinkedHashMap<>();
    conceptIds.forEach(id -> summaries.put(id, new VisibleSummary(previewSize)));
    BindingPosition after = null;
    do {
      after = scanBindingPage(access, summaries, after);
    } while (after != null);
    return summaries;
  }

  private BindingPosition scanBindingPage(
      final Access access, final Map<UUID, VisibleSummary> summaries, final BindingPosition after) {
    final var rows = store.page(summaries.keySet(), after, SCAN_PAGE_SIZE);
    final var visible = visibleAssets(access, rows);
    rows.forEach(row -> summaries.get(row.conceptId()).add(row, visible.get(row.assetId())));
    return rows.size() == SCAN_PAGE_SIZE
        ? new BindingPosition(rows.getLast().conceptId(), rows.getLast().assetId())
        : null;
  }

  Map<UUID, OntologyConcept> visibleConcepts(final Access access, final List<UUID> ids) {
    if (ids.isEmpty()) {
      return Map.of();
    }
    final var loaded = concepts.find(ids, Include.NON_DELETED);
    final var viewable =
        viewableIds(access, loaded.stream().map(OntologyConcept::getEntityReference).toList());
    final Map<UUID, OntologyConcept> visible = new LinkedHashMap<>();
    loaded.stream()
        .filter(concept -> viewable.contains(concept.getId()))
        .forEach(concept -> visible.put(concept.getId(), concept));
    return visible;
  }

  Map<UUID, LiveAsset> visibleAssets(final Access access, final List<BindingRow> rows) {
    final var live = store.liveAssets(rows);
    final Map<UUID, EntityReference> references = new HashMap<>();
    for (final var row : rows) {
      if (live.containsKey(row.assetId())) {
        references.putIfAbsent(
            row.assetId(),
            new EntityReference().withType(row.assetType().value()).withId(row.assetId()));
      }
    }
    live.keySet().retainAll(viewableIds(access, new ArrayList<>(references.values())));
    return live;
  }

  Set<UUID> viewableIds(final Access access, final List<EntityReference> references) {
    return viewableIds(access, references, MetadataOperation.VIEW_BASIC);
  }

  Set<UUID> viewableIds(
      final Access access,
      final List<EntityReference> references,
      final MetadataOperation operation) {
    if (references.isEmpty()) {
      return Set.of();
    }
    if (DefaultAuthorizer.getSubjectContext(access.securityContext()).isAdmin()) {
      return references.stream().map(EntityReference::getId).collect(Collectors.toSet());
    }
    return visibility.viewableIds(access.securityContext(), operation, references);
  }

  private Map<UUID, EntityReference> previewReferences(final Map<UUID, VisibleSummary> summaries) {
    final var pageRows =
        summaries.values().stream()
            .flatMap(summary -> summary.preview().stream())
            .map(Preview::row)
            .toList();
    final Map<UUID, EntityReference> resolved = new HashMap<>();
    BindingRow.assetIdsByType(pageRows)
        .forEach(
            (type, ids) ->
                references
                    .byIds(type.value(), ids, Include.NON_DELETED)
                    .forEach(reference -> resolved.put(reference.getId(), reference)));
    return resolved;
  }

  private List<NativeOntologyConceptEdge> edges(
      final Access access,
      final UUID ontologyId,
      final List<Cluster> clusters,
      final int edgeLimit) {
    final Map<String, UUID> conceptsByIri = new HashMap<>();
    for (final var cluster : clusters) {
      conceptsByIri.putIfAbsent(cluster.concept().getIri().toString(), cluster.concept().getId());
    }
    if (conceptsByIri.isEmpty()) {
      return List.of();
    }
    final var links = links(access, ontologyId, conceptsByIri, edgeLimit);
    final var properties = viewableProperties(access, ontologyId, links);
    return links.stream()
        .map(link -> link.edge(properties.get(link.propertyIri().toString())))
        .toList();
  }

  private Set<Link> links(
      final Access access,
      final UUID ontologyId,
      final Map<String, UUID> conceptsByIri,
      final int edgeLimit) {
    final var hashes = conceptsByIri.keySet().stream().map(DigestUtils::sha256Hex).toList();
    final Set<Link> links = new LinkedHashSet<>();
    propertyLinks(access, ontologyId, conceptsByIri).stream().limit(edgeLimit).forEach(links::add);
    AxiomPosition after = AxiomPosition.FIRST;
    do {
      final var candidates =
          dao.ontologyReferenceDAO()
              .listPropertyEdgeAxioms(ontologyId, hashes, after, AXIOM_SCAN_PAGE_SIZE);
      addViewableLinks(access, candidates, conceptsByIri, links, edgeLimit);
      after = candidates.size() == AXIOM_SCAN_PAGE_SIZE ? candidates.getLast().position() : null;
    } while (after != null && links.size() < edgeLimit);
    return links;
  }

  /**
   * One link for each domain and range class of every object property the caller may view, in the
   * order of the properties. A property without a domain or range of its own takes those of the
   * properties it specializes, or the opposite side of its inverse.
   */
  Set<Link> propertyLinks(
      final Access access, final UUID ontologyId, final Map<String, UUID> conceptsByIri) {
    final var properties = objectProperties(ontologyId);
    final var viewable =
        viewableIds(access, properties.stream().map(OntologyProperty::getEntityReference).toList());
    return OntologyPropertyLinks.derive(
        properties, conceptsByIri, property -> viewable.contains(property.getId()));
  }

  private List<OntologyProperty> objectProperties(final UUID ontologyId) {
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
                  AXIOM_SCAN_PAGE_SIZE)
              .stream()
              .map(json -> JsonUtils.readValue(json, OntologyProperty.class))
              .toList();
      properties.addAll(page);
      last = page.isEmpty() ? null : page.getLast();
    } while (page.size() == AXIOM_SCAN_PAGE_SIZE);
    return properties;
  }

  private void addViewableLinks(
      final Access access,
      final List<EdgeAxiomRow> candidates,
      final Map<String, UUID> conceptsByIri,
      final Set<Link> links,
      final int edgeLimit) {
    final var viewable =
        viewableIds(
            access,
            candidates.stream()
                .map(row -> new EntityReference().withId(row.id()).withType(Entity.ONTOLOGY_AXIOM))
                .toList());
    for (final var candidate : candidates) {
      if (links.size() >= edgeLimit) {
        break;
      }
      if (viewable.contains(candidate.id())) {
        addLinks(
            JsonUtils.readValue(candidate.json(), OntologyAxiom.class),
            conceptsByIri,
            links,
            edgeLimit);
      }
    }
  }

  private static void addLinks(
      final OntologyAxiom axiom,
      final Map<String, UUID> conceptsByIri,
      final Set<Link> links,
      final int edgeLimit) {
    final UUID from =
        axiom.getSubjectIri() == null ? null : conceptsByIri.get(axiom.getSubjectIri().toString());
    if (from != null) {
      for (final var target : targets(axiom)) {
        final UUID to = conceptsByIri.get(target.classIri().toString());
        if (to != null && links.size() < edgeLimit) {
          links.add(new Link(from, to, target.propertyIri()));
        }
      }
    }
  }

  static List<Target> targets(final OntologyAxiom axiom) {
    if (axiom.getAxiomType() == OntologyAxiomType.OBJECT_PROPERTY_ASSERTION) {
      return axiom.getPropertyIri() == null || axiom.getTargetIri() == null
          ? List.of()
          : List.of(new Target(axiom.getPropertyIri(), axiom.getTargetIri()));
    }
    final List<Target> targets = new ArrayList<>();
    for (final var expression : listOrEmpty(axiom.getExpressions())) {
      restrictions(expression, targets);
    }
    return targets;
  }

  private static void restrictions(
      final OntologyExpression expression, final List<Target> targets) {
    if (expression == null || expression.getKind() == null) {
      return;
    }
    switch (expression.getKind()) {
      case RESTRICTION -> {
        if (expression.getPropertyIri() != null) {
          namedClasses(expression.getFiller()).stream()
              .map(classIri -> new Target(expression.getPropertyIri(), classIri))
              .forEach(targets::add);
        }
      }
      case INTERSECTION, UNION -> listOrEmpty(expression.getOperands())
          .forEach(operand -> restrictions(operand, targets));
      default -> {}
    }
  }

  private static List<URI> namedClasses(final OntologyExpression filler) {
    if (filler == null || filler.getKind() == null) {
      return List.of();
    }
    return switch (filler.getKind()) {
      case NAMED_CLASS -> filler.getClassIri() == null ? List.of() : List.of(filler.getClassIri());
      case INTERSECTION, UNION -> listOrEmpty(filler.getOperands()).stream()
          .flatMap(operand -> namedClasses(operand).stream())
          .toList();
      default -> List.of();
    };
  }

  Map<String, OntologyProperty> viewableProperties(
      final Access access, final UUID ontologyId, final Set<Link> links) {
    final Set<String> iris = new LinkedHashSet<>();
    links.forEach(link -> iris.add(link.propertyIri().toString()));
    if (iris.isEmpty()) {
      return Map.of();
    }
    final var declared = declaredProperties(ontologyId, iris);
    final var viewable =
        viewableIds(access, declared.stream().map(OntologyProperty::getEntityReference).toList());
    final Map<String, OntologyProperty> properties = new HashMap<>();
    declared.stream()
        .filter(property -> viewable.contains(property.getId()))
        .forEach(property -> properties.putIfAbsent(property.getIri().toString(), property));
    return properties;
  }

  private List<OntologyProperty> declaredProperties(final UUID ontologyId, final Set<String> iris) {
    return dao
        .ontologyPropertyDAO()
        .findDeclarations(
            PROPERTY_TABLE,
            ontologyId,
            iris.stream().map(DigestUtils::md5Hex).toList(),
            iris.size(),
            "")
        .stream()
        .map(json -> JsonUtils.readValue(json, OntologyProperty.class))
        .toList();
  }

  private List<Edge> lineage(final List<Cluster> clusters, final int lineageEdgeLimit) {
    final var assetIds = previewAssetIds(clusters);
    if (assetIds.isEmpty()) {
      return List.of();
    }
    return dao
        .ontologyDAO()
        .listLineageEdgesBetween(assetIds, Relationship.UPSTREAM.ordinal(), lineageEdgeLimit)
        .stream()
        .map(
            row ->
                new Edge()
                    .withFromEntity(UUID.fromString(row.fromId()))
                    .withToEntity(UUID.fromString(row.toId())))
        .toList();
  }

  private static List<String> previewAssetIds(final List<Cluster> clusters) {
    return clusters.stream()
        .flatMap(cluster -> cluster.response().getAssets().stream())
        .map(asset -> asset.getAsset().getId().toString())
        .distinct()
        .toList();
  }

  static String localName(final URI iri) {
    final String value = iri.toString();
    final int cut =
        Math.max(value.lastIndexOf('#'), Math.max(value.lastIndexOf('/'), value.lastIndexOf(':')));
    final String local = cut < 0 ? value : value.substring(cut + 1);
    return local.isEmpty() ? value : local;
  }

  record Target(URI propertyIri, URI classIri) {}

  record Link(UUID from, UUID to, URI propertyIri) {
    NativeOntologyConceptEdge edge(final OntologyProperty property) {
      final String label =
          property == null
              ? localName(propertyIri)
              : nullOrEmpty(property.getDisplayName())
                  ? property.getName()
                  : property.getDisplayName();
      return new NativeOntologyConceptEdge()
          .withFromConceptId(from)
          .withToConceptId(to)
          .withPropertyIri(propertyIri)
          .withLabel(label)
          .withProperty(property == null ? null : property.getEntityReference());
    }
  }

  record Preview(BindingRow row, LiveAsset live) {
    NativeOntologyClusterAsset resolve(final Map<UUID, EntityReference> references) {
      final var reference = references.get(row.assetId());
      if (reference == null || Boolean.TRUE.equals(reference.getDeleted())) {
        throw new ServiceUnavailableException(
            "Bound assets changed while reading the graph. Retry the read.");
      }
      return new NativeOntologyClusterAsset()
          .withAsset(reference)
          .withServiceType(live.serviceType())
          .withColumnCount(row.columns().size());
    }
  }

  static final class VisibleSummary {
    private final int previewSize;
    private final List<Preview> preview = new ArrayList<>();
    private int assetCount;

    VisibleSummary(final int previewSize) {
      this.previewSize = previewSize;
    }

    void add(final BindingRow row, final LiveAsset live) {
      if (live != null) {
        assetCount++;
        if (preview.size() < previewSize) {
          preview.add(new Preview(row, live));
        }
      }
    }

    int assetCount() {
      return assetCount;
    }

    List<Preview> preview() {
      return List.copyOf(preview);
    }

    NativeOntologyAssetCluster resolve(
        final OntologyConcept concept, final Map<UUID, EntityReference> references) {
      final var assets = preview.stream().map(item -> item.resolve(references)).toList();
      return new NativeOntologyAssetCluster()
          .withConcept(concept.getEntityReference())
          .withAssetCount(assetCount)
          .withAssets(assets)
          .withAfter(
              assetCount > assets.size()
                  ? RestUtil.encodeCursor(assets.getLast().getAsset().getId().toString())
                  : null);
    }
  }

  /** A table reference on a page, and where its profile facts go once they are read. */
  private record FactSlot(EntityReference reference, Consumer<TableProfileFacts> sink) {}

  record Cluster(OntologyConcept concept, NativeOntologyAssetCluster response) {}
}
