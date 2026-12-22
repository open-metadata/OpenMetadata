package org.openmetadata.service.rdf.storage;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import lombok.Getter;
import org.apache.jena.graph.NodeFactory;
import org.apache.jena.query.Query;
import org.apache.jena.query.QueryExecution;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.sparql.core.Quad;
import org.apache.jena.sparql.modify.request.QuadDataAcc;
import org.apache.jena.sparql.modify.request.UpdateDataInsert;
import org.apache.jena.sparql.modify.request.UpdateDrop;
import org.apache.jena.update.UpdateRequest;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.service.rdf.KnowledgeGraphAccess;
import org.openmetadata.service.rdf.RdfWriteMode;
import org.openmetadata.service.security.listaccess.AccessScope;

/**
 * Interface for remote RDF storage implementations.
 * OpenMetadata maintains a stateless architecture, so all RDF storage must be remote.
 */
public interface RdfStorageInterface extends AutoCloseable {

  /** Makes the stored projection of the entity equal {@code entityModel}, writing only what differs. */
  default RdfEntityWriteResult storeEntity(String entityType, UUID entityId, Model entityModel) {
    return storeEntity(entityType, entityId, entityModel, RdfEntityWriteStrategy.DIFFERENCE);
  }

  /**
   * Makes the stored projection of the entity equal {@code entityModel}. The result tells callers
   * whether the graph may have changed, so a write that found nothing to change can leave derived
   * state, such as materialized inferences, alone.
   */
  RdfEntityWriteResult storeEntity(
      String entityType, UUID entityId, Model entityModel, RdfEntityWriteStrategy strategy);

  /**
   * Maximum JVM heap of the remote storage server in bytes, when the backend exposes it (Fuseki
   * publishes it at {@code /$/metrics}). Empty when unknown or unreachable — callers fall back to
   * configured defaults.
   */
  default OptionalLong fetchServerMaxHeapBytes() {
    return OptionalLong.empty();
  }

  /**
   * Bulk-write multiple entity models in a single SPARQL transaction.
   *
   * <p>The default loops over {@link #storeEntity(String, UUID, Model)} per
   * entity — backward-compatible for backends that don't expose a batch path.
   * Backends with a streaming/transactional protocol (e.g. Fuseki's SPARQL
   * UPDATE) SHOULD override this to issue one combined DELETE+INSERT per
   * batch, reducing both request count and Fuseki transaction overhead during
   * re-indexing.
   *
   * <p>Failure semantics: a batch is all-or-nothing — if the combined update
   * fails, the caller MUST fall back to per-entity {@link #storeEntity} to
   * preserve fine-grained success / failure accounting in the indexer stats.
   */
  default void bulkStoreEntities(List<EntityWriteRequest> requests) {
    if (requests == null || requests.isEmpty()) {
      return;
    }
    for (EntityWriteRequest req : requests) {
      storeEntity(req.entityType(), req.entityId(), req.model());
    }
  }

  /**
   * Bulk-write entity models using the requested reconciliation mode. Backends that do not support
   * insert-only writes retain their existing behavior through the one-argument overload.
   */
  default void bulkStoreEntities(List<EntityWriteRequest> requests, RdfWriteMode writeMode) {
    bulkStoreEntities(requests);
  }

  /** Apply a run's append ceiling without changing a shared storage handle. */
  default void bulkStoreEntities(
      List<EntityWriteRequest> requests, RdfWriteMode writeMode, long appendBudgetBytes) {
    bulkStoreEntities(requests, writeMode);
  }

  /** Payload for {@link #bulkStoreEntities}. */
  record EntityWriteRequest(String entityType, UUID entityId, Model model) {}

  /**
   * Planning factor for budgeting bulk requests before serialization. TDB2 N-Triples payloads for
   * OpenMetadata graphs run 150-250 bytes per triple (see docs/rdf-production-setup.md); 220 keeps
   * the estimate on the conservative side without serializing twice.
   */
  int ESTIMATED_BYTES_PER_TRIPLE = 220;

