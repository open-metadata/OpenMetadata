package org.openmetadata.service.rdf;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.ws.rs.ServiceUnavailableException;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.apache.jena.query.Query;
import org.apache.jena.query.QueryExecution;
import org.apache.jena.rdf.model.Literal;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.rdf.model.StmtIterator;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFDataMgr;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.configuration.rdf.RdfConfiguration;
import org.openmetadata.schema.api.configuration.rdf.RdfStorageMaintenanceConfig;
import org.openmetadata.schema.api.rdf.EntityGraph;
import org.openmetadata.schema.api.rdf.GraphEdge;
import org.openmetadata.schema.api.rdf.GraphFilterOption;
import org.openmetadata.schema.api.rdf.GraphFilterOptions;
import org.openmetadata.schema.api.rdf.GraphNode;
import org.openmetadata.schema.api.rdf.GraphTag;
import org.openmetadata.schema.entity.data.Glossary;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.RelationshipType;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityRelationship;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.searchIndex.distributed.ServerIdentityResolver;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.exception.EntityRelationshipNotFoundException;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.jdbi3.GlossaryTermRepository;
import org.openmetadata.service.jdbi3.ListFilter;
import org.openmetadata.service.ontology.RelationshipTypeResolver;
import org.openmetadata.service.rdf.inference.InferenceRuleRepository;
import org.openmetadata.service.rdf.rebuild.RdfDatasetManager;
import org.openmetadata.service.rdf.rebuild.RdfDatasetManager.BuildTarget;
import org.openmetadata.service.rdf.rebuild.RdfLiveWritePause;
import org.openmetadata.service.rdf.rebuild.RdfRebuildStore;
import org.openmetadata.service.rdf.rebuild.RdfWriteDelivery;
import org.openmetadata.service.rdf.storage.CompactionResult;
import org.openmetadata.service.rdf.storage.InferenceInvalidatingRdfStorage;
import org.openmetadata.service.rdf.storage.RdfStorageFactory;
import org.openmetadata.service.rdf.storage.RdfStorageInterface;
import org.openmetadata.service.rdf.storage.RdfStorageMaintenanceException;
import org.openmetadata.service.rdf.storage.RdfStorageUnsupportedException;
import org.openmetadata.service.rdf.storage.RdfWriteOutcomeUnknownException;
import org.openmetadata.service.rdf.storage.StorageFacts;
import org.openmetadata.service.rdf.translator.ConceptBindingLookup;
import org.openmetadata.service.rdf.translator.JsonLdTranslator;
import org.openmetadata.service.rdf.translator.LiveTagLookup;
import org.openmetadata.service.rdf.translator.RdfOkfSignalProjector;
import org.openmetadata.service.rdf.translator.ReferenceScope;
import org.openmetadata.service.security.listaccess.AccessScope;

@Slf4j
public class RdfRepository {

  private static final String KNOWLEDGE_GRAPH = "https://open-metadata.org/graph/knowledge";
  private static final String DEFAULT_BASE_URI = "https://open-metadata.org/";
  private static final int OKF_GRAPH_RESTORE_CHUNK_TRIPLES = 2_000;

  // Graph nodes only render label/name/FQN/description (core columns, populated
  // regardless of the fields set) plus tags where the entity supports them.
  // Keep this minimal — "*" forced every relationship/derived-field branch
  // (owners, columns, lineage, votes, ...) to load per entity, none of which
  // the graph view reads.
  private static final String GRAPH_NODE_TAG_FIELDS = Entity.FIELD_TAGS;

  // Per-level row cap for the BFS traversal SPARQL. We query one row beyond it
  // (LIMIT cap+1) so a level that hits the cap can be detected and surfaced to
  // the client as a partial graph rather than silently dropping relationships.
  private static final int GRAPH_QUERY_ROW_LIMIT = 5000;

  // Aggregate wall-clock budget across all BFS levels. The per-query storage
  // timeout still bounds any single level; this stops the traversal from
  // compounding that timeout across levels (depth 5 could otherwise hold a
  // thread for depth * per-query-timeout). Crossing it returns a partial graph.
  private static final long MAX_GRAPH_TRAVERSAL_MS = 30_000L;

  // Bounded, short-TTL cache for explore results. The endpoint is read-only and
  // interactive; a small TTL keeps it fresh enough after edits while collapsing
  // repeated traversals (pan/zoom, depth toggling back and forth) into one.
  private static final int GRAPH_CACHE_MAX_SIZE = 500;
  private static final long GRAPH_CACHE_TTL_SECONDS = 60L;
  private static final long TRUNCATED_GRAPH_CACHE_TTL_SECONDS = 5L;
  static final int DEFAULT_BULK_ENTITY_BATCH_SIZE = 100;
  static final int DEFAULT_BULK_RELATIONSHIP_SOURCE_BATCH_SIZE = 100;
  static final int DEFAULT_BULK_LINEAGE_EDGE_BATCH_SIZE = 50;
  private static final String NO_INFERENCE_LEVEL = "none";
  private static final String CUSTOM_INFERENCE_LEVEL = "custom";
  private static final String OPEN_METADATA_ONTOLOGY_NAMESPACE =
      "https://open-metadata.org/ontology/";
  private static final Pattern RELATION_TYPE_NAME_PATTERN = Pattern.compile("[a-zA-Z][a-zA-Z0-9]*");
  private static final List<String> GLOSSARY_TERM_RELATION_QUERY_PREDICATES =
      List.of(
          "om:relatedTo",
          "om:typeOf",
          "om:hasTypes",
          "om:componentOf",
          "om:composedOf",
          "om:calculatedFrom",
          "om:usedToCalculate",
          "om:partOf",
          "om:hasPart",
          "om:antonym",
          "skos:broader",
          "skos:narrower",
          "skos:related",
          "skos:exactMatch",
          "rdfs:seeAlso",
          "rdfs:subClassOf",
          "prov:wasDerivedFrom",
          "prov:wasInfluencedBy");

  // Predicates that can remain in an RDF store from pre-2.0 relation settings.
  // Cleanup includes them alongside every current first-class relationship type.
  private static final Set<String> DEFAULT_GLOSSARY_TERM_RELATION_PREDICATES =
      Set.of(
          OPEN_METADATA_ONTOLOGY_NAMESPACE + "relatedTo",
          "http://www.w3.org/2004/02/skos/core#exactMatch",
          OPEN_METADATA_ONTOLOGY_NAMESPACE + "antonym",
          "http://www.w3.org/2004/02/skos/core#broader",
          "http://www.w3.org/2004/02/skos/core#narrower",
          OPEN_METADATA_ONTOLOGY_NAMESPACE + "partOf",
          OPEN_METADATA_ONTOLOGY_NAMESPACE + "hasPart",
          OPEN_METADATA_ONTOLOGY_NAMESPACE + "calculatedFrom",
          OPEN_METADATA_ONTOLOGY_NAMESPACE + "usedToCalculate",
          "http://www.w3.org/2000/01/rdf-schema#seeAlso",
          OPEN_METADATA_ONTOLOGY_NAMESPACE + "broader",
          OPEN_METADATA_ONTOLOGY_NAMESPACE + "narrower",
          OPEN_METADATA_ONTOLOGY_NAMESPACE + "exactMatch",
          OPEN_METADATA_ONTOLOGY_NAMESPACE + "synonym",
          OPEN_METADATA_ONTOLOGY_NAMESPACE + "seeAlso",
          OPEN_METADATA_ONTOLOGY_NAMESPACE + "typeOf",
          OPEN_METADATA_ONTOLOGY_NAMESPACE + "hasTypes",
          OPEN_METADATA_ONTOLOGY_NAMESPACE + "componentOf",
          OPEN_METADATA_ONTOLOGY_NAMESPACE + "composedOf",
          "http://www.w3.org/2004/02/skos/core#related");

  private final RdfConfiguration config;
  private final RdfDatasetNames datasetNames;
  private final RdfDatasetManager datasetManager;
  private final RdfStorageInterface storageService;
  private final AtomicLong appendBudgetOverrideBytes = new AtomicLong(0);
  private final JsonLdTranslator translator;
  // Renders an entity as stored for the REST API, references to deleted entities included; the
  // graph translator leaves those out.
  private final JsonLdTranslator documentTranslator;
  private final RdfOkfSignalProjector okfSignalProjector;
  private final Supplier<RelationshipTypeResolver> relationshipTypeResolverSupplier;
  private final RdfProjectionLoaders projectionLoaders;
  private final RdfWriteDelivery delivery;
  private final InferenceRuleRepository inferenceRuleRepository;
  private final AssertedOnlyQueries assertedOnlyQueries =
      new AssertedOnlyQueries(
          this::listAllGraphs,
          () -> InferenceRuleRepository.inferredGraphPrefix(getBaseUri()),
          AssertedOnlyQueries.GRAPH_LIST_TTL);
  private final Cache<String, String> entityGraphCache =
      Caffeine.newBuilder()
          .maximumSize(GRAPH_CACHE_MAX_SIZE)
          .expireAfterWrite(Duration.ofSeconds(GRAPH_CACHE_TTL_SECONDS))
          .build();
  private final Cache<String, String> truncatedGraphCache =
      Caffeine.newBuilder()
          .maximumSize(GRAPH_CACHE_MAX_SIZE)
          .expireAfterWrite(Duration.ofSeconds(TRUNCATED_GRAPH_CACHE_TTL_SECONDS))
          .build();
  private static RdfRepository INSTANCE;

  /**
   * Per-thread cache of (fullPredicateIRI → configured type name) used by
   * {@link #extractPredicateName(String)} during a single graph-build pass.
   * {@link #parseGlossaryTermGraphResults(String, boolean, UUID, UUID, int, int)}
   * builds and clears the map; everything
   * else sees an empty optional and short-circuits to the URI local-name
   * fallback. Pre-fix the lookup walked the full configured-types list per
   * edge — O(edges × relationTypes) with a regex+concat per iteration.
   */
  private static final ThreadLocal<java.util.Map<String, String>> predicateNameCache =
      new ThreadLocal<>();

  private RdfRepository(RdfConfiguration config) {
    this.config = config;
    this.datasetNames = RdfDatasetNames.from(config);
    this.relationshipTypeResolverSupplier = RdfRepository::configuredRelationshipTypeResolver;
    this.projectionLoaders = RdfProjectionLoaders.defaults();
    this.okfSignalProjector =
        new RdfOkfSignalProjector(
            config.getBaseUri() != null ? config.getBaseUri().toString() : DEFAULT_BASE_URI);
    if (config.getEnabled() != null && config.getEnabled()) {
      final RdfStorageInterface configuredStorage = RdfStorageFactory.createStorage(config);
      this.datasetManager =
          new RdfDatasetManager(
              datasetNames,
              new RdfRebuildStore(
                  Entity.getJdbi(), Clock.systemUTC(), RdfRebuildStore.DEFAULT_LIMITS),
              Clock.systemUTC(),
              name -> RdfStorageFactory.createStorage(config, name),
              Duration.ofMillis(RdfStorageInterface.resolveRequestTimeoutMs(config)),
              releaseId -> OntologyActiveGraph.releaseModel(Entity.getCollectionDAO(), releaseId));
      datasetManager.registerConfiguredStorage(configuredStorage);
      this.delivery = RdfWriteDelivery.DIRECT;
      this.inferenceRuleRepository =
          new InferenceRuleRepository(
              Entity.getCollectionDAO().rdfInferenceRuleDAO(), config.getBaseUri().toString());
      this.storageService =
          servingChain(
              datasetManager.routedStorage(delivery), inferenceRuleRepository, assertedOnlyQueries);
      this.translator =
          new JsonLdTranslator(
              JsonUtils.getObjectMapper(),
              config.getBaseUri().toString(),
              LiveTagLookup.database(),
              ConceptBindingLookup.database(),
              ReferenceScope.LIVE);
      this.documentTranslator =
          new JsonLdTranslator(
              JsonUtils.getObjectMapper(),
              config.getBaseUri().toString(),
              LiveTagLookup.database(),
              ReferenceScope.ALL);
      LOG.info("RDF Repository initialized with {} storage", config.getStorageType());
      warnAboutIgnoredInferenceSettings(config);

      loadOntologies();
    } else {
      this.datasetManager = null;
      this.delivery = RdfWriteDelivery.DIRECT;
      this.inferenceRuleRepository = null;
      this.storageService = null;
      this.translator = null;
      this.documentTranslator = null;
      LOG.info("RDF Repository disabled");
    }
  }

  /** A view of {@code base} whose serving writes are made for {@code delivery}. */
  private RdfRepository(final RdfRepository base, final RdfWriteDelivery delivery) {
    this.config = base.config;
    this.datasetNames = base.datasetNames;
    this.datasetManager = base.datasetManager;
    this.translator = base.translator;
    this.documentTranslator = base.documentTranslator;
    this.okfSignalProjector = base.okfSignalProjector;
    this.relationshipTypeResolverSupplier = base.relationshipTypeResolverSupplier;
    this.projectionLoaders = base.projectionLoaders;
    this.delivery = delivery;
    this.inferenceRuleRepository = base.inferenceRuleRepository;
    if (datasetManager == null) {
      // Without dataset routing there is no pause to meet; only who owns a failure changes.
      this.storageService = base.storageService;
    } else {
      // Graph tracking is shared, so a graph the view creates is known to every query.
      this.storageService =
          servingChain(
              datasetManager.routedStorage(delivery),
              inferenceRuleRepository,
              base.assertedOnlyQueries);
    }
  }

  private static RdfStorageInterface servingChain(
      final RdfStorageInterface routed,
      final InferenceRuleRepository inferenceRules,
      final AssertedOnlyQueries asserted) {
    return new AssertedGraphTrackingRdfStorage(
        new InferenceInvalidatingRdfStorage(routed, inferenceRules), asserted, KNOWLEDGE_GRAPH);
  }

  /**
   * This repository with its serving writes made for {@code delivery}: the live-write queue and the
   * holder of the maintenance pause each write through their own view. See {@link
   * RdfWriteDelivery}.
   */
  public RdfRepository forDelivery(final RdfWriteDelivery delivery) {
    return delivery.equals(this.delivery) ? this : new RdfRepository(this, delivery);
  }

  /**
   * A failure the live-write queue retries belongs to the queue; any other caller's write is lost,
   * so it marks the projection degraded.
   */
  private void recordFailure(final Exception failure) {
    if (!delivery.retriedByQueue()) {
      RdfProjectionHealth.markDegraded(failure);
    }
  }

  private static void warnAboutIgnoredInferenceSettings(final RdfConfiguration rdfConfiguration) {
    if (Boolean.TRUE.equals(rdfConfiguration.getInferenceEnabled())
        || Boolean.TRUE.equals(rdfConfiguration.getCacheInferredTriples())) {
      LOG.warn(
          "rdf.inferenceEnabled, defaultInferenceLevel, cacheInferredTriples and "
              + "maxInMemoryInferenceTriples are ignored: OpenMetadata no longer runs reasoners in "
              + "its own process. Enable materializedInferenceEnabled to query saved inference graphs in Fuseki.");
    }
  }

  RdfRepository(
      RdfConfiguration config, RdfStorageInterface storageService, JsonLdTranslator translator) {
    this(config, storageService, translator, RdfRepository::configuredRelationshipTypeResolver);
  }

  RdfRepository(
      final RdfConfiguration config,
      final RdfStorageInterface storageService,
      final JsonLdTranslator translator,
      final Supplier<RelationshipTypeResolver> relationshipTypeResolverSupplier) {
    this(
        config,
        storageService,
        translator,
        relationshipTypeResolverSupplier,
        RdfProjectionLoaders.defaults());
  }

  RdfRepository(
      final RdfConfiguration config,
      final RdfStorageInterface storageService,
      final JsonLdTranslator translator,
      final Supplier<RelationshipTypeResolver> relationshipTypeResolverSupplier,
      final RdfProjectionLoaders projectionLoaders) {
    this.config = config;
    this.datasetNames = RdfDatasetNames.from(config);
    this.datasetManager = null;
    this.delivery = RdfWriteDelivery.DIRECT;
    this.inferenceRuleRepository = null;
    this.storageService = storageService;
    this.translator = translator;
    this.documentTranslator = translator;
    this.okfSignalProjector =
        new RdfOkfSignalProjector(
            config.getBaseUri() != null ? config.getBaseUri().toString() : DEFAULT_BASE_URI);
    this.relationshipTypeResolverSupplier = relationshipTypeResolverSupplier;
    this.projectionLoaders = projectionLoaders;
  }

  static int resolveBulkEntityBatchSize(RdfConfiguration config) {
    return positiveInt(config.getBulkEntityBatchSize(), DEFAULT_BULK_ENTITY_BATCH_SIZE);
  }

  static int resolveBulkRelationshipSourceBatchSize(RdfConfiguration config) {
    return positiveInt(
        config.getBulkRelationshipSourceBatchSize(), DEFAULT_BULK_RELATIONSHIP_SOURCE_BATCH_SIZE);
  }

  static int resolveBulkLineageEdgeBatchSize(RdfConfiguration config) {
    return positiveInt(config.getBulkLineageEdgeBatchSize(), DEFAULT_BULK_LINEAGE_EDGE_BATCH_SIZE);
  }

  /**
   * Whether this deployment *can* run blue/green rebuilds. Whether a given rebuild *should* is a
   * per-run choice on the app configuration ({@code blueGreenRebuild}), because it changes the
   * shape of one run rather than the capability of the server.
   */
  public boolean supportsBlueGreenRebuild() {
    return isEnabled() && storageService.supportsDatasetManagement();
  }

  /** Dataset named in the configured endpoint — what serving used before blue/green existed. */
  public String configuredDatasetName() {
    return datasetNames.base();
  }

  /** Read the durable serving pointer; writes acquire its database fence before routing. */
  public String activeDatasetName() {
    if (datasetManager != null) {
      return datasetManager.activeDataset();
    }
    String pointer = null;
    try {
      CollectionDAO dao = Entity.getCollectionDAO();
      pointer = dao != null ? dao.rdfActiveDatasetDAO().getActiveDataset() : null;
    } catch (Exception e) {
      LOG.debug("Could not read active RDF dataset pointer; using configured dataset", e);
    }
    return pointer != null && !pointer.isBlank() ? pointer : storageService.currentDatasetName();
  }

  /** Fixed alternates keep the number of dataset directories bounded across runs. */
  public String resolveBuildDatasetName() {
    return datasetNames.alternate(activeDatasetName());
  }

  static String alternateDatasetName(String base, String activeDataset) {
    return new RdfDatasetNames(base).alternate(activeDataset);
  }

  public RdfRepository forRun(
      final String dataset, final String rebuildId, final long appendBudget) {
    final RdfStorageInterface storage =
        dataset == null
            ? storageService
            : requireDatasetManager().buildStorage(new BuildTarget(rebuildId, dataset));
    final RdfRepository view =
        new RdfRepository(
            config, storage, translator, relationshipTypeResolverSupplier, projectionLoaders);
    view.setAppendPayloadBudgetOverride(appendBudget);
    return view;
  }

  public BuildTarget beginBlueGreenRebuild() {
    return requireDatasetManager().begin();
  }

  public void renewBuild(final BuildTarget target) {
    requireDatasetManager().heartbeat(target);
  }

  /**
   * Returns the disk of a dataset a blue/green promotion retired: nothing reads it again, and the
   * next build would clear it before use anyway. Call it holding the reindex lock.
   */
  public CompactionResult clearRetiredDataset(final String dataset) {
    return requireDatasetManager().clearRetired(dataset, maintenanceBudget());
  }

  public void abandonBuild(final BuildTarget target) {
    requireDatasetManager().abort(target, "RDF indexing run failed or was stopped");
  }

  private RdfDatasetManager requireDatasetManager() {
    if (datasetManager == null) {
      throw new IllegalStateException("Coordinated RDF dataset routing is unavailable");
    }
    return datasetManager;
  }

  /** Replay live mutations and atomically publish the completed rebuild generation. */
  public void activateDataset(String datasetName, String rebuildId, String updatedBy) {
    requireDatasetManager().promote(new BuildTarget(rebuildId, datasetName), updatedBy);
    assertedOnlyQueries.graphsChanged();
    LOG.info("RDF serving dataset switched to '{}'", datasetName);
  }

  long payloadBudgetBytes(RdfWriteMode writeMode) {
    long result;
    if (writeMode == RdfWriteMode.INSERT_ONLY) {
      long configured = RdfStorageInterface.resolveMaxAppendPayloadBytes(config);
      long override = appendBudgetOverrideBytes.get();
      result = override > 0 ? Math.min(configured, override) : configured;
    } else {
      result = RdfStorageInterface.resolveMaxUpdatePayloadBytes(config);
    }
    return result;
  }

  /** Configured (pre-override) insert-only budget; the ceiling auto-tune may shrink from. */
  public long configuredAppendPayloadBytes() {
    return RdfStorageInterface.resolveMaxAppendPayloadBytes(config);
  }

  /**
   * Run-scoped auto-tune override for the insert-only append budget. Only ever shrinks the
   * configured value (the operator's config remains the ceiling); cleared by the indexing app in
   * its run teardown so live appends after the run see the configured budget again.
   */
  public void setAppendPayloadBudgetOverride(long bytes) {
    appendBudgetOverrideBytes.set(Math.max(0, bytes));
  }

  public void clearAppendPayloadBudgetOverride() {
    appendBudgetOverrideBytes.set(0);
  }

  public OptionalLong fetchStorageMaxHeapBytes() {
    return storageService.fetchServerMaxHeapBytes();
  }

  static final int BATCH_WRITE_BUDGET_TIMEOUT_MULTIPLIER = 4;

  /**
   * Wall-clock budget for one indexer batch's write cascade (the bulk attempt plus bisect
   * fallback leaves). Bounding it at a small multiple of the per-request timeout means a
   * pathological batch costs minutes, never hours — the 164-hour production incident was exactly
   * an unbounded cascade of timeout × retries × per-entity fallback per batch.
   */
  public long batchWriteBudgetMs() {
    return BATCH_WRITE_BUDGET_TIMEOUT_MULTIPLIER
        * RdfStorageInterface.resolveRequestTimeoutMs(config);
  }

  private static int positiveInt(Integer value, int defaultValue) {
    return value != null && value > 0 ? value : defaultValue;
  }

  private void loadOntologies() {
    try {
      OntologyLoader loader = new OntologyLoader(this);
      if (!loader.areOntologiesLoaded()) {
        LOG.info("Loading OpenMetadata ontologies into RDF store");
        loader.loadOntologies();
      } else {
        LOG.info("OpenMetadata ontologies already loaded");
      }
    } catch (Exception e) {
      LOG.error("Failed to load ontologies", e);
    }
  }

  // CLEAR ALL (called by clearAll()) wipes the ontology and shapes graphs too.
  // Callers that wipe the dataset must invoke this afterwards so SPARQL queries
  // that depend on the ontology don't break. Unlike loadOntologies() this skips
  // the "already loaded" guard — areOntologiesLoaded() would return false right
  // after a CLEAR, but we want to unconditionally reload.
  //
  // OntologyLoader.loadOntologies swallows its own exceptions, so we verify via
  // areOntologiesLoaded() afterwards and throw on failure. Otherwise callers
  // would silently proceed against an empty ontology graph.
  public void reloadOntologies() {
    if (!isEnabled()) {
      return;
    }
    OntologyLoader loader = new OntologyLoader(this);
    loader.loadOntologies();
    if (!loader.areOntologiesLoaded()) {
      throw new RuntimeException(
          "Failed to reload ontologies into RDF store; ontology graph is still empty after load");
    }
    LOG.info("Reloaded OpenMetadata ontologies into RDF store");
  }

