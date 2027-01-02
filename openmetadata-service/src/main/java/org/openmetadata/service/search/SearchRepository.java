package org.openmetadata.service.search;

import static org.openmetadata.common.utils.CommonUtil.capitalizeFirst;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.search.IndexMapping.INDEX_NAME_SEPARATOR;
import static org.openmetadata.service.Entity.AGGREGATED_COST_ANALYSIS_REPORT_DATA;
import static org.openmetadata.service.Entity.ENTITY_REPORT_DATA;
import static org.openmetadata.service.Entity.FIELD_DATA_PRODUCTS;
import static org.openmetadata.service.Entity.FIELD_DESCRIPTION;
import static org.openmetadata.service.Entity.FIELD_DISPLAY_NAME;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;
import static org.openmetadata.service.Entity.FIELD_EXPERTS;
import static org.openmetadata.service.Entity.FIELD_FOLLOWERS;
import static org.openmetadata.service.Entity.FIELD_FULLY_QUALIFIED_NAME;
import static org.openmetadata.service.Entity.FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD;
import static org.openmetadata.service.Entity.FIELD_NAME;
import static org.openmetadata.service.Entity.FIELD_OWNERS;
import static org.openmetadata.service.Entity.FIELD_REVIEWERS;
import static org.openmetadata.service.Entity.FIELD_STYLE;
import static org.openmetadata.service.Entity.FIELD_USAGE_SUMMARY;
import static org.openmetadata.service.Entity.QUERY;
import static org.openmetadata.service.Entity.RAW_COST_ANALYSIS_REPORT_DATA;
import static org.openmetadata.service.Entity.WEB_ANALYTIC_ENTITY_VIEW_REPORT_DATA;
import static org.openmetadata.service.Entity.WEB_ANALYTIC_USER_ACTIVITY_REPORT_DATA;
import static org.openmetadata.service.search.SearchClient.ADD_FOLLOWERS_SCRIPT;
import static org.openmetadata.service.search.SearchClient.CASCADE_CERTIFICATION_SCRIPT;
import static org.openmetadata.service.search.SearchClient.CASCADE_SERVICE_STYLE_SCRIPT;
import static org.openmetadata.service.search.SearchClient.DATA_ASSET_SEARCH_ALIAS;
import static org.openmetadata.service.search.SearchClient.DEFAULT_UPDATE_SCRIPT;
import static org.openmetadata.service.search.SearchClient.GLOBAL_SEARCH_ALIAS;
import static org.openmetadata.service.search.SearchClient.PROPAGATE_ENTITY_REFERENCE_FIELD_SCRIPT;
import static org.openmetadata.service.search.SearchClient.PROPAGATE_FIELD_SCRIPT;
import static org.openmetadata.service.search.SearchClient.PROPAGATE_NESTED_FIELD_SCRIPT;
import static org.openmetadata.service.search.SearchClient.RELABEL_REFERENCE_COPIES_SCRIPT;
import static org.openmetadata.service.search.SearchClient.REMOVE_CUSTOM_PROPERTY_REFERENCES_SCRIPT;
import static org.openmetadata.service.search.SearchClient.REMOVE_DATA_PRODUCTS_CHILDREN_SCRIPT;
import static org.openmetadata.service.search.SearchClient.REMOVE_DOMAINS_CHILDREN_SCRIPT;
import static org.openmetadata.service.search.SearchClient.REMOVE_ENTITY_RELATIONSHIP;
import static org.openmetadata.service.search.SearchClient.REMOVE_FOLLOWERS_SCRIPT;
import static org.openmetadata.service.search.SearchClient.REMOVE_PROPAGATED_ENTITY_REFERENCE_FIELD_SCRIPT;
import static org.openmetadata.service.search.SearchClient.REMOVE_PROPAGATED_FIELD_SCRIPT;
import static org.openmetadata.service.search.SearchClient.REMOVE_TAGS_CHILDREN_SCRIPT;
import static org.openmetadata.service.search.SearchClient.REMOVE_TEST_SUITE_CHILDREN_SCRIPT;
import static org.openmetadata.service.search.SearchClient.UPDATE_ADDED_DELETE_GLOSSARY_TAGS;
import static org.openmetadata.service.search.SearchClient.UPDATE_CERTIFICATION_SCRIPT;
import static org.openmetadata.service.search.SearchClient.UPDATE_PROPAGATED_ENTITY_REFERENCE_FIELD_SCRIPT;
import static org.openmetadata.service.search.SearchClient.UPDATE_TAGS_FIELD_SCRIPT;
import static org.openmetadata.service.search.SearchConstants.DATABASE_ID;
import static org.openmetadata.service.search.SearchConstants.DATABASE_SCHEMA_ID;
import static org.openmetadata.service.search.SearchConstants.DOMAINS_ID;
import static org.openmetadata.service.search.SearchConstants.ENTITY_TYPE;
import static org.openmetadata.service.search.SearchConstants.FAILED_TO_CREATE_INDEX_MESSAGE;
import static org.openmetadata.service.search.SearchConstants.FULLY_QUALIFIED_NAME;
import static org.openmetadata.service.search.SearchConstants.HITS;
import static org.openmetadata.service.search.SearchConstants.ID;
import static org.openmetadata.service.search.SearchConstants.PARENT;
import static org.openmetadata.service.search.SearchConstants.PARENT_ID;
import static org.openmetadata.service.search.SearchConstants.SEARCH_SOURCE;
import static org.openmetadata.service.search.SearchConstants.SERVICE_ID;
import static org.openmetadata.service.search.SearchConstants.TAGS_FQN;
import static org.openmetadata.service.search.SearchConstants.TEST_SUITES;
import static org.openmetadata.service.search.SearchUtils.isConnectedVia;
import static org.openmetadata.service.util.EntityUtil.compareEntityReferenceById;
import static org.openmetadata.service.util.EntityUtil.isNullOrEmptyChangeDescription;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.google.common.collect.Lists;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import jakarta.json.JsonObject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.apache.commons.lang3.tuple.Pair;
import org.jdbi.v3.core.JdbiException;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.EntityTimeSeriesInterface;
import org.openmetadata.schema.analytics.ReportData;
import org.openmetadata.schema.api.entityRelationship.SearchEntityRelationshipRequest;
import org.openmetadata.schema.api.entityRelationship.SearchEntityRelationshipResult;
import org.openmetadata.schema.api.lineage.EntityCountLineageRequest;
import org.openmetadata.schema.api.lineage.LineageAggregationRequest;
import org.openmetadata.schema.api.lineage.LineagePaginationInfo;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;
import org.openmetadata.schema.api.search.GlobalSettings;
import org.openmetadata.schema.api.search.SearchSettings;
import org.openmetadata.schema.configuration.AssetCertificationSettings;
import org.openmetadata.schema.configuration.LLMConfiguration;
import org.openmetadata.schema.configuration.LLMEmbeddingsConfig;
import org.openmetadata.schema.dataInsight.DataInsightChartResult;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.entity.data.Pipeline;
import org.openmetadata.schema.entity.data.PipelineStatus;
import org.openmetadata.schema.entity.data.QueryCostSearchResult;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.type.Style;
import org.openmetadata.schema.search.AggregationRequest;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration;
import org.openmetadata.schema.service.configuration.elasticsearch.NaturalLanguageSearchConfiguration;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.system.StepStats;
import org.openmetadata.schema.tests.DataQualityReport;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.UsageDetails;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.search.IndexMapping;
import org.openmetadata.search.IndexMappingLoader;
import org.openmetadata.service.Entity;
import org.openmetadata.service.apps.bundles.searchIndex.BulkRetryPolicy;
import org.openmetadata.service.apps.bundles.searchIndex.BulkSink;
import org.openmetadata.service.apps.bundles.searchIndex.ElasticSearchBulkSink;
import org.openmetadata.service.apps.bundles.searchIndex.OpenSearchBulkSink;
import org.openmetadata.service.clients.llm.LlmConfigHolder;
import org.openmetadata.service.dataInsight.DataInsightReportAccess;
import org.openmetadata.service.events.lifecycle.EntityLifecycleEventDispatcher;
import org.openmetadata.service.events.lifecycle.handlers.SearchIndexHandler;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CustomPropertyReferences;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.jdbi3.QueryRepository;
import org.openmetadata.service.jdbi3.TestCaseRepository;
import org.openmetadata.service.monitoring.RequestLatencyContext;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.search.InheritedFieldPropagationCheck.Origin;
import org.openmetadata.service.search.PropagationDescriptor.PropagationType;
import org.openmetadata.service.search.capability.EntityIndexCapability;
import org.openmetadata.service.search.capability.EntityIndexCapabilityRegistry;
import org.openmetadata.service.search.elasticsearch.ElasticSearchClient;
import org.openmetadata.service.search.elasticsearch.EsUtils;
import org.openmetadata.service.search.indexes.ColumnSearchIndex;
import org.openmetadata.service.search.indexes.ContextMemoryIndex;
import org.openmetadata.service.search.indexes.DocBuildContext;
import org.openmetadata.service.search.indexes.PipelineExecutionIndex;
import org.openmetadata.service.search.indexes.QueryCostRecordIndex;
import org.openmetadata.service.search.indexes.SearchIndex;
import org.openmetadata.service.search.lineage.AbstractLineageGraphBuilder;
import org.openmetadata.service.search.lineage.LineageDomainFilter;
import org.openmetadata.service.search.lineage.LineageFilterClassifier;
import org.openmetadata.service.search.lineage.LineageVisibility;
import org.openmetadata.service.search.lineage.LineageWalkQueryMatcher;
import org.openmetadata.service.search.nlq.NLQService;
import org.openmetadata.service.search.nlq.NLQServiceFactory;
import org.openmetadata.service.search.opensearch.OpenSearchClient;
import org.openmetadata.service.search.opensearch.OpenSearchEmbeddingMappings;
import org.openmetadata.service.search.scripts.SoftDeleteScript;
import org.openmetadata.service.search.security.ContextMemorySearchEvidence;
import org.openmetadata.service.search.security.FieldVisibility;
import org.openmetadata.service.search.security.NonNestedOwnerIndexes;
import org.openmetadata.service.search.vector.ChildChunkAccessRefresh;
import org.openmetadata.service.search.vector.ElasticSearchVectorService;
import org.openmetadata.service.search.vector.OpenSearchVectorService;
import org.openmetadata.service.search.vector.VectorDocBuilder;
import org.openmetadata.service.search.vector.VectorEmbeddingHandler;
import org.openmetadata.service.search.vector.VectorIndexService;
import org.openmetadata.service.search.vector.VectorSearchQueryBuilder;
import org.openmetadata.service.search.vector.client.BedrockEmbeddingClient;
import org.openmetadata.service.search.vector.client.DjlEmbeddingClient;
import org.openmetadata.service.search.vector.client.EmbeddingClient;
import org.openmetadata.service.search.vector.client.GoogleEmbeddingClient;
import org.openmetadata.service.search.vector.client.OpenAIEmbeddingClient;
import org.openmetadata.service.search.vector.client.VertexAIEmbeddingClient;
import org.openmetadata.service.search.vector.utils.EmbeddedEntityTypes;
import org.openmetadata.service.security.listaccess.AccessScope;
import org.openmetadata.service.security.listaccess.AccessScope.SystemReason;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.seeding.SeedDataGate;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.workflows.searchIndex.ReindexingUtil;

@Slf4j
public class SearchRepository {

  private static final int MAPPED_FIELD_CACHE_MAX_SIZE = 256;
  private static final Duration MAPPED_FIELD_CACHE_TTL = Duration.ofMinutes(1);
  private static final int NON_NESTED_OWNER_CACHE_MAX_SIZE = 100;
  private static final Duration NON_NESTED_OWNER_CACHE_TTL = Duration.ofSeconds(30);
  private static final ContextMemorySearchEvidence MEMORY_EVIDENCE =
      new ContextMemorySearchEvidence(Entity::getAuthorizer);

  private volatile SearchClient searchClient;
  private volatile GatewayBinding gatewayBinding;

  private record GatewayBinding(SearchClient client, SearchGateway gateway) {}

  // Reads each background inherited-field propagation's status through whichever client is current.
  private final InheritedFieldPropagationCheck propagationCheck =
      new InheritedFieldPropagationCheck(
          taskId -> searchClient.childUpdateStatus(taskId), SearchRepository::lastChangeOf);
  // Vector chunks keep their own copy of the access fields, which the update-by-query above does
  // not reach; the children's chunks are rewritten from the entities instead.
  private final ChildChunkAccessRefresh childChunkAccess =
      ChildChunkAccessRefresh.forServer(this::vectorServiceForChunkRefresh);
  // Rewrites the owners and domains of a parent's descendants from the catalog, off the request
  // thread (ADR:2026-12-16-inherited-owners-and-domains-in-search-follow-the-nearest-source).
  private final InheritedReferenceReconciler inheritedReferences =
      InheritedReferenceReconciler.forServer(this::reconcileInheritedReferences);
  // The lookup of the repository of an entity type that the inherited reference work reads the
  // catalog through; one provider for the reconcile, the moved assets and the list propagation.
  private final Function<String, EntityRepository<?>> inheritedReferenceRepositories;
  private final InheritedReferenceListPropagation inheritedReferenceLists;
  private final Cache<String, Boolean> mappedFieldCache =
      Caffeine.newBuilder()
          .maximumSize(MAPPED_FIELD_CACHE_MAX_SIZE)
          .expireAfterWrite(MAPPED_FIELD_CACHE_TTL)
          .build();
  // The snapshot template maps owners as nested, so an index with another owners type appears only
  // through an operator action on the cluster (a restore, or an index created with its own
  // mapping); such an index counts from the next lookup, at most this expiry later. The expiry
  // also lets an index deleted by retention stop counting.
  private final Cache<String, NonNestedOwnerIndexes.Found> nonNestedOwnerIndexCache =
      Caffeine.newBuilder()
          .maximumSize(NON_NESTED_OWNER_CACHE_MAX_SIZE)
          .expireAfterWrite(NON_NESTED_OWNER_CACHE_TTL)
          .build();

  /**
   * Upper bound on parent ids packed into a single inherited-domain child-propagation terms query,
   * kept well under Elasticsearch's default {@code index.max_terms_count} (65536). A normal move
   * carries far fewer and stays one update-by-query.
   */
  private static final int MAX_PARENT_IDS_PER_TERMS_QUERY = 1024;

  private static final Set<String> INHERITING_REVIEWERS_PARENTS =
      Set.of(Entity.GLOSSARY, Entity.GLOSSARY_TERM);

  private static final int REFERENCE_REINDEX_BATCH_SIZE = 100;
  private static final String REMOVE_STALE_MEMORY_VECTOR_FIELDS_SCRIPT =
      """
      if (!params.preserveCurrent || ctx._source.fingerprint != params.fingerprint) {
        for (field in params.fieldsToRemove) {
          ctx._source.remove(field);
        }
      }
      """;
  // Bounds one custom-property cleanup request; more holders are split across requests.
  private static final int MAX_HOLDER_IDS_PER_CLEANUP_REQUEST = 10_000;

  /**
   * What the engine answers for a missing index it was told to ignore, plus an empty {@code
   * aggregations} object, because the UI quick filters read {@code aggregations[key]} unguarded.
   */
  private static final String EMPTY_SEARCH_RESPONSE =
      """
      {"took":0,"timed_out":false,\
      "_shards":{"total":0,"successful":0,"skipped":0,"failed":0},\
      "hits":{"total":{"value":0,"relation":"eq"},"max_score":null,"hits":[]},\
      "aggregations":{}}""";

  /**
   * When a search-write deferral scope is open on the calling thread, the rename/move/domain-change
   * cascade ES mutations ({@link #updateEntityIndex}, {@link #updateEntity(EntityReference)}, the
   * {@code update*ByFqnPrefix} / {@code updateAssetDomains*} bulk rewrites, plus the direct {@code
   * getSearchClient().*} cascade calls routed through {@link #deferIfFlushScopeActive}) capture their
   * blocking Elasticsearch round trip here instead of issuing it inline. The create/update flush
   * opens a scope before its DB transaction so NO Elasticsearch call runs while a pooled DB
   * connection is held, then drains the captured closures after commit. A deadlock replay re-runs the
   * flush body, so the scope is reset per attempt and the closures are drained exactly once after the
   * final successful commit. {@code null} means "no scope active" and the mutation executes inline —
   * every non-flush caller (reindex apps, the post-commit search-index handler, lineage jobs) is
   * unaffected.
   */
  private static final ThreadLocal<List<DeferredSearchWrite>> DEFERRED_SEARCH_WRITES =
      new ThreadLocal<>();

  /**
   * A captured search-index mutation plus the locator of the entity whose document it rewrites. When
   * a post-commit drain fails the round trip, {@code entityId}/{@code entityFqn}/{@code entityType}
   * are enqueued to the durable, entity-keyed {@link SearchIndexRetryQueue} so the document is
   * rebuilt from the committed source-of-truth DB rows on retry instead of silently losing the
   * cascade rewrite. A {@code null} locator means the mutation already self-enqueues on failure (the
   * {@code SearchRepository.update*} methods wrap their own try/catch), so the drain only logs.
   */
  public record DeferredSearchWrite(
      Runnable esWrite, String operation, String entityId, String entityFqn, String entityType) {
    public void run() {
      esWrite.run();
    }
  }

  public record ScriptedPartialUpdate(
      String script, Map<String, Object> parameters, boolean scriptedUpsert) {
    public ScriptedPartialUpdate(String script, Map<String, Object> parameters) {
      this(script, parameters, false);
    }

    /**
     * Converts null document fields into explicit removals for the relationship-preserving
     * scripted-upsert contract. Omitting a null parameter leaves the old value untouched in the
     * existing search document.
     */
    public Map<String, Object> parametersForIndexing() {
      if (!scriptedUpsert || parameters.values().stream().noneMatch(Objects::isNull)) {
        return parameters;
      }

      Map<String, Object> normalizedParameters = new LinkedHashMap<>();
      Set<String> fieldsToRemove = new TreeSet<>();
      Object configuredRemovals = parameters.get("fieldsToRemove");
      if (configuredRemovals instanceof Iterable<?> removals) {
        for (Object field : removals) {
          if (field != null) {
            fieldsToRemove.add(field.toString());
          }
        }
      }
      parameters.forEach(
          (field, value) -> {
            if ("fieldsToRemove".equals(field)) {
              return;
            }
            if (value == null) {
              fieldsToRemove.add(field);
            } else {
              normalizedParameters.put(field, value);
            }
          });
      if (!fieldsToRemove.isEmpty()) {
        normalizedParameters.put("fieldsToRemove", List.copyOf(fieldsToRemove));
      }
      return normalizedParameters;
    }
  }

  private record RelationshipRevisionSpec(
      String relationshipField,
      String revisionField,
      String replacementScript,
      String documentUpdateScript) {}

  private static RelationshipRevisionSpec relationshipRevisionSpec(
      String relationshipField, String revisionField) {
    String replacementScript =
        """
        if (ctx._source.%2$s == null || params.%2$s >= ctx._source.%2$s) {
          ctx._source.%1$s = params.%1$s;
          ctx._source.%2$s = params.%2$s;
        }
        """
            .formatted(relationshipField, revisionField);
    String documentUpdateScript =
        """
        def preserveRelationship = ctx._source.containsKey('%1$s') || ctx._source.containsKey('%2$s');
        for (k in params.keySet()) {
          if (k != 'fieldsToRemove' && (!preserveRelationship || (k != '%1$s' && k != '%2$s'))) {
            ctx._source.put(k, params.get(k));
          }
        }
        if (params.containsKey('fieldsToRemove')) {
          for (field in params.fieldsToRemove) {
            if (!preserveRelationship || (field != '%1$s' && field != '%2$s')) {
              ctx._source.remove(field);
            }
          }
        }
        """
            .formatted(relationshipField, revisionField);
    return new RelationshipRevisionSpec(
        relationshipField, revisionField, replacementScript, documentUpdateScript);
  }

  private static RelationshipRevisionSpec relationshipRevisionSpec(EntityInterface<?> entity) {
    final EntityReference reference = entity == null ? null : entity.getEntityReference();
    return relationshipRevisionSpec(entity, reference == null ? null : reference.getType());
  }

  private static RelationshipRevisionSpec relationshipRevisionSpec(
      EntityInterface<?> entity, String entityType) {
    RelationshipRevisionSpec spec = null;
    if (Entity.TEST_CASE.equals(entityType)) {
      spec = TEST_CASE_RELATIONSHIP_REVISION;
    } else if (Entity.TEST_SUITE.equals(entityType)
        && entity instanceof TestSuite testSuite
        && Boolean.FALSE.equals(testSuite.getBasic())) {
      spec = TEST_SUITE_RELATIONSHIP_REVISION;
    }
    return spec;
  }

  public static void applyRelationshipRevision(
      EntityInterface<?> entity, Map<String, Object> document, Long relationshipRevision) {
    if (relationshipRevision == null) {
      return;
    }
    RelationshipRevisionSpec revisionSpec = relationshipRevisionSpec(entity);
    if (revisionSpec == null) {
      throw new IllegalArgumentException(
          "Relationship revisions can only update test cases and logical test suites");
    }
    document.put(revisionSpec.revisionField(), relationshipRevision);
  }

  /**
   * Open a search-write deferral scope on the current thread. While open, the cascade ES mutations
   * enqueue their work instead of running it inline. Returns {@code true} if this call opened the
   * scope (caller owns draining/closing it), {@code false} if a scope was already open (nested call —
   * the outer owner stays responsible). Pair a {@code true} result with a {@code finally} that calls
   * {@link #drainSearchWriteDeferred()} after commit and {@link #clearSearchWriteDeferred()} on
   * failure.
   */
  public static boolean beginSearchWriteDeferral() {
    boolean opened = DEFERRED_SEARCH_WRITES.get() == null;
    if (opened) {
      DEFERRED_SEARCH_WRITES.set(new ArrayList<>());
    }
    return opened;
  }

  /**
   * Number of closures captured in the currently-open scope, or {@code 0} when no scope is open. A
   * nested (non-owning) caller records this before contributing so it can {@link
   * #rollbackSearchWriteToCheckpoint(int)} its own contributions on a deadlock replay without
   * disturbing closures the outer owner captured.
   */
  public static int searchWriteCheckpoint() {
    List<DeferredSearchWrite> deferred = DEFERRED_SEARCH_WRITES.get();
    return deferred == null ? 0 : deferred.size();
  }

  /** Drop every closure captured after {@code checkpoint} so a retried nested flush re-captures cleanly. */
  public static void rollbackSearchWriteToCheckpoint(int checkpoint) {
    List<DeferredSearchWrite> deferred = DEFERRED_SEARCH_WRITES.get();
    if (deferred != null) {
      while (deferred.size() > checkpoint) {
        deferred.removeLast();
      }
    }
  }

  /** Return the closures captured since {@link #beginSearchWriteDeferral} and close the scope. */
  public static List<DeferredSearchWrite> drainSearchWriteDeferred() {
    List<DeferredSearchWrite> deferred = DEFERRED_SEARCH_WRITES.get();
    DEFERRED_SEARCH_WRITES.remove();
    return deferred == null ? List.of() : deferred;
  }

  /** Discard captured closures and close the scope without running them (failed transaction). */
  public static void clearSearchWriteDeferred() {
    DEFERRED_SEARCH_WRITES.remove();
  }

  /** {@code true} while a flush has opened a search-write deferral scope on the current thread. */
  public static boolean isSearchWriteDeferralActive() {
    return DEFERRED_SEARCH_WRITES.get() != null;
  }

  private static boolean deferSearchWrite(DeferredSearchWrite write) {
    List<DeferredSearchWrite> deferred = DEFERRED_SEARCH_WRITES.get();
    boolean captured = deferred != null;
    if (captured) {
      deferred.add(write);
    }
    return captured;
  }

  /**
   * Capture {@code esWrite} for post-commit execution when a flush deferral scope is open on this
   * thread; otherwise run it inline. The locator is used to enqueue the entity to the durable
   * search-index retry outbox if the deferred round trip later fails. Use this for the direct {@code
   * getSearchClient().*} cascade rewrites that bypass the {@code SearchRepository.update*} methods
   * (glossary-term / classification / container FQN-prefix updates) so they too never run inside the
   * transaction handle.
   */
  public void deferIfFlushScopeActive(
      Runnable esWrite, String operation, String entityId, String entityFqn, String entityType) {
    deferOrRunSearchWrite(esWrite, operation, entityId, entityFqn, entityType);
  }

  /**
   * Static variant of {@link #deferIfFlushScopeActive} for call sites that have no {@code
   * SearchRepository} instance in scope (e.g. the static {@code
   * EntityRepository.invalidateCacheForTaggedEntities} ES-search loop). The {@code entityId}/{@code
   * entityFqn} locator drives durable retry on a failed post-commit drain.
   */
  public static void deferOrRunSearchWrite(
      Runnable esWrite, String operation, String entityId, String entityFqn, String entityType) {
    if (!deferSearchWrite(
        new DeferredSearchWrite(esWrite, operation, entityId, entityFqn, entityType))) {
      // No flush deferral scope is open (a non-flush cascade rewrite): run it synchronously inline
      // on the request thread so the rewrite is read-your-write visible when the request returns.
      esWrite.run();
    }
  }

  @Getter private Map<String, IndexMapping> entityIndexMap;
  private Map<String, IndexMapping> aliasIndexMap;
  private Set<String> knownIndexNames = Set.of();

  /**
   * Staged index names being populated by an in-flight reindex, keyed by the canonical index name
   * the alias normally points at (e.g. {@code openmetadata_table_search_index}). While an entry
   * is present, every live write that resolves through {@link #getWriteIndexName(IndexMapping)}
   * targets the staged index directly — so the writes survive the final alias swap that would
   * otherwise promote a pre-snapshot index and drop the old one that held them.
   *
   * <p>Keying by canonical index name lets any write site route correctly even if it does not
   * have the entity type in scope (deletes by FQN prefix, script updates, child propagation, …).
   */
  private final Map<String, String> activeStagedIndices = new ConcurrentHashMap<>();

  /**
   * The staged indexes the running reindex records in its job, as last read by this server's
   * {@code StagedIndexRoutingRefresher}, keyed like {@link #activeStagedIndices}. Every server
   * writes to them, not only the one coordinating the run. A snapshot older than {@link
   * #CLUSTER_STAGED_TTL_MILLIS} is ignored, so a server that can no longer read the job stops
   * writing to indexes that may be gone. Bounded by the number of entity types.
   * ADR:2026-12-16-live-writes-reach-both-the-live-and-the-staged-index-on-every-server
   */
  private volatile ClusterStagedIndices clusterStagedIndices = ClusterStagedIndices.NONE;

  static final long CLUSTER_STAGED_TTL_MILLIS = 30_000;

  /**
   * Staged indexes this server unregistered after promoting or dropping them. The job still lists
   * them until the run ends, so without this the cluster-wide snapshot would send writes back to an
   * index that is now live under another name, or deleted. Bounded: a run has one per entity type.
   */
  private final Cache<String, Boolean> retiredStagedIndices =
      Caffeine.newBuilder().maximumSize(512).build();

  record ClusterStagedIndices(Map<String, String> byCanonical, long readAt) {
    static final ClusterStagedIndices NONE = new ClusterStagedIndices(Map.of(), 0);

    Map<String, String> current(long now) {
      return now - readAt <= CLUSTER_STAGED_TTL_MILLIS ? byCanonical : Map.of();
    }
  }

  private final String language;

  @Getter @Setter public SearchIndexFactory searchIndexFactory = new SearchIndexFactory();

  // The service types whose children carry a `service.id`, so a service's domain change propagates
  // to them. A type missing here leaves its children searchable with no domain, which search RBAC
  // then shows to everyone — so LLM and MCP services belong here with the rest.
  private static final Set<String> SERVICE_ENTITY_SET =
      Set.of(
          Entity.DATABASE_SERVICE,
          Entity.DASHBOARD_SERVICE,
          Entity.MESSAGING_SERVICE,
          Entity.PIPELINE_SERVICE,
          Entity.MLMODEL_SERVICE,
          Entity.STORAGE_SERVICE,
          Entity.SEARCH_SERVICE,
          Entity.SECURITY_SERVICE,
          Entity.API_SERVICE,
          Entity.DRIVE_SERVICE,
          Entity.LLM_SERVICE,
          Entity.MCP_SERVICE);

  private static final Set<String> QUERY_DOMAIN_REINDEX_SOURCE_TYPES =
      Set.of(Entity.DATABASE_SERVICE, Entity.DATABASE, Entity.DATABASE_SCHEMA, Entity.TABLE);

  /** The reference lists in which other documents copy a user, team, domain or data product. */
  private static final Map<String, List<String>> REFERENCE_COPY_FIELDS =
      Map.of(
          Entity.USER,
              List.of(
                  FIELD_OWNERS,
                  FIELD_REVIEWERS,
                  FIELD_EXPERTS,
                  "editors",
                  "lastModifiedBy",
                  "users"),
          Entity.TEAM, List.of(FIELD_OWNERS, FIELD_REVIEWERS, "teams", "parents"),
          Entity.DOMAIN, List.of(FIELD_DOMAINS, "parent"),
          Entity.DATA_PRODUCT, List.of(FIELD_DATA_PRODUCTS));

  private final List<String> propagateFields = List.of(Entity.FIELD_TAGS);

  /**
   * Fields currently supported by {@link #getScriptWithParams(EntityInterface, Map, ChangeDescription)}.
   *
   * <p>When a non-versioned update touches any other field, we must fall back to full document
   * indexing to avoid stale search documents.
   */
  private static final Set<String> PARTIAL_SCRIPT_SUPPORTED_FIELDS =
      Set.of(
          FIELD_DESCRIPTION,
          FIELD_FOLLOWERS,
          FIELD_USAGE_SUMMARY,
          "extension",
          "queryUsedIn",
          "votes",
          "pipelineStatus");

  // The table's update of its column documents that retries on a version conflict runs again over
  // every document the query still matches, so it leaves a document alone whose updatedAt is newer
  // than the table state it carries, as a newer write of the same table put there in between.
  private static final String NEWER_COLUMN_DOCUMENT_KEPT_UPDATE_SCRIPT =
      """
      if (params.updatedAt != null && ctx._source.updatedAt != null
          && ctx._source.updatedAt > params.updatedAt) {
        ctx.op = 'noop';
      } else {
      """
          + DEFAULT_UPDATE_SCRIPT
          + "}";

  /**
   * A follow or unfollow changes the document's follower set, not its list: a repeated follow adds
   * nothing, and follows by different users commute, because each write applies only its own
   * follower to the document as it stands when the write lands. Writing the entity's whole list
   * instead would let two concurrent follows, each reading only its own uncommitted row, drop one
   * another's follower.
   */
  private static final String FOLLOWERS_UPDATE_SCRIPT =
      "if (ctx._source.followers == null) { ctx._source.followers = []; }"
          + "ctx._source.followers.removeAll(params.removedFollowers);"
          + "for (def follower : params.addedFollowers) {"
          + " if (!ctx._source.followers.contains(follower)) { ctx._source.followers.add(follower); } }";

  private static final String TESTS = "tests";
  private static final String PROPAGATE_INHERITED_DOMAINS = "propagateInheritedDomainsToChildren";
  private static final String RECONCILE_MOVED_ASSETS = "reconcileMovedAssets";
  private static final String TEST_SUITES_REVISION = "testSuitesRevision";
  private static final String TESTS_REVISION = "testsRevision";
  private static final RelationshipRevisionSpec TEST_CASE_RELATIONSHIP_REVISION =
      relationshipRevisionSpec(TEST_SUITES, TEST_SUITES_REVISION);
  private static final RelationshipRevisionSpec TEST_SUITE_RELATIONSHIP_REVISION =
      relationshipRevisionSpec(TESTS, TESTS_REVISION);

  @Getter private final ElasticSearchConfiguration searchConfiguration;
  @Getter private final int maxDBConnections;

  @Getter private final String clusterAlias;

  @Getter
  public final List<String> dataInsightReports =
      List.of(
          ENTITY_REPORT_DATA,
          WEB_ANALYTIC_ENTITY_VIEW_REPORT_DATA,
          WEB_ANALYTIC_USER_ACTIVITY_REPORT_DATA,
          RAW_COST_ANALYSIS_REPORT_DATA,
          AGGREGATED_COST_ANALYSIS_REPORT_DATA);

  public static final String ELASTIC_SEARCH_EXTENSION = "service.eventPublisher";

  protected NLQService nlqService;

  @Getter private EmbeddingClient embeddingClient;
  @Getter private VectorIndexService vectorIndexService;
  @Getter private VectorEmbeddingHandler vectorEmbeddingHandler;
  @Getter private volatile String vectorServiceInitError;
  private volatile boolean vectorServiceInitialized = false;

  public SearchRepository(ElasticSearchConfiguration config, int maxDBConnections) {
    this(config, maxDBConnections, Entity::getEntityRepository);
  }

  /**
   * @param inheritedReferenceRepositories the repository of an entity type, through which the
   *     reconcile of inherited owners and domains and the moves of assets between domains read the
   *     catalog
   */
  public SearchRepository(
      final ElasticSearchConfiguration config,
      final int maxDBConnections,
      final Function<String, EntityRepository<?>> inheritedReferenceRepositories) {
    this.inheritedReferenceRepositories = inheritedReferenceRepositories;
    this.inheritedReferenceLists =
        new InheritedReferenceListPropagation(this, inheritedReferenceRepositories);
    this.maxDBConnections = maxDBConnections;
    searchConfiguration = config;
    searchClient = buildSearchClient(searchConfiguration);
    searchIndexFactory = buildIndexFactory();
    language =
        searchConfiguration != null && searchConfiguration.getSearchIndexMappingLanguage() != null
            ? searchConfiguration.getSearchIndexMappingLanguage().value()
            : "en";
    clusterAlias = searchConfiguration != null ? searchConfiguration.getClusterAlias() : "";
    loadIndexMappings();
    registerSearchIndexHandler();
  }

  /**
   * Register the SearchIndexHandler as the primary handler for search indexing operations.
   * This handler will handle the actual search indexing when entities are created/updated/deleted.
   */
  private void registerSearchIndexHandler() {
    try {
      EntityLifecycleEventDispatcher dispatcher = EntityLifecycleEventDispatcher.getInstance();
      SearchIndexHandler searchHandler = new SearchIndexHandler(this);
      // Displace any stale handler bound to a previous SearchRepository instance. Test suites and
      // app bootstrap construct SearchRepository more than once and replace the singleton via
      // Entity.setSearchRepository(...); without this the dispatcher keeps delivering events to
      // the first instance and state maintained on the current instance (e.g. activeStagedIndices
      // used for reindex write-routing) is never consulted. Replace rather than unregister then
      // register, so no concurrent entity write can slip through an unhandled window.
      dispatcher.replaceHandler(searchHandler);
      LOG.info("Successfully registered SearchIndexHandler for entity lifecycle events");
    } catch (Exception e) {
      LOG.error("Failed to register SearchIndexHandler", e);
    }
  }

  public SearchClient getSearchClient() {
    if (searchClient == null) {
      synchronized (SearchRepository.class) {
        if (searchClient == null) {
          searchClient = buildSearchClient(searchConfiguration);
        }
      }
    }
    return searchClient;
  }

  private void loadIndexMappings() {
    IndexMappingLoader mappingLoader = IndexMappingLoader.getInstance();
    entityIndexMap = mappingLoader.getIndexMapping();
    aliasIndexMap = buildAliasIndexMap(entityIndexMap);
    knownIndexNames = SearchIndexUtils.knownIndexNames(entityIndexMap);
  }

  private static Map<String, IndexMapping> buildAliasIndexMap(
      Map<String, IndexMapping> mappingsByKey) {
    Map<String, IndexMapping> mappingsByAlias = new HashMap<>();
    if (mappingsByKey != null) {
      for (IndexMapping mapping : mappingsByKey.values()) {
        String alias = mapping.getAlias(null);
        if (alias != null && !mappingsByKey.containsKey(alias)) {
          mappingsByAlias.putIfAbsent(alias, mapping);
        }
      }
    }
    return mappingsByAlias;
  }

  public SearchClient buildSearchClient(ElasticSearchConfiguration config) {
    SearchClient sc;

    // Initialize NLQ service first
    initializeNLQService(config);

    if (config != null
        && config.getSearchType() == ElasticSearchConfiguration.SearchType.OPENSEARCH) {
      sc = new OpenSearchClient(config, nlqService);
    } else {
      sc = new ElasticSearchClient(config, nlqService);
    }
    return sc;
  }

  public SearchIndexFactory buildIndexFactory() {
    return new SearchIndexFactory();
  }

  public ElasticSearchConfiguration.SearchType getSearchType() {
    return searchClient.getSearchType();
  }

  public void createIndexes() {
    RecreateIndexHandler recreateIndexHandler = this.createReindexHandler();
    ReindexContext context = recreateIndexHandler.reCreateIndexes(managedIndexMappings().keySet());
    if (context != null) {
      for (String entityType : context.getEntities()) {
        try {
          recreateIndexHandler.finalizeReindex(entityReindexContext(context, entityType), true);
        } catch (Exception ex) {
          LOG.error("Failed to recreate index for entity {}", entityType, ex);
        }
      }
    }
  }

  /** What promoting the index a recreate staged for {@code entityType} needs to know. */
  public static EntityReindexContext entityReindexContext(
      ReindexContext context, String entityType) {
    return EntityReindexContext.builder()
        .entityType(entityType)
        .originalIndex(context.getOriginalIndex(entityType).orElse(null))
        .canonicalIndex(context.getCanonicalIndex(entityType).orElse(null))
        .activeIndex(context.getOriginalIndex(entityType).orElse(null))
        .stagedIndex(context.getStagedIndex(entityType).orElse(null))
        .stagedChunkIndex(context.getStagedChunkIndex().orElse(null))
        .canonicalAliases(context.getCanonicalAlias(entityType).orElse(null))
        .existingAliases(context.getExistingAliases(entityType))
        .parentAliases(new HashSet<>(listOrEmpty(context.getParentAliases(entityType))))
        .build();
  }

  public void updateIndexes() {
    for (Map.Entry<String, IndexMapping> entry : managedIndexMappings().entrySet()) {
      updateIndex(entry.getValue());
    }
  }

  /**
   * The index mappings whose indexes should exist: every mapping, minus the column index while
   * column indexing is turned off, so startup and CLI index creation don't bring it back.
   */
  private Map<String, IndexMapping> managedIndexMappings() {
    if (isColumnIndexingEnabled()) {
      return entityIndexMap;
    }
    Map<String, IndexMapping> mappings = new HashMap<>(entityIndexMap);
    mappings.remove(Entity.TABLE_COLUMN);
    return mappings;
  }

  public int createMissingIndexes() {
    LOG.info("Checking for missing search indexes...");
    Map<String, IndexMapping> mappings = managedIndexMappings();
    int parallelism = SeedDataGate.getInstance().getSearchInitParallelism();
    int created;
    if (parallelism == 1) {
      created = (int) mappings.entrySet().stream().filter(this::createMissingIndex).count();
    } else {
      created = createMissingIndexesInParallel(mappings, parallelism);
    }
    if (created > 0) {
      LOG.info(
          "Created {} missing indexes out of {} total entity types",
          created,
          entityIndexMap.size());
    } else {
      LOG.info("All {} indexes already exist", entityIndexMap.size());
    }
    return created;
  }

  private int createMissingIndexesInParallel(Map<String, IndexMapping> mappings, int parallelism) {
    List<Callable<Boolean>> tasks =
        mappings.entrySet().stream()
            .<Callable<Boolean>>map(entry -> () -> createMissingIndex(entry))
            .toList();
    try (ExecutorService executor =
        Executors.newFixedThreadPool(
            parallelism, Thread.ofPlatform().name("search-init-", 0).factory())) {
      int created = 0;
      for (Future<Boolean> result : executor.invokeAll(tasks)) {
        try {
          if (result.get()) {
            created++;
          }
        } catch (ExecutionException exception) {
          LOG.warn("Search index initialization task failed", exception.getCause());
        }
      }
      return created;
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      LOG.warn("Search index initialization was interrupted", exception);
      return 0;
    }
  }

  private boolean createMissingIndex(Map.Entry<String, IndexMapping> entry) {
    try {
      if (indexExists(entry.getValue())) {
        reconcileAliases(entry.getValue());
        return false;
      }
      createIndex(entry.getValue());
      if (indexExists(entry.getValue())) {
        LOG.info("Created missing index for entity type: {}", entry.getKey());
        return true;
      }
      LOG.warn("Missing index for {} was not created", entry.getKey());
    } catch (Exception exception) {
      LOG.warn("Failed to create missing index for {}: {}", entry.getKey(), exception.getMessage());
    }
    return false;
  }

  /**
   * Attaches the Data Insights aliases declared in indexMapping.json to an index that already
   * exists. Only DI aliases are reconciled here (not parent/short aliases, which the reindex
   * machinery owns) so startup side effects stay scoped to the newly introduced aliases. Alias
   * adds are idempotent, so this is a no-op when the index already carries them. Without it, a DI
   * alias introduced in a newer release would never attach to an upgraded cluster, since
   * createIndex only creates aliases for indices it creates.
   */
  private void reconcileAliases(IndexMapping indexMapping) {
    List<String> dataInsightAliases = indexMapping.getDataInsightAliases(clusterAlias);
    if (nullOrEmpty(dataInsightAliases)) {
      return;
    }
    try {
      searchClient.addIndexAlias(indexMapping, dataInsightAliases.toArray(new String[0]));
    } catch (Exception e) {
      LOG.warn(
          "Failed to reconcile Data Insights aliases for index {}: {}",
          indexMapping.getIndexName(clusterAlias),
          e.getMessage());
    }
  }

  public void createOrUpdateIndexTemplates() {
    createOrUpdateIndexTemplates(1, true);
  }

  public void createOrUpdateIndexTemplates(int createdIndexCount) {
    createOrUpdateIndexTemplates(createdIndexCount, false);
  }

  private void createOrUpdateIndexTemplates(int createdIndexCount, boolean force) {
    IndexTemplateBuildResult buildResult = buildIndexTemplateDefinitions();
    Map<String, IndexTemplateDefinition> templates = buildResult.templates();
    String fingerprint =
        SeedDataGate.fingerprint(
            templates.entrySet().stream()
                .collect(
                    Collectors.toMap(
                        Map.Entry::getKey,
                        entry -> entry.getValue().mappingContent(),
                        (left, right) -> left,
                        TreeMap::new)));
    if (!force
        && buildResult.failures() == 0
        && !SeedDataGate.getInstance()
            .shouldUpdateSearchTemplates(fingerprint, createdIndexCount)) {
      if (indexTemplatesMatch(templates)) {
        LOG.info(
            "Index template fingerprint markers match; skipping {} template updates",
            templates.size());
        SeedDataGate.getInstance().recordSearchTemplateFingerprint(fingerprint);
        return;
      }
      LOG.info("Index template drift detected in the search cluster; rebuilding templates");
    }

    LOG.info("Creating/updating index templates for all entities...");
    int success = 0;
    int failed = buildResult.failures();
    int skipped = entityIndexMap.size() - templates.size() - failed;
    for (Map.Entry<String, IndexTemplateDefinition> entry : templates.entrySet()) {
      try {
        IndexTemplateDefinition template = entry.getValue();
        searchClient.createOrUpdateIndexTemplate(
            entry.getKey(), template.indexPattern(), template.mappingContent());
        success++;
      } catch (Exception exception) {
        failed++;
        LOG.warn("Failed to create index template for {}", entry.getKey(), exception);
      }
    }
    if (failed == 0) {
      SeedDataGate.getInstance().recordSearchTemplateFingerprint(fingerprint);
    } else {
      SeedDataGate.getInstance().recordSearchTemplateFailure();
    }
    LOG.info(
        "Index templates creation completed. Success: {}, Failed: {}, Skipped: {}, Total: {}",
        success,
        failed,
        skipped,
        entityIndexMap.size());
  }

  private IndexTemplateBuildResult buildIndexTemplateDefinitions() {
    Map<String, IndexTemplateDefinition> templates = new LinkedHashMap<>();
    int failures = 0;
    for (Map.Entry<String, IndexMapping> entry : entityIndexMap.entrySet()) {
      String indexName;
      String mappingContent;
      try {
        IndexMapping indexMapping = entry.getValue();
        indexName = indexMapping.getIndexName(clusterAlias);
        mappingContent = readIndexMapping(indexMapping);
      } catch (Exception exception) {
        failures++;
        LOG.warn("Failed to read index template for {}", entry.getKey(), exception);
        continue;
      }
      if (mappingContent == null) {
        failures++;
        LOG.warn("No mapping content found for entity type: {}", entry.getKey());
        continue;
      }
      try {
        mappingContent = enrichForElasticsearch(mappingContent);
        templates.put(
            "om_" + indexName, new IndexTemplateDefinition(indexName + "*", mappingContent));
      } catch (IllegalStateException exception) {
        // Embedding dimension mismatch (or similar misconfiguration). Surface immediately so
        // startup/reindex fails loudly and operators must reindex — silencing this would let
        // a broken vector setup keep running with mismatched dims.
        throw exception;
      } catch (Exception exception) {
        failures++;
        LOG.warn("Failed to enrich index template for {}", entry.getKey(), exception);
      }
    }
    return new IndexTemplateBuildResult(templates, failures);
  }

  private record IndexTemplateBuildResult(
      Map<String, IndexTemplateDefinition> templates, int failures) {}

  private record IndexTemplateDefinition(String indexPattern, String mappingContent) {}

  private boolean indexTemplatesMatch(Map<String, IndexTemplateDefinition> templates) {
    try {
      Map<String, String> expectedFingerprints =
          templates.entrySet().stream()
              .collect(
                  Collectors.toMap(
                      Map.Entry::getKey,
                      entry ->
                          searchClient.indexTemplateFingerprint(
                              entry.getValue().indexPattern(), entry.getValue().mappingContent()),
                      (left, right) -> left,
                      TreeMap::new));
      Map<String, String> liveFingerprints =
          searchClient.getIndexTemplateFingerprints(indexTemplateNamePattern());
      return expectedFingerprints.entrySet().stream()
          .allMatch(
              expected ->
                  Objects.equals(liveFingerprints.get(expected.getKey()), expected.getValue()));
    } catch (Exception exception) {
      LOG.warn(
          "Unable to verify index template fingerprints; templates will be rebuilt: {}",
          exception.getMessage());
      return false;
    }
  }

  /**
   * Template-name wildcard for this deployment only. Template names are {@code om_} + the
   * cluster-alias-prefixed index name, so a bare {@code om_*} reads every co-tenant's templates on
   * a shared cluster — visible to a search role that is otherwise confined to its own prefix,
   * because index-template actions cannot be pattern-scoped by the security plugin.
   */
  private String indexTemplateNamePattern() {
    return nullOrEmpty(clusterAlias)
        ? "om_*"
        : "om_" + clusterAlias + IndexMapping.INDEX_NAME_SEPARATOR + "*";
  }

  public void createOrUpdateIndexTemplate(String entityType) throws IOException {
    IndexMapping indexMapping = entityIndexMap.get(entityType);
    if (indexMapping == null) {
      throw new IllegalArgumentException("No index mapping found for entity type: " + entityType);
    }
    String indexName = indexMapping.getIndexName(clusterAlias);
    String templateName = "om_" + indexName;
    String indexPattern = indexName + "*";
    String mappingContent = enrichForElasticsearch(readIndexMapping(indexMapping));
    if (mappingContent == null) {
      throw new IllegalArgumentException("No mapping content found for entity type: " + entityType);
    }
    searchClient.createOrUpdateIndexTemplate(templateName, indexPattern, mappingContent);
    LOG.info("Created/updated index template '{}' for entity type '{}'", templateName, entityType);
  }

  public void prepareForReindex() {
    initializeVectorSearchService();
  }

  public synchronized void initializeVectorSearchService() {
    if (vectorServiceInitialized) {
      return;
    }

    ElasticSearchConfiguration cfg = getSearchConfiguration();
    if (!isVectorEmbeddingEnabled()) {
      LOG.info("Vector embedding is not enabled, skipping initialization");
      return;
    }

    LLMConfiguration llmConfig = LlmConfigHolder.get();
    try {
      this.embeddingClient = createEmbeddingClient(llmConfig);

      if (cfg.getSearchType() == ElasticSearchConfiguration.SearchType.OPENSEARCH) {
        OpenSearchClient openSearch = (OpenSearchClient) getSearchClient();
        reconcileEmbeddingMappings().ifPresent(LOG::error);
        OpenSearchVectorService.init(openSearch.getNewClient(), embeddingClient);
        this.vectorIndexService = OpenSearchVectorService.getInstance();
      } else {
        var esClient = ((ElasticSearchClient) getSearchClient()).getNewClient();
        int knnMultiplier = resolveKnnNumCandidatesMultiplier(cfg);
        ElasticSearchVectorService.init(esClient, embeddingClient, knnMultiplier);
        this.vectorIndexService = ElasticSearchVectorService.getInstance();
      }

      this.vectorEmbeddingHandler = new VectorEmbeddingHandler(vectorIndexService);

      vectorServiceInitialized = true;
      this.vectorServiceInitError = null;
      vectorIndexService.startChunkIndexCleanup();

      LOG.info(
          "Vector search service initialized with provider={}, dimension={}",
          resolveEmbeddingProvider(llmConfig),
          embeddingClient.getDimension());
    } catch (Exception e) {
      this.vectorServiceInitError = e.toString();
      LOG.error("Failed to initialize vector search service: {}", e.getMessage(), e);
    }
  }

  public Optional<String> reconcileEmbeddingMappings() {
    return reconcileEmbeddingMappings(this::embeddingMappingTargets);
  }

  void reconcileStagedEmbeddingMapping(String index) {
    reconcileEmbeddingMappings(() -> List.of(index))
        .ifPresent(
            error ->
                LOG.error(
                    "Continuing with staged index {} despite an embedding mapping problem: {}",
                    index,
                    error));
  }

  private Optional<String> reconcileEmbeddingMappings(Supplier<List<String>> targets) {
    Optional<String> error = Optional.empty();
    try {
      if (embeddingClient != null && getSearchClient() instanceof OpenSearchClient openSearch) {
        error =
            new OpenSearchEmbeddingMappings(
                    openSearch.getNewClient(), targets.get(), embeddingClient.getDimension())
                .reconcile();
      }
    } catch (RuntimeException failure) {
      LOG.warn("Could not prepare OpenSearch embedding mapping inspection", failure);
      error =
          Optional.of(
              "Could not inspect OpenSearch embedding mappings. Check the server logs and rerun Semantic Search validation.");
    }
    return error;
  }

  private List<String> embeddingMappingTargets() {
    return Stream.concat(
            managedIndexMappings().values().stream()
                .map(mapping -> mapping.getIndexName(clusterAlias)),
            activeStagedIndices.values().stream())
        .distinct()
        .sorted()
        .toList();
  }

  private static int resolveKnnNumCandidatesMultiplier(ElasticSearchConfiguration cfg) {
    NaturalLanguageSearchConfiguration nlCfg = cfg.getNaturalLanguageSearch();
    if (nlCfg != null
        && nlCfg.getKnnNumCandidatesMultiplier() != null
        && nlCfg.getKnnNumCandidatesMultiplier() >= 1) {
      return nlCfg.getKnnNumCandidatesMultiplier();
    }
    return VectorSearchQueryBuilder.DEFAULT_KNN_NUM_CANDIDATES_MULTIPLIER;
  }

  /** The weights of the keyword and the semantic leg of hybrid search. */
  public record HybridWeights(double keyword, double semantic) {}

  /**
   * The effective hybrid weights: search settings when present, else configuration, else 0.6 and
   * 0.4. Read on each call, so an admin's change applies to the next search.
   */
  public HybridWeights getHybridWeights() {
    NaturalLanguageSearchConfiguration nlConfig =
        Objects.requireNonNullElseGet(
            getSearchConfiguration().getNaturalLanguageSearch(),
            NaturalLanguageSearchConfiguration::new);
    double keywordWeight = nlConfig.getKeywordWeight() != null ? nlConfig.getKeywordWeight() : 0.6;
    double semanticWeight =
        nlConfig.getSemanticWeight() != null ? nlConfig.getSemanticWeight() : 0.4;
    GlobalSettings global = searchSettingsGlobals();
    if (global != null && global.getKeywordWeight() != null) {
      keywordWeight = global.getKeywordWeight();
    }
    if (global != null && global.getSemanticWeight() != null) {
      semanticWeight = global.getSemanticWeight();
    }
    return new HybridWeights(keywordWeight, semanticWeight);
  }

  private static GlobalSettings searchSettingsGlobals() {
    GlobalSettings global = null;
    try {
      SearchSettings settings =
          SettingsCache.getSetting(SettingsType.SEARCH_SETTINGS, SearchSettings.class);
      global = settings == null ? null : settings.getGlobalSettings();
    } catch (Exception e) {
      LOG.warn("Failed to load hybrid weights from Settings, using config defaults", e);
    }
    return global;
  }

  public IndexMapping getIndexMapping(String entityType) {
    return entityIndexMap.get(entityType);
  }

  /**
   * Entity types that have a search index registered for this deployment, sorted. The registry is
   * merged from the classpath at startup ({@code elasticsearch/indexMapping.json} plus
   * {@code elasticsearch/collate/indexMapping.json} when present), so Collate-only indexes are
   * included without the caller knowing which distribution it runs on.
   *
   * <p>This is the authoritative reindexing target list: {@code SearchIndexingApplication} expands
   * {@code "all"} from it and {@code GET /v1/search/entityTypes} serves it to the entity picker, so
   * the two cannot drift. While column indexing is turned off it leaves out {@code tableColumn}.
   */
  public Set<String> getIndexedEntityTypes() {
    return Collections.unmodifiableSet(new TreeSet<>(managedIndexMappings().keySet()));
  }

  /**
   * Register a staged index as the live-write target for {@code entityType} while a reindex
   * populates it. Must be paired with {@link #unregisterStagedIndex(String, String)} once the
   * alias swap is complete so writes go back through the canonical alias.
   */
  public void registerStagedIndex(String entityType, String stagedIndex) {
    if (entityType == null || stagedIndex == null) {
      return;
    }
    String canonical = canonicalIndexFor(entityType);
    if (canonical == null) {
      LOG.warn(
          "Cannot register staged index '{}' for entity '{}': no IndexMapping found",
          stagedIndex,
          entityType);
      return;
    }
    reconcileStagedEmbeddingMapping(stagedIndex);
    activeStagedIndices.put(canonical, stagedIndex);
    LOG.info(
        "Routing live writes for canonical index '{}' (entity '{}') to staged index '{}' until reindex promotes it",
        canonical,
        entityType,
        stagedIndex);
  }

  /** Clear the staged-index routing for {@code entityType} if it matches {@code stagedIndex}. */
  public void unregisterStagedIndex(String entityType, String stagedIndex) {
    if (entityType == null || stagedIndex == null) {
      return;
    }
    String canonical = canonicalIndexFor(entityType);
    if (canonical == null) {
      return;
    }
    retiredStagedIndices.put(stagedIndex, Boolean.TRUE);
    if (activeStagedIndices.remove(canonical, stagedIndex)) {
      LOG.info(
          "Cleared staged-index routing for canonical index '{}' (entity '{}', was '{}')",
          canonical,
          entityType,
          stagedIndex);
    }
  }

  /**
   * Replaces the cluster-wide staged indexes with those the running reindex job records, as
   * {@code entityType -> staged index}; an empty map when no reindex is running.
   */
  public void syncClusterStagedIndices(Map<String, String> stagedByEntityType) {
    Map<String, String> byCanonical = new HashMap<>();
    stagedByEntityType.forEach(
        (entityType, staged) -> {
          String canonical = canonicalIndexFor(entityType);
          if (canonical != null
              && staged != null
              && staged.startsWith(canonical + "_rebuild_")
              && retiredStagedIndices.getIfPresent(staged) == null) {
            byCanonical.put(canonical, staged);
          }
        });
    clusterStagedIndices =
        new ClusterStagedIndices(Map.copyOf(byCanonical), System.currentTimeMillis());
  }

  private String stagedIndexFor(String canonicalIndexName) {
    String staged = activeStagedIndices.get(canonicalIndexName);
    return staged != null
        ? staged
        : clusterStagedIndices.current(System.currentTimeMillis()).get(canonicalIndexName);
  }

  private Set<String> allStagedIndices() {
    Set<String> staged = new LinkedHashSet<>(activeStagedIndices.values());
    staged.addAll(clusterStagedIndices.current(System.currentTimeMillis()).values());
    return staged;
  }

  /**
   * Every index a live write to this entity's index must reach: the canonical index, and the
   * staged index a reindex is building for it, if any. Writing to both keeps search current while
   * a long reindex runs, and keeps the write if the staged index is then dropped rather than
   * promoted; a write to only one of them is lost from the other.
   */
  public List<String> getWriteIndexNames(IndexMapping indexMapping) {
    return indexMapping == null
        ? List.of()
        : writeIndexesFor(indexMapping.getIndexName(clusterAlias));
  }

  /** {@link #getWriteIndexNames(IndexMapping)} for a resolved canonical index name. */
  public List<String> writeIndexesFor(String canonicalIndexName) {
    List<String> targets = List.of();
    if (canonicalIndexName != null) {
      final String staged = stagedIndexFor(canonicalIndexName);
      targets = staged == null ? List.of(canonicalIndexName) : List.of(canonicalIndexName, staged);
    }
    return targets;
  }

  private String canonicalIndexFor(String entityType) {
    IndexMapping mapping = entityIndexMap.get(entityType);
    return mapping != null ? mapping.getIndexName(clusterAlias) : null;
  }

  /**
   * Centralized resolution of the index name a live write should target. Every write path that
   * ultimately calls {@link IndexMapping#getIndexName(String)} should route through this method
   * so it transparently picks up the staged index when a reindex is in flight. Returns the
   * canonical index name when nothing is staged.
   */
  public String getWriteIndexName(IndexMapping indexMapping) {
    if (indexMapping == null) {
      return null;
    }
    String canonical = indexMapping.getIndexName(clusterAlias);
    return routeToStagedIfActive(canonical);
  }

  /**
   * Centralized routing for writes that already hold a resolved canonical index name — i.e. the
   * value of {@link IndexMapping#getIndexName(String)}, NOT a short alias such as the result of
   * {@link IndexMapping#getAlias(String)} or any of the parent aliases. If a reindex has
   * registered a staged index for {@code canonicalIndexName}, returns the staged name; otherwise
   * returns {@code canonicalIndexName} unchanged. Pass non-canonical aliases through unchanged
   * since the routing map only knows about canonical names.
   */
  public String routeToStagedIfActive(String canonicalIndexName) {
    if (canonicalIndexName == null) {
      return null;
    }
    String staged = stagedIndexFor(canonicalIndexName);
    return staged != null ? staged : canonicalIndexName;
  }

  /**
   * @deprecated Use {@link #getWriteIndexName(IndexMapping)} directly. The {@code entityType}
   *     argument is ignored; the canonical name is resolved from the supplied {@code
   *     indexMapping}.
   */
  @Deprecated(forRemoval = true)
  public String resolveWriteIndex(String entityType, IndexMapping indexMapping) {
    return getWriteIndexName(indexMapping);
  }

  /**
   * Returns the index targets a write should fan out to so it survives an in-flight reindex.
   *
   * <ul>
   *   <li>When {@code aliasOrIndex} is a known canonical entity index name (i.e. matches the
   *       value of {@link IndexMapping#getIndexName(String)} for some registered entity), the
   *       result is the input plus the single staged index for that entity (if any). Avoids
   *       fanning out an entity-scoped update-by-query — e.g. {@code updateDomainFqnByPrefix}
   *       targeting only the domain index — onto unrelated staged indices.
   *   <li>When {@code aliasOrIndex} is a multi-entity alias such as {@code GLOBAL_SEARCH_ALIAS}
   *       or {@code DATA_ASSET_SEARCH_ALIAS}, the result is the input plus every currently
   *       staged index, since the original update can match documents whose owning entity
   *       type is being reindexed.
   * </ul>
   *
   * <p>Without this fan-out, update-by-query operations rooted on shared aliases would update
   * only the about-to-be-discarded active index and lose their effect on alias swap.
   */
  public List<String> getWriteFanoutTargets(String aliasOrIndex) {
    if (aliasOrIndex == null) {
      return new ArrayList<>(allStagedIndices());
    }
    List<String> targets = new ArrayList<>();
    targets.add(aliasOrIndex);
    if (isKnownCanonicalIndex(aliasOrIndex)) {
      String staged = stagedIndexFor(aliasOrIndex);
      if (staged != null) {
        targets.add(staged);
      }
    } else {
      targets.addAll(allStagedIndices());
    }
    return targets;
  }

  /**
   * The given aliases or indexes, and the staged indexes an update-by-query rooted on them must
   * also reach. A staged index carries no alias until it is promoted, so a query sent to an alias
   * alone misses it, and the documents it changed come back unchanged once the staged index is
   * served. Just the given names when no reindex is running.
   */
  private List<String> withStagedIndexes(Collection<String> aliasesOrIndexes) {
    final Set<String> targets = new LinkedHashSet<>();
    aliasesOrIndexes.forEach(name -> targets.addAll(getWriteFanoutTargets(name)));
    return List.copyOf(targets);
  }

  /**
   * Submits a child update to every target, and on failure queues the matched entity for a retry
   * instead of failing the caller, as the single-index update does.
   */
  private void updateChildrenOrRetryLater(
      List<String> targets,
      Pair<String, String> fieldAndValue,
      Pair<String, Map<String, Object>> updates) {
    try {
      searchClient.updateChildren(targets, fieldAndValue, updates);
    } catch (IOException | RuntimeException e) {
      SearchIndexRetryQueue.enqueue(
          null, fieldAndValue.getValue(), SearchIndexRetryQueue.failureReason("updateChildren", e));
      LOG.error("Failed to update children in {}", targets, e);
    }
  }

  private List<String> globalAliasAndStagedIndexes() {
    return withStagedIndexes(List.of(getIndexOrAliasName(GLOBAL_SEARCH_ALIAS)));
  }

  private boolean isKnownCanonicalIndex(String name) {
    if (entityIndexMap == null || name == null) {
      return false;
    }
    for (IndexMapping mapping : entityIndexMap.values()) {
      if (mapping != null && name.equals(mapping.getIndexName(clusterAlias))) {
        return true;
      }
    }
    return false;
  }

  /** @see SearchIndexUtils#getIndexOrAliasName(String, Map, Map, String) */
  public String getIndexOrAliasName(String name) {
    return SearchIndexUtils.getIndexOrAliasName(name, entityIndexMap, aliasIndexMap, clusterAlias);
  }

  /** Every index and alias name the server manages, without the cluster prefix. */
  public Set<String> getKnownIndexNames() {
    return knownIndexNames;
  }

  /** @see SearchIndexUtils#unknownIndexNames(String, Set, String) */
  public List<String> unknownIndexNames(String resolvedIndex) {
    return SearchIndexUtils.unknownIndexNames(resolvedIndex, knownIndexNames, clusterAlias);
  }

  /**
   * Leaves out the column index while column indexing is off, since the caller names each type's
   * index explicitly and one missing index fails the whole request.
   *
   * @see SearchIndexUtils#getEntityTypesForIndex(String, Map, Map, String)
   */
  public List<String> getEntityTypesForIndex(String index) {
    return SearchIndexUtils.getEntityTypesForIndex(
        index, managedIndexMappings(), aliasIndexMap, clusterAlias);
  }

  private static final String PIPELINE_RUN_INDEX = "pipelineStatus";
  private static final String TABLE_ID = "table.id";

  // A query cost record carries the query's SQL, so a deny rule on the query must reach its cost
  // records too; they are indexed separately, so search RBAC treats them as a child of the query.
  // A pipeline's runs are indexed separately too, with the pipeline's access fields copied on.
  private static final Map<String, Set<String>> RBAC_CHILD_TYPES =
      Map.of(
          Entity.TABLE, Set.of(Entity.TABLE_COLUMN),
          Entity.QUERY, Set.of(Entity.QUERY_COST_RECORD),
          Entity.PIPELINE, Set.of(PIPELINE_RUN_INDEX));

  public List<String> getChildIndexAliases(String entityType) {
    Set<String> rbacChildren = RBAC_CHILD_TYPES.getOrDefault(entityType, Set.of());
    List<String> aliases = new ArrayList<>();
    for (String childEntityType : rbacChildren) {
      IndexMapping childMapping = entityIndexMap.get(childEntityType);
      if (childMapping != null) {
        String alias = childMapping.getAlias(null);
        if (alias != null) {
          aliases.add(alias);
        }
      }
    }
    return aliases;
  }

  public String getIndexNameWithoutAlias(String fullIndexName) {
    if (clusterAlias != null
        && !clusterAlias.isEmpty()
        && fullIndexName.startsWith(clusterAlias + INDEX_NAME_SEPARATOR)) {
      return fullIndexName.substring((clusterAlias + INDEX_NAME_SEPARATOR).length());
    }
    return fullIndexName;
  }

  public boolean indexExists(IndexMapping indexMapping) {
    String indexName = indexMapping.getIndexName(clusterAlias);
    if (searchClient.indexExists(indexName)) {
      return true;
    }
    return !searchClient.getIndicesByAlias(indexName).isEmpty();
  }

  public void createIndex(IndexMapping indexMapping) {
    try {
      String indexName = indexMapping.getIndexName(clusterAlias);
      if (!indexExists(indexMapping)) {
        // Clean up any lingering alias with the same name
        Set<String> aliasTargets = searchClient.getIndicesByAlias(indexName);
        for (String target : aliasTargets) {
          searchClient.removeAliases(target, Set.of(indexName));
          searchClient.deleteIndex(target);
        }

        String indexMappingContent = readIndexMapping(indexMapping);
        searchClient.createIndex(indexMapping, indexMappingContent);
        searchClient.createAliases(indexMapping);
      }
    } catch (Exception e) {
      LOG.error(
          String.format(FAILED_TO_CREATE_INDEX_MESSAGE),
          indexMapping.getIndexName(clusterAlias),
          e);
    }
  }

  public void updateIndex(IndexMapping indexMapping) {
    try {
      String indexMappingContent = readIndexMapping(indexMapping);
      if (indexExists(indexMapping)) {
        searchClient.updateIndex(indexMapping, indexMappingContent);
      } else {
        searchClient.createIndex(indexMapping, indexMappingContent);
      }
      searchClient.createAliases(indexMapping);
    } catch (Exception e) {
      LOG.warn("Failed to Update Index for entity {}", indexMapping.getIndexName(clusterAlias), e);
    }
  }

  public void deleteIndex(IndexMapping indexMapping) {
    try {
      String indexName = indexMapping.getIndexName(clusterAlias);
      // After a recreate reindex the canonical name is an alias over the rebuilt index. The exists
      // check is true for aliases as well, and an index can't be deleted through its alias, so the
      // alias targets have to be resolved first.
      Set<String> aliasTargets = searchClient.getIndicesByAlias(indexName);
      if (!aliasTargets.isEmpty()) {
        for (String target : aliasTargets) {
          searchClient.removeAliases(target, Set.of(indexName));
          searchClient.deleteIndex(target);
        }
      } else if (searchClient.indexExists(indexName)) {
        searchClient.deleteIndex(indexMapping);
      }
    } catch (Exception e) {
      LOG.error(
          "Failed to Delete Index for entity {} due to ",
          indexMapping.getIndexName(clusterAlias),
          e);
    }
  }

  /**
   * The effective index mapping for an entity: the bundled classpath resource, field-safety hardened
   * on the fly by {@link SearchIndexSettings#harden} at index-creation time.
   */
  public String readIndexMapping(IndexMapping indexMapping) {
    String mapping = getHardenedResourceMapping(indexMapping);
    if (isVectorEmbeddingEnabled() && embeddingClient != null && mapping != null) {
      mapping = reformatVectorIndexWithDimension(mapping, embeddingClient.getDimension());
    }
    return mapping;
  }

  private String enrichForElasticsearch(String mappingContent) {
    if (getSearchType() != ElasticSearchConfiguration.SearchType.ELASTICSEARCH) {
      return mappingContent;
    }
    return nullOrEmpty(mappingContent)
        ? mappingContent
        : EsUtils.enrichIndexMappingForElasticsearch(mappingContent);
  }

  private String getHardenedResourceMapping(IndexMapping indexMapping) {
    String result = null;
    try (InputStream in =
        getClass()
            .getResourceAsStream(
                String.format(
                    indexMapping.getIndexMappingFile(), language.toLowerCase(Locale.ROOT)))) {
      if (in != null) {
        result =
            SearchIndexSettings.harden(
                LifeCycleIndexMapping.withDateTimestamps(new String(in.readAllBytes())),
                SearchFieldLimits.active());
      }
    } catch (Exception e) {
      LOG.error("Failed to read index Mapping file due to ", e);
    }
    return result;
  }

  /**
   * Create search index for an entity only (no lifecycle events).
   * This method is used by SearchIndexHandler.
   */
  public void createEntityIndex(EntityInterface<?> entity) {
    if (entity == null) {
      LOG.warn("Entity is null, cannot create index.");
      return;
    }

    if (refreshIfOntologyTerm(entity.getEntityReference())) {
      return;
    }

    if (!checkIfIndexingIsSupported(entity.getEntityReference().getType())) {
      LOG.debug(
          "Indexing is not supported for entity type: {}", entity.getEntityReference().getType());
      return;
    }

    if (!Entity.isSearchIndexable(entity)) {
      deleteEntityIndex(entity);
      return;
    }

    String entityId = entity.getId().toString();
    String entityType = entity.getEntityReference().getType();
    Timer.Sample searchSample = RequestLatencyContext.startSearchOperation();
    if (shouldSkipStreamingIndexing(
        entityType, entityId, entity.getFullyQualifiedName(), "createEntityIndex")) {
      return;
    }
    try {
      IndexMapping indexMapping = entityIndexMap.get(entityType);
      SearchIndex index =
          searchIndexFactory.buildIndex(entityType, withFieldsLoadedOnWrite(entityType, entity));
      String doc = JsonUtils.pojoToJson(index.buildSearchIndexDoc());
      for (String writeIndex : getWriteIndexNames(indexMapping)) {
        searchClient.createEntity(writeIndex, entityId, doc);
      }

      if (Entity.TABLE.equals(entityType)) {
        indexTableColumns((Table) entity);
      }
    } catch (Exception ie) {
      SearchIndexRetryQueue.enqueue(
          entityId,
          entity.getFullyQualifiedName(),
          entityType,
          SearchIndexRetryQueue.failureReason("createEntityIndex", ie));
      logQueuedWriteFailure(
          ie,
          "Issue creating new search document for entity [{}] and entityType [{}]",
          entityId,
          entityType);
    } finally {
      RequestLatencyContext.endSearchOperation(searchSample);
    }
  }

  /** Column docs are an extension of table indexing that admins can turn off in Search Settings. */
  public boolean isColumnIndexingEnabled() {
    return SettingsCache.isColumnIndexingEnabled();
  }

  /**
   * Whether {@code entityType}'s index is turned off in Search Settings, so its absence is intended.
   * Checks that walk every index mapping use it so they don't report that index as missing.
   */
  public boolean isIndexDisabled(String entityType) {
    return Entity.TABLE_COLUMN.equals(entityType) && !isColumnIndexingEnabled();
  }

  private IndexMapping columnIndexMappingIfEnabled() {
    return isColumnIndexingEnabled() ? entityIndexMap.get(Entity.TABLE_COLUMN) : null;
  }

  /**
   * Makes the column search index match the column indexing setting: created if missing while the
   * setting is on, deleted while it is off. Failures are logged, not thrown, so a search outage
   * cannot fail the settings save that triggered this.
   */
  public void reconcileColumnIndex() {
    IndexMapping columnIndexMapping = entityIndexMap.get(Entity.TABLE_COLUMN);
    if (columnIndexMapping == null) {
      return;
    }
    if (isColumnIndexingEnabled()) {
      createIndex(columnIndexMapping);
    } else {
      deleteIndex(columnIndexMapping);
    }
  }

  private void indexTableColumns(Table table) {
    if (table.getColumns() == null || table.getColumns().isEmpty()) {
      return;
    }

    IndexMapping columnIndexMapping = columnIndexMappingIfEnabled();
    if (columnIndexMapping == null) {
      LOG.debug("Column indexing is disabled or unmapped, skipping column indexing");
      return;
    }

    List<Column> flattenedColumns = ColumnSearchIndex.flattenColumns(table.getColumns());
    List<String> tablePolicyTags = SearchIndexUtils.policyTagFqns(table);
    List<Map<String, String>> docs = new ArrayList<>();

    for (Column column : flattenedColumns) {
      try {
        ColumnSearchIndex columnIndex = new ColumnSearchIndex(column, table, tablePolicyTags);
        String doc = JsonUtils.pojoToJson(columnIndex.buildSearchIndexDoc());
        String columnId = ColumnSearchIndex.generateColumnId(column.getFullyQualifiedName());
        docs.add(Collections.singletonMap(columnId, doc));
      } catch (Exception e) {
        LOG.error(
            "Issue indexing column [{}] for table [{}]: {}",
            column.getFullyQualifiedName(),
            table.getFullyQualifiedName(),
            e.getMessage());
      }
    }

    if (!docs.isEmpty()) {
      try {
        for (String writeIndex : getWriteIndexNames(columnIndexMapping)) {
          searchClient.createEntities(writeIndex, docs);
        }
      } catch (Exception e) {
        LOG.error(
            "Issue bulk indexing columns for table [{}]: {}",
            table.getFullyQualifiedName(),
            e.getMessage());
        if (e instanceof RuntimeException re) {
          throw re;
        }
        throw new RuntimeException(e);
      }
    }
  }

  private void deleteTableColumns(Table table) {
    IndexMapping columnIndexMapping = columnIndexMappingIfEnabled();
    if (columnIndexMapping == null) {
      return;
    }

    try {
      searchClient.deleteEntityByFields(
          getWriteIndexNames(columnIndexMapping),
          List.of(new ImmutablePair<>("table.id", table.getId().toString())));
    } catch (Exception e) {
      LOG.error(
          "Issue deleting columns for table [{}]: {}",
          table.getFullyQualifiedName(),
          e.getMessage());
      if (e instanceof RuntimeException re) {
        throw re;
      }
      throw new RuntimeException(e);
    }
  }

  /**
   * Remove descendant column docs when a table's ancestor (databaseService / database /
   * databaseSchema) is hard-deleted recursively.
   *
   * <p>Column docs live in a flat secondary index ({@code column_search_index}). A table's own
   * delete prunes them via {@link #deleteTableColumns} (by {@code table.id}), but a recursive
   * service/database/schema hard delete skips the per-table search dispatch
   * ({@code descendantsCoveredByAncestorCascade}) and the ancestor's {@link #deleteOrUpdateChildren}
   * cascade only targets the service childAliases, which do not include {@code tableColumn} — so
   * without this prune the descendant column docs linger in search. Column docs carry
   * {@code service.id} / {@code database.id} / {@code databaseSchema.id}, so delete by whichever
   * ancestor the deleted entity is.
   */
  private void deleteDescendantColumns(EntityInterface<?> entity, String entityType) {
    String columnParentField =
        switch (entityType) {
          case Entity.DATABASE_SERVICE -> SERVICE_ID;
          case Entity.DATABASE -> DATABASE_ID;
          case Entity.DATABASE_SCHEMA -> DATABASE_SCHEMA_ID;
          default -> null;
        };
    if (columnParentField != null) {
      IndexMapping columnIndexMapping = columnIndexMappingIfEnabled();
      if (columnIndexMapping != null) {
        try {
          searchClient.deleteEntityByFields(
              getWriteIndexNames(columnIndexMapping),
              List.of(new ImmutablePair<>(columnParentField, entity.getId().toString())));
        } catch (Exception e) {
          LOG.error(
              "Issue deleting descendant columns for {} [{}]: {}",
              entityType,
              entity.getFullyQualifiedName(),
              e.getMessage());
          if (e instanceof RuntimeException re) {
            throw re;
          }
          throw new RuntimeException(e);
        }
      }
    }
  }

  // A run carries its pipeline's task tags too, merged into its tags.
  private static final Set<String> RUN_ACCESS_FIELD_NAMES =
      Set.of(
          Entity.FIELD_OWNERS,
          Entity.FIELD_DOMAINS,
          Entity.FIELD_TAGS,
          Entity.FIELD_CERTIFICATION,
          "tasks");

  private boolean changesRunAccessFields(ChangeDescription changeDescription) {
    return changeDescription == null
        || changedFieldNames(changeDescription)
            .anyMatch(name -> RUN_ACCESS_FIELD_NAMES.stream().anyMatch(name::startsWith));
  }

  private static final String RESTAMP_RUNS_SCRIPT =
      "def fields = params.byPipeline[ctx._source.pipelineId];"
          + " if (fields == null) { ctx.op = 'noop'; } else {"
          + " for (def field : fields.entrySet()) { ctx._source[field.getKey()] = field.getValue(); } }";

  /**
   * Copies a pipeline's access fields onto its run documents, which search access control decides
   * on as it does on the pipeline
   * (ADR:2026-11-03-search-applies-the-same-access-rules-as-entity-reads). Asynchronous, as a
   * pipeline can have many runs.
   */
  private void restampPipelineRuns(Pipeline pipeline) {
    IndexMapping runIndex = entityIndexMap.get(PIPELINE_RUN_INDEX);
    if (runIndex == null) {
      return;
    }
    try {
      Pipeline loaded = PipelineExecutionIndex.withAccessFields(pipeline.getEntityReference());
      String pipelineId = loaded.getId().toString();
      searchClient.updateChildren(
          getWriteIndexNames(runIndex),
          new ImmutablePair<>("pipelineId", pipelineId),
          new ImmutablePair<>(
              RESTAMP_RUNS_SCRIPT,
              Map.of(
                  "byPipeline", Map.of(pipelineId, PipelineExecutionIndex.accessFields(loaded)))));
    } catch (Exception e) {
      LOG.error("Failed to update the runs of pipeline [{}]", pipeline.getFullyQualifiedName(), e);
    }
  }

  /**
   * Refreshes the access fields on the runs of pipelines being reindexed, which also fills them in
   * on runs indexed before they were copied. The pipelines carry {@link
   * PipelineExecutionIndex#ACCESS_FIELDS}, being loaded for their own documents. Synchronous, so a
   * reindex does not queue a task per batch.
   */
  public void restampPipelineRuns(List<? extends EntityInterface<?>> pipelines) {
    IndexMapping runIndex = entityIndexMap.get(PIPELINE_RUN_INDEX);
    if (runIndex == null) {
      return;
    }
    Map<String, Object> byPipeline = new HashMap<>();
    for (EntityInterface<?> entity : pipelines) {
      if (entity instanceof Pipeline pipeline) {
        byPipeline.put(pipeline.getId().toString(), PipelineExecutionIndex.accessFields(pipeline));
      }
    }
    if (byPipeline.isEmpty()) {
      return;
    }
    try {
      searchClient.updateChildren(
          getWriteIndexNames(runIndex),
          "pipelineId",
          List.copyOf(byPipeline.keySet()),
          new ImmutablePair<>(RESTAMP_RUNS_SCRIPT, Map.of("byPipeline", byPipeline)));
    } catch (Exception e) {
      LOG.error("Failed to update the runs of {} reindexed pipelines", byPipeline.size(), e);
    }
  }

  // A query without domains of its own inherits those of the tables it is used in.
  private static final Set<String> QUERY_ACCESS_FIELD_NAMES =
      Set.of(Entity.FIELD_OWNERS, Entity.FIELD_DOMAINS, Entity.FIELD_TAGS, "queryUsedIn");

  private boolean changesQueryAccessFields(ChangeDescription changeDescription) {
    return changeDescription == null
        || changedFieldNames(changeDescription)
            .anyMatch(name -> QUERY_ACCESS_FIELD_NAMES.stream().anyMatch(name::startsWith));
  }

  // Each field is assigned on its own: a field the query no longer has is absent from its entry and
  // must be cleared, not left as it was.
  private static final String RESTAMP_COST_RECORDS_SCRIPT =
      "def fields = params.byQuery[ctx._source.query.id];"
          + " if (fields == null) { ctx.op = 'noop'; } else {"
          + " ctx._source.owners = fields.owners; ctx._source.tags = fields.tags;"
          + " ctx._source.tier = fields.tier; ctx._source.domains = fields.domains; }";

  /**
   * Copies a query's access fields onto its cost records, which hold the query's SQL and which
   * search access control decides on as it does on the query
   * (ADR:2026-11-19-query-cost-documents-inherit-query-access-fields). Asynchronous, as a query
   * has a cost record for each period it was measured in.
   */
  private void restampQueryCostRecords(EntityInterface<?> query) {
    IndexMapping costIndex = entityIndexMap.get(Entity.QUERY_COST_RECORD);
    if (costIndex != null) {
      try {
        searchClient.updateChildren(
            getWriteIndexNames(costIndex),
            new ImmutablePair<>("query.id", query.getId().toString()),
            new ImmutablePair<>(
                RESTAMP_COST_RECORDS_SCRIPT, costRecordAccessFields(List.of(query.getId()))));
      } catch (IOException | RuntimeException e) {
        // Best effort: the query's own document is written, and must not be retried for this.
        LOG.error(
            "Failed to update the cost records of query [{}]", query.getFullyQualifiedName(), e);
      }
    }
  }

  /**
   * The bulk writes' counterpart of the restamp above, for queries indexed together, such as those
   * re-read when a table they inherit their domain from moves: one update by query covers the cost
   * records of every query written.
   */
  private void restampQueryCostRecords(List<EntityInterface<?>> written) {
    List<UUID> queryIds = queriesWithAccessFieldChanges(written);
    if (!queryIds.isEmpty()) {
      restampCostRecordsOf(queryIds);
    }
  }

  private void restampCostRecordsOf(List<UUID> queryIds) {
    IndexMapping costIndex = entityIndexMap.get(Entity.QUERY_COST_RECORD);
    if (costIndex != null) {
      try {
        searchClient.updateChildren(
            getWriteIndexNames(costIndex),
            "query.id",
            queryIds.stream().map(UUID::toString).toList(),
            new ImmutablePair<>(RESTAMP_COST_RECORDS_SCRIPT, costRecordAccessFields(queryIds)));
      } catch (IOException | RuntimeException e) {
        // Best effort, as for a single query: the queries' own documents are written.
        LOG.error("Failed to update the cost records of {} queries", queryIds.size(), e);
      }
    }
  }

  private List<UUID> queriesWithAccessFieldChanges(List<EntityInterface<?>> written) {
    return written.stream()
        .filter(entity -> Entity.QUERY.equals(entity.getEntityReference().getType()))
        .filter(entity -> changesQueryAccessFields(getEffectiveChangeDescription(entity)))
        .map(EntityInterface::getId)
        .toList();
  }

  /** The script's parameters: each query's access fields as its cost records copy them, by id. */
  private static Map<String, Object> costRecordAccessFields(List<UUID> queryIds) {
    QueryRepository queries = (QueryRepository) Entity.getEntityRepository(Entity.QUERY);
    Map<String, Object> byQuery = new HashMap<>();
    queries
        .get(null, queryIds, queries.getFields(QueryCostRecordIndex.ACCESS_FIELDS), Include.ALL)
        .forEach(
            query ->
                byQuery.put(query.getId().toString(), QueryCostRecordIndex.accessFields(query)));
    return Map.of("byQuery", byQuery);
  }

  // Returns whether the table's column documents were written from the table, so that the
  // change's propagation need not write them again.
  private boolean syncTableColumns(Table table, ChangeDescription changeDescription) {
    boolean written = true;
    if (hasColumnsChanged(changeDescription)
        || changesTagsWithOtherFields(changeDescription)
        || changesColumnPolicyTags(changeDescription)) {
      // Rebuilt from the table: the column tree, the inherited fields and the inherited terms
      deleteTableColumns(table);
      indexTableColumns(table);
    } else if (!isTagsOnlyChange(changeDescription)
        && !changesOnly(changeDescription, Entity.FIELD_FOLLOWERS)) {
      // Only inherited fields changed - use efficient update. A column cannot be followed and its
      // entry carries no followers, so a follow or unfollow leaves the column entries alone
      // (ADR:2026-12-16-column-search-documents-carry-no-followers).
      written =
          updateTableColumnsInheritedFields(table, changesInheritedReferences(changeDescription));
    } else {
      written = false;
    }
    return written && columnIndexMappingIfEnabled() != null;
  }

  /**
   * An owner or domain change of the table. A reconcile page of its database, schema or service
   * writes those fields onto the same column documents, from a read of the table that may predate
   * the change.
   */
  private boolean changesInheritedReferences(ChangeDescription changeDescription) {
    return changeDescription != null
        && !InheritedReferenceListPropagation.referenceFields(
                Entity.TABLE, changedFieldNames(changeDescription).collect(Collectors.toSet()))
            .isEmpty();
  }

  /**
   * Column entries carry their table's tags in {@code policyTags}, which search access control
   * matches tag rules on and the tag cascade does not maintain, so while access control is on a
   * table's tag change rebuilds its column entries; the cascade arriving afterwards changes nothing
   * (ADR:2026-10-08-column-entries-carry-only-their-own-tags).
   */
  private boolean changesColumnPolicyTags(ChangeDescription changeDescription) {
    return isTagsOnlyChange(changeDescription) && SearchUtils.isAccessControlEnabled();
  }

  /**
   * A tags change made together with any other field. The inherited-field update writes the
   * table's version and updatedAt on every change, so running it next to the tag cascade puts the
   * same two writers on the column documents that a tags-only change avoids, and conflicts=proceed
   * drops whichever loses. Rebuilding the documents instead writes both in one go: they are built
   * from the table, inherited terms included, so the cascade arriving afterwards changes nothing.
   */
  private boolean changesTagsWithOtherFields(ChangeDescription changeDescription) {
    return changeDescription != null
        && changedFieldNames(changeDescription)
            .anyMatch(fieldName -> fieldName.startsWith(Entity.FIELD_TAGS))
        && !isTagsOnlyChange(changeDescription);
  }

  /**
   * A tags-only table change is left entirely to the descriptor-driven cascade, which is the
   * designated writer of {@code tags} on column documents.
   *
   * <p>Running the inherited-field update as well would put two update-by-query operations on the
   * same column documents milliseconds apart. Both are submitted with {@code
   * wait_for_completion=false} and {@code conflicts=proceed}, so whichever loses the version race
   * skips the document, counted only in its task's {@code version_conflicts}, and the tag write is
   * the one that tends to lose, leaving the column doc without the term. Nothing in the inherited-field map
   * changes on a tags-only edit except the table's version/updatedAt mirrored onto the column, which
   * the next column-affecting change or reindex refreshes.
   */
  private boolean isTagsOnlyChange(ChangeDescription changeDescription) {
    return changesOnly(changeDescription, Entity.FIELD_TAGS);
  }

  private boolean changesOnly(ChangeDescription changeDescription, String field) {
    return changeDescription != null
        && changedFieldNames(changeDescription).findAny().isPresent()
        && changedFieldNames(changeDescription).allMatch(fieldName -> fieldName.startsWith(field));
  }

  /**
   * Only changes to the column tree require deleting and rebuilding column documents. Changes to a
   * table's own tags are handled by the descriptor-driven child propagation after this sync, which
   * applies the tag delta to {@code tableColumn} documents with an update-by-query while preserving
   * manually applied column labels.
   */
  private boolean hasColumnsChanged(ChangeDescription changeDescription) {
    if (changeDescription == null) {
      return true; // Default to full reindex if no change description
    }

    return changedFieldNames(changeDescription)
        .anyMatch(fieldName -> fieldName.startsWith(Entity.FIELD_COLUMNS));
  }

  private Stream<String> changedFieldNames(ChangeDescription changeDescription) {
    return Stream.of(
            listOrEmpty(changeDescription.getFieldsAdded()),
            listOrEmpty(changeDescription.getFieldsUpdated()),
            listOrEmpty(changeDescription.getFieldsDeleted()))
        .flatMap(List::stream)
        .map(FieldChange::getName);
  }

  // Returns whether the columns were written from the table by the update. When it fails they are
  // upserted from the table, a write whose failures go to the retry queue rather than to this
  // caller, so they are not reported as written: the change's reconcile writes their owners and
  // domains from a read of the table, and its propagation writes the other fields.
  private boolean updateTableColumnsInheritedFields(Table table, boolean retriesConflicts) {
    boolean written = true;
    final IndexMapping columnIndexMapping = columnIndexMappingIfEnabled();
    if (columnIndexMapping != null) {
      try {
        writeColumnInheritedFields(
            getWriteIndexNames(columnIndexMapping),
            table.getId().toString(),
            columnInheritedFields(table),
            retriesConflicts);

        LOG.debug(
            "Efficiently updated inherited fields for columns of table [{}]",
            table.getFullyQualifiedName());
      } catch (Exception e) {
        LOG.error(
            "Issue updating inherited fields for columns of table [{}]: {}. Falling back to upserting them.",
            table.getFullyQualifiedName(),
            e.getMessage());
        upsertTableColumns(table);
        written = false;
      }
    }
    return written;
  }

  // The change leaves the column tree as it is, so each column document is overwritten by its
  // deterministic id rather than deleted and indexed again, so a failed write leaves the older
  // documents in place, where the reconcile and the propagation can match them, until the retry
  // queue processes the column ids that write queued.
  private void upsertTableColumns(Table table) {
    try {
      indexTableColumns(table);
    } catch (Exception fallbackEx) {
      LOG.error(
          "Fallback column upsert also failed for [{}]", table.getFullyQualifiedName(), fallbackEx);
    }
  }

  private Map<String, Object> columnInheritedFields(Table table) {
    // Build the inherited fields update map
    Map<String, Object> inheritedFields = new HashMap<>();

    // Update table reference fields
    Map<String, Object> tableRef = new HashMap<>();
    tableRef.put("id", table.getId().toString());
    tableRef.put("name", table.getName());
    tableRef.put(
        "displayName",
        table.getDisplayName() != null && !table.getDisplayName().isBlank()
            ? table.getDisplayName()
            : table.getName());
    tableRef.put("fullyQualifiedName", table.getFullyQualifiedName());
    tableRef.put("description", table.getDescription());
    tableRef.put("deleted", table.getDeleted());
    tableRef.put("type", Entity.TABLE);
    inheritedFields.put("table", tableRef);

    // Update inherited fields from table
    inheritedFields.put("deleted", table.getDeleted() != null && table.getDeleted());
    inheritedFields.put("updatedAt", table.getUpdatedAt());
    inheritedFields.put("updatedBy", table.getUpdatedBy());
    inheritedFields.put("version", table.getVersion());

    if (table.getService() != null) {
      inheritedFields.put("service", SearchIndexUtils.toEntityRefMap(table.getService()));
    }
    if (table.getDatabase() != null) {
      inheritedFields.put("database", SearchIndexUtils.toEntityRefMap(table.getDatabase()));
    }
    if (table.getDatabaseSchema() != null) {
      inheritedFields.put(
          "databaseSchema", SearchIndexUtils.toEntityRefMap(table.getDatabaseSchema()));
    }
    if (table.getServiceType() != null) {
      inheritedFields.put("serviceType", table.getServiceType().toString());
    }
    if (table.getOwners() != null) {
      inheritedFields.put("owners", buildEntityRefListWithDisplayName(table.getOwners()));
    }
    if (table.getDomains() != null) {
      inheritedFields.put("domains", buildEntityRefListWithDisplayName(table.getDomains()));
    }

    int totalVotes =
        nullOrEmpty(table.getVotes())
            ? 0
            : Math.max(table.getVotes().getUpVotes() - table.getVotes().getDownVotes(), 0);
    inheritedFields.put("totalVotes", totalVotes);
    return inheritedFields;
  }

  /**
   * One update-by-query over the table's column documents. It runs in the background and skips a
   * document a concurrent write changed after the task read it, unless it {@code retriesConflicts}:
   * then it runs here and retries such documents. An owner or domain change needs the retry: a
   * database, schema or service reconcile page that read the table before the change and writes
   * these documents in between would otherwise keep its older value on them, and the table's own
   * reconcile writes them only when this write did not (ADR:2026-12-16-inherited-owners-and-domains-in-search-follow-the-nearest-source).
   */
  private void writeColumnInheritedFields(
      List<String> columnIndexes,
      String tableId,
      Map<String, Object> inheritedFields,
      boolean retriesConflicts)
      throws IOException {
    if (retriesConflicts) {
      searchClient.updateChildren(
          columnIndexes,
          TABLE_ID,
          List.of(tableId),
          new ImmutablePair<>(NEWER_COLUMN_DOCUMENT_KEPT_UPDATE_SCRIPT, inheritedFields));
    } else {
      searchClient.updateChildren(
          columnIndexes,
          new ImmutablePair<>(TABLE_ID, tableId),
          new ImmutablePair<>(DEFAULT_UPDATE_SCRIPT, inheritedFields));
    }
  }

  private List<Map<String, Object>> buildEntityRefListWithDisplayName(
      List<EntityReference> entities) {
    if (nullOrEmpty(entities)) {
      return Collections.emptyList();
    }
    return entities.stream().map(SearchIndexUtils::toEntityRefMap).toList();
  }

  /**
   * Create search indexes for multiple entities only (no lifecycle events).
   * This method is used by SearchIndexHandler.
   */
  public void createEntitiesIndex(List<EntityInterface<?>> entities) throws IOException {
    if (!nullOrEmpty(entities)) {
      String entityType = null;
      for (EntityInterface<?> entity : entities) {
        try {
          EntityReference entityReference = entity != null ? entity.getEntityReference() : null;
          if (entityReference != null) {
            entityType = entityReference.getType();
            if (!nullOrEmpty(entityType)) {
              break;
            }
          }
        } catch (Exception ie) {
          LOG.error("Issue resolving entity type for bulk search index create", ie);
        }
      }
      if (nullOrEmpty(entityType)) {
        return;
      }
      if (OntologyTermSearch.isTerm(entityType)) {
        refreshOntologyTerms(
            entities.stream()
                .filter(Objects::nonNull)
                .map(EntityInterface::getEntityReference)
                .distinct()
                .toList());
        return;
      }
      Timer.Sample searchSample = RequestLatencyContext.startSearchOperation();
      try {
        if (!getSearchClient().isClientAvailable()) {
          for (EntityInterface<?> entity : entities) {
            try {
              if (Entity.isSearchIndexable(entity)) {
                SearchIndexRetryQueue.enqueue(
                    entity.getId() != null ? entity.getId().toString() : null,
                    entity.getFullyQualifiedName(),
                    entityType,
                    "createEntitiesIndex: Search client unavailable");
              }
            } catch (Exception ie) {
              LOG.error(
                  "Issue checking search indexability for entity [{}] and entityType [{}]",
                  entity != null ? entity.getId() : null,
                  entityType,
                  ie);
            }
          }
          return;
        }
        List<EntityInterface<?>> indexed = new ArrayList<>(entities);
        if (!loadFieldsOnWriteOrRetry(
            entityType, indexed, "createEntitiesIndex", this::withFieldsLoadedOnWrite)) {
          return;
        }
        IndexMapping indexMapping = entityIndexMap.get(entityType);
        List<Map<String, String>> docs = new ArrayList<>();
        for (EntityInterface<?> entity : indexed) {
          try {
            if (!Entity.isSearchIndexable(entity)) {
              continue;
            }
            SearchIndex index = searchIndexFactory.buildIndex(entityType, entity);
            String doc = JsonUtils.pojoToJson(index.buildSearchIndexDoc());
            docs.add(Collections.singletonMap(entity.getId().toString(), doc));
          } catch (Exception ie) {
            LOG.error(
                "Issue in building search document for entity [{}] and entityType [{}]",
                entity != null ? entity.getId() : null,
                entityType,
                ie);
          }
        }

        if (docs.isEmpty()) {
          return;
        }

        for (String writeIndex : getWriteIndexNames(indexMapping)) {
          searchClient.createEntities(writeIndex, docs);
        }

        if (Entity.TABLE.equals(entityType)) {
          indexColumnsForTables(entities);
        }
      } finally {
        RequestLatencyContext.endSearchOperation(searchSample);
      }
    }
  }

  private static final int COLUMN_BATCH_SIZE = 500;

  private void indexColumnsForTables(List<EntityInterface<?>> entities) {
    IndexMapping columnIndexMapping = columnIndexMappingIfEnabled();
    if (columnIndexMapping == null) {
      return;
    }

    List<String> indexNames = getWriteIndexNames(columnIndexMapping);
    List<Map<String, String>> allColumnDocs = new ArrayList<>();

    for (EntityInterface<?> entity : entities) {
      Table table = (Table) entity;
      if (table.getColumns() == null || table.getColumns().isEmpty()) {
        continue;
      }

      List<Column> flattenedColumns = ColumnSearchIndex.flattenColumns(table.getColumns());
      List<String> tablePolicyTags = SearchIndexUtils.policyTagFqns(table);
      for (Column column : flattenedColumns) {
        try {
          ColumnSearchIndex columnIndex = new ColumnSearchIndex(column, table, tablePolicyTags);
          String doc = JsonUtils.pojoToJson(columnIndex.buildSearchIndexDoc());
          String columnId = ColumnSearchIndex.generateColumnId(column.getFullyQualifiedName());
          allColumnDocs.add(Collections.singletonMap(columnId, doc));

          if (allColumnDocs.size() >= COLUMN_BATCH_SIZE) {
            for (String indexName : indexNames) {
              searchClient.createEntities(indexName, allColumnDocs);
            }
            allColumnDocs.clear();
          }
        } catch (Exception e) {
          LOG.error(
              "Issue indexing column [{}] for table [{}]: {}",
              column.getFullyQualifiedName(),
              table.getFullyQualifiedName(),
              e.getMessage());
        }
      }
    }

    if (!allColumnDocs.isEmpty()) {
      try {
        for (String indexName : indexNames) {
          searchClient.createEntities(indexName, allColumnDocs);
        }
      } catch (Exception e) {
        LOG.error("Issue bulk indexing columns: {}", e.getMessage());
      }
    }
  }

  /**
   * Create search indexes for multiple entities and dispatch lifecycle events.
   * This method maintains backward compatibility.
   */
  public void createEntities(List<EntityInterface<?>> entities) throws IOException {
    // For backward compatibility, just call the index-only method
    // EntityRepository now handles lifecycle event dispatching
    createEntitiesIndex(entities);
  }

  public void createTimeSeriesEntity(EntityTimeSeriesInterface entity) {
    if (entity != null) {
      String entityType;
      if (entity instanceof ReportData reportData) {
        // Report data type is an entity itself where each report data type has its own index
        entityType = reportData.getReportDataType().toString();
      } else {
        entityType = entity.getEntityReference().getType();
      }
      String entityId = entity.getId().toString();
      Timer.Sample searchSample = RequestLatencyContext.startSearchOperation();
      try {
        IndexMapping indexMapping = entityIndexMap.get(entityType);
        SearchIndex index = searchIndexFactory.buildIndex(entityType, entity);
        Map<String, Object> document = index.buildSearchIndexDoc();
        String doc = JsonUtils.pojoToJson(document);
        for (String writeIndex : getWriteIndexNames(indexMapping)) {
          searchClient.createTimeSeriesEntity(writeIndex, entityId, doc);
        }
        if (Entity.TEST_CASE_RESULT.equals(entityType)) {
          TestCaseResultDomains.afterResultWrite(this, entityId, document);
        }
      } catch (Exception ie) {
        SearchIndexRetryQueue.enqueue(
            entityId,
            entity.getEntityReference() != null
                ? entity.getEntityReference().getFullyQualifiedName()
                : null,
            entityType,
            SearchIndexRetryQueue.failureReason("createTimeSeriesEntity", ie));
        LOG.error(
            "Issue creating new search document for entity [{}] and entityType [{}]",
            entityId,
            entityType,
            ie);
      } finally {
        RequestLatencyContext.endSearchOperation(searchSample);
      }
    }
  }

  public void updateTimeSeriesEntity(EntityTimeSeriesInterface entityTimeSeries) {
    if (entityTimeSeries != null) {
      String entityType = entityTimeSeries.getEntityReference().getType();
      String entityId = entityTimeSeries.getId().toString();
      Timer.Sample searchSample = RequestLatencyContext.startSearchOperation();
      try {
        IndexMapping indexMapping = entityIndexMap.get(entityType);
        SearchIndex elasticSearchIndex =
            searchIndexFactory.buildIndex(entityType, entityTimeSeries);
        Map<String, Object> doc = elasticSearchIndex.buildSearchIndexDoc();
        for (String writeIndex : getWriteIndexNames(indexMapping)) {
          searchClient.updateEntity(writeIndex, entityId, doc, DEFAULT_UPDATE_SCRIPT);
        }
        if (Entity.TEST_CASE_RESULT.equals(entityType)) {
          TestCaseResultDomains.afterResultWrite(this, entityId, doc);
        }
      } catch (RuntimeException e) {
        SearchIndexRetryQueue.enqueue(
            entityId,
            entityTimeSeries.getEntityReference() != null
                ? entityTimeSeries.getEntityReference().getFullyQualifiedName()
                : null,
            entityType,
            SearchIndexRetryQueue.failureReason("updateTimeSeriesEntity", e));
        LOG.error(
            "Issue updating the search document for entity [{}] and entityType [{}]",
            entityId,
            entityType,
            e);
      } finally {
        RequestLatencyContext.endSearchOperation(searchSample);
      }
    }
  }

  /**
   * Capture this entity-index rewrite for post-commit drain when a flush deferral scope is open on
   * the current thread (it is reached from a rename/move/domain cascade inside the wrapped DB
   * transaction). The entity locator is retained so a failed post-commit drain re-enqueues this
   * entity to the durable retry outbox. Returns {@code false} (run inline) for every non-flush
   * caller — the post-commit search-index handler, reindex apps, lineage jobs.
   */
  public static final String UPDATE_ENTITY_INDEX_OPERATION = "updateEntityIndex";

  private boolean deferEntityIndex(EntityInterface<?> entity, Long relationshipRevision) {
    EntityReference ref = entity.getEntityReference();
    return deferSearchWrite(
        new DeferredSearchWrite(
            () -> updateEntityIndex(entity, relationshipRevision),
            UPDATE_ENTITY_INDEX_OPERATION,
            entity.getId() != null ? entity.getId().toString() : null,
            entity.getFullyQualifiedName(),
            ref != null ? ref.getType() : null));
  }

  /**
   * Update search index for an entity only (no lifecycle events).
   * This method is used by SearchIndexHandler.
   */
  public void updateEntityIndex(EntityInterface<?> entity) {
    updateEntityIndex(entity, null);
  }

  public void updateEntityIndex(EntityInterface<?> entity, Long relationshipRevision) {
    if (entity == null) {
      LOG.warn("Entity is null, cannot update index.");
      return;
    }
    if (deferEntityIndex(entity, relationshipRevision)) {
      return;
    }

    if (refreshIfOntologyTerm(entity.getEntityReference())) {
      return;
    }

    if (!checkIfIndexingIsSupported(entity.getEntityReference().getType())) {
      LOG.debug(
          "Indexing is not supported for entity type: {}", entity.getEntityReference().getType());
      return;
    }

    if (!Entity.isSearchIndexable(entity)) {
      deleteEntityIndex(entity);
      return;
    }

    String entityType = entity.getEntityReference().getType();
    String entityId = entity.getId().toString();
    if (shouldSkipStreamingIndexing(
        entityType, entityId, entity.getFullyQualifiedName(), "updateEntityIndex")) {
      return;
    }

    // Start timing search operation
    Timer.Sample searchSample = RequestLatencyContext.startSearchOperation();
    long startTime = System.currentTimeMillis();

    try {
      IndexMapping indexMapping = entityIndexMap.get(entityType);
      String scriptTxt = DEFAULT_UPDATE_SCRIPT;
      Map<String, Object> doc = new HashMap<>();

      ChangeDescription changeDescription = getEffectiveChangeDescription(entity);

      if (relationshipRevision != null) {
        RelationshipRevisionSpec revisionSpec = relationshipRevisionSpec(entity);
        if (revisionSpec == null) {
          throw new IllegalArgumentException(
              "Relationship revisions can only update test cases and logical test suites");
        }
        SearchIndex searchIndex = searchIndexFactory.buildIndex(entityType, entity);
        doc =
            new HashMap<>(
                searchIndex.buildSearchIndexDoc(
                    DocBuildContext.withRelationshipRevision(relationshipRevision)));
        doc =
            SearchIndexUtils.stripDocMapIfOversized(
                doc, SearchClusterMetrics.DEFAULT_BULK_PAYLOAD_SIZE_BYTES, entityId, entityType);
        applyRelationshipRevision(entity, doc, relationshipRevision);
        scriptTxt = revisionSpec.replacementScript();
      } else {
        boolean isNonVersionedUpdate =
            changeDescription != null
                && entity.getChangeDescription() != null
                && Objects.equals(
                    entity.getVersion(), entity.getChangeDescription().getPreviousVersion());
        ScriptedPartialUpdate partialUpdate =
            buildScriptedPartialUpdate(entity, changeDescription, isNonVersionedUpdate);
        if (partialUpdate != null) {
          scriptTxt = partialUpdate.script();
          doc = partialUpdate.parameters();
        } else {
          if (isNonVersionedUpdate && changeDescription != null) {
            LOG.debug(
                "Falling back to full document indexing for non-versioned update. entityType={}, entityId={}, changedFields={}",
                entityType,
                entityId,
                getChangedFieldNames(changeDescription));
          }
          SearchIndex searchIndex =
              searchIndexFactory.buildIndex(
                  entityType, withFieldsLoadedOnWrite(entityType, entity));
          doc = withRetiredFieldsRemoved(searchIndex, searchIndex.buildSearchIndexDoc());
          doc =
              SearchIndexUtils.stripDocMapIfOversized(
                  doc, SearchClusterMetrics.DEFAULT_BULK_PAYLOAD_SIZE_BYTES, entityId, entityType);
          ScriptedPartialUpdate relationshipDocumentUpdate =
              buildRelationshipDocumentUpdate(entity, doc);
          if (relationshipDocumentUpdate != null) {
            scriptTxt = relationshipDocumentUpdate.script();
            doc = relationshipDocumentUpdate.parametersForIndexing();
          }
        }
      }

      for (String writeIndex : getWriteIndexNames(indexMapping)) {
        searchClient.updateEntity(writeIndex, entityId, doc, scriptTxt);
      }
      if (Entity.CONTEXT_MEMORY.equals(entityType)) {
        invalidateMemoryEmbedding(entity);
      }

      Set<String> childAliasesWritten = Set.of();
      if (Entity.TABLE.equals(entityType)) {
        try {
          childAliasesWritten =
              syncTableColumns((Table) entity, changeDescription)
                  ? Set.of(Entity.TABLE_COLUMN)
                  : Set.of();
        } catch (Exception e) {
          LOG.error(
              "Column sync failed for [{}], continuing with propagation",
              entity.getFullyQualifiedName(),
              e);
        }
      }
      if (Entity.PIPELINE.equals(entityType) && changesRunAccessFields(changeDescription)) {
        restampPipelineRuns((Pipeline) entity);
      }
      refreshDependentChunkAccess(entityType, entity, changeDescription);
      if (Entity.QUERY.equals(entityType) && changesQueryAccessFields(changeDescription)) {
        restampQueryCostRecords(entity);
      }

      long updateTime = System.currentTimeMillis() - startTime;

      // Only propagate if fields that affect children have changed
      long propagateTime = 0;
      if (requiresPropagation(changeDescription, entityType, entity)) {
        // Time propagation operations
        startTime = System.currentTimeMillis();
        propagateEntitySearchChanges(
            new PropagatedChange(
                entityType,
                entityId,
                entity,
                changeDescription,
                Origin.CHANGE,
                childAliasesWritten),
            indexMapping);
        propagateTime = System.currentTimeMillis() - startTime;

        LOG.info(
            "Search index update with propagation - entity: {}, type: {}, update: {}ms, propagate: {}ms, total: {}ms",
            entityId,
            entityType,
            updateTime,
            propagateTime,
            updateTime + propagateTime);
      } else {
        LOG.info(
            "Search index update without propagation - entity: {}, type: {}, update: {}ms",
            entityId,
            entityType,
            updateTime);
      }

      // Record search index metrics
      Tags tags = Tags.of("entity_type", entityType, "operation", "update");
      Metrics.timer("search.index.update", tags)
          .record(updateTime, java.util.concurrent.TimeUnit.MILLISECONDS);

      if (propagateTime > 0) {
        Metrics.timer("search.index.propagate", tags)
            .record(propagateTime, java.util.concurrent.TimeUnit.MILLISECONDS);
        Metrics.counter("search.index.propagation.executed", tags).increment();
      } else {
        Metrics.counter("search.index.propagation.skipped", tags).increment();
      }
    } catch (Exception ie) {
      enqueueEntityRetry(entity, "updateEntityIndex", ie);
      LOG.error(
          "Issue updating the search document for entity [{}] and entityType [{}]",
          entityId,
          entityType,
          ie);
    } finally {
      // End search timing
      if (searchSample != null) {
        RequestLatencyContext.endSearchOperation(searchSample);
      }
    }
  }

  /**
   * An update merges into the stored document, so a field the index retired is removed rather than
   * left as an earlier release wrote it.
   */
  private static Map<String, Object> withRetiredFieldsRemoved(
      SearchIndex searchIndex, Map<String, Object> doc) {
    Set<String> retired = searchIndex.getRetiredFields();
    if (!retired.isEmpty()) {
      doc.put(SearchClient.FIELDS_TO_REMOVE, List.copyOf(retired));
    }
    return doc;
  }

  public void bulkIndexPipelineExecutions(
      Pipeline pipeline, List<PipelineStatus> pipelineStatuses) {
    try {
      List<String> indexNames =
          writeIndexesFor(getIndexOrAliasName("pipeline_status_search_index"));
      Pipeline withAccessFields =
          PipelineExecutionIndex.withAccessFields(pipeline.getEntityReference());
      List<Map<String, String>> docsAndIds = new ArrayList<>();
      for (PipelineStatus pipelineStatus : pipelineStatuses) {
        PipelineExecutionIndex pipelineExecutionIndex =
            new PipelineExecutionIndex(withAccessFields, pipelineStatus);
        Map<String, Object> doc = pipelineExecutionIndex.buildSearchIndexDoc();
        String docId = PipelineExecutionIndex.getDocumentId(pipeline, pipelineStatus);
        String docJson = JsonUtils.pojoToJson(doc);
        docsAndIds.add(Map.of(docId, docJson));
      }
      for (String indexName : indexNames) {
        searchClient.createEntities(indexName, docsAndIds);
      }
      LOG.debug(
          "Bulk indexed {} pipeline executions for {}",
          pipelineStatuses.size(),
          pipeline.getFullyQualifiedName());
    } catch (Exception e) {
      SearchIndexRetryQueue.enqueue(
          pipeline.getId() != null ? pipeline.getId().toString() : null,
          pipeline.getFullyQualifiedName(),
          Entity.PIPELINE,
          SearchIndexRetryQueue.failureReason("bulkIndexPipelineExecutions", e));
      LOG.error("Failed to bulk index pipeline executions in Elasticsearch", e);
    }
  }

  private boolean refreshIfOntologyTerm(EntityReference reference) {
    if (!OntologyTermSearch.isTerm(reference.getType())) {
      return false;
    }
    refreshOntologyTerm(reference);
    return true;
  }

  public void refreshOntologyTerm(EntityReference reference) {
    refreshOntologyTerms(List.of(reference));
  }

  public void refreshOntologyTerms(List<EntityReference> references) {
    final var pending =
        references.stream()
            .filter(ref -> getIndexMapping(ref.getType()) != null)
            .filter(
                ref ->
                    !shouldSkipStreamingIndexing(
                        ref.getType(),
                        ref.getId().toString(),
                        ref.getFullyQualifiedName(),
                        "refreshOntologyTerm"))
            .toList();
    try {
      writeOntologyTerms(pending);
    } catch (IOException | RuntimeException failure) {
      pending.forEach(
          ref ->
              SearchIndexRetryQueue.enqueue(
                  ref.getId().toString(),
                  ref.getFullyQualifiedName(),
                  ref.getType(),
                  SearchIndexRetryQueue.failureReason("refreshOntologyTerm", failure)));
      LOG.error("Failed to refresh {} ontology search terms", pending.size(), failure);
    }
  }

  public void reindexOntologyTerm(EntityReference reference) throws IOException {
    if (getIndexMapping(reference.getType()) != null) {
      writeOntologyTerms(List.of(reference));
    }
  }

  private void writeOntologyTerms(List<EntityReference> references) throws IOException {
    final var indexed =
        OntologyTermBulkWrite.refresh(
            searchClient,
            clusterAlias,
            references,
            ref -> getWriteFanoutTargets(getIndexMapping(ref.getType()).getIndexName(clusterAlias)),
            null,
            null);
    if (vectorEmbeddingHandler != null) {
      indexed.forEach(
          ref ->
              EntityLifecycleEventDispatcher.getInstance()
                  .enqueueOntologyEmbedding(
                      ref, () -> vectorEmbeddingHandler.refreshOntologyEmbedding(ref)));
    }
  }

  public boolean writeSpecializedIndexBatch(
      String entityType, List<?> entities, String target, ReindexContext context)
      throws IOException {
    if (!OntologyTermSearch.isTerm(entityType)) {
      return false;
    }
    final var references =
        entities.stream()
            .map(entity -> ((EntityInterface<?>) entity).getEntityReference())
            .toList();
    final String source =
        context == null ? target : context.getOriginalIndex(entityType).orElse(target);
    final var indexed =
        OntologyTermBulkWrite.refresh(
            searchClient,
            clusterAlias,
            references,
            ref -> List.of(target),
            vectorIndexService,
            source);
    if (vectorEmbeddingHandler != null) {
      indexed.forEach(ref -> vectorEmbeddingHandler.refreshOntologyEmbedding(ref, List.of(target)));
    }
    return true;
  }

  void sweepOntologyChunks(String entityType) throws IOException {
    OntologyChunkIndex.sweep(searchClient, clusterAlias, entityType);
  }

  public void updateEntity(EntityReference entityReference) {
    updateEntity(entityReference, Include.NON_DELETED);
  }

  public void updateEntity(EntityReference entityReference, Include include) {
    if (deferSearchWrite(
        new DeferredSearchWrite(
            () -> updateEntity(entityReference, include),
            "updateEntity",
            entityReference.getId() != null ? entityReference.getId().toString() : null,
            entityReference.getFullyQualifiedName(),
            entityReference.getType()))) {
      return;
    }
    if (refreshIfOntologyTerm(entityReference)) {
      return;
    }
    EntityRepository<?> entityRepository = Entity.getEntityRepository(entityReference.getType());
    // Fetch only the fields this entity's search index needs, never "*". For container
    // entities (database/schema) "*" hydrates every child — tens of thousands of tables on
    // large catalogs — and can OOM the server on a single live update. The required-field
    // set is the same one the reindex pipeline uses, so live updates and reindex stay
    // consistent and bounded.
    String fields =
        String.join(",", searchIndexFactory.getReindexFieldsFor(entityReference.getType()));
    EntityInterface<?> entity =
        entityRepository.get(
            null,
            entityReference.getId(),
            entityRepository.getOnlySupportedFields(fields),
            include,
            false);
    clearChangeDescriptions(entity);
    updateEntityIndex(entity);
    if (Entity.CONTEXT_MEMORY.equals(entityReference.getType())
        && vectorEmbeddingHandler != null
        && !Boolean.TRUE.equals(entity.getDeleted())) {
      vectorEmbeddingHandler.updateEmbedding(entity);
    }
  }

  private void invalidateMemoryEmbedding(EntityInterface<?> entity) {
    if (vectorEmbeddingHandler != null) {
      vectorEmbeddingHandler.invalidateStaleEmbedding(entity);
    } else {
      boolean preserveCurrent =
          !Boolean.TRUE.equals(entity.getDeleted()) && Entity.isVectorEmbeddable(entity);
      for (String writeIndex : getWriteIndexNames(getIndexMapping(Entity.CONTEXT_MEMORY))) {
        searchClient.updateEntity(
            writeIndex,
            entity.getId().toString(),
            Map.of(
                "preserveCurrent",
                preserveCurrent,
                "fingerprint",
                preserveCurrent ? VectorDocBuilder.computeFingerprintForEntity(entity) : "",
                SearchClient.FIELDS_TO_REMOVE,
                List.copyOf(ContextMemoryIndex.VECTOR_FIELDS)),
            REMOVE_STALE_MEMORY_VECTOR_FIELDS_SCRIPT);
      }
    }
  }

  /**
   * Re-index a moved asset AND propagate its (re-derived) domains to its inherited descendants in
   * search. Used by the Domain-page asset add/remove route: on add the re-read domains are the newly
   * assigned domain; on remove they are whatever the asset now inherits from its own ancestry (or
   * none). Reuses the same rebuilt-from-DB read {@link #updateEntity(EntityReference)} performs — so
   * it inherits its deferral (drained post-commit under a flush scope; read-your-writes inline
   * otherwise) and correctness — then fans the same re-derived domains out to children through the
   * same domain inheritance guard as a regular update.
   */
  public void updateEntityAndPropagateInheritedDomainsToChildren(EntityReference entityReference) {
    if (deferSearchWrite(
        new DeferredSearchWrite(
            () -> updateEntityAndPropagateInheritedDomainsToChildren(entityReference),
            "updateEntityAndPropagateInheritedDomainsToChildren",
            entityReference.getId() != null ? entityReference.getId().toString() : null,
            entityReference.getFullyQualifiedName(),
            entityReference.getType()))) {
      return;
    }
    EntityRepository<?> entityRepository = Entity.getEntityRepository(entityReference.getType());
    String fields =
        String.join(",", searchIndexFactory.getReindexFieldsFor(entityReference.getType()));
    EntityInterface<?> entity =
        entityRepository.get(
            null, entityReference.getId(), entityRepository.getOnlySupportedFields(fields));
    clearChangeDescriptions(entity);
    updateEntityIndex(entity);
    propagateInheritedDomainsForType(
        entityReference.getType(),
        List.of(entityReference.getId()),
        listOrEmpty(entity.getDomains()));
    reindexQueriesForDomainSource(
        entityReference.getType(), entityReference.getId(), entity.getFullyQualifiedName());
    TestCaseResultDomains.afterChange(this, entity.getEntityReference());
  }

  /**
   * Re-read each referenced entity with the same bounded field set {@link
   * #updateEntity(EntityReference)} uses, then push bounded bulk index updates. Use this in place of
   * a per-entity {@code updateEntity} loop when a cascade (e.g. a glossary rename) must re-index many
   * siblings: it keeps the rebuilt-from-DB correctness while batching both DB reads and ES writes.
   * Duplicate references are resolved only once. Callers inside a transaction should wrap the call
   * in {@link #deferIfFlushScopeActive} so the re-reads see committed rows.
   */
  public void updateEntitiesByReference(List<EntityReference> references) {
    updateEntitiesByReference(references, Include.NON_DELETED);
  }

  public void updateEntitiesByReference(List<EntityReference> references, Include include) {
    if (nullOrEmpty(references)) {
      return;
    }
    final Set<String> seen = new HashSet<>();
    final Map<String, List<UUID>> idsByType = new LinkedHashMap<>();
    for (EntityReference reference : references) {
      if (reference == null
          || reference.getId() == null
          || reference.getType() == null
          || !seen.add(reference.getType() + ":" + reference.getId())) {
        continue;
      }
      idsByType
          .computeIfAbsent(reference.getType(), ignored -> new ArrayList<>())
          .add(reference.getId());
    }

    for (Map.Entry<String, List<UUID>> entry : idsByType.entrySet()) {
      final EntityRepository<?> entityRepository = Entity.getEntityRepository(entry.getKey());
      final String fieldNames =
          String.join(",", searchIndexFactory.getReindexFieldsFor(entry.getKey()));
      final EntityUtil.Fields fields = entityRepository.getOnlySupportedFields(fieldNames);
      final List<UUID> ids = entry.getValue();
      for (int start = 0; start < ids.size(); start += REFERENCE_REINDEX_BATCH_SIZE) {
        final List<UUID> chunk =
            List.copyOf(
                ids.subList(start, Math.min(start + REFERENCE_REINDEX_BATCH_SIZE, ids.size())));
        final List<? extends EntityInterface<?>> entities =
            entityRepository.get(null, chunk, fields, include);
        entities.forEach(SearchRepository::clearChangeDescriptions);
        if (!entities.isEmpty()) {
          updateEntitiesIndex(entities);
        }
      }
    }
  }

  /**
   * Bulk update multiple entities in the search index. This is much more efficient than calling
   * updateEntity() for each entity individually.
   *
   * <p>This method groups entities by type before indexing to ensure each entity goes to the
   * correct index. This is critical during multi-level imports where entities of different types
   * may be batched together.
   *
   * @param entities List of entities to update in the search index
   */
  public void updateEntitiesIndex(List<? extends EntityInterface<?>> entities) {
    updateEntitiesIndexInternal(entities, Map.of(), this::withFieldsLoadedOnWrite);
  }

  public void updateEntitiesIndex(
      List<? extends EntityInterface<?>> entities, Map<UUID, Long> relationshipRevisions) {
    updateEntitiesIndexInternal(entities, relationshipRevisions, this::withFieldsLoadedOnWrite);
  }

  /**
   * Writes complete documents for entities read from the database and returns the ids that did not
   * reach the index, for the projection journal, which tracks and retries each entity itself.
   * Unlike {@link #updateEntitiesIndex(List)} it queues no retry and runs no scripted propagation:
   * the journal re-projects every entity a change reaches from its own database state.
   */
  public Set<UUID> writeProjectedDocuments(
      String entityType, List<? extends EntityInterface<?>> entities) {
    Set<UUID> failed = new HashSet<>();
    if (entities.isEmpty() || !checkIfIndexingIsSupported(entityType)) {
      return failed;
    }
    if (!getSearchClient().isClientAvailable()) {
      entities.forEach(entity -> failed.add(entity.getId()));
      return failed;
    }
    List<EntityInterface<?>> indexable = new ArrayList<>();
    List<UUID> hidden = new ArrayList<>();
    for (EntityInterface<?> entity : entities) {
      if (refreshIfOntologyTerm(entity.getEntityReference())) {
        continue;
      }
      if (Entity.isSearchIndexable(entity)) {
        indexable.add(entity);
      } else {
        hidden.add(entity.getId());
      }
    }
    failed.addAll(removeProjectedDocuments(entityType, hidden));
    if (!indexable.isEmpty()) {
      failed.addAll(writeCompleteDocuments(entityType, indexable));
    }
    return failed;
  }

  private Set<UUID> writeCompleteDocuments(String entityType, List<EntityInterface<?>> entities) {
    Map<String, UUID> idsByFqn = new HashMap<>();
    entities.stream()
        .filter(entity -> !nullOrEmpty(entity.getFullyQualifiedName()))
        .forEach(entity -> idsByFqn.putIfAbsent(entity.getFullyQualifiedName(), entity.getId()));
    Set<UUID> failed = ConcurrentHashMap.newKeySet();
    AtomicBoolean unattributed = new AtomicBoolean();
    BulkSink bulkSink = null;
    try {
      bulkSink = createBulkSink(100, 5, SearchClusterMetrics.DEFAULT_BULK_PAYLOAD_SIZE_BYTES);
      bulkSink.setFailureCallback(
          (failedType, failedId, failedFqn, errorMessage, stage) -> {
            UUID id = !nullOrEmpty(failedId) ? UUID.fromString(failedId) : idsByFqn.get(failedFqn);
            if (id == null) {
              unattributed.set(true);
            } else {
              failed.add(id);
            }
          });
      Map<String, Object> contextData = new HashMap<>();
      contextData.put(ReindexingUtil.ENTITY_TYPE_KEY, entityType);
      ReindexingUtil.populateDocBuildContext(contextData, entityType, entities);
      bulkSink.write(entities, contextData);
      if (!bulkSink.flushAndAwait(60) || unattributed.get()) {
        entities.forEach(entity -> failed.add(entity.getId()));
      }
    } catch (Exception e) {
      LOG.warn("Projecting {} {} documents failed", entities.size(), entityType, e);
      entities.forEach(entity -> failed.add(entity.getId()));
    } finally {
      if (bulkSink != null) {
        closeBulkSinkAndCheckQuiescent(bulkSink);
      }
    }
    return failed;
  }

  /**
   * Removes the documents of entities that no longer exist or are no longer searchable, and returns
   * the ids whose document could not be removed from every write index.
   */
  public Set<UUID> removeProjectedDocuments(String entityType, List<UUID> ids) {
    Set<UUID> failed = new HashSet<>();
    IndexMapping indexMapping = entityIndexMap.get(entityType);
    if (ids.isEmpty() || indexMapping == null || !checkIfIndexingIsSupported(entityType)) {
      return failed;
    }
    for (UUID id : ids) {
      try {
        for (String writeIndex : getWriteIndexNames(indexMapping)) {
          searchClient.deleteEntity(writeIndex, id.toString());
        }
      } catch (Exception e) {
        LOG.warn("Removing the {} document {} failed", entityType, id, e);
        failed.add(id);
      }
    }
    return failed;
  }

  private void updateEntitiesIndexInternal(
      List<? extends EntityInterface<?>> entities,
      Map<UUID, Long> suppliedRelationshipRevisions,
      BiFunction<String, List<EntityInterface<?>>, List<EntityInterface<?>>> fieldLoader) {
    if (!nullOrEmpty(entities)) {
      Map<String, EntityInterface<?>> dedupedEntities = latestStatePerEntity(entities);
      if (!dedupedEntities.isEmpty()) {
        writeEntitiesBulk(dedupedEntities, suppliedRelationshipRevisions, fieldLoader);
      }
    }
  }

  // Keep only the latest state per (entityType, entityId) within the same bulk call.
  // This avoids repeated writes/propagation for duplicates in a single request.
  private static Map<String, EntityInterface<?>> latestStatePerEntity(
      List<? extends EntityInterface<?>> entities) {
    Map<String, EntityInterface<?>> dedupedEntities = new LinkedHashMap<>();
    for (EntityInterface<?> entity : entities) {
      if (entity == null || entity.getId() == null || entity.getEntityReference() == null) {
        continue;
      }
      String entityType = entity.getEntityReference().getType();
      if (nullOrEmpty(entityType)) {
        continue;
      }
      String key = entityType + ":" + entity.getId();
      dedupedEntities.remove(key);
      dedupedEntities.put(key, entity);
    }
    return dedupedEntities;
  }

  private void writeEntitiesBulk(
      Map<String, EntityInterface<?>> dedupedEntities,
      Map<UUID, Long> suppliedRelationshipRevisions,
      BiFunction<String, List<EntityInterface<?>>, List<EntityInterface<?>>> fieldLoader) {
    Map<UUID, Long> relationshipRevisions =
        suppliedRelationshipRevisions == null
            ? Map.of()
            : Map.copyOf(suppliedRelationshipRevisions);

    // Group entities by their actual type to ensure each goes to the correct index
    Map<String, List<EntityInterface<?>>> entitiesByType = new HashMap<>();
    for (EntityInterface<?> entity : dedupedEntities.values()) {
      if (entity == null
          || entity.getEntityReference() == null
          || !checkIfIndexingIsSupported(entity.getEntityReference().getType())) {
        continue;
      }

      if (refreshIfOntologyTerm(entity.getEntityReference())) {
        continue;
      }
      String actualType = entity.getEntityReference().getType();
      entitiesByType.computeIfAbsent(actualType, k -> new ArrayList<>()).add(entity);
    }

    int batchSize = 100;
    int maxConcurrentRequests = 5;
    long maxPayloadSizeBytes = SearchClusterMetrics.DEFAULT_BULK_PAYLOAD_SIZE_BYTES;
    List<EntityInterface<?>> propagationCandidates = new ArrayList<>();

    // Process each entity type separately to ensure correct index routing
    for (Map.Entry<String, List<EntityInterface<?>>> entry : entitiesByType.entrySet()) {
      String entityType = entry.getKey();
      List<EntityInterface<?>> typeEntities = new ArrayList<>();
      for (EntityInterface<?> entity : entry.getValue()) {
        if (Entity.isSearchIndexable(entity)) {
          typeEntities.add(entity);
        } else {
          // Mirror updateEntityIndex: a now-non-indexable entity (e.g. a memory flipped to
          // PRIVATE/SHARED) must have its stale document removed from the index.
          deleteEntityIndex(entity);
        }
      }
      if (typeEntities.isEmpty()) {
        continue;
      }
      Map<String, EntityInterface<?>> typeEntitiesById =
          typeEntities.stream()
              .collect(
                  Collectors.toUnmodifiableMap(
                      entity -> entity.getId().toString(), Function.identity()));
      Map<String, EntityInterface<?>> typeEntitiesByFqn =
          typeEntities.stream()
              .filter(entity -> !nullOrEmpty(entity.getFullyQualifiedName()))
              .collect(
                  Collectors.toUnmodifiableMap(
                      EntityInterface<?>::getFullyQualifiedName,
                      Function.identity(),
                      (first, ignored) -> first));

      if (!getSearchClient().isClientAvailable()) {
        for (EntityInterface<?> entity : typeEntities) {
          enqueueEntityRetry(entity, "updateEntitiesBulk: Search client unavailable");
        }
        continue;
      }
      if (!loadFieldsOnWriteOrRetry(entityType, typeEntities, "updateEntitiesBulk", fieldLoader)) {
        continue;
      }

      BulkSink bulkSink = null;
      boolean bulkWriteAttempted = false;
      boolean bulkWriteReturned = false;
      Set<String> failedEntityIds = ConcurrentHashMap.newKeySet();
      Set<String> failedEntityFqns = ConcurrentHashMap.newKeySet();
      AtomicInteger recordedBulkFailures = new AtomicInteger();
      try {
        bulkSink = createBulkSink(batchSize, maxConcurrentRequests, maxPayloadSizeBytes);
        bulkSink.setFailureCallback(
            (failedEntityType, failedEntityId, failedEntityFqn, errorMessage, stage) -> {
              recordedBulkFailures.incrementAndGet();
              if (!nullOrEmpty(failedEntityId)) {
                failedEntityIds.add(failedEntityId);
              }
              if (!nullOrEmpty(failedEntityFqn)) {
                failedEntityFqns.add(failedEntityFqn);
              }
              EntityInterface<?> failedEntity =
                  !nullOrEmpty(failedEntityId) ? typeEntitiesById.get(failedEntityId) : null;
              if (failedEntity == null && !nullOrEmpty(failedEntityFqn)) {
                failedEntity = typeEntitiesByFqn.get(failedEntityFqn);
              }
              String failureReason = "updateEntitiesBulk " + stage + ": " + errorMessage;
              if (failedEntity != null) {
                enqueueEntityRetry(failedEntity, failureReason);
              } else {
                SearchIndexRetryQueue.enqueue(
                    failedEntityId, failedEntityFqn, failedEntityType, failureReason);
              }
            });
        Map<String, Object> contextData = new HashMap<>();
        contextData.put(ReindexingUtil.ENTITY_TYPE_KEY, entityType);
        contextData.put(BulkSink.SCRIPTED_PARTIAL_UPDATES_CONTEXT_KEY, true);
        if (!relationshipRevisions.isEmpty()) {
          contextData.put(BulkSink.RELATIONSHIP_REVISIONS_CONTEXT_KEY, relationshipRevisions);
        }
        ReindexingUtil.populateDocBuildContext(contextData, entityType, typeEntities);
        bulkWriteAttempted = true;
        bulkSink.write(typeEntities, contextData);
        bulkWriteReturned = true;
        boolean completed = bulkSink.flushAndAwait(60); // Wait up to 60 seconds for completion
        StepStats sinkStats = bulkSink.getStats();
        if (!completed
            || recordedBulkFailures.get() > 0
            || (sinkStats != null
                && Optional.ofNullable(sinkStats.getFailedRecords()).orElse(0) > 0)) {
          throw new IOException(
              "Bulk entity update did not complete successfully for type " + entityType);
        }
        propagationCandidates.addAll(typeEntities);
      } catch (Exception e) {
        LOG.error("Error during bulk entity update in search index for type {}", entityType, e);
        boolean bulkSinkQuiescent = false;
        StepStats finalSinkStats = null;
        if (bulkSink != null) {
          bulkSinkQuiescent = closeBulkSinkAndCheckQuiescent(bulkSink);
          finalSinkStats = bulkSink.getStats();
          bulkSink = null;
        }
        if (!bulkWriteAttempted) {
          for (EntityInterface<?> entity : typeEntities) {
            try {
              Long relationshipRevision = relationshipRevisions.get(entity.getId());
              if (relationshipRevision == null) {
                updateEntityIndex(entity);
              } else {
                updateEntityIndex(entity, relationshipRevision);
              }
            } catch (Exception ex) {
              LOG.error(
                  "Error updating entity {} in search index", entity.getFullyQualifiedName(), ex);
            }
          }
        } else {
          Set<String> confirmedEntityIds = new HashSet<>();
          if (bulkWriteReturned && bulkSinkQuiescent && finalSinkStats != null) {
            addConfirmedPropagationCandidates(
                typeEntities,
                finalSinkStats,
                recordedBulkFailures.get(),
                failedEntityIds,
                failedEntityFqns,
                propagationCandidates,
                confirmedEntityIds);
          }
          for (EntityInterface<?> entity : typeEntities) {
            String entityId = entity.getId().toString();
            String entityFqn = entity.getFullyQualifiedName();
            if (confirmedEntityIds.contains(entityId)
                || failedEntityIds.contains(entityId)
                || (entityFqn != null && failedEntityFqns.contains(entityFqn))) {
              continue;
            }
            enqueueEntityRetry(
                entity,
                "updateEntitiesBulk: outcome unknown after bulk write; skipped stale fallback",
                e);
          }
        }
      } finally {
        if (bulkSink != null) {
          closeBulkSinkAndCheckQuiescent(bulkSink);
        }
      }
    }

    // One reconcile per parent type and fields for the whole write, not one per entity.
    InheritedReferenceReconciler.batch(
        () -> propagateEntitiesAfterBulkFlush(propagationCandidates));
    restampQueryCostRecords(propagationCandidates);
  }

  private boolean closeBulkSinkAndCheckQuiescent(BulkSink bulkSink) {
    try {
      bulkSink.close();
      return bulkSink.getActiveBulkRequestCount() == 0;
    } catch (Exception e) {
      LOG.warn("Error closing bulk sink", e);
      return false;
    }
  }

  private void addConfirmedPropagationCandidates(
      List<EntityInterface<?>> entities,
      StepStats sinkStats,
      int recordedFailures,
      Set<String> failedEntityIds,
      Set<String> failedEntityFqns,
      List<EntityInterface<?>> propagationCandidates,
      Set<String> confirmedEntityIds) {
    int failedRecords = Optional.ofNullable(sinkStats.getFailedRecords()).orElse(0);
    if (failedRecords == 0 && recordedFailures == 0) {
      propagationCandidates.addAll(entities);
      entities.forEach(entity -> confirmedEntityIds.add(entity.getId().toString()));
      return;
    }
    if (recordedFailures < failedRecords) {
      LOG.warn(
          "Skipping bulk propagation because only {} of {} failed records were identified",
          recordedFailures,
          failedRecords);
      return;
    }
    for (EntityInterface<?> entity : entities) {
      if (!failedEntityIds.contains(entity.getId().toString())
          && (entity.getFullyQualifiedName() == null
              || !failedEntityFqns.contains(entity.getFullyQualifiedName()))) {
        propagationCandidates.add(entity);
        confirmedEntityIds.add(entity.getId().toString());
      }
    }
  }

  void propagateEntitiesAfterBulkFlush(Iterable<EntityInterface<?>> entities) {
    int candidates = 0;
    int propagated = 0;
    long startTime = System.currentTimeMillis();

    for (EntityInterface<?> entity : entities) {
      if (entity == null || entity.getId() == null || entity.getEntityReference() == null) {
        continue;
      }
      String entityType = entity.getEntityReference().getType();
      if (!checkIfIndexingIsSupported(entityType)) {
        continue;
      }

      ChangeDescription incrementalChangeDescription = entity.getIncrementalChangeDescription();
      ChangeDescription changeDescription =
          !isNullOrEmptyChangeDescription(incrementalChangeDescription)
              ? incrementalChangeDescription
              : entity.getChangeDescription();
      refreshDependentChunkAccessOrRetry(entityType, entity, changeDescription);

      if (!requiresPropagation(changeDescription, entityType, entity)) {
        continue;
      }

      candidates++;
      try {
        IndexMapping indexMapping = entityIndexMap.get(entityType);
        propagateEntitySearchChanges(entity, entityType, changeDescription, indexMapping);
        propagated++;
      } catch (Exception e) {
        LOG.error(
            "Error propagating bulk search updates for entity {} of type {}; it goes to the search "
                + "retry queue",
            entity.getId(),
            entityType,
            e);
        Metrics.counter(
                "search.index.propagation.failed",
                Tags.of("entity_type", entityType, "operation", "bulk_update"))
            .increment();
        enqueueEntityRetry(entity, "propagateEntitiesAfterBulkFlush", e);
      }
    }

    if (candidates > 0) {
      LOG.info(
          "Bulk propagation phase completed: candidates={}, propagated={}, durationMs={}",
          candidates,
          propagated,
          System.currentTimeMillis() - startTime);
    }
  }

  // One entity's failed check, such as a database error reading its test cases, must not end the
  // batch: the entities after it still propagate, and this one is replayed from the retry queue.
  private void refreshDependentChunkAccessOrRetry(
      String entityType, EntityInterface<?> entity, ChangeDescription changeDescription) {
    try {
      refreshDependentChunkAccess(entityType, entity, changeDescription);
    } catch (Exception e) {
      LOG.error(
          "Could not refresh the dependent chunks of entity {} of type {}; queued for retry",
          entity.getId(),
          entityType,
          e);
      queueDependentChunkAccessRetry(entity, e);
    }
  }

  void queueDependentChunkAccessRetry(EntityInterface<?> entity, Exception failure) {
    enqueueEntityRetry(entity, "refreshDependentChunkAccess", failure);
  }

  /**
   * Replays a queued change. The parent the caller passes was loaded before the children were
   * reindexed, which can take minutes, so the replay is built from the parent read again from the
   * database just before it is sent; a change made after that read is caught when the replay's
   * tasks finish (ADR:2026-11-03-a-failed-background-propagation-is-replayed).
   *
   * @param claim the retry row the change was read from, which its chunk refreshes and reconcile
   *     report to
   * @return whether such a reconcile was queued and will report to {@code claim}; when not, the
   *     replay is done once this returns
   */
  boolean propagateEntityAfterRetry(
      final EntityInterface<?> entity,
      final ChangeDescription propagationChangeDescription,
      final InheritedReferenceReconciler.ReplayClaim claim)
      throws IOException {
    boolean reconcileQueued = false;
    if (entity != null && entity.getEntityReference() != null) {
      refreshDependentChunkAccess(
          entity.getEntityReference().getType(), entity, propagationChangeDescription, claim);
    }
    if (isReplayable(entity, propagationChangeDescription)) {
      String entityType = entity.getEntityReference().getType();
      IndexMapping indexMapping = entityIndexMap.get(entityType);
      refreshChildIndices(indexMapping);
      Optional<EntityInterface<?>> current = reloadForReplay(entity);
      if (current.isPresent()) {
        reconcileQueued =
            replayFromCurrentParent(
                current.get(), propagationChangeDescription, indexMapping, claim);
      }
    }
    return reconcileQueued;
  }

  private boolean isReplayable(EntityInterface<?> entity, ChangeDescription queuedChange) {
    return entity != null
        && entity.getId() != null
        && entity.getEntityReference() != null
        && checkIfIndexingIsSupported(entity.getEntityReference().getType())
        && requiresPropagation(queuedChange, entity.getEntityReference().getType(), entity);
  }

  private boolean replayFromCurrentParent(
      final EntityInterface<?> parent,
      final ChangeDescription queuedChange,
      final IndexMapping indexMapping,
      final InheritedReferenceReconciler.ReplayClaim claim)
      throws IOException {
    boolean reconcileQueued = false;
    String entityType = parent.getEntityReference().getType();
    ChangeDescription replayed =
        withoutValuesChangedSince(reconcileQueuedTagChanges(parent, queuedChange), parent);
    if (requiresPropagation(replayed, entityType, parent)) {
      propagateEntitySearchChanges(
          new PropagatedChange(
              entityType,
              parent.getId().toString(),
              parent,
              replayed,
              Origin.REPLAY,
              Set.of(),
              claim),
          indexMapping);
      reconcileQueued = reconcileReplayed(parent, claim);
    }
    return reconcileQueued;
  }

  // A replay reconciles every reference list its level passes down, not only those its queued
  // change names: a change queued on a parent's retry row joins the one waiting there, but replaces
  // the change of a row that has used its attempts, so an owner change can be replaced by a later
  // domain change of the same parent.
  private boolean reconcileReplayed(
      final EntityInterface<?> parent, final InheritedReferenceReconciler.ReplayClaim claim) {
    final String entityType = parent.getEntityReference().getType();
    final String fqn = parent.getFullyQualifiedName();
    // A reconciled type's own document is written too: a page of a level above that read it before
    // a move that leaves its updatedAt can write the older domain after the replay's reindex.
    final boolean writesOwn = InheritedReferenceListPropagation.isReconciled(entityType);
    final Set<String> fields =
        (InheritedReferenceListPropagation.hasDescendants(entityType) || writesOwn) && fqn != null
            ? InheritedReferenceListPropagation.referenceFields(
                entityType, referenceListFields(entityType))
            : Set.of();
    final UUID own = writesOwn ? parent.getId() : null;
    return !fields.isEmpty()
        && inheritedReferences.schedule(
            new InheritedReferenceReconciler.Reconcile(
                entityType,
                List.of(InheritedReferenceReconciler.Parent.replayed(fqn, own, claim)),
                fields,
                Set.of()),
            () ->
                own != null
                    || inheritedReferenceLists.hasDescendantsToWrite(entityType, fqn, Set.of()));
  }

  /**
   * A table owner or domain change, or a replay of one, that did not write its column documents
   * has its reconcile write the table's own document and those columns from a read of the table. A column document carries its table's
   * owners and domains without the inherited mark, which the plain update-by-query looks for and so
   * would leave them as they were; a retry-worker reindex of a table without test suites writes the
   * table's document only.
   */
  private boolean writesOwnColumns(final String entityType, final Set<String> childAliasesWritten) {
    return Entity.TABLE.equals(entityType)
        && !childAliasesWritten.contains(Entity.TABLE_COLUMN)
        && columnIndexMappingIfEnabled() != null;
  }

  private Set<String> referenceListFields(final String entityType) {
    return fieldNames(
        inheritedReferenceRepositories.apply(entityType).getSearchPropagationDescriptors(),
        descriptor -> descriptor.propagationType() == PropagationType.ENTITY_REFERENCE_LIST);
  }

  // Past the entity caches, with the fields the parent's own document is built from.
  private static Optional<EntityInterface<?>> reloadForReplay(EntityInterface<?> parent) {
    String entityType = parent.getEntityReference().getType();
    Optional<EntityInterface<?>> current;
    try {
      current =
          Optional.ofNullable(
              Entity.getEntity(
                  entityType,
                  parent.getId(),
                  String.join(",", ReindexingUtil.getSearchIndexFields(entityType)),
                  Include.ALL,
                  false));
    } catch (EntityNotFoundException e) {
      LOG.debug("Not replaying the propagation of {}: it was deleted", parent.getId());
      current = Optional.empty();
    }
    return current;
  }

  /**
   * Owners, domains, data products and followers are taken from the parent and tags reconciled
   * against it; the other fields carry their value in the queued change. When the parent's value
   * of such a field is no longer the one the queued change set, a later change set it, and that
   * change's own propagation writes it: replaying the queued value would put an older one back.
   */
  private ChangeDescription withoutValuesChangedSince(
      ChangeDescription queuedChange, EntityInterface<?> parent) {
    Map<String, PropagationDescriptor> descriptors =
        Entity.getEntityRepository(parent.getEntityReference().getType())
            .getSearchPropagationDescriptors()
            .stream()
            .collect(Collectors.toMap(PropagationDescriptor::fieldName, Function.identity()));
    queuedChange.setFieldsAdded(
        stillCurrent(queuedChange.getFieldsAdded(), descriptors, parent, true));
    queuedChange.setFieldsUpdated(
        stillCurrent(queuedChange.getFieldsUpdated(), descriptors, parent, true));
    queuedChange.setFieldsDeleted(
        stillCurrent(queuedChange.getFieldsDeleted(), descriptors, parent, false));
    return queuedChange;
  }

  private static final Set<PropagationDescriptor.PropagationType> REPLAYED_FROM_THE_QUEUE =
      EnumSet.of(
          PropagationDescriptor.PropagationType.SIMPLE_VALUE,
          PropagationDescriptor.PropagationType.NESTED_FIELD,
          PropagationDescriptor.PropagationType.RAW_REPLACE,
          PropagationDescriptor.PropagationType.ENTITY_REFERENCE);

  private static List<FieldChange> stillCurrent(
      List<FieldChange> changes,
      Map<String, PropagationDescriptor> descriptors,
      EntityInterface<?> parent,
      boolean setsValue) {
    return listOrEmpty(changes).stream()
        .filter(
            change ->
                !isReplayedFromTheQueue(descriptors.get(change.getName()))
                    || QueuedFieldValue.isStillOn(parent, change, setsValue))
        .toList();
  }

  private static boolean isReplayedFromTheQueue(PropagationDescriptor descriptor) {
    return descriptor != null && REPLAYED_FROM_THE_QUEUE.contains(descriptor.propagationType());
  }

  // Read past the entity caches: another server may have changed the parent.
  private static Long lastChangeOf(EntityInterface<?> parent) {
    Long updatedAt;
    try {
      EntityInterface<?> current =
          Entity.getEntity(
              parent.getEntityReference().getType(), parent.getId(), "", Include.ALL, false);
      updatedAt = current.getUpdatedAt();
    } catch (EntityNotFoundException e) {
      updatedAt = null;
    }
    return updatedAt;
  }

  // The retry worker reindexes the parent's children just before this replay, and an
  // update-by-query reads only refreshed documents: without a refresh it would skip every child it
  // just rewrote as a version conflict, be reported incomplete and be queued again.
  private void refreshChildIndices(IndexMapping indexMapping) {
    for (String childIndex : clusterChildAliasesOf(indexMapping)) {
      try {
        searchClient.refreshIndex(childIndex);
      } catch (IOException | RuntimeException e) {
        LOG.warn(
            "Could not refresh {} before replaying a propagation; the replay may skip the children"
                + " just reindexed there: {}",
            childIndex,
            e.getMessage());
      }
    }
  }

  /**
   * A retry is processed from a fresh database snapshot, but its propagation context records the
   * delta that originally failed. The entity can change again while that retry is pending. Replaying
   * an old add after the tag was removed (or an old delete after it was re-added) would make child
   * documents stale immediately after the retry reindexed the current entity state.
   *
   * <p>Keep an add only while the parent still carries that tag, and keep a delete only while it no
   * longer does. Other propagated fields retain their original retry context. The returned copy is
   * safe to rewrite without mutating the context decoded from the queue.
   */
  private ChangeDescription reconcileQueuedTagChanges(
      EntityInterface<?> entity, ChangeDescription queuedChange) {
    if (queuedChange == null) {
      return null;
    }

    ChangeDescription reconciled = JsonUtils.deepCopy(queuedChange, ChangeDescription.class);
    List<TagLabel> currentTags = listOrEmpty(entity.getTags());
    reconciled.setFieldsAdded(
        replayTagDelta(
            reconciled.getFieldsAdded(), reconciled.getFieldsUpdated(), currentTags, true));
    reconciled.setFieldsDeleted(
        replayTagDelta(
            reconciled.getFieldsDeleted(), reconciled.getFieldsUpdated(), currentTags, false));
    reconciled.setFieldsUpdated(withoutTagChanges(reconciled.getFieldsUpdated()));
    return reconciled;
  }

  private List<FieldChange> replayTagDelta(
      List<FieldChange> changes,
      List<FieldChange> updates,
      List<TagLabel> currentTags,
      boolean added) {
    // All tag fragments share the same search parameter for adds or deletes.
    List<TagLabel> tags =
        Stream.concat(listOrEmpty(changes).stream(), listOrEmpty(updates).stream())
            .filter(change -> Entity.FIELD_TAGS.equals(change.getName()))
            .map(change -> added ? change.getNewValue() : change.getOldValue())
            .flatMap(value -> currentTagDelta(value, currentTags, added).stream())
            .distinct()
            .toList();
    List<FieldChange> fields = withoutTagChanges(changes);
    if (!tags.isEmpty()) {
      FieldChange delta = new FieldChange().withName(Entity.FIELD_TAGS);
      fields.add(added ? delta.withNewValue(tags) : delta.withOldValue(tags));
    }
    return fields;
  }

  private static List<FieldChange> withoutTagChanges(List<FieldChange> changes) {
    return listOrEmpty(changes).stream()
        .filter(change -> !Entity.FIELD_TAGS.equals(change.getName()))
        .collect(Collectors.toCollection(ArrayList::new));
  }

  private List<TagLabel> currentTagDelta(
      Object queuedValue, List<TagLabel> currentTags, boolean tagMustExist) {
    if (queuedValue == null) {
      return List.of();
    }
    return JsonUtils.readOrConvertValues(queuedValue, TagLabel.class).stream()
        .filter(queuedTag -> currentTagsContain(currentTags, queuedTag) == tagMustExist)
        .toList();
  }

  private boolean currentTagsContain(List<TagLabel> currentTags, TagLabel queuedTag) {
    return currentTags.stream()
        .anyMatch(
            currentTag ->
                Objects.equals(currentTag.getTagFQN(), queuedTag.getTagFQN())
                    && Objects.equals(currentTag.getSource(), queuedTag.getSource()));
  }

  private void propagateEntitySearchChanges(
      EntityInterface<?> entity,
      String entityType,
      ChangeDescription changeDescription,
      IndexMapping indexMapping)
      throws IOException {
    propagateEntitySearchChanges(
        new PropagatedChange(
            entityType,
            entity.getId().toString(),
            entity,
            changeDescription,
            Origin.CHANGE,
            Set.of()),
        indexMapping);
  }

  private void propagateEntitySearchChanges(PropagatedChange propagated, IndexMapping indexMapping)
      throws IOException {
    EntityInterface<?> entity = propagated.entity();
    String entityType = propagated.entityType();
    ChangeDescription changeDescription = propagated.change();
    if (propagated.origin() == Origin.CHANGE && propagated.childAliasesWritten().isEmpty()) {
      propagateInheritedFieldsToChildren(
          entityType, propagated.entityId(), changeDescription, indexMapping, entity);
    } else {
      propagateInheritedFieldsToChildren(propagated, indexMapping);
    }
    propagateGlossaryTags(entityType, entity.getFullyQualifiedName(), changeDescription);
    propagateCertificationTags(entityType, entity, changeDescription);
    propagateServiceStyle(entityType, entity, changeDescription);
    propagateToRelatedEntities(entityType, changeDescription, indexMapping, entity);
    if (changesTestResultDomains(entityType, changeDescription)) {
      if (propagated.origin() == Origin.REPLAY) {
        TestCaseResultDomains.replay(this, entity.getEntityReference());
      } else {
        TestCaseResultDomains.afterChange(this, entity.getEntityReference());
      }
    }
  }

  private void enqueueEntityRetry(EntityInterface<?> entity, String failureReason) {
    if (entity == null) {
      return;
    }
    ChangeDescription changeDescription = getEffectiveChangeDescription(entity);
    if (!isNullOrEmptyChangeDescription(changeDescription)) {
      SearchIndexRetryQueue.enqueueWithPropagation(entity, changeDescription, failureReason);
      return;
    }
    String entityType =
        entity.getEntityReference() != null ? entity.getEntityReference().getType() : "";
    SearchIndexRetryQueue.enqueue(
        entity.getId() != null ? entity.getId().toString() : null,
        entity.getFullyQualifiedName(),
        entityType,
        failureReason);
  }

  private void enqueueEntityRetry(EntityInterface<?> entity, String operation, Throwable failure) {
    if (entity == null) {
      return;
    }
    ChangeDescription changeDescription = getEffectiveChangeDescription(entity);
    if (!isNullOrEmptyChangeDescription(changeDescription)) {
      SearchIndexRetryQueue.enqueueWithPropagation(entity, changeDescription, operation, failure);
      return;
    }
    SearchIndexRetryQueue.enqueue(entity, operation, failure);
  }

  /**
   * Copies of {@code entities} carrying the fields their index loads on write, so a count computed
   * on read is not indexed as 0. The callers' entities, and so the API responses, are untouched. A
   * type that declares none gets the same list back, with no copy and no read.
   *
   * <p>ADR:2026-10-29-search-documents-load-computed-counts-on-every-write
   */
  private <E extends EntityInterface<?>> List<E> withFieldsLoadedOnWrite(
      String entityType, List<E> entities) {
    Set<String> fields = searchIndexFactory.getFieldsLoadedOnWriteFor(entityType);
    List<E> result = entities;
    if (!fields.isEmpty() && !entities.isEmpty()) {
      EntityRepository<?> repository = Entity.getEntityRepository(entityType);
      result = entities.stream().map(SearchRepository::copyOf).toList();
      repository.loadFieldsForSearchIndex(result, fields);
    }
    return result;
  }

  /**
   * {@code entities}, carrying every field their index reads. Only the fields the import did not
   * load are read, onto the entities themselves (e.g. a table's usage, not its columns): the import
   * has recorded its change events and drops them after this write. A type with such a field that
   * has no fetcher is reloaded as a reindex loads it, on copies, keeping what the import loaded (e.g.
   * a user's personas), which that reload clears.
   */
  @SuppressWarnings("unchecked")
  private List<EntityInterface<?>> withEveryIndexedField(
      String entityType, List<EntityInterface<?>> entities) {
    EntityRepository<EntityInterface<?>> repository =
        (EntityRepository<EntityInterface<?>>) Entity.getEntityRepository(entityType);
    return repository.loadUnsetFieldsForSearchIndex(
            entities, searchIndexFactory.getFieldsLoadedOnWriteFor(entityType))
        ? entities
        : withEveryFieldReloaded(repository, entities);
  }

  private static List<EntityInterface<?>> withEveryFieldReloaded(
      EntityRepository<EntityInterface<?>> repository, List<EntityInterface<?>> entities) {
    List<EntityInterface<?>> copies =
        entities.stream().<EntityInterface<?>>map(SearchRepository::copyOf).toList();
    repository.hydrateForSearchIndex(copies);
    return IntStream.range(0, copies.size())
        .<EntityInterface<?>>mapToObj(i -> withLoadedFields(copies.get(i), entities.get(i)))
        .toList();
  }

  /** {@code hydrated}, with the fields it lost taken from {@code loaded}, the entity it copies. */
  @SuppressWarnings("unchecked")
  private static <E extends EntityInterface<?>> E withLoadedFields(
      E hydrated, EntityInterface<?> loaded) {
    ObjectNode fields = (ObjectNode) JsonUtils.valueToTree(hydrated);
    List<Map.Entry<String, JsonNode>> lost =
        JsonUtils.valueToTree(loaded).properties().stream()
            .filter(field -> !field.getValue().isNull() && !fields.hasNonNull(field.getKey()))
            .toList();
    lost.forEach(field -> fields.set(field.getKey(), field.getValue()));
    return lost.isEmpty() ? hydrated : (E) JsonUtils.treeToValue(fields, hydrated.getClass());
  }

  private EntityInterface<?> withFieldsLoadedOnWrite(String entityType, EntityInterface<?> entity) {
    return withFieldsLoadedOnWrite(entityType, List.of(entity)).getFirst();
  }

  @SuppressWarnings("unchecked")
  private static <E extends EntityInterface<?>> E copyOf(E entity) {
    return (E) JsonUtils.deepCopy(entity, entity.getClass());
  }

  /**
   * Swaps each entity for its copy with the fields loaded on write, in one batched read. When the
   * load fails the batch is queued for retry, which re-reads every reindex field, instead of being
   * written with zeros or not written at all.
   */
  private boolean loadFieldsOnWriteOrRetry(
      String entityType,
      List<EntityInterface<?>> entities,
      String operation,
      BiFunction<String, List<EntityInterface<?>>, List<EntityInterface<?>>> fieldLoader) {
    boolean loaded = true;
    try {
      List<EntityInterface<?>> copies = fieldLoader.apply(entityType, entities);
      for (int i = 0; i < copies.size(); i++) {
        entities.set(i, copies.get(i));
      }
    } catch (RuntimeException e) {
      LOG.warn(
          "{}: loading fields on write failed for {} {} entities",
          operation,
          entities.size(),
          entityType,
          e);
      entities.forEach(entity -> enqueueEntityRetry(entity, operation, e));
      loaded = false;
    }
    return loaded;
  }

  /**
   * Indexes the entities a CSV import wrote. An import loads only the fields it can write, so every
   * other indexed field (e.g. usage, a table's test suite) is loaded first instead of being blanked.
   */
  public void updateEntitiesBulk(List<? extends EntityInterface<?>> entities) {
    updateEntitiesIndexInternal(entities, Map.of(), this::withEveryIndexedField);
  }

  /**
   * Bulk updates domain references for assets when a data product's domain changes. This is more
   * efficient than updating each entity individually as it uses a single update-by-query operation.
   *
   * @param dataProductFqn the fully qualified name of the data product
   * @param oldDomainFqns list of old domain FQNs to remove from assets
   * @param newDomains list of new domain references to add to assets
   */
  public void updateAssetDomainsForDataProduct(
      String dataProductFqn, List<String> oldDomainFqns, List<EntityReference> newDomains) {
    if (deferSearchWrite(
        new DeferredSearchWrite(
            () -> updateAssetDomainsForDataProduct(dataProductFqn, oldDomainFqns, newDomains),
            "updateAssetDomainsForDataProduct",
            null,
            dataProductFqn,
            null))) {
      return;
    }
    Timer.Sample s = RequestLatencyContext.startSearchOperation();
    if (!getSearchClient().isClientAvailable()) {
      SearchIndexRetryQueue.enqueue(
          null, dataProductFqn, "updateAssetDomainsForDataProduct: Search client unavailable");
      return;
    }
    try {
      getSearchClient().updateAssetDomainsForDataProduct(dataProductFqn, oldDomainFqns, newDomains);
    } catch (Exception e) {
      SearchIndexRetryQueue.enqueue(
          null,
          dataProductFqn,
          SearchIndexRetryQueue.failureReason("updateAssetDomainsForDataProduct", e));
    } finally {
      RequestLatencyContext.endSearchOperation(s);
    }
  }

  public void updateAssetDomainsByIds(
      List<UUID> assetIds, List<String> oldDomainFqns, List<EntityReference> newDomains) {
    if (deferSearchWrite(
        new DeferredSearchWrite(
            () -> updateAssetDomainsByIds(assetIds, oldDomainFqns, newDomains),
            "updateAssetDomainsByIds",
            null,
            null,
            null))) {
      return;
    }
    Timer.Sample s = RequestLatencyContext.startSearchOperation();

    if (!getSearchClient().isClientAvailable()) {
      for (UUID assetId : listOrEmpty(assetIds)) {
        SearchIndexRetryQueue.enqueue(
            assetId != null ? assetId.toString() : null,
            null,
            "updateAssetDomainsByIds: Search client unavailable");
      }
      return;
    }
    try {
      getSearchClient().updateAssetDomainsByIds(assetIds, oldDomainFqns, newDomains);
    } catch (Exception e) {
      for (UUID assetId : listOrEmpty(assetIds)) {
        SearchIndexRetryQueue.enqueue(
            assetId != null ? assetId.toString() : null,
            null,
            SearchIndexRetryQueue.failureReason("updateAssetDomainsByIds", e));
      }
    } finally {
      RequestLatencyContext.endSearchOperation(s);
    }
  }

  public void updateDomainFqnByPrefix(String oldFqn, String newFqn) {
    if (deferSearchWrite(
        new DeferredSearchWrite(
            () -> updateDomainFqnByPrefix(oldFqn, newFqn),
            "updateDomainFqnByPrefix",
            null,
            newFqn,
            null))) {
      return;
    }
    Timer.Sample s = RequestLatencyContext.startSearchOperation();
    if (!getSearchClient().isClientAvailable()) {
      SearchIndexRetryQueue.enqueue(
          null, newFqn, "updateDomainFqnByPrefix: Search client unavailable");
      return;
    }
    try {
      getSearchClient().updateDomainFqnByPrefix(oldFqn, newFqn);
    } catch (Exception e) {
      SearchIndexRetryQueue.enqueue(
          null, newFqn, SearchIndexRetryQueue.failureReason("updateDomainFqnByPrefix", e));
    } finally {
      RequestLatencyContext.endSearchOperation(s);
    }
  }

  public void updateAssetDomainFqnByPrefix(String oldFqn, String newFqn) {
    if (deferSearchWrite(
        new DeferredSearchWrite(
            () -> updateAssetDomainFqnByPrefix(oldFqn, newFqn),
            "updateAssetDomainFqnByPrefix",
            null,
            newFqn,
            null))) {
      return;
    }
    Timer.Sample s = RequestLatencyContext.startSearchOperation();

    if (!getSearchClient().isClientAvailable()) {
      SearchIndexRetryQueue.enqueue(
          null, newFqn, "updateAssetDomainFqnByPrefix: Search client unavailable");
      return;
    }
    try {
      getSearchClient().updateAssetDomainFqnByPrefix(oldFqn, newFqn);
    } catch (Exception e) {
      SearchIndexRetryQueue.enqueue(
          null, newFqn, SearchIndexRetryQueue.failureReason("updateAssetDomainFqnByPrefix", e));
    } finally {
      RequestLatencyContext.endSearchOperation(s);
    }
  }

  public boolean checkIfIndexingIsSupported(String entityType) {
    IndexMapping indexMapping = entityIndexMap.get(entityType);
    if (indexMapping == null) {
      LOG.debug("Index mapping is not supported for entity type: {}", entityType);
      return false;
    }
    return true;
  }

  /**
   * Targeted partial update of a single field in an entity's search document via a Painless script,
   * without rebuilding the whole document. Used to keep a derived denormalized field fresh when a
   * related entity changes. The ES write is routed through {@link #deferIfFlushScopeActive} so it is
   * drained after commit when a flush scope is open, never blocking while a DB connection is held.
   */
  public void updateEntityFieldInSearch(
      String entityType, String entityId, String entityFqn, String field, Object value) {
    if (!checkIfIndexingIsSupported(entityType)) {
      return;
    }
    IndexMapping indexMapping = entityIndexMap.get(entityType);
    Map<String, Object> params = new HashMap<>();
    params.put(field, value);
    List<String> indexNames = getWriteIndexNames(indexMapping);
    // The update is a scripted upsert: without the noop a missing doc would be created holding
    // only this field — a nameless stub that surfaces in search.
    String script =
        String.format(
            "if (ctx.op == 'create') { ctx.op = 'noop'; } else { ctx._source.%s = params.%s; }",
            field, field);
    deferIfFlushScopeActive(
        () -> {
          for (String indexName : indexNames) {
            searchClient.updateEntity(indexName, entityId, params, script);
          }
        },
        "updateEntityFieldInSearch:" + field,
        entityId,
        entityFqn,
        entityType);
  }

  /**
   * Determines if changes require propagation to child entities.
   * Only propagate when fields that actually affect children have been modified.
   */
  private boolean requiresPropagation(
      ChangeDescription changeDescription, String entityType, EntityInterface<?> entity) {
    if (changeDescription == null) return false;

    EntityRepository<? extends EntityInterface<?>> repository =
        Entity.getEntityRepository(entityType);
    Set<String> propagatedFields =
        repository.getSearchPropagationDescriptors().stream()
            .map(PropagationDescriptor::fieldName)
            .collect(Collectors.toSet());

    return Stream.of(
                changeDescription.getFieldsAdded(),
                changeDescription.getFieldsUpdated(),
                changeDescription.getFieldsDeleted())
            .flatMap(List::stream)
            .anyMatch(field -> propagatedFields.contains(field.getName()))
        || changesTestResultDomains(entityType, changeDescription);
  }

  public void propagateInheritedFieldsToChildren(
      String entityType,
      String entityId,
      ChangeDescription changeDescription,
      IndexMapping indexMapping,
      EntityInterface<?> entity)
      throws IOException {
    propagateInheritedFieldsToChildren(
        new PropagatedChange(
            entityType, entityId, entity, changeDescription, Origin.CHANGE, Set.of()),
        indexMapping);
  }

  /**
   * A parent's change as it is propagated: whether it is the change itself or a replay, and the
   * child aliases the change already wrote from the parent, which its propagation leaves alone (a
   * second update-by-query over the same documents would conflict with the first).
   */
  private record PropagatedChange(
      String entityType,
      String entityId,
      EntityInterface<?> entity,
      ChangeDescription change,
      Origin origin,
      Set<String> childAliasesWritten,
      InheritedReferenceReconciler.ReplayClaim claim) {
    PropagatedChange(
        final String entityType,
        final String entityId,
        final EntityInterface<?> entity,
        final ChangeDescription change,
        final Origin origin,
        final Set<String> childAliasesWritten) {
      this(entityType, entityId, entity, change, origin, childAliasesWritten, null);
    }
  }

  private void propagateInheritedFieldsToChildren(
      PropagatedChange propagated, IndexMapping indexMapping) throws IOException {
    String entityType = propagated.entityType();
    if (propagated.change() != null
        && (!nullOrEmpty(indexMapping.getChildAliases())
            || InheritedReferenceListPropagation.hasDescendants(entityType))) {
      if (entityType.equalsIgnoreCase(Entity.DOMAIN)) {
        Pair<String, Map<String, Object>> updates =
            getInheritedFieldChanges(
                propagated.change(), propagated.entity(), entityType, descriptor -> true);
        if (hasScript(updates)) {
          propagateToDomainChildren(propagated.entityId(), indexMapping, updates);
        }
        // A sub-domain inherits its parent's owners, and a data product its domain's, at every
        // level below the domain that changed: every sub-domain is listed, then its data products.
        refreshChildChunkAccess(
            propagated,
            List.of(domainDataProducts(propagated.entityId())),
            List.of(subDomainsOf(propagated.entityId())));
      } else {
        propagateToEntityChildren(propagated, indexMapping);
      }
    }
  }

  // A child index gets only the fields whose descriptor reaches it, and of a tag list only the
  // inherited terms when its descriptor says so, so children that see the change differently are
  // updated by requests of their own. Time-series children get only the tag changes. The requests
  // of one change are checked together, as one outcome.
  private void propagateToEntityChildren(PropagatedChange propagated, IndexMapping indexMapping)
      throws IOException {
    String entityType = propagated.entityType();
    EntityInterface<?> entity = propagated.entity();
    ChangeDescription changeDescription = propagated.change();
    Pair<String, String> parentMatch =
        new ImmutablePair<>(resolveParentFieldName(entityType), propagated.entityId());
    reconcileInheritedReferenceLists(propagated);
    List<String> taskIds = new ArrayList<>();
    for (Map.Entry<ChildView, List<String>> group :
        childAliasesByView(entityType, indexMapping, propagated.childAliasesWritten()).entrySet()) {
      ChildView view = group.getKey();
      Pair<String, Map<String, Object>> updates =
          getInheritedFieldChanges(
              withOnlyInheritedTerms(changeDescription, view.inheritedTermsOnlyFields()),
              entity,
              entityType,
              descriptor -> !view.skippedFields().contains(descriptor.fieldName()));
      if (hasScript(updates)) {
        taskIds.add(
            searchClient.updateChildrenInBackground(
                childWriteTargets(group.getValue()), parentMatch, updates));
      }
    }
    propagationCheck.watch(taskIds, entity, changeDescription, propagated.origin());
    Pair<String, Map<String, Object>> updates =
        getInheritedFieldChanges(
            changeDescription,
            entity,
            entityType,
            descriptor -> descriptor.propagationType() == PropagationType.TAG_LABEL_LIST);
    if (hasScript(updates)) {
      propagateTagChangesToTimeSeriesChildren(indexMapping, parentMatch, updates);
    }
    refreshChildChunkAccess(
        propagated, embeddedChildrenOf(entityType, propagated.entityId(), indexMapping));
  }

  // Queued, not run: a wide change rewrites its descendants a page at a time for minutes. A parent
  // with no descendant to write takes no slot of the queue, unless it writes its own documents
  // (writesOwnColumns). A replay queues its own reconcile, which reports to the retry row it came
  // from (reconcileReplayed).
  private void reconcileInheritedReferenceLists(final PropagatedChange propagated) {
    if (propagated.origin() == Origin.CHANGE
        && InheritedReferenceListPropagation.hasDescendants(propagated.entityType())) {
      final ChangeDescription change = propagated.change();
      final Set<String> changedFields =
          Stream.of(change.getFieldsAdded(), change.getFieldsUpdated(), change.getFieldsDeleted())
              .flatMap(List::stream)
              .map(FieldChange::getName)
              .collect(Collectors.toSet());
      changedFields.retainAll(referenceListFields(propagated.entityType()));
      final Set<String> fields =
          InheritedReferenceListPropagation.referenceFields(propagated.entityType(), changedFields);
      final String fqn = propagated.entity().getFullyQualifiedName();
      if (!fields.isEmpty() && fqn != null) {
        final UUID own =
            writesOwnColumns(propagated.entityType(), propagated.childAliasesWritten())
                ? propagated.entity().getId()
                : null;
        inheritedReferences.schedule(
            new InheritedReferenceReconciler.Reconcile(
                propagated.entityType(),
                List.of(
                    new InheritedReferenceReconciler.Parent(
                        fqn, own, requeueOf(propagated, fields))),
                fields,
                propagated.childAliasesWritten()),
            () ->
                own != null
                    || inheritedReferenceLists.hasDescendantsToWrite(
                        propagated.entityType(), fqn, propagated.childAliasesWritten()));
      }
    }
  }

  // What the retry of a queued change needs: the parent's reference and the changes of the fields
  // the reconcile writes, not the parent entity nor the rest of its change (a table update from
  // ingestion carries its column diffs), which the queue would otherwise keep until the change
  // runs.
  // The other fields reached the children through the change's own update-by-query; when that
  // failed, their replay waits on the same retry row, and the queue joins this change to it
  // rather than replacing it (SearchIndexRetryQueue).
  private static Runnable requeueOf(final PropagatedChange propagated, final Set<String> fields) {
    final EntityReference parent =
        new EntityReference()
            .withId(propagated.entity().getId())
            .withType(propagated.entityType())
            .withFullyQualifiedName(propagated.entity().getFullyQualifiedName());
    final ChangeDescription change = onlyFields(propagated.change(), fields);
    return () ->
        SearchIndexRetryQueue.enqueueWithPropagation(
            parent, change, InheritedReferenceReconciler.REQUEUE_REASON);
  }

  private static ChangeDescription onlyFields(
      final ChangeDescription change, final Set<String> fields) {
    final Predicate<FieldChange> kept = fieldChange -> fields.contains(fieldChange.getName());
    return new ChangeDescription()
        .withPreviousVersion(change.getPreviousVersion())
        .withFieldsAdded(listOrEmpty(change.getFieldsAdded()).stream().filter(kept).toList())
        .withFieldsUpdated(listOrEmpty(change.getFieldsUpdated()).stream().filter(kept).toList())
        .withFieldsDeleted(listOrEmpty(change.getFieldsDeleted()).stream().filter(kept).toList());
  }

  void reconcileInheritedReferences(final InheritedReferenceReconciler.Reconcile reconcile)
      throws IOException {
    inheritedReferenceLists.reconcile(reconcile, nestedChunkRefresh(reconcile));
  }

  // A nested glossary term is matched by no parent field of a term above its parent, so the chunk
  // refresh that lists a parent's children misses it; its chunks are refreshed from the pages the
  // reconcile wrote. The other hierarchies' children carry every ancestor's id.
  private Consumer<List<EntityReference>> nestedChunkRefresh(
      final InheritedReferenceReconciler.Reconcile reconcile) {
    return Entity.GLOSSARY_TERM.equals(reconcile.parentType())
        ? page ->
            childChunkAccess.schedule(
                ChildChunkAccessRefresh.Refresh.ofEntities(
                    page, reconcile::requeue, reconcile::released))
        : page -> {};
  }

  private void refreshChildChunkAccess(
      final PropagatedChange propagated, final List<ChildChunkAccessRefresh.Children> children) {
    refreshChildChunkAccess(propagated, children, List.of());
  }

  private void refreshChildChunkAccess(
      final PropagatedChange propagated,
      final List<ChildChunkAccessRefresh.Children> children,
      final List<ChildChunkAccessRefresh.Listing> listings) {
    if (ChildChunkAccessRefresh.changesChunkAccess(propagated.change())) {
      scheduleChildChunkAccess(
          propagated.entity(), propagated.change(), children, listings, propagated.claim());
    }
  }

  // A replay's refresh reports to the retry row it came from, which counts an attempt for a
  // refresh that failed and none for one that was not run; a change of its own is queued again.
  private void scheduleChildChunkAccess(
      final EntityInterface<?> parent,
      final ChangeDescription changeDescription,
      final List<ChildChunkAccessRefresh.Children> children,
      final List<ChildChunkAccessRefresh.Listing> listings,
      final InheritedReferenceReconciler.ReplayClaim claim) {
    final List<ChildChunkAccessRefresh.Children> withIndices =
        children.stream().filter(child -> !child.indices().isEmpty()).toList();
    final Runnable requeue =
        () ->
            SearchIndexRetryQueue.enqueueWithPropagation(
                parent, changeDescription, ChildChunkAccessRefresh.REQUEUE_REASON);
    childChunkAccess.schedule(
        claim == null
            ? ChildChunkAccessRefresh.Refresh.ofListed(withIndices, listings, requeue)
            : ChildChunkAccessRefresh.Refresh.ofListed(
                withIndices, listings, claim::requeue, claim::released));
  }

  /**
   * Chunks of entities that inherit from {@code entity} outside the inherited-field propagation: a
   * test case inherits the tags of the column it tests and the reviewers of its test suites, and a
   * glossary term the reviewers of its glossary and parent terms, which no update-by-query carries.
   * Runs for each change of the entity, and again when a queued change of it is replayed. A table
   * without test cases schedules nothing.
   */
  void refreshDependentChunkAccess(
      String entityType, EntityInterface<?> entity, ChangeDescription changeDescription) {
    refreshDependentChunkAccess(entityType, entity, changeDescription, null);
  }

  /** As above, for a replay whose refreshes report to {@code claim}, the row it came from. */
  void refreshDependentChunkAccess(
      final String entityType,
      final EntityInterface<?> entity,
      final ChangeDescription changeDescription,
      final InheritedReferenceReconciler.ReplayClaim claim) {
    if (entity != null && entity.getId() != null && vectorServiceForChunkRefresh() != null) {
      if (Entity.TABLE.equals(entityType)
          && ChildChunkAccessRefresh.changesColumnTags(changeDescription)
          && tableHasTestCases(entity.getId())) {
        refreshTestCasesOfTable(entity, changeDescription, claim);
      } else if (Entity.TEST_SUITE.equals(entityType)
          && ChildChunkAccessRefresh.changesReviewers(changeDescription)) {
        refreshTestCasesOfSuite(entity, changeDescription, claim);
      } else if (INHERITING_REVIEWERS_PARENTS.contains(entityType)
          && ChildChunkAccessRefresh.changesReviewers(changeDescription)) {
        refreshTermsBelow(entity, entityType, changeDescription, claim);
      }
    }
  }

  private void refreshTermsBelow(
      final EntityInterface<?> parent,
      final String parentType,
      final ChangeDescription change,
      final InheritedReferenceReconciler.ReplayClaim claim) {
    final UUID parentId = parent.getId();
    scheduleListedReviewerRefresh(
        parent,
        change,
        ChildChunkAccessRefresh.Listing.ofIds(
            "the glossary terms below " + parentId,
            Entity.GLOSSARY_TERM,
            (afterId, limit) -> glossaryTermIdsBelow(parentId, parentType, afterId, limit),
            term -> List.of()),
        claim);
  }

  private void refreshTestCasesOfTable(
      final EntityInterface<?> table,
      final ChangeDescription change,
      final InheritedReferenceReconciler.ReplayClaim claim) {
    scheduleChildChunkAccess(
        table,
        onlyFields(change, ChildChunkAccessRefresh::changesColumnTags),
        List.of(
            new ChildChunkAccessRefresh.Children(
                withClusterAlias(List.of(Entity.TEST_CASE)),
                List.of(Entity.TEST_CASE),
                resolveParentFieldName(Entity.TABLE),
                table.getId().toString())),
        List.of(),
        claim);
  }

  // Listed from the relationship rows rather than the index, a page at a time when the refresh
  // runs: a test case's document does not reliably list its suites (a basic suite's test cases are
  // indexed with an empty testSuites).
  private void refreshTestCasesOfSuite(
      final EntityInterface<?> suite,
      final ChangeDescription change,
      final InheritedReferenceReconciler.ReplayClaim claim) {
    final UUID suiteId = suite.getId();
    scheduleListedReviewerRefresh(
        suite,
        change,
        ChildChunkAccessRefresh.Listing.ofIds(
            "the test cases of " + suiteId,
            Entity.TEST_CASE,
            (afterId, limit) -> suiteTestCaseIds(suiteId, afterId, limit),
            testCase -> List.of()),
        claim);
  }

  private void scheduleListedReviewerRefresh(
      final EntityInterface<?> parent,
      final ChangeDescription change,
      final ChildChunkAccessRefresh.Listing listing,
      final InheritedReferenceReconciler.ReplayClaim claim) {
    scheduleChildChunkAccess(
        parent,
        onlyFields(change, ChildChunkAccessRefresh::changesReviewers),
        List.of(),
        List.of(listing),
        claim);
  }

  /**
   * A page of the ids of the test cases of the test suite {@code suiteId}, as its relationship rows
   * list them, after {@code afterId} in id order.
   */
  List<String> suiteTestCaseIds(UUID suiteId, String afterId, int limit) {
    return Entity.getCollectionDAO()
        .relationshipDAO()
        .findToIdsAfter(
            suiteId,
            Entity.TEST_SUITE,
            Relationship.CONTAINS.ordinal(),
            Entity.TEST_CASE,
            afterId,
            limit);
  }

  /**
   * A page of the ids of the glossary terms below the glossary or term {@code parentId}, at every
   * level, after {@code afterId} in id order. The parent's name is read when the listing runs, so a
   * rename that commits first is followed. A parent hard-deleted since has no terms left to list.
   */
  List<String> glossaryTermIdsBelow(
      final UUID parentId, final String parentType, final String afterId, final int limit) {
    List<String> ids;
    try {
      final String fqn =
          Entity.getEntityReferenceById(parentType, parentId, Include.ALL).getFullyQualifiedName();
      ids = Entity.getCollectionDAO().glossaryTermDAO().listSubtreeIdsAfter(fqn, afterId, limit);
    } catch (EntityNotFoundException e) {
      ids = List.of();
    }
    return ids;
  }

  /** Whether the table has a test case; its test cases are those of its basic test suite. */
  boolean tableHasTestCases(UUID tableId) {
    final var relationships = Entity.getCollectionDAO().relationshipDAO();
    final int contains = Relationship.CONTAINS.ordinal();
    return relationships
        .findToIdsWithLimit(tableId, Entity.TABLE, contains, Entity.TEST_SUITE, 1)
        .stream()
        .anyMatch(
            suiteId ->
                !relationships
                    .findToIdsWithLimit(
                        UUID.fromString(suiteId), Entity.TEST_SUITE, contains, Entity.TEST_CASE, 1)
                    .isEmpty());
  }

  /**
   * The chunk refresh a queued rename or delete asks for, from what its queued change names: the
   * old and the new name, or each deleted value with the type of the entity it named. Neither needs
   * the entity, which may have been deleted since, or its name taken by another entity.
   */
  void replayQueuedChunkRefresh(QueuedUnder queued, ChangeDescription change) {
    replayQueuedChunkRefresh(queued, change, ReplayClaim.NONE);
  }

  /**
   * As above, for a row the retry worker holds: {@code claim} completes it when the refresh ends,
   * gives it back without an attempt when the refresh did not run (a full queue, a server stop),
   * or records a failed attempt on it when the refresh cannot be carried, so the row is neither
   * deleted while the refresh is only queued nor requeued with its attempts reset.
   */
  void replayQueuedChunkRefresh(QueuedUnder queued, ChangeDescription change, ReplayClaim claim) {
    final Optional<Pair<String, String>> rename = renamedFrom(change);
    final List<FieldChange> removed = deletedValuesOf(change);
    final boolean vectorOn = vectorServiceForChunkRefresh() != null;
    if (vectorOn && rename.isPresent() && isRenameOfChunkNames(queued, rename.get())) {
      scheduleAfterRename(
          new QueuedUnder(queued.entityType(), queued.id(), rename.get().getKey()),
          rename.get().getValue(),
          chunkNameFields(queued.entityType()),
          claim);
    } else if (vectorOn && !removed.isEmpty()) {
      scheduleAfterDelete(queued, removed, claim);
    } else {
      claim.completed().run();
    }
  }

  private static boolean isRenameOfChunkNames(QueuedUnder queued, Pair<String, String> rename) {
    return isRename(rename.getKey(), rename.getValue())
        && !chunkNameFields(queued.entityType()).isEmpty();
  }

  /**
   * What a replay does with the retry row it came from. {@code completed} runs when the refresh
   * ended or had nothing to do; {@code failed} when it could not be carried; {@code released}
   * when it did not run (a full queue, a server stop), so the row goes back without an attempt.
   */
  record ReplayClaim(Runnable completed, Runnable failed, Runnable released) {
    static final ReplayClaim NONE = new ReplayClaim(() -> {}, null, null);

    ReplayClaim(Runnable completed, Runnable failed) {
      this(completed, failed, null);
    }

    Runnable failedOr(Runnable otherwise) {
      return failed == null ? otherwise : failed;
    }

    Runnable releasedOr(Runnable otherwise) {
      return released == null ? otherwise : released;
    }
  }

  // The field changes of {@code change} that {@code test} selects, one change at a time and each in
  // its own list, so a replay of the queued change carries only what the chunk refresh needs.
  static ChangeDescription onlyFields(ChangeDescription change, Predicate<ChangeDescription> test) {
    return new ChangeDescription()
        .withFieldsAdded(
            listOrEmpty(change.getFieldsAdded()).stream()
                .filter(field -> test.test(new ChangeDescription().withFieldsAdded(List.of(field))))
                .toList())
        .withFieldsUpdated(
            listOrEmpty(change.getFieldsUpdated()).stream()
                .filter(
                    field -> test.test(new ChangeDescription().withFieldsUpdated(List.of(field))))
                .toList())
        .withFieldsDeleted(
            listOrEmpty(change.getFieldsDeleted()).stream()
                .filter(
                    field -> test.test(new ChangeDescription().withFieldsDeleted(List.of(field))))
                .toList());
  }

  private static final Set<String> LABEL_TYPES =
      Set.of(Entity.TAG, Entity.CLASSIFICATION, Entity.GLOSSARY, Entity.GLOSSARY_TERM);

  // A soft-deleted classification or glossary keeps its labels on the assets; a soft-deleted tag
  // or glossary term has them removed, as a hard-deleted one does.
  private static final Set<String> LABELS_REMOVED_BY_SOFT_DELETE =
      Set.of(Entity.TAG, Entity.GLOSSARY_TERM);

  /**
   * A queued delete names each value its entity's deletion took off the chunks, by this name, with
   * the type of that entity as the new value.
   */
  static final String DELETED_CHUNK_VALUE = "chunkAccessValueDeleted";

  // A rename or delete refresh that cannot run is queued under the entity's id and its name with
  // one of these suffixes. Entity names do not contain "::" (a test suite's name is the one type
  // that does not say so), so no other row of the entity replaces the queued change. The retry
  // takes a row for such a refresh only when its queued change also names a rename or a deleted
  // value, so a row of any other kind is never replayed as one.
  static final String QUEUED_RENAME_SUFFIX = "::chunkAccessRenamed";
  static final String QUEUED_DELETE_SUFFIX = "::chunkAccessDeleted";

  private static final int RENAMED_CHUNK_PAGE = 500;

  /**
   * After a domain, classification, tag, glossary or glossary-term rename (or a move, which renames
   * it as much), the chunks of every entity that carries the old name, or a name below it, get
   * their access fields again from the entity, which the database now reads with the new name. The
   * chunks are listed from the chunk index, since only they still hold the old name. Scheduled after
   * the rename commits; one that cannot run is queued for the renamed entity, and its replay
   * schedules it again.
   */
  public void refreshChunkAccessAfterRename(
      String entityType, UUID id, String oldFqn, String newFqn) {
    final List<String> fields = chunkNameFields(entityType);
    if (isRename(oldFqn, newFqn) && !fields.isEmpty() && vectorServiceForChunkRefresh() != null) {
      scheduleAfterRename(
          new QueuedUnder(entityType, id, oldFqn), newFqn, fields, ReplayClaim.NONE);
    }
  }

  private static boolean isRename(String oldFqn, String newFqn) {
    return !nullOrEmpty(oldFqn) && !nullOrEmpty(newFqn) && !oldFqn.equals(newFqn);
  }

  // Queued under the entity's id and its old name: a later rename's row carries the name it leaves,
  // so it does not replace the old name this row still has to clear from the chunks.
  private void scheduleAfterRename(
      QueuedUnder renamed, String newFqn, List<String> fields, ReplayClaim claim) {
    final ChangeDescription renaming =
        new ChangeDescription()
            .withFieldsUpdated(
                List.of(
                    new FieldChange()
                        .withName(FIELD_FULLY_QUALIFIED_NAME)
                        .withOldValue(renamed.fqn())
                        .withNewValue(newFqn)));
    final ChildChunkAccessRefresh.Refresh refresh =
        ChildChunkAccessRefresh.Refresh.ofHeldNames(
            List.of(new ChildChunkAccessRefresh.HeldName(fields, renamed.fqn())),
            claim.failedOr(() -> renamed.requeue(QUEUED_RENAME_SUFFIX, renaming)),
            claim.completed(),
            claim.releasedOr(() -> renamed.requeue(QUEUED_RENAME_SUFFIX, renaming)));
    deferIfFlushScopeActive(
        () -> childChunkAccess.schedule(refresh),
        "refreshChunkAccessAfterRename",
        renamed.idOrNull(),
        newFqn,
        renamed.entityType());
  }

  /**
   * The entity a rename or delete refresh is queued under when it cannot run, by its id and the
   * name the chunks still hold. After a hard delete the id no longer resolves.
   */
  record QueuedUnder(String entityType, UUID id, String fqn) {
    /** The entity a retry row of a rename or delete refresh was queued under. */
    static QueuedUnder ofQueuedRow(String entityType, UUID id, String queuedFqn) {
      return new QueuedUnder(
          entityType,
          id,
          queuedFqn.substring(0, queuedFqn.length() - queuedSuffixOf(queuedFqn).length()));
    }

    String idOrNull() {
      return id == null ? null : id.toString();
    }

    void requeue(String suffix, ChangeDescription change) {
      SearchIndexRetryQueue.enqueue(
          idOrNull(),
          fqn + suffix,
          entityType,
          SearchIndexRetryQueue.withPropagationContext(
              ChildChunkAccessRefresh.REQUEUE_REASON, change));
    }
  }

  /** Whether a retry row is under a name that a rename or delete refresh queues its change under. */
  static boolean hasQueuedChunkRefreshName(String queuedFqn) {
    return !queuedSuffixOf(queuedFqn).isEmpty();
  }

  /** Whether a queued change names a rename or a deleted value, which a chunk refresh replays. */
  static boolean carriesChunkRefresh(ChangeDescription change) {
    return renamedFrom(change).isPresent() || !deletedValuesOf(change).isEmpty();
  }

  private static String queuedSuffixOf(String queuedFqn) {
    return Stream.of(QUEUED_RENAME_SUFFIX, QUEUED_DELETE_SUFFIX)
        .filter(suffix -> queuedFqn != null && queuedFqn.endsWith(suffix))
        .findFirst()
        .orElse("");
  }

  /**
   * After a domain, tag or glossary term is deleted, or a logical test suite with reviewers, the
   * database no longer gives its name (or the suite's reviewers) to the entities that carried it,
   * but their chunks still hold it. The chunk headers that hold the deleted name exactly, or the
   * test-case chunk headers that hold one of the suite's reviewers, are listed from the chunk index
   * and their access fields are written again from the database, through the same queue as a
   * rename. Each sub-domain, child tag or child term a recursive delete removes is deleted on its
   * own and lists its own name. A tag or glossary term loses its labels on a soft delete as well.
   * One that cannot run is queued under the deleted entity, and replayed even once it is gone.
   */
  public void refreshChunkAccessAfterDelete(EntityInterface<?> entity) {
    final String entityType = entity.getEntityReference().getType();
    final List<FieldChange> removed =
        valuesRemovedByDelete(entity).stream()
            .map(
                value ->
                    new FieldChange()
                        .withName(DELETED_CHUNK_VALUE)
                        .withOldValue(value)
                        .withNewValue(entityType))
            .toList();
    if (!removed.isEmpty() && vectorServiceForChunkRefresh() != null) {
      scheduleAfterDelete(
          new QueuedUnder(entityType, entity.getId(), entity.getFullyQualifiedName()),
          removed,
          ReplayClaim.NONE);
    }
  }

  /** As {@link #refreshChunkAccessAfterDelete}, for a soft delete or a restore. */
  void refreshChunkAccessAfterSoftDelete(EntityInterface<?> entity, boolean delete) {
    if (delete && isLabelRemovedBySoftDelete(entity.getEntityReference().getType())) {
      refreshChunkAccessAfterDelete(entity);
    }
  }

  private static boolean isLabelRemovedBySoftDelete(String entityType) {
    return entityType != null && LABELS_REMOVED_BY_SOFT_DELETE.contains(entityType);
  }

  private static List<String> valuesRemovedByDelete(EntityInterface<?> entity) {
    final String entityType = entity.getEntityReference().getType();
    final List<String> values;
    if (Entity.DOMAIN.equals(entityType) || isLabelRemovedBySoftDelete(entityType)) {
      values =
          nullOrEmpty(entity.getFullyQualifiedName())
              ? List.of()
              : List.of(entity.getFullyQualifiedName());
    } else if (entity instanceof TestSuite suite && !Boolean.TRUE.equals(suite.getBasic())) {
      values = listOrEmpty(suite.getReviewers()).stream().map(r -> r.getId().toString()).toList();
    } else {
      values = List.of();
    }
    return values;
  }

  /**
   * The refresh a queued delete asks for, from the values it names and the type of the entity each
   * named: replayed whether the deleted entity can still be read (a soft delete) or not.
   */
  void replayChunkAccessAfterDelete(QueuedUnder deleted, ChangeDescription change) {
    final List<FieldChange> removed = deletedValuesOf(change);
    if (!removed.isEmpty() && vectorServiceForChunkRefresh() != null) {
      scheduleAfterDelete(deleted, removed, ReplayClaim.NONE);
    }
  }

  private static List<FieldChange> deletedValuesOf(ChangeDescription change) {
    return listOrEmpty(change == null ? null : change.getFieldsDeleted()).stream()
        .filter(field -> DELETED_CHUNK_VALUE.equals(field.getName()))
        .filter(field -> field.getOldValue() instanceof String)
        .toList();
  }

  private static void requeueDeleted(QueuedUnder deleted, List<FieldChange> removed) {
    deleted.requeue(QUEUED_DELETE_SUFFIX, new ChangeDescription().withFieldsDeleted(removed));
  }

  private void scheduleAfterDelete(
      QueuedUnder deleted, List<FieldChange> removed, ReplayClaim claim) {
    final ChildChunkAccessRefresh.Refresh refresh =
        ChildChunkAccessRefresh.Refresh.ofHeldNames(
            removed.stream().map(SearchRepository::heldAfterDelete).toList(),
            claim.failedOr(() -> requeueDeleted(deleted, removed)),
            claim.completed(),
            claim.releasedOr(() -> requeueDeleted(deleted, removed)));
    deferIfFlushScopeActive(
        () -> childChunkAccess.schedule(refresh),
        "refreshChunkAccessAfterDelete",
        deleted.idOrNull(),
        deleted.fqn(),
        deleted.entityType());
  }

  // The fields a deleted value is held in come from the type of the entity that named it.
  private static ChildChunkAccessRefresh.HeldName heldAfterDelete(FieldChange removed) {
    final String value = (String) removed.getOldValue();
    final String entityType = removed.getNewValue() instanceof String type ? type : null;
    return Entity.TEST_SUITE.equals(entityType)
        ? ChildChunkAccessRefresh.HeldName.exactly(
            List.of(VectorDocBuilder.REVIEWER_ID_FIELD), value, List.of(Entity.TEST_CASE))
        : ChildChunkAccessRefresh.HeldName.exactly(chunkNameFields(entityType), value, List.of());
  }

  private static List<String> chunkNameFields(String entityType) {
    final List<String> fields;
    if (Entity.DOMAIN.equals(entityType)) {
      fields = VectorDocBuilder.DOMAIN_NAME_FIELDS;
    } else if (entityType != null && LABEL_TYPES.contains(entityType)) {
      fields = VectorDocBuilder.LABEL_NAME_FIELDS;
    } else {
      fields = List.of();
    }
    return fields;
  }

  // A queued rename carries the old and new name as a fullyQualifiedName change.
  private static Optional<Pair<String, String>> renamedFrom(ChangeDescription change) {
    return listOrEmpty(change == null ? null : change.getFieldsUpdated()).stream()
        .filter(field -> FIELD_FULLY_QUALIFIED_NAME.equals(field.getName()))
        .filter(
            field -> field.getOldValue() instanceof String && field.getNewValue() instanceof String)
        .map(
            field ->
                (Pair<String, String>)
                    new ImmutablePair<>((String) field.getOldValue(), (String) field.getNewValue()))
        .findFirst();
  }

  /**
   * After a domain rename, the sub-domains and data products below it have new names of their
   * own, which their own chunks carry and the access filter reads on their documents. Their chunks
   * are written again as an update of theirs writes them, on their lanes after the rename commits;
   * a name is part of the embedded text, so this embeds them again.
   */
  public void rewriteChunksOfRenamed(String entityType, List<UUID> ids) {
    if (!ids.isEmpty() && vectorEmbeddingHandler != null && isVectorEmbeddingEnabled()) {
      final VectorEmbeddingHandler handler = vectorEmbeddingHandler;
      deferIfFlushScopeActive(
          () -> submitChunkRewrites(handler, entityType, ids),
          "rewriteChunksOfRenamed",
          null,
          null,
          entityType);
    }
  }

  private void submitChunkRewrites(
      VectorEmbeddingHandler handler, String entityType, List<UUID> ids) {
    for (int start = 0; start < ids.size(); start += RENAMED_CHUNK_PAGE) {
      final List<EntityReference> page =
          ids.subList(start, Math.min(start + RENAMED_CHUNK_PAGE, ids.size())).stream()
              .map(id -> new EntityReference().withId(id).withType(entityType))
              .toList();
      EntityLifecycleEventDispatcher.getInstance()
          .submitInEntityOrder(
              page,
              "rewriteChunksOfRenamed",
              lane ->
                  loadForChunkRewrite(
                          entityType, lane.stream().map(EntityReference::getId).toList())
                      .forEach(handler::updateEmbedding));
    }
  }

  List<? extends EntityInterface<?>> loadForChunkRewrite(String entityType, List<UUID> ids) {
    return ChildChunkAccessRefresh.loadWithInheritedFields(entityType, ids);
  }

  private ChildChunkAccessRefresh.Children domainDataProducts(String domainId) {
    return new ChildChunkAccessRefresh.Children(
        List.of(entityIndexMap.get(Entity.DATA_PRODUCT).getIndexName(clusterAlias)),
        List.of(Entity.DATA_PRODUCT),
        DOMAINS_ID,
        domainId);
  }

  /**
   * Every domain below {@code domainId}, at any level, read from the database a page at a time,
   * each followed by its data products: the refresh holds one page, however wide or deep the tree.
   */
  private ChildChunkAccessRefresh.Listing subDomainsOf(String domainId) {
    return ChildChunkAccessRefresh.Listing.ofIds(
        "the sub-domains of " + domainId,
        Entity.DOMAIN,
        (afterId, limit) -> descendantDomainIds(domainId, afterId, limit),
        subDomain -> List.of(domainDataProducts(subDomain.getId().toString())));
  }

  // The domain's name is read when the listing runs, so a rename that commits first is followed.
  List<String> descendantDomainIds(String domainId, String afterId, int limit) {
    final String fqn =
        Entity.getEntityReferenceById(Entity.DOMAIN, UUID.fromString(domainId), Include.ALL)
            .getFullyQualifiedName();
    return Entity.getCollectionDAO()
        .domainDAO()
        .listDescendantIdsAfter(FullyQualifiedName.buildHash(fqn), afterId, limit);
  }

  // The children whose documents carry chunks: the data-asset types that are embedded.
  private List<String> embeddedChildAliases(IndexMapping indexMapping) {
    return childAliasesWithCapability(
            indexMapping, capability -> capability == null || !capability.isTimeSeries())
        .stream()
        .filter(EmbeddedEntityTypes::isDataAsset)
        .toList();
  }

  private VectorIndexService vectorServiceForChunkRefresh() {
    return isVectorEmbeddingEnabled() ? vectorIndexService : null;
  }

  // Each propagated field adds a separator, so a change whose fields produced no statement leaves a
  // blank script. The engine rejects it at compile time, and failed compiles are not cached: every
  // one spends the engine's compile budget that other scripts need.
  private static boolean hasScript(Pair<String, Map<String, Object>> updates) {
    return !nullOrEmpty(updates.getKey()) && !updates.getKey().isBlank();
  }

  /** How one child index takes a change: the fields it skips, and the tag lists it narrows. */
  private record ChildView(Set<String> skippedFields, Set<String> inheritedTermsOnlyFields) {}

  // The entity's non-time-series child aliases, grouped by how they take the propagated fields.
  private Map<ChildView, List<String>> childAliasesByView(
      String entityType, IndexMapping indexMapping, Set<String> skippedAliases) {
    List<PropagationDescriptor> descriptors =
        Entity.getEntityRepository(entityType).getSearchPropagationDescriptors();
    Map<ChildView, List<String>> groups = new LinkedHashMap<>();
    for (String alias :
        childAliasesWithCapability(
                indexMapping, capability -> capability == null || !capability.isTimeSeries())
            .stream()
            .filter(alias -> !skippedAliases.contains(alias))
            .toList()) {
      ChildView view =
          new ChildView(
              fieldNames(
                  descriptors,
                  descriptor ->
                      !descriptor.reaches(alias)
                          || InheritedReferenceListPropagation.replacesCascade(
                              entityType, alias, descriptor.fieldName())
                          || isWrittenByTheReconcile(
                              entityType, alias, skippedAliases, descriptor.fieldName())),
              fieldNames(descriptors, descriptor -> descriptor.carriesOnlyInheritedTerms(alias)));
      groups.computeIfAbsent(view, key -> new ArrayList<>()).add(alias);
    }
    return groups;
  }

  // The owners and domains of a table's column documents that its reconcile writes: the plain
  // update-by-query would be a second writer of the same documents, and changes only values marked
  // inherited, which theirs are not.
  private boolean isWrittenByTheReconcile(
      String entityType, String alias, Set<String> skippedAliases, String field) {
    return InheritedReferenceListPropagation.isWrittenWithTheParent(entityType, alias)
        && writesOwnColumns(entityType, skippedAliases)
        && !InheritedReferenceListPropagation.referenceFields(entityType, Set.of(field)).isEmpty();
  }

  private static Set<String> fieldNames(
      List<PropagationDescriptor> descriptors, Predicate<PropagationDescriptor> filter) {
    return descriptors.stream()
        .filter(filter)
        .map(PropagationDescriptor::fieldName)
        .collect(Collectors.toSet());
  }

  // The change as a child sees it when it takes, of the given tag lists, only the glossary terms a
  // field inherits: their other labels are left out, and a list left with none is no change.
  private static ChangeDescription withOnlyInheritedTerms(
      ChangeDescription change, Set<String> tagFields) {
    return tagFields.isEmpty()
        ? change
        : new ChangeDescription()
            .withFieldsAdded(inheritedTermsOf(change.getFieldsAdded(), tagFields))
            .withFieldsUpdated(inheritedTermsOf(change.getFieldsUpdated(), tagFields))
            .withFieldsDeleted(inheritedTermsOf(change.getFieldsDeleted(), tagFields));
  }

  private static List<FieldChange> inheritedTermsOf(
      List<FieldChange> changes, Set<String> tagFields) {
    return listOrEmpty(changes).stream()
        .map(
            change ->
                tagFields.contains(change.getName())
                    ? inheritedTermsOf(change)
                    : Optional.of(change))
        .flatMap(Optional::stream)
        .toList();
  }

  private static Optional<FieldChange> inheritedTermsOf(FieldChange change) {
    List<TagLabel> added =
        Entity.inheritedParentTerms(
            JsonUtils.readOrConvertValues(change.getNewValue(), TagLabel.class));
    List<TagLabel> deleted =
        Entity.inheritedParentTerms(
            JsonUtils.readOrConvertValues(change.getOldValue(), TagLabel.class));
    return added.isEmpty() && deleted.isEmpty()
        ? Optional.empty()
        : Optional.of(
            new FieldChange().withName(change.getName()).withNewValue(added).withOldValue(deleted));
  }

  /**
   * Time-series test result/status documents embed the test case under {@code testCase}; unlike
   * regular child documents they do not expose a top-level {@code tags} field. Keep the generic
   * inherited-field script away from those strict mappings, but still cascade tag changes into the
   * embedded test case so removed glossary terms cannot remain discoverable there.
   */
  private void propagateTagChangesToTimeSeriesChildren(
      IndexMapping indexMapping,
      Pair<String, String> parentMatch,
      Pair<String, Map<String, Object>> updates)
      throws IOException {
    Map<String, Object> updateParams = updates.getValue();
    boolean hasAddedTags = updateParams.containsKey("tagAdded");
    boolean hasDeletedTags = updateParams.containsKey("tagDeleted");
    if (!hasAddedTags && !hasDeletedTags) {
      return;
    }

    List<String> timeSeriesChildren =
        filterChildWriteTargetsByCapability(
            indexMapping, capability -> capability != null && capability.isTimeSeries());
    if (nullOrEmpty(timeSeriesChildren)) {
      return;
    }

    Map<String, Object> tagParams = new HashMap<>();
    if (hasAddedTags) {
      tagParams.put("tagAdded", updateParams.get("tagAdded"));
    }
    if (hasDeletedTags) {
      tagParams.put("tagDeleted", updateParams.get("tagDeleted"));
    }
    searchClient.updateChildren(
        timeSeriesChildren,
        parentMatch,
        new ImmutablePair<>(
            generateEmbeddedTestCaseTagLabelScript(hasAddedTags, hasDeletedTags), tagParams));
  }

  /**
   * The mapping's child aliases, minus {@code tableColumn} while column indexing is turned off.
   * Child updates go out as one multi-index request, which fails as a whole on a missing index.
   */
  private List<String> childAliasesOf(IndexMapping indexMapping) {
    List<String> childAliases = listOrEmpty(indexMapping.getChildAliases());
    if (!childAliases.contains(Entity.TABLE_COLUMN) || isColumnIndexingEnabled()) {
      return childAliases;
    }
    return childAliases.stream().filter(alias -> !Entity.TABLE_COLUMN.equals(alias)).toList();
  }

  private List<String> clusterChildAliasesOf(IndexMapping indexMapping) {
    return withClusterAlias(childAliasesOf(indexMapping));
  }

  private List<String> filterChildAliasesByCapability(
      IndexMapping indexMapping, Predicate<EntityIndexCapability> includeCapability) {
    return withClusterAlias(childAliasesWithCapability(indexMapping, includeCapability));
  }

  private List<String> filterChildWriteTargetsByCapability(
      IndexMapping indexMapping, Predicate<EntityIndexCapability> includeCapability) {
    return childWriteTargets(childAliasesWithCapability(indexMapping, includeCapability));
  }

  /**
   * The child aliases, and the staged index any server's reindex is building for each child type:
   * a staged index carries no alias until it is promoted. Each child's own canonical index is
   * resolved; fanning out a short alias would include staged indices of unrelated types, whose
   * documents may not support the script.
   */
  private List<String> childWriteTargets(List<String> childAliases) {
    List<String> targets = new ArrayList<>(withClusterAlias(childAliases));
    childAliases.stream()
        .map(this::canonicalIndexFor)
        .filter(Objects::nonNull)
        .map(this::stagedIndexFor)
        .filter(Objects::nonNull)
        .forEach(targets::add);
    return targets;
  }

  private List<String> childAliasesWithCapability(
      IndexMapping indexMapping, Predicate<EntityIndexCapability> includeCapability) {
    return childAliasesOf(indexMapping).stream()
        .filter(alias -> includeCapability.test(EntityIndexCapabilityRegistry.get(alias)))
        .toList();
  }

  private List<String> withClusterAlias(List<String> aliases) {
    boolean hasClusterAlias = !nullOrEmpty(clusterAlias);
    return aliases.stream()
        .map(alias -> hasClusterAlias ? clusterAlias + INDEX_NAME_SEPARATOR + alias : alias)
        .toList();
  }

  /**
   * The field on a child document that points back at {@code entityType}.
   *
   * <p>A service's children always reference it as {@code service.id} — no index anywhere declares a
   * {@code databaseService}/{@code dashboardService} property — so the answer depends only on
   * whether the parent is a service, never on which of its fields changed. It used to be gated on
   * the payload mentioning {@code domains} or {@code displayName}, which silently sent every other
   * propagated field (tags, owners) to {@code <serviceEntityType>.id} and matched no document at
   * all, so a tag set on a service never reached its assets in search.
   */
  private String resolveParentFieldName(String entityType) {
    if (SERVICE_ENTITY_SET.stream().anyMatch(s -> s.equalsIgnoreCase(entityType))) {
      return SERVICE_ID;
    }
    return entityType + ".id";
  }

  /**
   * Pushes a moved asset's new domains onto its inherited descendants in search. The asset-move
   * routes (data product domain change, Domain page asset move) reindex only the direct asset's own
   * doc, so descendants that inherit their domain keep the stale value in search even though the
   * entity page recomputes it on read. This mirrors the child fan-out a normal entity update
   * performs, resolving multi-level inheritance from the catalog.
   *
   * <p>The {@code updateByQuery} fan-out is routed through {@link #deferIfFlushScopeActive}, so when
   * the move runs inside a create/update flush its blocking Elasticsearch round trip is drained after
   * the DB commit rather than while a pooled DB connection is held, matching the sibling {@code
   * updateEntity} / {@code updateAssetDomainsByIds} writes.
   */
  public void propagateInheritedDomainsToChildren(
      List<EntityReference> assets, List<EntityReference> newDomains) {
    if (!nullOrEmpty(assets)) {
      Map<String, List<UUID>> assetIdsByType =
          assets.stream()
              .collect(
                  Collectors.groupingBy(
                      EntityReference::getType,
                      Collectors.mapping(EntityReference::getId, Collectors.toList())));
      assetIdsByType.forEach(
          (entityType, assetIds) ->
              propagateInheritedDomainsForType(entityType, assetIds, newDomains));
      assets.forEach(asset -> TestCaseResultDomains.afterChange(this, asset));
      refreshMovedAssetsChunkAccess(assets);
    }
  }

  public void refreshTestResultScopesAfterDomainChange(final List<EntityReference> assets) {
    TestCaseResultDomains.afterDomainChange(this, assets);
  }

  /**
   * The moved assets' chunks, and those of their children that inherit the domain, keep their own
   * copy of it. The move runs inside the data product's update transaction, and the refresh reads
   * the assets from the database on another thread, so it is scheduled after the commit, as the
   * sibling writes are, and dropped with a rollback. A refresh that cannot run replays each asset's
   * domain change, whose propagation schedules the refresh of its children again and whose retry
   * rewrites its own chunks.
   */
  private void refreshMovedAssetsChunkAccess(List<EntityReference> assets) {
    List<ChildChunkAccessRefresh.Children> children =
        assets.stream()
            .flatMap(
                asset ->
                    embeddedChildrenOf(
                        asset.getType(),
                        asset.getId().toString(),
                        entityIndexMap.get(asset.getType()))
                        .stream())
            .toList();
    final ChangeDescription domainsMoved = domainChangeForReplay();
    ChildChunkAccessRefresh.Refresh refresh =
        new ChildChunkAccessRefresh.Refresh(
            List.copyOf(assets),
            children,
            () ->
                assets.forEach(
                    asset ->
                        SearchIndexRetryQueue.enqueueWithPropagation(
                            asset, domainsMoved, ChildChunkAccessRefresh.REQUEUE_REASON)));
    deferIfFlushScopeActive(
        () -> childChunkAccess.schedule(refresh),
        "refreshMovedAssetsChunkAccess",
        null,
        null,
        assets.getFirst().getType());
  }

  /**
   * Stops the refresh of children's chunks at a server stop; the changes it had not carried go to
   * the search retry queue.
   */
  public void closeChildChunkAccessRefresh() {
    childChunkAccess.close();
  }

  /**
   * Stops the reconcile of inherited owners and domains at a server stop; the changes it had not
   * finished go to the search retry queue. Call it before {@link #closeChildChunkAccessRefresh},
   * which takes the chunk refreshes its pages queue.
   */
  public void closeInheritedReferenceReconcile() {
    inheritedReferences.close();
  }

  // The children of one entity whose documents carry chunks, matched on the parent field the
  // update-by-query uses; none when its type has no embedded children.
  private List<ChildChunkAccessRefresh.Children> embeddedChildrenOf(
      String entityType, String entityId, IndexMapping indexMapping) {
    List<String> types = indexMapping == null ? List.of() : embeddedChildAliases(indexMapping);
    return types.isEmpty()
        ? List.of()
        : List.of(
            new ChildChunkAccessRefresh.Children(
                withClusterAlias(types), types, resolveParentFieldName(entityType), entityId));
  }

  private void propagateInheritedDomainsForType(
      String entityType, List<UUID> assetIds, List<EntityReference> newDomains) {
    IndexMapping indexMapping = entityIndexMap.get(entityType);
    List<String> childAliases =
        indexMapping == null
            ? List.of()
            : childAliasesWithCapability(
                indexMapping, capability -> capability == null || !capability.isTimeSeries());
    final List<String> directAliases =
        childWriteTargets(
            childAliases.stream()
                .filter(
                    alias ->
                        !InheritedReferenceListPropagation.replacesCascade(
                            entityType, alias, FIELD_DOMAINS))
                .toList());
    if (!directAliases.isEmpty()
        || InheritedReferenceListPropagation.hasDescendants(entityType)
        || InheritedReferenceListPropagation.isReconciled(entityType)) {
      String parentField = resolveParentFieldName(entityType);
      final List<EntityReference> inheritedDomains = copyWithInheritedFlag(newDomains);
      // Chunk so the terms query never approaches Elasticsearch's index.max_terms_count on an
      // extreme bulk move; a normal move stays a single update-by-query.
      for (int start = 0; start < assetIds.size(); start += MAX_PARENT_IDS_PER_TERMS_QUERY) {
        final List<UUID> chunk =
            List.copyOf(
                assetIds.subList(
                    start, Math.min(start + MAX_PARENT_IDS_PER_TERMS_QUERY, assetIds.size())));
        updateChildrenForInheritedDomains(
            directAliases, parentField, chunk, inheritedDomains, entityType);
      }
    }
  }

  private void updateChildrenForInheritedDomains(
      List<String> childAliases,
      String parentField,
      final List<UUID> parentIds,
      final List<EntityReference> inheritedDomains,
      String entityType) {
    deferIfFlushScopeActive(
        () -> {
          reconcileMovedAssetsOrRequeue(entityType, parentIds);
          writeMovedAssetChildDomains(
              childAliases, parentField, parentIds, inheritedDomains, entityType);
        },
        PROPAGATE_INHERITED_DOMAINS,
        null,
        null,
        entityType);
  }

  // A database error reading the moved assets leaves the children's direct domain write to run,
  // and queues each moved asset: the deferred write carries no entity to queue on its own.
  private void reconcileMovedAssetsOrRequeue(final String entityType, final List<UUID> parentIds) {
    try {
      reconcileMovedAssets(entityType, parentIds);
    } catch (JdbiException e) {
      LOG.warn(
          "Could not read the {} {} assets a move re-homed; they go to the search retry queue: {}",
          parentIds.size(),
          entityType,
          e.getMessage());
      requeueMovedAssets(
          entityType, parentIds, SearchIndexRetryQueue.failureReason(RECONCILE_MOVED_ASSETS, e));
    }
  }

  private void writeMovedAssetChildDomains(
      final List<String> childAliases,
      final String parentField,
      final List<UUID> parentIds,
      final List<EntityReference> inheritedDomains,
      final String entityType) {
    try {
      if (!childAliases.isEmpty()) {
        searchClient.updateChildren(
            childAliases,
            parentField,
            parentIds.stream().map(UUID::toString).toList(),
            Pair.of(
                generateAddListScript(FIELD_DOMAINS), Map.of("updatedDomains", inheritedDomains)));
      }
    } catch (IOException e) {
      requeueMovedAssets(
          entityType,
          parentIds,
          SearchIndexRetryQueue.failureReason(PROPAGATE_INHERITED_DOMAINS, e));
    }
  }

  private static void requeueMovedAssets(
      final String entityType, final List<UUID> parentIds, final String reason) {
    final ChangeDescription change = domainChangeForReplay();
    parentIds.forEach(
        id ->
            SearchIndexRetryQueue.enqueueWithPropagation(
                new EntityReference().withId(id).withType(entityType), change, reason));
  }

  private static InheritedReferenceReconciler.Parent movedParent(final EntityReference parent) {
    return new InheritedReferenceReconciler.Parent(
        parent.getFullyQualifiedName(),
        InheritedReferenceListPropagation.isReconciled(parent.getType()) ? parent.getId() : null,
        () ->
            SearchIndexRetryQueue.enqueueWithPropagation(
                parent, domainChangeForReplay(), InheritedReferenceReconciler.REQUEUE_REASON));
  }

  private static ChangeDescription domainChangeForReplay() {
    return new ChangeDescription()
        .withFieldsUpdated(List.of(new FieldChange().withName(FIELD_DOMAINS)));
  }

  // One reconcile for the whole chunk (up to MAX_PARENT_IDS_PER_TERMS_QUERY parents), so a move of
  // many tables takes one slot of the queue, not one per table. It writes the descendants of each
  // moved asset and the asset's own documents again: the move leaves the asset's updatedAt, so a
  // page of an ancestor that read it before the move would otherwise write the old domain over the
  // move's, and a reconcile of the asset's descendants does not write the asset.
  private void reconcileMovedAssets(final String entityType, final List<UUID> parentIds) {
    if (InheritedReferenceListPropagation.hasDescendants(entityType)
        || InheritedReferenceListPropagation.isReconciled(entityType)) {
      final List<InheritedReferenceReconciler.Parent> parents =
          inheritedReferenceRepositories
              .apply(entityType)
              .getDao()
              .findReferencesByIds(parentIds, Include.ALL)
              .stream()
              .filter(parent -> parent.getFullyQualifiedName() != null)
              .map(parent -> movedParent(parent.withType(entityType)))
              .toList();
      if (!parents.isEmpty()) {
        inheritedReferences.schedule(
            new InheritedReferenceReconciler.Reconcile(
                entityType, parents, Set.of(FIELD_DOMAINS), Set.of()));
      }
    }
  }

  /**
   * Synchronous, unlike the other child cascades: a domain has few subdomains and data products,
   * and the relabel pass that follows rewrites the same data products. Two update-by-query passes
   * running over one document at once drop one of the writes as a version conflict.
   */
  private void propagateToDomainChildren(
      String domainId, IndexMapping indexMapping, Pair<String, Map<String, Object>> updates)
      throws IOException {
    searchClient.updateChildren(
        getWriteIndexNames(indexMapping), PARENT_ID, List.of(domainId), updates);
    searchClient.updateChildren(
        getWriteIndexNames(entityIndexMap.get(Entity.DATA_PRODUCT)),
        DOMAINS_ID,
        List.of(domainId),
        updates);
  }

  public void propagateGlossaryTags(
      String entityType, String glossaryFQN, ChangeDescription changeDescription) {
    if (!SettingsCache.isGlossaryTagPropagationEnabled()) {
      return;
    }
    Map<String, Object> fieldData = new HashMap<>();
    if (changeDescription != null && entityType.equalsIgnoreCase(Entity.GLOSSARY_TERM)) {
      for (FieldChange field : changeDescription.getFieldsAdded()) {
        if (propagateFields.contains(field.getName())) {
          List<TagLabel> tagLabels =
              JsonUtils.readOrConvertValues(field.getNewValue(), TagLabel.class);
          tagLabels.forEach(tagLabel -> tagLabel.setLabelType(TagLabel.LabelType.DERIVED));
          fieldData.put("tagAdded", tagLabels);
        }
      }
      for (FieldChange field : changeDescription.getFieldsDeleted()) {
        if (propagateFields.contains(field.getName())) {
          List<TagLabel> tagLabels =
              JsonUtils.readOrConvertValues(field.getOldValue(), TagLabel.class);
          tagLabels.forEach(tagLabel -> tagLabel.setLabelType(TagLabel.LabelType.DERIVED));
          fieldData.put("tagDeleted", tagLabels);
        }
      }
      updateChildrenOrRetryLater(
          globalAliasAndStagedIndexes(),
          new ImmutablePair<>(TAGS_FQN, glossaryFQN),
          new ImmutablePair<>(UPDATE_ADDED_DELETE_GLOSSARY_TAGS, fieldData));
    }
  }

  private static final String CERTIFICATION_FIELD = "certification";
  private static final String CERTIFICATION_TAG_FQN_FIELD = "certification.tagLabel.tagFQN";

  public void propagateCertificationTags(
      String entityType, EntityInterface<?> entity, ChangeDescription changeDescription) {
    if (changeDescription == null) {
      return;
    }

    if (Entity.TAG.equalsIgnoreCase(entityType)) {
      handleTagEntityUpdate((Tag) entity, changeDescription);
    } else {
      handleEntityCertificationUpdate(entity, changeDescription);
    }
  }

  private void handleTagEntityUpdate(Tag tagEntity, ChangeDescription changeDescription) {
    String allowedClassification = getCertificationClassificationFromSettings();
    if (allowedClassification == null) return;
    if (!allowedClassification.equals(tagEntity.getClassification().getFullyQualifiedName()))
      return;

    String oldFQN = tagEntity.getFullyQualifiedName();
    for (FieldChange field : changeDescription.getFieldsUpdated()) {
      if (FIELD_NAME.equals(field.getName()) && field.getOldValue() != null) {
        String parentFQN = FullyQualifiedName.getParentFQN(tagEntity.getFullyQualifiedName());
        if (!nullOrEmpty(parentFQN)) {
          oldFQN = FullyQualifiedName.add(parentFQN, field.getOldValue().toString());
        } else {
          oldFQN = FullyQualifiedName.quoteName(field.getOldValue().toString());
        }
        break;
      }
    }
    updateCertificationInSearch(tagEntity, oldFQN);
  }

  private void updateCertificationInSearch(Tag tagEntity, String oldFQN) {
    Map<String, Object> paramMap = new HashMap<>();
    paramMap.put("name", tagEntity.getName());
    paramMap.put("description", tagEntity.getDescription());
    paramMap.put("tagFQN", tagEntity.getFullyQualifiedName());
    paramMap.put("style", tagEntity.getStyle());
    updateChildrenOrRetryLater(
        withStagedIndexes(List.of(getIndexOrAliasName(DATA_ASSET_SEARCH_ALIAS))),
        new ImmutablePair<>(CERTIFICATION_TAG_FQN_FIELD, oldFQN),
        new ImmutablePair<>(UPDATE_CERTIFICATION_SCRIPT, paramMap));
  }

  private String getCertificationClassificationFromSettings() {
    return SettingsCache.getSettingOrDefault(
            SettingsType.ASSET_CERTIFICATION_SETTINGS,
            new AssetCertificationSettings()
                .withAllowedClassification("Certification")
                .withValidityPeriod("P30D"),
            AssetCertificationSettings.class)
        .getAllowedClassification();
  }

  private void handleEntityCertificationUpdate(
      EntityInterface<?> entity, ChangeDescription change) {
    if (!isCertificationUpdated(change)) {
      return;
    }

    AssetCertification certification = getCertificationFromEntity(entity);
    updateEntityCertificationInSearch(entity, certification);
    cascadeCertificationToChildren(entity, certification);
  }

  private void propagateServiceStyle(
      String entityType, EntityInterface<?> entity, ChangeDescription change) {
    if (!SERVICE_ENTITY_SET.contains(entityType)
        || !Entity.entityHasField(entityType, FIELD_STYLE)
        || !isStyleUpdated(change)) {
      return;
    }
    cascadeServiceStyleToChildren(entity, entity.getStyle());
  }

  private void cascadeServiceStyleToChildren(EntityInterface<?> service, Style style) {
    String type = service.getEntityReference().getType();
    IndexMapping indexMapping = entityIndexMap.get(type);
    if (indexMapping == null) {
      return;
    }
    List<String> childAliases = childWriteTargets(childAliasesOf(indexMapping));
    if (nullOrEmpty(childAliases)) {
      return;
    }

    Map<String, Object> params = new HashMap<>();
    params.put("style", style);

    Pair<String, String> parentMatch = new ImmutablePair<>(SERVICE_ID, service.getId().toString());

    try {
      searchClient.updateChildren(
          childAliases, parentMatch, new ImmutablePair<>(CASCADE_SERVICE_STYLE_SCRIPT, params));
    } catch (Exception e) {
      LOG.error(
          "Failed to cascade style for service [{}]: {}",
          service.getFullyQualifiedName(),
          e.getMessage(),
          e);
    }
  }

  // Pushes the cert change onto every child search doc denormalized from this
  // entity. Without this the cert filter on the DQ dashboard (which queries
  // children like test_case/test_case_result/test_case_resolution_status by
  // `certification.tagLabel.tagFQN`) would silently use the stale cert until a
  // reindex. RAW_REPLACE in PropagationDescriptor can't be used because it
  // restores the old value on delete; we drive a dedicated script instead.
  private void cascadeCertificationToChildren(
      EntityInterface<?> entity, AssetCertification certification) {
    String type = entity.getEntityReference().getType();
    if (!Entity.TABLE.equalsIgnoreCase(type)) {
      // Scope: Table only. Dashboard/ApiCollection children also have cert in
      // their mappings; extend here when those denormalization paths are added.
      return;
    }
    IndexMapping indexMapping = entityIndexMap.get(Entity.TABLE);
    if (indexMapping == null) {
      return;
    }
    List<String> childAliases = childWriteTargets(childAliasesOf(indexMapping));
    if (nullOrEmpty(childAliases)) {
      return;
    }

    Map<String, Object> params = new HashMap<>();
    params.put("certification", certification); // null when cert was removed

    Pair<String, String> parentMatch = new ImmutablePair<>("table.id", entity.getId().toString());

    try {
      searchClient.updateChildren(
          childAliases, parentMatch, new ImmutablePair<>(CASCADE_CERTIFICATION_SCRIPT, params));
    } catch (Exception e) {
      LOG.error(
          "Failed to cascade certification for table [{}]: {}",
          entity.getFullyQualifiedName(),
          e.getMessage(),
          e);
    }
  }

  private boolean isCertificationUpdated(ChangeDescription change) {
    return hasFieldChange(change, CERTIFICATION_FIELD);
  }

  private boolean isStyleUpdated(ChangeDescription change) {
    return hasFieldChange(change, FIELD_STYLE);
  }

  private boolean hasFieldChange(ChangeDescription change, String fieldName) {
    return change != null
        && Stream.concat(
                Stream.concat(change.getFieldsUpdated().stream(), change.getFieldsAdded().stream()),
                change.getFieldsDeleted().stream())
            .anyMatch(fieldChange -> fieldName.equals(fieldChange.getName()));
  }

  private AssetCertification getCertificationFromEntity(EntityInterface<?> entity) {
    return (AssetCertification) EntityUtil.getEntityField(entity, CERTIFICATION_FIELD);
  }

  private void updateEntityCertificationInSearch(
      EntityInterface<?> entity, AssetCertification certification) {
    IndexMapping indexMapping = entityIndexMap.get(entity.getEntityReference().getType());
    List<String> indexNames = getWriteIndexNames(indexMapping);
    Map<String, Object> paramMap = new HashMap<>();

    if (certification != null && certification.getTagLabel() != null) {
      paramMap.put("name", certification.getTagLabel().getName());
      paramMap.put("description", certification.getTagLabel().getDescription());
      paramMap.put("tagFQN", certification.getTagLabel().getTagFQN());
      paramMap.put("style", certification.getTagLabel().getStyle());
    } else {
      paramMap.put("name", null);
      paramMap.put("description", null);
      paramMap.put("tagFQN", null);
      paramMap.put("style", null);
    }

    for (String indexName : indexNames) {
      searchClient.updateEntity(
          indexName, entity.getId().toString(), paramMap, UPDATE_CERTIFICATION_SCRIPT);
    }
  }

  /**
   * Documents copy the name and display name of the users, teams, domains and data products they
   * reference, and only the id identifies those copies, so a rename or a display-name change has to
   * overwrite them wherever the reference is held. The display name falls back to the name, as the
   * index builder writes it.
   */
  private void relabelReferenceCopies(
      String entityType, ChangeDescription changeDescription, EntityInterface<?> entity) {
    List<String> fields = REFERENCE_COPY_FIELDS.get(entityType);
    if (fields == null) {
      return;
    }
    Set<String> changedFields = getChangedFieldNames(changeDescription);
    if (!changedFields.contains(FIELD_NAME) && !changedFields.contains(FIELD_DISPLAY_NAME)) {
      return;
    }
    String id = entity.getId().toString();
    Map<String, Object> label = new HashMap<>();
    label.put(FIELD_NAME, entity.getName());
    label.put(FIELD_FULLY_QUALIFIED_NAME, entity.getFullyQualifiedName());
    label.put(
        FIELD_DISPLAY_NAME,
        nullOrEmpty(entity.getDisplayName()) ? entity.getName() : entity.getDisplayName());
    // owners is mapped nested in every index that has it; the other reference lists are objects.
    List<String> nestedPaths = fields.contains(FIELD_OWNERS) ? List.of(FIELD_OWNERS) : List.of();
    List<String> objectPaths =
        fields.stream().filter(field -> !FIELD_OWNERS.equals(field)).toList();
    try {
      searchClient.updateReferenceCopies(
          referenceCopyTargets(fields),
          nestedPaths,
          objectPaths,
          ID,
          List.of(id),
          new ImmutablePair<>(
              RELABEL_REFERENCE_COPIES_SCRIPT, Map.of("id", id, "fields", fields, "label", label)));
    } catch (IOException e) {
      enqueueEntityRetry(entity, "relabelReferenceCopies", e);
      LOG.error("Failed to relabel the copies of {} {} in search", entityType, id, e);
    }
  }

  public void propagateToRelatedEntities(
      String entityType,
      ChangeDescription changeDescription,
      IndexMapping indexMapping,
      EntityInterface<?> entity) {

    if (hasFieldChange(changeDescription, FIELD_DOMAINS)) {
      reindexQueriesForDomainSource(entityType, entity.getId(), entity.getFullyQualifiedName());
    }
    relabelReferenceCopies(entityType, changeDescription, entity);

    if (changeDescription != null && entityType.equalsIgnoreCase(Entity.PAGE)) {
      List<String> indexNames = getWriteIndexNames(indexMapping);
      for (FieldChange field : changeDescription.getFieldsAdded()) {
        if (field.getName().contains(PARENT)) {
          String oldParentFQN = entity.getName();
          String newParentFQN = entity.getFullyQualifiedName();
          // Propagate FQN updates to all subchildren
          for (String indexName : indexNames) {
            searchClient.updateByFqnPrefix(
                indexName, oldParentFQN, newParentFQN, FIELD_FULLY_QUALIFIED_NAME);
          }
        }
      }

      for (FieldChange field : changeDescription.getFieldsUpdated()) {
        if (field.getName().contains(PARENT)) {
          EntityReference entityReferenceBeforeUpdate =
              JsonUtils.readValue(field.getOldValue().toString(), EntityReference.class);
          // Propagate FQN updates to all subchildren
          String originalFqn =
              FullyQualifiedName.add(
                  entityReferenceBeforeUpdate.getFullyQualifiedName(), entity.getName());
          String updatedFqn = entity.getFullyQualifiedName();
          for (String indexName : indexNames) {
            searchClient.updateByFqnPrefix(
                indexName, originalFqn, updatedFqn, FIELD_FULLY_QUALIFIED_NAME);
          }
        }
      }

      for (FieldChange field : changeDescription.getFieldsDeleted()) {
        if (field.getName().contains(PARENT)) {
          EntityReference entityReferenceBeforeUpdate =
              JsonUtils.readValue(field.getOldValue().toString(), EntityReference.class);
          // Remove the parent field from the entity in search
          String parentFieldPath = "parent";
          Map<String, Object> params = new HashMap<>();
          params.put("field", parentFieldPath);
          for (String indexName : indexNames) {
            searchClient.updateEntity(
                indexName, entity.getId().toString(), params, "ctx._source.remove(params.field)");
          }

          // Propagate FQN updates to all subchildren
          String originalFqn =
              FullyQualifiedName.add(
                  entityReferenceBeforeUpdate.getFullyQualifiedName(), entity.getName());
          for (String indexName : indexNames) {
            searchClient.updateByFqnPrefix(
                indexName, originalFqn, entity.getName(), FIELD_FULLY_QUALIFIED_NAME);
          }
        }
      }
    } else if (changeDescription != null
        && (entityType.equalsIgnoreCase(Entity.CLASSIFICATION)
            || entityType.equalsIgnoreCase(Entity.GLOSSARY)
            || entityType.equalsIgnoreCase(Entity.GLOSSARY_TERM)
            || entityType.equalsIgnoreCase(Entity.TAG))) {

      // Renames and moves rewrite the assets' tag FQNs inline in each repository's updater, with a
      // boundary-safe script; only the label fields copied onto the assets are refreshed here.
      Set<String> changedFields = getChangedFieldNames(changeDescription);
      Map<String, Object> updates = new HashMap<>();
      List<String> removes = new ArrayList<>();
      if (changedFields.contains(FIELD_DISPLAY_NAME)) {
        putOrRemove(updates, removes, FIELD_DISPLAY_NAME, entity.getDisplayName());
      }
      if (changedFields.contains(FIELD_STYLE)) {
        putOrRemove(
            updates,
            removes,
            FIELD_STYLE,
            entity.getStyle() == null ? null : JsonUtils.getMap(entity.getStyle()));
      }
      if (!updates.isEmpty() || !removes.isEmpty()) {
        Map<String, Object> paramMap = new HashMap<>();
        paramMap.put("tagFQN", entity.getFullyQualifiedName());
        paramMap.put("updates", updates);
        paramMap.put("removes", removes);
        updateChildrenOrRetryLater(
            globalAliasAndStagedIndexes(),
            new ImmutablePair<>(TAGS_FQN, entity.getFullyQualifiedName()),
            new ImmutablePair<>(UPDATE_TAGS_FIELD_SCRIPT, paramMap));
      }
    }
  }

  private static void putOrRemove(
      Map<String, Object> updates, List<String> removes, String field, Object value) {
    if (value == null || (value instanceof String text && text.isEmpty())) {
      removes.add(field);
    } else {
      updates.put(field, value);
    }
  }

  private boolean changesTestResultDomains(String entityType, ChangeDescription change) {
    return TestCaseResultDomains.isSource(entityType)
        && (hasFieldChange(change, FIELD_DOMAINS)
            || (Entity.TEST_CASE.equals(entityType)
                && (hasFieldChange(change, "entity")
                    || hasFieldChange(change, TestCaseRepository.FIELD_ENTITY_LINK))));
  }

  private void reindexQueriesForDomainSource(String entityType, UUID entityId, String entityFqn) {
    if (QUERY_DOMAIN_REINDEX_SOURCE_TYPES.contains(entityType)) {
      deferIfFlushScopeActive(
          () -> {
            final QueryRepository repository = (QueryRepository) Entity.getEntityRepository(QUERY);
            repository.forEachQueryBatchForDomainSource(
                entityType, entityId, entityFqn, this::updateEntitiesByReference);
          },
          "reindexQueriesForDomainChange",
          entityId.toString(),
          entityFqn,
          entityType);
    }
  }

  private Pair<String, Map<String, Object>> getInheritedFieldChanges(
      ChangeDescription changeDescription,
      EntityInterface<?> entity,
      String entityType,
      Predicate<PropagationDescriptor> reachesChildren) {
    StringBuilder scriptTxt = new StringBuilder();
    Map<String, Object> fieldData = new HashMap<>();

    if (changeDescription != null) {
      EntityRepository<?> repo = Entity.getEntityRepository(entityType);
      Map<String, PropagationDescriptor> descriptorMap =
          repo.getSearchPropagationDescriptors().stream()
              .filter(reachesChildren)
              .collect(Collectors.toMap(PropagationDescriptor::fieldName, Function.identity()));
      for (FieldChange field : changeDescription.getFieldsDeleted()) {
        PropagationDescriptor desc = descriptorMap.get(field.getName());
        if (desc != null) appendDeleteScript(scriptTxt, fieldData, field, desc, entity);
      }
      for (FieldChange field : changeDescription.getFieldsUpdated()) {
        PropagationDescriptor desc = descriptorMap.get(field.getName());
        if (desc != null) appendUpdateScript(scriptTxt, fieldData, field, desc, entity);
      }
      for (FieldChange field : changeDescription.getFieldsAdded()) {
        PropagationDescriptor desc = descriptorMap.get(field.getName());
        if (desc != null) appendAddScript(scriptTxt, fieldData, field, desc, entity);
      }
      PropagationNoop.wrap(scriptTxt, changeDescription, descriptorMap);
    }
    return new ImmutablePair<>(scriptTxt.toString(), fieldData);
  }

  private void appendAddScript(
      StringBuilder script,
      Map<String, Object> data,
      FieldChange field,
      PropagationDescriptor desc,
      EntityInterface<?> entity) {
    switch (desc.propagationType()) {
      case ENTITY_REFERENCE_LIST -> {
        if (field.getName().equals(FIELD_FOLLOWERS)) {
          List<EntityReference> refs = copyWithInheritedFlag(entity.getFollowers());
          data.put("updatedFollowers", refs);
          script.append(ADD_FOLLOWERS_SCRIPT);
        } else {
          List<EntityReference> refs = resolveEntityReferenceList(field.getName(), entity);
          refs.forEach(r -> r.setInherited(true));
          data.put("updated" + capitalizeFirst(field.getName()), refs);
          script.append(generateAddListScript(field.getName()));
        }
      }
      case TAG_LABEL_LIST -> {
        List<TagLabel> tagLabels =
            JsonUtils.readOrConvertValues(field.getNewValue(), TagLabel.class);
        tagLabels.forEach(t -> t.setLabelType(TagLabel.LabelType.DERIVED));
        data.put("tagAdded", tagLabels);
        script.append(generateAddTagLabelListScript());
      }
      case ENTITY_REFERENCE -> {
        EntityReference ref =
            JsonUtils.readValue(field.getNewValue().toString(), EntityReference.class);
        script.append(
            String.format(
                PROPAGATE_ENTITY_REFERENCE_FIELD_SCRIPT,
                field.getName(),
                field.getName(),
                field.getName(),
                field.getName(),
                field.getName()));
        data.put(field.getName(), ref);
      }
      case NESTED_FIELD -> {
        data.put(field.getName(), field.getNewValue().toString());
        script.append(
            String.format(PROPAGATE_NESTED_FIELD_SCRIPT, desc.nestPath(), field.getName()));
      }
      case SIMPLE_VALUE -> {
        data.put(field.getName(), field.getNewValue());
        script.append(String.format(PROPAGATE_FIELD_SCRIPT, field.getName(), field.getName()));
      }
      case RAW_REPLACE -> {
        data.put(field.getName(), field.getNewValue());
        script.append(
            String.format("ctx._source.%s = params.%s;", field.getName(), field.getName()));
      }
      case EXTERNAL_HANDLER -> {
        // No-op: a dedicated handler (e.g. propagateCertificationTags) drives the cascade.
        return;
      }
    }
    script.append(" ");
  }

  private void appendDeleteScript(
      StringBuilder script,
      Map<String, Object> data,
      FieldChange field,
      PropagationDescriptor desc,
      EntityInterface<?> entity) {
    switch (desc.propagationType()) {
      case ENTITY_REFERENCE_LIST -> {
        if (field.getName().equals(FIELD_FOLLOWERS)) {
          List<EntityReference> refs = copyWithInheritedFlag(entity.getFollowers());
          data.put("removedFollowers", refs);
          script.append(REMOVE_FOLLOWERS_SCRIPT);
        } else {
          List<EntityReference> refs = resolveEntityReferenceList(field.getName(), entity);
          refs.forEach(r -> r.setInherited(true));
          data.put("removed" + capitalizeFirst(field.getName()), refs);
          script.append(generateRemoveListScript(field.getName()));
        }
      }
      case TAG_LABEL_LIST -> {
        List<TagLabel> tagLabels =
            JsonUtils.readOrConvertValues(field.getOldValue(), TagLabel.class);
        tagLabels.forEach(t -> t.setLabelType(TagLabel.LabelType.DERIVED));
        data.put("tagDeleted", tagLabels);
        script.append(generateDeleteTagLabelListScript());
      }
      case ENTITY_REFERENCE -> {
        Object oldValue = field.getOldValue();
        if (!nullOrEmpty(oldValue)) {
          EntityReference ref = JsonUtils.readValue(oldValue.toString(), EntityReference.class);
          script.append(
              String.format(
                  REMOVE_PROPAGATED_ENTITY_REFERENCE_FIELD_SCRIPT,
                  field.getName(),
                  field.getName(),
                  field.getName()));
          data.put(field.getName(), ref);
        }
      }
      case SIMPLE_VALUE -> {
        script.append(String.format(REMOVE_PROPAGATED_FIELD_SCRIPT, field.getName()));
      }
      case NESTED_FIELD -> {
        // displayName is the only nested field, and a reference to an entity without one carries
        // its name, which is what a reindex writes into the child.
        data.put(field.getName(), entity.getName());
        script.append(
            String.format(PROPAGATE_NESTED_FIELD_SCRIPT, desc.nestPath(), field.getName()));
      }
      case RAW_REPLACE -> {
        data.put(field.getName(), field.getOldValue());
        script.append(
            String.format("ctx._source.%s = params.%s;", field.getName(), field.getName()));
      }
      case EXTERNAL_HANDLER -> {
        // No-op: a dedicated handler (e.g. propagateCertificationTags) drives the cascade.
        return;
      }
    }
    script.append(" ");
  }

  private void appendUpdateScript(
      StringBuilder script,
      Map<String, Object> data,
      FieldChange field,
      PropagationDescriptor desc,
      EntityInterface<?> entity) {
    switch (desc.propagationType()) {
      case ENTITY_REFERENCE_LIST -> {
        if (field.getName().equals(FIELD_FOLLOWERS)) {
          List<EntityReference> refs = copyWithInheritedFlag(entity.getFollowers());
          data.put("updatedFollowers", refs);
          script.append(ADD_FOLLOWERS_SCRIPT);
        } else {
          List<EntityReference> refs = resolveEntityReferenceList(field.getName(), entity);
          refs.forEach(r -> r.setInherited(true));
          data.put("updated" + capitalizeFirst(field.getName()), refs);
          script.append(generateAddListScript(field.getName()));
        }
      }
      case TAG_LABEL_LIST -> {
        List<TagLabel> addedTags =
            JsonUtils.readOrConvertValues(field.getNewValue(), TagLabel.class);
        addedTags.forEach(t -> t.setLabelType(TagLabel.LabelType.DERIVED));
        List<TagLabel> deletedTags =
            JsonUtils.readOrConvertValues(field.getOldValue(), TagLabel.class);
        deletedTags.forEach(t -> t.setLabelType(TagLabel.LabelType.DERIVED));
        data.put("tagAdded", addedTags);
        data.put("tagDeleted", deletedTags);
        script.append(generateUpdateTagLabelListScript());
      }
      case ENTITY_REFERENCE -> {
        EntityReference ref =
            JsonUtils.readValue(field.getNewValue().toString(), EntityReference.class);
        script.append(
            String.format(
                UPDATE_PROPAGATED_ENTITY_REFERENCE_FIELD_SCRIPT,
                field.getName(),
                field.getName(),
                field.getName(),
                field.getName(),
                field.getName()));
        data.put(
            "entityBeforeUpdate",
            JsonUtils.readValue(field.getOldValue().toString(), EntityReference.class));
        data.put(field.getName(), ref);
      }
      case SIMPLE_VALUE -> {
        data.put(field.getName(), field.getNewValue());
        script.append(String.format(PROPAGATE_FIELD_SCRIPT, field.getName(), field.getName()));
      }
      case NESTED_FIELD -> {
        data.put(field.getName(), field.getNewValue().toString());
        script.append(
            String.format(PROPAGATE_NESTED_FIELD_SCRIPT, desc.nestPath(), field.getName()));
      }
      case RAW_REPLACE -> {
        data.put(field.getName(), field.getNewValue());
        script.append(
            String.format("ctx._source.%s = params.%s;", field.getName(), field.getName()));
      }
      case EXTERNAL_HANDLER -> {
        // No-op: a dedicated handler (e.g. propagateCertificationTags) drives the cascade.
        return;
      }
    }
    script.append(" ");
  }

  private List<EntityReference> resolveEntityReferenceList(
      String fieldName, EntityInterface<?> entity) {
    return switch (fieldName) {
      case "owners" -> entity.getOwners() != null
          ? JsonUtils.deepCopyList(entity.getOwners(), EntityReference.class)
          : List.of();
      case "domains" -> entity.getDomains() != null
          ? JsonUtils.deepCopyList(entity.getDomains(), EntityReference.class)
          : List.of();
      case "dataProducts" -> entity.getDataProducts() != null
          ? JsonUtils.deepCopyList(entity.getDataProducts(), EntityReference.class)
          : List.of();
      case "followers" -> entity.getFollowers() != null
          ? JsonUtils.deepCopyList(entity.getFollowers(), EntityReference.class)
          : List.of();
      default -> List.of();
    };
  }

  private String generateAddListScript(String fieldName) {
    return String.format(
        """
        if (ctx._source.%1$s == null || ctx._source.%1$s.isEmpty() ||
            (ctx._source.%1$s[0] != null && ctx._source.%1$s[0].inherited == true)) {
          ctx._source.%1$s = params.updated%2$s;
        }
        """,
        fieldName, capitalizeFirst(fieldName));
  }

  private String generateRemoveListScript(String fieldName) {
    // A reference replacement is recorded as delete-old and add-new. The delete branch may
    // restore inherited refs when the child has no explicit refs left.
    return String.format(
        """
        if (ctx._source.%1$s != null) {
          ctx._source.%1$s.removeIf(item -> item != null && item.inherited == true);
          if (ctx._source.%1$s.isEmpty()) {
            ctx._source.%1$s.addAll(params.removed%2$s);
          }
        }
        """,
        fieldName, capitalizeFirst(fieldName));
  }

  private String generateAddTagLabelListScript() {
    return addTagLabelListBlock("ctx._source.tags") + SearchClient.TAG_RESEPARATION_SCRIPT;
  }

  private String addTagLabelListBlock(String tagPath) {
    return String.format(
        """
        if (%1$s == null) {
          %1$s = [];
        }
        if (params.tagAdded != null) {
          for (def newTag : params.tagAdded) {
            boolean exists = false;
            for (def existing : %1$s) {
              if (existing.tagFQN.equalsIgnoreCase(newTag.tagFQN)) {
                exists = true;
                break;
              }
            }
            if (!exists) {
              %1$s.add(newTag);
            }
          }
        }
        Collections.sort(%1$s, (o1, o2) -> o1.tagFQN.compareTo(o2.tagFQN));
        """,
        tagPath);
  }

  /**
   * Removes a parent's tags from a child doc, but only the copies the parent-to-child cascade wrote,
   * which it stamps {@code DERIVED}. A child that carries the same term in its own right -- applied
   * manually, by a tool, or propagated along lineage ({@code PROPAGATED}) -- keeps it; matching on
   * tagFQN alone used to strip it.
   *
   * <p>An absent {@code labelType} is treated as user-applied, not system-applied: {@code
   * tagLabel.json} defaults the field to {@code Manual}, so a doc missing it most likely carries a
   * manual label. Getting this backwards trades a visible, reindex-clearable orphan for silent
   * removal of a label a user set — the very stripping this block exists to stop.
   *
   * <p>Unlike the add block, this one walks the labels already on the child doc rather than the
   * labels it was handed, so it has to tolerate a malformed one. A Painless exception is not covered
   * by {@code conflicts=proceed}: it aborts the whole update-by-query, and since the fan-out is
   * submitted with {@code wait_for_completion=false} the abort surfaces only in the task result,
   * which nothing reads. One stored label missing {@code tagFQN} would otherwise silently drop the
   * removal for every other document in the request.
   */
  private String deleteTagLabelListBlock(String tagPath) {
    return String.format(
        """
        if (%1$s != null && params.tagDeleted != null) {
          for (int i = %1$s.size() - 1; i >= 0; i--) {
            def existingTag = %1$s[i];
            if (existingTag == null || existingTag.tagFQN == null) {
              continue;
            }
            def existingLabelType = existingTag.labelType;
            boolean inherited = existingLabelType != null
                && existingLabelType.equalsIgnoreCase('%2$s');
            if (inherited) {
              for (int j = 0; j < params.tagDeleted.size(); j++) {
                def removedTag = params.tagDeleted[j];
                if (removedTag != null && existingTag.tagFQN.equalsIgnoreCase(removedTag.tagFQN)) {
                  %1$s.remove(i);
                  break;
                }
              }
            }
          }
        }
        """,
        tagPath, TagLabel.LabelType.DERIVED.value());
  }

  private String generateDeleteTagLabelListScript() {
    return deleteTagLabelListBlock("ctx._source.tags") + SearchClient.TAG_RESEPARATION_SCRIPT;
  }

  private String generateUpdateTagLabelListScript() {
    return deleteTagLabelListBlock("ctx._source.tags")
        + addTagLabelListBlock("ctx._source.tags")
        + SearchClient.TAG_RESEPARATION_SCRIPT;
  }

  private String generateEmbeddedTestCaseTagLabelScript(
      boolean hasAddedTags, boolean hasDeletedTags) {
    StringBuilder script = new StringBuilder("if (ctx._source.testCase != null) { ");
    if (hasDeletedTags) {
      script.append(deleteTagLabelListBlock("ctx._source.testCase.tags"));
    }
    if (hasAddedTags) {
      script.append(addTagLabelListBlock("ctx._source.testCase.tags"));
    }
    script.append(" }");
    return script.toString();
  }

  public void deleteByScript(String entityType, String scriptTxt, Map<String, Object> params) {
    Timer.Sample searchSample = RequestLatencyContext.startSearchOperation();
    try {
      IndexMapping indexMapping = getIndexMapping(entityType);
      for (String writeIndex : getWriteIndexNames(indexMapping)) {
        searchClient.deleteByScript(writeIndex, scriptTxt, params);
      }
    } catch (Exception ie) {
      LOG.error("Issue deleting search document for entityType [{}]", entityType, ie);
    } finally {
      RequestLatencyContext.endSearchOperation(searchSample);
    }
  }

  /**
   * Delete search index for an entity only (no lifecycle events).
   * This method is used by SearchIndexHandler.
   */
  public void deleteEntityIndex(EntityInterface<?> entity) {
    if (entity == null) {
      LOG.debug("Entity or EntityReference is null, cannot perform delete.");
      return;
    }

    if (refreshIfOntologyTerm(entity.getEntityReference())) {
      return;
    }

    if (!checkIfIndexingIsSupported(entity.getEntityReference().getType())) {
      LOG.debug(
          "Indexing is not supported for entity type: {}", entity.getEntityReference().getType());
      return;
    }

    String entityId = entity.getId().toString();
    String entityType = entity.getEntityReference().getType();
    refreshChunkAccessAfterDelete(entity);
    if (shouldSkipStreamingIndexing(
        entityType, entityId, entity.getFullyQualifiedName(), "deleteEntityIndex")) {
      return;
    }
    IndexMapping indexMapping = entityIndexMap.get(entityType);
    Timer.Sample searchSample = RequestLatencyContext.startSearchOperation();
    try {
      for (String writeIndex : getWriteIndexNames(indexMapping)) {
        searchClient.deleteEntity(writeIndex, entityId);
      }
      deleteOrUpdateChildren(entity, indexMapping);
      if (Entity.TABLE.equals(entityType)) {
        deleteTableColumns((Table) entity);
      } else {
        deleteDescendantColumns(entity, entityType);
      }
      invalidateLineageAfterDelete(entity, indexMapping);
    } catch (Exception ie) {
      SearchIndexRetryQueue.enqueue(
          entityId,
          entity.getFullyQualifiedName(),
          SearchIndexRetryQueue.failureReason("deleteEntityIndex", ie));
      LOG.error(
          "Issue deleting the search document for entityID [{}] and entityType [{}]",
          entityId,
          entityType,
          ie);
    } finally {
      RequestLatencyContext.endSearchOperation(searchSample);
    }
  }

  public void deleteEntityByFQNPrefix(EntityInterface<?> entity) {
    if (entity != null) {
      String entityType = entity.getEntityReference().getType();
      String fqn = entity.getFullyQualifiedName();
      if (!getSearchClient().isClientAvailable()) {
        SearchIndexRetryQueue.enqueue(
            entity.getId() != null ? entity.getId().toString() : null,
            fqn,
            "deleteEntityByFQNPrefix: Search client unavailable");
        return;
      }
      IndexMapping indexMapping = entityIndexMap.get(entityType);
      Timer.Sample searchSample = RequestLatencyContext.startSearchOperation();
      try {
        for (String writeIndex : getWriteIndexNames(indexMapping)) {
          searchClient.deleteEntityByFQNPrefix(writeIndex, fqn);
        }
        invalidateLineageAfterDelete(entity, indexMapping);
      } catch (Exception ie) {
        SearchIndexRetryQueue.enqueue(
            entity.getId() != null ? entity.getId().toString() : null,
            fqn,
            SearchIndexRetryQueue.failureReason("deleteEntityByFQNPrefix", ie));
        LOG.error(
            "Issue deleting the search document for entityFQN [{}] and entityType [{}]",
            fqn,
            entityType,
            ie);
      } finally {
        RequestLatencyContext.endSearchOperation(searchSample);
      }
    }
  }

  public void deleteTimeSeriesEntityById(EntityTimeSeriesInterface entity) {
    if (entity != null) {
      String entityId = entity.getId().toString();
      String entityType = entity.getEntityReference().getType();
      IndexMapping indexMapping = entityIndexMap.get(entityType);
      Timer.Sample searchSample = RequestLatencyContext.startSearchOperation();
      try {
        for (String writeIndex : getWriteIndexNames(indexMapping)) {
          searchClient.deleteEntity(writeIndex, entityId);
        }
      } catch (Exception ie) {
        SearchIndexRetryQueue.enqueue(
            entityId,
            entity.getEntityReference() != null
                ? entity.getEntityReference().getFullyQualifiedName()
                : null,
            entityType,
            SearchIndexRetryQueue.failureReason("deleteTimeSeriesEntityById", ie));
        LOG.error(
            "Issue deleting the search document for entityID [{}] and entityType [{}]",
            entityId,
            entityType,
            ie);
      } finally {
        RequestLatencyContext.endSearchOperation(searchSample);
      }
    }
  }

  /**
   * Soft delete or restore search index for an entity only (no lifecycle events).
   * This method is used by SearchIndexHandler.
   */
  public void softDeleteOrRestoreEntityIndex(EntityInterface<?> entity, boolean delete) {
    if (entity == null) {
      LOG.debug("Entity or EntityReference is null, cannot perform soft delete or restore.");
      return;
    }

    if (refreshIfOntologyTerm(entity.getEntityReference())) {
      return;
    }

    if (!checkIfIndexingIsSupported(entity.getEntityReference().getType())) {
      LOG.debug(
          "Indexing is not supported for entity type: {}", entity.getEntityReference().getType());
      return;
    }

    String entityId = entity.getId().toString();
    String entityType = entity.getEntityReference().getType();
    refreshChunkAccessAfterSoftDelete(entity, delete);
    if (shouldSkipStreamingIndexing(
        entityType, entityId, entity.getFullyQualifiedName(), "softDeleteOrRestoreEntityIndex")) {
      return;
    }
    IndexMapping indexMapping = entityIndexMap.get(entityType);
    SoftDeleteScript script = new SoftDeleteScript(delete);
    Timer.Sample searchSample = RequestLatencyContext.startSearchOperation();
    try {
      for (String writeIndex : getWriteIndexNames(indexMapping)) {
        searchClient.softDeleteOrRestoreEntity(writeIndex, entityId, script.painless());
      }
      softDeleteOrRestoredChildren(entity.getEntityReference(), indexMapping, delete);
      reindexQueriesForDomainSource(entityType, entity.getId(), entity.getFullyQualifiedName());

      if (Entity.TABLE.equals(entityType)) {
        softDeleteOrRestoreTableColumns((Table) entity, delete);
      }
      invalidateLineageAfterDelete(entity, indexMapping);
    } catch (Exception ie) {
      SearchIndexRetryQueue.enqueue(
          entityId,
          entity.getFullyQualifiedName(),
          SearchIndexRetryQueue.failureReason("softDeleteOrRestoreEntityIndex", ie));
      logQueuedWriteFailure(
          ie,
          "Issue soft deleting the search document for entityID [{}] and entityType [{}]",
          entityId,
          entityType);
    } finally {
      RequestLatencyContext.endSearchOperation(searchSample);
    }
  }

  /**
   * Clears the cached lineage pages and walks a delete, soft delete or restore can leave stale:
   * any that hold the asset, or the assets beneath it that its delete takes along. The search
   * writes before this refresh the index, so a walk that starts afterwards reads the change
   * (ADR:2026-12-22-impact-analysis-counts-each-asset-once-from-one-cached-walk).
   */
  private void invalidateLineageAfterDelete(EntityInterface<?> entity, IndexMapping indexMapping) {
    if (SearchIndex.carriesLineage(entity.getEntityReference().getType())
        || !childAliasesOf(indexMapping).isEmpty()) {
      searchClient.invalidateLineageCacheAfterDelete();
    }
  }

  // The failed write is already queued and the retry rebuilds the document, so a version conflict
  // is a warning
  // (ADR:2026-11-19-a-single-document-version-conflict-is-queued-and-logged-as-a-warning).
  private static void logQueuedWriteFailure(
      Exception failure, String message, String entityId, String entityType) {
    if (SearchUtils.isVersionConflict(failure)) {
      LOG.warn(message + ": a concurrent write held it; queued for retry", entityId, entityType);
    } else {
      LOG.error(message, entityId, entityType, failure);
    }
  }

  private void softDeleteOrRestoreTableColumns(Table table, boolean delete) {
    IndexMapping columnIndexMapping = columnIndexMappingIfEnabled();
    if (columnIndexMapping == null) {
      return;
    }

    SoftDeleteScript script = new SoftDeleteScript(delete);
    try {
      searchClient.updateChildren(
          getWriteIndexNames(columnIndexMapping),
          new ImmutablePair<>("table.id", table.getId().toString()),
          new ImmutablePair<>(script.painless(), null));
    } catch (Exception e) {
      LOG.error(
          "Issue soft deleting/restoring columns for table [{}]: {}",
          table.getFullyQualifiedName(),
          e.getMessage());
      if (e instanceof RuntimeException re) {
        throw re;
      }
      throw new RuntimeException(e);
    }
  }

  /**
   * Strips references to hard-deleted entities from search documents' custom-property values, at
   * entity level and on columns. Called after the delete commits with the holders it found, so
   * their documents are selected by id even where the mapping cannot match the reference (a
   * nested child column, or an index without typed custom properties); column documents are
   * matched by the reference itself. Fans out to staged indexes so a running reindex keeps it.
   */
  public void removeCustomPropertyReferences(List<UUID> deletedIds, Set<UUID> holders) {
    List<String> ids = deletedIds.stream().map(UUID::toString).toList();
    List<String> holderIds = holders.stream().map(UUID::toString).toList();
    try {
      List<String> targets = customPropertyReferenceTargets();
      List<List<String>> batches =
          holderIds.isEmpty()
              ? List.of(List.of())
              : Lists.partition(holderIds, MAX_HOLDER_IDS_PER_CLEANUP_REQUEST);
      for (int i = 0; i < batches.size(); i++) {
        // The reference match covers every holder at once, so only the first request carries it.
        removeCustomPropertyReferences(targets, ids, batches.get(i), i == 0);
      }
    } catch (IOException | RuntimeException e) {
      LOG.error("Failed to remove custom-property references to {} from search", ids, e);
    }
  }

  private void removeCustomPropertyReferences(
      List<String> targets, List<String> ids, List<String> holderIds, boolean matchByReference)
      throws IOException {
    searchClient.updateChildrenByNestedField(
        targets,
        holderIds,
        matchByReference
            ? List.of("customPropertiesTyped", "columns.customPropertiesTyped")
            : List.of(),
        "refId",
        withUppercase(ids),
        new ImmutablePair<>(REMOVE_CUSTOM_PROPERTY_REFERENCES_SCRIPT, Map.of("ids", ids)));
  }

  /**
   * The global alias, plus the indexes of entities that have custom properties but are not under
   * it (e.g. user and team), each with its staged index.
   */
  private List<String> customPropertyReferenceTargets() {
    return globalAliasAndIndexesOutsideIt(SearchRepository::supportsCustomProperties);
  }

  /**
   * The global alias, plus the indexes outside it whose entities have one of {@code fields} (user
   * and team documents hold domains, teams and owners), each with its staged index.
   */
  private List<String> referenceCopyTargets(List<String> fields) {
    return globalAliasAndIndexesOutsideIt(
        entityType ->
            Entity.hasEntityRepository(entityType)
                && !Entity.isTimeSeriesEntity(entityType)
                && fields.stream().anyMatch(field -> Entity.entityHasField(entityType, field)));
  }

  private List<String> globalAliasAndIndexesOutsideIt(Predicate<String> entityTypeFilter) {
    Set<String> targets =
        new LinkedHashSet<>(getWriteFanoutTargets(getIndexOrAliasName(GLOBAL_SEARCH_ALIAS)));
    indexesOutsideGlobalAlias(entityIndexMap, entityTypeFilter)
        .forEach(
            mapping -> targets.addAll(getWriteFanoutTargets(mapping.getIndexName(clusterAlias))));
    return List.copyOf(targets);
  }

  static List<IndexMapping> indexesOutsideGlobalAlias(
      Map<String, IndexMapping> indexes, Predicate<String> entityTypeFilter) {
    return indexes.entrySet().stream()
        .filter(e -> !listOrEmpty(e.getValue().getParentAliases()).contains(GLOBAL_SEARCH_ALIAS))
        .filter(e -> entityTypeFilter.test(e.getKey()))
        .map(Map.Entry::getValue)
        .toList();
  }

  private static boolean supportsCustomProperties(String entityType) {
    return CustomPropertyReferences.hasEntityTable(entityType)
        && Entity.getEntityRepository(entityType)
            .getAllowedFieldsCopy()
            .contains(Entity.FIELD_EXTENSION);
  }

  /** Documents written before 2.1 may hold a reference id as the client sent it. */
  private static List<String> withUppercase(List<String> ids) {
    List<String> values = new ArrayList<>(ids);
    ids.forEach(id -> values.add(id.toUpperCase(Locale.ROOT)));
    return values;
  }

  public void deleteOrUpdateChildren(EntityInterface<?> entity, IndexMapping indexMapping)
      throws IOException {
    String docId = entity.getId().toString();
    String entityType = entity.getEntityReference().getType();
    switch (entityType) {
      case Entity.DOMAIN -> {
        // Assets store the domain in the plural "domains" array, so strip the deleted domain from
        // every referencing asset by matching domains.id. Matching the singular "domain" field left
        // stale references behind, which a same-named recreated domain then inherited (#28923).
        updateChildrenOrRetryLater(
            globalAliasAndStagedIndexes(),
            new ImmutablePair<>("domains.id", docId),
            new ImmutablePair<>(
                REMOVE_DOMAINS_CHILDREN_SCRIPT, Collections.singletonMap("id", docId)));
        // we are doing below because we want to delete the data products with domain when domain is
        // deleted
        searchClient.deleteEntityByFields(
            childWriteTargets(childAliasesOf(indexMapping)),
            List.of(new ImmutablePair<>(entityType + ".id", docId)));
      }
      case Entity.DATA_PRODUCT -> updateChildrenOrRetryLater(
          globalAliasAndStagedIndexes(),
          new ImmutablePair<>("dataProducts.id", docId),
          new ImmutablePair<>(
              REMOVE_DATA_PRODUCTS_CHILDREN_SCRIPT,
              Collections.singletonMap("fqn", entity.getFullyQualifiedName())));

      case Entity.TAG, Entity.GLOSSARY_TERM -> updateChildrenOrRetryLater(
          globalAliasAndStagedIndexes(),
          new ImmutablePair<>("tags.tagFQN", entity.getFullyQualifiedName()),
          new ImmutablePair<>(
              REMOVE_TAGS_CHILDREN_SCRIPT,
              Collections.singletonMap("fqn", entity.getFullyQualifiedName())));
      case Entity.TEST_SUITE -> {
        TestSuite testSuite = (TestSuite) entity;
        if (Boolean.TRUE.equals(testSuite.getBasic())) {
          searchClient.deleteEntityByFields(
              childWriteTargets(childAliasesOf(indexMapping)),
              List.of(new ImmutablePair<>("testSuite.id", docId)));
        } else {
          searchClient.updateChildren(
              childWriteTargets(childAliasesOf(indexMapping)),
              new ImmutablePair<>("testSuites.id", testSuite.getId().toString()),
              new ImmutablePair<>(
                  REMOVE_TEST_SUITE_CHILDREN_SCRIPT,
                  Collections.singletonMap("suiteId", testSuite.getId().toString())));
        }
      }
      case Entity.API_SERVICE,
          Entity.DASHBOARD_SERVICE,
          Entity.DATABASE_SERVICE,
          Entity.MESSAGING_SERVICE,
          Entity.PIPELINE_SERVICE,
          Entity.MLMODEL_SERVICE,
          Entity.STORAGE_SERVICE,
          Entity.SEARCH_SERVICE,
          Entity.SECURITY_SERVICE,
          Entity.DRIVE_SERVICE -> searchClient.deleteEntityByFields(
          childWriteTargets(childAliasesOf(indexMapping)),
          List.of(new ImmutablePair<>("service.id", docId)));
        // Knowledge Center pages are nested via FQN (parent.fqn -> parent.fqn.child),
        // not via a parent.id field on the child doc. A recursive hard-delete on the
        // parent must therefore also remove every descendant from search by FQN
        // prefix; otherwise stale child docs survive in the index and re-appear in
        // hierarchy / search results until a full reindex.
      case Entity.PAGE -> deleteEntityByFQNPrefix(entity);
      default -> {
        List<String> indexNames = childWriteTargets(childAliasesOf(indexMapping));
        if (!indexNames.isEmpty()) {
          searchClient.deleteEntityByFields(
              indexNames, List.of(new ImmutablePair<>(entityType + ".id", docId)));
        }
      }
    }
  }

  public void softDeleteOrRestoredChildren(
      EntityReference entityReference, IndexMapping indexMapping, boolean delete)
      throws IOException {
    String entityType = entityReference.getType();
    // Service entities propagate child deletions through a shared service.id field; everything
    // else uses the entity-type-specific <type>.id. Reuses the canonical SERVICE_ENTITY_SET that
    // updateChildrenForSearchPropagation also relies on, so the contract stays in one place.
    String parentIdField =
        SERVICE_ENTITY_SET.contains(entityType) ? "service.id" : entityType + ".id";
    List<Pair<String, String>> parentMatch =
        List.of(new ImmutablePair<>(parentIdField, entityReference.getId().toString()));
    // Each childAlias is an entity-type name (per indexMapping.json) whose capability names the
    // field that marks its docs deleted, so one script runs per field and never reaches an index
    // without one. A cascade writes no search document per descendant, so this update is the only
    // one: an incident under the parent takes its test case's flag here.
    for (String deletedField : childDeletedFields(indexMapping)) {
      SoftDeleteScript script = new SoftDeleteScript(delete, deletedField);
      List<String> targets =
          filterChildWriteTargetsByCapability(indexMapping, script::compatibleWith);
      searchClient.softDeleteOrRestoreChildren(targets, script.painless(), parentMatch);
    }
  }

  private List<String> childDeletedFields(IndexMapping indexMapping) {
    return childAliasesWithCapability(
            indexMapping, capability -> capability != null && capability.hasFieldDeleted())
        .stream()
        .map(alias -> EntityIndexCapabilityRegistry.get(alias).deletedField())
        .distinct()
        .toList();
  }

  public String getScriptWithParams(
      EntityInterface<?> entity,
      Map<String, Object> fieldAddParams,
      ChangeDescription changeDescription) {
    List<FieldChange> fieldsAdded = changeDescription.getFieldsAdded();
    StringBuilder scriptTxt = new StringBuilder();
    fieldAddParams.put("updatedAt", entity.getUpdatedAt());
    scriptTxt.append("ctx._source.updatedAt=params.updatedAt;");
    if (getChangedFieldNames(changeDescription).contains(FIELD_FOLLOWERS)) {
      fieldAddParams.put(
          "addedFollowers", changedFollowerIds(fieldsAdded, FieldChange::getNewValue));
      fieldAddParams.put(
          "removedFollowers",
          changedFollowerIds(changeDescription.getFieldsDeleted(), FieldChange::getOldValue));
      scriptTxt.append(FOLLOWERS_UPDATE_SCRIPT);
    }
    for (FieldChange fieldChange : fieldsAdded) {
      if (fieldChange.getName().equalsIgnoreCase("extension")) {
        String entityType = entity.getEntityReference().getType();
        List<Map<String, Object>> customPropertiesTyped =
            SearchIndexUtils.buildTypedCustomProperties(entity.getExtension(), entityType);
        fieldAddParams.put("customPropertiesTyped", customPropertiesTyped);
        fieldAddParams.put("extension", entity.getExtension());
        scriptTxt.append("ctx._source.customPropertiesTyped = params.customPropertiesTyped;");
        scriptTxt.append("ctx._source.extension = params.extension;");
      }
      if (fieldChange.getName().equalsIgnoreCase(FIELD_DESCRIPTION)) {
        fieldAddParams.put(FIELD_DESCRIPTION, entity.getDescription());
        scriptTxt.append("ctx._source.description = params.description;");
      }
    }

    for (FieldChange fieldChange : changeDescription.getFieldsDeleted()) {
      if (fieldChange.getName().equalsIgnoreCase(FIELD_DESCRIPTION)) {
        scriptTxt.append("ctx._source.description = null;");
      }
    }

    for (FieldChange fieldChange : changeDescription.getFieldsUpdated()) {
      if (fieldChange.getName().equalsIgnoreCase(FIELD_DESCRIPTION)) {
        fieldAddParams.put(FIELD_DESCRIPTION, entity.getDescription());
        scriptTxt.append("ctx._source.description = params.description;");
      }
      if (fieldChange.getName().equalsIgnoreCase(FIELD_USAGE_SUMMARY)) {
        UsageDetails usageSummary = (UsageDetails) fieldChange.getNewValue();
        fieldAddParams.put(fieldChange.getName(), JsonUtils.getMap(usageSummary));
        scriptTxt.append("ctx._source.usageSummary = params.usageSummary;");
      }
      if (entity.getEntityReference().getType().equals(QUERY)
          && fieldChange.getName().equalsIgnoreCase("queryUsedIn")) {
        fieldAddParams.put(
            fieldChange.getName(),
            JsonUtils.convertValue(
                fieldChange.getNewValue(),
                new TypeReference<List<LinkedHashMap<String, String>>>() {}));
        fieldAddParams.put(FIELD_DOMAINS, buildEntityRefListWithDisplayName(entity.getDomains()));
        scriptTxt.append("ctx._source.queryUsedIn = params.queryUsedIn;");
        scriptTxt.append("ctx._source.domains = params.domains;");
      }
      if (fieldChange.getName().equalsIgnoreCase("votes")) {
        // The same shape the index builder writes, with the total that ranks by votes.
        int upVotes = 0;
        int downVotes = 0;
        if (entity.getVotes() != null) {
          upVotes = Objects.requireNonNullElse(entity.getVotes().getUpVotes(), 0);
          downVotes = Objects.requireNonNullElse(entity.getVotes().getDownVotes(), 0);
        }
        fieldAddParams.put("votes", Map.of("upVotes", upVotes, "downVotes", downVotes));
        fieldAddParams.put("totalVotes", Math.max(upVotes - downVotes, 0));
        scriptTxt.append("ctx._source.votes = params.votes;");
        scriptTxt.append("ctx._source.totalVotes = params.totalVotes;");
      }
      if (fieldChange.getName().equalsIgnoreCase("pipelineStatus")) {
        scriptTxt.append(
            "if (ctx._source.containsKey('pipelineStatus')) { ctx._source.pipelineStatus = params.newPipelineStatus; } else { ctx._source['pipelineStatus'] = params.newPipelineStatus;}");
        Map<String, Object> doc = JsonUtils.getMap(entity);
        fieldAddParams.put("newPipelineStatus", doc.get("pipelineStatus"));
      }
      if (fieldChange.getName().equalsIgnoreCase("extension")) {
        String entityType = entity.getEntityReference().getType();
        List<Map<String, Object>> customPropertiesTyped =
            SearchIndexUtils.buildTypedCustomProperties(entity.getExtension(), entityType);
        fieldAddParams.put("customPropertiesTyped", customPropertiesTyped);
        fieldAddParams.put("extension", entity.getExtension());
        scriptTxt.append("ctx._source.customPropertiesTyped = params.customPropertiesTyped;");
        scriptTxt.append("ctx._source.extension = params.extension;");
      }
    }
    return scriptTxt.toString();
  }

  private static List<String> changedFollowerIds(
      List<FieldChange> changes, Function<FieldChange, Object> value) {
    return listOrEmpty(changes).stream()
        .filter(change -> FIELD_FOLLOWERS.equals(change.getName()))
        .flatMap(
            change ->
                JsonUtils.readOrConvertValues(value.apply(change), EntityReference.class).stream())
        .map(follower -> follower.getId().toString())
        .toList();
  }

  public ScriptedPartialUpdate buildBulkScriptedPartialUpdate(EntityInterface<?> entity) {
    return buildBulkScriptedPartialUpdate(entity, null);
  }

  public ScriptedPartialUpdate buildRelationshipDocumentUpdate(
      EntityInterface<?> entity, Map<String, Object> document) {
    return relationshipDocumentUpdate(relationshipRevisionSpec(entity), document);
  }

  /** Only materialize the final, possibly enriched or stripped document for a scripted update. */
  public static ScriptedPartialUpdate buildBulkRelationshipDocumentUpdate(
      EntityInterface<?> entity, String entityType, Supplier<Map<String, Object>> document) {
    final RelationshipRevisionSpec spec = relationshipRevisionSpec(entity, entityType);
    return spec == null ? null : relationshipDocumentUpdate(spec, document.get());
  }

  private static ScriptedPartialUpdate relationshipDocumentUpdate(
      RelationshipRevisionSpec spec, Map<String, Object> document) {
    return spec == null || document == null
        ? null
        : new ScriptedPartialUpdate(spec.documentUpdateScript(), new HashMap<>(document), true);
  }

  public ScriptedPartialUpdate buildBulkScriptedPartialUpdate(
      EntityInterface<?> entity, Long relationshipRevision) {
    RelationshipRevisionSpec revisionSpec = relationshipRevisionSpec(entity);
    if (revisionSpec == null || relationshipRevision == null) {
      return null;
    }
    ChangeDescription changeDescription = getEffectiveChangeDescription(entity);
    if (changeDescription != null) {
      if (!Set.of(revisionSpec.relationshipField()).equals(getChangedFieldNames(changeDescription))
          || !hasRelationshipReplacement(changeDescription, revisionSpec.relationshipField())) {
        return null;
      }
      boolean isNonVersionedUpdate =
          entity.getChangeDescription() != null
              && Objects.equals(
                  entity.getVersion(), entity.getChangeDescription().getPreviousVersion());
      if (!isNonVersionedUpdate) {
        return null;
      }
    }
    Map<String, Object> parameters = new HashMap<>();
    Object relationships = JsonUtils.getMap(entity).get(revisionSpec.relationshipField());
    parameters.put(
        revisionSpec.relationshipField(), relationships == null ? List.of() : relationships);
    parameters.put(revisionSpec.revisionField(), relationshipRevision);
    return new ScriptedPartialUpdate(revisionSpec.replacementScript(), parameters);
  }

  private ScriptedPartialUpdate buildScriptedPartialUpdate(
      EntityInterface<?> entity,
      ChangeDescription changeDescription,
      boolean isNonVersionedUpdate) {
    if (!isNonVersionedUpdate || !canUseScriptedPartialUpdate(changeDescription)) {
      return null;
    }
    Map<String, Object> parameters = new HashMap<>();
    String script = getScriptWithParams(entity, parameters, changeDescription);
    return new ScriptedPartialUpdate(script, parameters);
  }

  /**
   * Suppresses child propagation for a doc rebuilt from the database. Clearing only {@code
   * changeDescription} is not enough: {@link #getEffectiveChangeDescription} prefers {@code
   * incrementalChangeDescription}, and a freshly re-read entity still carries whichever one its last
   * real update wrote. That stale delta gets replayed as a fresh cascade — so a caller re-indexing an
   * asset right after removing a tag would replay the earlier *add* and put the tag back on every
   * child doc, racing its own removal because both fan out as async update-by-query.
   */
  private static void clearChangeDescriptions(EntityInterface<?> entity) {
    entity.setChangeDescription(null);
    entity.setIncrementalChangeDescription(null);
  }

  private ChangeDescription getEffectiveChangeDescription(EntityInterface<?> entity) {
    ChangeDescription incrementalChangeDescription = entity.getIncrementalChangeDescription();
    return !isNullOrEmptyChangeDescription(incrementalChangeDescription)
        ? incrementalChangeDescription
        : entity.getChangeDescription();
  }

  private boolean canUseScriptedPartialUpdate(ChangeDescription changeDescription) {
    Set<String> changedFieldNames = getChangedFieldNames(changeDescription);
    return !changedFieldNames.isEmpty()
        && changedFieldNames.stream().allMatch(PARTIAL_SCRIPT_SUPPORTED_FIELDS::contains)
        && !hasRelationshipReplacement(changeDescription, TEST_SUITES)
        && !hasRelationshipReplacement(changeDescription, TESTS);
  }

  private boolean hasRelationshipReplacement(
      ChangeDescription changeDescription, String relationshipField) {
    return changeDescription != null
        && listOrEmpty(changeDescription.getFieldsUpdated()).stream()
            .anyMatch(fieldChange -> relationshipField.equals(fieldChange.getName()));
  }

  private Set<String> getChangedFieldNames(ChangeDescription changeDescription) {
    if (changeDescription == null) {
      return Collections.emptySet();
    }

    Set<String> changedFields = new HashSet<>();
    listOrEmpty(changeDescription.getFieldsAdded())
        .forEach(fieldChange -> changedFields.add(fieldChange.getName()));
    listOrEmpty(changeDescription.getFieldsUpdated())
        .forEach(fieldChange -> changedFields.add(fieldChange.getName()));
    listOrEmpty(changeDescription.getFieldsDeleted())
        .forEach(fieldChange -> changedFields.add(fieldChange.getName()));
    return changedFields;
  }

  /**
   * The single funnel for scoped search reads: policy compilation, exactness and hidden-value
   * checks, system-read metrics and the disabled column-index guard, over the current client.
   */
  public SearchGateway getSearchGateway() {
    SearchClient client = getSearchClient();
    GatewayBinding binding = gatewayBinding;
    if (binding == null || binding.client() != client) {
      ReadPolicyFactory policies =
          new ReadPolicyFactory(client.getRbacConditionEvaluator(), new FieldVisibility(this));
      binding =
          new GatewayBinding(
              client,
              new SearchGateway(
                  client.searchEngine(),
                  policies,
                  this::targetsDisabledColumnIndex,
                  MEMORY_EVIDENCE));
      gatewayBinding = binding;
    }
    return binding.gateway();
  }

  public Response search(SearchRequest request, SubjectContext subjectContext) throws IOException {
    return MEMORY_EVIDENCE.redact(
        getSearchGateway().search(request, AccessScope.forUser(subjectContext)), subjectContext);
  }

  /** Runs a keyword search using the enforcement decision already captured by the server caller. */
  public Response search(
      SearchRequest request,
      SubjectContext subjectContext,
      SearchAccessDecision searchAccessDecision)
      throws IOException {
    return MEMORY_EVIDENCE.redact(
        getSearchGateway()
            .search(request, AccessScope.forUser(subjectContext), searchAccessDecision),
        subjectContext);
  }

  /**
   * Whether {@code index} names only the column index while column indexing is off. Such a search
   * gets an empty result rather than a missing-index error: the index is gone on purpose, and
   * callers like the Explore Columns tab cannot tell that apart from a broken cluster.
   */
  boolean targetsDisabledColumnIndex(String index) {
    return !nullOrEmpty(index)
        && !isColumnIndexingEnabled()
        && getIndexOrAliasName(Entity.TABLE_COLUMN).equals(getIndexOrAliasName(index));
  }

  static Response emptySearchResponse() {
    return Response.ok(EMPTY_SEARCH_RESPONSE, MediaType.APPLICATION_JSON_TYPE).build();
  }

  public int countSearchResults(SearchRequest baseRequest, SubjectContext subjectContext)
      throws IOException {
    SearchRequest countRequest =
        new SearchRequest()
            .withQuery(baseRequest.getQuery())
            .withIndex(baseRequest.getIndex())
            .withQueryFilter(baseRequest.getQueryFilter())
            .withPostFilter(baseRequest.getPostFilter())
            .withDeleted(baseRequest.getDeleted())
            .withDomains(baseRequest.getDomains())
            .withApplyDomainFilter(baseRequest.getApplyDomainFilter())
            .withSize(0)
            .withFrom(0)
            .withFetchSource(false)
            .withTrackTotalHits(true)
            .withIncludeAggregations(false);
    SearchResultListMapper countResult =
        getSearchGateway().searchForExport(countRequest, AccessScope.forUser(subjectContext));
    long total = countResult.getTotal();
    if (total > Integer.MAX_VALUE) {
      throw new IllegalStateException("Search results count exceeds supported maximum: " + total);
    }
    return (int) total;
  }

  public void exportSearchResultsCsvStream(
      SearchRequest baseRequest,
      SubjectContext subjectContext,
      int totalHits,
      int from,
      java.io.OutputStream output)
      throws IOException {
    java.io.BufferedWriter writer =
        new java.io.BufferedWriter(
            new java.io.OutputStreamWriter(output, java.nio.charset.StandardCharsets.UTF_8));
    try {
      writer.write(SearchResultCsvExporter.CSV_HEADER);
      writer.newLine();
      writer.flush();

      if (totalHits > 0) {
        writeCsvBatches(baseRequest, subjectContext, writer, totalHits, from);
      }
    } finally {
      writer.flush();
    }
  }

  private void writeCsvBatches(
      SearchRequest baseRequest,
      SubjectContext subjectContext,
      java.io.BufferedWriter writer,
      int totalHits,
      int from)
      throws IOException {
    long startTime = System.currentTimeMillis();
    long timeoutMs = 5 * 60 * 1000L;
    int exported = 0;
    int maxIterations = (totalHits / SearchResultCsvExporter.BATCH_SIZE) + 2;
    int iteration = 0;
    List<Object> searchAfter = null;

    String sortField = resolveSortField(baseRequest.getSortFieldParam());
    List<String> sourceFields = buildSourceFields(sortField);

    while (exported < totalHits && iteration < maxIterations) {
      iteration++;
      enforceTimeout(startTime, timeoutMs);

      int remaining = totalHits - exported;
      int batchSize = Math.min(SearchResultCsvExporter.BATCH_SIZE, remaining);
      SearchRequest batchRequest =
          buildBatchRequest(baseRequest, sortField, sourceFields, searchAfter, batchSize);

      // On the first batch, use from-based pagination to skip to the requested offset.
      // Subsequent batches use search_after (set above from the previous batch).
      if (iteration == 1 && from > 0) {
        batchRequest.withFrom(from);
      }

      SearchResultListMapper batch =
          getSearchGateway().searchForExport(batchRequest, AccessScope.forUser(subjectContext));

      if (batch.getResults().isEmpty()) {
        break;
      }

      for (Map<String, Object> source : batch.getResults()) {
        if (exported >= totalHits) {
          break;
        }
        writer.write(SearchResultCsvExporter.toCsvRow(source));
        writer.newLine();
        exported++;
      }
      writer.flush();

      if (batch.getLastHitSortValues() != null) {
        searchAfter = Arrays.asList(batch.getLastHitSortValues());
      } else {
        break;
      }
    }
    writer.flush();
  }

  private String resolveSortField(String sortFieldParam) {
    if (sortFieldParam == null || sortFieldParam.isEmpty() || "_score".equals(sortFieldParam)) {
      return "fullyQualifiedName";
    }
    return sortFieldParam;
  }

  private List<String> buildSourceFields(String sortField) {
    List<String> sourceFields = new ArrayList<>(SearchResultCsvExporter.EXPORT_SOURCE_FIELDS);
    // Dynamically include the sort field in _source so that callers can inspect it.
    // Note: sort values for search_after come from hit.sort[], not _source, but
    // including the field in _source is useful for debugging and completeness.
    if (!sourceFields.contains(sortField)) {
      sourceFields.add(sortField);
    }
    return sourceFields;
  }

  private void enforceTimeout(long startTime, long timeoutMs) {
    if (System.currentTimeMillis() - startTime > timeoutMs) {
      throw new IllegalStateException(
          "Export timed out after 5 minutes. Please add filters to reduce the result set.");
    }
  }

  private SearchRequest buildBatchRequest(
      SearchRequest baseRequest,
      String sortField,
      List<String> sourceFields,
      List<Object> searchAfter,
      int batchSize) {
    return new SearchRequest()
        .withQuery(baseRequest.getQuery())
        .withIndex(baseRequest.getIndex())
        .withQueryFilter(baseRequest.getQueryFilter())
        .withPostFilter(baseRequest.getPostFilter())
        .withDeleted(baseRequest.getDeleted())
        .withDomains(baseRequest.getDomains())
        .withApplyDomainFilter(baseRequest.getApplyDomainFilter())
        .withSize(batchSize)
        .withFrom(0)
        .withFetchSource(true)
        .withTrackTotalHits(false)
        .withIncludeAggregations(false)
        .withIncludeSourceFields(sourceFields)
        .withSortFieldParam(sortField)
        .withSortOrder(baseRequest.getSortOrder() != null ? baseRequest.getSortOrder() : "asc")
        .withSearchAfter(searchAfter);
  }

  public Response previewSearch(
      SearchRequest request, SubjectContext subjectContext, SearchSettings searchSettings)
      throws IOException {
    return getSearchGateway()
        .previewSearch(request, searchSettings, AccessScope.forUser(subjectContext));
  }

  public Response searchWithNLQ(SearchRequest request, SubjectContext subjectContext)
      throws IOException {
    if (targetsDisabledColumnIndex(request.getIndex())) {
      return emptySearchResponse();
    }
    return MEMORY_EVIDENCE.redact(
        searchClient.searchWithNLQ(request, AccessScope.forUser(subjectContext)), subjectContext);
  }

  public Response searchWithDirectQuery(SearchRequest request, SubjectContext subjectContext)
      throws IOException {
    return MEMORY_EVIDENCE.redact(
        searchClient.searchWithDirectQuery(request, AccessScope.forUser(subjectContext)),
        subjectContext);
  }

  public Response getDocument(String indexName, UUID entityId) throws IOException {
    return searchClient.getDocByID(indexName, entityId.toString());
  }

  public SearchResultListMapper listWithOffset(
      SearchListFilter filter,
      int limit,
      int offset,
      String entityType,
      SearchSortFilter searchSortFilter,
      String q)
      throws IOException {
    return listWithOffset(filter, limit, offset, entityType, searchSortFilter, q, null);
  }

  public SearchResultListMapper listWithOffset(
      SearchListFilter filter,
      int limit,
      int offset,
      String entityType,
      SearchSortFilter searchSortFilter,
      String q,
      String queryString)
      throws IOException {
    return getSearchGateway()
        .listWithOffset(
            offsetPage(filter, limit, offset, entityType, searchSortFilter, q, queryString),
            AccessScope.system(SystemReason.INTERNAL_ENTITY_LOOKUP));
  }

  public SearchResultListMapper listWithOffset(
      SearchListFilter filter,
      int limit,
      int offset,
      String entityType,
      SearchSortFilter searchSortFilter,
      String q,
      String queryString,
      SubjectContext subjectContext)
      throws IOException {
    return getSearchGateway()
        .listWithOffset(
            offsetPage(filter, limit, offset, entityType, searchSortFilter, q, queryString),
            AccessScope.forUser(subjectContext));
  }

  private ReadOperation.OffsetPage offsetPage(
      SearchListFilter filter,
      int limit,
      int offset,
      String entityType,
      SearchSortFilter searchSortFilter,
      String q,
      String queryString) {
    return new ReadOperation.OffsetPage(
        entityIndexMap.get(entityType).getIndexName(clusterAlias),
        q,
        queryString,
        filter.getCondition(entityType),
        new ReadOperation.OffsetSpec(limit, offset, searchSortFilter, filter.getMemoryStatuses()));
  }

  public SearchResultListMapper listWithDeepPagination(
      String entityType,
      String query,
      String filter,
      String[] fields,
      SearchSortFilter searchSortFilter,
      int size,
      Object[] searchAfter)
      throws IOException {
    IndexMapping index = entityIndexMap.get(entityType);
    return getSearchGateway()
        .listWithDeepPagination(
            new ReadOperation.DeepPage(
                index.getIndexName(clusterAlias),
                query,
                filter,
                fields,
                new ReadOperation.DeepSpec(
                    searchSortFilter, new ReadOperation.Cursor(size, searchAfter))),
            AccessScope.system(SystemReason.INTERNAL_ENTITY_LOOKUP));
  }

  public Response searchBySourceUrl(String sourceUrl, SubjectContext subjectContext)
      throws IOException {
    return getSearchGateway().searchBySourceUrl(sourceUrl, AccessScope.forUser(subjectContext));
  }

  public SearchLineageResult searchLineage(SearchLineageRequest lineageRequest) throws IOException {
    return searchLineage(lineageRequest, null);
  }

  public SearchLineageResult searchLineage(
      SearchLineageRequest lineageRequest, SubjectContext subjectContext) throws IOException {
    SearchLineageResult result = searchClient.searchLineage(lineageRequest);
    return pruneByDomain(result, lineageRequest, subjectContext);
  }

  /**
   * {@code request} walked in its direction to decide what a caller may see of it, as the caller's
   * domains let them reach it, stopping after the hop at which it holds more than {@code nodeLimit}
   * nodes. A caller limited by domain is left with fewer nodes than the walk reads, as the domains
   * are pruned after it, so the walk does not stop for them: a stop on the nodes it read would leave
   * out nodes of theirs that a limit on the nodes decided would still reach.
   */
  public SearchLineageResult walkLineage(
      SearchLineageRequest request, SubjectContext subjectContext, int nodeLimit)
      throws IOException {
    int readLimit = LineageDomainFilter.shouldApply(subjectContext) ? Integer.MAX_VALUE : nodeLimit;
    return pruneByDomain(searchClient.walkLineage(request, readLimit), request, subjectContext);
  }

  public LineageVisibility.Graph searchLineageGraph(
      SearchLineageRequest request,
      SubjectContext subjectContext,
      BiFunction<SearchLineageResult, Set<String>, LineageVisibility> resolveVisibility)
      throws IOException {
    LineageVisibility.Graph graph;
    if (subjectContext != null && !subjectContext.isAdmin()) {
      graph = searchClient.searchScopedLineageGraph(request, resolveVisibility);
    } else {
      SearchLineageResult result =
          request.getDirection() == null
              ? searchLineage(request, subjectContext)
              : searchLineageWithDirection(request, subjectContext);
      graph = new LineageVisibility.Graph(result, LineageVisibility.EVERYTHING);
    }
    return graph;
  }

  public SearchLineageResult searchPlatformLineage(
      String alias, String queryFilter, boolean deleted) throws IOException {
    return searchPlatformLineage(alias, queryFilter, deleted, null);
  }

  public SearchLineageResult searchPlatformLineage(
      String alias, String queryFilter, boolean deleted, SubjectContext subjectContext)
      throws IOException {
    SearchLineageResult result = searchClient.searchPlatformLineage(alias, queryFilter, deleted);
    return LineageDomainFilter.prune(result, subjectContext, null);
  }

  public SearchLineageResult searchLineageWithDirection(SearchLineageRequest lineageRequest)
      throws IOException {
    return searchLineageWithDirection(lineageRequest, null);
  }

  public SearchLineageResult searchLineageWithDirection(
      SearchLineageRequest lineageRequest, SubjectContext subjectContext) throws IOException {
    SearchLineageResult result = searchClient.searchLineageWithDirection(lineageRequest);
    return pruneByDomain(result, lineageRequest, subjectContext);
  }

  /**
   * Keeps what the caller's domains let the root reach. A filtered page draws only each parent's
   * links to its first children, and a page of a node's children leaves the root out, so where its
   * own edges cannot say what the root reaches, that is decided on the whole lineage the page is cut
   * from, walked from the root. Any other result is pruned on its own edges.
   */
  private SearchLineageResult pruneByDomain(
      SearchLineageResult result, SearchLineageRequest request, SubjectContext subjectContext) {
    return AbstractLineageGraphBuilder.isFilteredPage(request)
        ? LineageDomainFilter.pruneFilteredPage(
            result,
            subjectContext,
            request.getFqn(),
            Boolean.TRUE.equals(request.getGraphPage()),
            () -> walkedNodes(request, subjectContext))
        : LineageDomainFilter.prune(result, subjectContext, request.getFqn());
  }

  private Set<String> walkedNodes(SearchLineageRequest page, SubjectContext subjectContext) {
    try {
      return lineageWalkedForPage(page, subjectContext).getNodes().keySet();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * The whole lineage a filtered page is cut from, walked from its root within its depths, without
   * its node-level filter, as the caller's domains let the root reach it. Each node carries what
   * the view-permission filter checks. The domain and the view checks of one request both ask for
   * it, so it is walked once per request object and dropped with it.
   */
  public SearchLineageResult lineageWalkedForPage(
      SearchLineageRequest page, SubjectContext subjectContext) throws IOException {
    SearchLineageResult walk = walksByRequest.getIfPresent(page);
    if (walk == null) {
      walk = walkWholeLineage(page, subjectContext);
      walksByRequest.put(page, walk);
    }
    return walk;
  }

  /**
   * Keyed by the request object itself: weak keys compare by identity. A walk is needed only while
   * its request is answered, so entries expire within a minute, and the cache holds at most as many
   * nodes as ten walks at the 10,000-per-level ceiling.
   */
  private final Cache<SearchLineageRequest, SearchLineageResult> walksByRequest =
      Caffeine.newBuilder()
          .weakKeys()
          .expireAfterWrite(Duration.ofMinutes(1))
          .maximumWeight(10L * AbstractLineageGraphBuilder.MAX_SEARCH_HITS)
          .<SearchLineageRequest, SearchLineageResult>weigher(
              (request, walk) -> walk.getNodes() == null ? 1 : walk.getNodes().size() + 1)
          .build();

  private SearchLineageResult walkWholeLineage(
      SearchLineageRequest page, SubjectContext subjectContext) throws IOException {
    SearchLineageRequest whole =
        JsonUtils.deepCopy(page, SearchLineageRequest.class)
            .withQueryFilter(
                LineageFilterClassifier.classify(page.getQueryFilter()).getStructuralFilterOnly())
            .withParentFqn(null)
            .withColumnFilter(null)
            .withLayerFrom(0)
            .withLayerSize(AbstractLineageGraphBuilder.MAX_SEARCH_HITS)
            .withIncludeSourceFields(new HashSet<>(AbstractLineageGraphBuilder.GRAPH_WALK_FIELDS));
    return page.getDirection() == null
        ? searchLineage(whole, subjectContext)
        : searchLineageWithDirection(whole, subjectContext);
  }

  /**
   * The lineage a lineage aggregation covers: every entity the lineage graph reaches within the
   * request's depths, not one page of it, with the caller's domain restriction applied. The caller
   * still applies the view-permission filter before scoping an aggregation to it.
   */
  public SearchLineageResult lineageToAggregate(
      LineageAggregationRequest request, boolean isConnectedVia, SubjectContext subjectContext)
      throws IOException {
    return lineageToAggregate(request, null, isConnectedVia, subjectContext);
  }

  /**
   * {@link #lineageToAggregate(LineageAggregationRequest, boolean, SubjectContext)} with the
   * authorized root reference so the walk shares its cache slot with filtered lineage reads.
   */
  public SearchLineageResult lineageToAggregate(
      LineageAggregationRequest request,
      EntityReference root,
      boolean isConnectedVia,
      SubjectContext subjectContext)
      throws IOException {
    return searchLineage(
        new SearchLineageRequest()
            .withFqn(request.getFqn())
            .withEntityType(root != null ? root.getType() : request.getType())
            .withRootId(root != null ? root.getId() : null)
            .withUpstreamDepth(request.getUpstreamDepth())
            .withDownstreamDepth(request.getDownstreamDepth())
            .withIncludeDeleted(request.getIncludeDeleted())
            .withIsConnectedVia(isConnectedVia)
            .withLayerFrom(0)
            .withLayerSize(AbstractLineageGraphBuilder.MAX_SEARCH_HITS)
            .withIncludeSourceFields(new HashSet<>(AbstractLineageGraphBuilder.GRAPH_WALK_FIELDS))
            .withStartTime(request.getStartTime())
            .withEndTime(request.getEndTime()),
        subjectContext);
  }

  /** The aggregation, narrowed to the entities of the lineage. */
  public static AggregationRequest scopeAggregationToLineage(
      AggregationRequest aggregation, SearchLineageResult lineage) {
    AggregationRequest scoped = JsonUtils.deepCopy(aggregation, AggregationRequest.class);
    return scoped.withQuery(withinLineage(scoped.getQuery(), lineage));
  }

  private static String withinLineage(String query, SearchLineageResult lineage) {
    JsonNode inner = null;
    if (!nullOrEmpty(query)) {
      JsonNode parsed = parseQueryObject(query);
      inner = parsed.has("query") ? parsed.get("query") : parsed;
    }
    LineageWalkQueryMatcher.ScopedQuery scoped =
        LineageWalkQueryMatcher.narrowAggregationToWalk(inner, lineage);
    ObjectNode root = JsonUtils.getObjectNode();
    ArrayNode must = root.putObject("query").putObject("bool").putArray("must");
    ArrayNode hashes =
        must.addObject().putObject("terms").putArray(FIELD_FULLY_QUALIFIED_NAME_HASH_KEYWORD);
    scoped.fqnHashes().forEach(hashes::add);
    if (scoped.remainingQuery() != null && !scoped.remainingQuery().isEmpty()) {
      must.add(scoped.remainingQuery());
    }
    return root.toString();
  }

  /** A search query object, given whole ({@code {"query": {...}}}) or as its inner query. */
  private static JsonNode parseQueryObject(String query) {
    JsonNode parsed = null;
    try {
      parsed = JsonUtils.readTree(query);
    } catch (RuntimeException e) {
      // Not JSON: reported below with the other shapes this endpoint does not take.
    }
    if (parsed == null || !parsed.isObject()) {
      throw new BadRequestException(
          "aggregation.query must be a search query object, such as {\"query\": {...}}");
    }
    return parsed;
  }

  public Optional<EntityReference> getLineageRoot(String fqn) throws IOException {
    return searchClient.getLineageRoot(fqn);
  }

  public LineagePaginationInfo getLineagePaginationInfo(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      boolean includeDeleted,
      String entityType)
      throws IOException {
    return getLineagePaginationInfo(
        fqn, upstreamDepth, downstreamDepth, queryFilter, includeDeleted, entityType, null, null);
  }

  public LineagePaginationInfo getLineagePaginationInfo(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      boolean includeDeleted,
      String entityType,
      Long startTime,
      Long endTime)
      throws IOException {
    return getLineagePaginationInfo(
        fqn,
        upstreamDepth,
        downstreamDepth,
        queryFilter,
        includeDeleted,
        entityType,
        startTime,
        endTime,
        null);
  }

  public LineagePaginationInfo getLineagePaginationInfo(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      boolean includeDeleted,
      String entityType,
      Long startTime,
      Long endTime,
      UUID rootId)
      throws IOException {
    return searchClient.getLineagePaginationInfo(
        fqn,
        upstreamDepth,
        downstreamDepth,
        queryFilter,
        includeDeleted,
        entityType,
        startTime,
        endTime,
        rootId);
  }

  /**
   * The pagination info of the lineage {@code counted} describes (its root, depths, filter and time
   * window), counting in each direction only the nodes {@code visibility} counts there: what one
   * caller may see of the lineage.
   */
  public LineagePaginationInfo getLineagePaginationInfo(
      SearchLineageRequest counted, LineageVisibility visibility) throws IOException {
    return visibility.isEverything()
        ? getLineagePaginationInfo(
            counted.getFqn(),
            counted.getUpstreamDepth(),
            counted.getDownstreamDepth(),
            counted.getQueryFilter(),
            Boolean.TRUE.equals(counted.getIncludeDeleted()),
            counted.getEntityType(),
            counted.getStartTime(),
            counted.getEndTime(),
            counted.getRootId())
        : searchClient.getLineagePaginationInfo(counted, visibility);
  }

  public SearchLineageResult searchLineageByEntityCount(EntityCountLineageRequest request)
      throws IOException {
    return searchLineageByEntityCount(request, null);
  }

  public SearchLineageResult searchLineageByEntityCount(
      EntityCountLineageRequest request, SubjectContext subjectContext) throws IOException {
    SearchLineageResult result = searchClient.searchLineageByEntityCount(request);
    return LineageDomainFilter.prune(result, subjectContext, request.getFqn());
  }

  /**
   * The entity-count page with its page cut from, and its counts taken over, only the nodes {@code
   * visibility} counts in each direction: what one caller may see of the lineage. Such a page is not
   * pruned by the caller's domains again: they narrowed the walk those nodes were decided on, and a
   * page cut from the middle of a depth need not hold the node that links one of its nodes to the
   * root.
   */
  public SearchLineageResult searchLineageByEntityCount(
      EntityCountLineageRequest request,
      SubjectContext subjectContext,
      LineageVisibility visibility)
      throws IOException {
    return visibility.isEverything()
        ? searchLineageByEntityCount(request, subjectContext)
        : searchClient.searchLineageByEntityCount(request, visibility);
  }

  public Response searchEntityRelationship(
      String fqn, int upstreamDepth, int downstreamDepth, String queryFilter, boolean deleted)
      throws IOException {
    return searchClient.searchEntityRelationship(
        fqn, upstreamDepth, downstreamDepth, queryFilter, deleted);
  }

  public Response searchDataQualityLineage(
      String fqn, UUID rootId, int upstreamDepth, String queryFilter, boolean deleted)
      throws IOException {
    return searchClient.searchDataQualityLineage(
        fqn,
        rootId,
        upstreamDepth,
        queryFilter,
        deleted,
        AccessScope.system(SystemReason.INTERNAL_QUALITY_LINEAGE));
  }

  public Response searchDataQualityLineage(
      String fqn,
      UUID rootId,
      int upstreamDepth,
      String queryFilter,
      boolean deleted,
      SubjectContext subjectContext)
      throws IOException {
    return searchClient.searchDataQualityLineage(
        fqn, rootId, upstreamDepth, queryFilter, deleted, AccessScope.forUser(subjectContext));
  }

  public Response searchSchemaEntityRelationship(
      String fqn, int upstreamDepth, int downstreamDepth, String queryFilter, boolean deleted)
      throws IOException {
    return searchClient.searchSchemaEntityRelationship(
        fqn, upstreamDepth, downstreamDepth, queryFilter, deleted);
  }

  /**
   * The lineage search an export runs: the whole lineage within its depths, not a graph page. Each
   * layer asks for as many nodes as one search can return, rather than the graph view's default
   * page of 1,000.
   */
  public static SearchLineageRequest exportRequest(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      boolean deleted,
      String entityType) {
    return exportRequest(
        fqn, upstreamDepth, downstreamDepth, queryFilter, deleted, entityType, null);
  }

  /** As {@link #exportRequest}, rooted on the resolved entity when its id is known. */
  public static SearchLineageRequest exportRequest(
      String fqn,
      int upstreamDepth,
      int downstreamDepth,
      String queryFilter,
      boolean deleted,
      String entityType,
      UUID rootId) {
    return new SearchLineageRequest()
        .withFqn(fqn)
        .withEntityType(entityType)
        .withRootId(rootId)
        .withUpstreamDepth(upstreamDepth)
        .withDownstreamDepth(downstreamDepth)
        .withQueryFilter(queryFilter)
        .withIncludeDeleted(deleted)
        .withIsConnectedVia(isConnectedVia(entityType))
        .withLayerSize(AbstractLineageGraphBuilder.MAX_SEARCH_HITS);
  }

  public Response searchByField(
      String fieldName,
      String fieldValue,
      String index,
      Boolean deleted,
      int from,
      int size,
      SubjectContext subjectContext)
      throws IOException {
    return getSearchGateway()
        .searchByField(
            fieldName, fieldValue, index, deleted, from, size, AccessScope.forUser(subjectContext));
  }

  public Response searchByFieldWithOptions(
      String fieldName,
      String fieldValue,
      String index,
      Boolean deleted,
      int from,
      int size,
      List<String> sourceIncludes,
      String requiredExistsField,
      boolean trackTotalHits,
      AccessScope scope)
      throws IOException {
    ReadOperation.FieldOptions options =
        new ReadOperation.FieldOptions(
            deleted, sourceIncludes, requiredExistsField, trackTotalHits);
    return getSearchGateway()
        .searchByField(
            new ReadOperation.FieldLookup(
                fieldName, fieldValue, index, new ReadOperation.Page(from, size), options),
            scope);
  }

  public Response searchByTerms(
      String fieldName,
      List<String> fieldValues,
      String index,
      Boolean deleted,
      int from,
      int size,
      List<String> sourceIncludes,
      boolean trackTotalHits,
      AccessScope scope)
      throws IOException {
    ReadOperation.FieldOptions options =
        new ReadOperation.FieldOptions(deleted, sourceIncludes, null, trackTotalHits);
    return getSearchGateway()
        .searchByTerms(
            new ReadOperation.TermsLookup(
                fieldName, fieldValues, index, new ReadOperation.Page(from, size), options),
            scope);
  }

  public boolean isFieldMappedInIndex(String index, String fieldPath) throws IOException {
    String cacheKey = index + ":" + fieldPath;
    Boolean cached = mappedFieldCache.getIfPresent(cacheKey);
    if (cached != null) {
      return cached;
    }
    boolean mapped = searchClient.isFieldMappedInIndex(index, fieldPath);
    mappedFieldCache.put(cacheKey, mapped);
    return mapped;
  }

  public Response aggregate(AggregationRequest request) throws IOException {
    return getSearchGateway()
        .aggregate(request, AccessScope.system(SystemReason.INTERNAL_AGGREGATION));
  }

  public Response aggregate(AggregationRequest request, SubjectContext subjectContext)
      throws IOException {
    return getSearchGateway().aggregate(request, AccessScope.forUser(subjectContext));
  }

  public Response getEntityTypeCounts(SearchRequest request, String index) throws IOException {
    return getSearchGateway()
        .countByType(request, index, AccessScope.system(SystemReason.INTERNAL_ENTITY_LOOKUP));
  }

  public Response getEntityTypeCounts(
      SearchRequest request, String index, SubjectContext subjectContext) throws IOException {
    return getSearchGateway().countByType(request, index, AccessScope.forUser(subjectContext));
  }

  public JsonObject aggregate(
      String query, String entityType, SearchAggregation searchAggregation, SearchListFilter filter)
      throws IOException {
    return getSearchGateway()
        .aggregate(
            query,
            entityType,
            searchAggregation,
            filter.getCondition(entityType),
            AccessScope.system(SystemReason.INTERNAL_AGGREGATION));
  }

  public JsonObject aggregate(
      String query,
      String entityType,
      SearchAggregation searchAggregation,
      SearchListFilter filter,
      SubjectContext subjectContext)
      throws IOException {
    return getSearchGateway()
        .aggregate(
            query,
            entityType,
            searchAggregation,
            filter.getCondition(entityType),
            AccessScope.forUser(subjectContext));
  }

  public DataQualityReport genericAggregation(
      String query, String index, SearchAggregation aggregationMetadata) throws IOException {
    return getSearchGateway()
        .genericAggregation(
            query,
            index,
            aggregationMetadata,
            AccessScope.system(SystemReason.INTERNAL_AGGREGATION));
  }

  public DataQualityReport genericAggregation(
      String query,
      String index,
      SearchAggregation aggregationMetadata,
      SubjectContext subjectContext)
      throws IOException {
    return getSearchGateway()
        .genericAggregation(query, index, aggregationMetadata, AccessScope.forUser(subjectContext));
  }

  /**
   * The indexes {@code indexExpression} reaches whose {@code owners} field is mapped but not nested
   * ({@link NonNestedOwnerIndexes}). The expression is resolved with the cluster prefix, as the read
   * that names it is.
   */
  public NonNestedOwnerIndexes.Found getNonNestedOwnerIndexes(String indexExpression) {
    return nonNestedOwnerIndexCache.get(indexExpression, this::lookUpNonNestedOwnerIndexes);
  }

  private NonNestedOwnerIndexes.Found lookUpNonNestedOwnerIndexes(String indexExpression) {
    NonNestedOwnerIndexes.Found indexes;
    try {
      indexes = getSearchClient().nonNestedOwnerIndexes(getIndexOrAliasName(indexExpression));
    } catch (IOException e) {
      throw new UncheckedIOException(
          "Cannot read the owners mapping of index '" + indexExpression + "'", e);
    }
    return indexes;
  }

  /**
   * A Data Insights report chart. These reports are not filtered by the caller's search policy, so
   * {@link DataInsightReportAccess} decides which charts {@code scope} may read.
   */
  public Response listDataInsightChartResult(
      AccessScope scope,
      Long startTs,
      Long endTs,
      String tier,
      String team,
      DataInsightChartResult.DataInsightChartType dataInsightChartName,
      Integer size,
      Integer from,
      String queryFilter,
      String dataReportIndex)
      throws IOException {
    DataInsightReportAccess.requireReadable(
        dataInsightChartName, dataReportIndex, getSearchGateway().filtersRows(scope));
    return searchClient.listDataInsightChartResult(
        startTs, endTs, tier, team, dataInsightChartName, size, from, queryFilter, dataReportIndex);
  }

  public List<EntityReference> getEntitiesContainingFQNFromES(
      String entityFQN, int size, String indexName) {
    try {
      String queryFilter =
          String.format(
              "{\"query\":{\"bool\":{\"must\":[{\"wildcard\":{\"fullyQualifiedName\":\"%s.*\"}}]}}}",
              ReindexingUtil.escapeDoubleQuotes(entityFQN));

      SearchRequest searchRequest =
          new SearchRequest()
              .withQuery("")
              .withSize(size)
              .withIndex(Entity.getSearchRepository().getIndexOrAliasName(indexName))
              .withFrom(0)
              .withQueryFilter(queryFilter)
              .withFetchSource(true)
              .withTrackTotalHits(false)
              .withSortFieldParam("_score")
              .withDeleted(false)
              .withSortOrder("desc")
              .withIncludeSourceFields(new ArrayList<>());

      // Execute the search and parse the response
      Response response =
          getSearchGateway()
              .search(searchRequest, AccessScope.system(SystemReason.INTERNAL_ENTITY_LOOKUP));
      String json = (String) response.getEntity();
      Set<EntityReference> fqns = new TreeSet<>(compareEntityReferenceById);

      // Extract hits from the response JSON and create entity references
      for (Iterator<JsonNode> it =
              ((ArrayNode) Objects.requireNonNull(JsonUtils.extractValue(json, HITS, HITS)))
                  .elements();
          it.hasNext(); ) {
        JsonNode jsonNode = it.next();
        String id = JsonUtils.extractValue(jsonNode, SEARCH_SOURCE, ID);
        String fqn = JsonUtils.extractValue(jsonNode, SEARCH_SOURCE, FULLY_QUALIFIED_NAME);
        String type = JsonUtils.extractValue(jsonNode, SEARCH_SOURCE, ENTITY_TYPE);
        if (!nullOrEmpty(fqn) && !nullOrEmpty(type)) {
          fqns.add(
              new EntityReference()
                  .withId(UUID.fromString(id))
                  .withFullyQualifiedName(fqn)
                  .withType(type));
        }
      }

      return new ArrayList<>(fqns);
    } catch (Exception ex) {
      LOG.error("Error while getting entities from ES for validation", ex);
    }
    return new ArrayList<>();
  }

  public Set<String> getSearchEntities() {
    return new HashSet<>(entityIndexMap.keySet());
  }

  private boolean shouldSkipStreamingIndexing(
      String entityType, String entityId, String entityFqn, String operation) {
    if (!getSearchClient().isClientAvailable()) {
      SearchIndexRetryQueue.enqueue(
          entityId, entityFqn, entityType, operation + ": Search client unavailable");
      return true;
    }
    return false;
  }

  public void deleteRelationshipFromSearch(UUID fromTableId, UUID toTableId) {
    String relationDocId = fromTableId.toString() + "-" + toTableId.toString();
    try {
      updateChildrenOrRetryLater(
          globalAliasAndStagedIndexes(),
          new ImmutablePair<>("upstreamEntityRelationship.docId.keyword", relationDocId),
          new ImmutablePair<>(
              REMOVE_ENTITY_RELATIONSHIP, Collections.singletonMap("docId", relationDocId)));
    } catch (Exception e) {
      SearchIndexRetryQueue.enqueue(
          fromTableId.toString(),
          null,
          Entity.TABLE,
          SearchIndexRetryQueue.failureReason("deleteRelationshipFromSearch", e));
      LOG.error(
          "Failed to delete relationship from search for {}: {}", relationDocId, e.getMessage());
    }
  }

  public QueryCostSearchResult getQueryCostRecords(String serviceName) throws IOException {
    return searchClient.getQueryCostRecords(serviceName);
  }

  public void initializeNLQService(ElasticSearchConfiguration config) {
    try {
      NaturalLanguageSearchConfiguration nlqConfig = config.getNaturalLanguageSearch();
      if (nlqConfig != null && Boolean.TRUE.equals(nlqConfig.getEnabled())) {
        nlqService = NLQServiceFactory.createNLQService(config);
        LOG.info("Initialized NLQ service with provider: {}", nlqConfig.getProviderClass());
      } else {
        LOG.info("Natural language search is not enabled");
      }
    } catch (Exception e) {
      LOG.error("Failed to initialize NLQ service", e);
    }
  }

  /** A sink for live indexing and the retry worker; see {@link BulkRetryPolicy#LIVE}. */
  public BulkSink createBulkSink(
      int batchSize, int maxConcurrentRequests, long maxPayloadSizeBytes) {
    ElasticSearchConfiguration.SearchType searchType = getSearchType();
    if (searchType.equals(ElasticSearchConfiguration.SearchType.OPENSEARCH)) {
      return new OpenSearchBulkSink(this, batchSize, maxConcurrentRequests, maxPayloadSizeBytes);
    } else {
      return new ElasticSearchBulkSink(this, batchSize, maxConcurrentRequests, maxPayloadSizeBytes);
    }
  }

  /** A sink for a reindex job, retrying with the job's settings. */
  public BulkSink createBulkSink(
      int batchSize,
      int maxConcurrentRequests,
      long maxPayloadSizeBytes,
      BulkRetryPolicy retryPolicy) {
    ElasticSearchConfiguration.SearchType searchType = getSearchType();
    if (searchType.equals(ElasticSearchConfiguration.SearchType.OPENSEARCH)) {
      return new OpenSearchBulkSink(
          this, batchSize, maxConcurrentRequests, maxPayloadSizeBytes, retryPolicy);
    } else {
      return new ElasticSearchBulkSink(
          this, batchSize, maxConcurrentRequests, maxPayloadSizeBytes, retryPolicy);
    }
  }

  public RecreateIndexHandler createReindexHandler() {
    return new RecreateWithEmbeddings();
  }

  public boolean isVectorEmbeddingEnabled() {
    ElasticSearchConfiguration cfg = getSearchConfiguration();
    return cfg != null
        && cfg.getNaturalLanguageSearch() != null
        && Boolean.TRUE.equals(cfg.getNaturalLanguageSearch().getSemanticSearchEnabled());
  }

  @SuppressWarnings("unused")
  public <T> T getHighLevelClient() {
    return searchClient.getHighLevelClient();
  }

  public SearchEntityRelationshipResult searchEntityRelationshipWithDirection(
      SearchEntityRelationshipRequest entityRelationshipRequest) throws IOException {
    return searchClient.searchEntityRelationshipWithDirection(entityRelationshipRequest);
  }

  public SearchEntityRelationshipResult searchEntityRelationship(
      SearchEntityRelationshipRequest entityRelationshipRequest) throws IOException {
    return searchClient.searchEntityRelationship(entityRelationshipRequest);
  }

  public org.openmetadata.schema.api.entityRelationship.SearchSchemaEntityRelationshipResult
      getSchemaEntityRelationship(
          String schemaFqn,
          String queryFilter,
          String includeSourceFields,
          int offset,
          int limit,
          int from,
          int size,
          boolean deleted,
          AccessScope scope)
          throws IOException {
    return searchClient.getSchemaEntityRelationship(
        schemaFqn, queryFilter, includeSourceFields, offset, limit, from, size, deleted, scope);
  }

  private static List<EntityReference> copyWithInheritedFlag(List<EntityReference> references) {
    if (references == null || references.isEmpty()) {
      return new ArrayList<>();
    }
    List<EntityReference> inheritedReferences =
        JsonUtils.deepCopyList(references, EntityReference.class);
    inheritedReferences.forEach(ref -> ref.setInherited(true));
    return inheritedReferences;
  }

  private String reformatVectorIndexWithDimension(String mapping, int dimension) {
    try {
      com.fasterxml.jackson.databind.ObjectMapper mapper =
          new com.fasterxml.jackson.databind.ObjectMapper();
      JsonNode root = mapper.readTree(mapping);
      if (root.has("mappings")) {
        JsonNode mappings = root.get("mappings");
        com.fasterxml.jackson.databind.node.ObjectNode meta =
            ((com.fasterxml.jackson.databind.node.ObjectNode) mappings).putObject("_meta");
        meta.put(
                "embedding_model",
                embeddingClient != null ? embeddingClient.getModelId() : "unknown")
            .put("embedding_dimension", dimension);
      }
      return mapper.writeValueAsString(root);
    } catch (Exception e) {
      LOG.warn("Failed to set embedding _meta in mapping JSON", e);
      return mapping;
    }
  }

  protected EmbeddingClient createEmbeddingClient(LLMConfiguration llmConfig) {
    LLMEmbeddingsConfig embeddings = llmConfig != null ? llmConfig.getEmbeddings() : null;
    String provider =
        embeddings != null && embeddings.getProvider() != null
            ? embeddings.getProvider().value()
            : "bedrock";

    return switch (provider.toLowerCase()) {
      case "bedrock" -> {
        if (embeddings == null || embeddings.getBedrock() == null) {
          throw new IllegalStateException(
              "Bedrock configuration is required when using bedrock provider");
        }
        yield new BedrockEmbeddingClient(llmConfig);
      }
      case "openai" -> {
        if (llmConfig.getOpenai() == null || embeddings.getOpenai() == null) {
          throw new IllegalStateException(
              "OpenAI configuration is required when using openai provider");
        }
        yield new OpenAIEmbeddingClient(llmConfig);
      }
      case "google" -> {
        if (llmConfig.getGoogle() == null || embeddings.getGoogle() == null) {
          throw new IllegalStateException(
              "Google configuration is required when using google provider");
        }
        yield VertexAIEmbeddingClient.isVertexConfigured(llmConfig.getGoogle())
            ? new VertexAIEmbeddingClient(llmConfig)
            : new GoogleEmbeddingClient(llmConfig);
      }
      case "djl" -> {
        if (embeddings.getDjl() == null) {
          throw new IllegalStateException("DJL configuration is required when using djl provider");
        }
        yield new DjlEmbeddingClient(llmConfig);
      }
      default -> throw new IllegalArgumentException("Unknown embedding provider: " + provider);
    };
  }

  private static String resolveEmbeddingProvider(LLMConfiguration llmConfig) {
    String provider = "unknown";
    if (llmConfig != null
        && llmConfig.getEmbeddings() != null
        && llmConfig.getEmbeddings().getProvider() != null) {
      provider = llmConfig.getEmbeddings().getProvider().value();
    }
    return provider;
  }

  public String getModelIdentifier() {
    return embeddingClient != null ? embeddingClient.getModelId() : null;
  }

  /**
   * Initialize advanced search features that depend on application settings.
   * This method is called during Phase 2 of application startup after
   * settings cache has been initialized and database settings are available.
   *
   * Currently initializes lineage builders that require LINEAGE_SETTINGS.
   */
  public void initializeLineageComponents() {
    LOG.info("Initializing lineage components for SearchRepository");

    if (searchClient != null) {
      try {
        searchClient.initializeLineageBuilders();
        LOG.info("Lineage components initialized successfully");
      } catch (Exception e) {
        LOG.error("Failed to initialize lineage components", e);
      }
    } else {
      LOG.warn("Cannot initialize lineage components - SearchClient is null");
    }
  }
}
