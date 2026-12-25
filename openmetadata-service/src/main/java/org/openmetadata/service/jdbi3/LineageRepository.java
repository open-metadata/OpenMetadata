/*
 *  Copyright 2021 Collate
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

package org.openmetadata.service.jdbi3;

import static jakarta.ws.rs.core.Response.Status.OK;
import static org.openmetadata.common.utils.CommonUtil.collectionOrDefault;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrDefault;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.csv.CsvUtil.addField;
import static org.openmetadata.csv.EntityCsv.getCsvDocumentation;
import static org.openmetadata.service.Entity.DASHBOARD;
import static org.openmetadata.service.Entity.FIELD_DATA_PRODUCTS;
import static org.openmetadata.service.Entity.FIELD_DESCRIPTION;
import static org.openmetadata.service.Entity.FIELD_DISPLAY_NAME;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;
import static org.openmetadata.service.Entity.FIELD_FULLY_QUALIFIED_NAME;
import static org.openmetadata.service.Entity.FIELD_NAME;
import static org.openmetadata.service.Entity.FIELD_OWNERS;
import static org.openmetadata.service.Entity.FIELD_SERVICE;
import static org.openmetadata.service.Entity.METRIC;
import static org.openmetadata.service.Entity.PIPELINE;
import static org.openmetadata.service.Entity.STORED_PROCEDURE;
import static org.openmetadata.service.search.SearchClient.GLOBAL_SEARCH_ALIAS;
import static org.openmetadata.service.search.SearchClient.REMOVE_LINEAGE_SCRIPT;
import static org.openmetadata.service.search.SearchUtils.isConnectedVia;

import com.fasterxml.jackson.databind.JsonNode;
import com.opencsv.CSVWriter;
import jakarta.json.JsonPatch;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.apache.commons.lang3.tuple.Pair;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.csv.CsvUtil;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.lineage.AddLineage;
import org.openmetadata.schema.api.lineage.EntityCountLineageRequest;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.api.lineage.LineageDirection;
import org.openmetadata.schema.api.lineage.RelationshipRef;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.entity.data.Dashboard;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.Edge;
import org.openmetadata.schema.type.EntitiesEdge;
import org.openmetadata.schema.type.EntityLineage;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityRelationship;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.csv.CsvDocumentation;
import org.openmetadata.schema.type.csv.CsvFile;
import org.openmetadata.schema.type.csv.CsvHeader;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exception.CSVExportException;
import org.openmetadata.service.Entity;
import org.openmetadata.service.cache.EntityCacheBypass;
import org.openmetadata.service.csv.CsvAsyncJobArgs.ColumnImpactExportArgs;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipRecord;
import org.openmetadata.service.lineage.DirectLineage;
import org.openmetadata.service.lineage.LineageEdgePipeline;
import org.openmetadata.service.lineage.LineageGraphPruner;
import org.openmetadata.service.lineage.LineageStores;
import org.openmetadata.service.lineage.analysis.LineageOverviews;
import org.openmetadata.service.lineage.metrics.LineageMetrics;
import org.openmetadata.service.lineage.metrics.LineageMetrics.EdgeResult;
import org.openmetadata.service.lineage.model.EdgeEnds;
import org.openmetadata.service.lineage.model.EdgeFilter;
import org.openmetadata.service.lineage.read.EntityLineageReader;
import org.openmetadata.service.lineage.write.LineageAdditions;
import org.openmetadata.service.lineage.write.LineageWriter;
import org.openmetadata.service.lineage.write.ReportedBatch;
import org.openmetadata.service.rdf.RdfUpdater;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchIndexRetryQueue;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.SearchUtils;
import org.openmetadata.service.search.lineage.LineageDomainFilter;
import org.openmetadata.service.search.lineage.LineageGraphs;
import org.openmetadata.service.search.lineage.LineageVisibility;
import org.openmetadata.service.search.lineage.SearchLineagePermissionFilter;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.ChildFieldResolver;
import org.openmetadata.service.util.FreshReadScope;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.LineageDomainCoordinator;
import org.openmetadata.service.util.LineageDomainRollups.DomainPair;
import org.openmetadata.service.util.LineageUtil;
import org.openmetadata.service.util.PostCommitActionQueue;
import org.openmetadata.service.util.RestUtil;

@Slf4j
@Repository
public class LineageRepository {
  private final CollectionDAO dao;

  private static final String EDGE_RESPONSE_KEY = "edge";
  private static final String FACTS_RESPONSE_KEY = "facts";

  /**
   * The pipeline check for a write that leaves it to its caller: the MCP lineage tool links no
   * pipeline, and the other callers do not act for a REST principal.
   */
  private static final Consumer<EntityReference> PIPELINE_AUTHORIZED_BY_CALLER = pipeline -> {};

  /**
   * The search client of the current search repository, read when it is needed: a copy taken when
   * this class loaded would keep whichever repository was registered at that moment.
   */
  private static SearchClient searchClient() {
    return Entity.getSearchRepository().getSearchClient();
  }

  public LineageRepository() {
    this.dao = Entity.getCollectionDAO();
    Entity.setLineageRepository(this);
  }

  public EntityLineage get(String entityType, String id, int upstreamDepth, int downstreamDepth) {
    return get(entityType, id, upstreamDepth, downstreamDepth, null);
  }

  public EntityLineage get(
      String entityType,
      String id,
      int upstreamDepth,
      int downstreamDepth,
      SubjectContext subjectContext) {
    EntityReference ref =
        Entity.getEntityReferenceById(entityType, UUID.fromString(id), Include.NON_DELETED);
    EntityLineage lineage = getLineage(ref, upstreamDepth, downstreamDepth);
    pruneLineageByDomain(lineage, subjectContext);
    return lineage;
  }

  public EntityLineage getByName(
      String entityType, String fqn, int upstreamDepth, int downstreamDepth) {
    return getByName(entityType, fqn, upstreamDepth, downstreamDepth, null);
  }

  public EntityLineage getByName(
      String entityType,
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      SubjectContext subjectContext) {
    return getByNameReportingPrune(entityType, fqn, upstreamDepth, downstreamDepth, subjectContext)
        .lineage();
  }

  /** A domain-pruned graph and how many nodes the caller's domain scope removed from it. */
  public record DomainPrunedLineage(EntityLineage lineage, int hiddenNodes) {}

  /**
   * As {@link #getByName}, but reports the domain prune. A caller that also filters the graph and
   * tells the user how much was hidden needs this count, or its total silently omits every
   * domain-scoped removal and understates what was withheld.
   */
  public DomainPrunedLineage getByNameReportingPrune(
      String entityType,
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      SubjectContext subjectContext) {
    EntityReference ref = Entity.getEntityReferenceByName(entityType, fqn, Include.NON_DELETED);
    EntityLineage lineage = getLineage(ref, upstreamDepth, downstreamDepth);
    return new DomainPrunedLineage(lineage, pruneLineageByDomain(lineage, subjectContext));
  }

  /** Returns how many nodes the domain scope removed; 0 when it does not apply. */
  private int pruneLineageByDomain(EntityLineage lineage, SubjectContext subjectContext) {
    int hidden = 0;
    if (LineageDomainFilter.shouldApply(subjectContext)
        && lineage != null
        && !nullOrEmpty(lineage.getNodes())) {
      hidden = LineageGraphPruner.retainReachable(lineage, visibleNodeIds(lineage, subjectContext));
    }
    return hidden;
  }

  private Set<UUID> visibleNodeIds(EntityLineage lineage, SubjectContext subjectContext) {
    Set<UUID> visible = new HashSet<>();
    List<EntityReference> allRefs = new ArrayList<>(lineage.getNodes());
    allRefs.add(lineage.getEntity());
    Map<UUID, List<EntityReference>> domainsByNode = batchResolveDomains(allRefs);
    for (EntityReference ref : allRefs) {
      if (subjectContext.hasDomains(domainsByNode.getOrDefault(ref.getId(), List.of()))) {
        visible.add(ref.getId());
      }
    }
    return visible;
  }

  /**
   * Batch-resolves the domains of every lineage node in two queries (the domain HAS relationships
   * for all node ids, then the domain references) instead of one entity fetch per node, avoiding an
   * N+1 on wide graphs.
   */
  private Map<UUID, List<EntityReference>> batchResolveDomains(List<EntityReference> refs) {
    Map<UUID, List<EntityReference>> domainsByNode = new HashMap<>();
    List<String> ids = refs.stream().map(ref -> ref.getId().toString()).distinct().toList();
    List<CollectionDAO.EntityRelationshipObject> records =
        dao.relationshipDAO()
            .findFromBatch(ids, Relationship.HAS.ordinal(), Entity.DOMAIN, Include.ALL);
    List<UUID> domainIds =
        records.stream().map(rec -> UUID.fromString(rec.getFromId())).distinct().toList();
    Map<UUID, EntityReference> domainRefs = new HashMap<>();
    for (EntityReference domainRef :
        Entity.getEntityReferencesByIds(Entity.DOMAIN, domainIds, Include.ALL)) {
      domainRefs.put(domainRef.getId(), domainRef);
    }
    for (CollectionDAO.EntityRelationshipObject rec : records) {
      EntityReference domainRef = domainRefs.get(UUID.fromString(rec.getFromId()));
      if (domainRef != null) {
        domainsByNode
            .computeIfAbsent(UUID.fromString(rec.getToId()), key -> new ArrayList<>())
            .add(domainRef);
      }
    }
    return domainsByNode;
  }

  @Transaction
  public void addLineage(AddLineage addLineage, String updatedBy) {
    addLineage(addLineage, updatedBy, PIPELINE_AUTHORIZED_BY_CALLER);
  }

  /**
   * Writes an edge, passing {@code authorizeNewlyLinkedPipeline} the pipeline the write newly links
   * to it, or null when there is none to check. That check runs as soon as the edge's locks are
   * held, on the pipeline as requested and against the row the write replaces, before the ends or
   * the pipeline are looked up: a caller it refuses gets the same denial whether or not they exist.
   * The pipeline is then resolved by the same id, so the one written is the one checked or one the
   * row already carried.
   */
  @Transaction
  public void addLineage(
      AddLineage addLineage,
      String updatedBy,
      Consumer<EntityReference> authorizeNewlyLinkedPipeline) {
    addLineage(
        addLineage,
        updatedBy,
        authorizeNewlyLinkedPipeline,
        EdgeWrite.ofOne((tables, edge) -> tables.report(edge.ends(), edge.after(), edge.author())));
  }

  /**
   * Writes an edge sent whole to the REST API. A connector reports edges that way, and the UI saves
   * an edit that way; {@link LineageWriter#put} tells them apart.
   */
  public void putLineage(
      final AddLineage addLineage,
      final String updatedBy,
      final Consumer<EntityReference> authorizeNewlyLinkedPipeline) {
    addLineage(
        addLineage,
        updatedBy,
        authorizeNewlyLinkedPipeline,
        EdgeWrite.ofOne(
            (tables, edge) -> tables.put(edge.ends(), edge.before(), edge.after(), edge.author())));
  }

  /**
   * Writes one edge of a batch. In the lineage tables it replaces only the fact it names; the batch
   * says what else its source no longer reports ({@link #replaceLineageBySource}).
   */
  public void addLineageInBatch(
      final AddLineage addLineage,
      final String updatedBy,
      final Consumer<EntityReference> authorizeNewlyLinkedPipeline) {
    addLineage(
        addLineage,
        updatedBy,
        authorizeNewlyLinkedPipeline,
        EdgeWrite.ofBatch(
            (tables, edge) -> tables.reportInBatch(edge.ends(), edge.after(), edge.author())));
  }

  /**
   * As {@link #addLineageInBatch}, but what is stored for the edge stays: its columns, and its SQL
   * and pipeline unless the new ones are given.
   */
  public void extendLineageInBatch(
      final AddLineage addLineage,
      final String updatedBy,
      final Consumer<EntityReference> authorizeNewlyLinkedPipeline) {
    final EntitiesEdge edge = addLineage.getEdge();
    LineageWriteTransaction.run(
        () -> {
          lockEdgeWrite(edge.getFromEntity(), edge.getToEntity());
          final LineageDetails prior = getReplacedDetails(edge);
          final LineageDetails reported = requestedDetails(edge.getLineageDetails());
          final EntitiesEdge extended =
              prior == null
                  ? edge
                  : JsonUtils.deepCopy(edge, EntitiesEdge.class)
                      .withLineageDetails(LineageAdditions.to(prior, reported));
          addLineageLocked(
              extended,
              updatedBy,
              authorizeNewlyLinkedPipeline,
              EdgeWrite.ofBatch(
                  (tables, written) ->
                      tables.addInBatch(
                          written.ends(),
                          withTimesOf(written.after(), reported),
                          written.author())));
          return null;
        });
  }

  // The edge was checked and dated as it is stored; what the source itself said is stated beside
  // it.
  private static LineageDetails withTimesOf(
      final LineageDetails stored, final LineageDetails reported) {
    return JsonUtils.deepCopy(reported, LineageDetails.class)
        .withPipeline(reported.getPipeline() == null ? null : stored.getPipeline())
        .withCreatedAt(stored.getCreatedAt())
        .withCreatedBy(stored.getCreatedBy())
        .withUpdatedAt(stored.getUpdatedAt())
        .withUpdatedBy(stored.getUpdatedBy());
  }

  private void addLineage(
      final AddLineage addLineage,
      final String updatedBy,
      final Consumer<EntityReference> authorizeNewlyLinkedPipeline,
      final EdgeWrite write) {
    LineageWriteTransaction.run(
        () -> {
          addLineageLocked(addLineage.getEdge(), updatedBy, authorizeNewlyLinkedPipeline, write);
          return null;
        });
  }

  /** {@code before} is null when the edge is new. */
  private record WrittenEdge(
      EdgeEnds ends, LineageDetails before, LineageDetails after, String author) {}

  /** How a written edge is stated in the lineage tables. */
  @FunctionalInterface
  private interface TableReport {
    void to(LineageWriter tables, WrittenEdge edge);
  }

  /**
   * How an edge is written. In a batch, one that says what it said before is already counted in the
   * lineage of its services, domains and data products, so those are not read again: connectors send
   * the same lineage on every run.
   */
  private record EdgeWrite(TableReport report, boolean inBatch) {
    static EdgeWrite ofOne(final TableReport report) {
      return new EdgeWrite(report, false);
    }

    static EdgeWrite ofBatch(final TableReport report) {
      return new EdgeWrite(report, true);
    }
  }

  /**
   * Takes the edge's locks before it reads anything, and works on a copy of the requested details,
   * so a deadlock replay starts from the request again.
   */
  private void addLineageLocked(
      EntitiesEdge requested,
      String updatedBy,
      Consumer<EntityReference> authorizeNewlyLinkedPipeline,
      EdgeWrite write) {
    lockEdgeWrite(requested.getFromEntity(), requested.getToEntity());
    LineageDetails lineageDetails = requestedDetails(requested.getLineageDetails());
    LineageDetails priorDetails = getReplacedDetails(requested);
    authorizeNewlyLinkedPipeline.accept(
        newlyLinkedEdgePipeline(lineageDetails.getPipeline(), priorDetails));

    // Validate from entity
    EntityReference from =
        Entity.getEntityReferenceById(
            requested.getFromEntity().getType(),
            requested.getFromEntity().getId(),
            Include.NON_DELETED);

    // Validate to entity
    EntityReference to =
        Entity.getEntityReferenceById(
            requested.getToEntity().getType(),
            requested.getToEntity().getId(),
            Include.NON_DELETED);

    boolean relationAlreadyExists = priorDetails != null;
    resolveLinkedPipeline(lineageDetails, priorDetails);

    applyTemporalFields(lineageDetails, priorDetails, updatedBy, System.currentTimeMillis());
    preserveAssetEdges(lineageDetails, priorDetails);

    // Validate lineage details
    String detailsJson = validateLineageDetails(from, to, lineageDetails);

    // Finally, add lineage relationship
    dao.relationshipDAO()
        .insert(
            from.getId(),
            to.getId(),
            from.getType(),
            to.getType(),
            Relationship.UPSTREAM.ordinal(),
            detailsJson);
    final WrittenEdge written =
        new WrittenEdge(new EdgeEnds(from, to), priorDetails, lineageDetails, updatedBy);
    LineageStores.writeTables(tables -> write.report().to(tables, written));
    addLineageToSearch(from, to, lineageDetails);

    // Direct invalidation of cached lineage rooted at either endpoint of the new edge.
    // Other roots that transitively contain these endpoints fall through to the TTL backstop —
    // see CachedLineage class doc for the design rationale.
    invalidateCachedEdgeAfterCommit(from, to);

    Optional<EventType> eventType = decideEventType(priorDetails, lineageDetails);
    if (eventType.isPresent()) {
      emitLineageChangeEvent(eventType.get(), from, to, lineageDetails, updatedBy);
    }
    countEdge(lineageDetails, resultOf(eventType));

    // Add lineage to RDF
    if (RdfUpdater.isEnabled()) {
      EntityRelationship lineageRelationship =
          new EntityRelationship()
              .withFromEntity(from.getType())
              .withFromId(from.getId())
              .withToEntity(to.getType())
              .withToId(to.getId())
              .withRelationshipType(Relationship.UPSTREAM);
      RdfUpdater.addRelationship(lineageRelationship);
    }

    // build Extended Lineage
    if (!write.inBatch() || eventType.isPresent()) {
      buildExtendedLineage(from, to, lineageDetails, priorDetails, relationAlreadyExists);
    }
  }

  /** The stored details of the edge a write replaces, or null when it writes a new edge. */
  private LineageDetails getReplacedDetails(EntitiesEdge edge) {
    CollectionDAO.EntityRelationshipObject existingRecord =
        dao.relationshipDAO()
            .getRecord(
                edge.getFromEntity().getId(),
                edge.getToEntity().getId(),
                Relationship.UPSTREAM.ordinal());
    return nullOrEmpty(existingRecord)
        ? null
        : JsonUtils.readValue(existingRecord.getJson(), LineageDetails.class);
  }

  private static LineageDetails requestedDetails(final LineageDetails requested) {
    return requested == null ? new LineageDetails() : copyKeepingNulls(requested);
  }

  // A JSON round trip fills a field left null with its default: null column lineage, which keeps
  // the stored one, would come back empty and clear it.
  private static LineageDetails copyKeepingNulls(final LineageDetails requested) {
    final LineageDetails copy = JsonUtils.deepCopy(requested, LineageDetails.class);
    return copy.withSource(requested.getSource())
        .withColumnsLineage(
            requested.getColumnsLineage() == null ? null : copy.getColumnsLineage());
  }

  @Transaction
  public void addLineageByFQN(
      String fromEntity,
      String fromFQN,
      String toEntity,
      String toFQN,
      LineageDetails lineageDetails,
      String updatedBy) {
    EntityReference from =
        Entity.getEntityReferenceByName(fromEntity, fromFQN, Include.NON_DELETED);
    EntityReference to = Entity.getEntityReferenceByName(toEntity, toFQN, Include.NON_DELETED);
    addLineage(
        new AddLineage()
            .withEdge(
                new EntitiesEdge()
                    .withFromEntity(from)
                    .withToEntity(to)
                    .withLineageDetails(lineageDetails)),
        updatedBy);
  }

  private void buildExtendedLineage(
      EntityReference from,
      EntityReference to,
      LineageDetails lineageDetails,
      LineageDetails priorDetails,
      boolean childRelationExists) {
    boolean addService =
        Entity.entityHasField(from.getType(), FIELD_SERVICE)
            && Entity.entityHasField(to.getType(), FIELD_SERVICE);
    boolean addDomain =
        Entity.entityHasField(from.getType(), FIELD_DOMAINS)
            && Entity.entityHasField(to.getType(), FIELD_DOMAINS);
    boolean addDataProduct =
        Entity.entityHasField(from.getType(), FIELD_DATA_PRODUCTS)
            && Entity.entityHasField(to.getType(), FIELD_DATA_PRODUCTS);

    String fields = getExtendedLineageFields(addService, addDomain, addDataProduct);
    EntityInterface<?> fromEntity = readFresh(from, fields);
    EntityInterface<?> toEntity = readFresh(to, fields);

    addServiceLineage(fromEntity, toEntity, lineageDetails, priorDetails, childRelationExists);
    addDomainLineage(fromEntity, toEntity, lineageDetails, childRelationExists);
    addDataProductsLineage(fromEntity, toEntity, lineageDetails, childRelationExists);
  }

  private void addServiceLineage(
      EntityInterface<?> fromEntity,
      EntityInterface<?> toEntity,
      LineageDetails entityLineageDetails,
      LineageDetails priorDetails,
      boolean childRelationExists) {
    if (!shouldAddServiceLineage(fromEntity, toEntity)) {
      return;
    }
    EntityReference fromService = fromEntity.getService();
    EntityReference toService = toEntity.getService();
    EntityReference pipelineService = getPipelineService(entityLineageDetails);

    // An edge that gains, loses, or switches its pipeline feeds a different pair of service edges
    // than it did before. The previous projection has to be released, or the edges it used to feed
    // are orphaned at assetEdges=1 and the graph shows both paths again. The new projection is
    // written first: both land on the target service's search doc, and search removals run
    // asynchronously, so a write issued after the release can lose a version conflict and never
    // reach the service view.
    PriorServiceShape priorShape = childRelationExists ? priorServiceShape(priorDetails) : null;
    boolean reshaped = priorShape != null && priorShape.isReshapedTo(pipelineService);
    boolean childAlreadyCounted = childRelationExists && !reshaped;

    insertServiceShape(
        fromService, toService, pipelineService, entityLineageDetails, childAlreadyCounted);
    if (reshaped && priorShape.isKnown()) {
      releaseServiceShape(fromService, toService, priorShape.pipelineService());
    }
  }

  /**
   * The service edges a child edge fed before this write: the direct edge when it carried no
   * pipeline, otherwise the hops through {@code pipelineService}. {@code isKnown} is false when the
   * prior pipeline and the service its FQN names are both gone, so those hops can no longer be
   * named.
   */
  private record PriorServiceShape(
      boolean hadPipeline, boolean isKnown, EntityReference pipelineService) {

    /**
     * Whether the child now feeds a different pair of service edges, so it counts as a fresh
     * contributor to the new shape. An unknown prior shape counts as moved: its stale hops are left
     * to the 2.0.3 repair, but a hop shared with another child would otherwise stay one contributor
     * short and be deleted while this edge still needs it. That can overcount a hop when the
     * replacement happens to share the vanished service, but a redundant hop outliving its use is
     * recoverable where a prematurely deleted one is not.
     */
    boolean isReshapedTo(EntityReference newPipelineService) {
      if (!hadPipeline) {
        return newPipelineService != null;
      }
      return !isKnown
          || newPipelineService == null
          || !Objects.equals(pipelineService.getId(), newPipelineService.getId());
    }
  }

  private PriorServiceShape priorServiceShape(LineageDetails priorDetails) {
    if (priorDetails == null || nullOrEmpty(priorDetails.getPipeline())) {
      return new PriorServiceShape(false, true, null);
    }
    EntityReference priorPipelineService = resolveAnnotatorPipelineService(priorDetails);
    return new PriorServiceShape(true, priorPipelineService != null, priorPipelineService);
  }

  /**
   * A pipeline-annotated edge is projected as fromService -> pipelineService -> toService. Also
   * emitting the direct fromService -> toService edge would draw two parallel paths for one flow of
   * data, so the two shapes are mutually exclusive. A direct edge survives only while some
   * un-annotated child edge still contributes to it, which the assetEdges refcount tracks.
   */
  private void insertServiceShape(
      EntityReference fromService,
      EntityReference toService,
      EntityReference pipelineService,
      LineageDetails entityLineageDetails,
      boolean childAlreadyCounted) {
    if (pipelineService != null) {
      insertServiceEdgeIfDistinct(
          fromService, pipelineService, entityLineageDetails, childAlreadyCounted);
      insertServiceEdgeIfDistinct(
          pipelineService, toService, entityLineageDetails, childAlreadyCounted);
      return;
    }
    insertServiceEdgeIfDistinct(fromService, toService, entityLineageDetails, childAlreadyCounted);
  }

  /**
   * Resolves the service whose hops an annotated edge feeds, tolerating a pipeline deleted since
   * the edge was written. Hops are keyed by the pipeline's service rather than the pipeline, and
   * the reference stored on the edge still carries the FQN that names that service, so a missing
   * pipeline does not by itself make the shape unknowable.
   */
  private EntityReference resolveAnnotatorPipelineService(LineageDetails details) {
    try {
      return getPipelineService(details);
    } catch (EntityNotFoundException e) {
      return pipelineServiceFromFqn(details.getPipeline());
    }
  }

  private EntityReference pipelineServiceFromFqn(EntityReference pipelineRef) {
    if (pipelineRef == null || nullOrEmpty(pipelineRef.getFullyQualifiedName())) {
      return null;
    }
    String serviceName = FullyQualifiedName.getRoot(pipelineRef.getFullyQualifiedName());
    if (serviceName == null) {
      return null;
    }
    try {
      return Entity.getEntityReferenceByName(Entity.PIPELINE_SERVICE, serviceName, Include.ALL);
    } catch (EntityNotFoundException e) {
      LOG.debug("Pipeline service {} is gone as well: {}", serviceName, e.getMessage());
      return null;
    }
  }

  private EntityReference getPipelineService(LineageDetails entityLineageDetails) {
    if (entityLineageDetails == null || nullOrEmpty(entityLineageDetails.getPipeline())) {
      return null;
    }
    EntityReference pipelineRef = entityLineageDetails.getPipeline();
    if (!Entity.entityHasField(pipelineRef.getType(), FIELD_SERVICE)) {
      return null;
    }
    EntityInterface<?> pipelineEntity =
        Entity.getEntity(pipelineRef.getType(), pipelineRef.getId(), FIELD_SERVICE, Include.ALL);
    return pipelineEntity.getService();
  }

  private void insertServiceEdgeIfDistinct(
      EntityReference fromService,
      EntityReference toService,
      LineageDetails entityLineageDetails,
      boolean childRelationExists) {
    if (fromService.getId().equals(toService.getId())) {
      return;
    }
    LineageDetails serviceDetails =
        getOrCreateLineageDetails(
                fromService.getId(), toService.getId(), entityLineageDetails, childRelationExists)
            .withPipeline(null);
    insertLineage(fromService, toService, serviceDetails);
  }

  private void addDomainLineage(
      EntityInterface<?> fromEntity,
      EntityInterface<?> toEntity,
      LineageDetails entityLineageDetails,
      boolean childRelationExists) {

    if (!shouldAddDomainsLineage(fromEntity, toEntity)) {
      return;
    }

    List<EntityReference> fromDomains = listOrEmpty(fromEntity.getDomains());
    List<EntityReference> toDomains = listOrEmpty(toEntity.getDomains());
    lockDomainPairsRead(fromEntity, fromDomains, toDomains);

    for (EntityReference fromDomain : fromDomains) {
      for (EntityReference toDomain : toDomains) {
        if (!fromDomain.getId().equals(toDomain.getId())) {
          LineageDetails domainLineageDetails =
              getOrCreateLineageDetails(
                      fromDomain.getId(),
                      toDomain.getId(),
                      entityLineageDetails,
                      childRelationExists)
                  .withPipeline(null);
          insertLineage(fromDomain, toDomain, domainLineageDetails);
        }
      }
    }
  }

  private void addDataProductsLineage(
      EntityInterface<?> fromEntity,
      EntityInterface<?> toEntity,
      LineageDetails entityLineageDetails,
      boolean childRelationExists) {

    if (!shouldAddDataProductLineage(fromEntity, toEntity)) {
      return;
    }

    for (EntityReference fromEntityRef : fromEntity.getDataProducts()) {
      for (EntityReference toEntityRef : toEntity.getDataProducts()) {
        if (!fromEntityRef.getId().equals(toEntityRef.getId())) {
          LineageDetails dataProductsLineageDetails =
              getOrCreateLineageDetails(
                      fromEntityRef.getId(),
                      toEntityRef.getId(),
                      entityLineageDetails,
                      childRelationExists)
                  .withPipeline(null);
          insertLineage(fromEntityRef, toEntityRef, dataProductsLineageDetails);
        }
      }
    }
  }

  private boolean shouldAddDataProductLineage(
      EntityInterface<?> fromEntity, EntityInterface<?> toEntity) {
    return Entity.entityHasField(fromEntity.getEntityReference().getType(), FIELD_DATA_PRODUCTS)
        && Entity.entityHasField(toEntity.getEntityReference().getType(), FIELD_DATA_PRODUCTS)
        && !nullOrEmpty(fromEntity.getDataProducts())
        && !nullOrEmpty(toEntity.getDataProducts());
  }

  private boolean shouldAddDomainsLineage(
      EntityInterface<?> fromEntity, EntityInterface<?> toEntity) {
    return Entity.entityHasField(fromEntity.getEntityReference().getType(), FIELD_DOMAINS)
        && Entity.entityHasField(toEntity.getEntityReference().getType(), FIELD_DOMAINS)
        && !nullOrEmpty(fromEntity.getDomains())
        && !nullOrEmpty(toEntity.getDomains());
  }

  private boolean shouldAddServiceLineage(
      EntityInterface<?> fromEntity, EntityInterface<?> toEntity) {
    return Entity.entityHasField(fromEntity.getEntityReference().getType(), FIELD_SERVICE)
        && Entity.entityHasField(toEntity.getEntityReference().getType(), FIELD_SERVICE)
        && fromEntity.getService() != null
        && toEntity.getService() != null;
  }

  private LineageDetails getOrCreateLineageDetails(
      UUID fromId, UUID toId, LineageDetails entityLineageDetails, boolean childRelationExists) {

    CollectionDAO.EntityRelationshipObject existingRelation =
        dao.relationshipDAO().getRecord(fromId, toId, Relationship.UPSTREAM.ordinal());

    if (existingRelation != null) {
      LineageDetails lineageDetails =
          JsonUtils.readValue(existingRelation.getJson(), LineageDetails.class)
              .withPipeline(entityLineageDetails.getPipeline());
      if (!childRelationExists) {
        lineageDetails.withAssetEdges(nullOrDefault(lineageDetails.getAssetEdges(), 0) + 1);
      }
      return lineageDetails;
    }

    return new LineageDetails()
        .withCreatedAt(entityLineageDetails.getCreatedAt())
        .withCreatedBy(entityLineageDetails.getCreatedBy())
        .withUpdatedAt(entityLineageDetails.getUpdatedAt())
        .withUpdatedBy(entityLineageDetails.getUpdatedBy())
        .withSource(LineageDetails.Source.CHILD_ASSETS)
        .withPipeline(entityLineageDetails.getPipeline())
        .withAssetEdges(1);
  }

  private void insertLineage(
      EntityReference from, EntityReference to, LineageDetails lineageDetails) {
    dao.relationshipDAO()
        .insert(
            from.getId(),
            to.getId(),
            from.getType(),
            to.getType(),
            Relationship.UPSTREAM.ordinal(),
            JsonUtils.pojoToJson(lineageDetails));
    LineageStores.writeTables(
        tables ->
            tables.report(new EdgeEnds(from, to), lineageDetails, lineageDetails.getUpdatedBy()));
    addLineageToSearch(from, to, lineageDetails);

    // Add lineage to RDF
    if (RdfUpdater.isEnabled()) {
      EntityRelationship lineageRelationship =
          new EntityRelationship()
              .withFromEntity(from.getType())
              .withFromId(from.getId())
              .withToEntity(to.getType())
              .withToId(to.getId())
              .withRelationshipType(Relationship.UPSTREAM);
      RdfUpdater.addRelationship(lineageRelationship);
    }
  }

  private String getExtendedLineageFields(boolean service, boolean domain, boolean dataProducts) {
    StringBuilder fieldsBuilder = new StringBuilder();

    if (service) {
      fieldsBuilder.append(FIELD_SERVICE);
      fieldsBuilder.append(",");
    }
    if (domain) {
      fieldsBuilder.append(FIELD_DOMAINS);
      fieldsBuilder.append(",");
    }
    if (dataProducts) {
      fieldsBuilder.append(FIELD_DATA_PRODUCTS);
    }
    return fieldsBuilder.toString();
  }

  private void addLineageToSearch(
      EntityReference fromEntity, EntityReference toEntity, LineageDetails lineageDetails) {
    if (isDomainPair(fromEntity, toEntity)) {
      LineageUtil.syncLineageEdgeToSearch(fromEntity, toEntity);
    } else {
      // For lineage from -> to (not stored) since the doc itself is the toEntity
      final EsLineageData edge =
          buildEntityLineageData(fromEntity, toEntity, lineageDetails).withToEntity(null);
      LineageUtil.addAfterCommit(
          () -> LineageUtil.writeEdgesInto(toEntity, List.of(edge), true), toEntity, edge);
      LineageUtil.runAfterCommit(
          () -> invalidateLineageCacheForEdge(fromEntity, toEntity), toEntity);
    }
  }

  private void invalidateLineageCacheForEdge(EntityReference from, EntityReference to) {
    LineageUtil.invalidateLineageCaches(from, to);
  }

  /**
   * Locks for a write to {@code from -> to}. A rollup written directly (an edge between two
   * domains) also takes its pair's stripe, the lock the rollup writers of that pair hold.
   */
  private static void lockEdgeWrite(EntityReference from, EntityReference to) {
    LineageDomainCoordinator.lockEdgeWrite(from.getId(), to.getId());
    if (isDomainPair(from, to)) {
      LineageDomainCoordinator.lockDomainPairs(List.of(new DomainPair(from.getId(), to.getId())));
    }
  }

  /** Locks the pairs an edge between these ends counts into, before their rollups are read. */
  private static void lockDomainPairsRead(
      EntityInterface<?> fromEntity,
      List<EntityReference> fromDomains,
      List<EntityReference> toDomains) {
    LineageDomainCoordinator.lockDomainPairs(domainPairs(fromDomains, toDomains));
    LineageDomainCoordinator.reach(
        LineageDomainCoordinator.Stage.LINEAGE_DOMAINS_READ, fromEntity.getId());
  }

  private static boolean isDomainPair(EntityReference from, EntityReference to) {
    return Entity.DOMAIN.equals(from.getType()) && Entity.DOMAIN.equals(to.getType());
  }

  /** The distinct pairs of different domains an edge between these ends counts into. */
  private static List<DomainPair> domainPairs(
      List<EntityReference> fromDomains, List<EntityReference> toDomains) {
    List<DomainPair> pairs = new ArrayList<>();
    for (EntityReference fromDomain : fromDomains) {
      for (EntityReference toDomain : toDomains) {
        if (fromDomain != null
            && toDomain != null
            && !fromDomain.getId().equals(toDomain.getId())) {
          pairs.add(new DomainPair(fromDomain.getId(), toDomain.getId()));
        }
      }
    }
    return pairs;
  }

  /**
   * An end's domains are read from the database: under the lock, a domain write that just committed
   * may not have evicted the cached copy yet, and what is read in this transaction must not be
   * cached.
   */
  private static EntityInterface<?> readFresh(EntityReference ref, String fields) {
    try (FreshReadScope.Handle freshRead = FreshReadScope.enter();
        EntityCacheBypass.Handle cacheBypass = EntityCacheBypass.skip()) {
      return Entity.getEntity(ref.getType(), ref.getId(), fields, Include.ALL);
    }
  }

  private static void invalidateCachedEdgeAfterCommit(EntityReference from, EntityReference to) {
    LineageUtil.runAfterCommit(
        () -> {
          var cachedLineage = org.openmetadata.service.cache.CacheBundle.getCachedLineage();
          if (cachedLineage != null) {
            cachedLineage.invalidateEdge(from.getId(), to.getId());
          }
        },
        to);
  }

  public static RelationshipRef buildEntityRefLineage(EntityReference entityRef) {
    return new RelationshipRef()
        .withId(entityRef.getId())
        .withType(entityRef.getType())
        .withFullyQualifiedName(entityRef.getFullyQualifiedName())
        .withFqnHash(FullyQualifiedName.buildHash(entityRef.getFullyQualifiedName()));
  }

  public static EsLineageData buildEntityLineageData(
      EntityReference fromEntity, EntityReference toEntity, LineageDetails lineageDetails) {
    EsLineageData lineageData =
        new EsLineageData()
            .withDocId(getDocumentIdWithFqn(fromEntity, toEntity, lineageDetails))
            .withDocUniqueId(getDocumentUniqueId(fromEntity, toEntity))
            .withFromEntity(buildEntityRefLineage(fromEntity));
    if (lineageDetails != null) {
      // Add Pipeline Details
      addPipelineDetails(lineageData, lineageDetails.getPipeline());
      lineageData.setDescription(nullOrDefault(lineageDetails.getDescription(), null));
      lineageData.setColumns(collectionOrDefault(lineageDetails.getColumnsLineage(), null));
      lineageData.setSqlQuery(nullOrDefault(lineageDetails.getSqlQuery(), null));
      lineageData.setSource(nullOrDefault(lineageDetails.getSource().value(), null));
      lineageData.setCreatedAt(nullOrDefault(lineageDetails.getCreatedAt(), null));
      lineageData.setCreatedBy(nullOrDefault(lineageDetails.getCreatedBy(), null));
      lineageData.setUpdatedAt(nullOrDefault(lineageDetails.getUpdatedAt(), null));
      lineageData.setUpdatedBy(nullOrDefault(lineageDetails.getUpdatedBy(), null));
      lineageData.setAssetEdges(nullOrDefault(lineageDetails.getAssetEdges(), null));
      lineageData.setTempLineageTables(
          collectionOrDefault(lineageDetails.getTempLineageTables(), null));
    }
    return lineageData;
  }

  private static String getDocumentIdWithFqn(
      EntityReference fromEntity, EntityReference toEntity, LineageDetails lineageDetails) {
    if (lineageDetails != null && !nullOrEmpty(lineageDetails.getPipeline())) {
      EntityReference ref = lineageDetails.getPipeline();
      return String.format(
          "%s--->%s:%s--->%s",
          fromEntity.getFullyQualifiedName(),
          ref.getType(),
          ref.getId(),
          toEntity.getFullyQualifiedName());
    } else {
      return String.format(
          "%s--->%s", fromEntity.getFullyQualifiedName(), toEntity.getFullyQualifiedName());
    }
  }

  public static String getDocumentUniqueId(EntityReference fromEntity, EntityReference toEntity) {
    return String.format("%s--->%s", fromEntity.getId().toString(), toEntity.getId().toString());
  }

  /**
   * The edge pipeline a write newly links and therefore must be authorized to view, or null when no
   * view check is owed. A pipeline the stored edge already carries is not re-checked: ingestion
   * re-sends it on every write and it may have been deleted since. A non-pipeline type needs no
   * view check here because the repository refuses to store it at all.
   */
  public static EntityReference newlyLinkedEdgePipeline(
      EntityReference requested, LineageDetails storedDetails) {
    EntityReference stored = storedDetails == null ? null : storedDetails.getPipeline();
    boolean isLinkable =
        requested != null && LineageEdgePipeline.isSupportedType(requested.getType());
    boolean isAlreadyOnEdge =
        isLinkable && stored != null && Objects.equals(stored.getId(), requested.getId());
    return isLinkable && !isAlreadyOnEdge ? requested : null;
  }

  public static void addPipelineDetails(EsLineageData lineageData, EntityReference pipelineRef) {
    // An edge stored before pipelines were restricted can still name another entity type: it is
    // indexed without that entity, never with a copy of it.
    if (nullOrEmpty(pipelineRef) || !LineageEdgePipeline.isSupportedType(pipelineRef.getType())) {
      lineageData.setPipeline(null);
    } else {
      Pair<String, Map<String, Object>> pipelineOrStoredProcedure =
          getPipelineOrStoredProcedure(
              pipelineRef, List.of("changeDescription", "incrementalChangeDescription"));
      lineageData.setPipelineEntityType(pipelineOrStoredProcedure.getLeft());
      lineageData.setPipeline(pipelineOrStoredProcedure.getRight());
    }
  }

  public static Pair<String, Map<String, Object>> getPipelineOrStoredProcedure(
      EntityReference pipelineRef, List<String> fieldsToRemove) {
    Map<String, Object> pipelineMap;
    if (pipelineRef.getType().equals(PIPELINE)) {
      pipelineMap =
          JsonUtils.getMap(
              Entity.getEntity(pipelineRef, "pipelineStatus,tags,owners", Include.ALL));
    } else {
      pipelineMap = JsonUtils.getMap(Entity.getEntity(pipelineRef, "tags,owners", Include.ALL));
    }

    // Remove fields
    fieldsToRemove.forEach(pipelineMap::remove);

    // Add fqnHash
    pipelineMap.put(
        "fqnHash",
        FullyQualifiedName.buildHash((String) pipelineMap.get(Entity.FIELD_FULLY_QUALIFIED_NAME)));
    return Pair.of(pipelineRef.getType(), pipelineMap);
  }

  /**
   * The PATCH rule: resolves the patched pipeline against the row the patch is about to replace,
   * then hands the one it newly links to {@code authorizeNewlyLinkedPipeline}. Both decisions read
   * that same row, so the pipeline written is the one checked, or one the row already carried. A PUT
   * checks before it resolves instead; see {@link #addLineage(AddLineage, String, Consumer)}.
   */
  private static void linkEdgePipeline(
      LineageDetails incoming,
      LineageDetails prior,
      Consumer<EntityReference> authorizeNewlyLinkedPipeline) {
    resolveLinkedPipeline(incoming, prior);
    authorizeNewlyLinkedPipeline.accept(newlyLinkedEdgePipeline(incoming.getPipeline(), prior));
  }

  private static void resolveLinkedPipeline(LineageDetails incoming, LineageDetails prior) {
    if (incoming.getPipeline() != null) {
      EntityReference stored = prior == null ? null : prior.getPipeline();
      incoming.withPipeline(resolveEdgePipeline(incoming.getPipeline(), stored));
    }
  }

  /**
   * Resolves the pipeline a lineage write carries. Ingestion copies an edge's stored pipeline onto
   * writes that carry none, so a pipeline the edge already references is kept even if it was
   * deleted after the edge was written, and dropped once it no longer exists. Only a pipeline newly
   * linked to the edge must exist and not be deleted. See {@link
   * LineageEdgePipeline#isSupportedType} for the types allowed.
   */
  private static EntityReference resolveEdgePipeline(
      EntityReference requested, EntityReference stored) {
    boolean isAlreadyOnEdge = stored != null && Objects.equals(stored.getId(), requested.getId());
    if (!LineageEdgePipeline.isSupportedType(requested.getType())) {
      return rejectUnsupportedPipeline(requested, isAlreadyOnEdge);
    }
    return isAlreadyOnEdge
        ? findPipelineIncludingDeleted(requested)
        : Entity.getEntityReferenceById(
            requested.getType(), requested.getId(), Include.NON_DELETED);
  }

  /**
   * A new link to an unsupported entity type is refused. One the edge already carries predates the
   * restriction, and since ingestion re-sends an edge's stored pipeline, refusing it would fail
   * every later write of the edge: it is dropped instead, which also clears the copy from search.
   */
  private static EntityReference rejectUnsupportedPipeline(
      EntityReference requested, boolean isAlreadyOnEdge) {
    if (!isAlreadyOnEdge) {
      throw new IllegalArgumentException(
          String.format(
              "Lineage pipeline must be a %s or a %s, not a %s",
              PIPELINE, STORED_PROCEDURE, requested.getType()));
    }
    LOG.warn(
        "Dropping {} {} from a lineage edge: only a {} or a {} may annotate an edge",
        requested.getType(),
        requested.getId(),
        PIPELINE,
        STORED_PROCEDURE);
    return null;
  }

  private static EntityReference findPipelineIncludingDeleted(EntityReference pipelineRef) {
    try {
      return Entity.getEntityReferenceById(pipelineRef.getType(), pipelineRef.getId(), Include.ALL);
    } catch (EntityNotFoundException e) {
      LOG.debug(
          "Dropping pipeline {} from lineage edge, it no longer exists: {}",
          pipelineRef.getId(),
          e.getMessage());
      return null;
    }
  }

  String validateLineageDetails(EntityReference from, EntityReference to, LineageDetails details) {
    if (details == null) {
      return null;
    }
    final List<ColumnLineage> columnsLineage = details.getColumnsLineage();

    if (columnsLineage != null && !columnsLineage.isEmpty()) {
      final Set<String> fromColumns = getChildrenNames(from);
      final Set<String> toColumns = getChildrenNames(to);
      final List<ColumnLineage> filteredColumnLineage = new ArrayList<>();
      for (final ColumnLineage columnLineage : columnsLineage) {
        if (!toColumns.contains(
            columnLineage.getToColumn().replace(to.getFullyQualifiedName() + ".", ""))) {
          LOG.debug("Invalid toColumn: {}", columnLineage.getToColumn());
          continue;
        }
        List<String> filteredFromColumns = new ArrayList<>();
        boolean updateFromColumns = false;
        for (String fromColumn : columnLineage.getFromColumns()) {
          if (!fromColumns.contains(fromColumn.replace(from.getFullyQualifiedName() + ".", ""))) {
            LOG.debug("Invalid fromColumn: {}", fromColumn);
            updateFromColumns = true;
            continue;
          }
          filteredFromColumns.add(fromColumn);
        }
        if (updateFromColumns) {
          columnLineage.setFromColumns(filteredFromColumns);
        }
        if (!filteredFromColumns.isEmpty()) {
          filteredColumnLineage.add(columnLineage);
        }
      }
      details.setColumnsLineage(filteredColumnLineage);
    }
    return JsonUtils.pojoToJson(details);
  }

  public final String exportCsv(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      boolean deleted,
      String entityType)
      throws IOException {
    return exportCsv(fqn, upstreamDepth, downstreamDepth, queryFilter, deleted, entityType, null);
  }

  public final String exportCsv(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      boolean deleted,
      String entityType,
      SubjectContext subjectContext)
      throws IOException {
    return exportCsv(
        fqn,
        upstreamDepth,
        downstreamDepth,
        queryFilter,
        deleted,
        entityType,
        null,
        subjectContext);
  }

  public final String exportCsv(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      boolean deleted,
      String entityType,
      UUID rootId,
      SubjectContext subjectContext)
      throws IOException {
    CsvDocumentation documentation = getCsvDocumentation("lineage", false);
    List<CsvHeader> headers = documentation.getHeaders();
    SearchLineageRequest request =
        SearchRepository.exportRequest(
            fqn, upstreamDepth, downstreamDepth, queryFilter, deleted, entityType, rootId);
    SearchLineageResult result = lineageToExport(request, subjectContext);
    CsvFile csvFile = new CsvFile().withHeaders(headers);

    addRecords(csvFile, result.getUpstreamEdges().values().stream().toList());
    addRecords(csvFile, result.getDownstreamEdges().values().stream().toList());
    return CsvUtil.formatCsv(csvFile);
  }

  @Getter
  private static class ColumnMapping {
    String fromChildFQN;
    String toChildFQN;

    ColumnMapping(String from, String to) {
      this.fromChildFQN = from;
      this.toChildFQN = to;
    }
  }

  public final String exportCsvAsync(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      String entityType,
      boolean deleted) {
    return exportCsvAsync(
        fqn, upstreamDepth, downstreamDepth, queryFilter, entityType, deleted, null, null, null);
  }

  public final String exportCsvAsync(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      String entityType,
      boolean deleted,
      Long startTime,
      Long endTime) {
    return exportCsvAsync(
        fqn,
        upstreamDepth,
        downstreamDepth,
        queryFilter,
        entityType,
        deleted,
        startTime,
        endTime,
        null);
  }

  public final String exportCsvAsync(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      String entityType,
      boolean deleted,
      Long startTime,
      Long endTime,
      SubjectContext subjectContext) {
    return exportCsvAsync(
        fqn,
        upstreamDepth,
        downstreamDepth,
        queryFilter,
        entityType,
        null,
        deleted,
        startTime,
        endTime,
        subjectContext);
  }

  public final String exportCsvAsync(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      String entityType,
      UUID rootId,
      boolean deleted,
      Long startTime,
      Long endTime,
      SubjectContext subjectContext) {
    try {
      SearchLineageRequest request =
          SearchRepository.exportRequest(
                  fqn, upstreamDepth, downstreamDepth, queryFilter, deleted, entityType, rootId)
              .withStartTime(startTime)
              .withEndTime(endTime)
              .withDirection(null);
      return renderLineageCsv(lineageToExport(request, subjectContext), false);
    } catch (IOException e) {
      throw CSVExportException.byMessage("Failed to export lineage data to CSV", e.getMessage());
    }
  }

  public final String exportColumnImpactCsvAsync(
      ColumnImpactExportArgs args, UUID rootId, SubjectContext subjectContext) {
    LineageDirection direction = args.getDirection();
    SearchLineageRequest request =
        SearchRepository.exportRequest(
                args.getFqn(),
                direction == LineageDirection.UPSTREAM ? args.getDepth() : 0,
                direction == LineageDirection.DOWNSTREAM ? args.getDepth() : 0,
                args.getQueryFilter(),
                false,
                args.getEntityType(),
                rootId)
            .withStartTime(args.getStartTime())
            .withEndTime(args.getEndTime())
            .withDirection(direction)
            .withColumnFilter(args.getColumnFilter())
            .withPreservePaths(true);
    try {
      return renderLineageCsv(lineageToExport(request, subjectContext), true);
    } catch (IOException e) {
      throw CSVExportException.byMessage("Failed to export lineage data to CSV", e.getMessage());
    }
  }

  /** All of the lineage the caller may see, with what a CSV row shows of each asset. */
  private static SearchLineageResult lineageToExport(
      final SearchLineageRequest request, final SubjectContext subjectContext) throws IOException {
    final Optional<SearchLineageResult> answer =
        LineageGraphs.ask(subjectContext, graphs -> graphs.whole(request, CSV_FIELDS));
    return answer.isPresent()
        ? answer.get()
        : SearchLineagePermissionFilter.filterLineageFor(
            subjectContext, exportFromSearch(request, subjectContext), request);
  }

  private static SearchLineageResult exportFromSearch(
      final SearchLineageRequest request, final SubjectContext subjectContext) throws IOException {
    return request.getDirection() == null
        ? Entity.getSearchRepository().searchLineage(request, subjectContext)
        : Entity.getSearchRepository().searchLineageWithDirection(request, subjectContext);
  }

  private String renderLineageCsv(final SearchLineageResult lineage, final boolean columnsOnly)
      throws IOException {
    final JsonNode rootNode = JsonUtils.valueToTree(lineage);
    final Map<String, JsonNode> entityMap = new HashMap<>();
    for (final JsonNode node : rootNode.path("nodes")) {
      final JsonNode entityNode = node.path("entity");
      entityMap.put(entityNode.path("id").asText(), entityNode);
    }
    final StringWriter csvContent = new StringWriter();
    final CSVWriter csvWriter = new CSVWriter(csvContent);
    csvWriter.writeNext(LINEAGE_CSV_HEADERS);
    writeEdge(csvWriter, entityMap, rootNode.path("upstreamEdges"), columnsOnly);
    writeEdge(csvWriter, entityMap, rootNode.path("downstreamEdges"), columnsOnly);
    csvWriter.close();
    return csvContent.toString();
  }

  private void writeEdge(
      CSVWriter csvWriter, Map<String, JsonNode> entityMap, JsonNode edges, boolean columnsOnly) {
    for (JsonNode edge : edges) {
      String fromEntityId = edge.path("fromEntity").path("id").asText();
      String toEntityId = edge.path("toEntity").path("id").asText();

      JsonNode fromEntity = entityMap.getOrDefault(fromEntityId, null);
      JsonNode toEntity = entityMap.getOrDefault(toEntityId, null);

      if (fromEntity == null || toEntity == null) {
        LOG.error(
            "Entity not found for IDs: fromEntityId={}, toEntityId={}", fromEntityId, toEntityId);
        continue;
      }

      Map<String, String> baseRow = new HashMap<>();
      baseRow.put("fromEntityFQN", getText(fromEntity, FIELD_FULLY_QUALIFIED_NAME));
      baseRow.put("fromServiceName", getText(fromEntity.path(FIELD_SERVICE), FIELD_NAME));
      baseRow.put("fromServiceType", getText(fromEntity, "serviceType"));
      baseRow.put("fromOwners", getOwners(fromEntity.path(FIELD_OWNERS)));
      baseRow.put("fromDomain", getDomainFQN(fromEntity.path(FIELD_DOMAINS)));
      baseRow.put("fromEntityDisplayName", getText(fromEntity, FIELD_DISPLAY_NAME));

      baseRow.put("toEntityFQN", getText(toEntity, FIELD_FULLY_QUALIFIED_NAME));
      baseRow.put("toServiceName", getText(toEntity.path(FIELD_SERVICE), FIELD_NAME));
      baseRow.put("toServiceType", getText(toEntity, "serviceType"));
      baseRow.put("toOwners", getOwners(toEntity.path(FIELD_OWNERS)));
      baseRow.put("toDomain", getDomainFQN(toEntity.path(FIELD_DOMAINS)));
      baseRow.put("toEntityDisplayName", getText(toEntity, FIELD_DISPLAY_NAME));

      JsonNode columns = edge.path("columns");
      JsonNode pipeline = edge.path("pipeline");

      if (columns.isArray() && !columns.isEmpty()) {
        // Process column mappings
        List<ColumnMapping> columnMappings = extractColumnMappingsFromEdge(columns);
        for (ColumnMapping mapping : columnMappings) {
          writeCsvRow(
              csvWriter,
              baseRow,
              mapping.getFromChildFQN(),
              mapping.getToChildFQN(),
              "",
              "",
              "",
              "",
              "",
              "",
              "",
              "");
          LOG.debug(
              "Exported ColumnMapping: from='{}', to='{}'",
              mapping.getFromChildFQN(),
              mapping.getToChildFQN());
        }
      } else if (!columnsOnly && !pipeline.isMissingNode() && !pipeline.isNull()) {
        writePipelineRow(csvWriter, baseRow, pipeline);
      } else if (!columnsOnly) {
        writeCsvRow(csvWriter, baseRow, "", "", "", "", "", "", "", "", "", "");
      }
    }
  }

  private void writePipelineRow(
      CSVWriter csvWriter, Map<String, String> baseRow, JsonNode pipeline) {
    String pipelineName = getText(pipeline, FIELD_NAME);
    String pipelineDisplayName = getText(pipeline, FIELD_DISPLAY_NAME);
    String pipelineType = getText(pipeline, "serviceType");
    String pipelineDescription = getText(pipeline, FIELD_DESCRIPTION);
    String pipelineOwners = getOwners(pipeline.path(FIELD_OWNERS));
    String pipelineServiceName = getText(pipeline.path(FIELD_SERVICE), FIELD_NAME);
    String pipelineServiceType = getText(pipeline, "serviceType");
    String pipelineDomain = getDomainFQN(pipeline.path(FIELD_DOMAINS));

    writeCsvRow(
        csvWriter,
        baseRow,
        "",
        "",
        pipelineName,
        pipelineDisplayName,
        pipelineType,
        pipelineDescription,
        pipelineOwners,
        pipelineDomain,
        pipelineServiceName,
        pipelineServiceType);
    LOG.debug("Exported Pipeline Information: {}", pipelineName);
  }

  private static void writeCsvRow(
      CSVWriter csvWriter,
      Map<String, String> baseRow,
      String fromChildFQN,
      String toChildFQN,
      String pipelineName,
      String pipelineDisplayName,
      String pipelineType,
      String pipelineDescription,
      String pipelineOwners,
      String pipelineDomain,
      String pipelineServiceName,
      String pipelineServiceType) {
    String[] row = {
      baseRow.getOrDefault("fromEntityFQN", ""),
      baseRow.getOrDefault("fromServiceName", ""),
      baseRow.getOrDefault("fromServiceType", ""),
      baseRow.getOrDefault("fromOwners", ""),
      baseRow.getOrDefault("fromDomain", ""),
      baseRow.getOrDefault("toEntityFQN", ""),
      baseRow.getOrDefault("toServiceName", ""),
      baseRow.getOrDefault("toServiceType", ""),
      baseRow.getOrDefault("toOwners", ""),
      baseRow.getOrDefault("toDomain", ""),
      fromChildFQN,
      toChildFQN,
      pipelineName,
      pipelineDisplayName,
      pipelineType,
      pipelineDescription,
      pipelineOwners,
      pipelineDomain,
      pipelineServiceName,
      pipelineServiceType,
      baseRow.getOrDefault("fromEntityDisplayName", ""),
      baseRow.getOrDefault("toEntityDisplayName", "")
    };
    // Cells are user-controlled, so formula triggers are escaped (e.g. a =HYPERLINK description).
    csvWriter.writeNext(Arrays.stream(row).map(CsvUtil::neutralizeFormula).toArray(String[]::new));
  }

  private static String getText(JsonNode node, String fieldName) {
    if (node != null && node.has(fieldName)) {
      JsonNode fieldNode = node.get(fieldName);
      return fieldNode.isNull() ? "" : fieldNode.asText();
    }
    return "";
  }

  private static String getOwners(JsonNode ownersNode) {
    if (ownersNode != null && ownersNode.isArray()) {
      List<String> ownersList = new ArrayList<>();
      for (JsonNode owner : ownersNode) {
        String ownerName = getText(owner, "displayName");
        if (!ownerName.isEmpty()) {
          ownersList.add(ownerName);
        }
      }
      return String.join(";", ownersList);
    }
    return "";
  }

  private static String getDomainFQN(JsonNode domainNode) {
    if (domainNode != null && domainNode.has("fullyQualifiedName")) {
      JsonNode fqnNode = domainNode.get("fullyQualifiedName");
      return fqnNode.isNull() ? "" : fqnNode.asText();
    }
    return "";
  }

  private static List<ColumnMapping> extractColumnMappingsFromEdge(JsonNode columnsNode) {
    List<ColumnMapping> mappings = new ArrayList<>();
    if (columnsNode != null && columnsNode.isArray()) {
      for (JsonNode columnMapping : columnsNode) {
        JsonNode fromColumns = columnMapping.path("fromColumns");
        String toColumn = columnMapping.path("toColumn").asText().trim();

        if (fromColumns.isArray() && !toColumn.isEmpty()) {
          for (JsonNode fromColumn : fromColumns) {
            String fromChildFQN = fromColumn.asText().trim();
            if (!fromChildFQN.isEmpty()) {
              mappings.add(new ColumnMapping(fromChildFQN, toColumn));
            }
          }
        }
      }
    }
    return mappings;
  }

  private String getStringOrNull(Map<String, Object> map, String key) {
    return nullOrEmpty(map.get(key)) ? "" : map.get(key).toString();
  }

  private String getStringOrNull(Map<String, Object> map, String key, String nestedKey) {
    return nullOrEmpty(map.get(key))
        ? ""
        : getStringOrNull((Map<String, Object>) map.get(key), nestedKey);
  }

  private String getStringOrNull(String value) {
    return nullOrEmpty(value) ? "" : value;
  }

  private String processColumnLineage(List<ColumnLineage> columns) {
    if (nullOrEmpty(columns)) {
      return "";
    }

    StringBuilder str = new StringBuilder();
    for (ColumnLineage colLineage : columns) {
      for (String fromColumn : colLineage.getFromColumns()) {
        str.append(fromColumn);
        str.append(":");
        str.append(colLineage.getToColumn());
        str.append(";");
      }
    }
    return str.substring(0, str.toString().length() - 1);
  }

  protected void addRecords(CsvFile csvFile, List<EsLineageData> edges) {
    List<List<String>> finalRecordList = csvFile.getRecords();
    for (EsLineageData data : edges) {
      List<String> recordList = new ArrayList<>();
      Map<String, Object> pipeline =
          nullOrEmpty(data.getPipeline()) ? new HashMap<>() : JsonUtils.getMap(data.getPipeline());
      addField(recordList, getStringOrNull(data.getFromEntity().getId().toString()));
      addField(recordList, getStringOrNull(data.getFromEntity().getType()));
      addField(recordList, getStringOrNull(data.getFromEntity().getFullyQualifiedName()));
      addField(recordList, getStringOrNull(data.getToEntity().getId().toString()));
      addField(recordList, getStringOrNull(data.getToEntity().getType()));
      addField(recordList, getStringOrNull(data.getToEntity().getFullyQualifiedName()));
      addField(recordList, getStringOrNull(data.getDescription()));
      addField(recordList, getStringOrNull(pipeline, "pipeline", "id"));
      addField(recordList, getStringOrNull(pipeline, "pipeline", "fullyQualifiedName"));
      addField(recordList, getStringOrNull(pipeline, "pipeline", "displayName"));
      addField(recordList, processColumnLineage(data.getColumns()));
      addField(recordList, getStringOrNull(data.getSqlQuery()));
      addField(recordList, getStringOrNull(data.getSource()));
      finalRecordList.add(recordList);
    }
    csvFile.withRecords(finalRecordList);
  }

  private Set<String> getChildrenNames(EntityReference entityReference) {
    String entityType = entityReference.getType();
    Set<String> result;
    if (DASHBOARD.equals(entityType)) {
      result = getDashboardChartNames(entityReference);
    } else if (METRIC.equals(entityType)) {
      result = getMetricColumnName(entityReference);
    } else if (ChildFieldResolver.supports(entityType)) {
      result = getRegistryChildrenNames(entityReference, entityType);
    } else {
      LOG.info("Column level lineage is not supported for {}", entityType);
      result = new HashSet<>();
    }
    return result;
  }

  /**
   * Reads the stored entity, whose JSON keeps every registry type's child containers and their
   * names. Asking for the container fields would also load the children's tags (a table's columns
   * field does), once per end on every column lineage write, for names that never need them.
   */
  private Set<String> getRegistryChildrenNames(EntityReference entityReference, String entityType) {
    EntityInterface<?> parent =
        Entity.getEntityRepository(entityType).find(entityReference.getId(), Include.NON_DELETED);
    return CommonUtil.getChildrenNames(
        ChildFieldResolver.childrenOf(parent, entityType),
        "getChildren",
        parent.getFullyQualifiedName());
  }

  /**
   * A metric has no columns of its own, it <i>is</i> the leaf a column feeds, for example Total
   * Sales = sum(Sales.Amount). So the metric's own FQN is its single valid column endpoint. Names
   * here are relative to the parent FQN, and stripping "&lt;metricFqn&gt;." off "&lt;metricFqn&gt;"
   * is a no-op, hence the full FQN.
   *
   * <p>singleton, not Set.of: it tolerates a null FQN instead of throwing, and a singleton holding
   * null rejects every toColumn, which is the behaviour we want there.
   */
  private Set<String> getMetricColumnName(EntityReference entityReference) {
    return Collections.singleton(entityReference.getFullyQualifiedName());
  }

  /**
   * Charts stay an explicit carve-out rather than a registry entry: a chart is a separate entity
   * with its own RBAC, referenced by the dashboard, not an inline child collection.
   */
  private Set<String> getDashboardChartNames(EntityReference entityReference) {
    Dashboard dashboard =
        Entity.getEntity(DASHBOARD, entityReference.getId(), "charts", Include.NON_DELETED);
    Set<String> result = new HashSet<>();
    for (EntityReference chart : listOrEmpty(dashboard.getCharts())) {
      result.add(
          chart.getFullyQualifiedName().replace(dashboard.getFullyQualifiedName() + ".", ""));
    }
    return result;
  }

  @Transaction
  public boolean deleteLineageByFQN(
      String fromEntity, String fromFQN, String toEntity, String toFQN, String deletedBy) {
    EntityReference from = Entity.getEntityReferenceByName(fromEntity, fromFQN, Include.ALL);
    EntityReference to = Entity.getEntityReferenceByName(toEntity, toFQN, Include.ALL);
    return deleteEdge(from, to, deletedBy);
  }

  @Transaction
  public void deleteLineageBySource(UUID toId, String toEntity, String source, String deletedBy) {
    replaceLineageBySource(
        new EntityReference().withId(toId).withType(toEntity),
        source,
        ReportedBatch.empty(),
        deletedBy);
  }

  /** Deletes what {@code source} reported into the target, or as run by it, but not {@code batch}. */
  public void replaceLineageBySource(
      final EntityReference target,
      final String source,
      final ReportedBatch batch,
      final String deletedBy) {
    LineageWriteTransaction.run(
        () -> {
          deleteLineageBySourceLocked(target, source, batch, deletedBy);
          return null;
        });
  }

  /**
   * Deletes exactly the edges it says it deleted. They are read again once their locks are held,
   * because another source can take an edge over in between; an edge first reported in between was
   * reported after this delete, and stays.
   */
  private void deleteLineageBySourceLocked(
      final EntityReference target,
      final String source,
      final ReportedBatch batch,
      final String deletedBy) {
    final Set<DomainPair> locked =
        edgesReportedBy(target.getId(), target.getType(), source).stream()
            .map(LineageRepository::pairOf)
            .filter(pair -> !batch.keepsEdge(pair.fromId(), pair.toId()))
            .collect(Collectors.toSet());
    LineageDomainCoordinator.lockEdgeWrites(locked);
    final List<CollectionDAO.EntityRelationshipObject> relations =
        edgesReportedBy(target.getId(), target.getType(), source).stream()
            .filter(edge -> locked.contains(pairOf(edge)))
            .toList();
    for (final CollectionDAO.EntityRelationshipObject edge : relations) {
      final DomainPair pair = pairOf(edge);
      deleteLineageRelationship(
          pair.fromId(), edge.getFromEntity(), pair.toId(), edge.getToEntity());
    }
    LineageStores.writeTables(tables -> tables.removeReported(target.getId(), source, batch));
    processDeletedRelations(relations, deletedBy);
  }

  private List<CollectionDAO.EntityRelationshipObject> edgesReportedBy(
      final UUID toId, final String toEntity, final String source) {
    final boolean runByPipeline =
        source.equals(LineageDetails.Source.PIPELINE_LINEAGE.value())
            || source.equals(LineageDetails.Source.OPEN_LINEAGE.value());
    final int upstream = Relationship.UPSTREAM.ordinal();
    return runByPipeline
        ? dao.relationshipDAO().findLineageBySourcePipeline(toId, toEntity, source, upstream)
        : dao.relationshipDAO().findLineageBySource(toId, toEntity, source, upstream);
  }

  private static DomainPair pairOf(final CollectionDAO.EntityRelationshipObject edge) {
    return new DomainPair(UUID.fromString(edge.getFromId()), UUID.fromString(edge.getToId()));
  }

  @Transaction
  public void deleteLineageBySourceByFQN(
      String toEntity, String toFQN, String source, String deletedBy) {
    EntityReference to = Entity.getEntityReferenceByName(toEntity, toFQN, Include.ALL);
    deleteLineageBySource(to.getId(), to.getType(), source, deletedBy);
  }

  @Transaction
  public boolean deleteLineage(
      String fromEntity, String fromId, String toEntity, String toId, String deletedBy) {
    // Validate from entity
    EntityReference from =
        Entity.getEntityReferenceById(fromEntity, UUID.fromString(fromId), Include.ALL);

    // Validate to entity
    EntityReference to =
        Entity.getEntityReferenceById(toEntity, UUID.fromString(toId), Include.ALL);
    return deleteEdge(from, to, deletedBy);
  }

  private boolean deleteEdge(EntityReference from, EntityReference to, String deletedBy) {
    return LineageWriteTransaction.run(() -> deleteEdgeLocked(from, to, deletedBy));
  }

  private boolean deleteEdgeLocked(EntityReference from, EntityReference to, String deletedBy) {
    lockEdgeWrite(from, to);
    CollectionDAO.EntityRelationshipObject relationshipObject =
        dao.relationshipDAO().getRecord(from.getId(), to.getId(), Relationship.UPSTREAM.ordinal());

    if (!nullOrEmpty(relationshipObject)) {
      // Finally, delete lineage relationship
      boolean result =
          deleteLineageRelationship(from.getId(), from.getType(), to.getId(), to.getType()) > 0;
      LineageDetails lineageDetails =
          JsonUtils.readValue(relationshipObject.getJson(), LineageDetails.class);
      deleteLineageFromSearch(from, to, lineageDetails);

      // Remove lineage from RDF
      if (RdfUpdater.isEnabled()) {
        EntityRelationship lineageRelationship =
            new EntityRelationship()
                .withFromEntity(from.getType())
                .withFromId(from.getId())
                .withToEntity(to.getType())
                .withToId(to.getId())
                .withRelationshipType(Relationship.UPSTREAM);
        RdfUpdater.removeRelationship(lineageRelationship);
      }

      if (result) {
        cleanUpExtendedLineage(from, to, lineageDetails);
        // Direct invalidation of cached lineage rooted at either endpoint of the removed edge.
        invalidateCachedEdgeAfterCommit(from, to);
        emitLineageChangeEvent(
            EventType.ENTITY_LINEAGE_DELETED, from, to, lineageDetails, deletedBy);
        countEdge(lineageDetails, EdgeResult.REMOVED);
      }
      return result;
    }
    return false;
  }

  private void cleanUpExtendedLineage(
      EntityReference from, EntityReference to, LineageDetails lineageDetails) {
    boolean addService = hasField(from, FIELD_SERVICE) && hasField(to, FIELD_SERVICE);
    boolean addDomain = hasField(from, FIELD_DOMAINS) && hasField(to, FIELD_DOMAINS);
    boolean addDataProduct =
        hasField(from, FIELD_DATA_PRODUCTS) && hasField(to, FIELD_DATA_PRODUCTS);

    String fields = getExtendedLineageFields(addService, addDomain, addDataProduct);
    EntityInterface<?> fromEntity = readFresh(from, fields);
    EntityInterface<?> toEntity = readFresh(to, fields);

    cleanUpServiceLineage(fromEntity, toEntity, lineageDetails);
    cleanupListLineage(fromEntity, toEntity, FIELD_DOMAINS, EntityInterface<?>::getDomains);
    cleanUpLineageForDataProducts(
        fromEntity, toEntity, FIELD_DATA_PRODUCTS, EntityInterface<?>::getDataProducts);
  }

  /** Mirrors {@link #addServiceLineage}: releases exactly the edges that edge's insert created. */
  private void cleanUpServiceLineage(
      EntityInterface<?> fromEntity,
      EntityInterface<?> toEntity,
      LineageDetails entityLineageDetails) {
    if (!shouldAddServiceLineage(fromEntity, toEntity)) {
      return;
    }
    if (entityLineageDetails == null || nullOrEmpty(entityLineageDetails.getPipeline())) {
      releaseServiceShape(fromEntity.getService(), toEntity.getService(), null);
      return;
    }
    EntityReference pipelineService = resolveAnnotatorPipelineService(entityLineageDetails);
    if (pipelineService == null) {
      // Both the annotator and its service are gone, so the hops can no longer be named. Releasing
      // with a null service would fall through to the direct edge, which other child edges own, and
      // letting the lookup throw would abort the whole delete. Leave the hops to the 2.0.3 repair.
      LOG.debug("Annotator pipeline is gone, skipping service edge release for this delete");
      return;
    }
    releaseServiceShape(fromEntity.getService(), toEntity.getService(), pipelineService);
  }

  /** Mirror of the insert branches in {@link #addServiceLineage}, for one child edge. */
  private void releaseServiceShape(
      EntityReference fromService, EntityReference toService, EntityReference pipelineService) {
    if (pipelineService != null) {
      cleanUpServiceEdgeIfDistinct(fromService, pipelineService);
      cleanUpServiceEdgeIfDistinct(pipelineService, toService);
      return;
    }
    cleanUpServiceEdgeIfDistinct(fromService, toService);
  }

  private void cleanUpServiceEdgeIfDistinct(
      EntityReference fromService, EntityReference toService) {
    if (fromService.getId().equals(toService.getId())) {
      return;
    }
    processExtendedLineageCleanup(fromService, toService);
  }

  private boolean hasField(EntityReference entity, String field) {
    return Entity.entityHasField(entity.getType(), field);
  }

  private void cleanupListLineage(
      EntityInterface<?> fromEntity,
      EntityInterface<?> toEntity,
      String field,
      Function<EntityInterface<?>, List<EntityReference>> getter) {
    boolean hasField =
        hasField(fromEntity.getEntityReference(), field)
            && hasField(toEntity.getEntityReference(), field);
    if (!hasField) return;

    List<EntityReference> fromRefs = listOrEmpty(getter.apply(fromEntity));
    List<EntityReference> toRefs = listOrEmpty(getter.apply(toEntity));
    if (FIELD_DOMAINS.equals(field)) {
      lockDomainPairsRead(fromEntity, fromRefs, toRefs);
    }

    for (EntityReference fromRef : fromRefs) {
      for (EntityReference toRef : toRefs) {
        if (fromRef != null && toRef != null) {
          processExtendedLineageCleanup(fromRef, toRef);
        }
      }
    }
  }

  private void cleanUpLineageForDataProducts(
      EntityInterface<?> fromEntity,
      EntityInterface<?> toEntity,
      String field,
      Function<EntityInterface<?>, List<EntityReference>> getter) {
    boolean hasField =
        hasField(fromEntity.getEntityReference(), field)
            && hasField(toEntity.getEntityReference(), field);
    if (hasField) {
      // The deleted edge counted once in each pair of its ends' products; drawn edges stay.
      // ADR:2026-11-26-data-product-lineage-rollups-move-by-exact-deltas-and-drawn-edges-stay
      List<EntityReference> fromRefs = listOrEmpty(getter.apply(fromEntity));
      List<EntityReference> toRefs = listOrEmpty(getter.apply(toEntity));
      fromRefs.forEach(
          from ->
              toRefs.forEach(
                  to -> LineageUtil.adjustDataProductLineage(from.getId(), to.getId(), -1)));
      fromRefs.forEach(from -> toRefs.forEach(to -> invalidateLineageCacheForEdge(from, to)));
    }
  }

  private void processExtendedLineageCleanup(EntityReference fromRef, EntityReference toRef) {
    if (fromRef == null || toRef == null) return;

    CollectionDAO.EntityRelationshipObject relation =
        dao.relationshipDAO()
            .getRecord(fromRef.getId(), toRef.getId(), Relationship.UPSTREAM.ordinal());

    if (relation == null) return;

    LineageDetails lineageDetails = JsonUtils.readValue(relation.getJson(), LineageDetails.class);
    final int assetEdges = nullOrDefault(lineageDetails.getAssetEdges(), 0);
    if (assetEdges - 1 < 1) {
      deleteLineageRelationship(fromRef.getId(), fromRef.getType(), toRef.getId(), toRef.getType());
      deleteLineageFromSearch(fromRef, toRef, lineageDetails);
    } else {
      lineageDetails.withAssetEdges(assetEdges - 1);
      dao.relationshipDAO()
          .insert(
              fromRef.getId(),
              toRef.getId(),
              fromRef.getType(),
              toRef.getType(),
              Relationship.UPSTREAM.ordinal(),
              JsonUtils.pojoToJson(lineageDetails));
      addLineageToSearch(fromRef, toRef, lineageDetails);

      // Add lineage to RDF
      if (RdfUpdater.isEnabled()) {
        EntityRelationship lineageRelationship =
            new EntityRelationship()
                .withFromEntity(fromRef.getType())
                .withFromId(fromRef.getId())
                .withToEntity(toRef.getType())
                .withToId(toRef.getId())
                .withRelationshipType(Relationship.UPSTREAM);
        RdfUpdater.addRelationship(lineageRelationship);
      }
    }
  }

  // The enclosing lineage write retries a deadlock as a whole; retrying one statement of a
  // transaction the database already rolled back would commit a fragment of it.
  private int deleteLineageRelationship(
      UUID fromId, String fromEntity, UUID toId, String toEntity) {
    final int deleted =
        dao.relationshipDAO()
            .delete(fromId, fromEntity, toId, toEntity, Relationship.UPSTREAM.ordinal());
    LineageStores.writeTables(tables -> tables.remove(fromId, toId));
    return deleted;
  }

  private void processDeletedRelations(
      List<CollectionDAO.EntityRelationshipObject> relations, String deletedBy) {
    for (CollectionDAO.EntityRelationshipObject obj : relations) {
      LineageDetails lineageDetails = JsonUtils.readValue(obj.getJson(), LineageDetails.class);
      EntityReference from = resolveRefForCacheInvalidation(obj.getFromEntity(), obj.getFromId());
      EntityReference to = resolveRefForCacheInvalidation(obj.getToEntity(), obj.getToId());
      deleteLineageFromSearch(from, to, lineageDetails);
      releaseDataProductLineage(from, to);
      emitLineageChangeEvent(EventType.ENTITY_LINEAGE_DELETED, from, to, lineageDetails, deletedBy);
      countEdge(lineageDetails, EdgeResult.REMOVED);
    }
  }

  // A delete by source runs before an override run adds the edges back, which adds one again.
  private void releaseDataProductLineage(EntityReference from, EntityReference to) {
    boolean holdsDataProducts =
        from.getType() != null
            && to.getType() != null
            && hasField(from, FIELD_DATA_PRODUCTS)
            && hasField(to, FIELD_DATA_PRODUCTS);
    EntityInterface<?> fromEntity =
        holdsDataProducts
            ? Entity.getEntityOrNull(from.getType(), from.getId(), FIELD_DATA_PRODUCTS, Include.ALL)
            : null;
    EntityInterface<?> toEntity =
        fromEntity != null
            ? Entity.getEntityOrNull(to.getType(), to.getId(), FIELD_DATA_PRODUCTS, Include.ALL)
            : null;
    if (toEntity != null) {
      cleanUpLineageForDataProducts(
          fromEntity, toEntity, FIELD_DATA_PRODUCTS, EntityInterface<?>::getDataProducts);
    }
  }

  private EntityReference resolveRefForCacheInvalidation(String entityType, String id) {
    EntityReference ref = new EntityReference().withId(UUID.fromString(id));
    if (nullOrEmpty(entityType)) {
      return ref;
    }
    try {
      EntityReference resolved =
          Entity.getEntityReferenceById(entityType, UUID.fromString(id), Include.ALL);
      return ref.withType(entityType).withFullyQualifiedName(resolved.getFullyQualifiedName());
    } catch (Exception e) {
      LOG.debug(
          "Could not resolve FQN for {}:{} during lineage cache invalidation", entityType, id);
      return ref.withType(entityType);
    }
  }

  private void deleteLineageFromSearch(
      EntityReference fromEntity, EntityReference toEntity, LineageDetails lineageDetails) {
    if (isDomainPair(fromEntity, toEntity)) {
      LineageUtil.syncLineageEdgeToSearch(fromEntity, toEntity);
    } else {
      LineageUtil.runAfterCommit(() -> removeLineageFromSearch(fromEntity, toEntity), toEntity);
    }
  }

  private void removeLineageFromSearch(EntityReference fromEntity, EntityReference toEntity) {
    String uniqueValue = getDocumentUniqueId(fromEntity, toEntity);
    try {
      searchClient()
          .updateChildren(
              List.of(Entity.getSearchRepository().getIndexOrAliasName(GLOBAL_SEARCH_ALIAS)),
              "upstreamLineage.docUniqueId",
              List.of(uniqueValue),
              new ImmutablePair<>(
                  REMOVE_LINEAGE_SCRIPT, Collections.singletonMap("docUniqueId", uniqueValue)));
      invalidateLineageCacheForEdge(fromEntity, toEntity);
    } catch (Exception e) {
      LineageMetrics.countFailedCopy();
      SearchIndexRetryQueue.enqueue(
          toEntity.getId() != null ? toEntity.getId().toString() : null,
          toEntity.getFullyQualifiedName(),
          SearchIndexRetryQueue.failureReason("deleteLineageFromSearch", e));
      LOG.error("Failed to delete lineage from search for {}: {}", uniqueValue, e.getMessage());
    }
  }

  private EntityLineage getLineage(
      EntityReference primary, int upstreamDepth, int downstreamDepth) {
    // Wrap the (multi-second) lineage computation in the optional Redis cache. The cache layer
    // is no-op when CACHE_PROVIDER=none — this method then behaves exactly as it did before the
    // layer existed. See CachedLineage class doc for the TTL+direct-invalidation strategy.
    var cachedLineage = org.openmetadata.service.cache.CacheBundle.getCachedLineage();
    if (cachedLineage == null || !cachedLineage.enabled()) {
      return computeLineage(primary, upstreamDepth, downstreamDepth);
    }
    String json =
        cachedLineage.loadOrCompute(
            primary.getId(),
            upstreamDepth,
            downstreamDepth,
            false /* includeDeleted */,
            () ->
                org.openmetadata.schema.utils.JsonUtils.pojoToJson(
                    computeLineage(primary, upstreamDepth, downstreamDepth)));
    try {
      return org.openmetadata.schema.utils.JsonUtils.readValue(json, EntityLineage.class);
    } catch (Exception deserError) {
      // A bad cache entry (partial write, schema drift, value rewritten by an older pod with
      // a different EntityLineage shape) must not produce a persistent 500 until TTL expiry.
      // Evict the affected root's hash and recompute fresh — same answer the user would have
      // gotten with cache off. Subsequent requests will repopulate the cache from the fresh
      // compute.
      LOG.warn(
          "Corrupt lineage cache entry for rootId={} up={} down={}; evicting and recomputing",
          primary.getId(),
          upstreamDepth,
          downstreamDepth,
          deserError);
      cachedLineage.invalidate(primary.getId());
      return computeLineage(primary, upstreamDepth, downstreamDepth);
    }
  }

  private EntityLineage computeLineage(
      EntityReference primary, int upstreamDepth, int downstreamDepth) {
    return LineageStores.ask(
            false,
            reads ->
                new EntityLineageReader(
                        LineageOverviews.lineageAround(primary.getType(), EdgeFilter.ALL, reads))
                    .read(primary, upstreamDepth, downstreamDepth))
        .orElseGet(() -> lineageFromRows(primary, upstreamDepth, downstreamDepth));
  }

  private EntityLineage lineageFromRows(
      EntityReference primary, int upstreamDepth, int downstreamDepth) {
    List<EntityReference> entities = new ArrayList<>();
    EntityLineage lineage =
        new EntityLineage()
            .withEntity(primary)
            .withNodes(entities)
            .withUpstreamEdges(new ArrayList<>())
            .withDownstreamEdges(new ArrayList<>());
    walkLineage(primary, LineageDirection.UPSTREAM, upstreamDepth, lineage);
    walkLineage(primary, LineageDirection.DOWNSTREAM, downstreamDepth, lineage);

    // Remove duplicate nodes
    lineage.withNodes(lineage.getNodes().stream().distinct().toList());
    return lineage;
  }

  /**
   * Walks one direction level by level and expands each entity once, at the shortest distance that
   * reaches it. Expanding an entity again on every path to it would cost fan-out to the power of
   * the depth, however small the graph.
   */
  private void walkLineage(
      EntityReference primary, LineageDirection direction, int depth, EntityLineage lineage) {
    Set<UUID> expanded = new HashSet<>(Set.of(primary.getId()));
    List<EntityReference> level = List.of(primary);
    for (int hop = 0; hop < depth && !level.isEmpty(); hop++) {
      level = expandLevel(level, direction, lineage, expanded);
    }
  }

  /** Adds the edges of every entity in the level and returns the entities they reach first. */
  private List<EntityReference> expandLevel(
      List<EntityReference> level,
      LineageDirection direction,
      EntityLineage lineage,
      Set<UUID> expanded) {
    List<EntityReference> nextLevel = new ArrayList<>();
    for (EntityReference entity : level) {
      for (EntityReference neighbour : addEdges(entity, direction, lineage)) {
        if (expanded.add(neighbour.getId())) {
          nextLevel.add(neighbour);
        }
      }
    }
    return nextLevel;
  }

  /** Adds the entity's edges in the direction and returns the entities at their other ends. */
  private List<EntityReference> addEdges(
      EntityReference entity, LineageDirection direction, EntityLineage lineage) {
    List<EntityReference> neighbours = new ArrayList<>();
    for (EntityRelationshipRecord edgeRecord : findEdgeRecords(entity, direction)) {
      EntityReference neighbour =
          Entity.getEntityReferenceById(edgeRecord.getType(), edgeRecord.getId(), Include.ALL);
      LineageDetails lineageDetails =
          JsonUtils.readValue(edgeRecord.getJson(), LineageDetails.class);
      neighbours.add(neighbour);
      edgesOf(lineage, direction)
          .add(edgeBetween(entity, neighbour, direction).withLineageDetails(lineageDetails));
    }
    lineage.getNodes().addAll(neighbours);
    return neighbours;
  }

  private List<EntityRelationshipRecord> findEdgeRecords(
      EntityReference entity, LineageDirection direction) {
    int upstream = Relationship.UPSTREAM.ordinal();
    // A pipeline or stored procedure also reaches the ends of the edges that name it as pipeline.
    boolean edgePipeline = LineageEdgePipeline.isSupportedType(entity.getType());
    return switch (direction) {
      case UPSTREAM -> edgePipeline
          ? dao.relationshipDAO().findFromPipeline(entity.getId(), upstream)
          : dao.relationshipDAO().findFrom(entity.getId(), entity.getType(), upstream);
      case DOWNSTREAM -> edgePipeline
          ? dao.relationshipDAO().findToPipeline(entity.getId(), upstream)
          : dao.relationshipDAO().findTo(entity.getId(), entity.getType(), upstream);
    };
  }

  private static List<Edge> edgesOf(EntityLineage lineage, LineageDirection direction) {
    return direction == LineageDirection.UPSTREAM
        ? lineage.getUpstreamEdges()
        : lineage.getDownstreamEdges();
  }

  private static Edge edgeBetween(
      EntityReference entity, EntityReference neighbour, LineageDirection direction) {
    return direction == LineageDirection.UPSTREAM
        ? new Edge().withFromEntity(neighbour.getId()).withToEntity(entity.getId())
        : new Edge().withFromEntity(entity.getId()).withToEntity(neighbour.getId());
  }

  /** The stored details of the upstream edge between two entities, or null when there is none. */
  public LineageDetails getLineageDetails(UUID fromId, UUID toId) {
    String json = dao.relationshipDAO().getRelation(fromId, toId, Relationship.UPSTREAM.ordinal());
    return json == null ? null : JsonUtils.readValue(json, LineageDetails.class);
  }

  public Response getLineageEdge(UUID fromId, UUID toId) {
    return edgeResponse(fromId, toId, getLineageDetails(fromId, toId));
  }

  /** The response for an edge already read by {@link #getStoredEdge}, without reading it again. */
  public Response getLineageEdge(EntitiesEdge stored) {
    return edgeResponse(
        stored.getFromEntity().getId(), stored.getToEntity().getId(), stored.getLineageDetails());
  }

  /** As {@link #getLineageEdge(EntitiesEdge)}, with what each source says about the edge. */
  public Response getLineageEdgeWithFacts(final EntitiesEdge stored, final SubjectContext caller) {
    final List<LineageDetails> facts =
        DirectLineage.reasons(caller, stored.getFromEntity(), stored.getToEntity())
            .orElseThrow(
                () ->
                    new ServiceUnavailableException(
                        "What each source says is read from the lineage tables, which this server"
                            + " does not use. Set lineage.writeTables and lineage.readTables to"
                            + " true."));
    final LineageDetails edge =
        requireDetails(
            stored.getFromEntity().getId(),
            stored.getToEntity().getId(),
            stored.getLineageDetails());
    return Response.ok(Map.of(EDGE_RESPONSE_KEY, edge, FACTS_RESPONSE_KEY, facts)).build();
  }

  private static Response edgeResponse(UUID fromId, UUID toId, LineageDetails details) {
    return Response.status(OK)
        .entity(Map.of(EDGE_RESPONSE_KEY, requireDetails(fromId, toId, details)))
        .build();
  }

  private static LineageDetails requireDetails(
      final UUID fromId, final UUID toId, final LineageDetails details) {
    if (details == null) {
      throw new EntityNotFoundException(edgeNotFound(fromId, toId));
    }
    return details;
  }

  /**
   * The stored upstream edge between two entities, read once: its typed ends, so callers can
   * authorize them, and its details, null when the row carries none.
   */
  public EntitiesEdge getStoredEdge(UUID fromId, UUID toId) {
    CollectionDAO.EntityRelationshipObject edge =
        dao.relationshipDAO().getRecord(fromId, toId, Relationship.UPSTREAM.ordinal());
    if (edge == null) {
      throw new EntityNotFoundException(edgeNotFound(fromId, toId));
    }
    return new EntitiesEdge()
        .withFromEntity(new EntityReference().withId(fromId).withType(edge.getFromEntity()))
        .withToEntity(new EntityReference().withId(toId).withType(edge.getToEntity()))
        .withLineageDetails(
            edge.getJson() == null
                ? null
                : JsonUtils.readValue(edge.getJson(), LineageDetails.class));
  }

  /** The typed ends of the upstream edge between two entities, so callers can authorize them. */
  public List<EntityReference> getLineageEdgeEnds(UUID fromId, UUID toId) {
    EntitiesEdge stored = getStoredEdge(fromId, toId);
    return List.of(stored.getFromEntity(), stored.getToEntity());
  }

  private static String edgeNotFound(UUID fromId, UUID toId) {
    return "Lineage edge not found between " + fromId + " and " + toId;
  }

  public Response patchLineageEdge(
      String fromEntity,
      UUID fromId,
      String toEntity,
      UUID toId,
      JsonPatch patch,
      String updatedBy,
      Consumer<EntityReference> authorizeNewlyLinkedPipeline) {
    return LineageWriteTransaction.run(
        () ->
            patchLineageEdgeLocked(
                fromEntity,
                fromId,
                toEntity,
                toId,
                patch,
                updatedBy,
                authorizeNewlyLinkedPipeline));
  }

  private Response patchLineageEdgeLocked(
      String fromEntity,
      UUID fromId,
      String toEntity,
      UUID toId,
      JsonPatch patch,
      String updatedBy,
      Consumer<EntityReference> authorizeNewlyLinkedPipeline) {
    lockEdgeWrite(
        new EntityReference().withId(fromId).withType(fromEntity),
        new EntityReference().withId(toId).withType(toEntity));
    EntityReference from = Entity.getEntityReferenceById(fromEntity, fromId, Include.NON_DELETED);
    EntityReference to = Entity.getEntityReferenceById(toEntity, toId, Include.NON_DELETED);
    String json = dao.relationshipDAO().getRelation(fromId, toId, Relationship.UPSTREAM.ordinal());

    if (json != null) {

      LineageDetails original = JsonUtils.readValue(json, LineageDetails.class);
      LineageDetails updated = JsonUtils.applyPatch(original, patch, LineageDetails.class);
      linkEdgePipeline(updated, original, authorizeNewlyLinkedPipeline);

      // Update the lineage details with user and time
      updated.setUpdatedAt(System.currentTimeMillis());
      updated.setUpdatedBy(updatedBy);

      // Validate Lineage Details
      String detailsJson = validateLineageDetails(from, to, updated);
      dao.relationshipDAO()
          .insert(fromId, toId, fromEntity, toEntity, Relationship.UPSTREAM.ordinal(), detailsJson);
      LineageStores.writeTables(
          tables -> tables.edit(new EdgeEnds(from, to), original, updated, updatedBy));
      addLineageToSearch(from, to, updated);
      return new RestUtil.PatchResponse<>(Response.Status.OK, updated, EventType.ENTITY_UPDATED)
          .toResponse();
    } else {
      throw new EntityNotFoundException(
          "Lineage edge not found between "
              + fromEntity
              + " "
              + fromId
              + " and "
              + toEntity
              + " "
              + toId);
    }
  }

  public Response patchLineageEdgeByFQN(
      String fromEntity,
      String fromFQN,
      String toEntity,
      String toFQN,
      JsonPatch patch,
      String updatedBy,
      Consumer<EntityReference> authorizeNewlyLinkedPipeline) {
    EntityReference from =
        Entity.getEntityReferenceByName(fromEntity, fromFQN, Include.NON_DELETED);
    EntityReference to = Entity.getEntityReferenceByName(toEntity, toFQN, Include.NON_DELETED);
    return patchLineageEdge(
        from.getType(),
        from.getId(),
        to.getType(),
        to.getId(),
        patch,
        updatedBy,
        authorizeNewlyLinkedPipeline);
  }

  @Transaction
  public void updateColumnLineage(
      EntityReference asset, Map<String, String> renamed, List<String> deleted, String updatedBy) {
    if ((renamed == null || renamed.isEmpty()) && (deleted == null || deleted.isEmpty())) {
      return;
    }

    final Map<String, String> fqnRenameMap = Optional.ofNullable(renamed).orElse(Map.of());
    final Set<String> deletedFqns = new HashSet<>(Optional.ofNullable(deleted).orElse(List.of()));

    List<CollectionDAO.EntityRelationshipObject> lineageRows = new ArrayList<>();
    List<String> tableIdList = List.of(asset.getId().toString());

    // Table is downstream
    lineageRows.addAll(
        dao.relationshipDAO().findFromBatch(tableIdList, Relationship.UPSTREAM.ordinal()));
    // Table is upstream, of an entity of any type: an edge into a metric (its own column endpoint),
    // a data model or a dashboard names this table's columns just as an edge into a table does.
    lineageRows.addAll(
        dao.relationshipDAO()
            .findToBatchAllTypes(
                tableIdList, Relationship.UPSTREAM.ordinal(), Include.NON_DELETED));

    for (CollectionDAO.EntityRelationshipObject row : lineageRows) {
      try {
        LineageDetails details = JsonUtils.readValue(row.getJson(), LineageDetails.class);
        boolean rowModified = rewriteColumnMappings(details, fqnRenameMap, deletedFqns);
        if (rowModified) {
          details.setUpdatedAt(System.currentTimeMillis());
          details.setUpdatedBy(updatedBy);
          // UPSERT the updated lineage JSON back into the relationship table
          dao.relationshipDAO()
              .insert(
                  UUID.fromString(row.getFromId()),
                  UUID.fromString(row.getToId()),
                  row.getFromEntity(),
                  row.getToEntity(),
                  row.getRelation(),
                  JsonUtils.pojoToJson(details));
        }
      } catch (Exception ex) {
        LOG.warn(
            "Failed to update column lineage for relationship {} -> {}. Skipping this row.",
            row.getFromId(),
            row.getToId(),
            ex);
      }
    }
    LineageStores.writeTables(
        tables -> tables.renameColumns(asset, fqnRenameMap, List.copyOf(deletedFqns)));
  }

  private boolean rewriteColumnMappings(
      LineageDetails details, Map<String, String> renameMap, Set<String> deletedFqns) {
    if (details == null || details.getColumnsLineage() == null) {
      return false;
    }

    boolean modified = false;

    for (Iterator<ColumnLineage> mappingIter = details.getColumnsLineage().iterator();
        mappingIter.hasNext(); ) {
      ColumnLineage mapping = mappingIter.next();

      if (mapping.getToColumn() != null) {
        String renamed = renameMap.get(mapping.getToColumn());
        if (renamed != null) {
          mapping.setToColumn(renamed);
          modified = true;
        } else if (deletedFqns.contains(mapping.getToColumn())) {
          mappingIter.remove();
          modified = true;
          continue; // No need to touch upstream side now
        }
      }

      if (mapping.getFromColumns() != null) {
        ListIterator<String> fromIter = mapping.getFromColumns().listIterator();
        while (fromIter.hasNext()) {
          String upstream = fromIter.next();

          if (deletedFqns.contains(upstream)) {
            fromIter.remove();
            modified = true;
          } else {
            String renamed = renameMap.get(upstream);
            if (renamed != null) {
              fromIter.set(renamed);
              modified = true;
            }
          }
        }
        // If nothing left on upstream side, drop the whole mapping
        if (mapping.getFromColumns().isEmpty()) {
          mappingIter.remove();
        }
      }
    }
    return modified;
  }

  public final String exportByEntityCountCsvAsync(
      String fqn,
      LineageDirection direction,
      int from,
      int size,
      Integer nodeDepth,
      int maxDepth,
      String queryFilter,
      boolean deleted,
      String entityType,
      String includeSourceFields) {
    return exportByEntityCountCsvAsync(
        fqn,
        direction,
        from,
        size,
        nodeDepth,
        maxDepth,
        queryFilter,
        deleted,
        entityType,
        includeSourceFields,
        null,
        null,
        null);
  }

  public final String exportByEntityCountCsvAsync(
      String fqn,
      LineageDirection direction,
      int from,
      int size,
      Integer nodeDepth,
      int maxDepth,
      String queryFilter,
      boolean deleted,
      String entityType,
      String includeSourceFields,
      Long startTime,
      Long endTime) {
    return exportByEntityCountCsvAsync(
        fqn,
        direction,
        from,
        size,
        nodeDepth,
        maxDepth,
        queryFilter,
        deleted,
        entityType,
        includeSourceFields,
        startTime,
        endTime,
        null);
  }

  public final String exportByEntityCountCsvAsync(
      String fqn,
      LineageDirection direction,
      int from,
      int size,
      Integer nodeDepth,
      int maxDepth,
      String queryFilter,
      boolean deleted,
      String entityType,
      String includeSourceFields,
      Long startTime,
      Long endTime,
      SubjectContext subjectContext) {
    return exportByEntityCountCsvAsync(
        fqn,
        direction,
        from,
        size,
        nodeDepth,
        maxDepth,
        queryFilter,
        deleted,
        entityType,
        null,
        includeSourceFields,
        startTime,
        endTime,
        subjectContext);
  }

  public final String exportByEntityCountCsvAsync(
      String fqn,
      LineageDirection direction,
      int from,
      int size,
      Integer nodeDepth,
      int maxDepth,
      String queryFilter,
      boolean deleted,
      String entityType,
      UUID rootId,
      String includeSourceFields,
      Long startTime,
      Long endTime,
      SubjectContext subjectContext) {
    try {
      EntityCountLineageRequest request =
          new EntityCountLineageRequest()
              .withFqn(fqn)
              .withEntityType(entityType)
              .withRootId(rootId)
              .withDirection(direction)
              .withFrom(from)
              .withSize(size)
              .withNodeDepth(nodeDepth)
              .withMaxDepth(maxDepth)
              .withQueryFilter(queryFilter)
              .withIncludeDeleted(deleted)
              .withIsConnectedVia(isConnectedVia(entityType))
              .withStartTime(startTime)
              .withEndTime(endTime)
              .withIncludeSourceFields(SearchUtils.getRequiredLineageFields(includeSourceFields));
      final Optional<SearchLineageResult> answer =
          LineageGraphs.ask(subjectContext, graphs -> graphs.page(request));
      return renderLineageCsv(
          answer.isPresent() ? answer.get() : pageFromSearch(request, subjectContext), false);
    } catch (IOException e) {
      throw CSVExportException.byMessage(
          "Failed to export entity count lineage data to CSV", e.getMessage());
    }
  }

  // The page is cut from only what the caller may see, as getLineageByEntityCount does.
  private static SearchLineageResult pageFromSearch(
      final EntityCountLineageRequest request, final SubjectContext subjectContext)
      throws IOException {
    final LineageVisibility visibility =
        SearchLineagePermissionFilter.visibilityFor(subjectContext, request);
    final SearchLineageResult page =
        visibility.isEverything()
            ? Entity.getSearchRepository().searchLineageByEntityCount(request, subjectContext)
            : Entity.getSearchRepository()
                .searchLineageByEntityCount(request, subjectContext, visibility);
    return SearchLineagePermissionFilter.filterPageFor(subjectContext, page, request, visibility);
  }

  private static void applyTemporalFields(
      LineageDetails incoming, LineageDetails prior, String fallbackUser, long now) {
    incoming.setCreatedAt(resolveCreatedAt(incoming, prior, now));
    incoming.setCreatedBy(resolveCreatedBy(incoming, prior, fallbackUser));
    incoming.setUpdatedAt(resolveUpdatedAt(incoming, prior, now));
    incoming.setUpdatedBy(incoming.getUpdatedBy() != null ? incoming.getUpdatedBy() : fallbackUser);
  }

  /**
   * A service, domain or data product edge refcounts the child edges rolled up into it. A caller
   * writing that edge directly cannot know the count, so the stored one survives the write.
   *
   * <p>Likewise, a write that carries no column-level lineage (e.g. an OpenLineage event without a
   * {@code columnLineage} facet) does not know the stored column mappings, so the stored {@code
   * columnsLineage} survives the write. {@code addLineage} rewrites the edge {@code json} in full,
   * so dropping the stored column lineage on a no-facet write would silently wipe column-level
   * lineage that typically originated from dbt ingestion or an earlier facet-carrying event. This
   * mirrors the protection the reference Python consumer applies via {@code check_patch=True}
   * union-merge in {@code lineage_mixin.py}.
   *
   * <p>The restore is keyed on a {@code null} incoming {@code columnsLineage} only — never on an
   * empty list. The OpenLineage mapper sends {@code null} when the facet is absent ({@link
   * org.openmetadata.service.openlineage.OpenLineageMapper}), whereas the UI sends an explicit
   * empty list to clear all column mappings on the edge. Restoring on empty would make that
   * clear-all request silently re-instate the removed mappings. The restored list and its {@link
   * ColumnLineage} entries are deep-copied so the subsequent {@code validateLineageDetails} call
   * cannot mutate the prior edge's objects and thereby mask a real change from {@code
   * payloadChanged}.
   */
  static void preserveAssetEdges(LineageDetails incoming, LineageDetails prior) {
    if (prior != null) {
      incoming.setAssetEdges(prior.getAssetEdges());
      if (incoming.getColumnsLineage() == null && prior.getColumnsLineage() != null) {
        incoming.setColumnsLineage(copyColumnsLineage(prior.getColumnsLineage()));
      }
    }
  }

  /**
   * Deep-copies a {@link ColumnLineage} list so mutations performed by {@code
   * validateLineageDetails} on the incoming copy never reach the prior edge objects, which would
   * otherwise make {@code payloadChanged} compare two already-mutated references and miss a real
   * change. Carries over {@link ColumnLineage#getFunction()} so a transformation description
   * attached to a facet-carrying write survives a subsequent no-facet event.
   */
  private static List<ColumnLineage> copyColumnsLineage(List<ColumnLineage> source) {
    List<ColumnLineage> copy = new ArrayList<>(source.size());
    for (ColumnLineage entry : source) {
      copy.add(
          new ColumnLineage()
              .withFromColumns(
                  entry.getFromColumns() == null ? null : new ArrayList<>(entry.getFromColumns()))
              .withToColumn(entry.getToColumn())
              .withFunction(entry.getFunction()));
    }
    return copy;
  }

  private static long resolveCreatedAt(LineageDetails incoming, LineageDetails prior, long now) {
    Long incomingCreatedAt = incoming.getCreatedAt();
    Long priorCreatedAt = prior == null ? null : prior.getCreatedAt();
    long resolved;
    if (priorCreatedAt == null && incomingCreatedAt == null) {
      resolved = now;
    } else if (priorCreatedAt == null) {
      resolved = incomingCreatedAt;
    } else if (incomingCreatedAt == null) {
      resolved = priorCreatedAt;
    } else {
      resolved = Math.min(priorCreatedAt, incomingCreatedAt);
    }
    return resolved;
  }

  private static long resolveUpdatedAt(LineageDetails incoming, LineageDetails prior, long now) {
    Long incomingUpdatedAt = incoming.getUpdatedAt();
    Long priorUpdatedAt = prior == null ? null : prior.getUpdatedAt();
    long candidate = incomingUpdatedAt != null ? incomingUpdatedAt : now;
    long resolved = priorUpdatedAt != null ? Math.max(priorUpdatedAt, candidate) : candidate;
    return resolved;
  }

  private static String resolveCreatedBy(
      LineageDetails incoming, LineageDetails prior, String fallback) {
    String resolved;
    if (prior != null && prior.getCreatedBy() != null) {
      resolved = prior.getCreatedBy();
    } else if (incoming.getCreatedBy() != null) {
      resolved = incoming.getCreatedBy();
    } else {
      resolved = fallback;
    }
    return resolved;
  }

  /** What a CSV row shows of an asset. Whole documents of thousands of assets fill the memory. */
  private static final Set<String> CSV_FIELDS =
      Set.of(
          "id",
          FIELD_FULLY_QUALIFIED_NAME,
          FIELD_DISPLAY_NAME,
          FIELD_SERVICE,
          "serviceType",
          FIELD_OWNERS,
          FIELD_DOMAINS);

  // Columns are append-only (ADR:2026-12-09-lineage-csv-export-columns-are-append-only).
  private static final String[] LINEAGE_CSV_HEADERS = {
    "fromEntityFQN",
    "fromServiceName",
    "fromServiceType",
    "fromOwners",
    "fromDomain",
    "toEntityFQN",
    "toServiceName",
    "toServiceType",
    "toOwners",
    "toDomain",
    "fromChildEntityFQN",
    "toChildEntityFQN",
    "pipelineName",
    "pipelineDisplayName",
    "pipelineType",
    "pipelineDescription",
    "pipelineOwners",
    "pipelineDomain",
    "pipelineServiceName",
    "pipelineServiceType",
    "fromEntityDisplayName",
    "toEntityDisplayName"
  };
  private static final String LINEAGE_ENTITY_TYPE = "lineage";
  private static final String LINEAGE_FQN_DELIMITER = "--upstream-->";

  private static EdgeResult resultOf(final Optional<EventType> eventType) {
    return eventType
        .map(type -> type == EventType.ENTITY_LINEAGE_ADDED ? EdgeResult.ADDED : EdgeResult.UPDATED)
        .orElse(EdgeResult.UNCHANGED);
  }

  // After the commit: a write that is rolled back or run again stores the edge once at most.
  private static void countEdge(final LineageDetails details, final EdgeResult result) {
    final LineageDetails.Source source = details == null ? null : details.getSource();
    PostCommitActionQueue.runOrDefer(() -> LineageMetrics.countEdge(source, result));
  }

  private static Optional<EventType> decideEventType(
      LineageDetails prior, LineageDetails incoming) {
    Optional<EventType> resolved;
    if (prior == null) {
      resolved = Optional.of(EventType.ENTITY_LINEAGE_ADDED);
    } else if (payloadChanged(prior, incoming)) {
      resolved = Optional.of(EventType.ENTITY_LINEAGE_UPDATED);
    } else {
      resolved = Optional.empty();
    }
    return resolved;
  }

  private static boolean payloadChanged(LineageDetails prior, LineageDetails incoming) {
    UUID priorPipelineId = prior.getPipeline() == null ? null : prior.getPipeline().getId();
    UUID incomingPipelineId =
        incoming.getPipeline() == null ? null : incoming.getPipeline().getId();
    boolean changed =
        !Objects.equals(prior.getSqlQuery(), incoming.getSqlQuery())
            || !Objects.equals(prior.getDescription(), incoming.getDescription())
            || !Objects.equals(prior.getSource(), incoming.getSource())
            || !Objects.equals(priorPipelineId, incomingPipelineId)
            || !Objects.equals(prior.getColumnsLineage(), incoming.getColumnsLineage())
            || !Objects.equals(prior.getTempLineageTables(), incoming.getTempLineageTables());
    return changed;
  }

  private static void emitLineageChangeEvent(
      EventType eventType,
      EntityReference from,
      EntityReference to,
      LineageDetails lineageDetails,
      String userName) {
    EntitiesEdge edge =
        new EntitiesEdge().withFromEntity(from).withToEntity(to).withLineageDetails(lineageDetails);
    String edgeFqn =
        from.getFullyQualifiedName() + LINEAGE_FQN_DELIMITER + to.getFullyQualifiedName();
    ChangeEvent changeEvent =
        new ChangeEvent()
            .withId(UUID.randomUUID())
            .withEventType(eventType)
            .withEntityType(LINEAGE_ENTITY_TYPE)
            .withEntityId(deterministicEdgeId(from.getId(), to.getId()))
            .withEntityFullyQualifiedName(edgeFqn)
            .withEntity(edge)
            .withUserName(userName)
            .withImpersonatedBy(ImpersonationContext.getImpersonatedBy())
            .withTimestamp(System.currentTimeMillis());
    Entity.getCollectionDAO().changeEventDAO().insert(JsonUtils.pojoToJson(changeEvent));
  }

  private static UUID deterministicEdgeId(UUID fromId, UUID toId) {
    return UUID.nameUUIDFromBytes((fromId.toString() + "--" + toId.toString()).getBytes());
  }
}