  public static void initialize(RdfConfiguration config) {
    if (INSTANCE != null) {
      LOG.warn("RdfRepository already initialized; replacing instance with the new configuration");
    }
    INSTANCE = new RdfRepository(config);
  }

  public static RdfRepository getInstance() {
    if (INSTANCE == null) {
      throw new IllegalStateException("RdfRepository not initialized");
    }
    return INSTANCE;
  }

  public static RdfRepository getInstanceOrNull() {
    return INSTANCE;
  }

  public static void reset() {
    if (INSTANCE != null) {
      INSTANCE.close();
    }
    INSTANCE = null;
  }

  public boolean isEnabled() {
    return config.getEnabled() != null && config.getEnabled() && storageService != null;
  }

  public boolean refreshPolicyAstSupport() {
    return isEnabled() && storageService.refreshPolicyAstSupport();
  }

  public String getBaseUri() {
    if (config.getBaseUri() == null) {
      throw new IllegalStateException("RDF baseUri is not configured");
    }
    return config.getBaseUri().toString();
  }

  public void ensureStorageReady() {
    if (!isEnabled()) {
      return;
    }
    storageService.ensureStorageReady();
  }

  public void refreshEntity(final String entityType, final UUID entityId) {
    final EntityInterface<?> entity;
    try {
      entity = projectionLoaders.entityLoader().apply(entityType, entityId);
    } catch (EntityNotFoundException | EntityRelationshipNotFoundException exception) {
      // A queued update can outlive a hard delete, or run while its cascade has removed the
      // entity's required parent link but not yet its row. Reconcile that tombstone instead of
      // restoring an obsolete snapshot or leaving a failed retry at the head of the queue, which
      // reads as a degraded projection and refuses every non-admin graph read until it clears.
      delete(new EntityReference().withType(entityType).withId(entityId));
      return;
    }
    if (Entity.TABLE.equals(entityType) && isEnabled()) {
      refreshTable(entity);
    } else {
      createOrUpdate(entity);
    }
  }

  /**
   * A column test can show its evidence only while its column resolves and its tags allow it
   * (ADR:2026-11-18-the-rdf-graph-carries-the-latest-quality-evidence).
   */
  private void refreshTable(final EntityInterface<?> table) {
    try {
      final String tableUri = entityUri(Entity.TABLE, table.getId());
      final Map<String, Set<RDFNode>> previousColumnTags =
          RdfColumnTags.read(
              storageService.executeSparqlQuery(
                  RdfColumnTags.storedQuery(KNOWLEDGE_GRAPH, tableUri),
                  RdfColumnTags.RESULTS_FORMAT));
      final Model projection = translator.toRdf(table);
      if (!previousColumnTags.equals(RdfColumnTags.of(projection, tableUri))) {
        // A failed requeue must leave the previous projection for the retry to compare.
        projectionLoaders.testCaseRequeue().requeueTestCasesOf(table.getFullyQualifiedName());
      }
      storeProjection(table, projection);
      if (table instanceof Table tableEntity) {
        projectOkfSignals(tableEntity);
      }
    } catch (RuntimeException failure) {
      throw projectionFailure(table, failure);
    }
  }

  public void refreshOntologyGraph(final UUID ontologyId) {
    projectionLoaders.ontologyGraphs().get().refresh(ontologyId, storageService);
  }

  /** Hands the assets bound to a concept of the ontology to {@code pageAction}, page by page. */
  public void forEachBoundAssetPage(
      final UUID ontologyId, final Consumer<List<EntityReference>> pageAction) {
    String after = "";
    List<EntityReference> page;
    do {
      page =
          projectionLoaders
              .boundAssets()
              .page(ontologyId, after, RdfProjectionLoaders.BoundAssets.PAGE_SIZE);
      if (!page.isEmpty()) {
        pageAction.accept(page);
        after = page.getLast().getId().toString();
      }
    } while (page.size() == RdfProjectionLoaders.BoundAssets.PAGE_SIZE);
  }

  public void rebuildOntologyGraphs() {
    projectionLoaders.ontologyGraphs().get().rebuild(storageService);
  }

  /**
   * Projects a lineage edge with the details stored for it now, including column lineage, so live
   * edits and reindexing write the same triples. A replay that finds the edge gone, such as an add
   * replayed after the edge was deleted, or one of its ends soft-deleted, removes it instead.
   */
  public void refreshLineage(final EntityRelationship lineage) {
    final Optional<RdfProjectionLoaders.StoredLineageEdge> storedEdge =
        projectionLoaders.lineageDetailsLoader().load(lineage.getFromId(), lineage.getToId());
    if (storedEdge.isEmpty() || !hasLiveEnds(lineage)) {
      removeRelationship(lineage);
    } else {
      projectLineage(lineage, storedEdge.get().details());
    }
  }

  /**
   * Replays an added relationship against current SQL state. The graph holds the live catalog only,
   * so an edge whose SQL row was deleted or one of whose ends was soft-deleted after the add was
   * queued removes it instead of resurrecting it.
   */
  public void refreshRelationship(final EntityRelationship relationship) {
    if (!isEnabled() || relationship == null || relationship.getRelationshipType() == null) {
      return;
    }
    if (relationship.getRelationshipType() == Relationship.UPSTREAM) {
      refreshLineage(relationship);
    } else if (!projectionLoaders.relationshipExists(relationship) || !hasLiveEnds(relationship)) {
      removeRelationship(relationship);
    } else {
      addRelationship(relationship);
    }
  }

  /**
   * Replays an added typed glossary relation against current SQL state. The graph holds the live
   * catalog only, so an edge whose SQL row was deleted or one of whose terms was soft-deleted after
   * the add was queued removes its stale triples instead of resurrecting them.
   */
  public void refreshGlossaryTermRelation(
      final UUID fromTermId, final UUID toTermId, final String relationType) {
    if (!isEnabled() || fromTermId == null || toTermId == null) {
      return;
    }
    final Optional<RelationshipType> resolvedType = findGlossaryRelationType(relationType);
    if (resolvedType.isEmpty()) {
      return;
    }
    final RelationshipType type = resolvedType.get();
    final Optional<RelationshipType> inverse =
        relationshipTypeResolver().inverseOf(type, Include.ALL);
    final RdfEntityLiveness.Endpoint from =
        new RdfEntityLiveness.Endpoint(Entity.GLOSSARY_TERM, fromTermId);
    final RdfEntityLiveness.Endpoint to =
        new RdfEntityLiveness.Endpoint(Entity.GLOSSARY_TERM, toTermId);
    final boolean exists =
        !Boolean.TRUE.equals(type.getDeleted())
            && projectionLoaders.liveness().areLive(from, to)
            && RdfProjectionLoaders.hasGlossaryTermRelation(
                projectionLoaders.glossaryTermRelationRows().load(fromTermId, toTermId),
                fromTermId,
                toTermId,
                type.getName(),
                inverse.map(RelationshipType::getName).orElse(null));
    if (exists) {
      addGlossaryTermRelation(fromTermId, toTermId, type.getName());
    } else {
      removeDirectedGlossaryTermRelation(fromTermId, toTermId, type, inverse.orElse(null));
    }
  }

  private boolean hasLiveEnds(final EntityRelationship relationship) {
    return projectionLoaders
        .liveness()
        .areLive(
            new RdfEntityLiveness.Endpoint(relationship.getFromEntity(), relationship.getFromId()),
            new RdfEntityLiveness.Endpoint(relationship.getToEntity(), relationship.getToId()));
  }

  private void projectLineage(final EntityRelationship lineage, final LineageDetails details) {
    try {
      addLineageWithDetails(
          lineage.getFromEntity(),
          lineage.getFromId(),
          lineage.getToEntity(),
          lineage.getToId(),
          RdfLineagePipelines.withLivePipeline(details, projectionLoaders.liveness()));
    } catch (RuntimeException exception) {
      recordFailure(exception);
      throw exception;
    }
  }

  public void createOrUpdate(EntityInterface<?> entity) {
    if (isEnabled()) {
      try {
        storeProjection(entity, translator.toRdf(entity));
        if (entity instanceof Table table) {
          projectOkfSignals(table);
        }
      } catch (RuntimeException failure) {
        throw projectionFailure(entity, failure);
      }
    }
  }

  public String okfSignalsGraphUri() {
    return okfSignalProjector.getOkfSignalsGraphUri();
  }

  /**
   * Projects bounded OKF signals for {@code table} into {@code graph/okf-signals}. Fail-soft so a
   * transient OKF update failure never blocks or degrades core {@code graph/knowledge} writes
   * (ADR:2027-01-01-rdf-okf-signals-live-in-a-dedicated-named-graph).
   */
  public void projectOkfSignals(final Table table) {
    if (isEnabled() && table != null) {
      bulkProjectOkfSignals(List.of(table));
    }
  }

  /** Projects bounded OKF signals for every {@link Table} in {@code entities}, fail-soft per table. */
  public void bulkProjectOkfSignals(final List<? extends EntityInterface<?>> entities) {
    if (isEnabled() && !nullOrEmpty(entities)) {
      final List<Table> tables =
          entities.stream().filter(Table.class::isInstance).map(Table.class::cast).toList();
      if (!tables.isEmpty()) {
        final Map<UUID, TableData> sampleDataByTable = loadMaskedSampleDataBestEffort(tables);
        for (final Table table : tables) {
          final TableData sampleData =
              table.getId() != null && sampleDataByTable.containsKey(table.getId())
                  ? sampleDataByTable.get(table.getId())
                  : table.getSampleData();
          projectSingleTableOkfBestEffort(table, sampleData);
        }
      }
    }
  }

  private Map<UUID, TableData> loadMaskedSampleDataBestEffort(final List<Table> tables) {
    Map<UUID, TableData> loaded = Map.of();
    if (projectionLoaders != null && projectionLoaders.sampleDataLoader() != null) {
      try {
        loaded = projectionLoaders.sampleDataLoader().load(tables);
      } catch (RuntimeException failure) {
        LOG.warn(
            "Failed to load masked sample data for {} table(s); projecting OKF signals from profiles only",
            tables.size(),
            failure);
      }
    }
    return loaded;
  }

  private void projectSingleTableOkfBestEffort(final Table table, final TableData sampleData) {
    try {
      final Model okfModel = okfSignalProjector.project(table, sampleData);
      try {
        final String update = okfSignalProjector.buildUpsertUpdate(table, okfModel);
        if (!nullOrEmpty(update)) {
          storageService.executeSparqlUpdate(update);
        }
      } finally {
        okfModel.close();
      }
    } catch (RuntimeException failure) {
      LOG.warn(
          "Fail-soft OKF signal projection skipped for table {} ({}): {}",
          table.getId(),
          table.getFullyQualifiedName(),
          failure.getMessage());
    }
  }

  private void deleteOkfSignalsBestEffort(final UUID tableId, final String tableFqn) {
    try {
      final String update = okfSignalProjector.buildDeleteUpdate(tableId, tableFqn);
      if (!nullOrEmpty(update)) {
        storageService.executeSparqlUpdate(update);
      }
    } catch (RuntimeException failure) {
      LOG.warn(
          "Fail-soft OKF signal cleanup skipped for deleted table {}: {}",
          tableId,
          failure.getMessage());
    }
  }

  /**
   * Snapshots {@code graph/okf-signals} before an in-place rebuild clear so external SQL-parity
   * signals and existing OKF facts survive {@code CLEAR ALL}. Returns an empty model on failure.
   */
  public Model exportOkfSignalsGraphBestEffort() {
    final Model exported = ModelFactory.createDefaultModel();
    if (isEnabled()) {
      try {
        final String constructQuery =
            "CONSTRUCT { ?s ?p ?o } WHERE { GRAPH <" + okfSignalsGraphUri() + "> { ?s ?p ?o } }";
        final String ntriples =
            storageService.executeSparqlQuery(
                constructQuery,
                "application/n-triples",
                AccessScope.system(AccessScope.SystemReason.RDF_INTERNAL_READ));
        if (!nullOrEmpty(ntriples) && !ntriples.isBlank()) {
          RDFDataMgr.read(exported, new StringReader(ntriples), null, Lang.NTRIPLES);
        }
      } catch (RuntimeException failure) {
        LOG.warn(
            "Could not snapshot {} before rebuild; continuing without preserved OKF triples: {}",
            okfSignalsGraphUri(),
            failure.getMessage());
      }
    }
    return exported;
  }

  /** Restores a previously exported {@code graph/okf-signals} model in bounded INSERT DATA chunks. */
  public void restoreOkfSignalsGraphBestEffort(final Model snapshot) {
    if (isEnabled() && snapshot != null && !snapshot.isEmpty()) {
      try {
        final String graphUri = okfSignalsGraphUri();
        final StmtIterator iterator = snapshot.listStatements();
        while (iterator.hasNext()) {
          insertOkfChunk(graphUri, nextChunk(iterator, OKF_GRAPH_RESTORE_CHUNK_TRIPLES));
        }
        LOG.info("Preserved {} OKF signal triple(s) in {}", snapshot.size(), graphUri);
      } catch (RuntimeException failure) {
        LOG.warn(
            "Could not restore {} after rebuild: {}", okfSignalsGraphUri(), failure.getMessage());
      }
    }
  }

  /** Copies {@code graph/okf-signals} from this serving repository into a blue/green build target. */
  public void copyOkfSignalsTo(final RdfRepository target) {
    if (isEnabled() && target != null && target.isEnabled()) {
      final Model snapshot = exportOkfSignalsGraphBestEffort();
      try {
        target.restoreOkfSignalsGraphBestEffort(snapshot);
      } finally {
        snapshot.close();
      }
    }
  }

  private static Model nextChunk(final StmtIterator iterator, final int maxTriples) {
    final Model chunk = ModelFactory.createDefaultModel();
    int count = 0;
    while (iterator.hasNext() && count < maxTriples) {
      final Statement statement = iterator.nextStatement();
      chunk.add(statement);
      count++;
    }
    return chunk;
  }

  private void insertOkfChunk(final String graphUri, final Model chunk) {
    try {
      if (!chunk.isEmpty()) {
        final StringWriter writer = new StringWriter();
        chunk.write(writer, "N-TRIPLES");
        final String triples = writer.toString();
        if (!triples.isBlank()) {
          storageService.executeSparqlUpdate(
              "INSERT DATA { GRAPH <" + graphUri + "> {\n" + triples + "} }");
        }
      }
    } finally {
      chunk.close();
    }
  }

  private void storeProjection(final EntityInterface<?> entity, final Model projection) {
    final String entityType = entity.getEntityReference().getType();
    LOG.debug(
        "Storing entity in RDF - Type: {}, FQN: {}, Name: {}, ID: {}",
        entityType,
        entity.getFullyQualifiedName(),
        entity.getName(),
        entity.getId());
    storageService.storeEntity(entityType, entity.getId(), projection);
    LOG.debug("Created/Updated entity {} in RDF store", entity.getId());
  }

  private RuntimeException projectionFailure(
      final EntityInterface<?> entity, final RuntimeException failure) {
    recordFailure(failure);
    if (failure instanceof RdfStorageMaintenanceException) {
      return failure;
    }
    LOG.error(
        "Failed to create/update entity {} in RDF - Type: {}, FQN: {}",
        entity.getId(),
        entity.getEntityReference().getType(),
        entity.getFullyQualifiedName(),
        failure);
    return new RuntimeException("Failed to create/update entity in RDF", failure);
  }

  /**
   * Bulk variant of {@link #createOrUpdate(EntityInterface)} — translates every
   * entity to RDF and forwards the batch to the storage layer. Used by the
   * indexer batch path; production hot path (per-entity hooks) keeps calling
   * {@link #createOrUpdate}.
   *
   * <p>From the caller's perspective: all-or-nothing — a single thrown
   * exception means the caller should retry the whole batch (or retry singleton
   * batches for per-row error attribution). The indexer in
   * {@code RdfBatchProcessor.processEntities} does the latter while preserving
   * the run's write mode.
   *
   * <p>Implementation note: {@link
   * org.openmetadata.service.rdf.storage.JenaFusekiStorage#bulkStoreEntities}
   * runs each configured repository chunk as a SINGLE SPARQL UPDATE containing
   * one VALUES-scoped DELETE and an {@code INSERT DATA} block with the unioned N-Triples body.
   * Fuseki executes the two operations
   * UPDATEs in one transaction, so each chunk is atomic at the storage side.
   * The per-entity fallback in {@code RdfBatchProcessor.processEntities} keeps
   * row-level failure attribution when a chunk fails.
   */
  public void bulkCreateOrUpdate(List<? extends EntityInterface<?>> entities) {
    bulkCreateOrUpdate(entities, RdfWriteMode.RECONCILE);
  }

  public void bulkCreateOrUpdate(
      List<? extends EntityInterface<?>> entities, RdfWriteMode writeMode) {
    if (!isEnabled() || entities == null || entities.isEmpty()) {
      return;
    }
    try {
      bulkStoreEntityRequests(translateEntities(entities), writeMode);
      bulkProjectOkfSignals(entities);
      LOG.debug("Bulk created/updated {} entities in RDF store", entities.size());
    } catch (RdfStorageMaintenanceException heldBack) {
      throw heldBack;
    } catch (Exception e) {
      LOG.error("Failed to bulk create/update {} entities in RDF", entities.size(), e);
      throw new RuntimeException("Failed to bulk create/update entities in RDF", e);
    }
  }

  /**
   * Translation half of {@link #bulkCreateOrUpdate(List, RdfWriteMode)}, exposed separately so the
   * indexing sink can run it on a translate pool while the single writer thread is busy with the
   * previous chunk's storage round trip. Translation is CPU-only and thread-safe (the mapper and
   * its caches are shared, verified under concurrent workers), so hoisting it off the writer
   * thread turns translate time into overlap instead of writer-lock idle time.
   */
  public List<RdfStorageInterface.EntityWriteRequest> translateEntities(
      List<? extends EntityInterface<?>> entities) {
    List<RdfStorageInterface.EntityWriteRequest> requests = new ArrayList<>(entities.size());
    if (isEnabled()) {
      // One label lookup per label type for the whole page, not per entity.
      JsonLdTranslator.Page page = translator.page(entities);
      for (EntityInterface<?> entity : entities) {
        // Per-entity isolation: mapEntityToRdf propagates mapping failures, and the sink
        // translates a whole batch in one task, so an unguarded throw here would record
        // every entity in the batch as failed instead of the one that is actually bad.
        // A skipped entity is reported as a single failure by the caller.
        try {
          String entityType = entity.getEntityReference().getType();
          Model rdfModel = page.toRdf(entity);
          requests.add(
              new RdfStorageInterface.EntityWriteRequest(entityType, entity.getId(), rdfModel));
        } catch (RuntimeException translationFailure) {
          LOG.warn(
              "Skipping entity {} - RDF translation failed: {}",
              entity.getId(),
              translationFailure.getMessage(),
              translationFailure);
        }
      }
    }
    return requests;
  }

  /**
   * Write half of {@link #bulkCreateOrUpdate(List, RdfWriteMode)} for callers holding
   * pre-translated requests. Same chunking, budgets and failure semantics as the combined call.
   */
  public void bulkStorePreTranslated(
      List<RdfStorageInterface.EntityWriteRequest> requests, RdfWriteMode writeMode) {
    if (!isEnabled() || requests == null || requests.isEmpty()) {
      return;
    }
    try {
      bulkStoreEntityRequests(requests, writeMode);
    } catch (RdfStorageMaintenanceException heldBack) {
      throw heldBack;
    } catch (Exception e) {
      LOG.error("Failed to bulk store {} pre-translated entities in RDF", requests.size(), e);
      throw new RuntimeException("Failed to bulk create/update entities in RDF", e);
    }
  }

  void bulkStoreEntityRequests(List<RdfStorageInterface.EntityWriteRequest> requests) {
    bulkStoreEntityRequests(requests, RdfWriteMode.RECONCILE);
  }

  void bulkStoreEntityRequests(
      List<RdfStorageInterface.EntityWriteRequest> requests, RdfWriteMode writeMode) {
    if (requests == null || requests.isEmpty()) {
      return;
    }
    for (List<RdfStorageInterface.EntityWriteRequest> chunk :
        chunkByPayloadBudget(requests, writeMode)) {
      if (appendBudgetOverrideBytes.get() > 0 && writeMode == RdfWriteMode.INSERT_ONLY) {
        storageService.bulkStoreEntities(chunk, writeMode, payloadBudgetBytes(writeMode));
      } else {
        storageService.bulkStoreEntities(chunk, writeMode);
      }
    }
  }

  /**
   * Chunks are bounded by BOTH an entity-count cap and an estimated-bytes budget, each of which
   * differs by write mode. Count-only chunking let a batch of wide tables (hundreds of columns
   * each) serialize into multi-MB requests that time out server-side; budgeting by {@code
   * Model.size()} × the per-triple planning factor packs narrow entities densely while wide
   * entities split automatically. A single entity over the budget still ships alone — the storage
   * layer's post-serialization guard owns that case.
   *
   * <p>Insert-only appends get much larger limits than reconciling updates: they carry no DELETE
   * statements, the backend parses them with the streaming parser rather than the SPARQL grammar,
   * and collapsing thousands of transactions into dozens is the dominant throughput lever on a
   * single-writer store.
   */
  private List<List<RdfStorageInterface.EntityWriteRequest>> chunkByPayloadBudget(
      List<RdfStorageInterface.EntityWriteRequest> requests, RdfWriteMode writeMode) {
    boolean appendOnly = writeMode == RdfWriteMode.INSERT_ONLY;
    int maxCount =
        appendOnly
            ? RdfStorageInterface.resolveBulkAppendEntityBatchSize(config)
            : resolveBulkEntityBatchSize(config);
    long byteBudget = payloadBudgetBytes(writeMode);
    List<List<RdfStorageInterface.EntityWriteRequest>> chunks = new ArrayList<>();
    List<RdfStorageInterface.EntityWriteRequest> current = new ArrayList<>();
    long currentBytes = 0;
    for (RdfStorageInterface.EntityWriteRequest request : requests) {
      long estimatedBytes =
          request.model().size() * (long) RdfStorageInterface.ESTIMATED_BYTES_PER_TRIPLE;
      boolean overflows =
          !current.isEmpty()
              && (current.size() >= maxCount || currentBytes + estimatedBytes > byteBudget);
      if (overflows) {
        chunks.add(current);
        current = new ArrayList<>();
        currentBytes = 0;
      }
      current.add(request);
      currentBytes += estimatedBytes;
    }
    if (!current.isEmpty()) {
      chunks.add(current);
    }
    return chunks;
  }

  public void delete(EntityReference entityReference) {
    if (!isEnabled()) {
      return;
    }

    try {
      String entityUri =
          config.getBaseUri().toString()
              + "entity/"
              + entityReference.getType()
              + "/"
              + entityReference.getId();

      String sparqlUpdate = buildEntityDeleteUpdate(entityUri);

      storageService.executeSparqlUpdate(sparqlUpdate);
      if (Entity.TABLE.equals(entityReference.getType())) {
        deleteOkfSignalsBestEffort(
            entityReference.getId(), entityReference.getFullyQualifiedName());
      }
      LOG.debug("Deleted entity {} from RDF store", entityReference.getId());
    } catch (RuntimeException e) {
      recordFailure(e);
      LOG.error("Failed to delete entity {} from RDF", entityReference.getId(), e);
      throw new IllegalStateException("Failed to delete entity from RDF", e);
    }
  }