  int DEFAULT_MAX_UPDATE_PAYLOAD_BYTES = 4_194_304;

  int DEFAULT_MAX_APPEND_PAYLOAD_BYTES = 16_777_216;

  int DEFAULT_BULK_APPEND_ENTITY_BATCH_SIZE = 1_000;

  long DEFAULT_REQUEST_TIMEOUT_MS = 60_000L;

  static long resolveRequestTimeoutMs(RdfConfiguration config) {
    Integer configured = config != null ? config.getRequestTimeoutMs() : null;
    return configured != null && configured > 0 ? configured : DEFAULT_REQUEST_TIMEOUT_MS;
  }

  /**
   * Approximate serialized-size cap for one bulk write request. Callers budget chunks by {@link
   * #ESTIMATED_BYTES_PER_TRIPLE}; backends enforce a hard guard on the serialized body. Without a
   * cap, entity-count batching lets a batch of wide tables produce multi-MB requests that time out
   * server-side, and each same-size retry multiplies backend load.
   */
  static int resolveMaxUpdatePayloadBytes(RdfConfiguration config) {
    Integer configured = config != null ? config.getMaxUpdatePayloadBytes() : null;
    return configured != null && configured > 0 ? configured : DEFAULT_MAX_UPDATE_PAYLOAD_BYTES;
  }

  /**
   * Budget for insert-only appends. These carry no DELETE statements and are parsed by the
   * streaming RDF parser instead of the SPARQL grammar, so the backend tolerates far larger bodies
   * than a reconciling update — and fewer, larger transactions is the throughput lever that matters
   * on a single-writer store. The ceiling is indexer heap: a whole chunk is materialized as an
   * in-memory model before it is sent.
   */
  static int resolveMaxAppendPayloadBytes(RdfConfiguration config) {
    Integer configured = config != null ? config.getMaxAppendPayloadBytes() : null;
    return configured != null && configured > 0 ? configured : DEFAULT_MAX_APPEND_PAYLOAD_BYTES;
  }

  static int resolveBulkAppendEntityBatchSize(RdfConfiguration config) {
    Integer configured = config != null ? config.getBulkAppendEntityBatchSize() : null;
    return configured != null && configured > 0
        ? configured
        : DEFAULT_BULK_APPEND_ENTITY_BATCH_SIZE;
  }

  /**
   * Store a relationship between two entities
   */
  void storeRelationship(
      String fromType, UUID fromId, String toType, UUID toId, String relationshipType);

  /**
   * Bulk store multiple relationships for performance. Defaults to using the
   * relationships' from-source URIs as the reconciliation set, which is unsafe
   * when the batch includes lineage rows whose source is outside the current
   * entity batch — those outside-batch sources would have their unrelated
   * outgoing edges wiped. Prefer the 2-arg overload below.
   */
  default void bulkStoreRelationships(List<RelationshipData> relationships) {
    java.util.LinkedHashSet<String> derived = new java.util.LinkedHashSet<>();
    for (RelationshipData rel : relationships) {
      derived.add(buildEntityUri(rel.getFromType(), rel.getFromId().toString()));
    }
    bulkStoreRelationships(relationships, derived);
  }

  /**
   * Bulk store multiple relationships for performance, reconciling only the
   * outgoing relationship-hook edges for the specified source URIs. Sources
   * present in {@code relationships} but NOT in {@code sourcesToReconcile} get
   * their new edges inserted but their existing edges are left untouched —
   * use this overload from the indexer to avoid wiping the outgoing edges of
   * outside-batch entities that appear only in incoming lineage rows.
   */
  void bulkStoreRelationships(List<RelationshipData> relationships, Set<String> sourcesToReconcile);

  /** Build an entity URI in the same shape both writes and queries use. */
  default String buildEntityUri(String entityType, String entityId) {
    // Implementations override if they don't use the default baseUri/entity/ shape.
    return "https://open-metadata.org/entity/" + entityType + "/" + entityId;
  }

  /**
   * Retrieve an entity model from the RDF store
   */
  Model getEntity(String entityType, UUID entityId);