  public void addRelationship(EntityRelationship relationship) {
    if (!isEnabled()) {
      return;
    }

    // Append the relationship triples directly with INSERT DATA. The previous
    // implementation fetched the entity model, merged the new triple in, then
    // round-tripped through storeEntity — but storeEntity performs a
    // translator-scoped delete (rdf:type, rdfs:label, om:belongsToGlossary,
    // and every literal) on the entity URI before loading the supplied model.
    // Called with a relationship-only model that path wiped the source
    // entity's identity, so subsequent SPARQL queries anchored on rdf:type or
    // om:belongsToGlossary stopped finding the term. INSERT DATA is purely
    // additive and matches the pattern used by addGlossaryTermRelation, which
    // never had this bug.
    try {
      Model relationshipModel = createRelationshipModel(relationship);
      java.io.StringWriter writer = new java.io.StringWriter();
      relationshipModel.write(writer, "N-TRIPLES");
      String triples = writer.toString();
      if (triples.isBlank()) {
        return;
      }
      String insertQuery = "INSERT DATA { GRAPH <" + KNOWLEDGE_GRAPH + "> { " + triples + " } }";
      if (relationship.getRelationshipType() == Relationship.UPSTREAM) {
        insertQuery =
            RdfLineage.legacyDeleteUpdate(
                    KNOWLEDGE_GRAPH,
                    entityUri(relationship.getFromEntity(), relationship.getFromId()),
                    entityUri(relationship.getToEntity(), relationship.getToId()))
                + ";\n"
                + insertQuery;
      }
      storageService.executeSparqlUpdate(insertQuery);
      LOG.debug("Added relationship {} to RDF store", relationship);
    } catch (Exception e) {
      recordFailure(e);
      LOG.error("Failed to add relationship to RDF", e);
      throw new RuntimeException("Failed to add relationship to RDF", e);
    }
  }

  private Model createRelationshipModel(EntityRelationship relationship) {
    Model model = ModelFactory.createDefaultModel();

    model.setNsPrefix("om", "https://open-metadata.org/ontology/");
    model.setNsPrefix("prov", "http://www.w3.org/ns/prov#");
    model.setNsPrefix("dct", "http://purl.org/dc/terms/");

    String fromUri =
        config.getBaseUri().toString()
            + "entity/"
            + relationship.getFromEntity()
            + "/"
            + relationship.getFromId();
    String toUri =
        config.getBaseUri().toString()
            + "entity/"
            + relationship.getToEntity()
            + "/"
            + relationship.getToId();

    Resource fromResource = model.createResource(fromUri);
    Resource toResource = model.createResource(toUri);

    String relationshipType = relationship.getRelationshipType().value();
    Property predicate = getRelationshipPredicate(relationshipType, model);

    if (relationship.getRelationshipType() == Relationship.UPSTREAM) {
      RdfLineage.addToModel(model, fromResource, toResource);
    } else {
      fromResource.addProperty(predicate, toResource);
    }

    return model;
  }

  private Property getRelationshipPredicate(String relationshipType, Model model) {
    return model.createProperty(getRelationshipPredicateUri(relationshipType));
  }

  // Resolve the full predicate URI for a relationship type. Single source of
  // truth used by:
  //   - addRelationship / bulkAddRelationships (insert path)
  //   - removeRelationship (live delete path)
  //   - RELATIONSHIP_HOOK_PREDICATES below (predicate-scoped reconciliation)
  // Keep static — the mapping has no per-instance state, and constructing
  // RELATIONSHIP_HOOK_PREDICATES at class init needs a static accessor.
  static String getRelationshipPredicateUri(String relationshipType) {
    return switch (relationshipType.toLowerCase(Locale.ROOT)) {
      case "contains" -> "https://open-metadata.org/ontology/contains";
      case "uses" -> "http://www.w3.org/ns/prov#used";
      case "owns" -> "https://open-metadata.org/ontology/owns";
      case "parentof" -> "https://open-metadata.org/ontology/parentOf";
      case "childof" -> "https://open-metadata.org/ontology/childOf";
      case "relatedto" -> "https://open-metadata.org/ontology/relatedTo";
      case "appliedto" -> "https://open-metadata.org/ontology/appliedTo";
      case "testedby" -> "https://open-metadata.org/ontology/testedBy";
      case "upstream" -> RdfLineage.DOWNSTREAM;
      case "downstream" -> "http://www.w3.org/ns/prov#wasInfluencedBy";
      case "joinedwith" -> "https://open-metadata.org/ontology/joinedWith";
      case "processedby" -> "http://www.w3.org/ns/prov#wasGeneratedBy";
      default -> "https://open-metadata.org/ontology/" + relationshipType;
    };
  }

  // Predicate URIs that addRelationship / bulkAddRelationships /
  // removeRelationship operate on, EXCLUDING the lineage edge predicates
  // (prov:wasDerivedFrom, om:upstream, om:downstream, om:hasLineageDetails) which are managed
  // independently by addLineageWithDetails. Used by
  // clearOutgoingEntityRelationships and JenaFusekiStorage.bulkStoreRelationships
  // to scope the per-source DELETE so translator-managed URI triples
  // (om:hasOwner / om:hasTag / etc., see RdfPropertyMapper.TRANSLATOR_MANAGED_DIRECT_PREDICATES)
  // and lineage triples are NOT wiped during relationship reconciliation.
  public static final Set<String> RELATIONSHIP_HOOK_PREDICATES =
      computeRelationshipHookPredicates();

  private static Set<String> computeRelationshipHookPredicates() {
    Set<String> predicates = new LinkedHashSet<>();
    for (Relationship rel : Relationship.values()) {
      String value = rel.value();
      // Lineage is owned by addLineageWithDetails — its DELETE is scoped to
      // the lineageDetails sub-resource, not the relationship hook layer.
      if ("upstream".equalsIgnoreCase(value)) {
        continue;
      }
      predicates.add(getRelationshipPredicateUri(value));
    }
    return java.util.Collections.unmodifiableSet(predicates);
  }

  // Source-entity reference used for reconciling outgoing entity-to-entity edges.
  // Carries just the (type, id) tuple needed to build an entity URI; we avoid
  // reusing EntityReference here because callers (RdfBatchProcessor) only have
  // those two fields after a batch fetch and we don't want to populate the rest.
  public record EntitySourceRef(String entityType, UUID entityId) {}

  // Clear outgoing relationship-hook edges (om:contains, om:owns, prov:used,
  // etc. — see RELATIONSHIP_HOOK_PREDICATES) for the given sources. Lineage
  // predicates are NOT in the set (managed by addLineageWithDetails), and
  // translator-managed predicates (om:hasOwner, om:hasTag, om:hasGlossaryTerm,
  // om:belongsToDomain, … — see RdfPropertyMapper.TRANSLATOR_MANAGED_DIRECT_PREDICATES)
  // are also NOT in the set, so this clear is safe to run before
  // bulkAddRelationships without wiping translator-emitted state.
  //
  // Used by RdfBatchProcessor before bulkAddRelationships to reconcile entities
  // whose last outgoing relationship was removed — those produce zero
  // RelationshipData entries, so bulkStoreRelationships' per-source DELETE
  // would otherwise skip them and the stale edges would persist.
  public void clearOutgoingEntityRelationships(Set<EntitySourceRef> sources) {
    if (!isEnabled() || sources == null || sources.isEmpty()) {
      return;
    }
    if (RELATIONSHIP_HOOK_PREDICATES.isEmpty()) {
      return; // nothing to clear
    }
    Set<String> sourceUris = new LinkedHashSet<>();
    String base = config.getBaseUri().toString();
    for (EntitySourceRef ref : sources) {
      sourceUris.add(base + "entity/" + ref.entityType() + "/" + ref.entityId());
    }
    try {
      storageService.executeSparqlUpdate(buildOutgoingRelationshipDelete(sourceUris));
      LOG.debug("Cleared outgoing relationship-hook edges for {} sources", sources.size());
    } catch (Exception e) {
      LOG.error("Failed to clear outgoing relationship-hook edges", e);
      throw new RuntimeException("Failed to clear outgoing relationship-hook edges", e);
    }
  }

  private static String buildPredicateInList(Set<String> uris) {
    StringBuilder sb = new StringBuilder();
    boolean first = true;
    for (String uri : uris) {
      if (!first) {
        sb.append(", ");
      }
      first = false;
      sb.append('<').append(uri).append('>');
    }
    return sb.toString();
  }

  /** Builds one predicate-scoped delete for every supplied relationship source. */
  public static String buildOutgoingRelationshipDelete(Set<String> sourceUris) {
    if (sourceUris == null || sourceUris.isEmpty()) {
      return "";
    }
    return String.format(
        "DELETE { GRAPH <%s> { ?source ?p ?o } } WHERE { GRAPH <%s> { "
            + "VALUES ?source { %s } ?source ?p ?o . FILTER(?p IN (%s)) } }",
        KNOWLEDGE_GRAPH,
        KNOWLEDGE_GRAPH,
        buildIriValues(sourceUris),
        buildPredicateInList(RELATIONSHIP_HOOK_PREDICATES));
  }

  /**
   * Builds one update that removes an entity's incoming and outgoing triples, its owned resources,
   * the concept binding edges into its columns and the lineage details of its edges.
   */
  public static String buildEntityDeleteUpdate(String entityUri) {
    return String.format(
        "DELETE { GRAPH <%1$s> { ?subject ?p ?o } } WHERE { GRAPH <%1$s> { "
            + "VALUES ?entity { <%2$s> } "
            + "{ ?entity ?p ?o . BIND(?entity AS ?subject) } UNION "
            + "{ ?subject ?p ?entity . BIND(?entity AS ?o) } UNION { %3$s } UNION { %4$s } "
            + "UNION { %5$s } } }",
        KNOWLEDGE_GRAPH,
        entityUri,
        RdfOwnedResources.ownedTriplesPattern(),
        RdfLineage.incidentDetailsTriplesPattern(
            entityUri.substring(entityUri.lastIndexOf('/') + 1)),
        RdfOwnedResources.incomingBindingTriplesPattern());
  }

  private static String buildIriValues(Collection<String> iris) {
    return String.join(" ", iris.stream().map(RdfRepository::asIri).toList());
  }

  public void bulkAddRelationships(List<EntityRelationship> relationships) {
    bulkAddRelationships(relationships, null);
  }

  /**
   * Bulk add relationships, reconciling only the supplied source entities. If
   * {@code reconcileSources} is null (legacy callers), the storage layer falls
   * back to reconciling whatever sources appear in {@code relationships},
   * which is unsafe when the list includes incoming-lineage rows whose
   * {@code fromId} is outside the current entity batch. Indexer callers
   * (RdfBatchProcessor) should always pass the batch's own entities so
   * outside-batch sources keep their unrelated outgoing edges.
   */
  public void bulkAddRelationships(
      List<EntityRelationship> relationships, Set<EntitySourceRef> reconcileSources) {
    bulkAddRelationships(relationships, reconcileSources, RdfWriteMode.RECONCILE);
  }

  public void bulkAddRelationships(
      List<EntityRelationship> relationships,
      Set<EntitySourceRef> reconcileSources,
      RdfWriteMode writeMode) {
    if (!isEnabled()) {
      return;
    }
    // Allow empty relationships + non-empty reconcileSources: that's the
    // zero-edge case (an indexed entity with no current outgoing relationships
    // in MySQL), and we still want bulkStoreRelationships to clear any stale
    // edges that may exist for it in RDF. If BOTH are empty there's nothing
    // to do.
    if (relationships.isEmpty() && (reconcileSources == null || reconcileSources.isEmpty())) {
      return;
    }

    bulkAddLineage(
        relationships.stream()
            .filter(relationship -> relationship.getRelationshipType() == Relationship.UPSTREAM)
            .map(
                relationship ->
                    new LineageEdgeData(
                        relationship.getFromEntity(),
                        relationship.getFromId(),
                        relationship.getToEntity(),
                        relationship.getToId(),
                        null))
            .toList(),
        writeMode);
    final List<EntityRelationship> entityRelationships =
        relationships.stream()
            .filter(relationship -> relationship.getRelationshipType() != Relationship.UPSTREAM)
            .toList();

    try {
      // Pre-compute predicate URIs via getRelationshipPredicate so they match
      // exactly what addRelationship/removeRelationship write/expect (e.g.
      // USES → prov:used). Without this the
      // bulk path would emit `om:<relationshipType>` (lowercase value) and a
      // later removeRelationship for the same edge would target a different
      // predicate URI, leaving the bulk-written triple in place.
      List<RdfStorageInterface.RelationshipData> relationshipDataList = new ArrayList<>();
      // Jena 4's Model has a `close()` method but doesn't implement
      // java.lang.AutoCloseable, so try-with-resources is rejected at compile
      // time. Explicit try/finally close() ensures the in-memory graph backing
      // the temporary properties is released — important because we're only
      // using this model to mint Property URIs for predicate-string extraction.
      Model tempModel = ModelFactory.createDefaultModel();
      try {
        for (EntityRelationship relationship : entityRelationships) {
          String relType = relationship.getRelationshipType().value();
          String predicateUri = getRelationshipPredicate(relType, tempModel).getURI();
          relationshipDataList.add(
              new RdfStorageInterface.RelationshipData(
                  relationship.getFromEntity(),
                  relationship.getFromId(),
                  relationship.getToEntity(),
                  relationship.getToId(),
                  relType,
                  predicateUri));
        }
      } finally {
        tempModel.close();
      }
      if (writeMode == RdfWriteMode.INSERT_ONLY) {
        bulkStoreRelationshipData(relationshipDataList, Set.of());
      } else if (reconcileSources != null) {
        Set<String> sourceUris = new LinkedHashSet<>();
        for (EntitySourceRef ref : reconcileSources) {
          sourceUris.add(
              storageService.buildEntityUri(ref.entityType(), ref.entityId().toString()));
        }
        bulkStoreRelationshipData(relationshipDataList, sourceUris);
      } else {
        Set<String> sourceUris = new LinkedHashSet<>();
        for (RdfStorageInterface.RelationshipData relationshipData : relationshipDataList) {
          sourceUris.add(
              storageService.buildEntityUri(
                  relationshipData.getFromType(), relationshipData.getFromId().toString()));
        }
        bulkStoreRelationshipData(relationshipDataList, sourceUris);
      }
      LOG.debug("Bulk added {} relationships to RDF store", relationships.size());
    } catch (Exception e) {
      LOG.error("Failed to bulk add relationships to RDF", e);
      throw new RuntimeException("Failed to bulk add relationships to RDF", e);
    }
  }

  void bulkStoreRelationshipData(
      List<RdfStorageInterface.RelationshipData> relationships, Set<String> sourceUris) {
    Set<String> effectiveSources = sourceUris != null ? sourceUris : Set.of();
    if (relationships.isEmpty() && effectiveSources.isEmpty()) {
      return;
    }
    if (effectiveSources.isEmpty()) {
      storageService.bulkStoreRelationships(relationships, Set.of());
      return;
    }

    Map<String, List<RdfStorageInterface.RelationshipData>> relationshipsBySource =
        new LinkedHashMap<>();
    List<RdfStorageInterface.RelationshipData> outsideSourceRelationships = new ArrayList<>();
    for (RdfStorageInterface.RelationshipData relationship : relationships) {
      String relationshipSourceUri =
          storageService.buildEntityUri(
              relationship.getFromType(), relationship.getFromId().toString());
      if (effectiveSources.contains(relationshipSourceUri)) {
        relationshipsBySource
            .computeIfAbsent(relationshipSourceUri, ignored -> new ArrayList<>())
            .add(relationship);
      } else {
        outsideSourceRelationships.add(relationship);
      }
    }

    int chunkSize = resolveBulkRelationshipSourceBatchSize(config);
    List<String> sourceChunk = new ArrayList<>(chunkSize);
    for (String sourceUri : effectiveSources) {
      sourceChunk.add(sourceUri);
      if (sourceChunk.size() == chunkSize) {
        bulkStoreRelationshipSourceChunk(sourceChunk, relationshipsBySource);
        sourceChunk.clear();
      }
    }
    if (!sourceChunk.isEmpty()) {
      bulkStoreRelationshipSourceChunk(sourceChunk, relationshipsBySource);
    }
    if (!outsideSourceRelationships.isEmpty()) {
      storageService.bulkStoreRelationships(outsideSourceRelationships, Set.of());
    }
  }

  private void bulkStoreRelationshipSourceChunk(
      List<String> sourceChunk,
      Map<String, List<RdfStorageInterface.RelationshipData>> relationshipsBySource) {
    Set<String> chunkSources = new LinkedHashSet<>(sourceChunk);
    List<RdfStorageInterface.RelationshipData> chunkRelationships = new ArrayList<>();
    for (String sourceUri : sourceChunk) {
      chunkRelationships.addAll(relationshipsBySource.getOrDefault(sourceUri, List.of()));
    }
    storageService.bulkStoreRelationships(chunkRelationships, chunkSources);
  }

  /**
   * Add a lineage relationship with full details (SQL query, pipeline, column lineage). This stores
   * the lineage as structured RDF triples instead of a single JSON literal, enabling rich SPARQL
   * queries like: "Find all tables derived from table X via pipeline Y" or "What columns from
   * source table feed into column Z"
   */
  public void addLineageWithDetails(
      String fromType, UUID fromId, String toType, UUID toId, LineageDetails lineageDetails) {
    if (!isEnabled()) {
      return;
    }

    try {
      Model model = buildLineageModel(fromType, fromId, toType, toId, lineageDetails);
      String fromUri = entityUri(fromType, fromId);
      String toUri = entityUri(toType, toId);
      String detailsUri = lineageDetailsUri(fromId, toId);
      String triples = serializeModel(model);
      if (triples.isBlank()) {
        return;
      }
      String update =
          buildLineageDeleteStatements(fromUri, toUri, detailsUri)
              + ";\n"
              + buildInsertData(triples);
      storageService.executeSparqlUpdate(update);
      LOG.debug("Added lineage with details from {}/{} to {}/{}", fromType, fromId, toType, toId);
    } catch (Exception e) {
      LOG.error(
          "Failed to add lineage with details from {}/{} to {}/{}",
          fromType,
          fromId,
          toType,
          toId,
          e);
      throw new RuntimeException("Failed to add lineage with details", e);
    }
  }

  Model buildLineageModel(
      String fromType, UUID fromId, String toType, UUID toId, LineageDetails lineageDetails) {
    Model model = ModelFactory.createDefaultModel();

    model.setNsPrefix("om", "https://open-metadata.org/ontology/");
    model.setNsPrefix("prov", "http://www.w3.org/ns/prov#");
    model.setNsPrefix("dct", "http://purl.org/dc/terms/");

    String fromUri = entityUri(fromType, fromId);
    String toUri = entityUri(toType, toId);

    Resource fromResource = model.createResource(fromUri);
    Resource toResource = model.createResource(toUri);

    RdfLineage.addToModel(model, fromResource, toResource);

    if (lineageDetails != null) {
      // Deterministic URI: re-indexing the same lineage produces the same URI,
      // letting the DELETE+INSERT idempotency below collapse duplicate
      // LineageDetails resources instead of creating a new one per run.
      String detailsUri = lineageDetailsUri(fromId, toId);
      Resource detailsResource = model.createResource(detailsUri);

      Property hasLineageDetails =
          model.createProperty("https://open-metadata.org/ontology/", "hasLineageDetails");
      fromResource.addProperty(hasLineageDetails, detailsResource);

      detailsResource.addProperty(
          model.createProperty("http://www.w3.org/1999/02/22-rdf-syntax-ns#", "type"),
          model.createResource("https://open-metadata.org/ontology/LineageDetails"));
      // detailsResource is the Activity instance for this lineage edge — it
      // carries Activity-shaped predicates (prov:startedAtTime, endedAtTime,
      // used, hadPlan, wasGeneratedBy, wasAssociatedWith). Type it as
      // prov:Activity so PROV-O reasoners and federated SPARQL clients treat
      // it as one without having to learn the OM-specific type.
      detailsResource.addProperty(
          model.createProperty("http://www.w3.org/1999/02/22-rdf-syntax-ns#", "type"),
          model.createResource("http://www.w3.org/ns/prov#Activity"));

      if (lineageDetails.getSqlQuery() != null && !lineageDetails.getSqlQuery().isEmpty()) {
        detailsResource.addProperty(
            model.createProperty("https://open-metadata.org/ontology/", "sqlQuery"),
            lineageDetails.getSqlQuery());

        // PROV-O Plan: model the SQL transformation recipe as a prov:Plan that
        // the Activity hadPlan. Lets external clients diff/version transformation
        // logic separately from individual runs.
        String planUri = detailsUri + "/plan";
        Resource planResource = model.createResource(planUri);
        planResource.addProperty(
            model.createProperty("http://www.w3.org/1999/02/22-rdf-syntax-ns#", "type"),
            model.createResource("http://www.w3.org/ns/prov#Plan"));
        planResource.addProperty(
            model.createProperty("http://www.w3.org/ns/prov#", "value"),
            lineageDetails.getSqlQuery());
        detailsResource.addProperty(
            model.createProperty("http://www.w3.org/ns/prov#", "hadPlan"), planResource);
      }

      if (lineageDetails.getSource() != null) {
        detailsResource.addProperty(
            model.createProperty("https://open-metadata.org/ontology/", "lineageSource"),
            lineageDetails.getSource().value());
      }

      if (lineageDetails.getDescription() != null && !lineageDetails.getDescription().isEmpty()) {
        detailsResource.addProperty(
            model.createProperty("http://purl.org/dc/terms/", "description"),
            lineageDetails.getDescription());
      }

      if (lineageDetails.getPipeline() != null && lineageDetails.getPipeline().getId() != null) {
        EntityReference pipeline = lineageDetails.getPipeline();
        String pipelineType = pipeline.getType() != null ? pipeline.getType() : "pipeline";
        String pipelineUri =
            config.getBaseUri().toString() + "entity/" + pipelineType + "/" + pipeline.getId();
        Resource pipelineResource = model.createResource(pipelineUri);

        detailsResource.addProperty(
            model.createProperty("http://www.w3.org/ns/prov#", "wasGeneratedBy"), pipelineResource);

        // PROV-O inverse: pipeline prov:generated lineageDetails. Emitting both
        // directions lets activity-side queries ("what did this pipeline produce?")
        // run without needing reverse-property reasoning support in the triple store.
        pipelineResource.addProperty(
            model.createProperty("http://www.w3.org/ns/prov#", "generated"), detailsResource);
      }

      // PROV-O input: lineageDetails prov:used <upstream entity>. Completes the
      // standard PROV-O Entity → Activity → Entity chain alongside wasDerivedFrom,
      // so external SPARQL clients can query "what inputs did this activity use?".
      detailsResource.addProperty(
          model.createProperty("http://www.w3.org/ns/prov#", "used"), fromResource);

      if (lineageDetails.getColumnsLineage() != null
          && !lineageDetails.getColumnsLineage().isEmpty()) {
        Property hasColumnLineage =
            model.createProperty("https://open-metadata.org/ontology/", "hasColumnLineage");

        int colLineageIndex = 0;
        for (org.openmetadata.schema.type.ColumnLineage colLineage :
            lineageDetails.getColumnsLineage()) {
          // Deterministic URI per (lineage edge, target column) so re-indexing
          // doesn't multiply column-lineage resources. The index suffix is a
          // tiebreaker so distinct toColumn values that normalize to the same
          // string (e.g. `a-b` and `a_b` both → `a_b` after the
          // [^A-Za-z0-9]→`_` replacement) don't collapse to one resource.
          String safeName =
              colLineage.getToColumn() != null
                  ? colLineage.getToColumn().replaceAll("[^A-Za-z0-9]", "_")
                  : "noTarget";
          String colLineageUri = detailsUri + "/columnLineage/" + safeName + "_" + colLineageIndex;
          Resource colLineageResource = model.createResource(colLineageUri);
          colLineageIndex++;

          detailsResource.addProperty(hasColumnLineage, colLineageResource);
          colLineageResource.addProperty(
              model.createProperty("http://www.w3.org/1999/02/22-rdf-syntax-ns#", "type"),
              model.createResource("https://open-metadata.org/ontology/ColumnLineage"));

          if (colLineage.getFromColumns() != null) {
            for (String fromCol : colLineage.getFromColumns()) {
              addColumnLineageEndpoint(
                  model, colLineageResource, ColumnLineageEndpoint.SOURCE, fromCol);
            }
          }

          if (colLineage.getToColumn() != null) {
            addColumnLineageEndpoint(
                model, colLineageResource, ColumnLineageEndpoint.TARGET, colLineage.getToColumn());
          }

          if (colLineage.getFunction() != null) {
            colLineageResource.addProperty(
                model.createProperty("https://open-metadata.org/ontology/", "transformFunction"),
                colLineage.getFunction());
          }
        }
      }

      // dct:created and dct:modified carry the same xsd:dateTime as the PROV-O times, as the
      // entity projection writes them, so each predicate has one datatype.
      if (lineageDetails.getCreatedAt() != null) {
        final Literal createdAt =
            model.createTypedLiteral(
                java.time.Instant.ofEpochMilli(lineageDetails.getCreatedAt()).toString(),
                org.apache.jena.datatypes.xsd.XSDDatatype.XSDdateTime);
        detailsResource.addProperty(
            model.createProperty("http://purl.org/dc/terms/", "created"), createdAt);
        // PROV-O timing: detailsResource represents the Activity instance, so its
        // createdAt is when the Activity started.
        detailsResource.addProperty(
            model.createProperty("http://www.w3.org/ns/prov#", "startedAtTime"), createdAt);
      }
      if (lineageDetails.getUpdatedAt() != null) {
        final Literal updatedAt =
            model.createTypedLiteral(
                java.time.Instant.ofEpochMilli(lineageDetails.getUpdatedAt()).toString(),
                org.apache.jena.datatypes.xsd.XSDDatatype.XSDdateTime);
        detailsResource.addProperty(
            model.createProperty("http://purl.org/dc/terms/", "modified"), updatedAt);
        // PROV-O timing: updatedAt is when the Activity last completed (or was
        // last observed). For instantaneous activities it equals startedAtTime.
        detailsResource.addProperty(
            model.createProperty("http://www.w3.org/ns/prov#", "endedAtTime"), updatedAt);
      }

      if (lineageDetails.getCreatedBy() != null) {
        detailsResource.addProperty(
            model.createProperty("https://open-metadata.org/ontology/", "lineageCreatedBy"),
            lineageDetails.getCreatedBy());
        // PROV-O agency: the Activity was associated with the Agent (user/bot)
        // that triggered or owns it. We don't know the agent's UUID from a
        // username string, so use a name-based URI under entity/user/.
        String associatedAgentUri =
            config.getBaseUri().toString()
                + "entity/user/"
                + lineageDetails.getCreatedBy().replaceAll("[^A-Za-z0-9_.-]", "_");
        detailsResource.addProperty(
            model.createProperty("http://www.w3.org/ns/prov#", "wasAssociatedWith"),
            model.createResource(associatedAgentUri));
      }
      if (lineageDetails.getUpdatedBy() != null) {
        detailsResource.addProperty(
            model.createProperty("https://open-metadata.org/ontology/", "lineageUpdatedBy"),
            lineageDetails.getUpdatedBy());
      }
    }

    return model;
  }

  /**
   * Column endpoints reference the same column IRIs the table projection mints, so rules can join
   * column lineage with column tags; the FQN literal keeps string matching possible. Only the table
   * projection describes the column itself, so deleting a lineage edge never leaves column triples.
   */
  private void addColumnLineageEndpoint(
      final Model model,
      final Resource columnLineage,
      final ColumnLineageEndpoint endpoint,
      final String columnFqn) {
    final String columnUri = RdfUtils.columnUri(config.getBaseUri().toString(), columnFqn);
    if (columnUri != null) {
      columnLineage.addProperty(
          model.createProperty(OPEN_METADATA_ONTOLOGY_NAMESPACE, endpoint.columnPredicate),
          model.createResource(columnUri));
      columnLineage.addProperty(
          model.createProperty(OPEN_METADATA_ONTOLOGY_NAMESPACE, endpoint.fqnPredicate), columnFqn);
    }
  }

  private enum ColumnLineageEndpoint {
    SOURCE("fromColumn", "fromColumnFqn"),
    TARGET("toColumn", "toColumnFqn");

    private final String columnPredicate;
    private final String fqnPredicate;

    ColumnLineageEndpoint(final String columnPredicate, final String fqnPredicate) {
      this.columnPredicate = columnPredicate;
      this.fqnPredicate = fqnPredicate;
    }
  }

  public record LineageEdgeData(
      String fromType, UUID fromId, String toType, UUID toId, LineageDetails details) {}

  private record LineageDeleteTarget(String fromUri, String toUri, String detailsUri) {}

  public void bulkAddLineage(List<LineageEdgeData> lineageEdges, RdfWriteMode writeMode) {
    if (!isEnabled() || lineageEdges == null || lineageEdges.isEmpty()) {
      return;
    }

    List<LineageEdgeData> edges =
        RdfLineagePipelines.withLivePipelines(lineageEdges, projectionLoaders.liveness());
    try {
      int chunkSize = resolveBulkLineageEdgeBatchSize(config);
      for (int start = 0; start < edges.size(); start += chunkSize) {
        int end = Math.min(start + chunkSize, edges.size());
        bulkStoreLineageChunk(edges.subList(start, end), writeMode);
      }
      LOG.debug("Bulk added {} lineage edges to RDF store", edges.size());
    } catch (Exception e) {
      LOG.error("Failed to bulk add {} lineage edges to RDF", edges.size(), e);
      throw new RuntimeException("Failed to bulk add lineage edges to RDF", e);
    }
  }

  void bulkStoreLineageChunk(List<LineageEdgeData> edges, RdfWriteMode writeMode) {
    if (edges == null || edges.isEmpty()) {
      return;
    }

    // Edge models vary wildly in size (sqlQuery + column lineage), so the
    // count-based chunk from bulkAddLineage gets a second, size-based bound
    // here: flush the accumulated update whenever the estimated body crosses
    // the payload budget instead of letting 50 wide edges ride one request.
    long byteBudget = payloadBudgetBytes(writeMode);
    List<LineageDeleteTarget> deleteTargets = new ArrayList<>();
    Model combinedModel = ModelFactory.createDefaultModel();
    for (LineageEdgeData edge : edges) {
      Model edgeModel =
          buildLineageModel(
              edge.fromType(), edge.fromId(), edge.toType(), edge.toId(), edge.details());
      combinedModel.add(edgeModel);
      edgeModel.close();

      if (writeMode != RdfWriteMode.INSERT_ONLY) {
        deleteTargets.add(
            new LineageDeleteTarget(
                entityUri(edge.fromType(), edge.fromId()),
                entityUri(edge.toType(), edge.toId()),
                lineageDetailsUri(edge.fromId(), edge.toId())));
      }

      long estimatedBytes =
          combinedModel.size() * (long) RdfStorageInterface.ESTIMATED_BYTES_PER_TRIPLE
              + buildLineageDeleteStatement(deleteTargets).length();
      if (estimatedBytes > byteBudget) {
        flushLineageUpdate(deleteTargets, combinedModel);
        deleteTargets = new ArrayList<>();
        combinedModel = ModelFactory.createDefaultModel();
      }
    }
    flushLineageUpdate(deleteTargets, combinedModel);
  }

  private void flushLineageUpdate(List<LineageDeleteTarget> deleteTargets, Model combinedModel) {
    String triples = serializeModel(combinedModel);
    combinedModel.close();
    StringBuilder update = new StringBuilder(buildLineageDeleteStatement(deleteTargets));
    if (!triples.isBlank()) {
      if (!update.isEmpty()) {
        update.append(";\n");
      }
      update.append(buildInsertData(triples));
    }
    if (!update.isEmpty()) {
      storageService.executeSparqlUpdate(update.toString());
    }
  }

  String lineageDetailsUri(UUID fromId, UUID toId) {
    return config.getBaseUri().toString() + "lineageDetails/" + fromId + "/" + toId;
  }

  String buildLineageDeleteStatements(String fromUri, String toUri, String detailsUri) {
    return buildLineageDeleteStatement(
        List.of(new LineageDeleteTarget(fromUri, toUri, detailsUri)));
  }

  private String buildLineageDeleteStatement(List<LineageDeleteTarget> targets) {
    if (targets.isEmpty()) {
      return "";
    }
    StringBuilder exactTriples = new StringBuilder();
    StringBuilder sourceOutputValues = new StringBuilder();
    Set<String> detailsUris = new LinkedHashSet<>();
    for (LineageDeleteTarget target : targets) {
      exactTriples
          .append(" (<")
          .append(target.fromUri())
          .append("> <https://open-metadata.org/ontology/UPSTREAM> <")
          .append(target.toUri())
          .append(">)")
          .append(" (<")
          .append(target.fromUri())
          .append("> <")
          .append(RdfLineage.DOWNSTREAM)
          .append("> <")
          .append(target.toUri())
          .append(">)")
          .append(" (<")
          .append(target.toUri())
          .append("> <")
          .append(RdfLineage.UPSTREAM)
          .append("> <")
          .append(target.fromUri())
          .append(">)")
          .append(" (<")
          .append(target.toUri())
          .append("> <http://www.w3.org/ns/prov#wasDerivedFrom> <")
          .append(target.fromUri())
          .append(">)")
          .append(" (<")
          .append(target.fromUri())
          .append("> <https://open-metadata.org/ontology/hasLineageDetails> <")
          .append(target.detailsUri())
          .append(">)");
      detailsUris.add(target.detailsUri());
      sourceOutputValues
          .append(" (<")
          .append(target.fromUri())
          .append("> <")
          .append(target.toUri())
          .append(">)");
    }
    String detailValues = buildIriValues(detailsUris);
    return String.format(
        "DELETE { GRAPH <%1$s> { ?deleteSubject ?deletePredicate ?deleteObject } } WHERE { "
            + "GRAPH <%1$s> { "
            + "{ VALUES (?deleteSubject ?deletePredicate ?deleteObject) {%2$s } "
            + "?deleteSubject ?deletePredicate ?deleteObject } UNION { %4$s } UNION "
            + "{ VALUES ?details { %3$s } ?details "
            + "(<https://open-metadata.org/ontology/hasColumnLineage>|"
            + "<http://www.w3.org/ns/prov#hadPlan>) ?deleteSubject . "
            + "?deleteSubject ?deletePredicate ?deleteObject } UNION "
            + "{ VALUES ?deleteSubject { %3$s } ?deleteSubject ?deletePredicate ?deleteObject } "
            + "UNION { VALUES ?deleteObject { %3$s } "
            + "?deleteSubject <http://www.w3.org/ns/prov#generated> ?deleteObject . "
            + "BIND(<http://www.w3.org/ns/prov#generated> AS ?deletePredicate) } } }",
        KNOWLEDGE_GRAPH,
        exactTriples,
        detailValues,
        RdfLineage.legacyReverseDeletePattern(sourceOutputValues.toString()));
  }

  private String entityUri(String entityType, UUID entityId) {
    return config.getBaseUri().toString() + "entity/" + entityType + "/" + entityId;
  }

  private static String serializeModel(Model model) {
    StringWriter writer = new StringWriter();
    model.write(writer, "N-TRIPLES");
    return writer.toString();
  }

  private static String buildInsertData(String triples) {
    return "INSERT DATA { GRAPH <" + KNOWLEDGE_GRAPH + "> { " + triples + " } }";
  }

  public void removeRelationship(EntityRelationship relationship) {
    if (!isEnabled()) {
      return;
    }

    try {
      String fromUri =
          config.getBaseUri().toString()
              + "entity/"
              + relationship.getFromEntity()
              + "/"
              + relationship.getFromId();
      String toUri =
          config.getBaseUri().toString()
              + "entity/"
              + relationship.getToEntity()
              + "/"
              + relationship.getToId();
      if (relationship.getRelationshipType() == Relationship.UPSTREAM) {
        storageService.executeSparqlUpdate(
            buildLineageDeleteStatements(
                fromUri,
                toUri,
                lineageDetailsUri(relationship.getFromId(), relationship.getToId())));
        return;
      }
      // Relationships are written to the knowledge graph (see storeRelationship
      // / bulkStoreRelationships / addRelationship) so the DELETE must target
      // the same named graph. A bare DELETE in the default graph never matched
      // any of the stored triples and removeRelationship was effectively a
      // no-op. Also use getRelationshipPredicate so the predicate URI matches
      // exactly what addRelationship wrote (e.g. USES → prov:used),
      // not a naive "<baseUri>ontology/<relationshipType>" concat.
      Model tempModel = ModelFactory.createDefaultModel();
      String predicateUri;
      try {
        predicateUri =
            getRelationshipPredicate(relationship.getRelationshipType().value(), tempModel)
                .getURI();
      } finally {
        tempModel.close();
      }

      String sparqlUpdate =
          String.format(
              "DELETE WHERE { GRAPH <%s> { <%s> <%s> <%s> } }",
              KNOWLEDGE_GRAPH, fromUri, predicateUri, toUri);

      storageService.executeSparqlUpdate(sparqlUpdate);
      LOG.debug("Removed relationship {} from RDF store", relationship);
    } catch (RuntimeException e) {
      recordFailure(e);
      LOG.error("Failed to remove relationship from RDF", e);
      throw new IllegalStateException("Failed to remove relationship from RDF", e);
    }
  }

  public String getEntityAsJsonLd(String entityType, UUID entityId) throws IOException {
    if (!isEnabled()) {
      throw new IllegalStateException("RDF/JSON-LD not enabled");
    }

    try {
      return translator.toJsonLdString(loadEntityDocument(entityType, entityId), true);

    } catch (EntityNotFoundException e) {
      throw e;
    } catch (Exception e) {
      LOG.error("Failed to get entity {} as JSON-LD", entityId, e);
      throw new IOException("Failed to get entity as JSON-LD", e);
    }
  }

  public String getEntityAsRdf(String entityType, UUID entityId, String format) {
    if (!isEnabled()) {
      throw new IllegalStateException("RDF not enabled");
    }

    try {
      Model rdfModel = documentTranslator.toRdf(loadEntityDocument(entityType, entityId));

      // Convert model to requested format
      java.io.StringWriter writer = new java.io.StringWriter();
      String rdfFormat =
          switch (format.toLowerCase(Locale.ROOT)) {
            case "turtle", "ttl" -> "TURTLE";
            case "rdfxml", "xml" -> "RDF/XML";
            case "ntriples", "nt" -> "N-TRIPLES";
            default -> "TURTLE";
          };

      rdfModel.write(writer, rdfFormat);
      return writer.toString();

    } catch (EntityNotFoundException e) {
      throw e;
    } catch (Exception e) {
      LOG.error("Failed to get entity {} as RDF", entityId, e);
      throw new RuntimeException("Failed to get entity as RDF", e);
    }
  }

  private EntityInterface<?> loadEntityDocument(final String entityType, final UUID entityId) {
    final boolean isTestCase = Entity.TEST_CASE.equals(entityType);
    final String fields =
        isTestCase ? String.join(",", RdfIndexingFields.forEntityType(entityType)) : "*";
    final EntityInterface<?> entity =
        Entity.getEntity(entityType, entityId, fields, Include.NON_DELETED);
    if (isTestCase) {
      RdfQualityEvidence.database().attach(entityType, List.of(entity));
    }
    return entity;
  }

  public String executeSparqlQuery(String query, String format) {
    return executeSparqlQueryDirect(query, format);
  }

  public String executeSparqlQueryDirect(String query, String format) {
    return executeSparqlQueryDirect(
        query, format, AccessScope.system(AccessScope.SystemReason.RDF_INTERNAL_READ));
  }

  public String executeSparqlQueryDirect(String query, String format, AccessScope scope) {
    if (!isEnabled()) {
      throw new IllegalStateException("RDF not enabled");
    }
    return storageService.executeSparqlQuery(query, format, scope);
  }

  /** Streams a read query that already names its dataset, so no graph restriction is added. */
  public void readQuery(
      final Query query, final long timeoutMillis, final Consumer<QueryExecution> reader) {
    if (!isEnabled()) {
      throw new IllegalStateException("RDF not enabled");
    }
    storageService.readQuery(query, timeoutMillis, reader);
  }

  /**
   * Runs a read query against asserted data only. Fuseki's union default graph also holds saved
   * inference graphs, so a query that must not see derived triples, such as
   * one at inference level {@code none}, is restricted to the other graphs. A query that declares
   * its own dataset with FROM or FROM NAMED runs as written.
   */
  public String executeAssertedSparqlQuery(final String query, final String format) {
    return executeAssertedSparqlQuery(
        query, format, AccessScope.system(AccessScope.SystemReason.RDF_INTERNAL_READ));
  }

  public String executeAssertedSparqlQuery(
      final String query, final String format, final AccessScope scope) {
    return executeSparqlQueryDirect(assertedOnly(query), format, scope);
  }

  private String assertedOnly(final String query) {
    return supportsMaterializedInference(config) ? assertedOnlyQueries.restrict(query) : query;
  }

  private List<String> listAllGraphs() {
    return storageService.getAllGraphs();
  }

  /**
   * Whether SPARQL queries can read saved custom inference graphs in Fuseki.
   */
  public static boolean supportsMaterializedInference(final RdfConfiguration rdfConfiguration) {
    return Boolean.TRUE.equals(rdfConfiguration.getMaterializedInferenceEnabled())
        && rdfConfiguration.getStorageType() == RdfConfiguration.StorageType.FUSEKI;
  }

  public RdfConfiguration getConfig() {
    return config;
  }

  public List<Map<String, String>> executeSparqlQueryAsJson(String query) {
    String result = executeSparqlQuery(query, "json");
    return parseSparqlJsonResults(result);
  }

  public List<Map<String, String>> executeSparqlQueryDirectAsJson(String query) {
    String result = executeSparqlQueryDirect(query, "json");
    return parseSparqlJsonResults(result);
  }

  private List<Map<String, String>> parseSparqlJsonResults(String jsonResult) {
    List<Map<String, String>> results = new ArrayList<>();
    try {
      JsonNode root = JsonUtils.readTree(jsonResult);
      JsonNode bindings = root.path("results").path("bindings");

      for (JsonNode binding : bindings) {
        Map<String, String> row = new HashMap<>();
        binding
            .fields()
            .forEachRemaining(
                entry -> {
                  JsonNode value = entry.getValue();
                  String val = value.path("value").asText();
                  row.put(entry.getKey(), val);
                });
        results.add(row);
      }
    } catch (Exception e) {
      LOG.error("Failed to parse SPARQL JSON results", e);
    }
    return results;
  }

  /**
   * Runs a query at a supported inference level. Custom inference uses the saved per-rule named
   * graphs in Fuseki's union default graph.
   */
  public InferenceQueryResult executeSparqlQueryWithInferenceResult(
      final String query,
      final String format,
      final String inferenceLevel,
      final AccessScope scope) {
    if (!isEnabled()) {
      throw new IllegalStateException("RDF not enabled");
    }
    requireAvailableInference(inferenceLevel);
    final String results;
    try {
      results = storageService.executeSparqlQuery(query, format, scope);
    } catch (UnsupportedRdfSerializationException | RdfStorageUnsupportedException exception) {
      // Serialization rejections and missing Policy AST capabilities are surfaced directly.
      throw exception;
    } catch (RuntimeException exception) {
      LOG.error("Error executing SPARQL query with inference", exception);
      throw new IllegalStateException("Failed to execute query with inference", exception);
    }
    return new InferenceQueryResult(results, null);
  }

  private void requireAvailableInference(final String inferenceLevel) {
    final String level =
        inferenceLevel == null ? NO_INFERENCE_LEVEL : inferenceLevel.toLowerCase(Locale.ROOT);
    if (!isAvailableInferenceLevel(level)) {
      throw new ServiceUnavailableException(
          ("SPARQL inference level '%s' is not available. OpenMetadata does not run reasoners in "
                  + "its own process; use '%s', or '%s' with materialized inference enabled.")
              .formatted(level, NO_INFERENCE_LEVEL, CUSTOM_INFERENCE_LEVEL));
    }
  }

  private boolean isAvailableInferenceLevel(final String level) {
    return NO_INFERENCE_LEVEL.equals(level)
        || (CUSTOM_INFERENCE_LEVEL.equals(level) && supportsMaterializedInference(config));
  }

  public record InferenceQueryResult(String results, String warning) {}

  public String getEntityGraph(
      UUID entityId,
      String entityType,
      int depth,
      Set<String> entityTypes,
      Set<String> relationshipTypes)
      throws IOException {
    if (!isEnabled()) {
      throw new IllegalStateException("RDF Repository is not enabled");
    }

    String validatedEntityType = requireKnownEntityType(entityType);
    String entityUri =
        config.getBaseUri().toString() + "entity/" + validatedEntityType + "/" + entityId;

    String cacheKey = buildGraphCacheKey(entityUri, depth, entityTypes, relationshipTypes);
    String cached = getCachedGraph(cacheKey);
    String result;
    if (cached != null) {
      result = cached;
    } else {
      result = computeEntityGraph(entityUri, depth, entityTypes, relationshipTypes);
      cacheGraphResult(cacheKey, result);
    }
    return result;
  }

  private String getCachedGraph(String cacheKey) {
    String cached = entityGraphCache.getIfPresent(cacheKey);
    if (cached == null) {
      cached = truncatedGraphCache.getIfPresent(cacheKey);
    }
    return cached;
  }

  // Complete graphs get the full TTL. Partial graphs (row-cap or time-budget
  // truncation, usually transient store pressure) go to a short-TTL cache: long
  // enough to absorb a burst of repeat interactions (pan/zoom, depth toggling)
  // against a stressed store, short enough to recover to a complete graph well
  // before the full TTL.
  private void cacheGraphResult(String cacheKey, String result) {
    if (isTruncatedResult(result)) {
      truncatedGraphCache.put(cacheKey, result);
    } else {
      entityGraphCache.put(cacheKey, result);
    }
  }

  private boolean isTruncatedResult(String graphJson) {
    boolean truncated = false;
    try {
      truncated = JsonUtils.readTree(graphJson).path("truncated").asBoolean(false);
    } catch (JsonParsingException e) {
      LOG.debug("Could not read truncated flag from graph result: {}", e.getMessage());
    }
    return truncated;
  }

  private String computeEntityGraph(
      String entityUri, int depth, Set<String> entityTypes, Set<String> relationshipTypes)
      throws IOException {
    String graphData;
    try {
      EntityGraphTraversalResult traversalResult = traverseEntityGraph(entityUri, depth);
      FilteredEntityGraph filteredGraph =
          applyGraphFilters(
              entityUri,
              traversalResult.nodeUris(),
              traversalResult.edges(),
              entityTypes,
              relationshipTypes);
      graphData =
          JsonUtils.pojoToJson(
              buildEntityGraph(
                  entityUri,
                  filteredGraph,
                  new GraphFilterOptions()
                      .withEntityTypes(buildEntityTypeFilterOptions(traversalResult.nodeUris()))
                      .withRelationshipTypes(
                          buildRelationshipFilterOptions(traversalResult.edges())),
                  traversalResult.truncated()));
    } catch (Exception e) {
      LOG.error("Error getting entity graph for {}", entityUri, e);
      throw new IOException("Failed to get entity graph", e);
    }
    return graphData;
  }