  /**
   * Delete an entity from the RDF store
   */
  void deleteEntity(String entityType, UUID entityId);

  /**
   * Execute a SPARQL query scoped by an explicit {@link AccessScope}. Backends enforcing Policy AST
   * pushdown (such as {@link JenaFusekiStorage}) override this method; the default fails closed for
   * non-admin user scopes so unsupported stores can never silently execute unfiltered user queries.
   */
  default String executeSparqlQuery(String sparqlQuery, String format, AccessScope scope) {
    Objects.requireNonNull(scope, "scope");
    if (KnowledgeGraphAccess.filtersFor(scope)) {
      throw new RdfPolicyFilterUnavailableException();
    }
    return executeSparqlQuery(sparqlQuery, format);
  }

  /**
   * Runs {@link #executeSparqlQuery(String, String, AccessScope)} and says whether its access filter
   * was exact. A backend without a filter runs only unfiltered reads, so its answers are exact.
   */
  default SparqlReadResult readSparqlQuery(
      final String sparqlQuery, final String format, final AccessScope scope) {
    return SparqlReadResult.of(executeSparqlQuery(sparqlQuery, format, scope));
  }

  /**
   * Execute a SPARQL query and return results in the specified format
   * @param sparqlQuery The SPARQL query string
   * @param format Output format: json, xml, csv, turtle, jsonld, etc.
   */
  String executeSparqlQuery(String sparqlQuery, String format);

  /**
   * Execute a SPARQL update operation
   */
  void executeSparqlUpdate(String sparqlUpdate);

  /**
   * Load a Turtle file directly into a named graph
   */
  void loadTurtleFile(java.io.InputStream turtleStream, String graphUri);

  /**
   * Replaces a complete named graph atomically, including removal of all previous blank nodes.
   * {@code model} is the projection of the sealed ontology release {@code releaseId}, or empty when
   * it is null; the rebuild journal keeps only the id and projects the release again on replay.
   */
  default void replaceGraph(final String graphUri, final UUID releaseId, final Model model) {
    if (!URI.create(graphUri).isAbsolute()) {
      throw new IllegalArgumentException("A graph requires an absolute IRI");
    }
    final var graph = NodeFactory.createURI(graphUri);
    final var update = new UpdateRequest(new UpdateDrop(graph, true));
    update.add(
        new UpdateDataInsert(
            new QuadDataAcc(
                model.getGraph().find().mapWith(triple -> new Quad(graph, triple)).toList())));
    executeSparqlUpdate(update.toString());
  }

  /**
   * Runs a read query whose results {@code reader} consumes before the execution closes, so a
   * caller can stream them through its own bounded serializer. A store that cannot hand the server
   * a live execution refuses.
   */
  default void readQuery(
      final Query query, final long timeoutMillis, final Consumer<QueryExecution> reader) {
    throw new UnsupportedOperationException("This RDF store cannot stream query results");
  }

  /**
   * Get all graph URIs in the store
   */
  List<String> getAllGraphs();

  /**
   * Get total triple count across all graphs
   */
  long getTripleCount();

  /** Get the exact triple count for one named graph. */
  long getTripleCount(String graphUri);

  /**
   * Clear all triples from a specific graph
   */
  void clearGraph(String graphUri);

  /**
   * Compacts this handle's dataset, waiting up to {@code maxWait}, and reports the outcome.
   *
   * <p>Apache Jena TDB2 (the Fuseki backend) copies every index page a write touches and never
   * reuses the old ones, so the dataset grows with every write, deletes included, until it is
   * compacted. The outcome is reported, never thrown: a missing compaction costs disk, not
   * correctness. Backends without compaction report {@link CompactionResult.Outcome#UNSUPPORTED}.
   */
  default CompactionResult compact(Duration maxWait) {
    return CompactionResult.unsupported();
  }