  private String buildGraphCacheKey(
      String entityUri, int depth, Set<String> entityTypes, Set<String> relationshipTypes) {
    return entityUri
        + "|"
        + depth
        + "|"
        + sortedCsv(entityTypes)
        + "|"
        + sortedCsv(relationshipTypes);
  }

  private String sortedCsv(Set<String> values) {
    String result = "";
    if (!nullOrEmpty(values)) {
      result = values.stream().sorted().collect(java.util.stream.Collectors.joining(","));
    }
    return result;
  }

  public String exportEntityGraph(
      UUID entityId,
      String entityType,
      int depth,
      Set<String> entityTypes,
      Set<String> relationshipTypes,
      String format)
      throws IOException {
    if (!isEnabled()) {
      throw new IllegalStateException("RDF Repository is not enabled");
    }

    String validatedEntityType = requireKnownEntityType(entityType);
    String normalizedFormat = normalizeEntityGraphExportFormat(format);
    String entityUri =
        config.getBaseUri().toString() + "entity/" + validatedEntityType + "/" + entityId;

    try {
      EntityGraphTraversalResult traversalResult = traverseEntityGraph(entityUri, depth);
      FilteredEntityGraph filteredGraph =
          applyGraphFilters(
              entityUri,
              traversalResult.nodeUris(),
              traversalResult.edges(),
              entityTypes,
              relationshipTypes);

      Model model = buildEntityGraphExportModel(filteredGraph.nodeUris(), filteredGraph.edges());

      java.io.StringWriter writer = new java.io.StringWriter();
      model.write(writer, normalizedFormat);

      return writer.toString();
    } catch (Exception e) {
      LOG.error("Error exporting entity graph for {}", entityUri, e);
      throw new IOException("Failed to export entity graph", e);
    }
  }

  private String requireKnownEntityType(String entityType) {
    return RdfEntityTypeValidator.requireKnown(entityType);
  }

  /**
   * Get glossary term relationship graph with pagination support.
   * This method queries the RDF store for glossary terms and their relationships,
   * supporting filtering by glossary and relation types.
   *
   * @param glossaryId Optional glossary ID to filter terms
   * @param glossaryTermId Optional glossary term ID to filter the graph to a term and its direct
   *     neighbors
   * @param relationTypes Comma-separated list of relation types to include (e.g., "relatedTo,synonym")
   * @param limit Maximum number of terms to return
   * @param offset Pagination offset
   * @param includeIsolated Whether to include terms without relationships
   * @return JSON string with nodes and edges
   */
  public String getGlossaryTermGraph(
      UUID glossaryId,
      UUID glossaryTermId,
      String relationTypes,
      int limit,
      int offset,
      boolean includeIsolated)
      throws IOException {
    if (!isEnabled()) {
      throw new IllegalStateException("RDF Repository is not enabled");
    }

    try {
      String sparqlQuery =
          buildGlossaryTermGraphQuery(
              glossaryId, glossaryTermId, relationTypes, limit, offset, includeIsolated);
      LOG.info("SPARQL Query for glossary term graph:\n{}", sparqlQuery);

      String results =
          storageService.executeSparqlQuery(sparqlQuery, "application/sparql-results+json");
      LOG.info(
          "SPARQL Results (first 2000 chars): {}",
          results.length() > 2000 ? results.substring(0, 2000) + "..." : results);

      return parseGlossaryTermGraphResults(
          results, includeIsolated, glossaryId, glossaryTermId, limit, offset);
    } catch (Exception e) {
      LOG.error("Error getting glossary term graph", e);
      throw new IOException("Failed to get glossary term graph", e);
    }
  }

  private String buildGlossaryTermGraphQuery(
      UUID glossaryId,
      UUID glossaryTermId,
      String relationTypes,
      int limit,
      int offset,
      boolean includeIsolated) {
    List<String> relationPredicates = buildGlossaryTermRelationPredicates(relationTypes);
    String relationPredicateFilter = String.join(", ", relationPredicates);
    StringBuilder queryBuilder = new StringBuilder();
    queryBuilder.append("PREFIX om: <https://open-metadata.org/ontology/> ");
    queryBuilder.append("PREFIX rdfs: <http://www.w3.org/2000/01/rdf-schema#> ");
    queryBuilder.append("PREFIX rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> ");
    queryBuilder.append("PREFIX skos: <http://www.w3.org/2004/02/skos/core#> ");
    queryBuilder.append("PREFIX prov: <http://www.w3.org/ns/prov#> ");
    queryBuilder.append(
        "SELECT DISTINCT ?term1 ?term2 ?relationType ?term1Name ?term2Name ?term1FQN ?term2FQN ?term1DisplayName ?term2DisplayName ?glossary ?glossaryName ");
    queryBuilder.append("WHERE { ");
    queryBuilder.append("  GRAPH ?g { ");
    if (glossaryTermId != null) {
      String glossaryTermUri =
          config.getBaseUri().toString() + "entity/glossaryTerm/" + glossaryTermId;
      queryBuilder.append("    VALUES ?selectedTerm { <").append(glossaryTermUri).append("> } ");
      queryBuilder.append("    { BIND(?selectedTerm AS ?term1) } UNION { ");
      queryBuilder.append("      ?selectedTerm ?candidateRelation ?term1 . ");
      queryBuilder.append("      FILTER(?candidateRelation IN (");
      queryBuilder.append(relationPredicateFilter);
      queryBuilder.append(")) ");
      queryBuilder.append("    } UNION { ");
      queryBuilder.append("      ?term1 ?candidateRelation ?selectedTerm . ");
      queryBuilder.append("      FILTER(?candidateRelation IN (");
      queryBuilder.append(relationPredicateFilter);
      queryBuilder.append(")) ");
      queryBuilder.append("    } ");
    }
    // Note: glossaryTerm entities are typed as skos:Concept (see RdfUtils.getRdfType)
    queryBuilder.append("    ?term1 a skos:Concept . ");
    // Filter to only include glossaryTerm URIs (not tags or other skos:Concept types)
    queryBuilder.append("    FILTER(CONTAINS(STR(?term1), '/glossaryTerm/')) ");
    // `name` is mapped to rdfs:label in base.jsonld; om:name is never written.
    // Read rdfs:label so terms without a displayName still surface a real label
    // instead of falling back to the entity UUID at render time.
    queryBuilder.append("    OPTIONAL { ?term1 rdfs:label ?term1Name } ");
    queryBuilder.append("    OPTIONAL { ?term1 skos:prefLabel ?term1DisplayName } ");
    queryBuilder.append("    OPTIONAL { ?term1 om:fullyQualifiedName ?term1FQN } ");
    // For glossary-wide queries, require the membership triple so rows outside
    // the requested glossary are dropped. For term-filtered queries, require
    // the selected term to be in the glossary while allowing direct neighbors
    // to come from another glossary.
    // GlossaryTerm.glossary is mapped to skos:inScheme in governance.jsonld.
    if (glossaryId != null && glossaryTermId == null) {
      String glossaryUri = config.getBaseUri().toString() + "entity/glossary/" + glossaryId;
      queryBuilder.append("    ?term1 skos:inScheme <").append(glossaryUri).append("> . ");
      queryBuilder.append("    BIND(<").append(glossaryUri).append("> AS ?glossary) ");
    } else {
      if (glossaryId != null) {
        String glossaryUri = config.getBaseUri().toString() + "entity/glossary/" + glossaryId;
        queryBuilder.append("    ?selectedTerm skos:inScheme <").append(glossaryUri).append("> . ");
      }
      queryBuilder.append("    OPTIONAL { ?term1 skos:inScheme ?glossary } ");
    }
    // Resolve the glossary's human label so the UI can render a group container
    // even when the parent Glossary entity is not in the caller's accessible
    // glossary list (otherwise it falls back to the raw UUID). The `name`
    // property is mapped to rdfs:label by base.jsonld; skos:prefLabel
    // (displayName) is also tried so a user-friendly label wins when present.
    queryBuilder.append("    OPTIONAL { ?glossary skos:prefLabel ?glossaryDisplayName } ");
    queryBuilder.append("    OPTIONAL { ?glossary rdfs:label ?glossaryRdfsLabel } ");
    queryBuilder.append(
        "    BIND(COALESCE(?glossaryDisplayName, ?glossaryRdfsLabel) AS ?glossaryName) ");

    queryBuilder.append("    OPTIONAL { ");
    queryBuilder.append("      ?term1 ?relationType ?term2 . ");
    // Note: glossaryTerm entities are typed as skos:Concept (see RdfUtils.getRdfType)
    queryBuilder.append("      ?term2 a skos:Concept . ");
    queryBuilder.append("      FILTER(CONTAINS(STR(?term2), '/glossaryTerm/')) ");
    queryBuilder.append("      OPTIONAL { ?term2 rdfs:label ?term2Name } ");
    queryBuilder.append("      OPTIONAL { ?term2 skos:prefLabel ?term2DisplayName } ");
    queryBuilder.append("      OPTIONAL { ?term2 om:fullyQualifiedName ?term2FQN } ");
    queryBuilder.append("      FILTER(?relationType IN (");
    queryBuilder.append(relationPredicateFilter);
    queryBuilder.append(")) ");
    if (glossaryTermId != null) {
      queryBuilder.append("      FILTER(?term1 = ?selectedTerm || ?term2 = ?selectedTerm) ");
    }
    queryBuilder.append("    } ");

    // Glossary scoping is handled above. Without a term filter the primary
    // term must be in the glossary; with a term filter the selected term must
    // be in the glossary while direct neighbors may come from other glossaries.

    queryBuilder.append("  } ");
    queryBuilder.append("} ");
    queryBuilder.append("ORDER BY ?term1Name ");
    queryBuilder.append("LIMIT ").append(limit * 10); // Get more to account for relations
    queryBuilder.append(" OFFSET ").append(offset);

    return queryBuilder.toString();
  }

  private List<String> buildGlossaryTermRelationPredicates(String relationTypes) {
    final List<String> relationPredicates =
        nullOrEmpty(relationTypes)
            ? allGlossaryTermRelationPredicates()
            : filteredGlossaryTermRelationPredicates(relationTypes);
    return relationPredicates;
  }

  private List<String> filteredGlossaryTermRelationPredicates(final String relationTypes) {
    final Set<String> predicates = new LinkedHashSet<>();
    for (final String relationType : relationTypes.split(",")) {
      predicates.addAll(getRelationPredicates(relationType.trim()));
    }
    return List.copyOf(predicates);
  }

  private List<String> allGlossaryTermRelationPredicates() {
    final Set<String> predicates = new LinkedHashSet<>(GLOSSARY_TERM_RELATION_QUERY_PREDICATES);
    DEFAULT_GLOSSARY_TERM_RELATION_PREDICATES.stream()
        .map(RdfRepository::asIri)
        .forEach(predicates::add);
    relationshipTypes().stream()
        .map(RelationshipType::getRdfPredicate)
        .map(Object::toString)
        .map(RdfRepository::asIri)
        .forEach(predicates::add);
    return List.copyOf(predicates);
  }

  private List<String> getRelationPredicates(final String relationType) {
    final GlossaryRelationPredicate predicate = resolveGlossaryRelationPredicate(relationType);
    return List.of(
        predicate.querySyntax(), asIri(predicate.configuredUri()), asIri(predicate.legacyUri()));
  }

  private GlossaryRelationPredicate resolveGlossaryRelationPredicate(final String relationType) {
    final RelationshipType configuredType =
        relationshipTypeResolver().requireIgnoreCase(relationType);
    final String normalizedName = configuredType.getName().toLowerCase(Locale.ROOT);
    return new GlossaryRelationPredicate(
        getRelationPredicate(normalizedName),
        configuredType.getRdfPredicate().toString(),
        OPEN_METADATA_ONTOLOGY_NAMESPACE + configuredType.getName());
  }

  private String getRelationPredicate(final String relationType) {
    return switch (relationType) {
      case "relatedto", "related" -> "om:relatedTo";
      case "synonym" -> "skos:exactMatch";
      case "typeof", "type" -> "om:typeOf";
      case "hastypes" -> "om:hasTypes";
      case "componentof" -> "om:componentOf";
      case "composedof" -> "om:composedOf";
      case "calculatedfrom" -> "om:calculatedFrom";
      case "usedtocalculate" -> "om:usedToCalculate";
      case "seealso" -> "rdfs:seeAlso";
      case "broader" -> "skos:broader";
      case "narrower" -> "skos:narrower";
      case "skosrelated" -> "skos:related";
      case "partof" -> "om:partOf";
      case "haspart" -> "om:hasPart";
      case "antonym" -> "om:antonym";
      default -> {
        if (!RELATION_TYPE_NAME_PATTERN.matcher(relationType).matches()) {
          LOG.warn("Invalid relation type rejected: {}", relationType);
          yield "om:relatedTo";
        }
        yield "om:" + relationType;
      }
    };
  }

  private String parseGlossaryTermGraphResults(
      String sparqlResults,
      boolean includeIsolated,
      UUID glossaryId,
      UUID glossaryTermId,
      int limit,
      int offset) {
    com.fasterxml.jackson.databind.node.ObjectNode graphData =
        JsonUtils.getObjectMapper().createObjectNode();
    com.fasterxml.jackson.databind.node.ArrayNode nodes =
        JsonUtils.getObjectMapper().createArrayNode();
    com.fasterxml.jackson.databind.node.ArrayNode edges =
        JsonUtils.getObjectMapper().createArrayNode();

    // Build the IRI → typeName lookup ONCE per request and stash on the
    // current thread so extractPredicateName's per-edge call does an O(1)
    // map.get instead of an O(relationTypes) scan with regex+concat per
    // iteration. ThreadLocal scope is fine because this method is invoked
    // synchronously from the SPARQL-results processing path; we always
    // clear it on the way out.
    predicateNameCache.set(buildPredicateUriToNameMap());
    try {

      Set<String> addedNodes = new HashSet<>();
      Map<String, com.fasterxml.jackson.databind.node.ObjectNode> nodeMap = new HashMap<>();
      Set<String> edgeKeys = new HashSet<>();
      Set<String> termsWithRelations = new HashSet<>();

      // When scoped to a specific glossary, resolve its display label from the
      // DB once and use it as a fallback for `?glossaryName`. The SPARQL
      // OPTIONAL binds nothing if the parent Glossary entity hasn't been (or
      // has only partially been) projected to RDF — without this fallback the
      // response would omit the `group` field and the UI hierarchy view would
      // render the glossary UUID instead of its name.
      String scopedGlossaryName = lookupGlossaryDisplayName(glossaryId);

      com.fasterxml.jackson.databind.JsonNode resultsJson = JsonUtils.readTree(sparqlResults);

      if (resultsJson.has("results") && resultsJson.get("results").has("bindings")) {
        for (com.fasterxml.jackson.databind.JsonNode binding :
            resultsJson.get("results").get("bindings")) {

          String term1Uri =
              binding.has("term1") ? binding.get("term1").get("value").asText() : null;
          String term2Uri =
              binding.has("term2") && !binding.get("term2").isNull()
                  ? binding.get("term2").get("value").asText()
                  : null;
          String relationTypeUri =
              binding.has("relationType") && !binding.get("relationType").isNull()
                  ? binding.get("relationType").get("value").asText()
                  : null;
          String term1Name =
              binding.has("term1Name") && !binding.get("term1Name").isNull()
                  ? binding.get("term1Name").get("value").asText()
                  : null;
          String term2Name =
              binding.has("term2Name") && !binding.get("term2Name").isNull()
                  ? binding.get("term2Name").get("value").asText()
                  : null;
          String term1DisplayName =
              binding.has("term1DisplayName") && !binding.get("term1DisplayName").isNull()
                  ? binding.get("term1DisplayName").get("value").asText()
                  : null;
          String term2DisplayName =
              binding.has("term2DisplayName") && !binding.get("term2DisplayName").isNull()
                  ? binding.get("term2DisplayName").get("value").asText()
                  : null;
          String term1FQN =
              binding.has("term1FQN") && !binding.get("term1FQN").isNull()
                  ? binding.get("term1FQN").get("value").asText()
                  : null;
          String term2FQN =
              binding.has("term2FQN") && !binding.get("term2FQN").isNull()
                  ? binding.get("term2FQN").get("value").asText()
                  : null;
          String glossaryUri =
              binding.has("glossary") && !binding.get("glossary").isNull()
                  ? binding.get("glossary").get("value").asText()
                  : null;
          String glossaryName =
              binding.has("glossaryName") && !binding.get("glossaryName").isNull()
                  ? binding.get("glossaryName").get("value").asText()
                  : null;

          // Treat blank as missing: skos:prefLabel is materialized as an empty
          // literal when the term has no displayName, and an empty string here
          // would otherwise win over the real rdfs:label name and render as a
          // blank node label in the UI.
          String term1Label = firstNonBlank(term1DisplayName, term1Name);
          String term2Label = firstNonBlank(term2DisplayName, term2Name);
          glossaryName = firstNonBlank(glossaryName, scopedGlossaryName);

          if (term1Uri == null) continue;
          if (!matchesGlossaryTermFilter(term1Uri, term2Uri, glossaryTermId)) {
            continue;
          }

          // Add term1 node
          if (!addedNodes.contains(term1Uri) && addedNodes.size() < limit) {
            com.fasterxml.jackson.databind.node.ObjectNode node =
                createGlossaryTermNode(
                    term1Uri, term1Label, term1FQN, glossaryUri, glossaryName, term2Uri != null);
            nodes.add(node);
            nodeMap.put(term1Uri, node);
            addedNodes.add(term1Uri);
          } else if (addedNodes.contains(term1Uri)) {
            // The term may have been added earlier as a `term2` (edge target)
            // by a row whose `term1` was a different term; that path doesn't
            // populate glossaryId / group. Now that we have a row where this
            // term is the primary, backfill the membership fields so the
            // hierarchy view in the UI can resolve the group container label.
            com.fasterxml.jackson.databind.node.ObjectNode existing = nodeMap.get(term1Uri);
            if (existing != null) {
              if (!existing.has("glossaryId") && glossaryUri != null) {
                existing.put("glossaryId", extractEntityIdFromUri(glossaryUri));
              }
              if (!existing.has("group") && !isBlank(glossaryName)) {
                existing.put("group", glossaryName);
              }
              // Also upgrade the label if we now have a real one (the term2
              // path falls through to UUID when neither name nor displayName
              // is present in that row).
              String currentLabel = existing.path("label").asText(null);
              String entityId = extractEntityIdFromUri(term1Uri);
              if ((currentLabel == null || currentLabel.equals(entityId)) && !isBlank(term1Label)) {
                existing.put("label", term1Label);
              }
            }
          }

          // If there's a relation, add term2 and the edge
          if (term2Uri != null && relationTypeUri != null) {
            termsWithRelations.add(term1Uri);
            termsWithRelations.add(term2Uri);

            if (!addedNodes.contains(term2Uri) && addedNodes.size() < limit) {
              // term2 may live in a different glossary; the SPARQL row only
              // surfaces term1's glossary, so leave the membership fields empty
              // for term2 rather than mis-attributing it.
              com.fasterxml.jackson.databind.node.ObjectNode node =
                  createGlossaryTermNode(term2Uri, term2Label, term2FQN, null, null, true);
              nodes.add(node);
              nodeMap.put(term2Uri, node);
              addedNodes.add(term2Uri);
            }

            // Add edge (avoid duplicates)
            String edgeKey = term1Uri + "-" + relationTypeUri + "-" + term2Uri;
            String reverseKey = term2Uri + "-" + relationTypeUri + "-" + term1Uri;
            if (!edgeKeys.contains(edgeKey) && !edgeKeys.contains(reverseKey)) {
              edgeKeys.add(edgeKey);

              String extractedRelationType = extractPredicateName(relationTypeUri);
              String formattedLabel = formatGlossaryRelationType(relationTypeUri);
              // DEBUG, not INFO: this fires once per edge in the parsed
              // SPARQL result set. A typical graph response with hundreds
              // of edges would emit hundreds of INFO log lines per request
              // and dominate log-aggregation cost. The "RDF query returned
              // {} nodes and {} edges" summary log further down covers the
              // per-request signal at INFO level.
              LOG.debug(
                  "RDF Edge: {} -> {}, predicateUri={}, extractedType={}, label={}",
                  extractEntityIdFromUri(term1Uri),
                  extractEntityIdFromUri(term2Uri),
                  relationTypeUri,
                  extractedRelationType,
                  formattedLabel);

              com.fasterxml.jackson.databind.node.ObjectNode edge =
                  JsonUtils.getObjectMapper().createObjectNode();
              edge.put("from", extractEntityIdFromUri(term1Uri));
              edge.put("to", extractEntityIdFromUri(term2Uri));
              edge.put("label", formattedLabel);
              edge.put("relationType", extractedRelationType);
              edges.add(edge);
            }
          }
        }
      }

      // Mark isolated nodes
      for (com.fasterxml.jackson.databind.node.ObjectNode node : nodeMap.values()) {
        String nodeId = node.get("id").asText();
        String nodeUri = config.getBaseUri().toString() + "entity/glossaryTerm/" + nodeId;
        if (!termsWithRelations.contains(nodeUri)) {
          node.put("type", "glossaryTermIsolated");
          node.put("isolated", true);
        }
      }

      boolean rdfReturnedNodes = !nodes.isEmpty();
      if (!includeIsolated) {
        Set<String> includedNodeIds = new HashSet<>();
        com.fasterxml.jackson.databind.node.ArrayNode relatedNodes =
            JsonUtils.getObjectMapper().createArrayNode();
        for (com.fasterxml.jackson.databind.JsonNode node : nodes) {
          String nodeId = node.path("id").asText();
          String nodeUri = config.getBaseUri().toString() + "entity/glossaryTerm/" + nodeId;
          if (termsWithRelations.contains(nodeUri)) {
            relatedNodes.add(node);
            includedNodeIds.add(nodeId);
          }
        }

        com.fasterxml.jackson.databind.node.ArrayNode relatedEdges =
            JsonUtils.getObjectMapper().createArrayNode();
        for (com.fasterxml.jackson.databind.JsonNode edge : edges) {
          if (includedNodeIds.contains(edge.path("from").asText())
              && includedNodeIds.contains(edge.path("to").asText())) {
            relatedEdges.add(edge);
          }
        }
        nodes = relatedNodes;
        edges = relatedEdges;
      }

      // If RDF didn't return enough results, fall back to database query
      if (!rdfReturnedNodes) {
        LOG.info("RDF query returned no nodes, falling back to database");
        return getGlossaryTermGraphFromDatabase(
            glossaryId, glossaryTermId, limit, offset, includeIsolated);
      }
      LOG.info("RDF query returned {} nodes and {} edges", nodes.size(), edges.size());

      graphData.set("nodes", nodes);
      graphData.set("edges", edges);
      graphData.put("totalNodes", nodes.size());
      graphData.put("totalEdges", edges.size());

      return JsonUtils.pojoToJson(graphData);
    } finally {
      predicateNameCache.remove();
    }
  }

  private boolean matchesGlossaryTermFilter(String term1Uri, String term2Uri, UUID glossaryTermId) {
    if (glossaryTermId == null) {
      return true;
    }
    String selectedTermId = glossaryTermId.toString();
    return (term1Uri != null && selectedTermId.equals(extractEntityIdFromUri(term1Uri)))
        || (term2Uri != null && selectedTermId.equals(extractEntityIdFromUri(term2Uri)));
  }

  /**
   * Builds a single (configured rdfPredicate IRI → relation type name) map
   * from GlossaryTermRelationSettings, mirroring the resolution that
   * extractPredicateName needs per edge. Returns an empty map (NOT null) on
   * cache miss so extractPredicateName's contract is simple: {@code map.get}
   * either hits or falls through to the URI-local-name path.
   */
  private Map<String, String> buildPredicateUriToNameMap() {
    Map<String, String> map = new HashMap<>();
    for (RelationshipType relationshipType : relationshipTypes()) {
      map.putIfAbsent(relationshipType.getRdfPredicate().toString(), relationshipType.getName());
    }
    return map;
  }

  private List<RelationshipType> relationshipTypes() {
    return relationshipTypeResolver().list();
  }

  private RelationshipTypeResolver relationshipTypeResolver() {
    return relationshipTypeResolverSupplier.get();
  }

  private static RelationshipTypeResolver configuredRelationshipTypeResolver() {
    return new RelationshipTypeResolver(Entity.getCollectionDAO().relationshipTypeDAO());
  }

  private com.fasterxml.jackson.databind.node.ObjectNode createGlossaryTermNode(
      String termUri,
      String name,
      String fqn,
      String glossaryUri,
      String glossaryName,
      boolean hasRelations) {
    com.fasterxml.jackson.databind.node.ObjectNode node =
        JsonUtils.getObjectMapper().createObjectNode();

    String entityId = extractEntityIdFromUri(termUri);
    node.put("id", entityId);
    node.put("label", name != null ? name : entityId);
    node.put("type", hasRelations ? "glossaryTerm" : "glossaryTermIsolated");
    if (fqn != null) {
      node.put("fullyQualifiedName", fqn);
    }
    if (glossaryUri != null) {
      node.put("glossaryId", extractEntityIdFromUri(glossaryUri));
    }
    if (glossaryName != null) {
      // Used by the UI as the hierarchy combo (group container) label so a
      // glossary name is shown even when the caller cannot see the parent
      // Glossary in the glossaries listing.
      node.put("group", glossaryName);
    }
    node.put("isolated", !hasRelations);

    return node;
  }

  private static boolean isBlank(String s) {
    return s == null || s.isBlank();
  }

  private static String firstNonBlank(String a, String b) {
    if (!isBlank(a)) return a;
    if (!isBlank(b)) return b;
    return null;
  }

  /**
   * Resolve a glossary's user-facing label from the entity repository.
   * Returns null if {@code glossaryId} is null, the entity is gone, or the
   * lookup fails — callers should treat this as a best-effort fallback.
   */
  private String lookupGlossaryDisplayName(UUID glossaryId) {
    if (glossaryId == null) {
      return null;
    }
    try {
      var glossaryRepo = Entity.getEntityRepository(Entity.GLOSSARY);
      var glossary =
          (Glossary)
              glossaryRepo.get(
                  null, glossaryId, glossaryRepo.getFields(""), Include.NON_DELETED, false);
      return firstNonBlank(glossary.getDisplayName(), glossary.getName());
    } catch (Exception e) {
      LOG.debug("Could not resolve display name for glossary {}: {}", glossaryId, e.getMessage());
      return null;
    }
  }

  private String formatGlossaryRelationType(String relationUri) {
    String relation = extractPredicateName(relationUri);
    return formatRelationTypeName(relation);
  }

  private String formatRelationTypeName(String relationType) {
    if (relationType == null) {
      return "Related To";
    }

    String displayName = null;
    for (RelationshipType relationshipType : relationshipTypes()) {
      String predicateName = extractLocalName(relationshipType.getRdfPredicate().toString());
      if (relationshipType.getName().equalsIgnoreCase(relationType)
          || predicateName.equalsIgnoreCase(relationType)) {
        displayName = relationshipType.getDisplayName();
      }
    }
    return displayName == null ? formatRelationshipLabel(relationType) : displayName;
  }

  private String extractLocalName(String uri) {
    if (uri == null) return null;
    if (uri.contains("#")) {
      return uri.substring(uri.lastIndexOf('#') + 1);
    } else if (uri.contains("/")) {
      return uri.substring(uri.lastIndexOf('/') + 1);
    }
    return uri;
  }

  static List<GlossaryTerm> filterTermsByGlossaryTermId(
      List<GlossaryTerm> terms, UUID glossaryTermId, UUID glossaryId) {
    if (glossaryTermId == null) {
      return terms;
    }

    GlossaryTerm selectedTerm =
        terms.stream().filter(term -> glossaryTermId.equals(term.getId())).findFirst().orElse(null);
    if (selectedTerm == null || !isGlossaryTermInGlossary(selectedTerm, glossaryId)) {
      return List.of();
    }

    Set<UUID> visibleTermIds = new LinkedHashSet<>();
    visibleTermIds.add(glossaryTermId);

    for (GlossaryTerm term : terms) {
      UUID termId = term.getId();
      if (termId == null) {
        continue;
      }

      if (glossaryTermId.equals(termId)) {
        addDirectGlossaryTermIds(term, visibleTermIds);
      } else if (hasDirectRelationToGlossaryTerm(term, glossaryTermId)) {
        visibleTermIds.add(termId);
      }
    }

    return terms.stream().filter(term -> visibleTermIds.contains(term.getId())).toList();
  }

  private static boolean isGlossaryTermInGlossary(GlossaryTerm term, UUID glossaryId) {
    if (glossaryId == null) {
      return true;
    }
    return term.getGlossary() != null && glossaryId.equals(term.getGlossary().getId());
  }

  private static void addDirectGlossaryTermIds(GlossaryTerm term, Set<UUID> visibleTermIds) {
    if (term.getRelatedTerms() != null) {
      for (var relatedTerm : term.getRelatedTerms()) {
        if (relatedTerm.getTerm() != null && relatedTerm.getTerm().getId() != null) {
          visibleTermIds.add(relatedTerm.getTerm().getId());
        }
      }
    }
    if (term.getParent() != null && term.getParent().getId() != null) {
      visibleTermIds.add(term.getParent().getId());
    }
    if (term.getChildren() != null) {
      for (EntityReference child : term.getChildren()) {
        if (child.getId() != null) {
          visibleTermIds.add(child.getId());
        }
      }
    }
  }

  private static boolean hasDirectRelationToGlossaryTerm(GlossaryTerm term, UUID glossaryTermId) {
    if (term.getRelatedTerms() != null) {
      for (var relatedTerm : term.getRelatedTerms()) {
        if (relatedTerm.getTerm() != null && glossaryTermId.equals(relatedTerm.getTerm().getId())) {
          return true;
        }
      }
    }
    if (term.getParent() != null && glossaryTermId.equals(term.getParent().getId())) {
      return true;
    }
    if (term.getChildren() != null) {
      for (EntityReference child : term.getChildren()) {
        if (glossaryTermId.equals(child.getId())) {
          return true;
        }
      }
    }
    return false;
  }

  static boolean isIncidentToGlossaryTermId(
      UUID sourceTermId, UUID targetTermId, UUID glossaryTermId) {
    return glossaryTermId == null
        || glossaryTermId.equals(sourceTermId)
        || glossaryTermId.equals(targetTermId);
  }

  private List<GlossaryTerm> getGlossaryTermAndDirectNeighbors(
      GlossaryTermRepository glossaryTermRepository, UUID glossaryTermId, UUID glossaryId) {
    try {
      var fields = glossaryTermRepository.getFields("relatedTerms,parent,children,glossary");
      GlossaryTerm selectedTerm =
          (GlossaryTerm)
              glossaryTermRepository.get(null, glossaryTermId, fields, Include.NON_DELETED, false);
      if (!isGlossaryTermInGlossary(selectedTerm, glossaryId)) {
        return List.of();
      }

      Set<UUID> visibleTermIds = new LinkedHashSet<>();
      visibleTermIds.add(glossaryTermId);
      addDirectGlossaryTermIds(selectedTerm, visibleTermIds);

      List<GlossaryTerm> terms = new ArrayList<>();
      terms.add(selectedTerm);
      for (UUID termId : visibleTermIds) {
        if (glossaryTermId.equals(termId)) {
          continue;
        }
        try {
          terms.add(
              (GlossaryTerm)
                  glossaryTermRepository.get(null, termId, fields, Include.NON_DELETED, false));
        } catch (EntityNotFoundException e) {
          LOG.debug("Skipping missing glossary term neighbor {} in DB graph fallback", termId);
        }
      }
      return filterTermsByGlossaryTermId(terms, glossaryTermId, glossaryId);
    } catch (EntityNotFoundException e) {
      return List.of();
    }
  }

  /**
   * Fallback method to get glossary terms from database when RDF store is empty or returns no results.
   */
  private String getGlossaryTermGraphFromDatabase(
      UUID glossaryId, UUID glossaryTermId, int limit, int offset, boolean includeIsolated) {
    com.fasterxml.jackson.databind.node.ObjectNode graphData =
        JsonUtils.getObjectMapper().createObjectNode();
    com.fasterxml.jackson.databind.node.ArrayNode nodes =
        JsonUtils.getObjectMapper().createArrayNode();
    com.fasterxml.jackson.databind.node.ArrayNode edges =
        JsonUtils.getObjectMapper().createArrayNode();

    try {
      var glossaryTermRepository =
          (GlossaryTermRepository) Entity.getEntityRepository(Entity.GLOSSARY_TERM);
      List<GlossaryTerm> terms = new ArrayList<>();
      if (glossaryTermId != null) {
        terms =
            getGlossaryTermAndDirectNeighbors(glossaryTermRepository, glossaryTermId, glossaryId);
      } else {
        // Reuse the exact code path the /v1/glossaryTerms?glossary=<id> listing
        // takes: resolve the glossary's FQN, then drive listAfter with the
        // `parent` filter. ListFilter.getParentCondition translates that into a
        // fqnHash LIKE '<glossaryFqnHash>.%' predicate (see
        // ListFilter.getFqnPrefixCondition) which is an indexed prefix scan
        // scoped to that glossary — never the full table. The previous
        // implementation called listAll() and filtered by glossary.id in a Java
        // loop, which loaded every term in the deployment into memory.
        var listFilter = new ListFilter(null);
        if (glossaryId != null) {
          var glossaryRepo = Entity.getEntityRepository(Entity.GLOSSARY);
          var glossary =
              (Glossary)
                  glossaryRepo.get(
                      null, glossaryId, glossaryRepo.getFields(""), Include.NON_DELETED, false);
          listFilter.addQueryParam("parent", glossary.getFullyQualifiedName());
        }
        var fetched =
            glossaryTermRepository.listAll(
                glossaryTermRepository.getFields("relatedTerms,parent,children,glossary"),
                listFilter);
        for (var entity : fetched) {
          terms.add((GlossaryTerm) entity);
        }
      }

      Set<String> addedNodes = new HashSet<>();
      Set<String> termsWithRelations = new HashSet<>();
      Set<String> edgeKeys = new HashSet<>();
      int count = 0;

      for (var term : terms) {
        if (count >= limit) break;

        String termId = term.getId().toString();

        boolean hasRelations =
            (term.getRelatedTerms() != null && !term.getRelatedTerms().isEmpty())
                || (term.getChildren() != null && !term.getChildren().isEmpty())
                || term.getParent() != null;

        if (!includeIsolated && !hasRelations) {
          continue;
        }

        if (!addedNodes.contains(termId)) {
          com.fasterxml.jackson.databind.node.ObjectNode node =
              JsonUtils.getObjectMapper().createObjectNode();
          node.put("id", termId);
          node.put("label", firstNonBlank(term.getDisplayName(), term.getName()));
          node.put("type", hasRelations ? "glossaryTerm" : "glossaryTermIsolated");
          node.put("fullyQualifiedName", term.getFullyQualifiedName());
          node.put("isolated", !hasRelations);
          if (term.getDescription() != null) {
            node.put("description", term.getDescription());
          }
          if (term.getGlossary() != null) {
            node.put(
                "group",
                firstNonBlank(term.getGlossary().getDisplayName(), term.getGlossary().getName()));
            node.put("glossaryId", term.getGlossary().getId().toString());
          }
          nodes.add(node);
          addedNodes.add(termId);
          count++;
        }

        if (hasRelations) {
          termsWithRelations.add(termId);

          // Add related term edges
          if (term.getRelatedTerms() != null) {
            for (var relatedTerm : term.getRelatedTerms()) {
              var relatedTermRef = relatedTerm.getTerm();
              if (relatedTermRef == null || relatedTermRef.getId() == null) continue;

              if (!isIncidentToGlossaryTermId(
                  term.getId(), relatedTermRef.getId(), glossaryTermId)) {
                continue;
              }

              String relatedId = relatedTermRef.getId().toString();
              String relationType =
                  relatedTerm.getRelationType() != null
                      ? relatedTerm.getRelationType()
                      : "relatedTo";
              termsWithRelations.add(relatedId);

              String edgeKey =
                  termId.compareTo(relatedId) < 0
                      ? termId + "-" + relationType + "-" + relatedId
                      : relatedId + "-" + relationType + "-" + termId;

              if (!edgeKeys.contains(edgeKey)) {
                edgeKeys.add(edgeKey);
                String formattedLabel = formatRelationTypeName(relationType);
                LOG.info(
                    "DB Edge: {} -> {}, rawType={}, formattedLabel={}",
                    termId,
                    relatedId,
                    relationType,
                    formattedLabel);
                com.fasterxml.jackson.databind.node.ObjectNode edge =
                    JsonUtils.getObjectMapper().createObjectNode();
                edge.put("from", termId);
                edge.put("to", relatedId);
                edge.put("label", formattedLabel);
                edge.put("relationType", relationType);
                edges.add(edge);

                // Add related term node if not already added
                if (!addedNodes.contains(relatedId) && count < limit) {
                  com.fasterxml.jackson.databind.node.ObjectNode relatedNode =
                      JsonUtils.getObjectMapper().createObjectNode();
                  relatedNode.put("id", relatedId);
                  String relatedLabel =
                      relatedTermRef.getDisplayName() != null
                          ? relatedTermRef.getDisplayName()
                          : (relatedTermRef.getName() != null
                              ? relatedTermRef.getName()
                              : relatedId);
                  relatedNode.put("label", relatedLabel);
                  relatedNode.put("type", "glossaryTerm");
                  if (relatedTermRef.getFullyQualifiedName() != null) {
                    relatedNode.put("fullyQualifiedName", relatedTermRef.getFullyQualifiedName());
                  }
                  relatedNode.put("isolated", false);
                  nodes.add(relatedNode);
                  addedNodes.add(relatedId);
                  count++;
                }
              }
            }
          }

          // Add parent edge
          if (term.getParent() != null && term.getParent().getId() != null) {
            UUID parentId = term.getParent().getId();
            if (isIncidentToGlossaryTermId(term.getId(), parentId, glossaryTermId)) {
              String parentIdValue = parentId.toString();
              String edgeKey = parentIdValue + "-parent-" + termId;
              if (!edgeKeys.contains(edgeKey)) {
                edgeKeys.add(edgeKey);
                com.fasterxml.jackson.databind.node.ObjectNode edge =
                    JsonUtils.getObjectMapper().createObjectNode();
                edge.put("from", parentIdValue);
                edge.put("to", termId);
                edge.put("label", "Parent Of");
                edge.put("relationType", "parentOf");
                edges.add(edge);
              }
            }
          }
        }
      }

      graphData.set("nodes", nodes);
      graphData.set("edges", edges);
      graphData.put("totalNodes", addedNodes.size());
      graphData.put("totalEdges", edges.size());
      graphData.put("source", "database");

      return JsonUtils.pojoToJson(graphData);

    } catch (Exception e) {
      LOG.error("Error getting glossary terms from database", e);
      // Return empty graph
      graphData.set("nodes", nodes);
      graphData.set("edges", edges);
      graphData.put("totalNodes", 0);
      graphData.put("totalEdges", 0);
      graphData.put("error", "An internal error occurred while building the graph");
      return JsonUtils.pojoToJson(graphData);
    }
  }

  private String extractPredicateName(String predicateUri) {
    // Map standard vocabulary predicates back to our relation type names
    if (predicateUri != null) {
      // SKOS predicates
      if (predicateUri.endsWith("#exactMatch") || predicateUri.endsWith("/exactMatch")) {
        return "synonym";
      }
      if (predicateUri.endsWith("#broader") || predicateUri.endsWith("/broader")) {
        return "broader";
      }
      if (predicateUri.endsWith("#narrower") || predicateUri.endsWith("/narrower")) {
        return "narrower";
      }
      if (predicateUri.endsWith("#related") || predicateUri.endsWith("/related")) {
        return "related";
      }
      // RDFS predicates
      if (predicateUri.endsWith("#seeAlso") || predicateUri.endsWith("/seeAlso")) {
        return "seeAlso";
      }
      if (predicateUri.endsWith("#subClassOf") || predicateUri.endsWith("/subClassOf")) {
        return "broader"; // treat rdfs:subClassOf as broader
      }
      // PROV-O predicates
      if (predicateUri.endsWith("#wasDerivedFrom") || predicateUri.endsWith("/wasDerivedFrom")) {
        return "calculatedFrom"; // map prov:wasDerivedFrom back to calculatedFrom
      }
      if (predicateUri.endsWith("#wasInfluencedBy") || predicateUri.endsWith("/wasInfluencedBy")) {
        return "usedToCalculate"; // map prov:wasInfluencedBy back to usedToCalculate
      }
    }

    // Look up the configured relation type whose rdfPredicate matches this
    // URI exactly. Customers can configure custom types with arbitrary
    // predicate IRIs where the local name does NOT match the type name —
    // e.g. operator-defined `enrolledIn` mapped to
    // `https://acme.com/ns#enrolls`. Without this lookup the graph endpoint
    // would surface `enrolls` as the relationType (the URI's local name)
    // instead of `enrolledIn` (the user's chosen type name), and round-trip
    // assertions like "the type I sent on POST /relations equals the type
    // the graph returns" would fail.
    //
    // Uses a per-thread cached IRI→typeName map so a single graph response
    // pays the settings-load + map-build cost ONCE, not once per edge.
    // parseGlossaryTermGraphResults can iterate hundreds-to-thousands of
    // edges; the previous implementation was O(edges × relationTypes) with
    // a string-concat + regex pass per iteration. The cache is cleared at
    // the top of parseGlossaryTermGraphResults so settings updates between
    // requests take effect.
    if (predicateUri != null) {
      java.util.Map<String, String> map = predicateNameCache.get();
      if (map != null) {
        String name = map.get(predicateUri);
        if (name != null) {
          return name;
        }
      }
    }

    // Extract local name from URI as a final fallback (built-in om:* predicates
    // that aren't in the hardcoded mapping above land here)
    if (predicateUri.contains("#")) {
      return predicateUri.substring(predicateUri.lastIndexOf('#') + 1);
    } else if (predicateUri.contains("/")) {
      return predicateUri.substring(predicateUri.lastIndexOf('/') + 1);
    }
    return predicateUri;
  }

  private String extractEntityTypeFromUri(String entityUri) {
    // Extract entity type from URI like https://open-metadata.org/entity/table/uuid
    if (entityUri.contains("/entity/")) {
      String[] parts = entityUri.split("/entity/")[1].split("/");
      if (parts.length >= 1) {
        return parts[0];
      }
    }
    return "entity";
  }

  private GraphNode createNodeFromUri(final String entityUri) {
    final String entityType = extractEntityTypeFromUri(entityUri);
    // Generated lists start empty, but explore omits tags for nodes without any.
    return new GraphNode()
        .withId(entityUri)
        .withEntityId(extractEntityIdFromUri(entityUri))
        .withType(entityType)
        .withGroup(entityType.toLowerCase(Locale.ROOT))
        .withTags(null);
  }

  private String extractEntityIdFromUri(String entityUri) {
    // Extract entity ID from URI like https://open-metadata.org/entity/table/uuid
    if (entityUri.contains("/entity/")) {
      String[] parts = entityUri.split("/entity/")[1].split("/");
      if (parts.length >= 2) {
        return parts[1];
      }
    }
    return entityUri.substring(entityUri.lastIndexOf('/') + 1);
  }

  /**
   * Hydrate graph node labels/names/FQNs/tags. Entities are fetched in one
   * batch per entity type ({@link Entity#getEntities}) rather than one
   * {@code getEntity} call per node: the former issues a single keyed lookup
   * plus a bulk field-set per type, where the latter fanned out into a
   * full-field relational round-trip for every node (hundreds at higher
   * depths). Missing/orphaned ids are simply absent from the batch result and
   * fall back to a {@code type: id} label, preserving the per-node tolerance
   * of the old loop.
   */
  private void enhanceNodesWithEntityDetails(final Collection<GraphNode> nodes) {
    final Map<String, EntityInterface<?>> entitiesById = fetchEntitiesForNodes(nodes);
    for (final GraphNode node : nodes) {
      final EntityInterface<?> entity = entitiesById.get(node.getEntityId());
      if (entity != null) {
        populateNodeFromEntity(node, entity);
      } else {
        node.setLabel(node.getType() + ": " + node.getEntityId());
      }
    }
  }

  private Map<String, EntityInterface<?>> fetchEntitiesForNodes(final Collection<GraphNode> nodes) {
    Map<String, List<EntityReference>> refsByType = new HashMap<>();
    for (final GraphNode node : nodes) {
      final String entityType = node.getType();
      final EntityReference ref = toEntityReference(entityType, node.getEntityId());
      if (ref != null) {
        refsByType.computeIfAbsent(entityType, key -> new ArrayList<>()).add(ref);
      }
    }

    Map<String, EntityInterface<?>> entitiesById = new HashMap<>();
    refsByType.forEach((entityType, refs) -> fetchEntityBatch(entityType, refs, entitiesById));
    return entitiesById;
  }

  private EntityReference toEntityReference(String entityType, String entityId) {
    EntityReference ref = null;
    try {
      ref = new EntityReference().withId(UUID.fromString(entityId)).withType(entityType);
    } catch (IllegalArgumentException e) {
      LOG.warn("Skipping graph node with invalid id '{}': {}", entityId, e.getMessage());
    }
    return ref;
  }

  private void fetchEntityBatch(
      String entityType, List<EntityReference> refs, Map<String, EntityInterface<?>> target) {
    String fields = "";
    try {
      fields = graphNodeFields(entityType);
      List<EntityInterface<?>> entities = Entity.getEntities(refs, fields, Include.ALL);
      for (EntityInterface<?> entity : entities) {
        target.put(entity.getId().toString(), entity);
      }
    } catch (RuntimeException e) {
      // Best-effort hydration: a single corrupt/inaccessible entity can fail
      // field-setting for the whole bulk query. Fall back to per-entity fetches
      // so only the offending node loses its label, not every node of this type.
      // getEntities declares no checked exceptions; everything it raises
      // (EntityNotFoundException, JDBI/field-setting errors) is a RuntimeException.
      LOG.warn(
          "Batch fetch of {} '{}' graph node(s) failed ({}); retrying per entity",
          refs.size(),
          entityType,
          e.getMessage());
      fetchEntitiesIndividually(entityType, refs, target, fields);
    }
  }

  private void fetchEntitiesIndividually(
      String entityType,
      List<EntityReference> refs,
      Map<String, EntityInterface<?>> target,
      String fields) {
    for (EntityReference ref : refs) {
      try {
        EntityInterface<?> entity = Entity.getEntity(entityType, ref.getId(), fields, Include.ALL);
        target.put(entity.getId().toString(), entity);
      } catch (RuntimeException e) {
        LOG.warn(
            "Failed to fetch graph node {} of type '{}': {}",
            ref.getId(),
            entityType,
            e.getMessage());
      }
    }
  }

  private String graphNodeFields(String entityType) {
    return Entity.entityHasField(entityType, GRAPH_NODE_TAG_FIELDS) ? GRAPH_NODE_TAG_FIELDS : "";
  }