  /**
   * The data volume's size and free space, when the store reports them (the {@code
   * openmetadata/fuseki} image's storage extension does at {@code /$/openmetadata/storage}). Empty when the store cannot tell.
   */
  default Optional<StorageFacts> storageFacts() {
    return Optional.empty();
  }

  /**
   * Compacts a paused serving dataset and waits until it no longer blocks writers. Exceeding
   * {@code warningAfter} reports a warning rather than abandoning a task the store cannot cancel.
   */
  default CompactionResult compactAndAwait(Duration warningAfter) {
    return compact(warningAfter);
  }

  /**
   * Runs a SPARQL update as storage maintenance: within {@code timeout} rather than the
   * per-request budget, and without counting towards request-path failure handling. A timeout
   * throws {@link RdfWriteOutcomeUnknownException}, because the store may still apply it.
   */
  default void executeMaintenanceUpdate(String sparqlUpdate, Duration timeout) {
    executeSparqlUpdate(sparqlUpdate);
  }

  /**
   * Test connection to the remote store
   */
  boolean testConnection();

  /**
   * Verify the underlying storage is reachable and the configured dataset/graph is accessible,
   * attempting to create it if missing. Implementations must throw if the storage cannot be
   * brought to a ready state so callers can surface a clear error instead of silently producing
   * partial results.
   */
  default void ensureStorageReady() {}

  default boolean refreshPolicyAstSupport() {
    return false;
  }

  /**
   * Whether this backend supports named rebuild datasets. Blue/green rebuilds require it;
   * backends that return false cannot honor an explicitly requested blue/green rebuild.
   */
  default boolean supportsDatasetManagement() {
    return false;
  }

  /** Ensure a named dataset is ready, or fail if it cannot be provisioned with the required settings. */
  default void createDatasetIfMissing(String datasetName) {
    throw new UnsupportedOperationException(
        "Dataset management is not supported by " + getStorageType());
  }

  /**
   * Remove a dataset from the server. Implementations should treat "already absent" as success.
   * Note that removal from the server does not necessarily reclaim disk — see the implementation
   * for backend-specific behaviour.
   */
  default void deleteDataset(String datasetName) {
    throw new UnsupportedOperationException(
        "Dataset management is not supported by " + getStorageType());
  }

  /** Whether the named dataset currently exists on the server. */
  default boolean datasetExists(String datasetName) {
    throw new UnsupportedOperationException(
        "Dataset management is not supported by " + getStorageType());
  }

  /** Dataset this instance currently reads and writes, or null if the backend has no concept. */
  default String currentDatasetName() {
    return null;
  }

  /**
   * Re-point this instance at another dataset on the same server, so a blue/green flip does not
   * require rebuilding every caller's storage handle.
   */
  default void repointToDataset(String datasetName) {
    throw new UnsupportedOperationException(
        "Dataset management is not supported by " + getStorageType());
  }

  /**
   * Get storage type identifier
   */
  String getStorageType();

  /**
   * Close connections and cleanup resources
   */
  void close();

  /**
   * Data class for relationship information
   */
  @Getter
  class RelationshipData {
    private final String fromType;
    private final UUID fromId;
    private final String toType;
    private final UUID toId;
    private final String relationshipType;
    // Full predicate URI to write. Set by RdfRepository.bulkAddRelationships via
    // getRelationshipPredicate so bulkStoreRelationships writes the same predicate
    // that addRelationship/removeRelationship would (e.g. prov:used for
    // "uses"), instead of a naive "<baseUri>ontology/<relationshipType>"
    // concat that wouldn't match the live remove path.
    private final String predicateUri;

    public RelationshipData(
        String fromType, UUID fromId, String toType, UUID toId, String relationshipType) {
      this(fromType, fromId, toType, toId, relationshipType, null);
    }

    public RelationshipData(
        String fromType,
        UUID fromId,
        String toType,
        UUID toId,
        String relationshipType,
        String predicateUri) {
      this.fromType = fromType;
      this.fromId = fromId;
      this.toType = toType;
      this.toId = toId;
      this.relationshipType = relationshipType;
      this.predicateUri = predicateUri;
    }
  }
}