  private void populateNodeFromEntity(final GraphNode node, final EntityInterface<?> entity) {
    final String displayLabel =
        entity.getDisplayName() != null ? entity.getDisplayName() : entity.getName();
    node.setLabel(displayLabel);
    node.setName(entity.getName());
    node.setFullyQualifiedName(entity.getFullyQualifiedName());
    if (!nullOrEmpty(entity.getDescription())) {
      node.setDescription(entity.getDescription());
    }
    if (!nullOrEmpty(entity.getTags())) {
      node.setTags(entity.getTags().stream().map(RdfRepository::buildGraphTag).toList());
    }
  }

  private static GraphTag buildGraphTag(final TagLabel tag) {
    return new GraphTag()
        .withTagFQN(tag.getTagFQN())
        .withName(tag.getLabelType() + "." + tag.getTagFQN());
  }

  /**
   * Re-orient lineage relation labels relative to the focal node. The raw stored
   * relation `(A, B, upstream)` means "A is upstream of B" — but in a graph view
   * centered on focal F, an edge {@code F → X} means X is *downstream* of F, not
   * upstream. Without this re-orientation, every outgoing lineage edge from the
   * focal would carry the misleading "Upstream" label even though it really
   * represents downstream flow.
   *
   * <p>Returns the input relation untouched for non-lineage relations and for
   * edges that don't touch the focal (e.g. multi-hop neighbours).
   */
  private String relativeRelationLabel(EdgeInfo edge, String focalUri) {
    if (focalUri == null || edge.relation == null) {
      return edge.relation;
    }
    String rel = edge.relation.toLowerCase(Locale.ROOT);
    boolean focalIsSource = focalUri.equals(edge.fromUri);
    boolean focalIsTarget = focalUri.equals(edge.toUri);
    if (!focalIsSource && !focalIsTarget) {
      return edge.relation;
    }
    return switch (rel) {
      case "upstream" -> focalIsSource ? "downstream" : "upstream";
      case "downstream" -> focalIsSource ? "upstream" : "downstream";
      default -> edge.relation;
    };
  }

  private String formatRelationshipLabel(String relationship) {
    return switch (relationship.toLowerCase(Locale.ROOT)) {
      case "contains" -> "Contains";
      case "uses" -> "Uses";
      case "relatedto" -> "Related To";
      case "ownedby" -> "Owned By";
      case "belongsto" -> "Belongs To";
      case "derivedfrom" -> "Derived From";
      case "upstream" -> "Upstream";
      case "downstream" -> "Downstream";
      case "taggedwith" -> "Tagged With";
      case "classifiedas" -> "Classified As";
      case "indomain" -> "In Domain";
      case "hascolumn" -> "Has Column";
      case "hastable" -> "Has Table";
      case "hasglossaryterm" -> "Has Glossary Term";
      case "termreference" -> "Term Reference";
      case "synonymof" -> "Synonym Of";
      case "antonymof" -> "Antonym Of";
      case "ispartof" -> "Is Part Of";
      case "hasdataproduct" -> "Has Data Product";
      case "producedby" -> "Produced By";
      case "consumedby" -> "Consumed By";
      case "processedby" -> "Processed By";
      case "hasdatabase" -> "Has Database";
      case "hasschema" -> "Has Schema";
      case "hastopic" -> "Has Topic";
      case "hascontainer" -> "Has Container";
      case "hasmodel" -> "Has Model";
      case "hasstoredprocedure" -> "Has Stored Procedure";
      case "hasindex" -> "Has Index";
      default -> titleCaseRelationship(relationship);
    };
  }

  // Pre-compiled so the camelCase->spaced rewrite isn't recompiled per edge.
  private static final Pattern CAMEL_CASE_BOUNDARY = Pattern.compile("([a-z])([A-Z])");

  private String titleCaseRelationship(String relationship) {
    String spaced = CAMEL_CASE_BOUNDARY.matcher(relationship).replaceAll("$1 $2");
    String result = spaced;
    if (!spaced.isEmpty()) {
      result = Character.toUpperCase(spaced.charAt(0)) + spaced.substring(1);
    }
    return result;
  }

  private EntityGraphTraversalResult traverseEntityGraph(String rootUri, int depth) {
    Set<String> visitedNodes = new HashSet<>();
    Set<String> currentLevelNodes = new HashSet<>();
    Set<String> discoveredNodes = new HashSet<>();
    Set<String> edgeKeys = new HashSet<>();
    List<EdgeInfo> allEdges = new ArrayList<>();
    boolean truncated = false;

    currentLevelNodes.add(rootUri);
    visitedNodes.add(rootUri);
    discoveredNodes.add(rootUri);

    long deadlineMs = System.currentTimeMillis() + MAX_GRAPH_TRAVERSAL_MS;
    for (int currentDepth = 0;
        currentDepth < depth && !currentLevelNodes.isEmpty();
        currentDepth++) {
      if (System.currentTimeMillis() >= deadlineMs) {
        LOG.warn(
            "Graph traversal for {} exceeded {}ms budget at depth {}; returning partial graph",
            rootUri,
            MAX_GRAPH_TRAVERSAL_MS,
            currentDepth);
        truncated = true;
        break;
      }

      String sparql = buildEntityGraphBatchQuery(currentLevelNodes);
      String results = storageService.executeSparqlQuery(sparql, "application/sparql-results+json");

      Set<String> nextLevelNodes = new HashSet<>();
      if (results != null && !results.trim().isEmpty()) {
        EdgeBatch batch =
            parseEntityGraphEdgesFromResults(
                results, visitedNodes, nextLevelNodes, discoveredNodes, edgeKeys);
        allEdges.addAll(batch.edges());
        if (batch.reachedLimit()) {
          LOG.warn(
              "Graph traversal for {} hit the {}-row query limit at depth {}; "
                  + "returning a partial, deterministic subset",
              rootUri,
              GRAPH_QUERY_ROW_LIMIT,
              currentDepth);
          truncated = true;
        }
      }

      nextLevelNodes.removeAll(visitedNodes);
      visitedNodes.addAll(nextLevelNodes);
      currentLevelNodes = nextLevelNodes;
    }

    return new EntityGraphTraversalResult(discoveredNodes, allEdges, truncated);
  }

  private String buildEntityGraphBatchQuery(Set<String> nodeUris) {
    String entityPrefix = escapeSparqlStringLiteral(config.getBaseUri().toString() + "entity/");
    String valuesClause =
        nodeUris.stream()
            .sorted()
            .map(this::escapeSparqlUri)
            .map(uri -> "<" + uri + ">")
            .collect(java.util.stream.Collectors.joining(" "));

    return "PREFIX om: <https://open-metadata.org/ontology/> "
        + "PREFIX rdfs: <http://www.w3.org/2000/01/rdf-schema#> "
        + "PREFIX rdf: <http://www.w3.org/1999/02/22-rdf-syntax-ns#> "
        + "SELECT DISTINCT ?subject ?predicate ?object WHERE { "
        + "  { "
        + "    VALUES ?frontier { "
        + valuesClause
        + " } "
        + "    GRAPH ?g { "
        + "      ?frontier ?predicate ?object . "
        + "      FILTER(isIRI(?object) && "
        + "             STRSTARTS(STR(?object), \""
        + entityPrefix
        + "\") && "
        + "             ?predicate != rdf:type && "
        + "             ?predicate != rdfs:label) "
        + "    } "
        + "    BIND(?frontier AS ?subject) "
        + "  } UNION { "
        + "    VALUES ?frontier { "
        + valuesClause
        + " } "
        + "    GRAPH ?g { "
        + "      ?subject ?predicate ?frontier . "
        + "      FILTER(isIRI(?subject) && "
        + "             STRSTARTS(STR(?subject), \""
        + entityPrefix
        + "\") && "
        + "             ?predicate != rdf:type && "
        + "             ?predicate != rdfs:label) "
        + "    } "
        + "    BIND(?frontier AS ?object) "
        + "  } "
        + "} ORDER BY ?subject ?predicate ?object LIMIT "
        + (GRAPH_QUERY_ROW_LIMIT + 1);
  }

  private String escapeSparqlUri(String uri) {
    if (uri == null || uri.isBlank()) {
      throw new IllegalArgumentException("Invalid URI for SPARQL: " + uri);
    }

    if (uri.contains("<") || uri.contains(">") || uri.chars().anyMatch(Character::isWhitespace)) {
      throw new IllegalArgumentException("Invalid URI for SPARQL: " + uri);
    }

    try {
      java.net.URI parsedUri = java.net.URI.create(uri);
      if (!parsedUri.isAbsolute()) {
        throw new IllegalArgumentException("Invalid URI for SPARQL: " + uri);
      }
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("Invalid URI for SPARQL: " + uri, e);
    }

    return uri;
  }

  private String escapeSparqlStringLiteral(String value) {
    return value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
        .replace("\t", "\\t");
  }

  private EdgeBatch parseEntityGraphEdgesFromResults(
      String sparqlResults,
      Set<String> visitedNodes,
      Set<String> nextLevelNodes,
      Set<String> discoveredNodes,
      Set<String> edgeKeys) {
    List<EdgeInfo> edges = new ArrayList<>();
    JsonNode resultsJson = JsonUtils.readTree(sparqlResults);
    boolean reachedLimit = false;

    if (resultsJson.has("results") && resultsJson.get("results").has("bindings")) {
      JsonNode bindings = resultsJson.get("results").get("bindings");
      reachedLimit = bindings.size() > GRAPH_QUERY_ROW_LIMIT;
      int processed = 0;
      for (JsonNode binding : bindings) {
        // We query one row past the cap only to detect truncation; never include
        // that sentinel row, so the returned subset stays at the documented cap.
        if (processed >= GRAPH_QUERY_ROW_LIMIT) {
          break;
        }
        processed++;
        String subjectUri =
            binding.has("subject") ? binding.get("subject").get("value").asText() : null;
        String objectUri =
            binding.has("object") ? binding.get("object").get("value").asText() : null;
        String predicate =
            binding.has("predicate") ? binding.get("predicate").get("value").asText() : null;

        if (!isEntityUri(subjectUri) || !isEntityUri(objectUri)) {
          continue;
        }

        String relationType = extractEntityRelationType(predicate);
        if (relationType == null || relationType.isBlank()) {
          continue;
        }

        String fromUri = subjectUri;
        String toUri = objectUri;
        String canonicalPredicate =
            RdfLineage.LEGACY_UPSTREAM.equals(predicate) ? RdfLineage.DOWNSTREAM : predicate;
        if (isReverseDirectionPredicate(predicate)) {
          fromUri = objectUri;
          toUri = subjectUri;
          // Predicate must travel with the canonicalized direction; otherwise the
          // EdgeInfo would carry e.g. <upstream> prov:wasDerivedFrom <downstream>,
          // which is the wrong direction by PROV-O semantics. Substitute the
          // forward-direction equivalent.
          canonicalPredicate = forwardEquivalentPredicate(predicate);
        }
        // Graph edges point from source to output. The API relation names that
        // source's role; the RDF predicate names the object's role.
        if (RdfLineage.DOWNSTREAM.equals(canonicalPredicate)) {
          relationType = "upstream";
        }

        String edgeKey = fromUri + "|" + relationType + "|" + toUri;
        if (!edgeKeys.add(edgeKey)) {
          continue;
        }

        EdgeInfo edge = new EdgeInfo(fromUri, toUri, relationType, canonicalPredicate);
        edges.add(edge);
        discoveredNodes.add(subjectUri);
        discoveredNodes.add(objectUri);

        if (!visitedNodes.contains(subjectUri)) {
          nextLevelNodes.add(subjectUri);
        }
        if (!visitedNodes.contains(objectUri)) {
          nextLevelNodes.add(objectUri);
        }
      }
    }

    return new EdgeBatch(edges, reachedLimit);
  }

  private record EdgeBatch(List<EdgeInfo> edges, boolean reachedLimit) {}

  private record NodeSortKey(String uri, boolean notRoot, String type) {}

  private record GlossaryRelationPredicate(
      String querySyntax, String configuredUri, String legacyUri) {}

  private static class EdgeInfo {
    final String fromUri;
    final String toUri;
    final String relation;
    final String predicateUri;

    EdgeInfo(String fromUri, String toUri, String relation, String predicateUri) {
      this.fromUri = fromUri;
      this.toUri = toUri;
      this.relation = relation;
      this.predicateUri = predicateUri;
    }
  }

  private FilteredEntityGraph applyGraphFilters(
      String rootUri,
      Set<String> nodeUris,
      List<EdgeInfo> edges,
      Set<String> entityTypeFilters,
      Set<String> relationshipTypeFilters) {
    if ((entityTypeFilters == null || entityTypeFilters.isEmpty())
        && (relationshipTypeFilters == null || relationshipTypeFilters.isEmpty())) {
      return new FilteredEntityGraph(new HashSet<>(nodeUris), edges);
    }

    Set<String> normalizedEntityFilters = new HashSet<>();
    if (entityTypeFilters != null) {
      entityTypeFilters.stream()
          .map(this::normalizeEntityTypeFilter)
          .filter(value -> !value.isBlank())
          .forEach(normalizedEntityFilters::add);
    }

    Set<String> normalizedRelationshipFilters = new HashSet<>();
    if (relationshipTypeFilters != null) {
      relationshipTypeFilters.stream()
          .map(this::normalizeRelationTypeFilter)
          .filter(value -> !value.isBlank())
          .forEach(normalizedRelationshipFilters::add);
    }

    Set<String> allowedNodes = new HashSet<>();
    for (String nodeUri : nodeUris) {
      if (rootUri.equals(nodeUri)
          || normalizedEntityFilters.isEmpty()
          || normalizedEntityFilters.contains(
              normalizeEntityTypeFilter(extractEntityTypeFromUri(nodeUri)))) {
        allowedNodes.add(nodeUri);
      }
    }

    List<EdgeInfo> filteredEdges = new ArrayList<>();
    Set<String> connectedNodes = new HashSet<>();
    connectedNodes.add(rootUri);

    for (EdgeInfo edge : edges) {
      boolean relationshipAllowed =
          normalizedRelationshipFilters.isEmpty()
              || normalizedRelationshipFilters.contains(normalizeRelationTypeFilter(edge.relation));
      if (!relationshipAllowed) {
        continue;
      }

      if (!allowedNodes.contains(edge.fromUri) || !allowedNodes.contains(edge.toUri)) {
        continue;
      }

      filteredEdges.add(edge);
      connectedNodes.add(edge.fromUri);
      connectedNodes.add(edge.toUri);
    }

    Set<String> filteredNodes = new HashSet<>();
    for (String nodeUri : allowedNodes) {
      if (rootUri.equals(nodeUri) || connectedNodes.contains(nodeUri)) {
        filteredNodes.add(nodeUri);
      }
    }
    filteredNodes.add(rootUri);

    return new FilteredEntityGraph(filteredNodes, filteredEdges);
  }

  // Filter facets are intentionally counted over the FULL (pre-filter) traversal
  // set, not the post-filter graph: they advertise every type/relationship the
  // caller can toggle back on, so counts reflect what is available, not what is
  // currently shown. (The 3D graph view filters client-side and does not send
  // these server-side filters today.)
  private List<GraphFilterOption> buildEntityTypeFilterOptions(Set<String> nodeUris) {
    Map<String, Integer> counts = new LinkedHashMap<>();
    for (String nodeUri : nodeUris) {
      String entityType = extractEntityTypeFromUri(nodeUri);
      counts.merge(entityType, 1, Integer::sum);
    }
    return buildFilterOptions(counts);
  }

  private List<GraphFilterOption> buildRelationshipFilterOptions(List<EdgeInfo> edges) {
    Map<String, Integer> counts = new LinkedHashMap<>();
    for (EdgeInfo edge : edges) {
      counts.merge(edge.relation, 1, Integer::sum);
    }
    return buildFilterOptions(counts);
  }

  private List<GraphFilterOption> buildFilterOptions(Map<String, Integer> counts) {
    return counts.entrySet().stream()
        .map(
            entry ->
                new GraphFilterOption()
                    .withId(entry.getKey())
                    .withLabel(formatRelationshipLabel(entry.getKey()))
                    .withCount(entry.getValue()))
        .sorted(
            Comparator.comparingInt(GraphFilterOption::getCount)
                .reversed()
                .thenComparing(GraphFilterOption::getLabel))
        .toList();
  }

  private Model buildEntityGraphExportModel(Set<String> nodeUris, List<EdgeInfo> edges) {
    Model model = ModelFactory.createDefaultModel();
    configureEntityGraphPrefixes(model);

    final List<GraphNode> nodes = hydrateGraphNodes(nodeUris.stream().sorted().toList());
    nodes.forEach(node -> addEntityGraphNodeToModel(model, node));

    for (EdgeInfo edge : edges) {
      if (edge.predicateUri == null || edge.predicateUri.isBlank()) {
        continue;
      }

      Resource fromResource = model.createResource(edge.fromUri);
      Resource toResource = model.createResource(edge.toUri);
      Property predicate = model.createProperty(edge.predicateUri);
      fromResource.addProperty(predicate, toResource);
    }

    return model;
  }

  private void configureEntityGraphPrefixes(Model model) {
    model.setNsPrefix("om", "https://open-metadata.org/ontology/");
    model.setNsPrefix("rdf", "http://www.w3.org/1999/02/22-rdf-syntax-ns#");
    model.setNsPrefix("rdfs", "http://www.w3.org/2000/01/rdf-schema#");
    model.setNsPrefix("dcat", "http://www.w3.org/ns/dcat#");
    model.setNsPrefix("prov", "http://www.w3.org/ns/prov#");
    model.setNsPrefix("foaf", "http://xmlns.com/foaf/0.1/");
    model.setNsPrefix("skos", "http://www.w3.org/2004/02/skos/core#");
    model.setNsPrefix("dprod", "https://ekgf.github.io/dprod/");
  }

  private void addEntityGraphNodeToModel(final Model model, final GraphNode node) {
    final Resource resource = model.createResource(node.getId());
    final String rdfTypeUri = resolvePrefixedUri(RdfUtils.getRdfType(node.getType()));

    if (rdfTypeUri != null) {
      resource.addProperty(
          model.createProperty("http://www.w3.org/1999/02/22-rdf-syntax-ns#", "type"),
          model.createResource(rdfTypeUri));
    }

    addLiteralIfPresent(
        resource,
        model.createProperty("http://www.w3.org/2000/01/rdf-schema#", "label"),
        node.getLabel());
    addLiteralIfPresent(
        resource,
        model.createProperty("https://open-metadata.org/ontology/", "name"),
        node.getName());
    addLiteralIfPresent(
        resource,
        model.createProperty("https://open-metadata.org/ontology/", "fullyQualifiedName"),
        node.getFullyQualifiedName());
    addLiteralIfPresent(
        resource,
        model.createProperty("https://open-metadata.org/ontology/", "description"),
        node.getDescription());
  }

  private void addLiteralIfPresent(Resource resource, Property property, String value) {
    if (value != null && !value.isBlank()) {
      resource.addProperty(property, value);
    }
  }

  private String resolvePrefixedUri(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }

    if (value.startsWith("http://") || value.startsWith("https://")) {
      return value;
    }

    int separatorIndex = value.indexOf(':');
    if (separatorIndex <= 0 || separatorIndex == value.length() - 1) {
      return value;
    }

    String prefix = value.substring(0, separatorIndex);
    String localName = value.substring(separatorIndex + 1);

    return switch (prefix) {
      case "om" -> "https://open-metadata.org/ontology/" + localName;
      case "rdf" -> "http://www.w3.org/1999/02/22-rdf-syntax-ns#" + localName;
      case "rdfs" -> "http://www.w3.org/2000/01/rdf-schema#" + localName;
      case "dcat" -> "http://www.w3.org/ns/dcat#" + localName;
      case "prov" -> "http://www.w3.org/ns/prov#" + localName;
      case "foaf" -> "http://xmlns.com/foaf/0.1/" + localName;
      case "skos" -> "http://www.w3.org/2004/02/skos/core#" + localName;
      case "dprod" -> "https://ekgf.github.io/dprod/" + localName;
      default -> value;
    };
  }

  public static String normalizeEntityGraphExportFormat(String format) {
    if (format == null || format.isBlank()) {
      return "TURTLE";
    }

    return switch (format.trim().toLowerCase(Locale.ROOT)) {
      case "jsonld", "json-ld" -> "JSON-LD";
      case "turtle", "ttl" -> "TURTLE";
      default -> throw new IllegalArgumentException("Unsupported export format");
    };
  }

  private EntityGraph buildEntityGraph(
      final String rootUri,
      final FilteredEntityGraph filteredGraph,
      final GraphFilterOptions filterOptions,
      final boolean truncated) {
    final List<GraphNode> nodes = hydrateGraphNodes(orderGraphNodeUris(rootUri, filteredGraph));
    final List<GraphEdge> edges =
        filteredGraph.edges().stream().map(edge -> buildGraphEdge(edge, rootUri)).toList();
    return new EntityGraph()
        .withNodes(nodes)
        .withEdges(edges)
        .withTotalNodes(nodes.size())
        .withTotalEdges(edges.size())
        .withTruncated(truncated)
        .withSource(EntityGraph.Source.RDF)
        .withFilterOptions(filterOptions);
  }

  private List<String> orderGraphNodeUris(
      final String rootUri, final FilteredEntityGraph filteredGraph) {
    return filteredGraph.nodeUris().stream()
        .map(uri -> new NodeSortKey(uri, !rootUri.equals(uri), extractEntityTypeFromUri(uri)))
        .sorted(
            Comparator.comparing(NodeSortKey::notRoot)
                .thenComparing(NodeSortKey::type)
                .thenComparing(NodeSortKey::uri))
        .map(NodeSortKey::uri)
        .toList();
  }

  private List<GraphNode> hydrateGraphNodes(final List<String> orderedNodeUris) {
    final Map<String, GraphNode> nodesByUri = new HashMap<>();
    for (final String uri : orderedNodeUris) {
      nodesByUri.put(uri, createNodeFromUri(uri));
    }
    enhanceNodesWithEntityDetails(nodesByUri.values());
    return orderedNodeUris.stream().map(nodesByUri::get).toList();
  }

  private GraphEdge buildGraphEdge(final EdgeInfo edge, final String rootUri) {
    final String displayRelation = relativeRelationLabel(edge, rootUri);
    return new GraphEdge()
        .withFrom(edge.fromUri)
        .withTo(edge.toUri)
        .withLabel(formatRelationshipLabel(displayRelation))
        .withRelationType(displayRelation)
        .withArrows(GraphEdge.Arrows.TO);
  }

  private boolean isEntityUri(String uri) {
    if (uri == null || !uri.startsWith(config.getBaseUri().toString() + "entity/")) {
      return false;
    }
    String[] parts = uri.split("/entity/")[1].split("/");
    return parts.length >= 2 && !parts[0].isBlank() && !parts[1].isBlank();
  }

  private String extractEntityRelationType(String predicateUri) {
    if (predicateUri == null || predicateUri.isBlank()) {
      return null;
    }

    String localName = extractUriLocalName(predicateUri);
    if (localName == null || localName.isBlank()) {
      return null;
    }

    String normalized = localName.replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
    return switch (normalized) {
      case "used" -> "uses";
      case "wasderivedfrom", "upstream" -> "upstream";
      case "wasinfluencedby", "downstream" -> "downstream";
      case "wasgeneratedby" -> "processedBy";
      default -> toCanonicalIdentifier(localName);
    };
  }

  private boolean isReverseDirectionPredicate(String predicateUri) {
    if (RdfLineage.UPSTREAM.equals(predicateUri)) {
      return true;
    }
    String localName = extractUriLocalName(predicateUri);
    if (localName == null || localName.isBlank()) {
      return false;
    }
    String normalized = localName.replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
    return normalized.equals("wasderivedfrom") || normalized.equals("wasinfluencedby");
  }

  /**
   * Map a reverse-direction predicate (PROV-O) to its forward-direction OpenMetadata
   * equivalent so the canonicalized edge in {@link #parseEntityGraphEdgesFromResults}
   * carries a predicate that matches its (from, to) orientation.
   *
   * <p>After reversing an upstream or PROV causation edge, the predicate must
   * also describe the source-to-output direction: {@code om:downstream}.
   */
  private String forwardEquivalentPredicate(String reversePredicateUri) {
    String localName = extractUriLocalName(reversePredicateUri);
    if (localName == null) {
      return reversePredicateUri;
    }
    String normalized = localName.replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
    return switch (normalized) {
      case "wasderivedfrom", "wasinfluencedby", "upstream" -> RdfLineage.DOWNSTREAM;
      default -> reversePredicateUri;
    };
  }

  private String normalizeEntityTypeFilter(String entityType) {
    return entityType == null ? "" : entityType.trim().toLowerCase(Locale.ROOT);
  }

  private String normalizeRelationTypeFilter(String relationType) {
    String canonical = toCanonicalIdentifier(relationType);
    return canonical == null ? "" : canonical.toLowerCase(Locale.ROOT);
  }

  private String extractUriLocalName(String uri) {
    if (uri == null || uri.isBlank()) {
      return null;
    }
    if (uri.contains("#")) {
      return uri.substring(uri.lastIndexOf('#') + 1);
    }
    if (uri.contains("/")) {
      return uri.substring(uri.lastIndexOf('/') + 1);
    }
    return uri;
  }

  private String toCanonicalIdentifier(String value) {
    String localName = extractUriLocalName(value);
    if (localName == null || localName.isBlank()) {
      return null;
    }

    if (localName.equals(localName.toUpperCase(Locale.ROOT))) {
      return localName.toLowerCase(Locale.ROOT);
    }

    if (localName.matches("[a-z]+([A-Z][a-z0-9]+)+")) {
      return Character.toLowerCase(localName.charAt(0)) + localName.substring(1);
    }

    String spaced =
        localName.replaceAll("([a-z0-9])([A-Z])", "$1 $2").replace('_', ' ').replace('-', ' ');
    String[] parts = spaced.trim().split("\\s+");
    if (parts.length == 0) {
      return localName;
    }

    StringBuilder builder = new StringBuilder(parts[0].toLowerCase(Locale.ROOT));
    for (int i = 1; i < parts.length; i++) {
      if (parts[i].isBlank()) {
        continue;
      }
      String normalizedPart = parts[i].toLowerCase(Locale.ROOT);
      builder
          .append(Character.toUpperCase(normalizedPart.charAt(0)))
          .append(normalizedPart.substring(1));
    }
    return builder.toString();
  }

  private record EntityGraphTraversalResult(
      Set<String> nodeUris, List<EdgeInfo> edges, boolean truncated) {}

  private record FilteredEntityGraph(Set<String> nodeUris, List<EdgeInfo> edges) {}

  public void executeSparqlUpdate(String update) {
    if (!isEnabled()) {
      throw new IllegalStateException("RDF not enabled");
    }

    storageService.executeSparqlUpdate(update);
  }

  /** Total triples across all graphs in this repository's dataset. */
  public long getTripleCount() {
    if (!isEnabled()) {
      throw new IllegalStateException("RDF not enabled");
    }
    return storageService.getTripleCount();
  }

  /**
   * Load a Turtle file directly into a named graph
   */
  public void loadTurtleFile(InputStream turtleStream, String graphUri) {
    if (!isEnabled()) {
      throw new IllegalStateException("RDF not enabled");
    }

    storageService.loadTurtleFile(turtleStream, graphUri);
  }

  public RdfStatistics getStatistics() {
    if (!isEnabled()) {
      return new RdfStatistics(false, 0, 0, null);
    }

    return new RdfStatistics(
        true,
        storageService.getTripleCount(),
        storageService.getAllGraphs().size(),
        config.getStorageType().toString());
  }

  public void bulkSyncEntities(String entityType, List<? extends EntityInterface<?>> entities) {
    if (!isEnabled()) {
      return;
    }

    try {
      LOG.info(
          "Starting bulk sync for entity type: {} with {} entities", entityType, entities.size());

      for (EntityInterface<?> entity : entities) {
        try {
          createOrUpdate(entity);
        } catch (Exception e) {
          LOG.error("Failed to sync entity {} of type {}", entity.getId(), entityType, e);
        }
      }

      LOG.info("Completed bulk sync for entity type: {}", entityType);
    } catch (Exception e) {
      LOG.error("Failed bulk sync for entity type: {}", entityType, e);
    }
  }

  /**
   * Add a glossary term relation to RDF store. This creates typed semantic relationships between
   * glossary terms using appropriate RDF predicates based on the relation type.
   *
   * @param fromTermId The source glossary term ID
   * @param toTermId The target glossary term ID
   * @param relationType The type of relation (e.g., 'synonym', 'broader', 'relatedTo')
   */
  public void addGlossaryTermRelation(UUID fromTermId, UUID toTermId, String relationType) {
    if (!isEnabled()) {
      return;
    }

    try {
      Model model = ModelFactory.createDefaultModel();
      model.setNsPrefix("om", "https://open-metadata.org/ontology/");
      model.setNsPrefix("skos", "http://www.w3.org/2004/02/skos/core#");

      String fromUri = config.getBaseUri().toString() + "entity/glossaryTerm/" + fromTermId;
      String toUri = config.getBaseUri().toString() + "entity/glossaryTerm/" + toTermId;

      Resource fromResource = model.createResource(fromUri);
      Resource toResource = model.createResource(toUri);

      Property predicate = getGlossaryTermRelationPredicate(relationType, model);
      fromResource.addProperty(predicate, toResource);

      java.io.StringWriter writer = new java.io.StringWriter();
      model.write(writer, "N-TRIPLES");
      String triples = writer.toString();

      if (!triples.isEmpty()) {
        String insertQuery = "INSERT DATA { GRAPH <" + KNOWLEDGE_GRAPH + "> { " + triples + " } }";

        storageService.executeSparqlUpdate(insertQuery);
        LOG.debug("Added glossary term relation {} -> {} ({})", fromTermId, toTermId, relationType);
      }
    } catch (RuntimeException e) {
      recordFailure(e);
      LOG.error(
          "Failed to add glossary term relation {} -> {} ({})",
          fromTermId,
          toTermId,
          relationType,
          e);
      throw new IllegalStateException("Failed to add glossary term relation to RDF", e);
    }
  }

  /**
   * Remove a glossary term relation from RDF store.
   *
   * @param fromTermId The source glossary term ID
   * @param toTermId The target glossary term ID
   * @param relationType The type of relation (e.g., 'synonym', 'broader', 'relatedTo')
   */
  public void removeGlossaryTermRelation(UUID fromTermId, UUID toTermId, String relationType) {
    if (!isEnabled()) {
      return;
    }

    try {
      String fromUri = config.getBaseUri().toString() + "entity/glossaryTerm/" + fromTermId;
      String toUri = config.getBaseUri().toString() + "entity/glossaryTerm/" + toTermId;
      final Set<String> predicateUris = getGlossaryTermRelationPredicateUris(relationType);

      // The target term sees the inverse type, and live or rebuilt graphs may contain either
      // predicate in either direction for the same SQL relation.
      String sparqlUpdate = buildGlossaryTermRelationDeleteUpdate(fromUri, toUri, predicateUris);

      storageService.executeSparqlUpdate(sparqlUpdate);
      LOG.debug("Removed glossary term relation {} -> {} ({})", fromTermId, toTermId, relationType);
    } catch (RuntimeException e) {
      recordFailure(e);
      LOG.error(
          "Failed to remove glossary term relation {} -> {} ({})",
          fromTermId,
          toTermId,
          relationType,
          e);
      throw new IllegalStateException("Failed to remove glossary term relation from RDF", e);
    }
  }

  private Set<String> getGlossaryTermRelationPredicateUris(final String relationType) {
    final RelationshipTypeResolver resolver = relationshipTypeResolver();
    final RelationshipType type =
        resolver.requireIgnoreCase(relationType == null ? "relatedTo" : relationType);
    final Set<String> predicateUris = new LinkedHashSet<>();
    predicateUris.add(type.getRdfPredicate().toString());
    resolver
        .inverseOf(type, Include.ALL)
        .ifPresent(inverse -> predicateUris.add(inverse.getRdfPredicate().toString()));
    return predicateUris;
  }

  private Optional<RelationshipType> findGlossaryRelationType(final String relationType) {
    final String requested =
        relationType == null || relationType.isBlank() ? "relatedTo" : relationType;
    final RelationshipTypeResolver resolver = relationshipTypeResolver();
    for (final RelationshipType active : resolver.list()) {
      if (active.getName() != null && active.getName().equalsIgnoreCase(requested)) {
        return Optional.of(active);
      }
    }
    return resolver.findReferenced(new EntityReference().withName(requested), Include.ALL);
  }

  private void removeDirectedGlossaryTermRelation(
      final UUID fromTermId,
      final UUID toTermId,
      final RelationshipType type,
      final RelationshipType inverse) {
    if (type.getRdfPredicate() == null) {
      return;
    }
    try {
      final String fromUri = config.getBaseUri().toString() + "entity/glossaryTerm/" + fromTermId;
      final String toUri = config.getBaseUri().toString() + "entity/glossaryTerm/" + toTermId;
      final String predicateUri = type.getRdfPredicate().toString();
      final String inversePredicateUri =
          inverse != null && inverse.getRdfPredicate() != null
              ? inverse.getRdfPredicate().toString()
              : null;
      storageService.executeSparqlUpdate(
          buildDirectedGlossaryTermRelationDeleteUpdate(
              fromUri, toUri, predicateUri, inversePredicateUri));
      LOG.debug(
          "Removed stale glossary term relation {} -> {} ({})",
          fromTermId,
          toTermId,
          type.getName());
    } catch (RuntimeException e) {
      recordFailure(e);
      LOG.error(
          "Failed to remove glossary term relation {} -> {} ({})",
          fromTermId,
          toTermId,
          type.getName(),
          e);
      throw new IllegalStateException("Failed to remove glossary term relation from RDF", e);
    }
  }

  /**
   * Removes only the directed semantic pair ({@code from -> pred -> to} and its paired inverse
   * {@code to -> inversePred -> from}) so replaying a stale add after the user flipped an
   * asymmetric relation's direction cannot erase the live reversed edge.
   */
  static String buildDirectedGlossaryTermRelationDeleteUpdate(
      final String fromUri,
      final String toUri,
      final String predicateUri,
      final String inversePredicateUri) {
    final String reversePredicate =
        inversePredicateUri != null ? inversePredicateUri : predicateUri;
    return String.format(
        "DELETE DATA { GRAPH <%s> { <%s> <%s> <%s> . <%s> <%s> <%s> . } }",
        KNOWLEDGE_GRAPH, fromUri, predicateUri, toUri, toUri, reversePredicate, fromUri);
  }

  static String buildGlossaryTermRelationDeleteUpdate(
      final String fromUri, final String toUri, final Collection<String> predicateUris) {
    final String triples =
        String.join(
            " ",
            predicateUris.stream()
                .map(
                    predicateUri ->
                        String.format(
                            "<%s> <%s> <%s> . <%s> <%s> <%s> .",
                            fromUri, predicateUri, toUri, toUri, predicateUri, fromUri))
                .toList());
    return String.format("DELETE DATA { GRAPH <%s> { %s } }", KNOWLEDGE_GRAPH, triples);
  }

  /**
   * Clear all glossary term relations from RDF store. This should be called before re-indexing to
   * remove stale relations with potentially wrong predicates.
   */
  public void clearAllGlossaryTermRelations() {
    if (isEnabled()) {
      executeGlossaryTermRelationCleanup();
    }
  }

  private void executeGlossaryTermRelationCleanup() {
    try {
      storageService.executeSparqlUpdate(buildGlossaryTermRelationDeleteUpdate());
      LOG.info("Cleared all glossary term relations from RDF store");
    } catch (RuntimeException exception) {
      recordFailure(exception);
      LOG.error("Failed to clear glossary term relations from RDF", exception);
      throw new IllegalStateException(
          "Failed to clear glossary term relations from RDF", exception);
    }
  }

  private String buildGlossaryTermRelationDeleteUpdate() {
    final Set<String> predicateUris =
        new LinkedHashSet<>(DEFAULT_GLOSSARY_TERM_RELATION_PREDICATES);
    relationshipTypes().stream()
        .map(RelationshipType::getRdfPredicate)
        .map(Object::toString)
        .forEach(predicateUris::add);
    return buildGlossaryTermRelationDeleteUpdate(predicateUris);
  }

  static String buildGlossaryTermRelationDeleteUpdate(final Collection<String> predicateUris) {
    final String predicateList =
        String.join(", ", predicateUris.stream().map(RdfRepository::asIri).toList());
    return """
        DELETE { GRAPH <%1$s> { ?term1 ?relationType ?term2 . } }
        WHERE {
          GRAPH <%1$s> {
            ?term1 ?relationType ?term2 .
            FILTER(CONTAINS(STR(?term1), '/glossaryTerm/'))
            FILTER(CONTAINS(STR(?term2), '/glossaryTerm/'))
            FILTER(?relationType IN (%2$s))
          }
        }
        """
        .formatted(KNOWLEDGE_GRAPH, predicateList);
  }

  private static String asIri(final String uri) {
    return "<" + uri + ">";
  }

  /**
   * Bulk add glossary term relations to RDF store.
   */
  public void bulkAddGlossaryTermRelations(List<GlossaryTermRelationData> relations) {
    if (!isEnabled() || relations.isEmpty()) {
      return;
    }

    try {
      Model model = ModelFactory.createDefaultModel();
      model.setNsPrefix("om", "https://open-metadata.org/ontology/");
      model.setNsPrefix("skos", "http://www.w3.org/2004/02/skos/core#");

      for (GlossaryTermRelationData relation : relations) {
        String fromUri =
            config.getBaseUri().toString() + "entity/glossaryTerm/" + relation.fromTermId();
        String toUri =
            config.getBaseUri().toString() + "entity/glossaryTerm/" + relation.toTermId();

        Resource fromResource = model.createResource(fromUri);
        Resource toResource = model.createResource(toUri);

        Property predicate = getGlossaryTermRelationPredicate(relation.relationType(), model);
        LOG.debug(
            "RDF Indexing: {} -> {} with predicate {} (relationType={})",
            relation.fromTermId(),
            relation.toTermId(),
            predicate.getURI(),
            relation.relationType());
        fromResource.addProperty(predicate, toResource);
      }

      java.io.StringWriter writer = new java.io.StringWriter();
      model.write(writer, "N-TRIPLES");
      String triples = writer.toString();

      LOG.debug("Generated N-Triples:\n{}", triples);

      if (!triples.isEmpty()) {
        String insertQuery = "INSERT DATA { GRAPH <" + KNOWLEDGE_GRAPH + "> { " + triples + " } }";

        storageService.executeSparqlUpdate(insertQuery);
        LOG.debug("Bulk added {} glossary term relations to RDF store", relations.size());
      }
    } catch (Exception e) {
      LOG.error("Failed to bulk add glossary term relations to RDF", e);
      throw new RuntimeException("Failed to bulk add glossary term relations to RDF", e);
    }
  }

  private Property getGlossaryTermRelationPredicate(String relationType, Model model) {
    LOG.debug(
        "getGlossaryTermRelationPredicate: Looking up predicate for relationType='{}'",
        relationType);
    if (relationType == null) {
      LOG.debug(
          "getGlossaryTermRelationPredicate: relationType is null, defaulting to 'relatedTo'");
      relationType = "relatedTo";
    }

    RelationshipType relationshipType = relationshipTypeResolver().require(relationType);
    return model.createProperty(relationshipType.getRdfPredicate().toString());
  }

  public record GlossaryTermRelationData(UUID fromTermId, UUID toTermId, String relationType) {}

  /**
   * Export a glossary with all its terms and relationships as an ontology. Uses SKOS vocabulary for
   * semantic interoperability.
   */
  public String exportGlossaryAsOntology(UUID glossaryId, String format, boolean includeRelations)
      throws IOException {
    GlossaryOntologyExporter exporter =
        new GlossaryOntologyExporter(
            config.getBaseUri(), Entity.getCollectionDAO().ontologyAnnexDAO());
    return exporter.export(glossaryId, format, includeRelations);
  }

  public void clearAll() {
    if (!isEnabled()) {
      return;
    }

    try {
      LOG.info("Clearing all data from RDF store");
      storageService.executeSparqlUpdate("CLEAR ALL");
      LOG.info("Successfully cleared all data from RDF store");
    } catch (Exception e) {
      LOG.error("Failed to clear RDF store", e);
      throw new RuntimeException("Failed to clear RDF store", e);
    }
  }

  /** Compacts the dataset this repository writes to and reports the outcome. */
  public CompactionResult compact(final Duration maxWait) {
    return isEnabled() ? storageService.compact(maxWait) : CompactionResult.unsupported();
  }

  /** The store's data volume, when the store reports it. */
  public Optional<StorageFacts> storageFacts() {
    return isEnabled() ? storageService.storageFacts() : Optional.empty();
  }

  /**
   * Runs {@code work} while every other writer of the serving dataset, on every server, is held
   * back, handing it the view of this repository whose writes pass the pause. Use it around
   * anything that blocks Fuseki's writer, such as a compaction or a clear.
   */
  public <T> T withServingWritesPaused(final String jobId, final Function<RdfRepository, T> work) {
    final RdfLiveWritePause pause =
        new RdfLiveWritePause(
            Entity.getCollectionDAO().rdfReindexLockDAO(),
            requireDatasetManager(),
            ServerIdentityResolver.getInstance().getServerId());
    return pause.during(jobId, holder -> work.apply(forDelivery(holder)));
  }

  /**
   * Empties the store as maintenance, within {@code timeout} instead of the request budget. Call it
   * on the view {@link #withServingWritesPaused} hands out. A timeout throws {@link
   * RdfWriteOutcomeUnknownException}: Fuseki keeps clearing after the client gives up.
   */
  public void clearAllAsMaintenance(final Duration timeout) {
    if (isEnabled()) {
      LOG.info("Clearing all data from RDF store (maintenance budget {})", timeout);
      storageService.executeMaintenanceUpdate("CLEAR ALL", timeout);
      LOG.info("Successfully cleared all data from RDF store");
    }
  }

  /** Longest a compaction or a maintenance clear may run; writes stay paused meanwhile. */
  public Duration maintenanceBudget() {
    final RdfStorageMaintenanceConfig maintenance =
        Optional.ofNullable(config.getStorageMaintenance())
            .orElseGet(RdfStorageMaintenanceConfig::new);
    return Duration.ofMinutes(maintenance.getMaxDurationMinutes());
  }

  /**
   * Diagnostic method to dump all glossary term relations stored in RDF. Returns a map with
   * predicate URIs as keys and counts as values, plus sample triples.
   */
  public String debugGlossaryTermRelations() {
    if (!isEnabled()) {
      return "{\"error\": \"RDF not enabled\"}";
    }

    try {
      // Query to get all predicates used between glossary terms
      String predicateQuery =
          "PREFIX om: <https://open-metadata.org/ontology/> "
              + "SELECT ?predicate (COUNT(*) as ?count) WHERE { "
              + "  GRAPH ?g { "
              + "    ?term1 ?predicate ?term2 . "
              + "    FILTER(CONTAINS(STR(?term1), '/glossaryTerm/')) "
              + "    FILTER(CONTAINS(STR(?term2), '/glossaryTerm/')) "
              + "  } "
              + "} GROUP BY ?predicate ORDER BY DESC(?count)";

      String predicateResults =
          storageService.executeSparqlQuery(predicateQuery, "application/sparql-results+json");

      // Query to get sample triples (first 20)
      String sampleQuery =
          "PREFIX om: <https://open-metadata.org/ontology/> "
              + "SELECT ?term1 ?predicate ?term2 WHERE { "
              + "  GRAPH ?g { "
              + "    ?term1 ?predicate ?term2 . "
              + "    FILTER(CONTAINS(STR(?term1), '/glossaryTerm/')) "
              + "    FILTER(CONTAINS(STR(?term2), '/glossaryTerm/')) "
              + "  } "
              + "} LIMIT 20";

      String sampleResults =
          storageService.executeSparqlQuery(sampleQuery, "application/sparql-results+json");

      // Build response
      com.fasterxml.jackson.databind.node.ObjectNode response =
          JsonUtils.getObjectMapper().createObjectNode();

      // Parse predicate counts
      com.fasterxml.jackson.databind.node.ArrayNode predicates =
          JsonUtils.getObjectMapper().createArrayNode();
      com.fasterxml.jackson.databind.JsonNode predResultsJson =
          JsonUtils.readTree(predicateResults);
      if (predResultsJson.has("results") && predResultsJson.get("results").has("bindings")) {
        for (com.fasterxml.jackson.databind.JsonNode binding :
            predResultsJson.get("results").get("bindings")) {
          com.fasterxml.jackson.databind.node.ObjectNode predInfo =
              JsonUtils.getObjectMapper().createObjectNode();
          predInfo.put(
              "predicate",
              binding.has("predicate") ? binding.get("predicate").get("value").asText() : "null");
          predInfo.put(
              "count", binding.has("count") ? binding.get("count").get("value").asInt() : 0);
          predicates.add(predInfo);
        }
      }
      response.set("predicateCounts", predicates);

      // Parse sample triples
      com.fasterxml.jackson.databind.node.ArrayNode samples =
          JsonUtils.getObjectMapper().createArrayNode();
      com.fasterxml.jackson.databind.JsonNode sampleResultsJson = JsonUtils.readTree(sampleResults);
      if (sampleResultsJson.has("results") && sampleResultsJson.get("results").has("bindings")) {
        for (com.fasterxml.jackson.databind.JsonNode binding :
            sampleResultsJson.get("results").get("bindings")) {
          com.fasterxml.jackson.databind.node.ObjectNode triple =
              JsonUtils.getObjectMapper().createObjectNode();
          triple.put(
              "term1",
              binding.has("term1")
                  ? extractEntityIdFromUri(binding.get("term1").get("value").asText())
                  : "null");
          triple.put(
              "predicate",
              binding.has("predicate") ? binding.get("predicate").get("value").asText() : "null");
          triple.put(
              "term2",
              binding.has("term2")
                  ? extractEntityIdFromUri(binding.get("term2").get("value").asText())
                  : "null");
          samples.add(triple);
        }
      }
      response.set("sampleTriples", samples);

      return JsonUtils.pojoToJson(response);
    } catch (Exception e) {
      LOG.error("Error debugging glossary term relations", e);
      com.fasterxml.jackson.databind.node.ObjectNode errorNode =
          JsonUtils.getObjectMapper().createObjectNode();
      errorNode.put("error", "An internal error occurred while debugging glossary relations");
      return JsonUtils.pojoToJson(errorNode);
    }
  }

  public void close() {
    if (storageService != null) {
      storageService.close();
    }
    if (datasetManager != null) {
      datasetManager.close();
    }
  }

  public static class RdfStatistics {
    public final boolean enabled;
    public final long tripleCount;
    public final int graphCount;
    public final String storageType;

    public RdfStatistics(boolean enabled, long tripleCount, int graphCount, String storageType) {
      this.enabled = enabled;
      this.tripleCount = tripleCount;
      this.graphCount = graphCount;
      this.storageType = storageType;
    }
  }
}
