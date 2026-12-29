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

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.EventType.ENTITY_CREATED;
import static org.openmetadata.schema.type.EventType.ENTITY_DELETED;
import static org.openmetadata.schema.type.EventType.ENTITY_FIELDS_CHANGED;
import static org.openmetadata.schema.type.EventType.ENTITY_NO_CHANGE;
import static org.openmetadata.schema.type.EventType.ENTITY_RESTORED;
import static org.openmetadata.schema.type.EventType.ENTITY_SOFT_DELETED;
import static org.openmetadata.schema.type.EventType.ENTITY_UPDATED;
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.schema.type.Include.DELETED;
import static org.openmetadata.schema.type.Include.NON_DELETED;
import static org.openmetadata.schema.utils.EntityInterfaceUtil.quoteName;
import static org.openmetadata.service.Entity.ADMIN_USER_NAME;
import static org.openmetadata.service.Entity.DATA_CONTRACT;
import static org.openmetadata.service.Entity.DATA_PRODUCT;
import static org.openmetadata.service.Entity.DOMAIN;
import static org.openmetadata.service.Entity.FIELD_CERTIFICATION;
import static org.openmetadata.service.Entity.FIELD_CHILDREN;
import static org.openmetadata.service.Entity.FIELD_DATA_CONTRACT;
import static org.openmetadata.service.Entity.FIELD_DATA_PRODUCTS;
import static org.openmetadata.service.Entity.FIELD_DELETED;
import static org.openmetadata.service.Entity.FIELD_DESCRIPTION;
import static org.openmetadata.service.Entity.FIELD_DISPLAY_NAME;
import static org.openmetadata.service.Entity.FIELD_DOMAINS;
import static org.openmetadata.service.Entity.FIELD_ENTITY_STATUS;
import static org.openmetadata.service.Entity.FIELD_EXPERTS;
import static org.openmetadata.service.Entity.FIELD_EXTENSION;
import static org.openmetadata.service.Entity.FIELD_FOLLOWERS;
import static org.openmetadata.service.Entity.FIELD_LIFE_CYCLE;
import static org.openmetadata.service.Entity.FIELD_OWNERS;
import static org.openmetadata.service.Entity.FIELD_REVIEWERS;
import static org.openmetadata.service.Entity.FIELD_STYLE;
import static org.openmetadata.service.Entity.FIELD_TAGS;
import static org.openmetadata.service.Entity.FIELD_VOTES;
import static org.openmetadata.service.Entity.INGESTION_BOT_NAME;
import static org.openmetadata.service.Entity.TEAM;
import static org.openmetadata.service.Entity.USER;
import static org.openmetadata.service.Entity.findEntityByNameOrNull;
import static org.openmetadata.service.Entity.getEntityFields;
import static org.openmetadata.service.Entity.getEntityReferenceById;
import static org.openmetadata.service.exception.CatalogExceptionMessage.csvNotSupported;
import static org.openmetadata.service.exception.CatalogExceptionMessage.entityNotFound;
import static org.openmetadata.service.exception.CatalogExceptionMessage.entityStatusMoveNotInLifecycle;
import static org.openmetadata.service.exception.CatalogExceptionMessage.entityStatusNotInLifecycle;
import static org.openmetadata.service.exception.CatalogExceptionMessage.notReviewer;
import static org.openmetadata.service.monitoring.RequestLatencyContext.phase;
import static org.openmetadata.service.resources.tags.TagLabelUtil.addDerivedTags;
import static org.openmetadata.service.resources.tags.TagLabelUtil.addDerivedTagsGracefully;
import static org.openmetadata.service.resources.tags.TagLabelUtil.checkDisabledTags;
import static org.openmetadata.service.resources.tags.TagLabelUtil.checkMutuallyExclusive;
import static org.openmetadata.service.resources.tags.TagLabelUtil.checkMutuallyExclusiveForUserAppliedTags;
import static org.openmetadata.service.resources.tags.TagLabelUtil.populateTagLabel;
import static org.openmetadata.service.search.SearchConstants.TAGS_FQN;
import static org.openmetadata.service.security.DefaultAuthorizer.getSubjectContext;
import static org.openmetadata.service.util.EntityUtil.compareTagLabel;
import static org.openmetadata.service.util.EntityUtil.entityReferenceListMatch;
import static org.openmetadata.service.util.EntityUtil.entityReferenceMatch;
import static org.openmetadata.service.util.EntityUtil.fieldAdded;
import static org.openmetadata.service.util.EntityUtil.fieldDeleted;
import static org.openmetadata.service.util.EntityUtil.fieldUpdated;
import static org.openmetadata.service.util.EntityUtil.getEntityReferences;
import static org.openmetadata.service.util.EntityUtil.getExtensionField;
import static org.openmetadata.service.util.EntityUtil.isNullOrEmptyChangeDescription;
import static org.openmetadata.service.util.EntityUtil.mergedInheritedEntityRefs;
import static org.openmetadata.service.util.EntityUtil.nextMajorVersion;
import static org.openmetadata.service.util.EntityUtil.nextVersion;
import static org.openmetadata.service.util.EntityUtil.objectMatch;
import static org.openmetadata.service.util.EntityUtil.tagLabelMatch;
import static org.openmetadata.service.util.EntityUtil.validateCustomPropertyEntityReference;
import static org.openmetadata.service.util.EntityUtil.validateCustomPropertyEntityReferenceList;
import static org.openmetadata.service.util.LineageUtil.adjustDataProductsLineage;
import static org.openmetadata.service.util.LineageUtil.dataProductPairs;
import static org.openmetadata.service.util.LineageUtil.recountDataProductsLineage;
import static org.openmetadata.service.util.jdbi.JdbiUtils.getAfterOffset;
import static org.openmetadata.service.util.jdbi.JdbiUtils.getBeforeOffset;
import static org.openmetadata.service.util.jdbi.JdbiUtils.getOffset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.util.TokenBuffer;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.google.common.annotations.VisibleForTesting;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import com.google.common.cache.Weigher;
import com.google.common.util.concurrent.UncheckedExecutionException;
import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import jakarta.json.JsonPatch;
import jakarta.json.JsonValue;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.constraints.NotNull;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response.Status;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.io.IOException;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.net.URI;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.Period;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NonNull;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.apache.commons.lang3.tuple.Pair;
import org.jdbi.v3.core.HandleCallback;
import org.jdbi.v3.core.transaction.TransactionIsolationLevel;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.csv.CsvEntityDiff;
import org.openmetadata.csv.CsvExportProgressCallback;
import org.openmetadata.csv.CsvImportProgressCallback;
import org.openmetadata.csv.EntityCsv;
import org.openmetadata.schema.BulkAssetsRequestInterface;
import org.openmetadata.schema.CreateEntity;
import org.openmetadata.schema.CreationAudited;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.ExtensibleFieldInterface;
import org.openmetadata.schema.FieldInterface;
import org.openmetadata.schema.api.VoteRequest;
import org.openmetadata.schema.api.VoteRequest.VoteType;
import org.openmetadata.schema.api.teams.CreateTeam;
import org.openmetadata.schema.configuration.AssetCertificationSettings;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.teams.Team;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.entity.type.Style;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.governance.changeRequest.MutationOp;
import org.openmetadata.schema.settings.SettingsType;
import org.openmetadata.schema.system.EntityError;
import org.openmetadata.schema.type.ApiStatus;
import org.openmetadata.schema.type.AssetCertification;
import org.openmetadata.schema.type.BulkCreateConflictPolicy;
import org.openmetadata.schema.type.BulkCreateItemResult;
import org.openmetadata.schema.type.BulkCreateResult;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.ChangeSummaryMap;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.EntityHistory;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityRelationship;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.LifeCycle;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Permission;
import org.openmetadata.schema.type.ProviderType;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.ResourcePermission;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabelMetadata;
import org.openmetadata.schema.type.Votes;
import org.openmetadata.schema.type.api.BulkAssets;
import org.openmetadata.schema.type.api.BulkDeleteStaleRequest;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.type.api.BulkResponse;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.type.change.ChangeSummary;
import org.openmetadata.schema.type.csv.CsvImportResult;
import org.openmetadata.schema.type.customProperties.EnumConfig;
import org.openmetadata.schema.type.customProperties.TableConfig;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.OpenMetadataApplicationConfig;
import org.openmetadata.service.TypeRegistry;
import org.openmetadata.service.cache.CacheBundle;
import org.openmetadata.service.cache.CacheConfig;
import org.openmetadata.service.cache.CachedEntityDao;
import org.openmetadata.service.cache.CachedReadBundle;
import org.openmetadata.service.cache.CachedRelationshipDao;
import org.openmetadata.service.cache.EntityCacheBypass;
import org.openmetadata.service.cache.ListCountCache;
import org.openmetadata.service.cache.NotFoundCache;
import org.openmetadata.service.config.CacheConfiguration;
import org.openmetadata.service.events.ChangeEvents;
import org.openmetadata.service.events.lifecycle.EntityLifecycleEventDispatcher;
import org.openmetadata.service.exception.BadCursorException;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityLockedException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.exception.EntityRelationshipNotFoundException;
import org.openmetadata.service.exception.PreconditionFailedException;
import org.openmetadata.service.governance.EntityLifecycle;
import org.openmetadata.service.governance.approval.ApprovalGate;
import org.openmetadata.service.governance.approval.ApprovalGate.Edit;
import org.openmetadata.service.governance.approval.ApprovedApplication;
import org.openmetadata.service.governance.approval.ChangeRequestService;
import org.openmetadata.service.governance.approval.StagedChange;
import org.openmetadata.service.governance.workflows.AIAssetApprovalWorkflow;
import org.openmetadata.service.governance.workflows.EntityStatusWorkflows;
import org.openmetadata.service.governance.workflows.LifecycleTransitionRuns;
import org.openmetadata.service.governance.workflows.StageOwnership;
import org.openmetadata.service.governance.workflows.WorkflowHandler;
import org.openmetadata.service.jdbi3.ApprovedGlossaryTermGuard.HeldTerm;
import org.openmetadata.service.jdbi3.ApprovedGlossaryTermGuard.TaggedEntity;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipRecord;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityVersionPair;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.ExtensionRecord;
import org.openmetadata.service.jobs.JobDAO;
import org.openmetadata.service.lock.HierarchicalLockManager;
import org.openmetadata.service.rdf.RdfTagUpdater;
import org.openmetadata.service.rdf.RdfUpdater;
import org.openmetadata.service.resources.feeds.MessageParser;
import org.openmetadata.service.resources.settings.SettingsCache;
import org.openmetadata.service.resources.tags.TagLabelUtil;
import org.openmetadata.service.resources.teams.RoleResource;
import org.openmetadata.service.rules.RuleEngine;
import org.openmetadata.service.search.PropagationDescriptor;
import org.openmetadata.service.search.SearchIndexRetryQueue;
import org.openmetadata.service.search.SearchIndexUtils;
import org.openmetadata.service.search.SearchListFilter;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.SearchResultListMapper;
import org.openmetadata.service.search.SearchSortFilter;
import org.openmetadata.service.search.lineage.RedisLineageGraphCache;
import org.openmetadata.service.secrets.masker.MaskedFields;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.PatchRequester;
import org.openmetadata.service.security.SecurityUtil;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.PolicyEvaluator;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.security.policyevaluator.UpdatedDomainsResourceContext;
import org.openmetadata.service.seeding.SeedDataGate;
import org.openmetadata.service.util.ChildFieldResolver;
import org.openmetadata.service.util.EntityETag;
import org.openmetadata.service.util.EntityFieldPath;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FreshReadScope;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.InheritanceParentCache;
import org.openmetadata.service.util.JsonStorageUtils;
import org.openmetadata.service.util.LifeCycles;
import org.openmetadata.service.util.LineageDomainCoordinator;
import org.openmetadata.service.util.LineageDomainInheritors;
import org.openmetadata.service.util.LineageDomainRollups;
import org.openmetadata.service.util.LineageDomainRollups.DomainMove;
import org.openmetadata.service.util.LineageUtil;
import org.openmetadata.service.util.ListWithOffsetFunction;
import org.openmetadata.service.util.PostCommitActionQueue;
import org.openmetadata.service.util.RequestEntityCache;
import org.openmetadata.service.util.RestUtil;
import org.openmetadata.service.util.RestUtil.DeleteResponse;
import org.openmetadata.service.util.RestUtil.PatchResponse;
import org.openmetadata.service.util.RestUtil.PutResponse;
import org.openmetadata.service.workflows.searchIndex.ReindexingUtil;
import software.amazon.awssdk.utils.Either;

/**
 * This is the base class used by Entity Resources to perform READ and WRITE operations to the backend database to
 * Create, Retrieve, Update, and Delete entities.
 *
 * <p>An entity has two types of fields - `attributes` and `relationships`.
 *
 * <ul>
 *   <li>The `attributes` are the core properties of the entity, example - entity id, name, fullyQualifiedName, columns
 *       for a table, etc.
 *   <li>The `relationships` are an associated between two entities, example - table belongs to a database, table has a
 *       tag, user owns a table, etc. All relationships are captured using {@code EntityReference}.
 * </ul>
 * <p>
 * Entities are stored as JSON documents in the database. Each entity is stored in a separate table and is accessed
 * through a <i>Data Access Object</i> or <i>DAO</i> that corresponds to each of the entity. For example,
 * <i>table_entity</i> is the database table used to store JSON docs corresponding to <i>table</i> entity and {@link
 * CollectionDAO.TableDAO} is used as the DAO object to access the table_entity table.
 * All DAO objects for an entity are available in {@code daoCollection}. <br>
 * <br>
 * Relationships between entity is stored in a separate table that captures the edge - fromEntity, toEntity, and the
 * relationship name <i>entity_relationship</i> table and are supported by {@link
 * CollectionDAO.EntityRelationshipDAO} DAO object.
 *
 * <p>JSON document of an entity stores only <i>required</i> attributes of an entity. Some attributes such as
 * <i>href</i> are not stored and are created on the fly. <br>
 * <br>
 * Json document of an entity does not store relationships. As an example, JSON document for <i>table</i> entity does
 * not store the relationship <i>database</i> which is of type <i>EntityReference</i>. This is always retrieved from the
 * relationship table when required to ensure, the data stored is efficiently and consistently, and relationship
 * information does not become stale.
 */
@Slf4j
@Repository()
public abstract class EntityRepository<T extends EntityInterface<?>> {

  public static final String BULK_IMPORT = "bulkImport";
  private static final String DEFAULT_CERTIFICATION_VALIDITY = "P30D";
  private static final int RELATION_DELETE_BATCH_SIZE = 500;

  /**
   * Max entities per transaction in the wrapped bulk-create path. One transaction holds InnoDB row
   * locks for every entity + relationship + tag row it writes; chunking bounds the lock-hold and
   * deadlock window so a large ingestion batch can't pin one connection for thousands of rows.
   * Atomicity is per-chunk, which is far better than today's per-DAO-call autocommit.
   */
  static final int BULK_CREATE_TXN_CHUNK_SIZE = 100;

  /**
   * Max entities hydrated + purged per chunk in {@link #bulkHardDeleteSubtree(List, String)}. The
   * pre-chunking path loaded an ENTIRE tree level ({@code loadForBulk(ids, ALL)}) into the heap
   * before deleting — a service with hundreds of thousands of tables would OOM on that single load.
   * Chunking bounds peak heap to ~{@code CHUNK_SIZE * tree-depth} hydrated entities: each chunk
   * loads, recurses into its children, then purges its own rows. Larger than the create chunk
   * because each delete chunk also issues one child-discovery query, so an over-small value
   * multiplies round-trips on wide levels. (Per-chunk transactional atomicity via
   * {@code flushInOneTransaction} is a tracked follow-up; the purge stays per-DAO-call autocommit
   * for now, matching the prior behavior.)
   */
  private static final int BULK_HARD_DELETE_TXN_CHUNK_SIZE = 500;

  public record EntityHistoryWithOffset(EntityHistory entityHistory, int nextOffset) {}

  private static final int STRING_OBJECT_OVERHEAD_BYTES = 40;

  // Conservative upper-bound weight for a String: length() * 2 (UTF-16 worst-case) + 40 (header).
  // On Java 21 with compact strings, LATIN1 content uses fewer bytes, so this overestimates
  // slightly — which is intentional for memory capping. Zero allocation, single field read.
  // Defaults used before CacheConfiguration is loaded at startup. initCaches() replaces these.
  public static volatile LoadingCache<Pair<String, String>, String> CACHE_WITH_NAME =
      buildEntityNameCache(
          CacheConfiguration.DEFAULT_ENTITY_CACHE_MAX_SIZE_BYTES,
          CacheConfiguration.DEFAULT_ENTITY_CACHE_TTL_SECONDS);
  public static volatile LoadingCache<Pair<String, UUID>, String> CACHE_WITH_ID =
      buildEntityIdCache(
          CacheConfiguration.DEFAULT_ENTITY_CACHE_MAX_SIZE_BYTES,
          CacheConfiguration.DEFAULT_ENTITY_CACHE_TTL_SECONDS);

  // Per-entity write-epoch counters. Writers increment; loaders capture at start and re-check
  // at end. Mismatch means a write raced the load — loader throws LoaderRaceException so Guava
  // skips caching its stale return value. Bounded so memory tracks the L1 working set.
  private static final Cache<Pair<String, UUID>, AtomicLong> WRITE_EPOCH_BY_ID =
      CacheBuilder.newBuilder().maximumSize(200_000).expireAfterAccess(5, TimeUnit.MINUTES).build();

  private static final Cache<Pair<String, String>, AtomicLong> WRITE_EPOCH_BY_NAME =
      CacheBuilder.newBuilder().maximumSize(200_000).expireAfterAccess(5, TimeUnit.MINUTES).build();

  private static long readEpochById(Pair<String, UUID> key) {
    AtomicLong epoch = WRITE_EPOCH_BY_ID.getIfPresent(key);
    return epoch == null ? 0L : epoch.get();
  }

  private static long readEpochByName(Pair<String, String> key) {
    AtomicLong epoch = WRITE_EPOCH_BY_NAME.getIfPresent(key);
    return epoch == null ? 0L : epoch.get();
  }

  @VisibleForTesting
  static long readEpochById(String entityType, UUID id) {
    return readEpochById(new ImmutablePair<>(entityType, id));
  }

  @VisibleForTesting
  static long readEpochByName(String entityType, String fqn) {
    return readEpochByName(cacheNameKey(entityType, fqn));
  }

  /**
   * Loads a cache miss without {@code cache.get(key)}: Guava runs the loader's Redis and database
   * reads inside a per-entry {@code synchronized}, which on JDK 21 pins a virtual thread to its
   * carrier. Writers bump the epoch before evicting, so re-checking it after the put drops a copy
   * that raced a write. Failures come back wrapped, as {@code LoadingCache.get} throws them. See
   * ADR:2026-10-14-cache-misses-that-do-io-load-outside-the-cache-lock.
   */
  @VisibleForTesting
  static <K> String loadOutsideCacheLock(
      Cache<K, String> cache, K key, CacheLoader<K, String> loader, ToLongFunction<K> epoch)
      throws ExecutionException {
    try {
      long startEpoch = epoch.applyAsLong(key);
      String json = loader.load(key);
      cache.put(key, json);
      if (epoch.applyAsLong(key) != startEpoch) {
        cache.invalidate(key);
        throw new LoaderRaceException("Concurrent write while caching %s".formatted(key));
      }
      return json;
    } catch (Exception e) {
      throw new ExecutionException(e);
    }
  }

  private static void bumpWriteEpoch(String entityType, UUID id, String fqn) {
    if (id != null) {
      try {
        WRITE_EPOCH_BY_ID
            .get(new ImmutablePair<>(entityType, id), AtomicLong::new)
            .incrementAndGet();
      } catch (ExecutionException e) {
        LOG.debug("Unexpected epoch-bump failure for type={} id={}", entityType, id, e);
      }
    }
    if (fqn != null) {
      // findByName quotes the input fqn for quoteFqn entities (Glossary, Team, User, ...) before
      // the loader records its epoch; writers pass the stored fqn which may differ. Bump both
      // forms so the loader's read matches one.
      bumpNameEpoch(cacheNameKey(entityType, fqn), entityType, fqn);
      String quoted = quoteName(fqn);
      if (!quoted.equals(fqn)) {
        bumpNameEpoch(cacheNameKey(entityType, quoted), entityType, quoted);
      }
    }
  }

  private static void bumpNameEpoch(Pair<String, String> key, String entityType, String fqn) {
    try {
      WRITE_EPOCH_BY_NAME.get(key, AtomicLong::new).incrementAndGet();
    } catch (ExecutionException e) {
      LOG.debug("Unexpected epoch-bump failure for type={} fqn={}", entityType, fqn, e);
    }
  }

  static final class LoaderRaceException extends RuntimeException {
    LoaderRaceException(String message) {
      super(message);
    }
  }

  /** By entity type, the fields whose change moves the entity and so rewrites its FQN. */
  private static final Map<String, Set<String>> MOVE_FIELDS =
      Map.of(Entity.GLOSSARY_TERM, Set.of("parent", "glossary"), Entity.PAGE, Set.of("parent"));

  /**
   * Canonical {@link #CACHE_WITH_NAME} key. User FQNs are lowercased at the DB layer
   * ({@code UserDAO.findEntityByName}), so the Guava cache must use the same normalization —
   * otherwise {@code Alice@x.com} and {@code alice@x.com} produce two split entries and
   * invalidations written against the lowercased canonical form miss the mixed-case entry,
   * serving stale data until TTL.
   */
  static Pair<String, String> cacheNameKey(String entityType, String fqn) {
    if (fqn != null && Entity.USER.equals(entityType)) {
      return new ImmutablePair<>(entityType, fqn.toLowerCase(Locale.ROOT));
    }
    return new ImmutablePair<>(entityType, fqn);
  }

  /**
   * Rebuild entity caches with values from {@link CacheConfiguration}. Called once during app
   * startup after the configuration is loaded. Safe to call multiple times — subsequent calls
   * replace the caches (old entries are lost, which is fine during initialization).
   */
  public static void initCaches(CacheConfiguration config) {
    CACHE_WITH_NAME =
        buildEntityNameCache(
            config.getEntityCacheMaxSizeBytes(), config.getEntityCacheTTLSeconds());
    CACHE_WITH_ID =
        buildEntityIdCache(config.getEntityCacheMaxSizeBytes(), config.getEntityCacheTTLSeconds());
    LOG.info(
        "Entity caches initialized: maxWeight={}MB, ttl={}s",
        config.getEntityCacheMaxSizeBytes() / (1024 * 1024),
        config.getEntityCacheTTLSeconds());
  }

  private static LoadingCache<Pair<String, String>, String> buildEntityNameCache(
      long maxWeightBytes, int ttlSeconds) {
    return CacheBuilder.newBuilder()
        .maximumWeight(maxWeightBytes)
        .weigher(
            (Weigher<Pair<String, String>, String>)
                (key, value) -> value.length() * 2 + STRING_OBJECT_OVERHEAD_BYTES)
        .expireAfterWrite(ttlSeconds, TimeUnit.SECONDS)
        .recordStats()
        .build(new EntityLoaderWithName());
  }

  private static LoadingCache<Pair<String, UUID>, String> buildEntityIdCache(
      long maxWeightBytes, int ttlSeconds) {
    return CacheBuilder.newBuilder()
        .maximumWeight(maxWeightBytes)
        .weigher(
            (Weigher<Pair<String, UUID>, String>)
                (key, value) -> value.length() * 2 + STRING_OBJECT_OVERHEAD_BYTES)
        .expireAfterWrite(ttlSeconds, TimeUnit.SECONDS)
        .recordStats()
        .build(new EntityLoaderWithId());
  }

  private static final int DEFAULT_FIELD_FETCH_POOL_SIZE =
      Math.min(50, Runtime.getRuntime().availableProcessors() * 4);
  private static final ThreadPoolExecutor FIELD_FETCH_EXECUTOR =
      createFieldFetchExecutor(DEFAULT_FIELD_FETCH_POOL_SIZE);

  private static ThreadPoolExecutor createFieldFetchExecutor(int poolSize) {
    ThreadPoolExecutor pool =
        new ThreadPoolExecutor(
            poolSize,
            poolSize,
            60L,
            TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),
            java.lang.Thread.ofVirtual().name("om-field-fetch-", 0).factory());
    pool.allowCoreThreadTimeOut(true);
    return pool;
  }

  public static synchronized void setFieldFetchPoolSize(int size) {
    int newSize = Math.max(1, Math.min(50, size));
    if (newSize <= FIELD_FETCH_EXECUTOR.getMaximumPoolSize()) {
      FIELD_FETCH_EXECUTOR.setCorePoolSize(newSize);
      FIELD_FETCH_EXECUTOR.setMaximumPoolSize(newSize);
    } else {
      FIELD_FETCH_EXECUTOR.setMaximumPoolSize(newSize);
      FIELD_FETCH_EXECUTOR.setCorePoolSize(newSize);
    }
    LOG.info("Field-fetch pool resized to {} threads", newSize);
  }

  public static synchronized void resetFieldFetchPoolSize() {
    setFieldFetchPoolSize(DEFAULT_FIELD_FETCH_POOL_SIZE);
  }

  private static final LoadingCache<String, Integer> COUNT_CACHE =
      CacheBuilder.newBuilder()
          .maximumSize(500)
          .expireAfterWrite(5, TimeUnit.MINUTES)
          .recordStats()
          .build(
              new CacheLoader<String, Integer>() {
                @Override
                public Integer load(String key) {
                  throw new UnsupportedOperationException("Use get() method with a custom loader");
                }
              });

  private final String collectionPath;
  @Getter public final Class<T> entityClass;
  @Getter protected final String entityType;
  @Getter protected final EntityDAO<T> dao;
  @Getter protected final CollectionDAO daoCollection;
  @Getter protected final JobDAO jobDao;
  @Getter protected final SearchRepository searchRepository;
  @Getter protected final EntityRelationshipRepository relationshipRepository;
  @Getter protected final Set<String> allowedFields;
  public final boolean supportsSoftDelete;
  @Getter protected final boolean supportsTags;
  @Getter protected final boolean supportsOwners;
  @Getter protected final boolean supportsStyle;
  @Getter protected final boolean supportsLifeCycle;
  @Getter protected final boolean supportsCertification;
  @Getter protected final boolean supportsChildren;
  protected final boolean supportsFollower;
  protected final boolean supportsExtension;
  protected final boolean supportsVotes;
  @Getter protected final boolean supportsDomains;
  @Getter protected final boolean supportsDataProducts;
  protected final boolean supportsDataContract;
  @Getter protected final boolean supportsReviewers;
  @Getter protected final boolean supportsExperts;
  @Getter protected final boolean supportsEntityStatus;

  /**
   * Lifecycle stage a new entity starts in when its create request carries none. Most entities
   * describe assets that already exist in the data infrastructure, so they start Approved; entity
   * types created and reviewed in OpenMetadata start in Draft instead.
   */
  protected Enum<?> defaultEntityStatus = EntityStatus.UNPROCESSED;

  /**
   * Whether an active governance workflow that sets this entity type's lifecycle stage is the only
   * way to change it. Off for entity types whose stage a dedicated service drives through its own
   * endpoints, such as AI asset governance.
   */
  protected boolean workflowsOwnEntityStatus = true;

  /** Whether only a reviewer may delete an entity of this type while it is in review. */
  protected boolean onlyReviewersDeleteInReview = false;

  /**
   * Whether an approval task on an entity of this type reviews its lifecycle stage, so the open
   * task closes once the stage leaves review or goes back to Draft. Elsewhere an approval task can
   * review any change, such as a tag, and stays with the workflow run that opened it.
   */
  protected boolean approvalTaskReviewsEntityStatus = false;

  /** Decides which active governance workflows own an entity's lifecycle stage. */
  protected StageOwnership stageOwnership = EntityStatusWorkflows.ACTIVE;

  /**
   * The lifecycle stages this entity type uses and the moves between them. Most types use the
   * general lifecycle; a type with stages of its own declares its lifecycle here.
   */
  protected EntityLifecycle<?> entityLifecycle = EntityLifecycle.GENERAL;

  protected boolean quoteFqn =
      false; // Entity FQNS not hierarchical such user, teams, services need to be quoted
  protected boolean renameAllowed = false; // Entity can be renamed

  /**
   * Fields that can be updated during PATCH operation
   */
  @Getter private final Fields patchFields;

  /**
   * Fields that can be updated during PUT operation
   */
  @Getter protected final Fields putFields;

  protected boolean supportsSearch = false;

  /**
   * Whether entities of this type, when hard-deleted as part of a recursive subtree delete, have
   * both their search documents and their FQN-keyed satellite rows (field_relationship, tag_usage)
   * removed by an ANCESTOR's delete cascade rather than needing per-entity cleanup:
   *
   * <ul>
   *   <li>search: the root's {@code deleteFromSearch} fires
   *       {@link SearchRepository#deleteOrUpdateChildren} which deletes every child-index doc by
   *       {@code service.id} / parent-id in a single delete-by-query;
   *   <li>satellites: the root's {@code cleanup()} deletes field_relationship / tag_usage for the
   *       whole subtree by FQN prefix in a single statement (only valid when descendant FQNs are
   *       nested under the root FQN). When an entity the delete leaves in place holds rows under
   *       the root's FQN, the root keeps them and each descendant removes its own instead (see
   *       {@code CASCADE_ROOT_FQN_SHARED}).
   * </ul>
   *
   * <p>When {@code true}, {@link #bulkHardDeleteSubtree(List, String)} skips the per-entity search
   * dispatch and the per-entity field_relationship / tag_usage deletes for this type — turning ~N
   * search dispatches + ~3N satellite round-trips for an N-entity subtree into a single ancestor
   * cascade. Set in the constructor (like {@link #supportsSearch}) for FQN-nested,
   * service/container-rooted hierarchies (Database/Schema/Table/StoredProcedure, and analogous
   * dashboard/pipeline/topic/mlmodel/storage/search/api/drive asset trees). Defaults to {@code
   * false} so flat-FQN or non-cascade-covered types (Team, User, Role, Policy, …) keep the safe
   * per-entity path until verified. Note: id-keyed satellites (entity_relationship, entity_extension,
   * entity_usage, feed) are still batched per chunk by id-set regardless of this flag, since the
   * root cleanup only covers the root's own id, not descendants'.
   */
  protected boolean descendantsCoveredByAncestorCascade = false;

  protected final Map<String, BiConsumer<List<T>, Fields>> fieldFetchers = new HashMap<>();
  private final ReadPlanner readPlanner = new ReadPlanner();

  /**
   * Thread-local cache for parent entities during bulk prepare operations.
   * Set by {@link #preloadParentsForBulk(List)} and cleared after use.
   */
  private final ThreadLocal<Map<UUID, EntityInterface<?>>> parentCacheForPrepare =
      new ThreadLocal<>();

  protected final ChangeSummarizer<T> changeSummarizer;

  // Lock manager for preventing orphaned entities during cascade deletion
  private static HierarchicalLockManager lockManager;

  // Static setter for lock manager initialization
  public static void setLockManager(HierarchicalLockManager manager) {
    lockManager = manager;
  }

  /** Rejects a write to {@code entity} while a parent's cascade deletion holds its lock. */
  public static void checkModificationAllowedByLock(EntityInterface<?> entity) {
    if (lockManager != null) {
      lockManager.checkModificationAllowed(entity);
    }
  }

  protected final void checkModificationsAllowed(final List<T> entities) {
    if (lockManager != null) {
      lockManager.checkModificationsAllowed(entities);
    }
  }

  public boolean isSupportsOwners() {
    return supportsOwners;
  }

  protected EntityRepository(
      String collectionPath,
      String entityType,
      Class<T> entityClass,
      EntityDAO<T> entityDAO,
      String patchFields,
      String putFields) {
    this(collectionPath, entityType, entityClass, entityDAO, patchFields, putFields, Set.of());
  }

  protected EntityRepository(
      String collectionPath,
      String entityType,
      Class<T> entityClass,
      EntityDAO<T> entityDAO,
      String patchFields,
      String putFields,
      Set<String> changeSummaryFields) {
    this(
        collectionPath,
        entityType,
        entityClass,
        entityDAO,
        patchFields,
        putFields,
        changeSummaryFields,
        true);
  }

  protected EntityRepository(
      String collectionPath,
      String entityType,
      Class<T> entityClass,
      EntityDAO<T> entityDAO,
      String patchFields,
      String putFields,
      Set<String> changeSummaryFields,
      boolean registerEntity) {
    this.collectionPath = collectionPath;
    this.entityClass = entityClass;
    allowedFields = getEntityFields(entityClass);
    this.dao = entityDAO;
    this.daoCollection = Entity.getCollectionDAO();
    this.jobDao = Entity.getJobDAO();
    this.searchRepository = Entity.getSearchRepository();
    this.relationshipRepository = new EntityRelationshipRepository(this.daoCollection);
    this.entityType = entityType;
    this.patchFields = getFields(patchFields);
    this.putFields = getFields(putFields);

    this.supportsTags = allowedFields.contains(FIELD_TAGS);
    if (supportsTags) {
      this.patchFields.addField(allowedFields, FIELD_TAGS);
      this.putFields.addField(allowedFields, FIELD_TAGS);
    }
    this.supportsOwners = allowedFields.contains(FIELD_OWNERS);
    if (supportsOwners) {
      this.patchFields.addField(allowedFields, FIELD_OWNERS);
      this.putFields.addField(allowedFields, FIELD_OWNERS);
    }
    this.supportsSoftDelete = allowedFields.contains(FIELD_DELETED);
    this.supportsFollower = allowedFields.contains(FIELD_FOLLOWERS);
    if (supportsFollower) {
      this.patchFields.addField(allowedFields, FIELD_FOLLOWERS);
      this.putFields.addField(allowedFields, FIELD_FOLLOWERS);
    }
    this.supportsExtension = allowedFields.contains(FIELD_EXTENSION);
    if (supportsExtension) {
      this.patchFields.addField(allowedFields, FIELD_EXTENSION);
      this.putFields.addField(allowedFields, FIELD_EXTENSION);
    }
    this.supportsVotes = allowedFields.contains(FIELD_VOTES);
    if (supportsVotes) {
      this.patchFields.addField(allowedFields, FIELD_VOTES);
      this.putFields.addField(allowedFields, FIELD_VOTES);
    }
    this.supportsDomains = allowedFields.contains(FIELD_DOMAINS);
    if (supportsDomains) {
      this.patchFields.addField(allowedFields, FIELD_DOMAINS);
      this.putFields.addField(allowedFields, FIELD_DOMAINS);
    }
    this.supportsReviewers = allowedFields.contains(FIELD_REVIEWERS);
    if (supportsReviewers) {
      this.patchFields.addField(allowedFields, FIELD_REVIEWERS);
      this.putFields.addField(allowedFields, FIELD_REVIEWERS);
    }
    this.supportsExperts = allowedFields.contains(FIELD_EXPERTS);
    if (supportsExperts) {
      this.patchFields.addField(allowedFields, FIELD_EXPERTS);
      this.putFields.addField(allowedFields, FIELD_EXPERTS);
    }
    this.supportsDataProducts = allowedFields.contains(FIELD_DATA_PRODUCTS);
    if (supportsDataProducts) {
      this.patchFields.addField(allowedFields, FIELD_DATA_PRODUCTS);
      this.putFields.addField(allowedFields, FIELD_DATA_PRODUCTS);
    }
    this.supportsDataContract = allowedFields.contains(FIELD_DATA_CONTRACT);
    this.supportsStyle = allowedFields.contains(FIELD_STYLE);
    if (supportsStyle) {
      this.patchFields.addField(allowedFields, FIELD_STYLE);
      this.putFields.addField(allowedFields, FIELD_STYLE);
    }
    this.supportsLifeCycle = allowedFields.contains(FIELD_LIFE_CYCLE);
    if (supportsLifeCycle) {
      this.patchFields.addField(allowedFields, FIELD_LIFE_CYCLE);
      this.putFields.addField(allowedFields, FIELD_LIFE_CYCLE);
    }
    this.supportsCertification = allowedFields.contains(FIELD_CERTIFICATION);
    if (supportsCertification) {
      this.patchFields.addField(allowedFields, FIELD_CERTIFICATION);
      this.putFields.addField(allowedFields, FIELD_CERTIFICATION);
    }
    this.supportsChildren = allowedFields.contains(FIELD_CHILDREN);
    this.supportsEntityStatus = allowedFields.contains(FIELD_ENTITY_STATUS);
    if (supportsEntityStatus) {
      this.patchFields.addField(allowedFields, FIELD_ENTITY_STATUS);
      this.putFields.addField(allowedFields, FIELD_ENTITY_STATUS);
    }

    Map<String, Pair<Boolean, BiConsumer<List<T>, Fields>>> fieldSupportMap = new HashMap<>();

    fieldSupportMap.put(FIELD_TAGS, Pair.of(supportsTags, this::fetchAndSetTags));
    fieldSupportMap.put(FIELD_OWNERS, Pair.of(supportsOwners, this::fetchAndSetOwners));
    fieldSupportMap.put(FIELD_FOLLOWERS, Pair.of(supportsFollower, this::fetchAndSetFollowers));
    fieldSupportMap.put(FIELD_DOMAINS, Pair.of(supportsDomains, this::fetchAndSetDomains));
    fieldSupportMap.put(FIELD_REVIEWERS, Pair.of(supportsReviewers, this::fetchAndSetReviewers));
    fieldSupportMap.put(FIELD_EXTENSION, Pair.of(supportsExtension, this::fetchAndSetExtension));
    fieldSupportMap.put(FIELD_CHILDREN, Pair.of(supportsChildren, this::fetchAndSetChildren));
    fieldSupportMap.put(FIELD_VOTES, Pair.of(supportsVotes, this::fetchAndSetVotes));
    fieldSupportMap.put(FIELD_EXPERTS, Pair.of(supportsExperts, this::fetchAndSetExperts));
    fieldSupportMap.put(
        FIELD_DATA_PRODUCTS, Pair.of(supportsDataProducts, this::fetchAndSetDataProducts));
    fieldSupportMap.put(
        FIELD_CERTIFICATION, Pair.of(supportsCertification, this::fetchAndSetCertification));

    for (Entry<String, Pair<Boolean, BiConsumer<List<T>, Fields>>> entry :
        fieldSupportMap.entrySet()) {
      String fieldName = entry.getKey();
      boolean supportsField = entry.getValue().getLeft();
      BiConsumer<List<T>, Fields> fetcher = entry.getValue().getRight();

      if (supportsField) {
        this.fieldFetchers.put(fieldName, fetcher);
      }
    }

    changeSummarizer =
        new ChangeSummarizer<>(entityClass, getEffectiveChangeSummaryFields(changeSummaryFields));

    if (registerEntity) {
      Entity.registerEntity(entityClass, entityType, this);
    }
  }

  private Set<String> getEffectiveChangeSummaryFields(Set<String> configuredFields) {
    Set<String> effectiveFields = new HashSet<>(configuredFields);

    if (allowedFields.contains(FIELD_DESCRIPTION)) {
      effectiveFields.add(FIELD_DESCRIPTION);
    }
    if (allowedFields.contains(FIELD_OWNERS)) {
      effectiveFields.add(FIELD_OWNERS);
    }

    return effectiveFields;
  }

  /**
   * Set the requested fields in an entity. This is used for requesting specific fields in the object during GET
   * operations. It is also used during PUT and PATCH operations to set up fields that can be updated.
   *
   * @param entity The entity to set fields on
   * @param fields The fields to set
   * @param relationIncludes Per-relation include filter for handling soft-deleted related entities
   */
  protected abstract void setFields(T entity, Fields fields, RelationIncludes relationIncludes);

  /**
   * Set the requested fields in an entity. This is used for requesting specific fields in the object during GET
   * operations. It is also used during PUT and PATCH operations to set up fields that can be updated.
   */
  protected abstract void clearFields(T entity, Fields fields);

  /**
   * This method is used for validating an entity to be created during POST, PUT, and PATCH operations and prepare the
   * entity with all the required attributes and relationships.
   *
   * <p>The implementation of this method must perform the following:
   *
   * <ol>
   *   <li>Prepare the values for attributes that are not required in the request but can be derived on the server side.
   *       Example - <i>>FullyQualifiedNames</i> of an entity can be derived from the hierarchy that an entity belongs
   *       to .
   *   <li>Validate all the attributes of an entity.
   *   <li>Validate all the relationships of an entity. As an example - during <i>table</i> creation, relationships such
   *       as <i>Tags</i>, <i>Owner</i>, <i>Database</i>a table belongs to are validated. During validation additional
   *       information that is not required in the create/update request are set up in the corresponding relationship
   *       fields.
   * </ol>
   * <p>
   * At the end of this operation, entity is expected to be valid and fully constructed with all the fields that will be
   * sent as payload in the POST, PUT, and PATCH operations response.
   *
   * @see TableRepository#prepare(Table, boolean) for an example implementation
   */
  protected abstract void prepare(T entity, boolean update);

  /** The schema's minimum length still accepts a name made only of spaces or invisible characters. */
  protected static void requireVisibleName(EntityInterface<?> entity) {
    if (entity.getName() == null || entity.getName().matches("[\\s\\p{Z}\\p{C}]*")) {
      throw new BadRequestException("name must not be blank");
    }
  }

  /**
   * An entity is stored in the backend database as JSON document. The JSON includes some attributes of the entity and
   * does not include attributes such as <i>href</i>. The relationship fields of an entity is never stored in the JSON
   * document. It is always reconstructed based on relationship edges from the backend database. <br>
   * <br>
   * As an example, when <i>table</i> entity is stored, the attributes such as <i>href</i> and the relationships such as
   * <i>owners</i>, <i>database</i>, and <i>tags</i> are set to null. These attributes are restored back after the JSON
   * document is stored to be sent as response.
   *
   * @see TableRepository#storeEntity(Table, boolean) for an example implementation
   */
  protected abstract void storeEntity(T entity, boolean update);

  protected void storeEntityWithVersion(T entity, boolean update, Double expectedVersion) {
    // This method should be overridden by concrete repositories to use version-aware storage
    // The default implementation uses the store method with version checking
    store(entity, update, expectedVersion);
  }

  /** Repositories with consolidated versions may also guard the last modification timestamp. */
  protected void storeEntityWithVersion(
      T entity, boolean update, Double expectedVersion, Long expectedUpdatedAt) {
    storeEntityWithVersion(entity, update, expectedVersion);
  }

  protected void storeEntities(List<T> entities) {
    // Default: store entities directly. Override if fields need nullification before storage.
    storeMany(entities);
  }

  /**
   * This method is called to store all the relationships of an entity. It is expected that all relationships are
   * already validated and completely setup before this method is called and no validation of relationships is required.
   *
   * @see TableRepository#storeRelationships(Table) for an example implementation
   */
  protected abstract void storeRelationships(T entity);

  /**
   * Batch-deletes the relationships where {@code toIds} are the "to" side ({@code fromEntity} null
   * means any type), queueing each cleared live row for the graph to check again after the commit.
   */
  protected void deleteToMany(
      List<UUID> toIds, String toEntity, Relationship relationship, String fromEntity) {
    for (int i = 0; i < toIds.size(); i += RELATION_DELETE_BATCH_SIZE) {
      List<String> idBatch = idBatch(toIds, i);
      List<EntityRelationship> cleared =
          RdfUpdater.mirrorsRelationship(fromEntity, toEntity, relationship)
              ? liveEdgesToMany(idBatch, toEntity, relationship, fromEntity)
              : List.of();
      if (fromEntity != null) {
        daoCollection
            .relationshipDAO()
            .deleteToMany(idBatch, toEntity, relationship.ordinal(), fromEntity);
      } else {
        daoCollection.relationshipDAO().deleteToMany(idBatch, toEntity, relationship.ordinal());
      }
      RdfUpdater.refreshRelationships(cleared);
    }
  }

  /**
   * Batch-deletes the relationships where {@code fromIds} are the "from" side ({@code toEntity}
   * null means any type), queueing each cleared live row for the graph to check again after the commit.
   */
  protected void deleteFromMany(
      List<UUID> fromIds, String fromEntity, Relationship relationship, String toEntity) {
    for (int i = 0; i < fromIds.size(); i += RELATION_DELETE_BATCH_SIZE) {
      List<String> idBatch = idBatch(fromIds, i);
      List<EntityRelationship> cleared =
          RdfUpdater.mirrorsRelationship(fromEntity, toEntity, relationship)
              ? liveEdgesFromMany(idBatch, fromEntity, relationship, toEntity)
              : List.of();
      if (toEntity != null) {
        daoCollection
            .relationshipDAO()
            .deleteFromMany(idBatch, fromEntity, relationship.ordinal(), toEntity);
      } else {
        daoCollection.relationshipDAO().deleteFromMany(idBatch, fromEntity, relationship.ordinal());
      }
      RdfUpdater.refreshRelationships(cleared);
    }
  }

  private static List<String> idBatch(List<UUID> ids, int start) {
    return ids.subList(start, Math.min(start + RELATION_DELETE_BATCH_SIZE, ids.size())).stream()
        .map(UUID::toString)
        .toList();
  }

  /** The batch queries leave the known end's type unfiltered, so it is checked here. */
  private List<EntityRelationship> liveEdgesToMany(
      List<String> toIds, String toEntity, Relationship relationship, String fromEntity) {
    List<CollectionDAO.EntityRelationshipObject> rows =
        fromEntity == null
            ? daoCollection.relationshipDAO().findFromBatch(toIds, relationship.ordinal())
            : daoCollection
                .relationshipDAO()
                .findFromBatch(toIds, relationship.ordinal(), fromEntity);
    return rows.stream()
        .filter(row -> toEntity.equals(row.getToEntity()))
        .map(row -> relationshipEdge(row, relationship))
        .toList();
  }

  private List<EntityRelationship> liveEdgesFromMany(
      List<String> fromIds, String fromEntity, Relationship relationship, String toEntity) {
    List<CollectionDAO.EntityRelationshipObject> rows =
        toEntity == null
            ? daoCollection
                .relationshipDAO()
                .findToBatchAllTypes(fromIds, relationship.ordinal(), Include.NON_DELETED)
            : daoCollection
                .relationshipDAO()
                .findToBatch(fromIds, relationship.ordinal(), fromEntity, toEntity);
    return rows.stream()
        .filter(row -> fromEntity.equals(row.getFromEntity()))
        .map(row -> relationshipEdge(row, relationship))
        .toList();
  }

  private static EntityRelationship relationshipEdge(
      CollectionDAO.EntityRelationshipObject row, Relationship relationship) {
    return relationshipEdge(
        UUID.fromString(row.getFromId()),
        row.getFromEntity(),
        UUID.fromString(row.getToId()),
        row.getToEntity(),
        relationship);
  }

  /**
   * Batch version of clearCommonRelationships. Clears tags, owners, domains, reviewers, and
   * dataProducts for multiple entities in a single query per relationship type.
   */
  protected void clearCommonRelationshipsForMany(List<T> entities) {
    if (entities.isEmpty()) return;

    List<UUID> ids = entities.stream().map(EntityInterface<?>::getId).toList();

    if (supportsTags) {
      List<String> fqns = entities.stream().map(EntityInterface<?>::getFullyQualifiedName).toList();
      daoCollection.tagUsageDAO().deleteShownTagsByTargets(fqns);
    }
    if (supportsOwners) {
      deleteToMany(ids, entityType, Relationship.OWNS, null);
    }
    if (supportsDomains) {
      deleteToMany(ids, entityType, Relationship.HAS, DOMAIN);
    }
    if (supportsReviewers) {
      deleteToMany(ids, entityType, Relationship.REVIEWS, null);
    }
    if (supportsDataProducts) {
      deleteToMany(ids, entityType, Relationship.HAS, DATA_PRODUCT);
    }
  }

  /**
   * Batch version of clearEntitySpecificRelationships. Override in subclasses to clear
   * entity-specific relationships for multiple entities in batch.
   */
  protected void clearEntitySpecificRelationshipsForMany(List<T> entities) {
    // Default: no-op. Subclasses override if they have entity-specific relationships to clear.
  }

  /**
   * Batch version of clearRelationshipsForUpdate. Clears all relationships for multiple entities
   * before update. Used during import to ensure old relationships are removed before new ones are stored.
   */
  protected void clearRelationshipsForUpdateMany(List<T> entities) {
    clearCommonRelationshipsForMany(entities);
    clearEntitySpecificRelationshipsForMany(entities);
  }

  /**
   * This method is called to set inherited fields that an entity inherits from its parent.
   *
   * @see TableRepository#setInheritedFields(Table, Fields) for an example implementation
   */
  @SuppressWarnings("unused")
  /**
   * Runs inheritance on a single already-loaded entity, for a caller outside this package such as
   * the authorization {@code ResourceContext}, which must see inherited tags for a deny rule.
   */
  public void setInheritedFieldsInternal(T entity, Fields fields) {
    setInheritedFields(entity, fields);
  }

  protected void setInheritedFields(T entity, Fields fields) {
    if (requiresParentForInheritance(entity, fields)) {
      EntityReference parentRef = getParentReference(entity);
      String inheritableFields =
          parentRef == null
              ? getInheritableFields()
              : inheritableFieldsFor(fields, parentRef.getType());
      EntityInterface<?> parent = resolveInheritanceParentLeniently(entity, inheritableFields);
      if (parent != null) {
        // Keep single-entity inheritance path aligned with batch/recursive inheritance path.
        applyInheritance(entity, fields, parent);
      }
    }
  }

  /**
   * Resolve the inheritance parent, tolerating concurrent hard-deletion. A reader loads the entity,
   * then loads its parent in a separate statement; if the parent is hard-deleted in between,
   * {@link #getParentEntity} throws {@link EntityNotFoundException}. Returning null (skip
   * inheritance) instead of 500'ing the reader matches getContainer's CONTAINS-row tolerance and the
   * batch inheritance path (whose batched parent load already omits missing parents). The batch
   * {@link #setInheritedFields(List, Fields)} routes entities without a {@code getParentReference}
   * override through this per-entity path, so this is also the list path's guard.
   */
  private EntityInterface<?> resolveInheritanceParentLeniently(T entity, String inheritableFields) {
    EntityInterface<?> parent;
    try {
      parent = getParentEntity(entity, inheritableFields);
    } catch (EntityNotFoundException e) {
      LOG.debug("Inheritance parent not found (concurrently deleted): {}", e.getMessage());
      parent = null;
    }
    return parent;
  }

  /**
   * Batch-resolve EntityReferences by id for the bulk field fetchers.
   *
   * <p>Fails fast on an id that cannot be resolved, preserving the contract of the per-record
   * {@link Entity#getEntityReferenceById} calls this replaced. The batch query underneath
   * ({@code findReferencesByIds}) is a plain {@code WHERE id IN (...)}, so it silently omits ids it
   * cannot find; without this check an orphaned relationship row would change from failing the
   * request to silently dropping the reference.
   */
  protected Map<UUID, EntityReference> batchResolveRefs(String entityType, List<UUID> ids) {
    List<UUID> distinctIds = ids.stream().distinct().toList();
    Map<UUID, EntityReference> refsById = new HashMap<>();
    if (!distinctIds.isEmpty()) {
      for (EntityReference ref :
          Entity.getEntityReferencesByIds(entityType, distinctIds, Include.ALL)) {
        refsById.put(ref.getId(), ref);
      }
      for (UUID id : distinctIds) {
        if (!refsById.containsKey(id)) {
          throw EntityNotFoundException.byMessage(
              CatalogExceptionMessage.entityNotFound(entityType, id));
        }
      }
    }
    return refsById;
  }

  /**
   * Return the parent's EntityReference without loading the parent entity. Subclasses override this
   * to enable batch parent loading in {@link #setInheritedFields(List, Fields)}. A type that can
   * have several CONTAINS parents at once (e.g. a test case, under both a test suite and a test
   * definition) must override this (or {@link #setInheritedFields(List, Fields)}) to name the one it
   * inherits from -- otherwise the ancestor fallback resolves an arbitrary CONTAINS parent.
   */
  protected EntityReference getParentReference(T entity) {
    return null;
  }

  /** Fields to load on parent entities for inheritance. Override for repos that inherit more than domains. */
  protected String getInheritableFields() {
    return "domains";
  }

  /** Whether an entity of this type with no owners of its own takes its parent's. */
  public final boolean inheritsOwners() {
    String inheritableFields = getInheritableFields();
    return inheritableFields != null
        && List.of(inheritableFields.split(",")).contains(FIELD_OWNERS);
  }

  /**
   * Fields to load on a parent of the given type. Entities whose parent may be one of several types
   * override this when a field is only valid on some of them; requesting a field a parent type does
   * not declare is rejected as an unknown field.
   */
  protected String getInheritableFields(String parentEntityType) {
    return withPropagatedTags(getInheritableFields(), parentEntityType);
  }

  /**
   * {@link #getInheritableFields(String)} without {@code tags} when this read does not ask for them:
   * {@link #inheritTags} would drop the parent's tags, and asking for them makes every further
   * ancestor load its own.
   */
  protected final String inheritableFieldsFor(final Fields fields, final String parentEntityType) {
    final String inheritableFields = getInheritableFields(parentEntityType);
    return inheritableFields == null || requiresParentForPropagatedTags(fields)
        ? inheritableFields
        : Arrays.stream(inheritableFields.split(","))
            .map(String::trim)
            .filter(field -> !FIELD_TAGS.equals(field))
            .collect(Collectors.joining(","));
  }

  /**
   * Adds {@code tags} to the fields loaded on a parent when both sides declare the field.
   * Requesting a field the parent type does not declare is rejected as unknown.
   */
  protected final String withPropagatedTags(String fields, String parentEntityType) {
    if (!supportsTags || parentEntityType == null) {
      return fields;
    }
    if (!Entity.hasEntityRepository(parentEntityType)
        || !Entity.entityHasField(parentEntityType, FIELD_TAGS)) {
      return fields;
    }
    return EntityUtil.addField(fields, FIELD_TAGS);
  }

  /** Get the list of propagatable fields to child entities in the search index **/
  public List<PropagationDescriptor> getSearchPropagationDescriptors() {
    return List.of(
        new PropagationDescriptor(
            FIELD_OWNERS, PropagationDescriptor.PropagationType.ENTITY_REFERENCE_LIST, null),
        new PropagationDescriptor(
            FIELD_DOMAINS, PropagationDescriptor.PropagationType.ENTITY_REFERENCE_LIST, null),
        new PropagationDescriptor(
            Entity.FIELD_DISABLED, PropagationDescriptor.PropagationType.SIMPLE_VALUE, null),
        new PropagationDescriptor(
            Entity.FIELD_TEST_SUITES, PropagationDescriptor.PropagationType.RAW_REPLACE, null),
        new PropagationDescriptor(
            FIELD_DISPLAY_NAME,
            PropagationDescriptor.PropagationType.NESTED_FIELD,
            entityType + "." + FIELD_DISPLAY_NAME));
  }

  /**
   * The descriptors of an entity that other documents hold in a reference list (domains[],
   * dataProducts[]) rather than under a field named after its type, where the nested display-name
   * script would fail. SearchRepository relabels those copies by id, so the name and the display
   * name only have to open the propagation pass.
   */
  protected static List<PropagationDescriptor> relabeledByReference(
      List<PropagationDescriptor> descriptors) {
    List<PropagationDescriptor> relabeled =
        new ArrayList<>(
            descriptors.stream()
                .filter(descriptor -> !FIELD_DISPLAY_NAME.equals(descriptor.fieldName()))
                .toList());
    relabeled.add(
        new PropagationDescriptor(
            Entity.FIELD_NAME, PropagationDescriptor.PropagationType.EXTERNAL_HANDLER, null));
    relabeled.add(
        new PropagationDescriptor(
            FIELD_DISPLAY_NAME, PropagationDescriptor.PropagationType.EXTERNAL_HANDLER, null));
    return relabeled;
  }

  /**
   * Determine whether parent traversal is required for inheritance based on requested fields and
   * whether the entity already has local values.
   */
  protected boolean requiresParentForInheritance(T entity, Fields fields) {
    return requiresParentForOwnersOrDomains(entity, fields)
        || requiresParentForPropagatedTags(fields);
  }

  /**
   * The owners/domains half of {@link #requiresParentForInheritance}. Repositories that choose for
   * themselves which fields to project onto the parent need to ask this separately, because needing
   * the parent's tags does not mean owners and domains have to be loaded as well.
   */
  protected final boolean requiresParentForOwnersOrDomains(T entity, Fields fields) {
    boolean needsOwners =
        supportsOwners && fields.contains(FIELD_OWNERS) && nullOrEmpty(entity.getOwners());
    boolean needsDomains =
        supportsDomains && fields.contains(FIELD_DOMAINS) && nullOrEmpty(entity.getDomains());
    return needsOwners || needsDomains;
  }

  /**
   * Whether the parent has to be loaded so its propagated tags can be merged in.
   *
   * <p>Deliberately without the "only when the entity has none of its own" condition that owners and
   * domains carry: inherited tags merge rather than fill a gap, so an asset that already carries
   * tags still needs its ancestors'. Without this the gate stays shut on a {@code ?fields=tags}
   * read, the parent is never loaded, and propagation silently does nothing.
   */
  protected final boolean requiresParentForPropagatedTags(Fields fields) {
    return supportsTags && fields != null && fields.contains(FIELD_TAGS);
  }

  private static final String RETENTION_PERIOD_FIELD = "retentionPeriod";

  /**
   * Field list to project onto a parent, covering only the inheritance kinds that actually need it.
   * Repositories that load the parent themselves rather than going through {@link
   * #setInheritedFields(Object, Fields)} share this so a newly inheritable field is wired in once.
   */
  protected static String inheritanceParentFields(
      boolean needsOwnersOrDomains, boolean needsRetentionPeriod, boolean needsTags) {
    List<String> parentFields = new ArrayList<>();
    if (needsOwnersOrDomains) {
      parentFields.add(FIELD_OWNERS);
      parentFields.add(FIELD_DOMAINS);
    }
    if (needsRetentionPeriod) {
      parentFields.add(RETENTION_PERIOD_FIELD);
    }
    if (needsTags) {
      parentFields.add(FIELD_TAGS);
    }
    return String.join(",", parentFields);
  }

  protected static ApiStatus deriveBulkOperationStatus(
      int numberOfRowsPassed, int numberOfRowsProcessed) {
    if (numberOfRowsPassed == numberOfRowsProcessed) {
      return ApiStatus.SUCCESS;
    } else if (numberOfRowsPassed > 0) {
      return ApiStatus.PARTIAL_SUCCESS;
    } else {
      return ApiStatus.FAILURE;
    }
  }

  public final T getForInheritance(UUID id, Fields fields, Include include) {
    T entity = find(id, include);
    List<CollectionDAO.EntityRelationshipObject> inheritanceRelations =
        daoCollection
            .relationshipDAO()
            .findToRelationshipsForEntity(
                entity.getId(), entityType, inheritanceRelationOrdinals(fields), ALL);
    if (fields.contains(FIELD_OWNERS)) {
      entity.setOwners(
          resolveReferencesFromToRecords(
              inheritanceRelations, Relationship.OWNS, null, NON_DELETED));
    }
    if (fields.contains(FIELD_DOMAINS)) {
      entity.setDomains(
          resolveReferencesFromToRecords(
              inheritanceRelations, Relationship.HAS, DOMAIN, NON_DELETED));
    }
    // find() above does not hydrate tags, so this ancestor would contribute only the tags it
    // inherits in turn and never its own -- see fetchInheritableRelationships.
    fetchAndSetTags(List.of(entity), fields);
    EntityReference containerRef =
        requiresParentForInheritance(entity, fields)
            ? resolveParentReferenceFromToRecords(inheritanceRelations, Relationship.CONTAINS, null)
            : null;
    if (containerRef != null) {
      // Preserve the requested inheritance shape (e.g. retentionPeriod-only), but only for this
      // repository's declared inheritable fields to avoid leaking invalid fields up the chain.
      String parentFields = projectInheritanceFields(fields, containerRef.getType());
      EntityInterface<?> parent =
          Entity.getEntityForInheritance(
              containerRef.getType(), containerRef.getId(), parentFields, ALL);
      applyInheritance(entity, fields, parent);
    }
    return entity;
  }

  private List<Integer> inheritanceRelationOrdinals(Fields fields) {
    Fields inheritanceFields = fields == null ? Fields.EMPTY_FIELDS : fields;
    Set<Integer> relations = new HashSet<>();
    if (supportsOwners && inheritanceFields.contains(FIELD_OWNERS)) {
      relations.add(Relationship.OWNS.ordinal());
    }
    if (supportsDomains && inheritanceFields.contains(FIELD_DOMAINS)) {
      relations.add(Relationship.HAS.ordinal());
    }
    // Parent traversal for inheritance always needs CONTAINS regardless of requested relation
    // fields.
    relations.add(Relationship.CONTAINS.ordinal());
    return new ArrayList<>(relations);
  }

  /**
   * The parent fields an ancestor needs to answer {@code fields}. A read that inherits only tags
   * asks the next ancestor for tags alone, and a read without tags never asks for them.
   */
  private String projectInheritanceFields(Fields fields, String parentEntityType) {
    final boolean needsTags = requiresParentForPropagatedTags(fields);
    final List<String> inheritableFields =
        Arrays.stream(Objects.requireNonNullElse(getInheritableFields(), "").split(","))
            .map(String::trim)
            .filter(field -> !field.isEmpty())
            .toList();
    final List<String> requested =
        fields == null ? List.of() : inheritableFields.stream().filter(fields::contains).toList();
    final String projected =
        String.join(",", requested.isEmpty() && !needsTags ? inheritableFields : requested);
    return needsTags ? withPropagatedTags(projected, parentEntityType) : projected;
  }

  public void fetchInheritableRelationships(List<T> entities, Fields fields) {
    if (entities.isEmpty()) return;
    if (fields.contains(FIELD_OWNERS)) fetchAndSetOwners(entities, fields);
    fetchAndSetDomains(entities, fields);
    // Reviewers are relationships too, so a listed glossary term would otherwise inherit none of
    // its glossary's while a single read of the same term inherits them all.
    fetchAndSetReviewers(entities, fields);
    // An ancestor loaded for inheritance comes from find(), which reads the entity JSON only --
    // tags live in tag_usage and so arrive null. Leaving them that way makes each hop contribute
    // nothing but what it inherited in turn, and a tag set on a service never reaches a table.
    fetchAndSetTags(entities, fields);
  }

  @SuppressWarnings("unchecked")
  public void fetchInheritableRelationshipsUntyped(List<?> entities, Fields fields) {
    fetchInheritableRelationships((List<T>) entities, fields);
  }

  @SuppressWarnings("unchecked")
  public void setInheritedFieldsUntyped(List<?> entities, Fields fields) {
    // Inheritance-ancestor path: these came from find() (getEntitiesForInheritance) with an
    // un-hydrated getParentReference(), so resolve their parent from the CONTAINS relationship and
    // pass it in -- that is how multi-level inheritance keeps walking up.
    List<T> ancestors = (List<T>) entities;
    setInheritedFields(ancestors, fields, batchFetchInheritanceParents(ancestors));
  }

  /** Apply inherited fields from a loaded parent to the entity. Override for custom inheritance logic. */
  protected void applyInheritance(T entity, Fields fields, EntityInterface<?> parent) {
    inheritDomains(entity, fields, parent);
    inheritTags(entity, fields, parent);
  }

  /**
   * Batch-preload parent entities needed by {@link #prepare(Object, boolean)} during bulk operations.
   * Default uses {@link #getParentReference(Object)} to collect unique parents and batch-load them.
   * Repos with custom parent loading in prepare() can override for different behavior.
   */
  public void preloadParentsForBulk(List<T> entities) {
    if (entities == null || entities.isEmpty()) return;
    var uniqueRefs = new LinkedHashMap<UUID, EntityReference>();
    for (var entity : entities) {
      var ref = getParentReference(entity);
      if (ref != null && ref.getId() != null) {
        uniqueRefs.putIfAbsent(ref.getId(), ref);
      }
    }
    if (uniqueRefs.isEmpty()) return;
    var loaded = new HashMap<UUID, EntityInterface<?>>();
    var refsByType =
        uniqueRefs.values().stream().collect(Collectors.groupingBy(EntityReference::getType));
    for (var entry : refsByType.entrySet()) {
      List<? extends EntityInterface<?>> parents = Entity.getEntities(entry.getValue(), "", ALL);
      for (var parent : parents) {
        loaded.put(parent.getId(), parent);
      }
    }
    setParentCache(loaded);
  }

  /** Get a parent entity from the bulk-prepare cache, or load from DB if not cached. */
  protected EntityInterface<?> getCachedParentOrLoad(
      EntityReference ref, String fields, Include include) {
    var cache = parentCacheForPrepare.get();
    if (cache != null && ref != null && ref.getId() != null) {
      var cached = cache.get(ref.getId());
      if (cached != null) return cached;
    }
    return Entity.getEntity(ref, fields, include);
  }

  /** Store preloaded parents in the thread-local cache. */
  protected void setParentCache(Map<UUID, EntityInterface<?>> cache) {
    parentCacheForPrepare.set(cache);
  }

  /** Clear the parent cache after bulk prepare. */
  public void clearParentCache() {
    parentCacheForPrepare.remove();
  }

  /**
   * Loads an inheritance parent, tolerating a parent that has been hard-deleted since the child was
   * read. Returns null (skip inheritance) rather than propagating, matching {@link
   * #resolveInheritanceParentLeniently}.
   */
  protected final <P extends EntityInterface<?>> P loadInheritanceParentLeniently(
      EntityReference parentRef, String fields, Class<P> parentClass) {
    P result = null;
    if (parentRef != null && parentRef.getId() != null && !nullOrEmpty(parentRef.getType())) {
      try {
        EntityInterface<?> parent =
            Entity.getEntityForInheritance(parentRef.getType(), parentRef.getId(), fields, ALL);
        if (parentClass.isInstance(parent)) {
          result = parentClass.cast(parent);
        }
      } catch (EntityNotFoundException e) {
        LOG.debug(
            "Inheritance parent {} {} no longer exists; skipping inheritance",
            parentRef.getType(),
            parentRef.getId());
      }
    }
    return result;
  }

  /**
   * Batch implementation that collects unique parent references, loads them in bulk, and applies
   * inheritance. Subclasses only need to override {@link #getParentReference(Object)},
   * {@link #getInheritableFields()}, and {@link #applyInheritance(Object, Fields, EntityInterface)}.
   * Repos with complex inheritance (e.g. GlossaryTerm, TestCase) can still override this method directly.
   */
  protected void setInheritedFields(List<T> entities, Fields fields) {
    // Direct list reads: parent references are already hydrated, so there are no un-hydrated
    // ancestors to resolve. Only the ancestor path (setInheritedFieldsUntyped) passes those in.
    setInheritedFields(entities, fields, Map.of());
  }

  private void setInheritedFields(
      List<T> entities, Fields fields, Map<UUID, EntityReference> unhydratedParentRefs) {
    if (entities.isEmpty()) return;

    var parentRefsById = new HashMap<UUID, EntityReference>();
    for (var entity : entities) {
      if (!requiresParentForInheritance(entity, fields)) {
        continue;
      }
      var parentRef = getParentReference(entity);
      if (parentRef != null && parentRef.getId() != null) {
        parentRefsById.putIfAbsent(parentRef.getId(), parentRef);
      }
    }
    // Parents resolved from CONTAINS for ancestors whose reference wasn't hydrated by find() (empty
    // on the direct list path) -- lets multi-level inheritance keep walking up.
    unhydratedParentRefs.values().forEach(ref -> parentRefsById.putIfAbsent(ref.getId(), ref));

    if (parentRefsById.isEmpty()) {
      for (var entity : entities) {
        setInheritedFields(entity, fields);
      }
      return;
    }

    var parentRefsByType =
        parentRefsById.values().stream().collect(Collectors.groupingBy(EntityReference::getType));

    // One bulk load per parent type keeps list endpoints off an N+1, which is what the removed
    // thread-local parent cache was really buying on this path.
    var parentsById = new HashMap<UUID, EntityInterface<?>>();
    for (var entry : parentRefsByType.entrySet()) {
      String parentFields = inheritableFieldsFor(fields, entry.getKey());
      List<? extends EntityInterface<?>> parents =
          Entity.getEntitiesForInheritance(entry.getValue(), parentFields, ALL);
      for (var parent : parents) {
        parentsById.put(parent.getId(), parent);
      }
    }

    for (var entity : entities) {
      if (!requiresParentForInheritance(entity, fields)) {
        continue;
      }
      var parentRef = getParentReference(entity);
      if (parentRef == null || parentRef.getId() == null) {
        parentRef = unhydratedParentRefs.get(entity.getId());
      }
      if (parentRef != null
          && parentsById.get(parentRef.getId()) instanceof EntityInterface<?> parent) {
        applyInheritance(entity, fields, parent);
      } else {
        // Parent could not be resolved via batch loading (no container, or a concurrently-deleted
        // parent): fall back to the lenient per-entity path.
        setInheritedFields(entity, fields);
      }
    }
  }

  protected final void addServiceRelationship(T entity, EntityReference service) {
    if (service != null) {
      addRelationship(
          service.getId(), entity.getId(), service.getType(), entityType, Relationship.CONTAINS);
    }
  }

  /**
   * PATCH operations can't overwrite certain fields, such as entity ID, fullyQualifiedNames etc. Instead of throwing an
   * error, we take lenient approach of ignoring the user error and restore those attributes based on what is already
   * stored in the original entity.
   */
  protected void restorePatchAttributes(T original, T updated) {
    updated.setId(original.getId());
    updated.setName(renameAllowed ? updated.getName() : original.getName());
    updated.setFullyQualifiedName(original.getFullyQualifiedName());
    updated.setChangeDescription(original.getChangeDescription());
  }

  protected T restorePatchSecrets(T original, T updated) {
    return updated;
  }

  /**
   * Rejects {@code updated}, the result of applying {@code patch} to {@code original}, when the
   * patch breaks a rule that depends on the patch operations themselves. Runs on every PATCH before
   * the entity is prepared; does nothing unless a repository overrides it.
   */
  protected void validatePatch(T original, T updated, JsonPatch patch) {}

  /**
   * Checks a PUT that restores a soft-deleted entity before the restore commits. The restore runs
   * in its own transaction, so a rule the update breaks would otherwise leave the entity restored.
   */
  protected void validateBeforeRestore(T original, T updated) {}

  /**
   * This function updates the Elasticsearch indexes wherever the specific entity is present.
   * It is typically invoked when there are changes in the entity that might affect its indexing in Elasticsearch.
   * The function ensures that the indexes are kept up-to-date with the latest state of the entity across all relevant Elasticsearch indexes.
   */
  protected void entityRelationshipReindex(T original, T updated) {
    // Logic override by the child class to update the indexes
  }

  /**
   * Set fullyQualifiedName of an entity
   */
  public void setFullyQualifiedName(T entity) {
    entity.setFullyQualifiedName(quoteName(entity.getName()));
  }

  /**
   * Lifecycle stage a new entity starts in: the one its create request asked for, else {@link
   * #defaultEntityStatus}. Override when the stage must be derived whatever the request says, e.g.
   * from the reviewers who will approve the entity. Only consulted at creation: an update that
   * omits the stage keeps the stored one.
   */
  protected Enum<?> initialEntityStatus(T entity) {
    return entity.getEntityStatus() == null ? defaultEntityStatus : entity.getEntityStatus();
  }

  /** A published lifecycle playbook enrols every new entity it applies to at its first stage. */
  protected boolean playbookOwnsStage(T entity) {
    return workflowsOwnEntityStatus && stageOwnership.playbookOwnsStageOf(entityType, entity);
  }

  /** Puts a new entity in the stage it starts in; every create path calls it before storing. */
  void assignInitialEntityStatus(T entity) {
    if (supportsEntityStatus) {
      requireStageInLifecycle(entityLifecycle.adapter().read(entity));
      if (requestsStageOwnedByWorkflow(entity)) {
        entity.setEntityStatus(null);
      }
      entityLifecycle
          .adapter()
          .write(entity, entityLifecycle.adapter().code(initialEntityStatus(entity)));
    }
  }

  // A new entity cannot be created straight into a stage that a workflow owns: it starts where
  // every new entity of its type starts, and the workflow moves it from there.
  private boolean requestsStageOwnedByWorkflow(T entity) {
    return entity.getEntityStatus() != null
        && workflowsOwnEntityStatus
        && !EntityStatusWorkflows.isWorkflowChange(entity)
        && !stageOwnership.owningStageOf(entityType, entity).isEmpty();
  }

  /** Active workflows that own this entity type's lifecycle stage, sorted; empty when none can. */
  public List<String> getStageWorkflows() {
    return supportsEntityStatus && canWorkflowOwnStageChanges()
        ? stageOwnership.owningStageOf(entityType)
        : List.of();
  }

  /**
   * Stages a user can request for this entity now: the on-request transitions that leave its stage
   * in the lifecycle that owns it.
   */
  public List<String> getRequestableStages(T entity) {
    List<String> requestable = List.of();
    if (supportsEntityStatus && workflowsOwnEntityStatus) {
      requestable =
          stageOwnership.requestableStagesOf(
              entityType, entity, entityLifecycle.adapter().read(entity));
    }
    return requestable;
  }

  /** As {@link #getRequestableStages(EntityInterface)}, read with the fields a trigger filter sees. */
  public List<String> getRequestableStages(UUID id) {
    return getRequestableStages(get(null, id, getFields("*")));
  }

  private void validateEntityStatusChange(
      T current, T change, String from, String to, String permittedStageOwner) {
    requireMoveInLifecycle(from, to);
    checkEntityStatusNotOwnedByWorkflow(current, change, permittedStageOwner);
    checkReviewerLeavesReview(current, change, from, to);
    checkStageDecision(current, change, from, to);
  }

  /**
   * Entity-specific rules on who may make a stage move. Unlike the ownership rule above, they also
   * apply to a workflow's own writes, which act for the user a workflow variable names.
   */
  protected void checkStageDecision(T current, T change, String from, String to) {}

  // A workflow's approval task already decided who may approve (reviewers, owners or named
  // candidates), so the reviewer rule only guards direct edits and imports.
  private void checkReviewerLeavesReview(T current, T change, String from, String to) {
    if (EntityStatus.IN_REVIEW.value().equals(from)
        && (EntityStatus.APPROVED.value().equals(to) || EntityStatus.REJECTED.value().equals(to))
        && !EntityStatusWorkflows.isWorkflowChange(change)) {
      checkUpdatedByReviewer(current, change.getUpdatedBy());
    }
  }

  /**
   * Applies the update path's stage rules to a CSV row that the batched import stores without an
   * {@link EntityUpdater}: a row without a stage keeps the stored one, and a stage change must be a
   * move in the type's lifecycle that no active workflow owns. Throws so the row is reported as
   * failed instead of silently leaving the lifecycle.
   */
  public void applyEntityStatusRulesForImport(T original, T updated, String importedBy) {
    if (supportsEntityStatus) {
      if (updated.getEntityStatus() == null) {
        entityLifecycle.adapter().write(updated, entityLifecycle.adapter().read(original));
      }
      String from = entityLifecycle.adapter().read(original);
      String to = entityLifecycle.adapter().read(updated);
      if (!Objects.equals(from, to)) {
        updated.setUpdatedBy(importedBy);
        loadReviewersForStageCheck(original, from);
        validateEntityStatusChange(original, updated, from, to, null);
      }
    }
  }

  // An import row is matched from stored JSON, which holds no relationship fields, so the reviewer
  // rule would see an entity without reviewers. Load them the way a PATCH does, inherited ones
  // included, before checking who may move the entity out of review.
  private void loadReviewersForStageCheck(T original, String from) {
    if (supportsReviewers && EntityStatus.IN_REVIEW.value().equals(from)) {
      T withReviewers =
          get(null, original.getId(), getFields(FIELD_REVIEWERS), Include.NON_DELETED, false);
      original.setReviewers(withReviewers.getReviewers());
    }
  }

  private boolean canWorkflowOwnStageChanges() {
    // Discovered AI assets have type-specific initial stages. A workflow still owns subsequent
    // decisions.
    return workflowsOwnEntityStatus || AIAssetApprovalWorkflow.ASSET_TYPES.contains(entityType);
  }

  private void checkEntityStatusNotOwnedByWorkflow(
      T current, T change, String permittedStageOwner) {
    if (canWorkflowOwnStageChanges() && !EntityStatusWorkflows.isWorkflowChange(change)) {
      stageOwnership.requireAvailableStage(entityType, current, permittedStageOwner);
    }
  }

  public EntityLifecycle<?> getEntityLifecycle() {
    if (supportsEntityStatus) {
      entityLifecycle.adapter().requireEntityType(entityClass);
    }
    return entityLifecycle;
  }

  private void requireStageInLifecycle(String stage) {
    if (stage != null && !entityLifecycle.includesCode(stage)) {
      throw new BadRequestException(entityStatusNotInLifecycle(entityType, stage));
    }
  }

  // An entity saved before it had a stage can take any stage of its lifecycle
  /** Rejects (400) a stage change the type's lifecycle has no move for. */
  public final void validateEntityStatusMove(String from, String to) {
    if (supportsEntityStatus && !Objects.equals(from, to)) {
      requireMoveInLifecycle(from, to);
    }
  }

  private void requireMoveInLifecycle(String from, String to) {
    if (from == null) {
      requireStageInLifecycle(to);
    } else if (!entityLifecycle.allowsCodes(from, to)) {
      throw new BadRequestException(entityStatusMoveNotInLifecycle(entityType, from, to));
    }
  }

  /** When an entity has reviewers, only one of them may approve, reject or delete it in review. */
  public static void checkUpdatedByReviewer(EntityInterface<?> entity, String updatedBy) {
    List<EntityReference> reviewers = entity.getReviewers();
    if (!nullOrEmpty(reviewers)) {
      boolean isReviewer =
          reviewers.stream()
              .anyMatch(
                  e -> {
                    if (e.getType().equals(TEAM)) {
                      Team team =
                          Entity.getEntityByName(TEAM, e.getName(), "users", Include.NON_DELETED);
                      return team.getUsers().stream()
                          .anyMatch(
                              u ->
                                  u.getName().equals(updatedBy)
                                      || u.getFullyQualifiedName().equals(updatedBy));
                    } else {
                      return e.getName().equals(updatedBy)
                          || e.getFullyQualifiedName().equals(updatedBy);
                    }
                  });
      if (!isReviewer) {
        throw new AuthorizationException(notReviewer(updatedBy));
      }
    }
  }

  private void checkInReviewEntityDeletedByReviewer(T entity, String deletedBy) {
    if (onlyReviewersDeleteInReview
        && EntityStatus.IN_REVIEW.value().equals(entityLifecycle.adapter().read(entity))) {
      checkUpdatedByReviewer(entity, deletedBy);
    }
  }

  /**
   * An open approval task only applies while the entity is in review. Once the entity is approved,
   * rejected or sent back to Draft, the task is closed instead of being left dangling.
   */
  private void closeApprovalTaskOnEntityStatusChange(T original, T updated) {
    if (approvalTaskReviewsEntityStatus && updated.getUpdatedBy() != null) {
      approvalTaskClosingComment(entityType, original.getEntityStatus(), updated.getEntityStatus())
          .ifPresent(comment -> closeApprovalTask(updated, comment));
    }
  }

  /** Whether a workflow stage write supersedes prior reviews of this entity's stage. */
  public boolean endsStatusReview(Enum<?> before, Enum<?> after) {
    return approvalTaskReviewsEntityStatus
        && approvalTaskClosingComment(entityType, before, after).isPresent();
  }

  /** A move one of its lifecycle's transitions makes ends that lifecycle's other runs on the entity. */
  private void endLifecycleRunsOnTransition(T original, T updated) {
    if (supportsEntityStatus && workflowsOwnEntityStatus) {
      String from = entityLifecycle.adapter().read(original);
      String to = entityLifecycle.adapter().read(updated);
      if (to != null && !to.equals(from)) {
        LifecycleTransitionRuns.endRuns(updated, entityType, from, to);
      }
    }
  }

  static Optional<String> approvalTaskClosingComment(
      String entityType, Enum<?> fromStatus, Enum<?> toStatus) {
    String from = fromStatus == null ? null : fromStatus.toString();
    String to = toStatus == null ? null : toStatus.toString();
    String entityTypeName =
        entityType.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase(Locale.ROOT);
    Optional<String> comment = Optional.empty();
    if (EntityStatus.IN_REVIEW.value().equals(from) && EntityStatus.APPROVED.value().equals(to)) {
      comment = Optional.of("Approved the " + entityTypeName);
    } else if (EntityStatus.IN_REVIEW.value().equals(from)
        && EntityStatus.REJECTED.value().equals(to)) {
      comment = Optional.of("Rejected the " + entityTypeName);
    } else if (!EntityStatus.DRAFT.value().equals(from) && EntityStatus.DRAFT.value().equals(to)) {
      comment = Optional.of("Closed due to " + entityTypeName + " going back to DRAFT.");
    }
    return comment;
  }

  private void closeApprovalTask(T entity, String comment) {
    TaskRepository taskRepository = (TaskRepository) Entity.getEntityRepository(Entity.TASK);
    taskRepository.closeApprovalTasksForEntity(
        entity.getEntityReference(), entity.getUpdatedBy(), comment);
  }

  /**
   * Initialize data from json files if seed data does not exist in corresponding tables. Seed data is stored under
   * openmetadata-service/src/main/resources/json/data/{entityType}
   *
   * <p>This method needs to be explicitly called, typically from initialize method. See {@link
   * RoleResource#initialize(OpenMetadataApplicationConfig)}
   */
  public final void initSeedDataFromResourcesOnStartup() throws IOException {
    if (!SeedDataGate.getInstance().shouldSeed()) {
      return;
    }
    initSeedDataFromResources();
  }

  public final void initSeedDataFromResources() throws IOException {
    List<T> entities = getEntitiesFromSeedData();
    for (T entity : entities) {
      try {
        initializeEntity(entity);
      } catch (Exception e) {
        SeedDataGate.getInstance().recordSeedFailure();
        LOG.warn(
            "Failed to initialize {} '{}': {}",
            entityType,
            entity.getFullyQualifiedName(),
            e.getMessage(),
            e);
      }
    }
  }

  public List<T> getEntitiesFromSeedData() throws IOException {
    return getEntitiesFromSeedData(String.format(".*json/data/%s/.*\\.json$", entityType));
  }

  public final List<T> getEntitiesFromSeedData(String path) throws IOException {
    return getEntitiesFromSeedData(entityType, path, entityClass);
  }

  public static <U> List<U> getEntitiesFromSeedData(String entityType, String path, Class<U> clazz)
      throws IOException {
    List<U> entities = new ArrayList<>();
    List<String> jsonDataFiles = EntityUtil.getJsonDataResources(path);
    jsonDataFiles.forEach(
        jsonDataFile -> {
          try {
            String json =
                CommonUtil.getResourceAsStream(
                    EntityRepository.class.getClassLoader(), jsonDataFile);
            json = json.replace("<separator>", Entity.SEPARATOR);
            entities.add(JsonUtils.readValue(json, clazz));
          } catch (Exception e) {
            SeedDataGate.getInstance().recordSeedFailure();
            LOG.warn("Failed to initialize the {} from file {}", entityType, jsonDataFile, e);
          }
        });
    return entities;
  }

  /**
   * Initialize a given entity if it does not exist.
   */
  @Transaction
  public final void initializeEntity(T entity) {
    T existingEntity = findByNameOrNull(entity.getFullyQualifiedName(), ALL);
    if (existingEntity != null) {
      LOG.debug("{} {} is already initialized", entityType, entity.getFullyQualifiedName());
      return;
    }

    LOG.debug("{} {} is not initialized", entityType, entity.getFullyQualifiedName());
    entity.setUpdatedBy(ADMIN_USER_NAME);
    entity.setUpdatedAt(System.currentTimeMillis());
    entity.setId(UUID.randomUUID());
    create(null, entity);
    LOG.debug("Created a new {} {}", entityType, entity.getFullyQualifiedName());
  }

  public final T copy(T entity, CreateEntity request, String updatedBy) {
    List<EntityReference> owners = validateOwners(request.getOwners());
    List<EntityReference> domains = validateDomains(request.getDomains());
    validateReviewers(request.getReviewers());
    entity.setId(UUID.randomUUID());
    entity.setName(request.getName());
    entity.setDisplayName(request.getDisplayName());
    entity.setDescription(
        org.openmetadata.service.util.DescriptionSanitizer.sanitize(request.getDescription()));
    entity.setOwners(owners);
    entity.setDomains(domains);
    entity.setTags(request.getTags());
    entity.setDataProducts(getEntityReferences(DATA_PRODUCT, request.getDataProducts()));
    entity.setLifeCycle(request.getLifeCycle());
    entity.setExtension(request.getExtension());
    entity.setUpdatedBy(updatedBy);
    entity.setUpdatedAt(System.currentTimeMillis());
    entity.setReviewers(request.getReviewers());

    if (!RuleEngine.dependsOnInheritedDomains(entity)) {
      RuleEngine.getInstance().evaluate(entity);
    }
    return entity;
  }

  /** This use new version with changeSource. */
  @Deprecated
  protected EntityUpdater getUpdater(T original, T updated, Operation operation) {
    return new EntityUpdater(original, updated, operation, null);
  }

  protected EntityUpdater getUpdater(
      T original, T updated, Operation operation, ChangeSource changeSource) {
    return new EntityUpdater(original, updated, operation, changeSource);
  }

  protected EntityUpdater getUpdater(
      T original,
      T updated,
      Operation operation,
      ChangeSource changeSource,
      boolean useOptimisticLocking) {
    // Delegate to the entity-specific updater (overridden per repository) so the optimistic-locking
    // (If-Match) PATCH path runs the same entitySpecificUpdate — column tag/description
    // persistence,
    // etc. — as the normal path. Constructing a base EntityUpdater here would silently drop every
    // nested/entity-specific change under If-Match, since subclasses only override the 4-arg
    // variant.
    EntityUpdater updater = getUpdater(original, updated, operation, changeSource);
    updater.setUseOptimisticLocking(useOptimisticLocking);
    return updater;
  }

  public final T get(UriInfo uriInfo, UUID id, Fields fields) {
    return get(uriInfo, id, fields, NON_DELETED, false);
  }

  /**
   * Used for getting an entity with a set of requested fields
   */
  public final T get(UriInfo uriInfo, UUID id, Fields fields, Include include, boolean fromCache) {
    return get(uriInfo, id, fields, RelationIncludes.fromInclude(include), fromCache);
  }

  /**
   * Used for getting an entity with a set of requested fields with per-relation include control
   */
  public final T get(
      UriInfo uriInfo,
      UUID id,
      Fields fields,
      RelationIncludes relationIncludes,
      boolean fromCache) {
    final boolean useCache = cacheAllowed(fromCache);
    T requestCachedEntity =
        RequestEntityCache.getById(entityType, id, fields, relationIncludes, useCache, entityClass);
    if (requestCachedEntity != null) {
      return withHref(uriInfo, requestCachedEntity);
    }

    if (!useCache) {
      CACHE_WITH_ID.invalidate(new ImmutablePair<>(entityType, id));
    }
    T entity =
        withPhase("entityLookup", () -> find(id, relationIncludes.getDefaultInclude(), useCache));
    hydrateRead(entity, fields, relationIncludes);
    T hydratedEntity = withPhase("readWithHref", () -> withHref(uriInfo, entity));
    withPhase(
        "requestCachePutById",
        () ->
            RequestEntityCache.putById(
                entityType, id, fields, relationIncludes, useCache, hydratedEntity, entityClass));
    if (hydratedEntity.getFullyQualifiedName() != null) {
      withPhase(
          "requestCachePutByName",
          () ->
              RequestEntityCache.putByName(
                  entityType,
                  hydratedEntity.getFullyQualifiedName(),
                  fields,
                  relationIncludes,
                  useCache,
                  hydratedEntity,
                  entityClass));
    }
    return hydratedEntity;
  }

  private void hydrateRead(T entity, Fields fields, RelationIncludes relationIncludes) {
    ReadPlan readPlan =
        withPhase("readCreatePlan", () -> createReadPlan(entity, fields, relationIncludes));
    ReadBundle readBundle = withPhase("buildReadBundle", () -> buildReadBundle(entity, readPlan));
    ReadBundleContext.push(readBundle);
    try {
      withPhase("setFields", () -> setFieldsInternal(entity, fields, relationIncludes));
      withPhase("setInheritedFields", () -> setInheritedFields(entity, fields));
    } finally {
      ReadBundleContext.pop();
    }
    withPhase("readClearFields", () -> clearFieldsInternal(entity, fields));
  }

  private <R> R withPhase(String phaseName, Supplier<R> operation) {
    try (var ignored = phase(phaseName)) {
      return operation.get();
    }
  }

  private void withPhase(String phaseName, Runnable operation) {
    try (var ignored = phase(phaseName)) {
      operation.run();
    }
  }

  public final List<T> get(UriInfo uriInfo, List<UUID> ids, Fields fields, Include include) {
    List<T> entities = find(ids, include);
    try (var ignored = phase("setFieldsBulk")) {
      setFieldsInBulk(fields, entities);
    }
    entities.forEach(entity -> withHref(uriInfo, entity));
    return entities;
  }

  /**
   * getReference is used for getting the entity references from the entity in the cache.
   */
  public final EntityReference getReference(UUID id, Include include)
      throws EntityNotFoundException {
    return find(id, include).getEntityReference();
  }

  public final List<EntityReference> getReferences(List<UUID> id, Include include)
      throws EntityNotFoundException {
    return dao.findReferencesByIds(id, include);
  }

  /**
   * Find method is used for getting an entity only with core fields stored as JSON without any relational fields set
   */
  public final T find(UUID id, Include include) throws EntityNotFoundException {
    return find(id, include, true);
  }

  /**
   * Callers ask for cached reads by default; a fresh-read scope overrides them. Governance workflows
   * open that scope because their reads drive gating decisions, where a stale answer routes an entity
   * to the wrong terminal status silently.
   */
  private static boolean cacheAllowed(boolean fromCache) {
    return fromCache && !FreshReadScope.isActive();
  }

  public final T find(UUID id, Include include, boolean fromCache) throws EntityNotFoundException {
    fromCache = cacheAllowed(fromCache);
    var notFoundCache = CacheBundle.getNotFoundCache();
    if (!fromCache) {
      // A read that bypasses the cache is answered by the database alone. A not-found marker
      // can only be stale here, for example one left by a delete that rolled back.
      CACHE_WITH_ID.invalidate(new ImmutablePair<>(entityType, id));
      T entity;
      try (var ignored = phase("dbFindByIdNoCache")) {
        entity = dao.findEntityById(id, include);
      }
      if (entity == null) {
        throw new EntityNotFoundException(entityNotFound(entityType, id));
      }
      if (entity.getId() == null) {
        LOG.error(
            "CRITICAL: Entity loaded from database has null ID! Type: {}, Expected ID: {}, FQN: {}",
            entityType,
            id,
            entity.getFullyQualifiedName());
        entity.setId(id);
      }
      if (include == NON_DELETED && Boolean.TRUE.equals(entity.getDeleted())
          || include == DELETED && !Boolean.TRUE.equals(entity.getDeleted())) {
        throw new EntityNotFoundException(entityNotFound(entityType, id));
      }
      return entity;
    }

    // Hot path. Check L1 Guava cache FIRST — an L1 hit serves the entity with zero Redis
    // traffic. Only on L1 miss do we consult the negative cache (one Redis GET) to avoid
    // the much more expensive cache-loader + Redis-L2 + DB round trip. The earlier shape
    // — check NotFoundCache unconditionally — was a hot-path regression for every L1 hit.
    try {
      ImmutablePair<String, UUID> cacheKey = new ImmutablePair<>(entityType, id);
      String cachedJson = CACHE_WITH_ID.getIfPresent(cacheKey);
      if (cachedJson == null) {
        // L1 miss. Consult the negative cache so we can short-circuit before invoking the
        // loader (which would do DB + optional Redis-L2 work).
        if (include == NON_DELETED
            && notFoundCache != null
            && notFoundCache.isMarkedNotFoundById(entityType, id)) {
          throw new EntityNotFoundException(entityNotFound(entityType, id));
        }
        try (var ignored = phase("cacheGet")) {
          cachedJson =
              loadOutsideCacheLock(
                  CACHE_WITH_ID,
                  cacheKey,
                  new EntityLoaderWithId(),
                  EntityRepository::readEpochById);
        }
      } else if (include == NON_DELETED
          && notFoundCache != null
          && readEpochById(cacheKey) != 0L
          && notFoundCache.isMarkedNotFoundById(entityType, id)) {
        // Stale L1 from a racing loader after a delete — marker says gone, evict and 404.
        // Epoch gate skips the Redis GET on keys no writer has touched.
        CACHE_WITH_ID.invalidate(cacheKey);
        throw new EntityNotFoundException(entityNotFound(entityType, id));
      }
      T entity;
      try (var ignored = phase("cacheCopy")) {
        entity = JsonUtils.readValue(cachedJson, entityClass);
      }

      // Validate the entity retrieved from cache
      if (entity != null && entity.getId() == null) {
        LOG.error(
            "CRITICAL: Entity from cache has null ID! Type: {}, Expected ID: {}", entityType, id);
        CACHE_WITH_ID.invalidate(new ImmutablePair<>(entityType, id));
        entity = dao.findEntityById(id, include);
        if (entity == null) {
          throw new EntityNotFoundException(entityNotFound(entityType, id));
        }
      }

      if (include == NON_DELETED && Boolean.TRUE.equals(entity.getDeleted())
          || include == DELETED && !Boolean.TRUE.equals(entity.getDeleted())) {
        throw new EntityNotFoundException(entityNotFound(entityType, id));
      }
      return entity;
    } catch (ExecutionException | UncheckedExecutionException e) {
      // The Guava loader can fail for several reasons; only the "entity truly doesn't exist"
      // case is safe to negative-cache. Transient DB errors (JDBI timeout, connection reset)
      // and structural errors (invalid-but-existing entity, JSON deserialization) would
      // otherwise turn a brief blip into a 30s 404 storm, and would mask the real error from
      // the caller. We only populate the negative cache on EntityNotFoundException; other
      // causes are rethrown unchanged.
      Throwable cause = e.getCause();
      if (cause instanceof LoaderRaceException) {
        return find(id, include, false);
      }
      if (cause instanceof EntityNotFoundException notFound) {
        if (include == NON_DELETED && notFoundCache != null) {
          notFoundCache.markNotFoundById(entityType, id);
        }
        throw notFound;
      }
      if (cause instanceof RuntimeException re) {
        throw re;
      }
      throw new RuntimeException(cause != null ? cause : e);
    }
  }

  public final List<T> find(List<UUID> ids, Include include) {
    try (var ignored = phase("dbBatchFind")) {
      return dao.findEntitiesByIds(ids, include);
    }
  }

  public T getByName(UriInfo uriInfo, String fqn, Fields fields) {
    return getByName(uriInfo, fqn, fields, NON_DELETED, false);
  }

  public final T getByName(
      UriInfo uriInfo, String fqn, Fields fields, Include include, boolean fromCache) {
    return getByName(uriInfo, fqn, fields, RelationIncludes.fromInclude(include), fromCache);
  }

  public final T getByName(
      UriInfo uriInfo,
      String fqn,
      Fields fields,
      RelationIncludes relationIncludes,
      boolean fromCache) {
    fromCache = cacheAllowed(fromCache);
    fqn = quoteFqn ? quoteName(fqn) : fqn;
    T requestCachedEntity =
        RequestEntityCache.getByName(
            entityType, fqn, fields, relationIncludes, fromCache, entityClass);
    if (requestCachedEntity != null) {
      return withHref(uriInfo, requestCachedEntity);
    }

    if (!fromCache) {
      CACHE_WITH_NAME.invalidate(cacheNameKey(entityType, fqn));
    }
    T entity;
    try (var ignored = phase("entityLookup")) {
      entity = findByName(fqn, relationIncludes.getDefaultInclude(), fromCache);
    }
    ReadPlan readPlan;
    try (var ignored = phase("readCreatePlan")) {
      readPlan = createReadPlan(entity, fields, relationIncludes);
    }
    ReadBundle readBundle;
    try (var ignored = phase("buildReadBundle")) {
      readBundle = buildReadBundle(entity, readPlan);
    }
    ReadBundleContext.push(readBundle);
    try {
      try (var ignored = phase("setFields")) {
        setFieldsInternal(entity, fields, relationIncludes);
      }
      try (var ignored = phase("setInheritedFields")) {
        setInheritedFields(entity, fields);
      }
    } finally {
      ReadBundleContext.pop();
    }
    try (var ignored = phase("readClearFields")) {
      clearFieldsInternal(entity, fields);
    }
    try (var ignored = phase("readWithHref")) {
      entity = withHref(uriInfo, entity);
    }
    try (var ignored = phase("requestCachePutByName")) {
      RequestEntityCache.putByName(
          entityType, fqn, fields, relationIncludes, fromCache, entity, entityClass);
    }
    if (entity.getId() != null) {
      try (var ignored = phase("requestCachePutById")) {
        RequestEntityCache.putById(
            entityType, entity.getId(), fields, relationIncludes, fromCache, entity, entityClass);
      }
    }
    return entity;
  }

  private ReadPlan createReadPlan(T entity, Fields fields, RelationIncludes relationIncludes) {
    ReadPlanBuilder builder =
        readPlanner.newBuilder(entity, fields, relationIncludes, readPlannerConfig());
    augmentReadPlan(builder, entity, fields, relationIncludes);
    return builder.build();
  }

  private ReadPlanner.ReadPlannerConfig readPlannerConfig() {
    return new ReadPlanner.ReadPlannerConfig(
        entityType,
        supportsOwners,
        supportsDomains,
        supportsFollower,
        supportsReviewers,
        supportsDataProducts,
        supportsExperts,
        supportsExtension,
        supportsTags,
        supportsVotes);
  }

  /**
   * Hook for repositories to extend {@link ReadPlan} with entity-specific relation fields or
   * prefetch intent without changing common planner behavior.
   */
  protected void augmentReadPlan(
      ReadPlanBuilder builder, T entity, Fields fields, RelationIncludes relationIncludes) {
    // Default no-op. Repositories can append entity-specific read planning here.
  }

  /**
   * Hook for repositories to execute entity-specific prefetch reads using the already-built read plan.
   * Results should be attached to the entity or request-scoped bundle to avoid fallback DAO calls.
   */
  protected void prefetchEntitySpecificReadData(T entity, ReadPlan readPlan, ReadBundle bundle) {
    // Default no-op. Repositories can prefetch entity-specific data in few queries here.
  }

  private ReadBundle buildReadBundle(T entity, ReadPlan readPlan) {
    ReadBundle bundle = new ReadBundle();
    if (entity == null || entity.getId() == null || readPlan == null || readPlan.isEmpty()) {
      return bundle;
    }

    boolean cacheReadBundle =
        isReadPlanNonDeletedOnly(readPlan) && isCacheableEntityType(entityType);
    CachedReadBundle bundleCache = cacheReadBundle ? CacheBundle.getCachedReadBundle() : null;

    java.util.concurrent.locks.Lock loadLock = null;
    CachedReadBundle.Dto initialDto = null;
    if (bundleCache != null) {
      try (var ignored = phase("readBundleCacheGet")) {
        initialDto = bundleCache.get(entityType, entity.getId());
      }
      // Single-flight: on a cold miss, one caller per instance takes a striped in-process lock
      // and loads + populates while other concurrent callers block on the same lock (no busy
      // poll, no Redis round-trip). Lock is released after the populate so waiters hit the
      // warm cache immediately on re-check. Cross-instance races are fine — Redis SET is
      // idempotent, so parallel loads from different instances converge on the same bundle.
      if (initialDto == null) {
        loadLock = bundleCache.loadLockFor(entityType, entity.getId());
        try (var ignored = phase("readBundleWaitForLoad")) {
          loadLock.lock();
        }
        // Re-check under the lock — another thread on this instance may have just populated.
        // Any throw from here on must still unlock; use a try/catch so we fail-closed if the
        // get itself throws.
        try {
          try (var ignored = phase("readBundleCacheGet")) {
            initialDto = bundleCache.get(entityType, entity.getId());
          }
        } catch (RuntimeException | java.lang.Error e) {
          loadLock.unlock();
          loadLock = null;
          throw e;
        }
      }
    }
    try {
      return fillReadBundle(entity, readPlan, bundle, bundleCache, initialDto);
    } finally {
      if (loadLock != null) {
        loadLock.unlock();
      }
    }
  }

  private ReadBundle fillReadBundle(
      T entity,
      ReadPlan readPlan,
      ReadBundle bundle,
      CachedReadBundle bundleCache,
      CachedReadBundle.Dto initialDto) {
    boolean relationsFilledFromCache = false;
    boolean tagsFilledFromCache = false;
    boolean certificationFilledFromCache = false;
    boolean tagsCacheable = bundleCache != null && bundleCache.isTagCachingEnabled();
    final CachedReadBundle.Dto dto = initialDto;
    if (dto != null) {
      if (dto.relations != null && readPlanCoversRelations(readPlan, dto.relations)) {
        readPlan
            .getRelationSpecs()
            .forEach(
                (field, spec) -> {
                  List<EntityReference> refs =
                      dto.relations.getOrDefault(field, Collections.emptyList());
                  bundle.putRelations(entity.getId(), field, spec.include(), refs);
                });
        relationsFilledFromCache = true;
      }
      if (tagsCacheable && dto.tagsLoaded && readPlan.shouldLoadTags()) {
        bundle.putTags(entity.getId(), dto.tags == null ? Collections.emptyList() : dto.tags);
        tagsFilledFromCache = true;
      }
      if (dto.certificationLoaded && supportsCertification && hasBothDates(dto.certification)) {
        bundle.putCertification(entity.getId(), dto.certification);
        certificationFilledFromCache = true;
      }
    }

    List<CollectionDAO.EntityRelationshipObject> toRecords = Collections.emptyList();
    List<CollectionDAO.EntityRelationshipObject> fromRecords = Collections.emptyList();
    if (!relationsFilledFromCache) {
      try (var ignored = phase("readBundleFetchToRelationships")) {
        toRecords =
            fetchToRelationshipsForEntity(
                entity.getId(), entityType, readPlan.getToRelationsByInclude());
      }
      try (var ignored = phase("readBundleFetchFromRelationships")) {
        fromRecords =
            fetchFromRelationshipsForEntity(
                entity.getId(), entityType, readPlan.getFromRelationsByInclude());
      }

      List<CollectionDAO.EntityRelationshipObject> toRecordsFinal = toRecords;
      List<CollectionDAO.EntityRelationshipObject> fromRecordsFinal = fromRecords;
      readPlan
          .getRelationSpecs()
          .forEach(
              (field, spec) -> {
                List<EntityReference> references;
                if (spec.direction() == ReadPlan.RelationDirection.TO) {
                  references =
                      resolveReferencesFromToRecords(
                          toRecordsFinal,
                          spec.relationship(),
                          spec.relatedEntityType(),
                          spec.include());
                } else {
                  references =
                      resolveReferencesFromFromRecords(
                          fromRecordsFinal,
                          spec.relationship(),
                          spec.relatedEntityType(),
                          spec.include());
                }
                bundle.putRelations(entity.getId(), field, spec.include(), references);
              });
    }

    if (readPlan.shouldLoadTags() && !tagsFilledFromCache) {
      try (var ignored = phase("readBundleFetchTags")) {
        // One DB round-trip returns both normal tags and any certification tag for this entity.
        // Previously getCertification() fired a second query (getCertTagsInternalBatch) and
        // batchFetchTags() discarded the cert rows it had already loaded.
        fetchAndPutTagsWithCertification(entity, bundle);
      }
    }

    // Back-fill certification for warmer-seeded entries. The bundle warmer caches
    // tagsLoaded=true but certificationLoaded=false and strips the Certification.* tag, deferring
    // cert to the lazy read path; when tags come from cache the full tag-fetch above is skipped,
    // so without this the cache entry never upgrades and getCertification() repeats its
    // getCertTagsInternalBatch query (plus a per-hit Redis SET) on every hit indefinitely. This
    // fires once on the first warmer-seeded hit only — matching the warmer's documented "one
    // getCertTagsInternalBatch query until the bundle cache back-fills it" contract — after
    // which buildBundleDto flips certificationLoaded=true and later hits take the fast path.
    if (supportsCertification
        && readPlan.shouldLoadTags()
        && tagsFilledFromCache
        && !certificationFilledFromCache) {
      try (var ignored = phase("readBundleFetchCertificationOnly")) {
        fetchAndPutCertificationOnly(entity, bundle);
      }
    }

    if (readPlan.shouldLoadVotes()) {
      Votes votes;
      try (var ignored = phase("readBundleFetchVotes")) {
        votes = batchFetchVotes(List.of(entity)).getOrDefault(entity.getId(), new Votes());
      }
      bundle.putVotes(entity.getId(), votes);
    }

    if (readPlan.shouldLoadExtension()) {
      Object extension;
      try (var ignored = phase("readBundleFetchExtension")) {
        extension = batchFetchExtensions(List.of(entity)).get(entity.getId());
      }
      bundle.putExtension(entity.getId(), extension);
    }

    try (var ignored = phase("readBundlePrefetchEntitySpecific")) {
      prefetchEntitySpecificReadData(entity, readPlan, bundle);
    }

    boolean needTagsCacheFill = tagsCacheable && readPlan.shouldLoadTags() && !tagsFilledFromCache;
    if (bundleCache != null
        && (!relationsFilledFromCache || needTagsCacheFill || !certificationFilledFromCache)) {
      CachedReadBundle.Dto populated =
          buildBundleDto(entity, readPlan, bundle, supportsCertification, tagsCacheable);
      if (populated != null) {
        try (var ignored = phase("readBundleCachePut")) {
          bundleCache.put(entityType, entity.getId(), populated);
        }
      }
    }
    return bundle;
  }

  /** Bundles cached by an older server can hold a certification without dates; rebuild those. */
  private static boolean hasBothDates(AssetCertification certification) {
    return certification == null
        || (certification.getAppliedDate() != null && certification.getExpiryDate() != null);
  }

  private static boolean isReadPlanNonDeletedOnly(ReadPlan readPlan) {
    return readPlan.getRelationSpecs().values().stream()
        .allMatch(spec -> spec.include() == Include.NON_DELETED);
  }

  private static boolean readPlanCoversRelations(
      ReadPlan readPlan, Map<String, List<EntityReference>> cached) {
    for (String field : readPlan.getRelationSpecs().keySet()) {
      if (!cached.containsKey(field)) {
        return false;
      }
    }
    return true;
  }

  private static CachedReadBundle.Dto buildBundleDto(
      EntityInterface<?> entity,
      ReadPlan readPlan,
      ReadBundle bundle,
      boolean supportsCertification,
      boolean includeTags) {
    CachedReadBundle.Dto dto = new CachedReadBundle.Dto();
    dto.relations = new HashMap<>();
    readPlan
        .getRelationSpecs()
        .forEach(
            (field, spec) -> {
              bundle
                  .getRelations(entity.getId(), field, spec.include())
                  .ifPresent(refs -> dto.relations.put(field, refs));
            });
    if (supportsCertification && bundle.hasCertification(entity.getId())) {
      dto.certificationLoaded = true;
      dto.certification = bundle.getCertificationOrNull(entity.getId());
    }
    if (includeTags && readPlan.shouldLoadTags()) {
      bundle
          .getTags(entity.getId())
          .ifPresent(
              tags -> {
                dto.tags = tags;
                dto.tagsLoaded = true;
              });
    }
    if (dto.relations.isEmpty() && !dto.tagsLoaded && !dto.certificationLoaded) {
      return null;
    }
    return dto;
  }

  private Map<Include, Set<Integer>> collapseRelationGroups(
      Map<Include, Set<Integer>> relationsByInclude) {
    Map<Include, Set<Integer>> collapsed = new HashMap<>();
    relationsByInclude.forEach(
        (include, relations) -> {
          if (!nullOrEmpty(relations)) {
            collapsed.put(include, new HashSet<>(relations));
          }
        });
    Set<Integer> allRelations = collapsed.getOrDefault(ALL, Collections.emptySet());
    if (!allRelations.isEmpty()) {
      collapsed.forEach(
          (include, relations) -> {
            if (include != ALL) {
              relations.removeAll(allRelations);
            }
          });
    }
    collapsed.values().removeIf(Set::isEmpty);
    return collapsed;
  }

  private List<CollectionDAO.EntityRelationshipObject> fetchToRelationshipsForEntity(
      UUID entityId, String entityType, Map<Include, Set<Integer>> relationsByInclude) {
    if (nullOrEmpty(relationsByInclude)) {
      return Collections.emptyList();
    }
    List<CollectionDAO.EntityRelationshipObject> records = new ArrayList<>();
    Map<Include, Set<Integer>> queryPlan = collapseRelationGroups(relationsByInclude);
    for (Entry<Include, Set<Integer>> entry : queryPlan.entrySet()) {
      records.addAll(
          daoCollection
              .relationshipDAO()
              .findToRelationshipsForEntity(
                  entityId, entityType, new ArrayList<>(entry.getValue()), entry.getKey()));
    }
    return records;
  }

  private List<CollectionDAO.EntityRelationshipObject> fetchFromRelationshipsForEntity(
      UUID entityId, String entityType, Map<Include, Set<Integer>> relationsByInclude) {
    if (nullOrEmpty(relationsByInclude)) {
      return Collections.emptyList();
    }
    List<CollectionDAO.EntityRelationshipObject> records = new ArrayList<>();
    Map<Include, Set<Integer>> queryPlan = collapseRelationGroups(relationsByInclude);
    for (Entry<Include, Set<Integer>> entry : queryPlan.entrySet()) {
      records.addAll(
          daoCollection
              .relationshipDAO()
              .findFromRelationshipsForEntity(
                  entityId, entityType, new ArrayList<>(entry.getValue()), entry.getKey()));
    }
    return records;
  }

  private List<EntityReference> resolveReferencesFromToRecords(
      List<CollectionDAO.EntityRelationshipObject> records,
      Relationship relationship,
      String fromEntityType,
      Include include) {
    List<EntityRelationshipRecord> relationRecords =
        toRelationshipRecordsFromToRecords(records, relationship, fromEntityType);

    return Entity.getEntityRelationshipRepository().getEntityReferences(relationRecords, include);
  }

  private EntityReference resolveSingleFromReferenceFromToRecords(
      List<CollectionDAO.EntityRelationshipObject> records,
      Relationship relationship,
      String fromEntityType,
      Include include) {
    List<EntityReference> references =
        resolveReferencesFromToRecords(records, relationship, fromEntityType, include);
    if (references.isEmpty()) {
      return null;
    }
    if (references.size() > 1) {
      LOG.warn(
          "Possible database issues - multiple relations {} for entity {} fromEntityType {}",
          relationship.value(),
          entityType,
          fromEntityType);
    }
    return references.get(0);
  }

  private EntityReference resolveParentReferenceFromToRecords(
      List<CollectionDAO.EntityRelationshipObject> records,
      Relationship relationship,
      String fromEntityType) {
    if (records == null || records.isEmpty()) {
      return null;
    }
    List<CollectionDAO.EntityRelationshipObject> matchingRecords =
        records.stream()
            .filter(record -> record.getRelation() == relationship.ordinal())
            .filter(
                record -> fromEntityType == null || fromEntityType.equals(record.getFromEntity()))
            .toList();
    if (matchingRecords.isEmpty()) {
      return null;
    }
    if (matchingRecords.size() > 1) {
      LOG.warn(
          "Possible database issues - multiple relations {} for entity {} fromEntityType {}",
          relationship.value(),
          entityType,
          fromEntityType);
    }
    CollectionDAO.EntityRelationshipObject record = matchingRecords.get(0);
    if (nullOrEmpty(record.getFromEntity()) || nullOrEmpty(record.getFromId())) {
      return null;
    }
    return new EntityReference()
        .withType(record.getFromEntity())
        .withId(UUID.fromString(record.getFromId()));
  }

  private List<EntityRelationshipRecord> toRelationshipRecordsFromToRecords(
      List<CollectionDAO.EntityRelationshipObject> records,
      Relationship relationship,
      String fromEntityType) {
    if (records == null || records.isEmpty()) {
      return Collections.emptyList();
    }
    return records.stream()
        .filter(record -> record.getRelation() == relationship.ordinal())
        .filter(record -> fromEntityType == null || fromEntityType.equals(record.getFromEntity()))
        .map(
            record ->
                EntityRelationshipRecord.builder()
                    .id(UUID.fromString(record.getFromId()))
                    .type(record.getFromEntity())
                    .json(record.getJson())
                    .build())
        .toList();
  }

  private List<EntityReference> resolveReferencesFromFromRecords(
      List<CollectionDAO.EntityRelationshipObject> records,
      Relationship relationship,
      String toEntityType,
      Include include) {
    if (records == null || records.isEmpty()) {
      return Collections.emptyList();
    }

    List<EntityRelationshipRecord> relationRecords =
        records.stream()
            .filter(record -> record.getRelation() == relationship.ordinal())
            .filter(record -> toEntityType == null || toEntityType.equals(record.getToEntity()))
            .map(
                record ->
                    EntityRelationshipRecord.builder()
                        .id(UUID.fromString(record.getToId()))
                        .type(record.getToEntity())
                        .json(record.getJson())
                        .build())
            .toList();

    return Entity.getEntityRelationshipRepository().getEntityReferences(relationRecords, include);
  }

  public final Optional<T> getByNameOrNull(
      UriInfo uriInfo, String fqn, Fields fields, Include include, boolean fromCache) {
    try {
      return Optional.of(getByName(uriInfo, fqn, fields, include, fromCache));
    } catch (EntityNotFoundException e) {
      return Optional.empty();
    }
  }

  public final EntityReference getReferenceByName(String fqn, Include include) {
    String entityFqn = quoteFqn ? quoteName(fqn) : fqn;
    return dao.findReferencesByFqns(List.of(entityFqn), include).stream()
        .findFirst()
        .orElseThrow(() -> new EntityNotFoundException(entityNotFound(entityType, entityFqn)));
  }

  public final List<T> getByNames(
      UriInfo uriInfo, List<String> entityFQNs, Fields fields, Include include) {
    List<T> entities = findByNames(entityFQNs, include);
    setFieldsInBulk(fields, entities);
    entities.forEach(entity -> withHref(uriInfo, entity));
    return entities;
  }

  // Get Entity By Name excluding certain fields
  public final T getByNameWithExcludedFields(
      UriInfo uriInfo, String fqn, String excludeFields, Include include) {
    return getByNameWithExcludedFields(uriInfo, fqn, excludeFields, include, false);
  }

  // Form the Field Object by excluding certain fields and get entity by name
  public final T getByNameWithExcludedFields(
      UriInfo uriInfo, String fqn, String excludeFields, Include include, boolean fromCache) {
    Fields fields = EntityUtil.Fields.createWithExcludedFields(allowedFields, excludeFields);
    return getByName(uriInfo, fqn, fields, include, fromCache);
  }

  public final T findByNameOrNull(String fqn, Include include) {
    try {
      return findByName(fqn, include);
    } catch (EntityNotFoundException e) {
      return null;
    }
  }

  /**
   * Find method is used for getting an entity only with core fields stored as JSON without any relational fields set
   */
  public final T findByName(String fqn, Include include) {
    return findByName(fqn, include, true);
  }

  public final T findByName(String fqn, Include include, boolean fromCache) {
    fromCache = cacheAllowed(fromCache);
    fqn = quoteFqn ? quoteName(fqn) : fqn;
    var notFoundCache = CacheBundle.getNotFoundCache();
    if (!fromCache) {
      // Answered by the database alone, as in find(UUID, …).
      CACHE_WITH_NAME.invalidate(cacheNameKey(entityType, fqn));
      T entity;
      try (var ignored = phase("dbFindByNameNoCache")) {
        entity = dao.findEntityByName(fqn, include);
      }
      if (entity == null) {
        throw new EntityNotFoundException(entityNotFound(entityType, fqn));
      }
      if (include == NON_DELETED && Boolean.TRUE.equals(entity.getDeleted())
          || include == DELETED && !Boolean.TRUE.equals(entity.getDeleted())) {
        throw new EntityNotFoundException(entityNotFound(entityType, fqn));
      }
      return entity;
    }

    // Hot path — L1 Guava first, NotFoundCache only on L1 miss. Same shape as find(UUID,…).
    try {
      Pair<String, String> cacheKey = cacheNameKey(entityType, fqn);
      // cacheNameKey lowercases USER FQNs; use the canonical form on both marker reads and
      // writes so mixed-case lookups observe markers set by canonical-form writes.
      String canonicalFqn = cacheKey.getRight();
      String cachedJson = CACHE_WITH_NAME.getIfPresent(cacheKey);
      if (cachedJson == null) {
        if (include == NON_DELETED
            && notFoundCache != null
            && notFoundCache.isMarkedNotFoundByName(entityType, canonicalFqn)) {
          throw new EntityNotFoundException(entityNotFound(entityType, fqn));
        }
        try (var ignored = phase("cacheGet")) {
          cachedJson =
              loadOutsideCacheLock(
                  CACHE_WITH_NAME,
                  cacheKey,
                  new EntityLoaderWithName(),
                  EntityRepository::readEpochByName);
        }
      } else if (include == NON_DELETED
          && notFoundCache != null
          && readEpochByName(cacheKey) != 0L
          && notFoundCache.isMarkedNotFoundByName(entityType, canonicalFqn)) {
        // Stale L1 from a racing loader after a delete — marker says gone, evict and 404.
        CACHE_WITH_NAME.invalidate(cacheKey);
        throw new EntityNotFoundException(entityNotFound(entityType, fqn));
      }
      T entity;
      try (var ignored = phase("cacheCopy")) {
        entity = JsonUtils.readValue(cachedJson, entityClass);
      }
      if (include == NON_DELETED && Boolean.TRUE.equals(entity.getDeleted())
          || include == DELETED && !Boolean.TRUE.equals(entity.getDeleted())) {
        throw new EntityNotFoundException(entityNotFound(entityType, fqn));
      }
      return entity;
    } catch (ExecutionException | UncheckedExecutionException e) {
      Throwable cause = e.getCause();
      if (cause instanceof LoaderRaceException) {
        return findByName(fqn, include, false);
      }
      if (cause instanceof EntityNotFoundException notFound) {
        if (include == NON_DELETED && notFoundCache != null) {
          notFoundCache.markNotFoundByName(entityType, cacheNameKey(entityType, fqn).getRight());
        }
        throw notFound;
      }
      if (cause instanceof RuntimeException re) {
        throw re;
      }
      throw new RuntimeException(cause != null ? cause : e);
    }
  }

  public List<T> findByNames(List<String> entityFQNs, Include include) {
    return dao.findEntityByNames(entityFQNs, include);
  }

  /**
   * Whether a single entity instance should be written to the search index on the live
   * create/update path. Defaults to true; override to keep specific instances out of the index.
   * The bulk reindex applies the same rule at the DB-query level via {@link #getReindexFilter()}.
   */
  public boolean isSearchIndexable(EntityInterface<?> entity) {
    return true;
  }

  /**
   * Whether a single entity instance should be embedded into the vector/semantic index. Defaults to
   * {@link #isSearchIndexable}; override when an instance may be keyword-searchable but must not be
   * reachable through the vector path — for instance when its chunk documents cannot carry the
   * fields its privacy model needs the vector query to filter on.
   */
  public boolean isVectorEmbeddable(EntityInterface<?> entity) {
    return isSearchIndexable(entity);
  }

  /**
   * Filter the search reindex uses to both list and count this entity's rows. Defaults to all rows;
   * override to keep specific instances out of the search index. The reader and every entity-count
   * site share this filter so the job total matches what actually gets indexed.
   */
  public ListFilter getReindexFilter() {
    return new ListFilter(Include.ALL);
  }

  public final List<T> listAll(Fields fields, ListFilter filter) {
    // forward scrolling, if after == null then first page is being asked
    List<String> jsons = dao.listAfter(filter, Integer.MAX_VALUE, "", "");
    List<T> entities = new ArrayList<>();
    for (String json : jsons) {
      T entity = JsonUtils.readValue(json, entityClass);
      entities.add(entity);
    }
    setFieldsInBulk(fields, entities, filter);
    return entities;
  }

  /** Lists the entities below {@code parentFqn} that {@code user} may view, for a CSV export. */
  public final List<T> listAllForCSV(Fields fields, String parentFqn, String user) {
    ListFilter filter = new ListFilter(NON_DELETED);
    List<String> jsons = listAllByParentFqn(parentFqn, filter);
    List<T> all = new ArrayList<>();
    for (String json : jsons) {
      all.add(JsonUtils.readValue(json, entityClass));
    }
    List<T> entities = retainViewableForExport(all, user);
    // TODO: Ensure consistent behavior with setFieldsInBulk when all repositories implement it
    fetchAndSetFields(entities, fields);
    setInheritedFields(entities, fields);
    for (T entity : entities) {
      clearFieldsInternal(entity, fields);
    }
    return entities;
  }

  /**
   * An export authorizes only the entity named in the request, so each row it writes must also be
   * one the exporting user may view in full; a new mutable list, as the exports go on to sort it.
   */
  public static <E extends EntityInterface<?>> List<E> retainViewableForExport(
      List<E> entities, String user) {
    List<E> viewable = new ArrayList<>(listOrEmpty(entities));
    if (!viewable.isEmpty() && !SubjectContext.getSubjectContext(user).isAdmin()) {
      Set<UUID> viewableIds =
          new ViewPermissionFilter(Entity.getAuthorizer())
              .viewableIds(
                  user,
                  MetadataOperation.VIEW_ALL,
                  viewable.stream().map(EntityInterface::getEntityReference).toList());
      viewable.removeIf(entity -> !viewableIds.contains(entity.getId()));
    }
    return viewable;
  }

  /**
   * Executes {@link #setFields}  on a list of entities. By default, this method processes
   * each entity individually. To enable batch processing, override this method in a subclass.
   * <p>
   * For efficient bulk processing, ensure all fields used in {@link #setFields}
   * have corresponding batch processing methods, such as {@code fetchAndSetXXX}. For instance,
   * if handling a domain field, implement {@link #fetchAndSetDomains}.
   * <p>
   * Example implementation can be found in {@link GlossaryTermRepository#setFieldsInBulk}.
   */
  public void setFieldsInBulk(Fields fields, List<T> entities, ListFilter filter) {
    setFieldsInBulk(fields, entities);
  }

  /**
   * Loads {@code fieldNames} onto {@code entities} with the field fetchers and leaves every other
   * field as it is, unlike {@link #setFieldsInBulk}, which clears what it was not asked for. For
   * search documents built from entities that never carried those computed fields. A field with no
   * registered fetcher would load nothing and be indexed as 0, so it fails the write instead.
   */
  @SuppressWarnings("unchecked")
  public final void loadFieldsForSearchIndex(
      List<? extends EntityInterface<?>> entities, Set<String> fieldNames) {
    List<String> unfetchable =
        fieldNames.stream().filter(field -> !fieldFetchers.containsKey(field)).toList();
    if (!unfetchable.isEmpty()) {
      throw new IllegalStateException(
          String.format("%s has no field fetcher for %s", entityType, unfetchable));
    }
    // Only the asked-for fetchers: fetchAndSetFields would also run fetchers that ignore `fields`.
    Fields fields = getFields(String.join(",", fieldNames));
    fieldNames.forEach(field -> fieldFetchers.get(field).accept((List<T>) entities, fields));
  }

  public void setFieldsInBulk(Fields fields, List<T> entities) {
    if (entities == null || entities.isEmpty()) {
      return;
    }
    refreshStoredParentReferences(entities);
    try (var ignored = phase("fetchFields")) {
      fetchAndSetFields(entities, fields);
    }
    try (var ignored = phase("setInheritedFields")) {
      setInheritedFields(entities, fields);
    }

    for (T entity : entities) {
      clearFieldsInternal(entity, fields);
    }
  }

  public List<String> listAllByParentFqn(String parentFqn) {
    String fqnPrefixHash = FullyQualifiedName.buildHash(parentFqn);
    String startHash = fqnPrefixHash + ".00000000000000000000000000000000";
    String endHash = fqnPrefixHash + ".ffffffffffffffffffffffffffffffff";
    return dao.listAll(startHash, endHash);
  }

  public List<String> listAllByParentFqn(String parentFqn, ListFilter filter) {
    String fqnPrefixHash = FullyQualifiedName.buildHash(parentFqn);
    String startHash = fqnPrefixHash + ".00000000000000000000000000000000";
    String endHash = fqnPrefixHash + ".ffffffffffffffffffffffffffffffff";
    return dao.listAll(startHash, endHash, filter);
  }

  /**
   * Entity types whose FQNs nest under this entity's FQN and change with it on a rename or move.
   * Empty when the FQN is the bare name: metric {@code X.Y} hashes under metric {@code X} without
   * being nested in it. See ADR:2026-10-26-tasks-follow-fqn-changes-from-store-update.
   */
  protected Set<String> getNestedFqnEntityTypes() {
    return Set.of();
  }

  /**
   * Carry the tasks and workflow instances that find an entity by FQN over to its new FQN: the
   * entity itself by exact FQN, and the nested entity types under it by FQN prefix.
   */
  private void repointTasksAndWorkflowInstancesForFqnChange(String oldFqn, String newFqn) {
    List<String> nestedTypes = List.copyOf(getNestedFqnEntityTypes());
    int tasks =
        daoCollection
            .taskDAO()
            .repointAboutFqnHash(
                FullyQualifiedName.buildHash(oldFqn),
                FullyQualifiedName.buildHash(newFqn),
                entityType,
                Relationship.MENTIONED_IN.ordinal(),
                nestedTypes);
    // One statement per type, so a link the exact match moves is not matched again by the prefix.
    repointWorkflowInstancesForFqnChange(
        entityType, oldFqn, newFqn, nestedTypes.contains(entityType));
    nestedTypes.stream()
        .filter(type -> !type.equals(entityType))
        .forEach(type -> repointWorkflowInstancesForFqnChange(type, oldFqn, newFqn, true));
    if (tasks > 0) {
      LOG.info("[fqn-change] repointed tasks {} -> {} rows={}", oldFqn, newFqn, tasks);
    }
  }

  /**
   * Repoint workflow-instance {@code relatedEntity} (the history-card filter key) for a moved or
   * renamed entity in a single set-based statement: the entity itself (exact link) plus, with
   * {@code includeNested}, every descendant ({@code entityLink LIKE oldStem.%}). The
   * {@code .}-suffixed prefix is collision-safe (a move of {@code a.b} never touches sibling
   * {@code a.bc}).
   */
  protected void repointWorkflowInstancesForFqnChange(
      String entityType, String oldFqn, String newFqn, boolean includeNested) {
    String oldLink = new MessageParser.EntityLink(entityType, oldFqn).getLinkString();
    String newLink = new MessageParser.EntityLink(entityType, newFqn).getLinkString();
    String oldStem = oldLink.substring(0, oldLink.length() - 1);
    String newStem = newLink.substring(0, newLink.length() - 1);
    // Entity names may contain the LIKE wildcards % and _; escape them so the pattern only matches
    // this link, or the links nested under it.
    String escapedStem = ListFilter.escapeLikeBindValue(oldStem);
    String oldChildPrefix =
        includeNested
            ? escapedStem + Entity.SEPARATOR + "%"
            : ListFilter.escapeLikeBindValue(oldLink);
    int instances =
        daoCollection
            .workflowInstanceTimeSeriesDAO()
            .repointRelatedEntitySubtree(oldLink, oldChildPrefix, oldStem, newStem);
    if (instances > 0) {
      LOG.info(
          "[fqn-change] repointed workflow instances {} -> {} rows={}", oldFqn, newFqn, instances);
    }
  }

  private static final String DISPLAY_NAME_CURSOR_KEY = "displayName";

  public ResultList<T> listAfter(
      UriInfo uriInfo, Fields fields, ListFilter filter, int limitParam, String after) {
    int total = ListCountCache.getOrCompute(entityType, filter, () -> dao.listCount(filter));
    List<T> entities = new ArrayList<>();
    if (limitParam > 0) {
      // forward scrolling, if after == null then first page is being asked
      Map<String, String> cursorMap =
          parseCursorMap(after == null || after.isEmpty() ? "" : RestUtil.decodeCursor(after));
      String afterName = cursorSortKey(cursorMap);
      String afterId = cursorMap.get("id");
      List<String> jsons = dao.listAfter(filter, limitParam + 1, afterName, afterId);

      entities = listInternal(jsons, fields, uriInfo, filter);

      String beforeCursor;
      String afterCursor = null;
      if (after == null || after.isEmpty()) {
        beforeCursor = null; // genuine first page — no page before it
      } else if (entities.isEmpty()) {
        // Valid cursor but every row past it was deleted concurrently, so the page is empty. Echo
        // the caller's own cursor as beforeCursor rather than null: a null before reads as "first
        // page" and dead-ends backward navigation, whereas echoing lets the caller page back to
        // the rows that still exist. Also guards entities.getFirst() from IndexOutOfBounds (500).
        beforeCursor = after;
      } else {
        beforeCursor = getCursorValue(entities.getFirst(), filter);
      }
      if (entities.size()
          > limitParam) { // If extra result exists, then next page exists - return after cursor
        entities.remove(limitParam);
        afterCursor = getCursorValue(entities.get(limitParam - 1), filter);
      }
      return getResultList(entities, beforeCursor, afterCursor, total);
    } else {
      // limit == 0 , return total count of entity.
      return getResultList(entities, null, null, total);
    }
  }

  public ResultList<T> listAfterWithOffset(
      UriInfo uriInfo, Fields fields, ListFilter filter, int limit, int offset) {
    int total = ListCountCache.getOrCompute(entityType, filter, () -> dao.listCount(filter));
    List<String> jsons = dao.listAfter(filter, limit, offset);

    List<T> entities = listInternal(jsons, fields, uriInfo, filter);

    return new ResultList<>(entities, offset, limit, total);
  }

  private List<T> listInternal(
      List<String> jsons, Fields fields, UriInfo uriInfo, ListFilter filter) {
    List<T> entities;
    try (var ignored = phase("jsonDeserialize")) {
      entities = JsonUtils.readObjects(jsons, entityClass);
    }
    try (var ignored = phase("setFieldsBulk")) {
      setFieldsInBulk(fields, entities, filter);
    }
    entities.forEach(entity -> withHref(uriInfo, entity));
    return entities;
  }

  public ResultList<T> listAfterKeyset(
      ListFilter filter,
      int limitParam,
      String after,
      int cachedTotal,
      boolean skipErrors,
      Fields fields) {
    List<T> entities = new ArrayList<>();
    List<EntityError> errors = new ArrayList<>();
    if (limitParam > 0) {
      Map<String, String> cursorMap =
          parseCursorMap(after == null || after.isEmpty() ? "" : RestUtil.decodeCursor(after));
      String afterName = FullyQualifiedName.unquoteName(cursorMap.get("name"));
      String afterId = cursorMap.get("id");
      List<String> jsons = dao.listAfter(filter, limitParam + 1, afterName, afterId);
      boolean hasMoreData = jsons.size() > limitParam;
      List<String> jsonsToProcess = hasMoreData ? jsons.subList(0, limitParam) : jsons;

      Iterator<Either<T, EntityError>> iterator =
          serializeJsons(jsonsToProcess, fields, null, filter);
      while (iterator.hasNext()) {
        Either<T, EntityError> either = iterator.next();
        if (either.right().isPresent()) {
          if (!skipErrors) {
            throw new RuntimeException(either.right().get().getMessage());
          } else {
            errors.add(either.right().get());
            if (!isEntityNotFoundError(either.right().get())) {
              LOG.error("[listAfterKeyset] Failed for Entity : {}", either.right().get());
            } else {
              LOG.debug(
                  "[listAfterKeyset] Stale reference detected: {}",
                  either.right().get().getMessage());
            }
          }
        } else {
          entities.add(either.left().get());
        }
      }

      String afterCursor = null;
      if (hasMoreData && !entities.isEmpty()) {
        afterCursor = getCursorValue(entities.get(entities.size() - 1), filter);
      }
      return getResultList(entities, errors, null, afterCursor, cachedTotal);
    } else {
      return getResultList(entities, errors, null, null, cachedTotal);
    }
  }

  /**
   * Loads {@code fields} onto rows the caller already read, so one thread can page by keyset while
   * others load fields. A row that fails to deserialize comes back as an error with no entity; one
   * whose fields fail to load comes back as an error that still carries its stored data.
   */
  public ResultList<T> hydrate(List<String> jsons, Fields fields, ListFilter filter) {
    final List<T> entities = new ArrayList<>();
    final List<EntityError> errors = new ArrayList<>();
    serializeJsons(jsons, fields, null, filter)
        .forEachRemaining(result -> result.apply(entities::add, errors::add));
    return new ResultList<>(entities, errors, null, null, entities.size());
  }

  private static final String INVALID_CURSOR = "Invalid pagination cursor";

  Map<String, String> parseCursorMap(String param) {
    Map<String, String> cursorMap = new HashMap<>();
    if (param == null) {
      cursorMap.put("name", null);
      cursorMap.put("id", null);
    } else if (param.isEmpty()) {
      cursorMap.put("name", "");
      cursorMap.put("id", "");
    } else {
      cursorMap = readCursorFields(param);
    }
    return cursorMap;
  }

  /** A cursor the server issued is a JSON object of string (or null) fields; reject anything else. */
  private static Map<String, String> readCursorFields(String decodedCursor) {
    JsonNode cursor = readCursorJson(decodedCursor);
    if (!cursor.isObject()) {
      throw new BadCursorException(INVALID_CURSOR);
    }
    Map<String, String> fields = new HashMap<>();
    cursor.properties().forEach(field -> fields.put(field.getKey(), cursorText(field.getValue())));
    return fields;
  }

  private static JsonNode readCursorJson(String decodedCursor) {
    JsonNode cursor;
    try {
      cursor = JsonUtils.readTree(decodedCursor);
    } catch (JsonParsingException e) {
      throw new BadCursorException(INVALID_CURSOR);
    }
    return cursor;
  }

  private static String cursorText(JsonNode value) {
    if (!value.isNull() && !value.isTextual()) {
      throw new BadCursorException(INVALID_CURSOR);
    }
    return value.isNull() ? null : value.asText();
  }

  public ResultList<T> listBefore(
      UriInfo uriInfo, Fields fields, ListFilter filter, int limitParam, String before) {
    // Compute the cached total BEFORE dao.listBefore so the cache field hash is taken from
    // pre-mutation queryParams. dao.listBefore internally calls filter.getCondition() which
    // adds derived bind params (serviceHash, ownerIdParam, etc.); hashing after would put
    // the same logical filter under a different cache field than listAfter / listAfterWithOffset.
    int total = ListCountCache.getOrCompute(entityType, filter, () -> dao.listCount(filter));

    if (limitParam <= 0) {
      // limit == 0 → count-only request. Mirror listAfter and skip the query/cursor math: with
      // limitParam 0 the "extra row" branch below removes the only fetched row and then calls
      // getFirst() on an empty list, throwing IndexOutOfBounds (HTTP 500) on reverse count
      // requests.
      return getResultList(new ArrayList<>(), null, null, total);
    }

    // Reverse scrolling - Get one extra result used for computing before cursor
    Map<String, String> cursorMap = parseCursorMap(RestUtil.decodeCursor(before));
    String beforeName = cursorSortKey(cursorMap);
    String beforeId = cursorMap.get("id");
    List<String> jsons = dao.listBefore(filter, limitParam + 1, beforeName, beforeId);

    List<T> entities = JsonUtils.readObjects(jsons, entityClass);
    setFieldsInBulk(fields, entities, filter);
    entities.forEach(entity -> withHref(uriInfo, entity));

    String beforeCursor = null;
    String afterCursor;
    if (entities.size()
        > limitParam) { // If extra result exists, then previous page exists - return before cursor
      entities.remove(0);
      beforeCursor = getCursorValue(entities.getFirst(), filter);
    }
    // entities can be empty when the caller holds a valid before-cursor but all earlier rows were
    // deleted concurrently, so the page is empty. Echo the caller's cursor as afterCursor rather
    // than null: a null after reads as end-of-pagination and dead-ends forward navigation, whereas
    // echoing lets the caller page forward to rows that still exist. Also guards getLast() (500).
    afterCursor = entities.isEmpty() ? before : getCursorValue(entities.getLast(), filter);
    return getResultList(entities, beforeCursor, afterCursor, total);
  }

  /**
   * This method returns the cursor value for pagination.
   * By default, it uses the entity's name. However, in cases where the name can be the same for different entities,
   * it is recommended to override this method to use the (name,id) key  instead.
   * The id is always unique, which helps to avoid pagination issues caused by duplicate names and have unique ordering.
   */
  public String getCursorValue(T entity) {
    return getCursorValue(entity.getName(), String.valueOf(entity.getId()));
  }

  /**
   * The cursor has to be built from the same key the listing is ordered by, so a repository whose
   * order depends on the request — a caller-chosen sort field, say — needs the filter to know
   * which key that is. Overriding this instead of {@link #getCursorValue(EntityInterface)} keeps
   * that choice available; the default ignores the filter, which is correct for every repository
   * with a single fixed order.
   */
  public String getCursorValue(T entity, ListFilter filter) {
    return filter != null && filter.isDisplayNameSort()
        ? getDisplayNameCursorValue(entity)
        : getCursorValue(entity);
  }

  /**
   * The label the sort key is built from - the display name stripped of spaces, or the name when
   * nothing is left. It strips exactly what SQL TRIM does (spaces only), so a display name of only
   * spaces resolves to the name here as it does in the key on both engines. The database
   * lower-cases and truncates it the same way it builds the key, so Java never mirrors that.
   */
  private String getDisplayNameCursorValue(T entity) {
    String trimmedDisplayName = StringUtils.strip(entity.getDisplayName(), " ");
    String label = nullOrEmpty(trimmedDisplayName) ? entity.getName() : trimmedDisplayName;
    return JsonUtils.pojoToJson(
        Map.of(DISPLAY_NAME_CURSOR_KEY, label, "id", String.valueOf(entity.getId())));
  }

  /**
   * The sort key a cursor resumes from. A display-name cursor carries the label raw under its own
   * key: a display name has no character pattern, so it may hold a line break that {@link
   * FullyQualifiedName#unquoteName} rejects. A name cursor is read back through unquoteName.
   */
  private static String cursorSortKey(Map<String, String> cursorMap) {
    return cursorMap.containsKey(DISPLAY_NAME_CURSOR_KEY)
        ? cursorMap.get(DISPLAY_NAME_CURSOR_KEY)
        : FullyQualifiedName.unquoteName(cursorMap.get("name"));
  }

  protected String getCursorValue(String name, String id) {
    Map<String, String> cursorMap = Map.of("name", name, "id", id);
    return JsonUtils.pojoToJson(cursorMap);
  }

  public String getCursorAtOffset(ListFilter filter, int offset) {
    EntityDAO.CursorRow row = dao.getCursorAtOffset(filter, offset);
    if (row == null) {
      LOG.debug(
          "getCursorAtOffset for {} at offset {} returned empty (filter condition={})",
          entityType,
          offset,
          filter.getCondition(dao.getTableName()));
      return null;
    }
    return toCursor(row);
  }

  /**
   * The cursors {@link #getCursorAtOffset} returns for each of {@code offsets}, read in one forward
   * keyset pass rather than one scan from the first row per offset. Each step reads only the key at
   * the next offset, so no entity document is loaded however far apart the offsets are; loading
   * them made a reindex of a large table catalog run out of heap before it indexed anything.
   * Offsets past the last row have no entry.
   */
  public Map<Integer, String> getCursorsAtOffsets(ListFilter filter, Collection<Integer> offsets) {
    Map<Integer, String> cursors = new HashMap<>();
    Iterator<Integer> ascending = offsets.stream().sorted().distinct().iterator();
    EntityDAO.CursorRow previous = new EntityDAO.CursorRow("", "");
    int nextOffset = 0;
    while (previous != null && ascending.hasNext()) {
      final int offset = ascending.next();
      previous = dao.getCursorAfter(filter, previous.name(), previous.id(), offset - nextOffset);
      if (previous != null) {
        cursors.put(offset, toCursor(previous));
      }
      nextOffset = offset + 1;
    }
    return Map.copyOf(cursors);
  }

  private String toCursor(EntityDAO.CursorRow row) {
    return RestUtil.encodeCursor(getCursorValue(row.name(), row.id()));
  }

  public final T getVersion(UUID id, String version) {
    Double requestedVersion = Double.parseDouble(version);
    String extension = EntityUtil.getVersionExtension(entityType, requestedVersion);

    // Get previous version from version history
    String json = daoCollection.entityExtensionDAO().getExtension(id, extension);
    if (json != null) {
      return JsonUtils.readValue(withoutFieldsHiddenFromHistory(json), entityClass);
    }
    // If requested the latest version, return it from current version of the entity
    T entity = setFieldsInternal(find(id, ALL), putFields);
    if (entity.getVersion().equals(requestedVersion)) {
      return withoutFieldsHiddenFromHistory(entity);
    }
    throw EntityNotFoundException.byMessage(
        CatalogExceptionMessage.entityVersionNotFound(entityType, id, requestedVersion));
  }

  public final EntityHistoryWithOffset listVersionsWithOffset(UUID id, int limit, int offset) {
    T latest = setFieldsInternal(find(id, ALL), putFields);
    setInheritedFields(latest, putFields);
    String extensionPrefix = EntityUtil.getVersionExtensionPrefix(entityType);
    List<ExtensionRecord> records =
        daoCollection
            .entityExtensionDAO()
            .getExtensionsWithOffset(id, extensionPrefix, limit, offset);
    List<EntityVersionPair> oldVersions = new ArrayList<>();
    records.forEach(r -> oldVersions.add(new EntityVersionPair(r)));
    oldVersions.sort(EntityUtil.compareVersion.reversed());

    final List<Object> versions = new ArrayList<>();

    if (offset == 0) {
      versions.add(withoutFieldsHiddenFromHistory(JsonUtils.pojoToJson(latest)));
    }

    oldVersions.forEach(
        version -> versions.add(withoutFieldsHiddenFromHistory(version.getEntityJson())));
    return new EntityHistoryWithOffset(
        new EntityHistory().withEntityType(entityType).withVersions(versions), offset + limit);
  }

  public final ResultList<T> listWithOffset(
      ListWithOffsetFunction<ListFilter, Integer, Integer, List<String>> callable,
      Function<ListFilter, Integer> countCallable,
      ListFilter filter,
      Integer limitParam,
      String offset,
      boolean skipErrors,
      Fields fields,
      UriInfo uriInfo) {
    List<T> entities = new ArrayList<>();
    List<EntityError> errors = new ArrayList<>();

    Integer total = countCallable.apply(filter);

    int offsetInt = getOffset(offset);
    String afterOffset = getAfterOffset(offsetInt, limitParam, total);
    String beforeOffset = getBeforeOffset(offsetInt, limitParam);
    if (limitParam > 0) {
      List<String> jsons = callable.apply(filter, limitParam, offsetInt);
      Iterator<Either<T, EntityError>> iterator = serializeJsons(jsons, fields, uriInfo, filter);
      while (iterator.hasNext()) {
        Either<T, EntityError> either = iterator.next();
        if (either.right().isPresent()) {
          if (!skipErrors) {
            throw new RuntimeException(either.right().get().getMessage());
          } else {
            errors.add(either.right().get());
            // Only log non-"entity not found" errors at error level
            if (!isEntityNotFoundError(either.right().get())) {
              LOG.error("[List] Failed for Entity : {}", either.right().get());
            } else {
              LOG.debug("[List] Stale reference detected: {}", either.right().get().getMessage());
            }
          }
        } else {
          entities.add(either.left().get());
        }
      }
      return getResultList(entities, errors, beforeOffset, afterOffset, total);
    } else {
      return getResultList(entities, errors, null, null, total);
    }
  }

  public final EntityHistory listVersions(UUID id) {
    T latest = setFieldsInternal(find(id, ALL), putFields);
    setInheritedFields(latest, putFields);
    String extensionPrefix = EntityUtil.getVersionExtensionPrefix(entityType);
    List<ExtensionRecord> records =
        daoCollection.entityExtensionDAO().getExtensions(id, extensionPrefix);
    List<EntityVersionPair> oldVersions = new ArrayList<>();
    records.forEach(r -> oldVersions.add(new EntityVersionPair(r)));
    oldVersions.sort(EntityUtil.compareVersion.reversed());

    final List<Object> allVersions = new ArrayList<>();
    allVersions.add(withoutFieldsHiddenFromHistory(JsonUtils.pojoToJson(latest)));
    oldVersions.forEach(
        version -> allVersions.add(withoutFieldsHiddenFromHistory(version.getEntityJson())));
    return new EntityHistory().withEntityType(entityType).withVersions(allVersions);
  }

  private int getVersionCountCached(String tableName, long startTs, long endTs, String entityType) {
    String cacheKey = String.format("%s:%d:%d:%s", tableName, startTs, endTs, entityType);
    try {
      return COUNT_CACHE.get(
          cacheKey,
          () ->
              daoCollection
                  .entityExtensionDAO()
                  .getEntityHistoryByTimestampRangeCount(tableName, startTs, endTs, entityType));
    } catch (ExecutionException e) {
      throw new RuntimeException("Failed to get version count from cache", e);
    }
  }

  private static final Pattern HISTORY_CURSOR =
      Pattern.compile(
          "\\d{1,19}:\\p{XDigit}{8}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{12}");
  private static final String HISTORY_SORT_NEWEST_FIRST = "DESC";
  private static final String HISTORY_SORT_OLDEST_FIRST = "ASC";
  private static final String HISTORY_OLDER_THAN_CURSOR =
      "AND (updatedAt < :cursorUpdatedAt OR (updatedAt = :cursorUpdatedAt AND id < :cursorId))";
  private static final String HISTORY_NEWER_THAN_CURSOR =
      "AND (updatedAt > :cursorUpdatedAt OR (updatedAt = :cursorUpdatedAt AND id > :cursorId))";

  /**
   * One keyset window of {@link #listEntityHistoryByTimestamp}, expressed as the SQL fragments and
   * bind values that the paginated history query needs.
   *
   * <p>Backward paging ({@code before}) selects rows newer than the cursor, so it must scan
   * ascending: only then is the page the LIMIT keeps the one adjacent to the cursor. Those rows are
   * reversed afterwards so that every page reaches the caller newest-first.
   */
  private record HistoryPage(
      String cursorCondition, String sortOrder, Long cursorUpdatedAt, String cursorId) {

    static HistoryPage of(String afterCursor, String beforeCursor) {
      if (beforeCursor != null) {
        return keyset(HISTORY_NEWER_THAN_CURSOR, HISTORY_SORT_OLDEST_FIRST, beforeCursor);
      }
      if (afterCursor != null) {
        return keyset(HISTORY_OLDER_THAN_CURSOR, HISTORY_SORT_NEWEST_FIRST, afterCursor);
      }
      return new HistoryPage("", HISTORY_SORT_NEWEST_FIRST, null, null);
    }

    private static HistoryPage keyset(String condition, String sortOrder, String cursor) {
      String[] parts = decodeAndValidateCursor(cursor).split(":");
      return new HistoryPage(condition, sortOrder, Long.parseLong(parts[0]), parts[1]);
    }

    boolean isBackward() {
      return HISTORY_SORT_OLDEST_FIRST.equals(sortOrder);
    }

    boolean isFirstPage() {
      return cursorUpdatedAt == null;
    }
  }

  public final ResultList<T> listEntityHistoryByTimestamp(
      long startTs, long endTs, String afterCursor, String beforeCursor, int limit) {
    String tableName = dao.getTableName();
    int fetchLimit = limit + 1;
    HistoryPage page = HistoryPage.of(afterCursor, beforeCursor);

    List<String> jsons =
        daoCollection
            .entityExtensionDAO()
            .getEntityHistoryByTimestampRange(
                tableName,
                startTs,
                endTs,
                page.cursorCondition(),
                page.sortOrder(),
                entityType,
                page.cursorUpdatedAt(),
                page.cursorId(),
                fetchLimit);

    List<T> pageRows = new ArrayList<>(JsonUtils.readObjects(jsons, getEntityClass()));
    boolean hasMoreInCurrentDirection = pageRows.size() > limit;
    if (hasMoreInCurrentDirection) {
      pageRows = new ArrayList<>(pageRows.subList(0, limit));
    }
    if (page.isBackward()) {
      Collections.reverse(pageRows);
    }
    // Cursors describe the rows the SQL page held, not the rows that survive hydration. Hydration
    // drops an entity that was hard-deleted mid-request, and a cursor taken from the survivors
    // would re-read those dropped rows on the next page -- or, when none survive, end the walk
    // before its last page.
    String firstCursor = pageRows.isEmpty() ? null : historyCursor(pageRows.getFirst());
    String lastCursor = pageRows.isEmpty() ? null : historyCursor(pageRows.getLast());
    List<T> entities =
        hydrateHistoryPage(pageRows).stream().map(this::withoutFieldsHiddenFromHistory).toList();

    int total = getVersionCountCached(tableName, startTs, endTs, entityType);
    return historyPageResult(
        entities, page, hasMoreInCurrentDirection, total, firstCursor, lastCursor);
  }

  private String historyCursor(T entity) {
    return entity.getUpdatedAt() + ":" + entity.getId().toString();
  }

  /**
   * Hydrate a history page, tolerating an entity hard-deleted between the version query (which
   * takes no lock) and this call. {@link #setFieldsInBulk} resolves live relationships for the
   * whole page in one go, so one vanished entity throws and takes every other row down with it:
   * the reader gets a 404 for a window it never asked about. Retrying row by row keeps the page
   * and drops only what actually vanished.
   */
  private List<T> hydrateHistoryPage(List<T> entities) {
    try {
      hydrateHistoryRows(entities);
      return entities;
    } catch (EntityNotFoundException e) {
      return hydrateHistoryRowByRow(entities);
    }
  }

  private void hydrateHistoryRows(List<T> entities) {
    setFieldsInBulk(putFields, entities);
    hydrateHistoryEntities(entities);
  }

  private List<T> hydrateHistoryRowByRow(List<T> entities) {
    List<T> hydrated = new ArrayList<>(entities.size());
    for (T entity : entities) {
      try {
        hydrateHistoryRows(new ArrayList<>(List.of(entity)));
        hydrated.add(entity);
      } catch (EntityNotFoundException e) {
        LOG.debug(
            "Dropping {} {} from history page, deleted mid-request: {}",
            entityType,
            entity.getId(),
            e.getMessage());
      }
    }
    return hydrated;
  }

  private ResultList<T> historyPageResult(
      List<T> entities,
      HistoryPage page,
      boolean hasMoreInCurrentDirection,
      int total,
      String firstCursor,
      String lastCursor) {
    if (firstCursor == null) {
      return getResultList(entities, null, null, total);
    }
    boolean hasNewerVersions = page.isBackward() ? hasMoreInCurrentDirection : !page.isFirstPage();
    boolean hasOlderVersions = page.isBackward() || hasMoreInCurrentDirection;
    return getResultList(
        entities,
        hasNewerVersions ? firstCursor : null,
        hasOlderVersions ? lastCursor : null,
        total);
  }

  /**
   * Hook called after {@link #setFieldsInBulk} for entities returned from {@link
   * #listEntityHistoryByTimestamp(long, long, String, String, int)}.
   *
   * <p>Subclasses may override to perform additional, entity-specific hydration of history
   * snapshots without overriding the core field-population logic in {@code setFieldsInBulk}.
   */
  protected void hydrateHistoryEntities(List<T> entities) {
    // No additional hydration by default.
  }

  static String decodeAndValidateCursor(String cursor) {
    String decodedCursor = RestUtil.decodeCursor(cursor);
    if (decodedCursor == null || !HISTORY_CURSOR.matcher(decodedCursor).matches()) {
      throw new BadCursorException(INVALID_CURSOR);
    }
    return decodedCursor;
  }

  /** Returns newly created entities, skipping conflicts and rejecting validation errors. */
  public final List<T> createMany(UriInfo uriInfo, List<T> entities) {
    final BulkCreateResult result =
        new BulkEntityCreator<>(
                this, this::createManyEntities, BulkCreateConflictPolicy.SKIP, false)
            .create(entities, Function.identity());
    return result.getResults().stream()
        .filter(item -> item.getStatus() == BulkCreateItemResult.Status.CREATED)
        .map(item -> entities.get(item.getIndex()))
        .toList();
  }

  /** Applies the conflict policy per input; valid non-conflicting inputs continue. */
  public final <C> BulkCreateResult createMany(
      List<C> requests, Function<C, T> mapper, BulkCreateConflictPolicy onConflict) {
    return new BulkEntityCreator<>(this, this::createManyEntities, onConflict, true)
        .create(requests, mapper);
  }

  public final T create(UriInfo uriInfo, T entity) {
    entity = withHref(uriInfo, createInternal(entity));
    return entity;
  }

  public final T create(UriInfo uriInfo, T entity, String updatedBy, String impersonatedBy) {
    entity = withHref(uriInfo, createInternal(entity, updatedBy, impersonatedBy));
    return entity;
  }

  public final T createInternal(T entity) {
    return createInternal(entity, null, ImpersonationContext.getImpersonatedBy());
  }

  private T createInternal(T entity, String updatedBy, String impersonatedBy) {
    // Check if parent entity is being deleted
    if (lockManager != null) {
      try {
        lockManager.checkModificationAllowed(entity);
      } catch (EntityLockedException e) {
        LOG.warn("Entity creation blocked due to parent deletion: {}", e.getMessage());
        throw e;
      }
    }

    try (var ignored = phase("createPrepareInternal")) {
      prepareInternal(entity, false);
    }

    // Set updatedBy and impersonatedBy after prepare but before storing
    if (updatedBy != null) {
      entity.setUpdatedBy(updatedBy);
    }
    // Always set impersonatedBy to clear it when null (regular user operations)
    entity.setImpersonatedBy(impersonatedBy);
    authorizeUserWrite(
        null, entity, ChangeActor.recorded(entity.getUpdatedBy(), impersonatedBy), null);

    return createNewEntity(entity);
  }

  public final void prepareInternal(T entity, boolean update) {
    validateTags(entity);
    entity.setLifeCycle(LifeCycles.withoutPlaceholderTimestamps(entity.getLifeCycle()));
    prepare(entity, update);
    setFullyQualifiedName(entity);
    validateExtension(entity, update);
    if (!update) {
      // Only on create: on PATCH the incoming entity carries the *stored* certification even when
      // the patch never touched it, so validating there would start rejecting unrelated edits to
      // every already-certified entity the moment an admin changes allowedClassification.
      prepareCertification(entity);
    }
    // Domain is already validated
  }

  /**
   * Stamp who created the entity and when, derived from updatedAt/updatedBy so a freshly created
   * entity satisfies createdAt == updatedAt and createdBy == updatedBy.
   *
   * <p>This is called from {@link #createNewEntity(Object)} rather than from prepare: {@link
   * #createOrUpdate} creates a missing entity through createNewEntity without a prepare pass, so a
   * prepare-time hook would skip every entity created that way. createNewEntity is the one funnel
   * all create paths share, and by then the late updatedBy override in {@code createInternal} has
   * already been applied.
   *
   * <p>Entities whose schema does not declare these fields fall through to the no-op
   * EntityInterface defaults.
   */
  private void setCreationAudit(T entity) {
    if (!(entity instanceof CreationAudited audited)) {
      return;
    }
    if (audited.getCreatedAt() == null) {
      audited.setCreatedAt(
          entity.getUpdatedAt() != null ? entity.getUpdatedAt() : System.currentTimeMillis());
    }
    if (nullOrEmpty(audited.getCreatedBy())) {
      audited.setCreatedBy(entity.getUpdatedBy());
    }
  }

  /**
   * Creation audit is immutable. Carrying it from the stored entity onto the incoming one before any
   * diffing means a PUT that omits it or a PATCH that rewrites it cannot move it, and no change is
   * ever recorded against it.
   */
  private void carryCreationAudit(T original, T updated) {
    if (original instanceof CreationAudited stored && updated instanceof CreationAudited incoming) {
      incoming.setCreatedAt(stored.getCreatedAt());
      incoming.setCreatedBy(stored.getCreatedBy());
    }
  }

  public final void storeRelationshipsInternal(T entity) {
    storeOwners(entity, entity.getOwners());
    applyTags(entity);
    storeDomains(entity, entity.getDomains());
    storeDataProducts(entity, entity.getDataProducts());
    storeReviewers(entity, entity.getReviewers());
    applyCertification(entity);
    storeRelationships(entity);
  }

  public final void storeRelationshipsInternal(List<T> entities) {
    if (entities.isEmpty()) {
      return;
    }

    // Batched operations - reduces DB calls from N*5 to ~5 per relationship type
    storeOwners(entities);
    storeDomains(entities);
    storeReviewers(entities);
    storeDataProducts(entities);
    applyTagsToEntities(entities);
    applyCertificationBatch(entities);

    // Repository-specific relationship writes can still batch here.
    storeEntitySpecificRelationshipsForMany(entities);
  }

  protected void storeEntitySpecificRelationshipsForMany(List<T> entities) {
    entities.forEach(this::storeRelationships);
  }

  protected final void bulkInsertRelationships(
      List<CollectionDAO.EntityRelationshipObject> relationships) {
    if (!nullOrEmpty(relationships)) {
      // Keep insert order deterministic to reduce deadlock probability under concurrent writes.
      List<CollectionDAO.EntityRelationshipObject> orderedRelationships =
          new ArrayList<>(relationships);
      orderedRelationships.sort(
          Comparator.comparing(
                  CollectionDAO.EntityRelationshipObject::getFromId,
                  Comparator.nullsLast(String::compareTo))
              .thenComparing(
                  CollectionDAO.EntityRelationshipObject::getToId,
                  Comparator.nullsLast(String::compareTo))
              .thenComparingInt(CollectionDAO.EntityRelationshipObject::getRelation)
              .thenComparing(
                  CollectionDAO.EntityRelationshipObject::getFromEntity,
                  Comparator.nullsLast(String::compareTo))
              .thenComparing(
                  CollectionDAO.EntityRelationshipObject::getToEntity,
                  Comparator.nullsLast(String::compareTo)));
      daoCollection.relationshipDAO().bulkInsertTo(orderedRelationships);
    }
  }

  protected final CollectionDAO.EntityRelationshipObject newRelationship(
      UUID fromId, UUID toId, String fromEntity, String toEntity, Relationship relationship) {
    return CollectionDAO.EntityRelationshipObject.builder()
        .fromId(fromId.toString())
        .toId(toId.toString())
        .fromEntity(fromEntity)
        .toEntity(toEntity)
        .relation(relationship.ordinal())
        .build();
  }

  @Transaction
  protected void storeOwners(List<T> entities) {
    if (!supportsOwners) {
      return;
    }

    List<CollectionDAO.EntityRelationshipObject> allRelationships = new ArrayList<>();
    for (T entity : entities) {
      if (!nullOrEmpty(entity.getOwners())) {
        for (EntityReference owner : entity.getOwners()) {
          allRelationships.add(
              CollectionDAO.EntityRelationshipObject.builder()
                  .fromId(owner.getId().toString())
                  .toId(entity.getId().toString())
                  .fromEntity(owner.getType())
                  .toEntity(entityType)
                  .relation(Relationship.OWNS.ordinal())
                  .build());
        }
      }
    }
    if (!allRelationships.isEmpty()) {
      bulkInsertRelationships(allRelationships);
    }
  }

  @Transaction
  protected void storeDomains(List<T> entities) {
    if (!supportsDomains) {
      return;
    }

    List<CollectionDAO.EntityRelationshipObject> allRelationships = new ArrayList<>();
    for (T entity : entities) {
      if (!nullOrEmpty(entity.getDomains())) {
        validateDomainsByRef(entity.getDomains());
        for (EntityReference domain : entity.getDomains()) {
          allRelationships.add(
              CollectionDAO.EntityRelationshipObject.builder()
                  .fromId(domain.getId().toString())
                  .toId(entity.getId().toString())
                  .fromEntity(DOMAIN)
                  .toEntity(entityType)
                  .relation(Relationship.HAS.ordinal())
                  .build());
        }
      }
    }
    if (!allRelationships.isEmpty()) {
      bulkInsertRelationships(allRelationships);
    }
  }

  @Transaction
  protected void storeReviewers(List<T> entities) {
    if (!supportsReviewers) {
      return;
    }

    List<CollectionDAO.EntityRelationshipObject> allRelationships = new ArrayList<>();
    for (T entity : entities) {
      if (!nullOrEmpty(entity.getReviewers())) {
        for (EntityReference reviewer : entity.getReviewers()) {
          allRelationships.add(
              CollectionDAO.EntityRelationshipObject.builder()
                  .fromId(reviewer.getId().toString())
                  .toId(entity.getId().toString())
                  .fromEntity(reviewer.getType())
                  .toEntity(entityType)
                  .relation(Relationship.REVIEWS.ordinal())
                  .build());
        }
      }
    }
    if (!allRelationships.isEmpty()) {
      bulkInsertRelationships(allRelationships);
    }
  }

  @Transaction
  protected void storeDataProducts(List<T> entities) {
    if (!supportsDataProducts) {
      return;
    }

    List<CollectionDAO.EntityRelationshipObject> allRelationships = new ArrayList<>();
    for (T entity : entities) {
      if (!nullOrEmpty(entity.getDataProducts())) {
        for (EntityReference dataProduct : entity.getDataProducts()) {
          allRelationships.add(
              CollectionDAO.EntityRelationshipObject.builder()
                  .fromId(dataProduct.getId().toString())
                  .toId(entity.getId().toString())
                  .fromEntity(DATA_PRODUCT)
                  .toEntity(entityType)
                  .relation(Relationship.HAS.ordinal())
                  .build());
        }
      }
    }
    if (!allRelationships.isEmpty()) {
      lockDataProducts(
          entities.stream()
              .flatMap(entity -> listOrEmpty(entity.getDataProducts()).stream())
              .toList());
      bulkInsertRelationships(allRelationships);
    }
  }

  @Transaction
  protected void applyTagsToEntities(List<T> entities) {
    if (!supportsTags) {
      return;
    }
    Map<String, List<TagLabel>> tagsByTarget = new LinkedHashMap<>();
    for (T entity : entities) {
      List<TagLabel> nonDerivedTags =
          listOrEmpty(entity.getTags()).stream()
              .filter(t -> !TagLabelUtil.isSystemGenerated(t))
              .toList();
      if (nonDerivedTags.isEmpty()) {
        continue;
      }
      tagsByTarget
          .computeIfAbsent(entity.getFullyQualifiedName(), ignored -> new ArrayList<>())
          .addAll(nonDerivedTags);
    }

    if (tagsByTarget.isEmpty()) {
      return;
    }

    daoCollection.tagUsageDAO().applyTagsBatchMultiTarget(tagsByTarget);
  }

  public final T setFieldsInternal(T entity, Fields fields) {
    return setFieldsInternal(entity, fields, NON_DELETED);
  }

  public final T setFieldsInternal(T entity, Fields fields, Include include) {
    return setFieldsInternal(entity, fields, RelationIncludes.fromInclude(include));
  }

  public final T setFieldsInternal(T entity, Fields fields, RelationIncludes relationIncludes) {
    entity.setOwners(
        fields.contains(FIELD_OWNERS)
            ? getOwners(entity, relationIncludes.getIncludeFor(FIELD_OWNERS))
            : entity.getOwners());
    entity.setTags(fields.contains(FIELD_TAGS) ? getTags(entity) : entity.getTags());
    entity.setCertification(
        fields.contains(FIELD_TAGS) || fields.contains(FIELD_CERTIFICATION)
            ? getCertification(entity)
            : null);
    entity.setExtension(
        fields.contains(FIELD_EXTENSION) ? getExtension(entity) : entity.getExtension());
    entity.setDomains(
        fields.contains(FIELD_DOMAINS)
            ? getDomains(entity, relationIncludes.getIncludeFor(FIELD_DOMAINS))
            : entity.getDomains());
    entity.setDataProducts(
        fields.contains(FIELD_DATA_PRODUCTS)
            ? getDataProducts(entity, relationIncludes.getIncludeFor(FIELD_DATA_PRODUCTS))
            : entity.getDataProducts());
    entity.setDataContract(
        fields.contains(FIELD_DATA_CONTRACT)
            ? getDataContract(entity, relationIncludes.getIncludeFor(FIELD_DATA_CONTRACT))
            : entity.getDataContract());
    entity.setFollowers(
        fields.contains(FIELD_FOLLOWERS)
            ? getFollowers(entity, relationIncludes.getIncludeFor(FIELD_FOLLOWERS))
            : entity.getFollowers());
    entity.setChildren(
        fields.contains(FIELD_CHILDREN)
            ? getChildren(entity, relationIncludes.getIncludeFor(FIELD_CHILDREN))
            : entity.getChildren());
    entity.setExperts(
        fields.contains(FIELD_EXPERTS)
            ? getExperts(entity, relationIncludes.getIncludeFor(FIELD_EXPERTS))
            : entity.getExperts());
    entity.setReviewers(
        fields.contains(FIELD_REVIEWERS)
            ? getReviewers(entity, relationIncludes.getIncludeFor(FIELD_REVIEWERS))
            : entity.getReviewers());
    entity.setVotes(fields.contains(FIELD_VOTES) ? getVotes(entity) : entity.getVotes());

    setFields(entity, fields, relationIncludes);
    refreshStoredParentReferences(entity);
    return entity;
  }

  /**
   * Invalidate cache entries for every descendant of {@code oldPrefix} in the given entity type's
   * DB table. Called by rename-cascade flows (e.g. DomainRepository.updateName) right before the
   * bulk {@code UPDATE ... WHERE fqnHash LIKE 'oldPrefix.%'} so downstream reads don't see the
   * stale (pre-rename) FQN on the children.
   *
   * <p>Publishes pub/sub for each descendant so peer OM instances drop their Guava entries too.
   *
   * <p>Returns the enumerated {@code (id, oldFqn)} pairs so the caller can pass them to {@link
   * #finishInvalidateCacheForRenameCascade} once the rename-related DB statements have run —
   * necessary because a reader landing in the window between this call and the bulk
   * {@code UPDATE} can repopulate the by-id cache with the still-visible pre-rename row, and
   * only a second invalidate pass after the DB statement can evict the poisoned entry.
   *
   * <p><b>Transactional scope:</b> the existing rename call sites invoke both passes inside the
   * same {@code @Transaction}-annotated updater, so the {@code finish} pass runs after the bulk
   * {@code UPDATE} statement(s) but <i>before</i> the surrounding transaction commits. That
   * closes the wide pre-update window (seconds, dominated by search-index walks) that CI
   * traced as the failure mode, but a residual race remains: a concurrent reader landing
   * between the {@code finish} pass and commit can still see the pre-rename row under
   * READ COMMITTED and repopulate the cache. The deferral scope evicts the same keys again after
   * the commit, yet a child read right after a parent's rename has still answered with its old FQN
   * for some milliseconds, on the PostgreSQL and Redis lane.
   *
   * @param entityType type name (e.g. {@code domain}, {@code dataProduct}, {@code tag})
   * @param oldPrefix fully qualified name prefix the rename is moving away from
   */
  public static List<EntityDAO.EntityIdFqnPair> invalidateCacheForRenameCascade(
      String entityType, String oldPrefix) {
    if (entityType == null || nullOrEmpty(oldPrefix)) {
      return Collections.emptyList();
    }
    EntityRepository<?> repo;
    try {
      repo = Entity.getEntityRepository(entityType);
    } catch (Exception e) {
      return Collections.emptyList();
    }
    if (repo == null || repo.getDao() == null) {
      return Collections.emptyList();
    }
    List<EntityDAO.EntityIdFqnPair> affected;
    try {
      affected = repo.getDao().listDescendantIdFqnByPrefix(oldPrefix);
    } catch (Exception e) {
      LOG.warn(
          "Failed to enumerate descendants for cache invalidation: type={} prefix={}",
          entityType,
          oldPrefix,
          e);
      return Collections.emptyList();
    }
    if (affected.isEmpty()) {
      return Collections.emptyList();
    }
    dropDescendantCacheEntries(entityType, affected);
    LOG.info(
        "Invalidated cache for {} descendants of rename cascade: type={} prefix={}",
        affected.size(),
        entityType,
        oldPrefix);
    return affected;
  }

  /**
   * Post-rename-write pair to {@link #invalidateCacheForRenameCascade}. Re-evicts the cached
   * forms of every descendant captured before the rename — by id and by the old FQN. Closes
   * the wide race window where a concurrent reader arriving in the seconds between the
   * pre-invalidate and the bulk rename {@code UPDATE} repopulates the by-id (or by-old-fqn)
   * cache with the still-visible pre-rename row and pins that staleness for the entity TTL.
   *
   * <p>Called inside the same transaction as the rename writes (see {@link
   * #invalidateCacheForRenameCascade} for the full transactional caveat); the millisecond
   * window between this pass and commit is still racy but is not the failure mode CI traced.
   *
   * <p>Safe to call with an empty or null list (no-op).
   */
  public static void finishInvalidateCacheForRenameCascade(
      String entityType, List<EntityDAO.EntityIdFqnPair> affected) {
    if (entityType == null || affected == null || affected.isEmpty()) {
      return;
    }
    dropDescendantCacheEntries(entityType, affected);
    LOG.debug(
        "Post-rename-write re-invalidated cache for {} descendants: type={}",
        affected.size(),
        entityType);
  }

  /**
   * A rename or move rewrites every descendant's FQN in the database without running their
   * updaters, so their search documents still carry the old FQN. Rebuild them from the renamed
   * rows once the transaction commits. Matching by the ids captured before the rewrite stays
   * boundary-safe, unlike a prefix rewrite over the raw FQN. If the rebuild fails, the retry is
   * filed under the renamed entity, whose retry re-indexes its contained descendants.
   */
  protected final void reindexRenamedDescendants(
      String descendantType, List<EntityDAO.EntityIdFqnPair> descendants, String newFqn) {
    if (nullOrEmpty(descendants)) {
      return;
    }
    List<EntityReference> references =
        descendants.stream()
            .map(descendant -> new EntityReference().withId(descendant.id).withType(descendantType))
            .toList();
    searchRepository.deferIfFlushScopeActive(
        () -> searchRepository.updateEntitiesByReference(references, Include.ALL),
        "reindexRenamedDescendants",
        null,
        newFqn,
        entityType);
  }

  private static void dropDescendantCacheEntries(
      String entityType, List<EntityDAO.EntityIdFqnPair> affected) {
    // Rename cascades run inside the rename flush transaction. Route each descendant through
    // invalidateCacheForEntity so the Guava-L1 eviction stays inline (cheap) while the Redis-L2
    // round trip is deferred to the drain that runs once the transaction commits or rolls back
    // when a flush scope is open — never issued
    // while the pooled connection is held. The previous per-row pub/sub reason label was
    // informational only (remote listeners evict L1 regardless), so the unified path is equivalent.
    for (EntityDAO.EntityIdFqnPair row : affected) {
      invalidateCacheForEntity(entityType, row.id, row.fqn);
    }
  }

  /**
   * When a cache-deferral scope is open on the calling thread, {@link #invalidateCacheForEntity}
   * records the Redis-L2 invalidation key here instead of issuing the (blocking, syncCommands)
   * Redis round trip inline. The flush opens a scope before its DB transaction so no Redis call
   * runs while a pooled connection is held — only the cheap local Guava-L1 invalidate stays inline
   * — then drains the de-duplicated keys once the transaction commits or rolls back, on the request
   * thread, preserving read-your-write. {@code null} means "no scope active" and the Redis-L2 work
   * runs inline.
   */
  private static final ThreadLocal<Map<CacheInvalidationKey, CacheInvalidationKey>>
      DEFERRED_CACHE_INVALIDATIONS = new ThreadLocal<>();

  /**
   * Set while a recursive hard delete is cascading through a subtree. Lets a child's {@code
   * postDelete} tell "the user asked to delete me" from "I am collateral of an ancestor's delete",
   * which decides whether a failure cleaning up external state may abort the whole tree.
   */
  private static final ThreadLocal<Boolean> IN_HARD_DELETE_CASCADE = new ThreadLocal<>();

  /** True when the current thread is inside {@link #bulkHardDeleteSubtreeChunk}'s cascade. */
  public static boolean isInHardDeleteCascade() {
    return Boolean.TRUE.equals(IN_HARD_DELETE_CASCADE.get());
  }

  /**
   * Set while a recursive hard delete cascades under a root that keeps some FQN-keyed rows under
   * its FQN because an entity it leaves in place holds them: another type's entity with the same
   * FQN, or one that nests under it. The root's prefix delete then misses its descendants' rows,
   * so each descendant removes its own.
   */
  private static final ThreadLocal<Boolean> CASCADE_ROOT_FQN_SHARED = new ThreadLocal<>();

  private boolean reliesOnCascadeRootFqnCleanup() {
    return descendantsCoveredByAncestorCascade
        && !Boolean.TRUE.equals(CASCADE_ROOT_FQN_SHARED.get());
  }

  /**
   * De-duplication key for a deferred Redis-L2 cache invalidation. Equality is on {@code
   * (entityType, id)} only so repeated relationship writes touching the same entity collapse to one
   * invalidation when the transaction ends; the {@code fqn} is carried along (best non-null wins) so
   * the by-name
   * Redis variant is evicted when any caller knew the FQN.
   */
  private static final class CacheInvalidationKey {
    private final String entityType;
    private final UUID id;
    private final String fqn;

    private CacheInvalidationKey(String entityType, UUID id, String fqn) {
      this.entityType = entityType;
      this.id = id;
      this.fqn = fqn;
    }

    private CachedEntityDao.EntityKey toEntityKey() {
      return new CachedEntityDao.EntityKey(entityType, id, fqn);
    }

    @Override
    public boolean equals(Object other) {
      boolean result = this == other;
      if (!result && other instanceof CacheInvalidationKey key) {
        result = entityType.equals(key.entityType) && id.equals(key.id);
      }
      return result;
    }

    @Override
    public int hashCode() {
      return Objects.hash(entityType, id);
    }
  }

  /**
   * Open a Redis-L2 cache-invalidation deferral scope on the current thread. While open, {@link
   * #invalidateCacheForEntity} records keys instead of issuing the blocking Redis round trip.
   * Returns {@code true} if this call opened the scope (caller owns draining/closing it), {@code
   * false} if a scope was already open (nested call — the outer owner stays responsible). Pair a
   * {@code true} result with {@link #drainCacheInvalidations()} once the transaction ends, whether
   * it committed or rolled back.
   */
  static boolean beginCacheInvalidationDeferral() {
    boolean opened = DEFERRED_CACHE_INVALIDATIONS.get() == null;
    if (opened) {
      DEFERRED_CACHE_INVALIDATIONS.set(new LinkedHashMap<>());
    }
    return opened;
  }

  /** Run every de-duplicated Redis-L2 invalidation captured since the scope opened, then close it. */
  static void drainCacheInvalidations() {
    Map<CacheInvalidationKey, CacheInvalidationKey> deferred = DEFERRED_CACHE_INVALIDATIONS.get();
    DEFERRED_CACHE_INVALIDATIONS.remove();
    if (deferred != null) {
      evictTransactionWrites(List.copyOf(deferred.values()));
    }
  }

  /**
   * Eviction of everything the transaction wrote, once it has committed or rolled back. The entity
   * keys leave Redis in one DEL: evicted one entity at a time, a restored database read fresh while
   * its schemas still served their soft-deleted copies. The write epochs move before that DEL so a
   * loader holding the pre-commit row cannot write it back afterwards, and L1 is evicted after it
   * because a reader in the window re-populated L1 from the stale Redis entry. They move again
   * before the L1 eviction: a reader that took its epoch after the first move and fetched the stale
   * entry before the DEL would otherwise pass its re-check after putting that entry into L1. The
   * repair is re-armed once the transaction ends: the one armed inside it may already have fired.
   */
  private static void evictTransactionWrites(List<CacheInvalidationKey> writes) {
    writes.forEach(write -> bumpWriteEpoch(write.entityType, write.id, write.fqn));
    evictRedisEntityKeys(writes.stream().map(CacheInvalidationKey::toEntityKey).toList());
    for (CacheInvalidationKey write : writes) {
      bumpWriteEpoch(write.entityType, write.id, write.fqn);
      evictLocalCopies(write.entityType, write.id, write.fqn);
      invalidateDerivedRedisL2(write.entityType, write.id, write.fqn);
      publishRefChange(write.entityType, write.id, write.fqn);
      EntityCacheRepair.scheduleRepair(write.entityType, write.id, write.fqn, null);
    }
  }

  /**
   * Close the scope without evicting its keys. Only tests reset a scope this way: a transaction that
   * fails still evicts the keys its writes recorded, see
   * ADR:2026-10-19-a-rolled-back-transaction-evicts-the-cache-keys-it-wrote.
   */
  @VisibleForTesting
  static void clearCacheInvalidations() {
    DEFERRED_CACHE_INVALIDATIONS.remove();
  }

  /**
   * Full local + cross-instance cache eviction for a single entity. Used by code paths that
   * update a referring entity indirectly (e.g. data-product domain change updates the linked
   * tables; a tag delete affects policies that embed it). Does the same work as
   * {@link #invalidateCache(EntityInterface)} but doesn't require the full entity POJO — the
   * {@code (type, id, fqn)} triple is enough to drop every cached variant.
   *
   * <p>The Guava-L1 eviction always runs inline (local, cheap). The Redis-L2 portion (base/by-name
   * hash, relationship, bundle, lineage, pub/sub) issues a blocking {@code syncCommands} round
   * trip, so when a deferral scope is active (a flush is holding a pooled DB connection) it is
   * recorded and replayed on the request thread once the transaction commits or rolls back instead
   * — never inside the handle.
   */
  public static void invalidateCacheForEntity(String entityType, UUID id, String fqn) {
    if (entityType == null || id == null) {
      return;
    }
    bumpWriteEpoch(entityType, id, fqn);
    InheritanceParentCache.invalidate(entityType, id);
    // Guava L1 always cleared inline — local map eviction, not a network round trip.
    CACHE_WITH_ID.invalidate(new ImmutablePair<>(entityType, id));
    EntityCacheRepair.scheduleRepair(entityType, id, fqn, null);
    if (fqn != null) {
      CACHE_WITH_NAME.invalidate(cacheNameKey(entityType, fqn));
    }
    // deferOrInvalidateRedisL2 skips every Redis op for entity types that are never cached.
    // Bot/domain/data-product deletes cascade through many addRelationship/deleteRelationship
    // calls; without that short-circuit each cascade pays for a pub/sub publish + multiple DELs
    // that touch keys we never wrote — under heavy parallel load that pushes test budgets like
    // TaskResourceIT.testDeletingBotCreatorCleansUpOpenSuggestionTasks past their 30 s window.
    deferOrInvalidateRedisL2(entityType, id, fqn);
  }

  /**
   * Evicts the cached reads of the assets {@code ownerId} owns. They hold the owners without the
   * deleted ones, so they go stale when the owner is deleted or restored, although no row of the
   * asset changes. Without the shared cache, owners are read from the database each time.
   */
  protected final void evictOwnedAssets(UUID ownerId) {
    prepareOwnedAssetsEviction(List.of(ownerId)).run();
  }

  /**
   * {@link #evictOwnedAssets} for a hard delete: finds the assets now, while the ownership rows
   * still name them, and evicts them when the returned action runs, once those rows are gone.
   */
  protected final Runnable prepareOwnedAssetsEviction(List<UUID> ownerIds) {
    List<CoreRelationshipDAOs.EntityRelationshipRecord> assets =
        CacheBundle.getCachedRelationshipDao() == null
            ? List.of()
            : ownerIds.stream().flatMap(ownerId -> ownedAssets(ownerId).stream()).toList();
    return () ->
        assets.forEach(asset -> invalidateCacheForEntity(asset.getType(), asset.getId(), null));
  }

  private List<CoreRelationshipDAOs.EntityRelationshipRecord> ownedAssets(UUID ownerId) {
    return daoCollection.relationshipDAO().findTo(ownerId, entityType, Relationship.OWNS.ordinal());
  }

  /**
   * Call after a direct {@code tag_usage} write commits. Bulk tag and glossary operations bypass
   * {@code EntityUpdater}, so they must evict the asset before reindexing; column writes pass the
   * parent table reference.
   */
  protected static void invalidateCacheAfterTagMutation(EntityReference entityReference) {
    String type = entityReference.getType();
    UUID id = entityReference.getId();
    String fqn = entityReference.getFullyQualifiedName();
    RequestEntityCache.invalidate(type, id, fqn);
    invalidateCacheForEntity(type, id, fqn);
  }

  /**
   * Removes a deleted tag or glossary term from every asset that carries it. The tag_usage rows go
   * before the cache eviction: a read between an eviction and the delete caches the label again, and
   * once the delayed repair eviction has passed nothing evicts it. Search still carries the label
   * here, since deleteFromSearch runs after postDelete, so the eviction still finds the assets
   * (ADR:2026-12-20-a-deleted-label-leaves-tag-usage-before-its-assets-are-evicted).
   */
  protected void removeDeletedLabelFromAssets(TagLabel.TagSource source, String tagFqn) {
    daoCollection.tagUsageDAO().deleteTagLabels(source.ordinal(), tagFqn);
    invalidateCacheForTaggedEntities(tagFqn);
  }

  private static void recordCacheInvalidation(
      Map<CacheInvalidationKey, CacheInvalidationKey> deferred,
      String entityType,
      UUID id,
      String fqn) {
    CacheInvalidationKey key = new CacheInvalidationKey(entityType, id, fqn);
    CacheInvalidationKey existing = deferred.putIfAbsent(key, key);
    if (existing != null && existing.fqn == null && fqn != null) {
      deferred.put(key, key);
    }
  }

  static void invalidateRedisL2ForEntity(String entityType, UUID id, String fqn) {
    evictRedisEntityKeys(List.of(new CachedEntityDao.EntityKey(entityType, id, fqn)));
    invalidateDerivedRedisL2(entityType, id, fqn);
    publishRefChange(entityType, id, fqn);
  }

  private static void evictRedisEntityKeys(List<CachedEntityDao.EntityKey> entities) {
    var cachedEntityDao = CacheBundle.getCachedEntityDao();
    if (cachedEntityDao != null) {
      cachedEntityDao.invalidateEntities(entities);
    }
  }

  /** The Redis caches built from the entity: its relationships, read bundle, lineage and tags. */
  private static void invalidateDerivedRedisL2(String entityType, UUID id, String fqn) {
    var cachedRelationshipDao = CacheBundle.getCachedRelationshipDao();
    if (cachedRelationshipDao != null) {
      cachedRelationshipDao.invalidateOwners(entityType, id);
      cachedRelationshipDao.invalidateDomains(entityType, id);
      cachedRelationshipDao.invalidateContainer(entityType, id);
    }
    var cachedReadBundle = CacheBundle.getCachedReadBundle();
    if (cachedReadBundle != null) {
      cachedReadBundle.invalidate(entityType, id);
    }
    var cachedLineage = CacheBundle.getCachedLineage();
    if (cachedLineage != null) {
      cachedLineage.invalidate(id);
    }
    RedisLineageGraphCache.invalidator().invalidate(entityType, id, fqn);
    var cachedTagUsageDao = CacheBundle.getCachedTagUsageDao();
    if (cachedTagUsageDao != null) {
      cachedTagUsageDao.invalidateTags(entityType, id);
    }
  }

  private static void publishRefChange(String entityType, UUID id, String fqn) {
    var pubsub = CacheBundle.getCacheInvalidationPubSub();
    if (pubsub != null) {
      pubsub.publish(entityType, id, fqn, "ref-change");
    }
  }

  /**
   * Issue the Redis-L2 eviction now, or record it for the drain that runs once the transaction
   * commits or rolls back, when a deferral scope is open. Every writer must go through here rather than calling the cache DAOs directly: a {@code
   * DEL} sent while the writer's transaction is still open is undone by any concurrent reader, which
   * takes the resulting miss, reads the not-yet-committed row, and re-populates the key with the
   * pre-write value. That stale entry then outlives the commit (until TTL), which is how a restored
   * table kept answering {@code deleted=true} and 404ing — see issue #33860.
   */
  private static void deferOrInvalidateRedisL2(String entityType, UUID id, String fqn) {
    if (isCacheableEntityType(entityType)) {
      Map<CacheInvalidationKey, CacheInvalidationKey> deferred = DEFERRED_CACHE_INVALIDATIONS.get();
      if (deferred != null) {
        recordCacheInvalidation(deferred, entityType, id, fqn);
      } else {
        invalidateRedisL2ForEntity(entityType, id, fqn);
      }
    } else if (fqn != null && !fqn.isEmpty()) {
      PostCommitActionQueue.runOrDefer(
          () -> RedisLineageGraphCache.invalidator().invalidate(entityType, id, fqn));
    }
  }

  /**
   * Invalidate cache entries for an entity identified by an {@link
   * CoreRelationshipDAOs.EntityRelationshipRecord}. Extracts {@code fullyQualifiedName} from the record's
   * JSON payload (when present) so the by-name cache variant is evicted alongside the by-id one.
   * Callers that only have {@code (type, id)} and pass {@code fqn=null} leave GET-by-name entries
   * stale until TTL expiry — use this when the referenced entity's FQN needs to be invalidated too.
   */
  public static void invalidateCacheForReferencedEntity(
      CoreRelationshipDAOs.EntityRelationshipRecord record) {
    if (record == null) {
      return;
    }
    invalidateCacheForEntity(record.getType(), record.getId(), extractFqn(record.getJson()));
  }

  /**
   * Fan out cache invalidation to every entity that references {@code fromId} on the FROM side of
   * {@code relationship}. Mirrors {@code DomainRepository.invalidateDomainReferencers} and {@link
   * #invalidateCacheForTaggedEntities}: when an owner (User/Team, FROM of {@link Relationship#OWNS})
   * or a Domain (FROM of {@link Relationship#HAS}) is renamed, soft-deleted or hard-deleted, the
   * {@code owners}/{@code domains} snapshots cached on the owned entities freeze the pre-change
   * reference and keep being served on the NON_DELETED cache-hit path — including references to a
   * deleted owner — diverging from the DB path which filters deleted referencers. This evicts
   * those snapshots so the next read rebuilds from the DB.
   *
   * <p>{@code fromId}/{@code fromEntity} identify the relationship's FROM endpoint (the owner/domain
   * that changed); the owned assets live on the TO side and are enumerated with {@code findTo}.
   * Each one is routed through {@link #invalidateCacheForEntity}, which drops the entity hash, the
   * read bundle, and the {@code owners}/{@code domains} relationship fields together, so the
   * invariant backing {@link #getOwners} ("cache stores non-deleted data") is restored.
   *
   * <p>Hard delete removes the relationship rows in {@code cleanup} (via {@code deleteAll}); this
   * must run <em>before</em> that, while the rows still exist. {@code beginDeleteLifecycle} is the
   * safe hook — it opens before any row removal, for both soft and hard delete. The asset
   * invalidations are deferred by {@link #deferOrInvalidateRedisL2} when a flush deferral scope is
   * open (a pooled connection is held), so they never fire inline inside the transaction; they run
   * post-commit on the request thread. Note that {@code USER}/{@code DOMAIN} sit in {@link
   * #UNCACHED_ENTITY_TYPES}, so {@code deferOrInvalidateRedisL2} short-circuits for the changed
   * owner's own entity — this fan-out targets the owned assets (cacheable types), so it is unaffected
   * by that gate.
   *
   * <p>Returns the captured referencers so a delete hook can call {@link
   * #invalidateCachesForReferencedEntities} again from {@code DeleteLifecycle.close()} — the close
   * runs after the row-removal transaction commits, so a second eviction there drops any stale
   * snapshot a concurrent reader reloaded from the still-visible row during the delete window.
   * Without that second pass a delete that outlasts the fixed {@link
   * EntityCacheRepair#REPAIR_DELAY_MS} (e.g. a recursive team delete) can leave a stale reference
   * cached until the entity TTL; the rename/{@code postUpdate} path discards the return value
   * because its first eviction is already deferred to its {@code flushInOneTransaction} drain,
   * which runs post-commit.
   *
   * @param collectionDAO the caller-supplied {@link CollectionDAO} (the repository's own
   *     {@code daoCollection}); avoids a static singleton lookup inside this method
   */
  public static List<CoreRelationshipDAOs.EntityRelationshipRecord> invalidateCacheForReferencersOf(
      CollectionDAO collectionDAO, UUID fromId, String fromEntity, Relationship relationship) {
    List<CoreRelationshipDAOs.EntityRelationshipRecord> referencers = List.of();
    // Capture referencers while the relationship rows still exist, then route each one through
    // {@link #invalidateCacheForEntity}. {@link #invalidateCacheForReferencedEntity} also
    // schedules a delayed {@link EntityCacheRepair} pass that re-evicts any reader that
    // re-populated the cache from the still-visible DB row during the delete window.
    if (collectionDAO != null && fromId != null && fromEntity != null && relationship != null) {
      referencers = fanOutReferencerCaches(collectionDAO, fromId, fromEntity, relationship);
    }
    return referencers;
  }

  private static List<CoreRelationshipDAOs.EntityRelationshipRecord> fanOutReferencerCaches(
      CollectionDAO collectionDAO, UUID fromId, String fromEntity, Relationship relationship) {
    List<CoreRelationshipDAOs.EntityRelationshipRecord> referencers = List.of();
    try {
      referencers =
          collectionDAO.relationshipDAO().findTo(fromId, fromEntity, relationship.ordinal());
      invalidateCachesForReferencedEntities(referencers);
      if (!referencers.isEmpty()) {
        LOG.debug(
            "Fanned out cache invalidation to {} referencer(s) of {} {} ({})",
            referencers.size(),
            fromEntity,
            fromId,
            relationship);
      }
    } catch (RuntimeException e) {
      LOG.warn(
          "Failed to fan out cache invalidation for referencers of {} {} ({})",
          fromEntity,
          fromId,
          relationship,
          e);
    }
    return referencers;
  }

  /**
   * Re-run the per-referencer cache eviction over a list captured by {@link
   * #invalidateCacheForReferencersOf}. Used from {@code DeleteLifecycle.close()} to evict again
   * <em>after</em> the delete transaction commits — a reader that slipped in after the first
   * eviction (or after the fixed-delay {@link EntityCacheRepair} backstop fired) could have
   * re-populated the cache from the still-visible DB row; clearing once more, now that the DB no
   * longer returns the deleted owner/domain, guarantees the next read rebuilds from fresh state.
   * Mirrors the post-commit re-{@code invalidate(entityInterface)} in {@link #cleanup(String,
   * EntityInterface)}.
   */
  public static void invalidateCachesForReferencedEntities(
      List<CoreRelationshipDAOs.EntityRelationshipRecord> referencers) {
    if (referencers != null && !referencers.isEmpty()) {
      for (CoreRelationshipDAOs.EntityRelationshipRecord record : referencers) {
        invalidateCacheForReferencedEntity(record);
      }
    }
  }

  /**
   * True when {@code changeDescription} records a {@code displayName} or {@code name} change. {@code
   * postUpdate} receives {@code original} rebased onto the pre-session version by session
   * consolidation ({@code revert()}), so when the same actor patches one of these fields from A to
   * B and back to A within the consolidation window, a guard comparing {@code original} vs {@code
   * updated} sees no difference and skips the fan-out — even though an asset read between the edits
   * cached the intermediate B and stays serving it until the entity TTL. The {@code
   * incrementalChangeDescription} (captured before the revert) still carries the per-request
   * change, so a guard that also checks it via this helper closes that window. Mirrors the {@code
   * wasRenamedInSession} consolidation-aware check on {@link EntityUpdater}.
   */
  public static boolean hasDisplayNameOrNameChange(final ChangeDescription changeDescription) {
    return changeDescription != null
        && Stream.of(
                listOrEmpty(changeDescription.getFieldsAdded()),
                listOrEmpty(changeDescription.getFieldsUpdated()),
                listOrEmpty(changeDescription.getFieldsDeleted()))
            .flatMap(List::stream)
            .anyMatch(
                fc ->
                    FIELD_DISPLAY_NAME.equals(fc.getName())
                        || Entity.FIELD_NAME.equals(fc.getName()));
  }

  /**
   * Drop cached entity JSON, bundle, and relationship caches for every entity that carries the
   * given tag FQN. The {@code tag_usage} table only stores {@code targetFQNHash}, so we cannot
   * cheaply derive (type, id, fqn) from it; we lean on the search index instead — the same source
   * the search-side {@code updateClassificationTagByFqnPrefix} reindex uses to find affected
   * documents. Run this BEFORE the search reindex runs so the search query still matches documents
   * by the old tag FQN.
   *
   * <p><b>Consistency tradeoff:</b> coverage is bounded by search-index freshness. Entities
   * tagged recently enough that the indexer hasn't picked them up are missed and fall back to
   * the entity TTL (default 48h). On busy clusters with replication lag this can be minutes.
   * If strict consistency is ever required, a direct {@code tag_usage} table query joined back
   * to each candidate entity table would be more reliable at the cost of one round-trip per
   * candidate type.
   */
  public static int invalidateCacheForTaggedEntities(String tagFqn) {
    int result = 0;
    if (!nullOrEmpty(tagFqn)) {
      result =
          deferOrRunSearchBackedInvalidation(
              () -> searchTaggedEntitiesAndInvalidate(tagFqn), tagFqn);
    }
    return result;
  }

  /**
   * Run the search-backed cache invalidation for {@code tagFqn} inline when no flush deferral scope
   * is open, or capture it for post-commit drain when a rename/move cascade has opened one — the
   * blocking ES search loop must never run while the DB transaction handle is held, and it must run
   * exactly once even when a deadlock replays the cascade. The inline (non-flush) result is the live
   * invalidated count; the deferred path returns {@code 0} because the work runs after this method
   * returns and the count is only known then (it is logged inside {@code
   * searchTaggedEntitiesAndInvalidate}).
   */
  private static int deferOrRunSearchBackedInvalidation(IntSupplier invalidation, String tagFqn) {
    int result = 0;
    if (SearchRepository.isSearchWriteDeferralActive()) {
      SearchRepository.deferOrRunSearchWrite(
          invalidation::getAsInt, "invalidateCacheForTaggedEntities", null, tagFqn, null);
    } else {
      result = invalidation.getAsInt();
    }
    return result;
  }

  private static int searchTaggedEntitiesAndInvalidate(String tagFqn) {
    int total = 0;
    int from = 0;
    boolean exhausted = false;
    while (!exhausted) {
      List<EntityReference> page = findTaggedEntitiesPage(tagFqn, from);
      if (page.isEmpty()) {
        exhausted = true;
      } else {
        for (EntityReference ref : page) {
          invalidateCacheForEntity(ref.getType(), ref.getId(), ref.getFullyQualifiedName());
          total++;
        }
        from += page.size();
      }
    }
    if (total > 0) {
      LOG.info("Invalidated cache for {} entities tagged with: {}", total, tagFqn);
    }
    return total;
  }

  private static List<EntityReference> findTaggedEntitiesPage(String tagFqn, int from) {
    List<EntityReference> page;
    try {
      page = ReindexingUtil.findReferenceInElasticSearchAcrossAllIndexes(TAGS_FQN, tagFqn, from);
    } catch (Exception e) {
      LOG.warn("Search-based cache invalidation failed for tag={}", tagFqn, e);
      page = List.of();
    }
    return page;
  }

  /** Bulk variant — invalidates entities tagged with any of the supplied tag FQNs. */
  public static int invalidateCacheForTaggedEntities(Collection<String> tagFqns) {
    int total = 0;
    if (!nullOrEmpty(tagFqns)) {
      for (String fqn : tagFqns) {
        total += invalidateCacheForTaggedEntities(fqn);
      }
      if (total > 0) {
        LOG.info(
            "Invalidated cache for {} entities across {} renamed tag FQNs", total, tagFqns.size());
      }
    }
    return total;
  }

  /**
   * Convenience wrapper for tag-like entity renames (Tag, GlossaryTerm) where the rename cascades
   * to descendants in the same entity table. Enumerates the descendant FQNs from the entity DAO
   * BEFORE the DB rename rewrites them, then invalidates cached entities tagged with the prefix or
   * any descendant. For Classification (where children live in a different entity table), enumerate
   * child tag FQNs at the call site and pass them to {@link
   * #invalidateCacheForTaggedEntities(Collection)} directly.
   */
  public static int invalidateCacheForTaggedEntitiesAndDescendants(
      String entityType, String oldPrefix) {
    if (entityType == null || nullOrEmpty(oldPrefix)) {
      return 0;
    }
    List<String> fqns = new ArrayList<>();
    fqns.add(oldPrefix);
    try {
      EntityRepository<?> repo = Entity.getEntityRepository(entityType);
      if (repo != null && repo.getDao() != null) {
        List<EntityDAO.EntityIdFqnPair> descendants =
            repo.getDao().listDescendantIdFqnByPrefix(oldPrefix);
        for (EntityDAO.EntityIdFqnPair pair : descendants) {
          if (pair.fqn != null && !pair.fqn.equals(oldPrefix)) {
            fqns.add(pair.fqn);
          }
        }
      }
    } catch (Exception e) {
      LOG.warn(
          "Failed to enumerate descendants for tagged-entity invalidation: type={} fqn={}",
          entityType,
          oldPrefix,
          e);
    }
    return invalidateCacheForTaggedEntities(fqns);
  }

  private static String extractFqn(String json) {
    if (json == null || json.isEmpty()) {
      return null;
    }
    try {
      var node = JsonUtils.readTree(json);
      return node.hasNonNull("fullyQualifiedName") ? node.get("fullyQualifiedName").asText() : null;
    } catch (Exception e) {
      LOG.debug("Failed to extract fullyQualifiedName for cache invalidation", e);
      return null;
    }
  }

  /**
   * Invoked by {@link org.openmetadata.service.cache.CacheInvalidationPubSub} when another OM
   * instance signals an entity change. Evicts this instance's per-process Guava caches so the next
   * read pulls fresh data. Does not touch Redis — the writer already invalidated shared keys
   * before publishing.
   */
  public static void onRemoteCacheInvalidate(String entityType, UUID id, String fqn) {
    if (entityType == null) {
      return;
    }
    // A remote write races local loaders exactly like a local write. Bump the epoch before
    // evicting so a loader that already read stale Redis/DB data cannot repopulate L1 afterward.
    bumpWriteEpoch(entityType, id, fqn);
    InheritanceParentCache.invalidate(entityType, id);
    evictLocalCopies(entityType, id, fqn);
  }

  private static void evictLocalCopies(String entityType, UUID id, String fqn) {
    if (id != null) {
      CACHE_WITH_ID.invalidate(new ImmutablePair<>(entityType, id));
    }
    if (fqn != null) {
      CACHE_WITH_NAME.invalidate(cacheNameKey(entityType, fqn));
    }
  }

  /**
   * Invalidate cache entries when entity is deleted
   */
  protected void invalidateCache(T entity) {
    try {
      // Guava L1 is a local map eviction, so it stays inline. The Redis L2 round trip does not:
      // deferOrInvalidateRedisL2 holds it until the transaction ends when a scope is open.
      CACHE_WITH_ID.invalidate(new ImmutablePair<>(entityType, entity.getId()));
      CACHE_WITH_NAME.invalidate(cacheNameKey(entityType, entity.getFullyQualifiedName()));
      deferOrInvalidateRedisL2(entityType, entity.getId(), entity.getFullyQualifiedName());
      LOG.debug("Invalidated cache for deleted entity: {} {}", entityType, entity.getId());
    } catch (Exception e) {
      LOG.warn("Failed to invalidate cache for entity: {} {}", entityType, entity.getId(), e);
    }
  }

  public final void clearFieldsInternal(T entity, Fields fields) {
    entity.setOwners(fields.contains(FIELD_OWNERS) ? entity.getOwners() : null);
    entity.setTags(fields.contains(FIELD_TAGS) ? entity.getTags() : null);
    entity.setExtension(fields.contains(FIELD_EXTENSION) ? entity.getExtension() : null);
    entity.setDomains(fields.contains(FIELD_DOMAINS) ? entity.getDomains() : null);
    entity.setDataProducts(fields.contains(FIELD_DATA_PRODUCTS) ? entity.getDataProducts() : null);
    entity.setDataContract(fields.contains(FIELD_DATA_CONTRACT) ? entity.getDataContract() : null);
    entity.setFollowers(fields.contains(FIELD_FOLLOWERS) ? entity.getFollowers() : null);
    entity.setChildren(fields.contains(FIELD_CHILDREN) ? entity.getChildren() : null);
    entity.setExperts(fields.contains(FIELD_EXPERTS) ? entity.getExperts() : null);
    entity.setReviewers(fields.contains(FIELD_REVIEWERS) ? entity.getReviewers() : null);
    entity.setVotes(fields.contains(FIELD_VOTES) ? entity.getVotes() : null);
    clearFields(entity, fields);
  }

  public final PutResponse<T> createOrUpdate(UriInfo uriInfo, T updated, String updatedBy) {
    return createOrUpdate(uriInfo, updated, updatedBy, ImpersonationContext.getImpersonatedBy());
  }

  public final PutResponse<T> createOrUpdate(
      UriInfo uriInfo, T updated, String updatedBy, String impersonatedBy) {
    return createOrUpdate(uriInfo, updated, updatedBy, impersonatedBy, null);
  }

  /**
   * Create or update an entity, scoping the update diff to {@code patchedFields} so the
   * relationship-backed collections the caller did not load are neither compared nor rewritten.
   *
   * <p>This is the programmatic equivalent of a field-scoped PATCH: it still routes through the PUT
   * update pipeline (so session-change consolidation, which only fires for {@link
   * Operation#PATCH}, never replays a whole-entity diff) but sets {@link
   * EntityUpdater#setPatchedFields(Set) patchedFields} so that {@link
   * EntityUpdater#shouldCompare(String)} returns {@code false} for every untouched field. A caller
   * that loads a partial entity (only the field being edited), mutates it, and stores it back must
   * use this overload with the edited field name — routing such a partial entity through {@link
   * #createOrUpdate(UriInfo, Object, String)} runs the whole-entity PUT diff with {@code
   * patchedFields == null}, which compares nulled-out relationship collections against the stored
   * values and unconditionally deletes them (e.g. glossary-term mapping edits wiping
   * reviewers/relatedTerms).
   *
   * @param patchedFields field names to compare and persist; {@code null} diffs every field
   *     (whole-entity PUT semantics, identical to {@link #createOrUpdate(UriInfo, Object, String)})
   */
  public final PutResponse<T> createOrUpdate(
      UriInfo uriInfo,
      T updated,
      String updatedBy,
      String impersonatedBy,
      Set<String> patchedFields) {
    // Check if parent entity is being deleted
    if (lockManager != null) {
      try {
        lockManager.checkModificationAllowed(updated);
      } catch (EntityLockedException e) {
        LOG.warn("Entity update blocked due to parent deletion: {}", e.getMessage());
        throw e;
      }
    }

    try (var populateGuard = skipPopulateOnUpsert()) {
      T original;
      try (var ignored = phase("upsertFindOriginal")) {
        original = findByNameOrNull(updated.getFullyQualifiedName(), ALL);
      }
      if (original == null) { // If an original entity does not exist then create it, else update
        // Always set impersonatedBy to clear it when null (regular user operations)
        updated.setImpersonatedBy(impersonatedBy);
        authorizeUserWrite(null, updated, ChangeActor.recorded(updatedBy, impersonatedBy), null);
        T created;
        try (var ignored = phase("upsertCreate")) {
          created = withHref(uriInfo, createNewEntity(updated));
        }
        return new PutResponse<>(Status.CREATED, created, ENTITY_CREATED);
      }
      try (var ignored = phase("upsertUpdate")) {
        return update(uriInfo, original, updated, updatedBy, impersonatedBy, patchedFields);
      }
    }
  }

  public PutResponse<T> createOrUpdateForImport(UriInfo uriInfo, T updated, String updatedBy) {
    return createOrUpdateForImport(
        uriInfo, updated, updatedBy, ImpersonationContext.getImpersonatedBy());
  }

  public PutResponse<T> createOrUpdateForImport(
      UriInfo uriInfo, T updated, String updatedBy, String impersonatedBy) {
    try (var populateGuard = skipPopulateOnUpsert()) {
      T original;
      try (var ignored = phase("upsertFindOriginalImport")) {
        original = findByNameOrNull(updated.getFullyQualifiedName(), ALL);
      }
      if (original == null) { // If an original entity does not exist then create it, else update
        // Always set impersonatedBy to clear it when null (regular user operations)
        updated.setImpersonatedBy(impersonatedBy);
        T created;
        try (var ignored = phase("upsertCreateImport")) {
          created = withHref(uriInfo, createNewEntity(updated));
        }
        return new PutResponse<>(Status.CREATED, created, ENTITY_CREATED);
      }
      try (var ignored = phase("upsertUpdateImport")) {
        return updateForImport(uriInfo, original, updated, updatedBy, impersonatedBy);
      }
    }
  }

  /**
   * Batch create or update entities for CSV import. Separates entities into creates and updates,
   * then performs batch DB operations for performance.
   *
   * @param entities List of entities to create or update
   * @param updatedBy User performing the import
   * @return List of PutResponse with status (CREATED or OK) for each entity
   */
  @Transaction
  public List<PutResponse<T>> createOrUpdateBatchForImport(List<T> entities, String updatedBy) {
    List<T> toCreate = new ArrayList<>();
    List<T> toUpdate = new ArrayList<>();
    List<T> originals = new ArrayList<>();
    List<PutResponse<T>> responses = new ArrayList<>();

    try (var populateGuard = skipPopulateOnUpsert()) {
      // Separate entities into creates vs updates
      for (T entity : entities) {
        T original = findByNameOrNull(entity.getFullyQualifiedName(), ALL);
        if (original == null) {
          toCreate.add(entity);
        } else {
          toUpdate.add(entity);
          originals.add(original);
        }
      }

      // Batch create new entities
      if (!toCreate.isEmpty()) {
        List<T> created = createManyEntitiesForImport(toCreate);
        for (T entity : created) {
          responses.add(new PutResponse<>(Status.CREATED, entity, ENTITY_CREATED));
        }
      }

      // Batch update existing entities
      if (!toUpdate.isEmpty()) {
        List<T> updated = updateManyEntitiesForImport(originals, toUpdate, updatedBy);
        Set<UUID> updatedIds =
            updated.stream().map(EntityInterface::getId).collect(Collectors.toSet());
        for (T entity : updated) {
          responses.add(new PutResponse<>(Status.OK, entity, ENTITY_UPDATED));
        }
        for (T original : originals) {
          if (!updatedIds.contains(original.getId())) {
            responses.add(new PutResponse<>(Status.OK, original, ENTITY_NO_CHANGE));
          }
        }
      }
    }

    return responses;
  }

  @Transaction
  public List<T> createManyEntitiesForImport(List<T> entities) {
    return createManyEntitiesForImport(entities, ImpersonationContext.getImpersonatedBy());
  }

  @Transaction
  public List<T> createManyEntitiesForImport(List<T> entities, String impersonatedBy) {
    if (entities == null || entities.isEmpty()) {
      return entities;
    }

    // 1. Batch lock manager check
    checkModificationsAllowed(entities);

    // 2. Set impersonatedBy and the creation audit for each entity
    for (T entity : entities) {
      entity.setImpersonatedBy(impersonatedBy);
      setCreationAudit(entity);
    }
    entities.forEach(this::assignInitialEntityStatus);

    // 3. Store entities and relationships in one atomic transaction. Cache invalidations issued by
    // storeRelationshipsInternal are recorded and drained once the transaction ends (no Redis round
    // trip while the handle is held).
    flushInOneTransaction(
        entities,
        () -> {
          storeEntities(entities);
          storeExtensions(entities);
          storeColumnExtensionsOf(entities);
          storeRelationshipsInternal(entities);
        });
    setInheritedFields(entities, new Fields(allowedFields));
    postCreate(entities);

    return entities;
  }

  @Transaction
  public List<T> updateManyEntitiesForImport(List<T> originals, List<T> updates, String updatedBy) {
    return updateManyEntitiesForImport(
        originals, updates, updatedBy, ImpersonationContext.getImpersonatedBy());
  }

  @Transaction
  public List<T> updateManyEntitiesForImport(
      List<T> originals, List<T> updates, String updatedBy, String impersonatedBy) {
    final List<T> result;
    if (updates == null || updates.isEmpty()) {
      result = updates;
    } else {
      // 1. Batch lock manager check
      checkModificationsAllowed(updates);
      authorizeImportedDomains(originals, updates, ChangeActor.recorded(updatedBy, impersonatedBy));

      // Each original is a fresh read that nothing else holds, so it takes the relationships a PUT
      // or PATCH records in history in place. Serializing here keeps the transaction to the
      // inserts.
      setFieldsInBulk(putFields, originals);

      // Filter out rows whose CSV-imported state is strictly identical to the stored entity
      // (including custom properties, tags, and relationships), avoiding unnecessary DB writes,
      // version bumps, and search re-indexing across all entity types.
      List<T> changedOriginals = new ArrayList<>(originals.size());
      List<T> changedUpdates = new ArrayList<>(updates.size());
      for (int i = 0; i < originals.size(); i++) {
        T original = originals.get(i);
        T updated = updates.get(i);
        if (!CsvEntityDiff.isUnchanged(original, updated)) {
          changedOriginals.add(original);
          changedUpdates.add(updated);
        }
      }

      if (changedUpdates.isEmpty()) {
        result = Collections.emptyList();
      } else {
        result =
            persistChangedImportUpdates(
                changedOriginals, changedUpdates, updatedBy, impersonatedBy);
      }
    }
    return result;
  }

  private List<T> persistChangedImportUpdates(
      List<T> changedOriginals, List<T> changedUpdates, String updatedBy, String impersonatedBy) {
    VersionRows previousVersions = versionRows(changedOriginals);
    List<T> updatedEntities = new ArrayList<>(changedUpdates.size());
    for (int i = 0; i < changedOriginals.size(); i++) {
      T original = changedOriginals.get(i);
      T updated = changedUpdates.get(i);
      // Copy ID and version from original
      updated.setId(original.getId());
      carryCreationAudit(original, updated);
      updated.setVersion(nextVersion(original.getVersion()));
      updated.setChangeDescription(importChangeDescription(original));
      updated.setIncrementalChangeDescription(null);
      updated.setUpdatedBy(updatedBy);
      updated.setUpdatedAt(System.currentTimeMillis());
      // 2. Set impersonatedBy
      updated.setImpersonatedBy(impersonatedBy);
      updatedEntities.add(updated);
    }

    // Data product lineage is recounted from the HAS rows, so the pairs the rewrite can change are
    // read before it as well as after it.
    Set<Pair<UUID, UUID>> dataProductPairs =
        importDataProductPairs(changedOriginals, updatedEntities);

    // The batch path never runs postUpdate, so it checks for moves itself, reading the counting
    // parents before the flush rewrites their edges.
    List<List<EntityReference>> previousParents =
        changedOriginals.stream().map(this::getCountingParents).toList();
    List<DomainMove> domainMoves = importDomainMoves(changedOriginals, updatedEntities);

    // Store the row, extension, and relationship rewrites in one atomic transaction. The cache
    // invalidations issued here are recorded and drained once the transaction ends so no Redis
    // round trip runs while the handle is held.
    boolean movesDomains = domainMoves.stream().anyMatch(DomainMove::changes);
    flushInOneTransaction(
        () -> {
          if (movesDomains) {
            LineageDomainCoordinator.lockDomainMoves();
          }
          LineageDomainInheritors inheritors = LineageDomainInheritors.ofMoved(domainMoves);
          storeVersions(previousVersions);
          updateMany(updatedEntities);
          replaceExtensions(changedOriginals, updatedEntities);
          clearRelationshipsForUpdateMany(updatedEntities);
          storeRelationshipsInternal(updatedEntities);
          LineageDomainRollups.move(inheritors.followedBy(domainMoves));
          inheritors.recordDriftWhenOverCap();
          // Drop every cached variant for each updated entity so the next GET rebuilds from the
          // freshly-stored row + relationships.
          for (T entity : updatedEntities) {
            invalidateCacheForEntity(entityType, entity.getId(), entity.getFullyQualifiedName());
          }
          recountImportedDataProductLineage(dataProductPairs, changedOriginals, updatedEntities);
        });

    refreshCountingParentsMovedInBatch(previousParents, updatedEntities);
    // Approval reconstructs the full CSV edit from the version stored without field changes.
    recordImportedDataProductChangesForEvents(changedOriginals, updatedEntities);
    return updatedEntities;
  }

  private List<DomainMove> importDomainMoves(final List<T> originals, final List<T> updates) {
    return supportsDomains
        ? IntStream.range(0, originals.size())
            .mapToObj(i -> domainMove(originals.get(i), updates.get(i)))
            .toList()
        : List.of();
  }

  // Inheritance is resolved only when the entity's own domains changed: it costs a parent read.
  private DomainMove domainMove(final T original, final T update) {
    final List<EntityReference> ownBefore =
        EntityUpdater.getEntityReferences(original.getDomains());
    final List<EntityReference> ownAfter = EntityUpdater.getEntityReferences(update.getDomains());
    final DomainMove own = new DomainMove(original.getEntityReference(), ownBefore, ownAfter);
    return own.changes()
        ? new DomainMove(
            own.entity(), domainsInEffect(original, ownBefore), domainsInEffect(update, ownAfter))
        : own;
  }

  /**
   * The domains an entity's lineage rolls up under: its own, or else the ones it inherits now. The
   * inherited ones are resolved on a scratch copy, as {@link #withInheritedOwnersAndDomains} does,
   * so the entity being written keeps its references.
   */
  private List<EntityReference> domainsInEffect(
      final T entity, final List<EntityReference> ownDomains) {
    return nullOrEmpty(ownDomains) ? inheritedDomains(entity) : ownDomains;
  }

  private List<EntityReference> inheritedDomains(final T entity) {
    final T inheriting = JsonUtils.deepCopy(entity, entityClass);
    inheriting.setDomains(new ArrayList<>());
    setInheritedFields(inheriting, new Fields(allowedFields, FIELD_DOMAINS, true));
    return listOrEmpty(inheriting.getDomains());
  }

  /**
   * The change description of an imported entity. It follows the stored version, so an edit in the
   * same session consolidates against that version, and it keeps the per-field change summary.
   */
  private ChangeDescription importChangeDescription(T original) {
    ChangeSummaryMap changeSummary =
        Optional.ofNullable(original.getChangeDescription())
            .map(ChangeDescription::getChangeSummary)
            .orElse(null);
    return new ChangeDescription()
        .withPreviousVersion(original.getVersion())
        .withChangeSummary(changeSummary);
  }

  private void recordImportedDataProductChangesForEvents(List<T> originals, List<T> updates) {
    if (supportsDataProducts) {
      for (int i = 0; i < updates.size(); i++) {
        T updated = updates.get(i);
        recordImportedDataProductChanges(
            updated.getChangeDescription(),
            EntityUpdater.getEntityReferences(originals.get(i).getDataProducts()),
            EntityUpdater.getEntityReferences(updated.getDataProducts()));
      }
    }
  }

  private static void recordImportedDataProductChanges(
      ChangeDescription change, List<EntityReference> before, List<EntityReference> after) {
    List<EntityReference> added =
        diffLists(
            after, before, EntityReference::getId, EntityReference::getId, Function.identity());
    List<EntityReference> removed =
        diffLists(
            before, after, EntityReference::getId, EntityReference::getId, Function.identity());
    if (!added.isEmpty()) {
      fieldAdded(change, FIELD_DATA_PRODUCTS, JsonUtils.pojoToJson(added));
    }
    if (!removed.isEmpty()) {
      fieldDeleted(change, FIELD_DATA_PRODUCTS, JsonUtils.pojoToJson(removed));
    }
  }

  /**
   * The data product pairs an import can change: each product a changed entity gains or loses,
   * against each product its lineage neighbours hold when this runs. Read before and after the HAS
   * rewrite, they cover the neighbours' products on both sides too.
   */
  private Set<Pair<UUID, UUID>> importDataProductPairs(List<T> originals, List<T> updates) {
    Set<Pair<UUID, UUID>> pairs = new HashSet<>();
    for (int i = 0; i < originals.size(); i++) {
      Set<UUID> moved =
          movedDataProducts(originals.get(i).getDataProducts(), updates.get(i).getDataProducts());
      pairs.addAll(dataProductPairs(originals.get(i).getId(), entityType, moved));
    }
    return pairs;
  }

  private void recountImportedDataProductLineage(
      Set<Pair<UUID, UUID>> pairsBefore, List<T> originals, List<T> updates) {
    Set<Pair<UUID, UUID>> pairs = new HashSet<>(pairsBefore);
    pairs.addAll(importDataProductPairs(originals, updates));
    recountDataProductsLineage(pairs);
  }

  private static Set<UUID> missingFrom(Set<UUID> ids, Set<UUID> others) {
    Set<UUID> missing = new HashSet<>(ids);
    missing.removeAll(others);
    return missing;
  }

  // A product the entity keeps changes no pair of its own: a changed neighbour's entry covers it.
  private static Set<UUID> movedDataProducts(
      List<EntityReference> beforeRefs, List<EntityReference> afterRefs) {
    Set<UUID> before = referenceIds(listOrEmpty(beforeRefs));
    Set<UUID> after = referenceIds(listOrEmpty(afterRefs));
    Set<UUID> moved = new HashSet<>(before);
    moved.addAll(after);
    moved.removeIf(product -> before.contains(product) && after.contains(product));
    return moved;
  }

  @SuppressWarnings("unused")
  protected void postCreate(T entity) {
    try (var ignored = phase("lifecycleDispatch")) {
      EntityLifecycleEventDispatcher.getInstance().onEntityCreated(entity, null);
    }
    RdfUpdater.updateEntity(entity);
    getCountingParents(entity).forEach(this::refreshCountingParent);
    ListCountCache.invalidate(entityType);
    // Drop any negative-cache markers (P2.4) for this just-created entity. Without this, a
    // create-then-immediately-read flow would 404 for up to notFoundTtlSeconds because a
    // prior failed lookup poisoned the negative cache. Iterates the Invalidatable registry
    // so future cache layers also get the create signal automatically.
    deferCacheBundleInvalidation(entityType, entity.getId(), entity.getFullyQualifiedName());
  }

  /**
   * Entity types deliberately routed around Redis. Caching them costs more than it saves:
   *
   * <ul>
   *   <li><b>user</b> — already excluded historically; user lookups are dominated by auth-time
   *       reads that talk to a different code path.
   *   <li><b>task</b> — tasks are write-heavy, the JSON is small, and the workflow engine ({@link
   *       org.openmetadata.service.governance.workflows.WorkflowHandler Flowable}) polls
   *       these tables on a tight loop. Stale-by-cache-window data here breaks workflow
   *       transitions and the IT suite (TaskResourceIT / IncidentTaskIntegrationIT /
   *       ChangeSummaryResourceIT all timed out under Redis until this exclusion landed).
   *   <li><b>workflow / workflowDefinition / workflowInstance / workflowInstanceState</b> —
   *       same reason as task: the engine reads these on every async-job tick and relies on
   *       transactional read-after-write.
   *   <li><b>testCaseResolutionStatus</b> — incidents flip state through the same workflow
   *       path and exhibit the same timeout pattern when cached.
   * </ul>
   *
   * Container-specific derived caches ({@link org.openmetadata.service.cache.AncestorsCache},
   * {@link org.openmetadata.service.cache.ChildrenPageCache}) live in
   * {@link org.openmetadata.service.jdbi3.ContainerRepository} and aren't gated here.
   */
  private static final Set<String> UNCACHED_ENTITY_TYPES =
      Set.of(
          Entity.USER,
          Entity.TASK,
          Entity.WORKFLOW,
          Entity.WORKFLOW_DEFINITION,
          Entity.WORKFLOW_INSTANCE,
          Entity.WORKFLOW_INSTANCE_STATE,
          Entity.TEST_CASE_RESOLUTION_STATUS,
          // Bot deletes cascade-clean their open suggestion tasks; a stale cached bot entry
          // makes the cleanup poll see the bot as still alive and skip the cascade
          // (TaskResourceIT.testDeletingBotCreatorCleansUpOpenSuggestionTasks).
          Entity.BOT,
          // Domain / data-product moves run through bulk-asset paths that re-read the asset
          // immediately after the relationship row is rewritten; a stale cached domain ref
          // makes the verification step see the old domain
          // (DomainBulkAssetsDryRunIT.test_actualAdd_withoutDryRun_movesAsset).
          Entity.DOMAIN,
          Entity.DATA_PRODUCT);

  static boolean isCacheableEntityType(String entityType) {
    if (entityType == null || UNCACHED_ENTITY_TYPES.contains(entityType)) {
      return false;
    }
    CacheConfig cacheConfig = CacheBundle.getCacheConfig();
    return cacheConfig == null || !cacheConfig.isEntityTypeExcluded(entityType);
  }

  public static EntityCacheBypass.Handle skipPopulateOnUpsert() {
    CacheConfig cacheConfig = CacheBundle.getCacheConfig();
    if (cacheConfig != null && cacheConfig.populateOnUpsert) {
      return () -> {};
    }
    return EntityCacheBypass.skipPopulate();
  }

  /**
   * Validates entity has required fields for caching
   */
  private static boolean isValidEntityForCache(EntityInterface<?> entity) {
    return entity != null && entity.getId() != null && entity.getFullyQualifiedName() != null;
  }

  /** Evicts every entity a bulk write changed; readers repopulate the cache from the database. */
  protected void invalidateMany(List<T> entities) {
    if (entities == null || entities.isEmpty()) {
      return;
    }
    for (T entity : entities) {
      invalidate(entity);
    }
  }

  private static void deferCacheBundleInvalidation(
      final String entityType, final UUID id, final String fqn) {
    PostCommitActionQueue.runOrDefer(() -> CacheBundle.invalidateEntity(entityType, id, fqn));
  }

  protected void postCreate(List<T> entities) {
    if (entities == null || entities.isEmpty()) {
      return;
    }

    // Keep lifecycle side effects idempotent within a batch by collapsing duplicate entity IDs.
    List<T> uniqueEntities = new ArrayList<>(entities.size());
    Set<UUID> seenEntityIds = new HashSet<>();
    for (T entity : entities) {
      if (entity == null || entity.getId() == null) {
        continue;
      }
      if (seenEntityIds.add(entity.getId())) {
        uniqueEntities.add(entity);
      }
    }
    if (uniqueEntities.isEmpty()) {
      return;
    }

    try (var ignored = phase("lifecycleDispatch")) {
      EntityLifecycleEventDispatcher.getInstance()
          .onEntitiesCreated(new ArrayList<>(uniqueEntities), null);
    }

    Set<String> refreshedParents = new HashSet<>();
    for (T entity : uniqueEntities) {
      RdfUpdater.updateEntity(entity);
      CacheBundle.invalidateEntity(entityType, entity.getId(), entity.getFullyQualifiedName());
      getCountingParents(entity).stream()
          .filter(parent -> refreshedParents.add(countingKey(parent)))
          .forEach(this::refreshCountingParent);
    }
    ListCountCache.invalidate(entityType);
  }

  /**
   * Runs instead of {@link #postUpdate(Object, Object)} when an update changes nothing, so a
   * repository can still fill the response-only fields postUpdate would have filled. It must not
   * write anything: nothing changed.
   */
  protected void postUnchangedUpdate(T updated) {
    // Most entities carry no response-only fields.
  }

  protected void postUpdate(T original, T updated) {
    try (var ignored = phase("lifecycleDispatch")) {
      EntityLifecycleEventDispatcher.getInstance()
          .onEntityUpdated(updated, updated.getChangeDescription(), null);
    }
    RdfUpdater.updateEntity(updated);
    closeApprovalTaskOnEntityStatusChange(original, updated);
    endLifecycleRunsOnTransition(original, updated);
    invalidateListCountsOnStageChange(original, updated);
    refreshCountingParentsOnMove(original, updated);
  }

  /**
   * The entities whose search documents count this one, such as a parent metric, every ancestor
   * glossary term, or a folder. They are re-indexed whenever this one is created, deleted, restored
   * or moved, or their counts go stale until the next reindex. A reference needs a type and either
   * an id or a fully qualified name. Empty, the default, for entities nothing counts.
   *
   * <p>ADR:2026-10-29-counted-parents-are-reindexed-when-a-child-changes
   */
  protected List<EntityReference> getCountingParents(T entity) {
    return List.of();
  }

  private void refreshCountingParentsOnMove(T original, T updated) {
    refreshIfCountingParentsMoved(
        getCountingParents(original), getCountingParents(updated), new HashSet<>());
  }

  private void refreshCountingParentsMovedInBatch(
      List<List<EntityReference>> previousParents, List<T> updated) {
    Set<String> refreshed = new HashSet<>();
    for (int i = 0; i < updated.size(); i++) {
      refreshIfCountingParentsMoved(
          previousParents.get(i), getCountingParents(updated.get(i)), refreshed);
    }
  }

  private void refreshIfCountingParentsMoved(
      List<EntityReference> before, List<EntityReference> after, Set<String> refreshed) {
    if (!countingKeys(before).equals(countingKeys(after))) {
      Stream.concat(before.stream(), after.stream())
          .filter(parent -> refreshed.add(countingKey(parent)))
          .forEach(this::refreshCountingParent);
    }
  }

  private static Set<String> countingKeys(List<EntityReference> parents) {
    return parents.stream().map(EntityRepository::countingKey).collect(Collectors.toSet());
  }

  private static String countingKey(EntityReference parent) {
    return parent.getId() != null
        ? parent.getId().toString()
        : parent.getType() + ":" + parent.getFullyQualifiedName();
  }

  /**
   * Re-reads the parent rather than trusting the reference: a reference kept in stored JSON can
   * call a deleted parent live. A deleted or missing parent is skipped, since the refresh could not
   * load it, and so is every child of a hard-delete cascade, whose parent goes with it.
   */
  protected final void refreshCountingParent(EntityReference parent) {
    if (parent != null && !isInHardDeleteCascade()) {
      EntityInterface current = currentCountingParent(parent);
      if (current != null && !Boolean.TRUE.equals(current.getDeleted())) {
        EntityLifecycleEventDispatcher.getInstance()
            .onEntityUpdated(current.getEntityReference(), null);
      }
    }
  }

  private static EntityInterface currentCountingParent(EntityReference parent) {
    return parent.getId() != null
        ? Entity.getEntityOrNull(parent.getType(), parent.getId(), "", ALL)
        : Entity.findByNameOrNull(parent.getType(), parent.getFullyQualifiedName(), ALL);
  }

  // Listing totals are cached per filter and dropped only on create or delete, but a stage change
  // moves the entity between stage-filtered listings, such as a glossary's terms awaiting review.
  private void invalidateListCountsOnStageChange(T original, T updated) {
    if (supportsEntityStatus
        && !Objects.equals(
            entityLifecycle.adapter().read(original), entityLifecycle.adapter().read(updated))) {
      ListCountCache.invalidate(entityType);
    }
  }

  @SuppressWarnings("unused")
  protected void postUpdate(T updated) {
    try (var ignored = phase("lifecycleDispatch")) {
      EntityLifecycleEventDispatcher.getInstance()
          .onEntityUpdated(updated, updated.getChangeDescription(), null);
    }
    RdfUpdater.updateEntity(updated);
  }

  protected void postUpdateMany(List<T> entities) {
    if (entities == null || entities.isEmpty()) {
      return;
    }
    invalidateMany(entities);
    EntityLifecycleEventDispatcher.getInstance().onEntitiesUpdated(entities, null, null);
    entities.forEach(RdfUpdater::updateEntity);
  }

  @Transaction
  public final PutResponse<T> update(UriInfo uriInfo, T original, T updated, String updatedBy) {
    return update(uriInfo, original, updated, updatedBy, ImpersonationContext.getImpersonatedBy());
  }

  public final PutResponse<T> update(
      UriInfo uriInfo, T original, T updated, String updatedBy, String impersonatedBy) {
    return update(uriInfo, original, updated, updatedBy, impersonatedBy, null);
  }

  /**
   * Update an existing entity, scoping the update diff to {@code patchedFields}. See {@link
   * #createOrUpdate(UriInfo, Object, String, String, Set)} for the semantics and rationale.
   */
  public final PutResponse<T> update(
      UriInfo uriInfo,
      T original,
      T updated,
      String updatedBy,
      String impersonatedBy,
      Set<String> patchedFields) {
    return updateInternal(
        uriInfo, original, updated, updatedBy, impersonatedBy, false, patchedFields);
  }

  public final PutResponse<T> updateIfCurrent(
      UriInfo uriInfo, T original, T updated, String updatedBy) {
    return updateInternal(
        uriInfo,
        original,
        updated,
        updatedBy,
        ImpersonationContext.getImpersonatedBy(),
        true,
        null);
  }

  private PutResponse<T> updateInternal(
      UriInfo uriInfo,
      T original,
      T updated,
      String updatedBy,
      String impersonatedBy,
      boolean requireCurrentVersion) {
    return updateInternal(
        uriInfo, original, updated, updatedBy, impersonatedBy, requireCurrentVersion, null);
  }

  private PutResponse<T> updateInternal(
      UriInfo uriInfo,
      T original,
      T updated,
      String updatedBy,
      String impersonatedBy,
      boolean requireCurrentVersion,
      Set<String> patchedFields) {
    // Get all the fields in the original entity that can be updated during PUT operation
    try (var ignored = phase("putHydrateOriginal")) {
      setFieldsInternal(original, putFields);
    }
    updated.setUpdatedBy(updatedBy);
    updated.setUpdatedAt(System.currentTimeMillis());
    // Always set impersonatedBy to clear it when null (regular user operations)
    updated.setImpersonatedBy(impersonatedBy);
    // A PUT body carries a fresh id; the stored asset keeps its own, as EntityUpdater applies it.
    updated.setId(original.getId());
    evaluatePutRulesDeferredUntilInherited(original, updated);
    Optional<StagedChange> staged =
        admit(original, updated, ChangeActor.recorded(updatedBy, impersonatedBy), Edit.put());
    return staged
        .map(change -> stagedPutResponse(uriInfo, original, change))
        .orElseGet(
            () -> putAndStore(uriInfo, original, updated, requireCurrentVersion, patchedFields));
  }

  private PutResponse<T> stagedPutResponse(UriInfo uriInfo, T original, StagedChange change) {
    UUID requestId = ChangeRequestService.submit(change).getId();
    return new PutResponse<>(Status.ACCEPTED, withHref(uriInfo, original), ENTITY_NO_CHANGE)
        .withPendingChangeRequestId(requestId);
  }

  private PutResponse<T> putAndStore(
      UriInfo uriInfo,
      T original,
      T updated,
      boolean requireCurrentVersion,
      Set<String> patchedFields) {
    Supplier<PutResponse<T>> write =
        () ->
            applyWithRestoreLock(
                original,
                updated,
                requireCurrentVersion,
                (before, after) ->
                    applyPut(uriInfo, before, after, requireCurrentVersion, patchedFields));
    return Boolean.TRUE.equals(original.getDeleted())
        ? executeEntityWrite(List.of(original), write)
        : write.get();
  }

  private PutResponse<T> applyPut(
      UriInfo uriInfo,
      T original,
      T updated,
      boolean requireCurrentVersion,
      Set<String> patchedFields) {
    boolean restoredBeforeUpdate = restoreBeforeUpdate(original, updated, requireCurrentVersion);

    // Update the attributes and relationships of an entity. When patchedFields is non-null, only
    // those fields are compared and persisted (EntityUpdater.shouldCompare returns false for the
    // rest), so a partial-entity load-mutate-store can edit a single field without wiping the
    // relationship-backed collections the loader never populated.
    EntityUpdater entityUpdater =
        requireCurrentVersion
            ? getUpdater(original, updated, Operation.PUT, null, true)
            : getUpdater(original, updated, Operation.PUT, null);
    entityUpdater.setPatchedFields(patchedFields);
    try (var ignored = phase("putEntityUpdate")) {
      if (requireCurrentVersion) {
        entityUpdater.updateWithOptimisticLocking();
      } else {
        entityUpdater.update();
      }
    }
    EventType change = entityUpdater.getChangeType();
    if (restoredBeforeUpdate && change == ENTITY_NO_CHANGE) {
      change = ENTITY_RESTORED;
    }
    if (!entityUpdater.isAllInheritedFieldsSet()) {
      try (var ignored = phase("putSetInheritedFields")) {
        setInheritedFields(updated, new Fields(allowedFields));
      }
    }
    if (change == ENTITY_UPDATED) {
      updated.setChangeDescription(entityUpdater.getIncrementalChangeDescription());
    }
    return new PutResponse<>(Status.OK, withHref(uriInfo, updated), change);
  }

  private PutResponse<T> applyWithRestoreLock(
      T original,
      T updated,
      boolean requireCurrentVersion,
      BiFunction<T, T, PutResponse<T>> write) {
    PutResponse<T> response;
    if (requireCurrentVersion && Boolean.TRUE.equals(original.getDeleted())) {
      response =
          executeInTransaction(
              () -> {
                lockAndValidateVersion(entityDAOForWrite(), original, original.getVersion());
                try (var ignored = FreshReadScope.enter()) {
                  // A retry must start from the version that was authorized, before restoration.
                  return write.apply(
                      JsonUtils.deepCopy(original, entityClass),
                      JsonUtils.deepCopy(updated, entityClass));
                }
              });
    } else {
      response = write.apply(original, updated);
    }
    return response;
  }

  private boolean restoreBeforeUpdate(T original, T updated, boolean requireCurrentVersion) {
    boolean restoredWithVersionCheck = false;
    if (Boolean.TRUE.equals(original.getDeleted())) {
      validateBeforeRestore(original, updated);
      try (var ignored = phase("putRestoreEntity")) {
        PutResponse<T> restored = restoreEntity(updated.getUpdatedBy(), original.getId());
        if (requireCurrentVersion) {
          if (restored == null || restored.getEntity() == null) {
            throw new PreconditionFailedException(
                "The entity has been modified by another user. Please refresh and retry.");
          }
          original.setVersion(restored.getEntity().getVersion());
          original.setUpdatedAt(restored.getEntity().getUpdatedAt());
          original.setDeleted(false);
          restoredWithVersionCheck = true;
        }
      }
    }
    return restoredWithVersionCheck;
  }

  public final PutResponse<T> createForImport(UriInfo uriInfo, T updated, String updatedBy) {
    return createForImport(uriInfo, updated, updatedBy, ImpersonationContext.getImpersonatedBy());
  }

  public final PutResponse<T> createForImport(
      UriInfo uriInfo, T updated, String updatedBy, String impersonatedBy) {
    try (var populateGuard = skipPopulateOnUpsert()) {
      updated.setImpersonatedBy(impersonatedBy);
      T created;
      try (var ignored = phase("upsertCreateImport")) {
        created = withHref(uriInfo, createNewEntity(updated));
      }
      return new PutResponse<>(Status.CREATED, created, ENTITY_CREATED);
    }
  }

  public final PutResponse<T> updateForImport(
      UriInfo uriInfo, T original, T updated, String updatedBy) {
    return updateForImport(
        uriInfo, original, updated, updatedBy, ImpersonationContext.getImpersonatedBy());
  }

  public final PutResponse<T> updateForImportIfCurrent(
      UriInfo uriInfo, T original, T updated, String updatedBy) {
    return updateForImportInternal(
        uriInfo, original, updated, updatedBy, ImpersonationContext.getImpersonatedBy(), true);
  }

  public final PutResponse<T> updateForImport(
      UriInfo uriInfo, T original, T updated, String updatedBy, String impersonatedBy) {
    return updateForImportInternal(uriInfo, original, updated, updatedBy, impersonatedBy, false);
  }

  private PutResponse<T> updateForImportInternal(
      UriInfo uriInfo,
      T original,
      T updated,
      String updatedBy,
      String impersonatedBy,
      boolean requireCurrentVersion) {
    // Get all the fields in the original entity that can be updated during PUT operation
    try (var ignored = phase("putHydrateOriginalImport")) {
      setFieldsInternal(original, putFields);
    }
    updated.setUpdatedBy(updatedBy);
    updated.setUpdatedAt(System.currentTimeMillis());
    // Always set impersonatedBy to clear it when null (regular user operations)
    updated.setImpersonatedBy(impersonatedBy);
    // A PUT body carries a fresh id; the stored asset keeps its own, as EntityUpdater applies it.
    updated.setId(original.getId());
    Optional<StagedChange> staged =
        admit(
            original,
            updated,
            ChangeActor.recorded(updatedBy, impersonatedBy),
            Edit.importUpdate());
    return staged
        .map(change -> stagedPutResponse(uriInfo, original, change))
        .orElseGet(
            () ->
                applyWithRestoreLock(
                    original,
                    updated,
                    requireCurrentVersion,
                    (before, after) ->
                        putForImportAndStore(uriInfo, before, after, requireCurrentVersion)));
  }

  private PutResponse<T> putForImportAndStore(
      UriInfo uriInfo, T original, T updated, boolean requireCurrentVersion) {
    boolean restoredBeforeUpdate = restoreBeforeUpdate(original, updated, requireCurrentVersion);

    // Update the attributes and relationships of an entity
    EntityUpdater entityUpdater =
        requireCurrentVersion
            ? getUpdater(original, updated, Operation.PUT, null, true)
            : getUpdater(original, updated, Operation.PUT, null);
    try (var ignored = phase("putEntityUpdateImport")) {
      if (requireCurrentVersion) {
        entityUpdater.updateForImportWithOptimisticLocking();
      } else {
        entityUpdater.updateForImport();
      }
    }
    EventType change = entityUpdater.getChangeType();
    if (restoredBeforeUpdate && change == ENTITY_NO_CHANGE) {
      change = ENTITY_RESTORED;
    }
    if (!entityUpdater.isAllInheritedFieldsSet()) {
      try (var ignored = phase("putSetInheritedFieldsImport")) {
        setInheritedFields(updated, new Fields(allowedFields));
      }
    }
    if (change == ENTITY_UPDATED) {
      updated.setChangeDescription(entityUpdater.getIncrementalChangeDescription());
    }
    return new PutResponse<>(Status.OK, withHref(uriInfo, updated), change);
  }

  /**
   * Use method with ChangeContext
   */
  @Deprecated
  public final PatchResponse<T> patch(UriInfo uriInfo, UUID id, String user, JsonPatch patch) {
    return patch(uriInfo, id, user, patch, null, null, ImpersonationContext.getImpersonatedBy());
  }

  public final PatchResponse<T> patch(
      UriInfo uriInfo, UUID id, String user, JsonPatch patch, ChangeSource changeSource) {
    return patch(
        uriInfo, id, user, patch, changeSource, null, ImpersonationContext.getImpersonatedBy());
  }

  public final PatchResponse<T> patch(
      UriInfo uriInfo,
      UUID id,
      String user,
      JsonPatch patch,
      ChangeSource changeSource,
      String impersonatedBy) {
    return patch(uriInfo, id, user, patch, changeSource, null, impersonatedBy);
  }

  public final PatchResponse<T> patch(
      UriInfo uriInfo,
      UUID id,
      String user,
      JsonPatch patch,
      ChangeSource changeSource,
      String ifMatchHeader,
      String impersonatedBy) {
    return patch(
        uriInfo,
        id,
        ChangeActor.recorded(user, impersonatedBy),
        patch,
        changeSource,
        ifMatchHeader);
  }

  public final PatchResponse<T> patch(
      final UriInfo uriInfo,
      final UUID id,
      final ChangeActor actor,
      final JsonPatch patch,
      final ChangeSource changeSource,
      final String ifMatchHeader) {
    return patchById(
        id, new PatchRequest(uriInfo, actor, patch, changeSource, ifMatchHeader, false, null));
  }

  /** Requests the registry workflow's review stage through the regular, version-guarded PATCH path. */
  public final PatchResponse<T> submitForRegistryReview(
      UUID id, ChangeActor actor, JsonPatch patch, String ifMatchHeader) {
    return patchById(id, new PatchRequest(null, actor, patch, null, ifMatchHeader, true, null));
  }

  private PatchResponse<T> patchById(UUID id, PatchRequest request) {
    return withInheritedTags(
        patchTarget(
            () ->
                withPhase(
                    "patchLoadOriginal", () -> get(null, id, patchFields, NON_DELETED, false)),
            () -> lockedPatchTarget(id),
            request));
  }

  /**
   * PATCH using fully qualified name
   */
  public final PatchResponse<T> patch(UriInfo uriInfo, String fqn, String user, JsonPatch patch) {
    return patch(uriInfo, fqn, user, patch, null, null, ImpersonationContext.getImpersonatedBy());
  }

  public final PatchResponse<T> patch(
      UriInfo uriInfo, String fqn, String user, JsonPatch patch, ChangeSource changeSource) {
    return patch(
        uriInfo, fqn, user, patch, changeSource, null, ImpersonationContext.getImpersonatedBy());
  }

  public final PatchResponse<T> patch(
      UriInfo uriInfo,
      String fqn,
      String user,
      JsonPatch patch,
      ChangeSource changeSource,
      String ifMatchHeader) {
    return patch(
        uriInfo,
        fqn,
        user,
        patch,
        changeSource,
        ifMatchHeader,
        ImpersonationContext.getImpersonatedBy());
  }

  public final PatchResponse<T> patch(
      UriInfo uriInfo,
      String fqn,
      String user,
      JsonPatch patch,
      ChangeSource changeSource,
      String ifMatchHeader,
      String impersonatedBy) {
    return patch(
        uriInfo,
        fqn,
        ChangeActor.recorded(user, impersonatedBy),
        patch,
        changeSource,
        ifMatchHeader);
  }

  public final PatchResponse<T> patch(
      final UriInfo uriInfo,
      final String fqn,
      final ChangeActor actor,
      final JsonPatch patch,
      final ChangeSource changeSource,
      final String ifMatchHeader) {
    return withInheritedTags(
        patchTarget(
            () ->
                withPhase(
                    "patchLoadOriginalByName",
                    () -> getByName(null, fqn, patchFields, NON_DELETED, false)),
            () -> lockedPatchTarget(fqn),
            new PatchRequest(uriInfo, actor, patch, changeSource, ifMatchHeader, false, null)));
  }

  private T lockedPatchTarget(UUID id) {
    return dao.jsonToEntity(dao.findJsonByIdForUpdate(id, NON_DELETED), id);
  }

  private T lockedPatchTarget(String fqn) {
    final String json =
        dao.findByNameForUpdate(
            dao.getTableName(),
            dao.getNameHashColumn(),
            quoteFqn ? quoteName(fqn) : fqn,
            dao.getCondition(NON_DELETED));
    return dao.jsonToEntity(json, fqn);
  }

  private record PatchRequest(
      UriInfo uriInfo,
      ChangeActor actor,
      JsonPatch patch,
      ChangeSource changeSource,
      String ifMatch,
      boolean requestsRegistryReview,
      ApprovedApplication approval) {
    boolean conditional() {
      return ifMatch != null && !ifMatch.isEmpty();
    }
  }

  private PatchResponse<T> patchTarget(Supplier<T> load, Supplier<T> lock, PatchRequest request) {
    return withPatchTarget(load, lock, request.patch(), current -> applyPatch(current, request));
  }

  private PatchResponse<T> withPatchTarget(
      Supplier<T> load, Supplier<T> lock, JsonPatch patch, Function<T, PatchResponse<T>> write) {
    return AIAssetApprovalWorkflow.ASSET_TYPES.contains(entityType)
        ? executeInTransaction(() -> patchLockedRegistryAsset(lock, patch, write))
        : write.apply(load.get());
  }

  private PatchResponse<T> patchLockedRegistryAsset(
      Supplier<T> lock, JsonPatch patch, Function<T, PatchResponse<T>> write) {
    if (JsonUtils.extractPatchedFields(patch).contains(FIELD_DOMAINS)) {
      LineageDomainCoordinator.lockDomainMoves();
    }
    // A consolidated edit can keep its version. Apply both the workflow and user patches
    // to the locked row, even if this request already read the asset before a competing edit.
    final T current = lock.get();
    hydrateRead(current, patchFields, RelationIncludes.fromInclude(NON_DELETED));
    return write.apply(current);
  }

  /**
   * Answers a PATCH with the tags a read of the same entity returns. {@code prepareInternal} drops
   * the DERIVED labels it is given, since none is stored, so the patched entity carries only its
   * own tags and the ones they imply, while a read also merges in the tags it inherits from its
   * parents. A client that renders the response would otherwise show the inherited tags as removed
   * until it reads the entity again. A held change answers with the entity as it was read, which
   * already carries them.
   */
  private PatchResponse<T> withInheritedTags(final PatchResponse<T> response) {
    // ADR:2026-11-14-a-patch-answers-with-the-tags-a-read-returns
    if (supportsTags && response.status() == Status.OK && response.entity() != null) {
      setInheritedFields(response.entity(), getFields(FIELD_TAGS));
    }
    return response;
  }

  private PatchResponse<T> applyPatch(T original, PatchRequest request) {
    if (request.conditional()) {
      EntityETag.validateETag(request.ifMatch(), original, true);
    }
    final ChangeActor actor = request.actor();
    // An approved revision already carries the change admitted against the requester's view.
    final JsonPatch patch =
        request.approval() == null
            ? authorizedPatch(original, request.patch(), actor)
            : request.patch();
    final Set<String> fields = JsonUtils.extractPatchedFields(patch);
    final T updated = preparePatched(original, patch, actor.userName(), actor.impersonatedBy());
    final Optional<StagedChange> staged =
        admitOrVerify(original, updated, actor, request.approval(), fields);
    final PatchResponse<T> response =
        staged
            .map(change -> stagedPatchResponse(request.uriInfo(), original, change))
            .orElseGet(
                () ->
                    patchAndStore(
                        original,
                        updated,
                        fields,
                        request.uriInfo(),
                        request.changeSource(),
                        request.conditional(),
                        request.approval() != null,
                        request.requestsRegistryReview()
                            ? AIAssetApprovalWorkflow.permittedStageOwner(entityType, updated)
                            : null));
    if (request.approval() != null) {
      createAndInsertChangeEvent(
          original,
          response.entity(),
          response.entity().getChangeDescription(),
          response.changeType());
    }
    return response;
  }

  /**
   * A bulk edit computes positional patch operations and authorizes them against the same entity
   * it changes. A registry asset may have changed since the batch loaded its group.
   */
  final PatchResponse<T> patchBulkEdit(
      T original, JsonPatch prepared, ChangeActor actor, Function<T, JsonPatch> authorizedPatch) {
    return withPatchTarget(
        () -> original,
        () -> lockedPatchTarget(original.getId()),
        prepared,
        current -> {
          final JsonPatch patch = authorizedPatch.apply(current);
          return patch.toJsonArray().isEmpty()
              ? new PatchResponse<>(Status.OK, current, ENTITY_NO_CHANGE)
              : applyPatch(current, new PatchRequest(null, actor, patch, null, null, false, null));
        });
  }

  final PatchResponse<T> patch(T original, JsonPatch patch, ChangeActor actor) {
    return patchTarget(
        () -> original,
        () -> lockedPatchTarget(original.getId()),
        new PatchRequest(null, actor, patch, null, null, false, null));
  }

  /**
   * The fields a PATCH loads its original with, when the originals are read in bulk: the patch
   * fields, plus the child containers whose child tags some bulk readers (topic, search index, API
   * endpoint) fill only when the container is asked for.
   */
  public final Fields getPatchLoadFields() {
    Set<String> fields = new LinkedHashSet<>(patchFields.getFieldList());
    if (ChildFieldResolver.supports(entityType)) {
      fields.addAll(List.of(ChildFieldResolver.containerFields(entityType).split(",")));
    }
    return getFields(String.join(",", fields));
  }

  /**
   * The non-deleted entities named by {@code fqns}, read in bulk with {@link #getPatchLoadFields}
   * for PATCHes that {@link #patchLoaded} saves. An FQN no such entity has is absent from the
   * result.
   */
  public final List<T> getForPatchByNames(List<String> fqns) {
    List<T> entities = getByNames(null, fqns, getPatchLoadFields(), NON_DELETED);
    if (ChildFieldResolver.supports(entityType)) {
      entities.forEach(entity -> ChildFieldResolver.ensureChildFqns(entity, entityType));
    }
    return entities;
  }

  /**
   * PATCH of an entity read by {@link #getForPatchByNames}: the steps of a PATCH sent with {@code
   * If-Match: *}, without its load. The entity is saved only while it is still at the version that
   * was read, so a change made since then is never overwritten.
   */
  public final PatchResponse<T> patchLoaded(T original, JsonPatch patch, ChangeActor actor) {
    return withInheritedTags(
        patchTarget(
            () -> original,
            () -> lockedPatchTarget(original.getId()),
            new PatchRequest(null, actor, patch, null, "*", false, null)));
  }

  /**
   * What approval gating would decide for a PATCH by {@code user}, computed on the same prepared
   * entity a real PATCH admits, without storing anything.
   */
  public final Optional<StagedChange> previewPatch(UUID id, String user, JsonPatch patch) {
    T original = get(null, id, patchFields, NON_DELETED, false);
    return previewPatch(original, patch, ChangeActor.recorded(user, null));
  }

  /**
   * {@link #previewPatch(UUID, String, JsonPatch)} of an entity the caller has already loaded with
   * the patch fields. It runs every check {@link #patch(EntityInterface, JsonPatch, ChangeActor)}
   * runs, and saves nothing.
   */
  final Optional<StagedChange> previewPatch(T original, JsonPatch sent, ChangeActor actor) {
    final JsonPatch patch = authorizedPatch(original, sent, actor);
    T updated = preparePatched(original, patch, actor.userName(), actor.impersonatedBy());
    authorizeDomainWrite(original, updated, actor, Edit.Kind.PATCH);
    final Edit edit = Edit.patch(JsonUtils.extractPatchedFields(patch));
    authorizeUserWrite(original, updated, actor, edit);
    return ApprovalGate.preview(original, updated, actor.userName(), edit);
  }

  /** The ops a PATCH by {@code user} would make, gated or not, without storing anything. */
  public final List<MutationOp> previewPatchOps(UUID id, String user, JsonPatch patch) {
    T original = get(null, id, patchFields, NON_DELETED, false);
    T updated = preparePatched(original, patch, user, null);
    // The updater cleans a changed description before saving it; preview the text that is saved.
    if (!Objects.equals(updated.getDescription(), original.getDescription())) {
      updated.setDescription(
          org.openmetadata.service.util.DescriptionSanitizer.sanitize(updated.getDescription()));
    }
    return ApprovalGate.previewOps(
        original, updated, Edit.patch(JsonUtils.extractPatchedFields(patch)));
  }

  /** Runs the preparation and validation a PATCH by {@code user} would, without storing anything. */
  public final void validatePatch(UUID id, String user, JsonPatch patch) {
    T original = get(null, id, patchFields, NON_DELETED, false);
    preparePatched(original, patch, user, null);
  }

  /**
   * The patched entity as the rules see it: its own owners and domains plus the ones it inherits
   * now. The patched copy still carries the inherited refs of the original, which may be stale, so
   * they are dropped and inheritance is resolved again on a scratch copy. Only owners and domains
   * are taken from it, because some types' setInheritedFields also reload other stored state, such
   * as an alert's template, which would hide the patch from the rules. A type that resolves its
   * inheritance elsewhere, such as a task taking its target's domains in prepare, inherits nothing
   * here, so it keeps the refs it already carries.
   */
  private T withInheritedOwnersAndDomains(final T updated) {
    final T inheriting = JsonUtils.deepCopy(updated, entityClass);
    inheriting.setOwners(EntityUpdater.getEntityReferences(updated.getOwners()));
    inheriting.setDomains(EntityUpdater.getEntityReferences(updated.getDomains()));
    setInheritedFields(inheriting, new Fields(allowedFields, "owners,domains", true));
    final T ruleFacts = JsonUtils.deepCopy(updated, entityClass);
    ruleFacts.setOwners(resolvedOrCarried(inheriting.getOwners(), updated.getOwners()));
    ruleFacts.setDomains(resolvedOrCarried(inheriting.getDomains(), updated.getDomains()));
    return ruleFacts;
  }

  private static List<EntityReference> resolvedOrCarried(
      final List<EntityReference> resolved, final List<EntityReference> carried) {
    return nullOrEmpty(resolved) ? carried : resolved;
  }

  /** The rules copy() left for now: the entity's parent is attached, so it inherits. */
  private void evaluateRulesDeferredUntilInherited(final T entity) {
    if (RuleEngine.dependsOnInheritedDomains(entity)) {
      RuleEngine.getInstance().evaluate(withInheritedOwnersAndDomains(entity));
    }
  }

  /**
   * The rules copy() left for now, on a PUT of an existing entity. A PUT that sends no owners or
   * domains keeps the stored ones, so the rules see those, and inherited ones only when the entity
   * has none of its own.
   */
  private void evaluatePutRulesDeferredUntilInherited(final T original, final T sent) {
    if (RuleEngine.dependsOnInheritedDomains(sent)) {
      final T asStored = JsonUtils.deepCopy(sent, entityClass);
      asStored.setDomains(EntityUpdater.getEntityReferences(original.getDomains()));
      if (EntityUpdater.getEntityReferences(sent.getOwners()).isEmpty()) {
        asStored.setOwners(EntityUpdater.getEntityReferences(original.getOwners()));
      }
      RuleEngine.getInstance().evaluate(withInheritedOwnersAndDomains(asStored));
    }
  }

  // A PUT loads the stored entity without inheritance, so an entity whose domain comes from its
  // parent shows none here; it only belongs to no domain if it inherits none either.
  private boolean belongsToNoDomain(final T entity) {
    return nullOrEmpty(entity.getDomains())
        && nullOrEmpty(withInheritedOwnersAndDomains(entity).getDomains());
  }

  /** An entity the patch leaves with no domain of its own still belongs to its inherited ones. */
  private void keepInheritedDomainsWhenNoneOwn(final T updated, final T ruleFacts) {
    if (EntityUpdater.getEntityReferences(updated.getDomains()).isEmpty()) {
      updated.setDomains(EntityUpdater.inheritedOnly(ruleFacts.getDomains()));
    }
  }

  private T preparePatched(T original, JsonPatch patch, String user, String impersonatedBy) {
    // A patch to the document root replaces the whole entity, skipping the per-field checks below.
    // It is refused: a client edits fields (ADR:2026-11-03-input-parsing-is-bounded).
    if (replacesWholeDocument(patch)) {
      throw new IllegalArgumentException(
          "A JSON Patch operation on the document root (\"path\": \"\") is not allowed");
    }
    T updated;
    try (var ignored = phase("patchApplyJson")) {
      updated = JsonUtils.applyPatch(original, patch, entityClass);
    }
    try (var ignored = phase("patchRestoreSecrets")) {
      updated = restorePatchSecrets(original, updated);
    }
    validatePatch(original, updated, patch);

    updated.setUpdatedBy(user);
    updated.setUpdatedAt(System.currentTimeMillis());
    // The patched copy carries the stored impersonatedBy. Replace it (null for a regular user)
    // before prepare, so validation sees who makes this change rather than who made the last one.
    updated.setImpersonatedBy(impersonatedBy);
    updated.setLifeCycle(
        LifeCycles.withoutPlaceholderTimestamps(updated.getLifeCycle(), original.getLifeCycle()));

    try (var ignored = phase("patchPrepareInternal")) {
      prepareInternal(updated, true);
    }
    final T ruleFacts;
    try (var ignored = phase("patchInheritance")) {
      ruleFacts = withInheritedOwnersAndDomains(updated);
      keepInheritedDomainsWhenNoneOwn(updated, ruleFacts);
    }
    try (var ignored = phase("patchRuleEvaluation")) {
      RuleEngine.getInstance().evaluateUpdate(original, ruleFacts);
    }

    // Validate and populate owners
    List<EntityReference> validatedOwners;
    try (var ignored = phase("patchValidateOwners")) {
      validatedOwners = getValidatedOwners(updated.getOwners());
    }
    updated.setOwners(validatedOwners);

    // Validate and populate domain
    List<EntityReference> validatedDomains;
    try (var ignored = phase("patchValidateDomains")) {
      validatedDomains = getValidatedDomains(updated.getDomains());
    }
    updated.setDomains(validatedDomains);
    String patchedName = updated.getName();
    try (var ignored = phase("patchRestoreAttributes")) {
      restorePatchAttributes(original, updated);
    }
    if (!Objects.equals(patchedName, updated.getName())) {
      // A rejected rename: prepareInternal derived child FQNs (e.g. columns) from the patched name.
      // Derive them again from the restored name; the entity keeps its stored FQN.
      setFullyQualifiedName(updated);
      updated.setFullyQualifiedName(original.getFullyQualifiedName());
    }
    return updated;
  }

  private static boolean replacesWholeDocument(JsonPatch patch) {
    return patch.toJsonArray().stream()
        .anyMatch(
            operation ->
                operation.getValueType() == JsonValue.ValueType.OBJECT
                    && "".equals(operation.asJsonObject().getString("path", null)));
  }

  private Optional<StagedChange> admitOrVerify(
      T original,
      T updated,
      ChangeActor actor,
      ApprovedApplication approval,
      Set<String> patchedFieldNames) {
    Optional<StagedChange> staged = Optional.empty();
    if (approval == null) {
      staged = admit(original, updated, actor, Edit.patch(patchedFieldNames));
    } else {
      ApprovalGate.verifyApproved(approval, original);
    }
    return staged;
  }

  private PatchResponse<T> stagedPatchResponse(UriInfo uriInfo, T original, StagedChange change) {
    UUID requestId = ChangeRequestService.submit(change).getId();
    return new PatchResponse<>(
        Status.ACCEPTED, withHref(uriInfo, original), ENTITY_NO_CHANGE, requestId);
  }

  /**
   * Publishes an approved change request revision as its requester, in the caller's transaction.
   * The gate re-verifies the request is Approved for this revision inside the same transaction, so
   * no caller-supplied flag can bypass admission. Bot attribution requires actor-specific pending
   * requests (#37892).
   */
  public final PatchResponse<T> applyApprovedChange(ApprovedApplication approval, JsonPatch patch) {
    final UUID id = approval.entityId();
    return patchTarget(
        () -> get(null, id, patchFields, NON_DELETED, false),
        () -> lockedPatchTarget(id),
        new PatchRequest(
            null,
            ChangeActor.recorded(approval.requestedBy(), null),
            patch,
            null,
            null,
            false,
            approval));
  }

  private PatchResponse<T> patchAndStore(
      T original,
      T updated,
      Set<String> patchedFieldNames,
      UriInfo uriInfo,
      ChangeSource changeSource,
      boolean useOptimisticLocking,
      boolean approvedChange,
      String permittedStageOwner) {
    // Update the attributes and relationships of an entity
    EntityUpdater entityUpdater;
    try (var ignored = phase("patchEntityUpdate")) {
      entityUpdater =
          getUpdater(original, updated, Operation.PATCH, changeSource, useOptimisticLocking);
      entityUpdater.setPatchedFields(patchedFieldNames);
      entityUpdater.setApprovedChange(approvedChange);
      entityUpdater.permittedStageOwner = permittedStageOwner;
      if (useOptimisticLocking) {
        entityUpdater.updateWithOptimisticLocking();
      } else {
        entityUpdater.update();
      }
    }

    updated.setChangeDescription(entityUpdater.getIncrementalChangeDescription());
    return new PatchResponse<>(
        Status.OK, withHref(uriInfo, updated), entityUpdater.getChangeType());
  }

  /**
   * Update only the changeSummary entry for a specific field without modifying the entity data.
   * Used when accepting a suggestion that sets the same value already present — the JSON patch is
   * empty so the normal update path produces no FieldChange, but the changeSummary must still
   * reflect who accepted the suggestion.
   */
  @Transaction
  public void patchChangeSummary(
      UUID entityId, String fieldName, ChangeSource changeSource, String user) {
    // We rewrite the whole entity below, so we need all of it. get() returns only the fields
    // asked for and nulls the rest, which would drop data like a Table's tableConstraints.
    T entity = find(entityId, NON_DELETED);
    ChangeDescription cd = entity.getChangeDescription();
    if (cd == null) {
      cd = new ChangeDescription().withPreviousVersion(entity.getVersion());
    }
    ChangeSummaryMap csm = cd.getChangeSummary();
    if (csm == null) {
      csm = new ChangeSummaryMap();
      cd.setChangeSummary(csm);
    }

    csm.getAdditionalProperties()
        .put(
            fieldName,
            new ChangeSummary()
                .withChangeSource(changeSource)
                .withChangedBy(user)
                .withChangedAt(System.currentTimeMillis()));

    entity.setChangeDescription(cd);
    dao.update(entity.getId(), entity.getFullyQualifiedName(), JsonUtils.pojoToJson(entity));
    // Direct dao.update skips invalidateCachesAfterStore, so drop every cached variant so the
    // next read picks up the new changeSummary instead of serving stale JSON.
    invalidateCacheForEntity(entityType, entity.getId(), entity.getFullyQualifiedName());
    // The search doc's descriptionSource lags until the entity is next written; the value is
    // unchanged here, so only its provenance is stale.
  }

  @Transaction
  public final PutResponse<T> addFollower(String updatedBy, UUID entityId, UUID userId) {
    T entity = find(entityId, NON_DELETED);

    // Validate follower
    User user = daoCollection.userDAO().findEntityById(userId);
    if (Boolean.TRUE.equals(user.getDeleted())) {
      throw new IllegalArgumentException(CatalogExceptionMessage.deletedUser(userId));
    }

    // Add relationship
    addRelationship(userId, entityId, USER, entityType, Relationship.FOLLOWS);

    ChangeDescription change = new ChangeDescription().withPreviousVersion(entity.getVersion());
    fieldAdded(change, FIELD_FOLLOWERS, List.of(user.getEntityReference()));

    ChangeEvent changeEvent =
        new ChangeEvent()
            .withId(UUID.randomUUID())
            .withEntity(entity)
            .withChangeDescription(change)
            .withIncrementalChangeDescription(change)
            .withEventType(EventType.ENTITY_UPDATED)
            .withEntityType(entityType)
            .withEntityId(entityId)
            .withEntityFullyQualifiedName(entity.getFullyQualifiedName())
            .withUserName(updatedBy)
            .withTimestamp(System.currentTimeMillis())
            .withCurrentVersion(entity.getVersion())
            .withPreviousVersion(change.getPreviousVersion());

    entity.setIncrementalChangeDescription(change);
    entity.setChangeDescription(change);
    // Populate followers before postUpdate to ensure propagation to children
    entity.setFollowers(getFollowers(entity));
    postUpdate(entity, entity);
    return new PutResponse<>(Status.OK, changeEvent, ENTITY_FIELDS_CHANGED);
  }

  @Transaction
  public final PutResponse<T> updateVote(String updatedBy, UUID entityId, VoteRequest request) {
    T originalEntity = find(entityId, NON_DELETED);

    // Validate User
    User user = daoCollection.userDAO().findEntityByName(FullyQualifiedName.quoteName(updatedBy));
    UUID userId = user.getId();
    if (Boolean.TRUE.equals(user.getDeleted())) {
      throw new IllegalArgumentException(CatalogExceptionMessage.deletedUser(userId));
    }

    ChangeDescription change =
        new ChangeDescription().withPreviousVersion(originalEntity.getVersion());
    fieldUpdated(change, FIELD_VOTES, null, request.getUpdatedVoteType());

    // Add or Delete relationship
    if (request.getUpdatedVoteType() == VoteType.UN_VOTED) {
      deleteRelationship(userId, USER, entityId, entityType, Relationship.VOTED);
    } else {
      addRelationship(
          userId,
          entityId,
          USER,
          entityType,
          Relationship.VOTED,
          JsonUtils.pojoToJson(request.getUpdatedVoteType()),
          false);
    }

    setFieldsInternal(originalEntity, new Fields(allowedFields, "votes"));
    // The search update rewrites only the votes when the entity carries this change. Without it,
    // the document would be rebuilt from this bare read, blanking owners, domains and tags, and the
    // last stored change would be replayed to the children.
    originalEntity.setIncrementalChangeDescription(change);
    originalEntity.setChangeDescription(change);
    ChangeEvent changeEvent =
        new ChangeEvent()
            .withId(UUID.randomUUID())
            .withEntity(originalEntity)
            .withChangeDescription(change)
            .withIncrementalChangeDescription(change)
            .withEventType(EventType.ENTITY_UPDATED)
            .withEntityType(entityType)
            .withEntityId(entityId)
            .withEntityFullyQualifiedName(originalEntity.getFullyQualifiedName())
            .withUserName(updatedBy)
            .withTimestamp(System.currentTimeMillis())
            .withCurrentVersion(originalEntity.getVersion())
            .withPreviousVersion(change.getPreviousVersion());
    postUpdate(originalEntity, originalEntity);
    return new PutResponse<>(Status.OK, changeEvent, ENTITY_FIELDS_CHANGED);
  }

  @Transaction
  public final DeleteResponse<T> delete(
      String updatedBy, UUID id, boolean recursive, boolean hardDelete) {
    DeleteResponse<T> response = deleteInternal(updatedBy, id, recursive, hardDelete);
    postDelete(response.entity(), hardDelete);
    deleteFromSearch(response.entity(), hardDelete);
    return response;
  }

  @SuppressWarnings("unused")
  @Transaction
  public final DeleteResponse<T> deleteByNameIfExists(
      String updatedBy, String name, boolean recursive, boolean hardDelete) {
    name = quoteFqn ? quoteName(name) : name;
    T entity = findByNameOrNull(name, ALL);
    if (entity != null) {
      DeleteResponse<T> response = deleteInternalByName(updatedBy, name, recursive, hardDelete);
      postDelete(response.entity(), hardDelete);
      deleteFromSearch(response.entity(), hardDelete);
      return response;
    } else {
      return new DeleteResponse<>(null, ENTITY_DELETED);
    }
  }

  @Transaction
  public final DeleteResponse<T> deleteByName(
      String updatedBy, String name, boolean recursive, boolean hardDelete) {
    name = quoteFqn ? quoteName(name) : name;
    DeleteResponse<T> response = deleteInternalByName(updatedBy, name, recursive, hardDelete);
    postDelete(response.entity(), hardDelete);
    deleteFromSearch(response.entity(), hardDelete);
    return response;
  }

  /**
   * Runs before the entity's rows are removed, on a direct delete and for each descendant of a
   * cascade ({@link #isInHardDeleteCascade} tells them apart on a hard delete). A throw keeps the
   * entity. For example, an ingestion pipeline removes its runner schedule here on a direct hard
   * delete, so a runner failure leaves it retryable.
   */
  protected void preDelete(T entity, String deletedBy, boolean hardDelete) {
    // Override to validate the delete or remove external state the entity owns.
  }

  protected DeleteLifecycle beginDeleteLifecycle(T entity, String deletedBy, boolean hardDelete) {
    checkInReviewEntityDeletedByReviewer(entity, deletedBy);
    preDelete(entity, deletedBy, hardDelete);
    return DeleteLifecycle.NOOP;
  }

  /**
   * Captures cleanup inputs before hard deletion removes relationships. The returned action runs
   * after the owning row deletion succeeds, or after an enclosing transaction commits.
   */
  protected Runnable preparePostDeleteCleanup(List<T> entities) {
    return () -> {};
  }

  /**
   * This repository's post-delete cleanup and every lifecycle handler's, both captured while the
   * entities' rows still exist. The handlers' cleanup runs even when the repository's fails. Call it
   * before removing references and queue the result with {@link PostCommitActionQueue#runOrDefer}
   * (ADR:2026-11-09-lifecycle-handlers-prepare-a-hard-delete-before-its-rows-are-removed).
   */
  protected final Runnable prepareHardDeleteCleanup(List<T> entities) {
    Runnable repositoryCleanup = preparePostDeleteCleanup(entities);
    Runnable handlerCleanup =
        EntityLifecycleEventDispatcher.getInstance().prepareHardDelete(entities);
    return () -> {
      try {
        repositoryCleanup.run();
      } finally {
        handlerCleanup.run();
      }
    };
  }

  protected void postDelete(T entity, boolean hardDelete) {
    // A bulk hard-delete cascade cancels the change requests of each chunk in one query; an entity
    // without an id was never stored, so it has none.
    if (!isInHardDeleteCascade() && entity.getId() != null) {
      ChangeRequestService.cancelForDeletedEntities(List.of(entity.getId()));
    }
    // Delete from RDF only on hard delete
    if (hardDelete) {
      RdfUpdater.deleteEntity(entity.getEntityReference());
    }
    // Both hard and soft delete change the count of non-deleted entities returned by listings.
    ListCountCache.invalidate(entityType);
    getCountingParents(entity).forEach(this::refreshCountingParent);
  }

  protected void postRestore(T entity) {
    getCountingParents(entity).forEach(this::refreshCountingParent);
  }

  /** Checked by the restore endpoint only; upserts and cascades that restore do not call it. */
  public void validateRestore(UUID id) {}

  @FunctionalInterface
  protected interface DeleteLifecycle extends AutoCloseable {
    DeleteLifecycle NOOP = () -> {};

    @Override
    void close();
  }

  private static final class DeleteLifecycleGroup implements DeleteLifecycle {
    private final ArrayDeque<DeleteLifecycle> lifecycles = new ArrayDeque<>();

    private void add(DeleteLifecycle lifecycle) {
      lifecycles.addFirst(lifecycle);
    }

    private void closeAfter(Throwable originalFailure) {
      try {
        close();
      } catch (RuntimeException | java.lang.Error closeFailure) {
        originalFailure.addSuppressed(closeFailure);
      }
    }

    @Override
    public void close() {
      Throwable failure = null;
      while (!lifecycles.isEmpty()) {
        try {
          lifecycles.removeFirst().close();
        } catch (RuntimeException | java.lang.Error closeFailure) {
          if (failure == null) {
            failure = closeFailure;
          } else {
            failure.addSuppressed(closeFailure);
          }
        }
      }
      if (failure instanceof RuntimeException runtimeFailure) {
        throw runtimeFailure;
      }
      if (failure instanceof java.lang.Error error) {
        throw error;
      }
    }
  }

  private DeleteLifecycle beginDeleteLifecycles(
      List<T> entities, String deletedBy, boolean hardDelete) {
    DeleteLifecycleGroup group = new DeleteLifecycleGroup();
    try {
      for (T entity : entities) {
        group.add(beginDeleteLifecycle(entity, deletedBy, hardDelete));
      }
      return group;
    } catch (RuntimeException | java.lang.Error failure) {
      group.closeAfter(failure);
      throw failure;
    }
  }

  public final void deleteFromSearch(T entity, boolean hardDelete) {
    try (var ignored = phase("lifecycleDispatch")) {
      if (hardDelete) {
        EntityLifecycleEventDispatcher.getInstance().onEntityDeleted(entity, null);
      } else {
        EntityLifecycleEventDispatcher.getInstance()
            .onEntitySoftDeletedOrRestored(entity, true, null);
      }
    }
  }

  public final void restoreFromSearch(T entity) {
    try (var ignored = phase("lifecycleDispatch")) {
      EntityLifecycleEventDispatcher.getInstance()
          .onEntitySoftDeletedOrRestored(entity, false, null);
    }
    postRestoreFromSearch(entity);
  }

  /**
   * Runs after a restored entity's search document is updated. Both synchronous and asynchronous
   * resource paths invoke {@link #restoreFromSearch(EntityInterface)} only after the database
   * restore returns, so relationship-derived documents can be rebuilt from committed state here.
   */
  protected void postRestoreFromSearch(T entity) {}

  public ResultList<T> listFromSearchWithOffset(
      UriInfo uriInfo,
      Fields fields,
      SearchListFilter searchListFilter,
      int limit,
      int offset,
      SearchSortFilter searchSortFilter,
      String q,
      String queryString,
      SecurityContext securityContext)
      throws IOException {
    List<T> entityList = new ArrayList<>();
    Long total;
    SubjectContext subjectContext = getSubjectContext(securityContext);

    if (limit > 0) {
      SearchResultListMapper results =
          searchRepository.listWithOffset(
              searchListFilter,
              limit,
              offset,
              entityType,
              searchSortFilter,
              q,
              queryString,
              subjectContext);
      total = results.getTotal();
      for (Map<String, Object> json : results.getResults()) {
        SearchIndexUtils.normalizeFollowers(json);
        T entity = JsonUtils.readOrConvertValueLenient(json, entityClass);
        entityList.add(withHref(uriInfo, entity));
      }
      return new ResultList<>(entityList, offset, limit, total.intValue());
    } else {
      SearchResultListMapper results =
          searchRepository.listWithOffset(
              searchListFilter,
              limit,
              offset,
              entityType,
              searchSortFilter,
              q,
              queryString,
              subjectContext);
      total = results.getTotal();
      return new ResultList<>(entityList, null, limit, total.intValue());
    }
  }

  @Transaction
  private DeleteResponse<T> delete(
      String deletedBy, T original, boolean recursive, boolean hardDelete) {
    return executeEntityWrite(
        List.of(original), () -> deleteContents(deletedBy, original, recursive, hardDelete));
  }

  private DeleteResponse<T> deleteContents(
      String deletedBy, T original, boolean recursive, boolean hardDelete) {
    checkSystemEntityDeletion(original);
    try (DeleteLifecycle ignored = beginDeleteLifecycle(original, deletedBy, hardDelete)) {
      setFieldsForDelete(original);

      // Acquire deletion lock to prevent concurrent modifications
      DeletionLock lock = null;
      if (lockManager != null && recursive) {
        try {
          lock = lockManager.acquireDeletionLock(original, deletedBy, recursive);
          LOG.info("Acquired deletion lock for {} {}", entityType, original.getId());
        } catch (Exception e) {
          LOG.error(
              "Failed to acquire deletion lock for {} {}: {}",
              entityType,
              original.getId(),
              e.getMessage());
          // Continue without lock for backward compatibility
        }
      }

      try {
        deleteChildrenOf(original, recursive, hardDelete, deletedBy);

        EventType changeType;
        T updated = loadForDelete(original.getId());
        // A hard delete stores nothing, but its response and async change event carry the entity.
        // Its time stays the stored one: ontology deletes check it against the locked row.
        EntityUtil.recordWriter(updated, deletedBy);
        if (supportsSoftDelete && !hardDelete) {
          updated.setUpdatedAt(System.currentTimeMillis());
          updated.setDeleted(true);
          EntityUpdater updater = getUpdater(original, updated, Operation.SOFT_DELETE, null);
          updater.update();
          changeType = ENTITY_SOFT_DELETED;
          // Run the same hook the bulk path runs — keeps direct-entity soft delete in sync
          // with bulkSoftDeleteSubtree for repos that link non-CONTAINS entities (e.g.,
          // dashboard charts).
          softDeleteAdditionalChildren(original.getId(), deletedBy);
        } else {
          // Run hook BEFORE cleanup(): cleanup() deletes this entity's relationship rows
          // (including HAS), and subclass hooks like DashboardRepository.cascadeChartCleanup
          // need to walk HAS to discover linked entities. Mirrors bulkHardDeleteSubtree
          // ordering for direct-entity hard delete.
          hardDeleteAdditionalChildren(original.getId(), deletedBy);
          Runnable postDeleteCleanup = prepareHardDeleteCleanup(List.of(updated));
          cleanup(updated);
          PostCommitActionQueue.runOrDefer(postDeleteCleanup);
          changeType = ENTITY_DELETED;
        }
        LOG.info("{} deleted {}", hardDelete ? "Hard" : "Soft", updated.getFullyQualifiedName());
        return new DeleteResponse<>(updated, changeType);

      } finally {
        // Always release the lock
        if (lock != null && lockManager != null) {
          try {
            lockManager.releaseDeletionLock(original.getId(), entityType);
            LOG.info("Released deletion lock for {} {}", entityType, original.getId());
          } catch (Exception e) {
            LOG.error(
                "Failed to release deletion lock for {} {}: {}",
                entityType,
                original.getId(),
                e.getMessage());
          }
        }
      }
    }
  }

  /**
   * Hydrate {@code entity} for the delete pipeline, tolerating references that have already been
   * removed. Deleting an entity must never be blocked by a dependency it points to being gone —
   * e.g. an orphaned test case whose table and testDefinition were hard-deleted out from under it,
   * where the {@code mustHaveRelationship=true} testDefinition lookup would otherwise throw and
   * abort the teardown. On a dangling reference we log and proceed with whatever resolved;
   * {@link #cleanup} still removes every {@code entity_relationship} row and time-series record.
   * This does NOT relax the relationship invariant on reads, creates, or indexing — only the
   * delete path tolerates a broken reference.
   */
  private void setFieldsForDelete(final T entity) {
    try {
      setFieldsInternal(entity, putFields);
    } catch (EntityNotFoundException | EntityRelationshipNotFoundException e) {
      LOG.warn(
          "Proceeding with delete of {} {} despite a dangling reference while resolving fields: {}",
          entityType,
          entity.getId(),
          e.getMessage());
    }
  }

  /**
   * Load {@code id} for the delete pipeline, falling back to the stored row (no relationship
   * resolution) when a dangling reference makes full hydration impossible. The returned entity
   * still carries its id and fullyQualifiedName, which is all {@link #cleanup} needs to remove the
   * relationships and time-series. See {@link #setFieldsForDelete} for the rationale.
   */
  private T loadForDelete(final UUID id) {
    T entity;
    try {
      entity = get(null, id, putFields, ALL, false);
    } catch (EntityNotFoundException | EntityRelationshipNotFoundException e) {
      LOG.warn(
          "Loading {} {} with stored fields only for delete due to a dangling reference: {}",
          entityType,
          id,
          e.getMessage());
      entity = find(id, ALL);
    }
    return entity;
  }

  @Transaction
  public final DeleteResponse<T> deleteInternalByName(
      String updatedBy, String name, boolean recursive, boolean hardDelete) {
    // Validate entity
    T entity = findByName(name, ALL);
    return delete(updatedBy, entity, recursive, hardDelete);
  }

  @Transaction
  public final DeleteResponse<T> deleteInternal(
      String updatedBy, UUID id, boolean recursive, boolean hardDelete) {
    // Validate entity
    T entity = find(id, ALL);
    return delete(updatedBy, entity, recursive, hardDelete);
  }

  /** Runs {@link #deleteChildren} with the cascade told whether this root's FQN is shared. */
  private void deleteChildrenOf(T root, boolean recursive, boolean hardDelete, String deletedBy) {
    Boolean outerCascadeRootShared = CASCADE_ROOT_FQN_SHARED.get();
    CASCADE_ROOT_FQN_SHARED.set(
        recursive && hardDelete && rootKeepsDescendantRows(root.getFullyQualifiedName()));
    try {
      deleteChildren(root.getId(), recursive, hardDelete, deletedBy);
    } finally {
      if (outerCascadeRootShared == null) {
        CASCADE_ROOT_FQN_SHARED.remove();
      } else {
        CASCADE_ROOT_FQN_SHARED.set(outerCascadeRootShared);
      }
    }
  }

  private boolean rootKeepsDescendantRows(String fqn) {
    return shouldCleanupFqnDependents() && fqnKeyedRowCleanup().rootKeepsDescendantRows(fqn);
  }

  @Transaction
  protected void deleteChildren(UUID id, boolean recursive, boolean hardDelete, String updatedBy) {
    // If an entity being deleted contains other **non-deleted** children entities, it can't be
    // deleted
    List<EntityRelationshipRecord> childrenRecords =
        daoCollection
            .relationshipDAO()
            .findTo(
                id,
                entityType,
                List.of(Relationship.CONTAINS.ordinal(), Relationship.PARENT_OF.ordinal()));

    if (childrenRecords.isEmpty()) {
      LOG.debug("No children to delete for {} {}", entityType, id);
      return;
    }

    LOG.info(
        "Found {} children for {} {} (recursive={}, hardDelete={})",
        childrenRecords.size(),
        entityType,
        id,
        recursive,
        hardDelete);

    // Entity being deleted contains children entities
    if (!recursive) {
      throw new IllegalArgumentException(CatalogExceptionMessage.entityIsNotEmpty(entityType));
    }
    if (hardDelete) {
      childrenRecords = prepareChildrenForHardDeleteCascade(id, childrenRecords, updatedBy);
      if (childrenRecords.isEmpty()) {
        LOG.debug("No children to delete for {} {} after hard-delete preparation", entityType, id);
        return;
      }
    }
    // Delete all the contained entities
    deleteChildren(childrenRecords, hardDelete, updatedBy);
  }

  @Transaction
  protected void deleteChildren(
      List<EntityRelationshipRecord> children, boolean hardDelete, String updatedBy) {
    if (children.isEmpty()) {
      return;
    }
    // Both soft-delete and hard-delete dispatch to the per-type bulk path. One batched DB
    // write + one batched change-event insert per type, regardless of descendant count.
    // For hard delete, bulkHardDeleteSubtree replaces the legacy per-entity cleanup loop
    // that opened an independent JDBI transaction per descendant.
    //
    // Time-series children are intentionally skipped — see dispatchToContainedChildren
    // for the rationale (millions-of-rows lock risk, orphans cleaned offline by
    // DataRetention).
    Map<String, List<UUID>> idsByType =
        children.stream()
            .collect(
                Collectors.groupingBy(
                    EntityRelationshipRecord::getType,
                    Collectors.mapping(EntityRelationshipRecord::getId, Collectors.toList())));
    for (var entry : idsByType.entrySet()) {
      String childType = entry.getKey();
      if (!Entity.isTimeSeriesEntity(childType)) {
        EntityRepository<?> repo = Entity.getEntityRepository(childType);
        if (hardDelete) {
          repo.bulkHardDeleteSubtree(entry.getValue(), updatedBy);
        } else {
          repo.bulkSoftDeleteSubtree(entry.getValue(), updatedBy);
        }
      }
    }
  }

  protected final void cleanup(T entityInterface) {
    cleanup(entityInterface.getUpdatedBy(), entityInterface);
  }

  /**
   * Delete every trace of {@code entityInterface} in one transaction, wrapped in deadlock retry.
   *
   * <p>Routed through {@link #flushInOneTransaction} rather than a bare {@code inTransaction} for
   * two reasons. A hard delete rewrites the hottest rows in the schema (entity_relationship,
   * tag_usage) and loses deadlock races against concurrent writers; with no retry the rollback
   * surfaced as a raw 500, because {@link org.openmetadata.service.exception
   * .CatalogGenericExceptionMapper} maps {@code UnableToExecuteStatementException} to 409 only for
   * an integrity-constraint cause, so SQLState 40001 fell through to the generic handler. And the
   * deferral scope opened there is what lets the search/RDF/lineage/post-commit side effects issued
   * by {@link #entitySpecificCleanup} and by the nested cascade deletes be captured rather than run
   * inline: inline they would hold a pooled DB connection for a network round trip, and a replay
   * would re-issue them.
   */
  protected final void cleanup(String deletedBy, T entityInterface) {
    AtomicReference<Set<UUID>> holders = new AtomicReference<>(Set.of());
    flushInOneTransaction(
        List.of(entityInterface), () -> holders.set(cleanupFlushBody(deletedBy, entityInterface)));
    removeCustomPropertyReferencesFromSearch(holders.get(), List.of(entityInterface.getId()));
    // Flowable commits on its own connection, so cancel only once the owning entity transaction
    // has committed: a rolled-back delete must not leave a live entity without its workflow. An
    // enclosing unit of work drains this after its own commit; without one it runs right away.
    // The same holds for the negative-cache marker, which would otherwise 404 a surviving row.
    PostCommitActionQueue.runOrDefer(
        () -> cancelWorkflowInstances(List.of(entityInterface.getId())));
    // Re-invalidate after the transaction commits. Any read that slipped in between the
    // pre-delete invalidate and the commit could have re-populated the cache from the
    // still-visible DB row; clearing again here guarantees the next read goes back to the
    // (now empty) DB and observes the deletion.
    invalidate(entityInterface);
    PostCommitActionQueue.runOrDefer(() -> markEntityNotFound(entityInterface));
  }

  /** Returns the holders whose custom-property values referenced the deleted entity. */
  private Set<UUID> cleanupFlushBody(String deletedBy, T entityInterface) {
    lockRowsForDelete(List.of(entityInterface));

    // Perform Entity Specific Cleanup
    entitySpecificCleanup(deletedBy, entityInterface);

    UUID id = entityInterface.getId();

    // Must run before the relationship delete below: the Task 2.0 artifacts
    // (tasks/announcements) are found via the entity --MENTIONED_IN--> artifact edge,
    // which deleteAll() removes, so collecting them afterwards would orphan them.
    deleteFeedArtifactsAbout(id);

    // Delete all the relationships to other entities
    daoCollection.relationshipDAO().deleteAll(id, entityType);

    // Delete all the extensions of entity
    daoCollection.entityExtensionDAO().deleteAll(id);

    // The FQN-prefix deletes run together, after entity_extension, to match the table order in
    // bulkCleanupReferences(). Both paths delete the same rows for overlapping subtrees — a direct
    // delete of a child races a cascade delete of its ancestor — so acquiring entity_extension and
    // field_relationship in opposite orders is an AB-BA deadlock the database cannot avoid for us.
    // Neither table depends on the other here; only the feed-artifact ordering above is required.
    if (shouldCleanupFqnDependents()) {
      fqnKeyedRowCleanup().delete(List.of(entityInterface.getFullyQualifiedName()));
    }
    // Delete all the usage data
    daoCollection.usageDAO().delete(id);

    // Delete the extension data storing custom properties
    removeExtension(entityInterface);

    Entity.getConversationRepository().deleteByEntity(entityType, List.of(entityInterface.getId()));

    // Drop cached state before the DB row goes away. A concurrent read arriving
    // between this invalidate and the dao.delete below would still observe the
    // entity in the DB; the post-commit invalidate below closes that window.
    invalidate(entityInterface);

    // Finally, delete the entity
    dao.delete(id);
    return deleteCustomPropertyReferences(List.of(id));
  }

  /**
   * Runs after the entity rows are deleted, so their X locks are held: drops the deleted entities'
   * own reference values and every reference to them. Returns the holders of those references.
   */
  private Set<UUID> deleteCustomPropertyReferences(List<UUID> ids) {
    CustomPropertyReferences references = customPropertyReferences();
    if (supportsExtension) {
      references.deleteHolders(ids);
    }
    return references.deleteTargets(ids);
  }

  /** Search docs carry copies of the references; strip them once the delete has committed. */
  private void removeCustomPropertyReferencesFromSearch(Set<UUID> holders, List<UUID> ids) {
    if (!holders.isEmpty() && Entity.getSearchRepository() != null) {
      PostCommitActionQueue.runOrDefer(
          () -> Entity.getSearchRepository().removeCustomPropertyReferences(ids, holders));
    }
  }

  private void markEntityNotFound(T entity) {
    NotFoundCache notFoundCache = CacheBundle.getNotFoundCache();
    if (notFoundCache == null || !notFoundCache.enabled()) {
      return;
    }
    if (entity.getId() != null) {
      notFoundCache.markNotFoundById(entityType, entity.getId());
    }
    if (entity.getFullyQualifiedName() != null) {
      notFoundCache.markNotFoundByName(
          entityType, cacheNameKey(entityType, entity.getFullyQualifiedName()).getRight());
    }
  }

  protected void entitySpecificCleanup(T entityInterface) {}

  /**
   * Runs first in a hard delete's cleanup transaction, single or bulk, before the relationship
   * sweep. A repository whose rows writers share-lock before linking to them takes the delete's
   * row locks here, so the sweep cannot run ahead of a writer's uncommitted edge.
   */
  protected void lockRowsForDelete(List<T> entities) {}

  /**
   * Whether a hard delete removes the FQN-keyed rows under this entity: its field relationships,
   * and for a taggable type the tag labels of it and its nested parts. Those rows are keyed by FQN
   * alone, which is unique only within a type, so only types that carry such rows run the delete,
   * and tag labels, whose table records no type, are removed only for taggable types
   * (ADR:2026-11-03-a-hard-delete-removes-only-rows-of-the-deleted-entity).
   */
  protected boolean shouldCleanupFqnDependents() {
    return supportsTags;
  }

  /**
   * Whether an FQN of this type can nest under an FQN that none of its ancestors has: a bare name
   * with dots ("sales.revenue"), or a fixed segment after the parent (data models under
   * "service.model"). Such an entity sits under the FQN of an unrelated entity, so a hard delete of
   * that entity keeps its FQN-keyed rows. Its own FQN can also equal a field's (a table column's),
   * so its own hard delete keeps the rows of the fields it shares an FQN with (see {@link
   * FqnKeyedRowCleanup}).
   */
  protected boolean nestsUnderUnrelatedFqns() {
    return false;
  }

  /**
   * For a type that {@link #nestsUnderUnrelatedFqns()}, the type whose cascade-covered descendants
   * its entities are when their FQN nests under its FQN (data models under their dashboard service),
   * or {@code null}. Before a recursive delete from such a parent, they do not count as unrelated, so
   * its descendants keep relying on its single prefix delete.
   */
  protected String fqnParentType() {
    return null;
  }

  private FqnKeyedRowCleanup fqnKeyedRowCleanup() {
    return new FqnKeyedRowCleanup(daoCollection, this);
  }

  /**
   * Variant of {@link #entitySpecificCleanup(EntityInterface)} that receives the user performing
   * the delete. Defaults to delegating so subclasses that don't care about the deleter keep
   * working unchanged; override this when you need to cascade-delete other entities and want the
   * audit trail to credit the actual operator instead of a hard-coded system user.
   */
  protected void entitySpecificCleanup(String deletedBy, T entityInterface) {
    entitySpecificCleanup(entityInterface);
  }

  void invalidate(T entity) {
    bumpWriteEpoch(entityType, entity.getId(), entity.getFullyQualifiedName());
    CACHE_WITH_ID.invalidate(new ImmutablePair<>(entityType, entity.getId()));
    CACHE_WITH_NAME.invalidate(cacheNameKey(entityType, entity.getFullyQualifiedName()));
    RequestEntityCache.invalidate(entityType, entity.getId(), entity.getFullyQualifiedName());
    EntityCacheRepair.scheduleRepair(
        entityType, entity.getId(), entity.getFullyQualifiedName(), null);
    invalidateCache(entity);
    deferCacheBundleInvalidation(entityType, entity.getId(), entity.getFullyQualifiedName());
  }

  @Transaction
  public final PutResponse<T> deleteFollower(String updatedBy, UUID entityId, UUID userId) {
    T entity = find(entityId, NON_DELETED);

    // Validate follower
    EntityReference user = getEntityReferenceById(USER, userId, NON_DELETED);

    // Remove follower
    deleteRelationship(userId, USER, entityId, entityType, Relationship.FOLLOWS);

    ChangeDescription change = new ChangeDescription().withPreviousVersion(entity.getVersion());
    fieldDeleted(change, FIELD_FOLLOWERS, List.of(user));

    ChangeEvent changeEvent =
        new ChangeEvent()
            .withId(UUID.randomUUID())
            .withEntity(entity)
            .withChangeDescription(change)
            .withIncrementalChangeDescription(change)
            .withEventType(EventType.ENTITY_UPDATED)
            .withEntityFullyQualifiedName(entity.getFullyQualifiedName())
            .withEntityType(entityType)
            .withEntityId(entityId)
            .withUserName(updatedBy)
            .withTimestamp(System.currentTimeMillis())
            .withCurrentVersion(entity.getVersion())
            .withPreviousVersion(change.getPreviousVersion());

    entity.setChangeDescription(change);
    entity.setIncrementalChangeDescription(change);
    // Populate followers before postUpdate to ensure propagation to children
    entity.setFollowers(getFollowers(entity));
    postUpdate(entity, entity);
    return new PutResponse<>(Status.OK, changeEvent, ENTITY_FIELDS_CHANGED);
  }

  public final ResultList<T> getResultList(
      List<T> entities, String beforeCursor, String afterCursor, int total) {
    return new ResultList<>(entities, beforeCursor, afterCursor, total);
  }

  public final ResultList<T> getResultList(
      List<T> entities,
      List<EntityError> errors,
      String beforeCursor,
      String afterCursor,
      int total) {
    return new ResultList<>(entities, errors, beforeCursor, afterCursor, total);
  }

  /**
   * Run {@code flushBody} as a single JDBI transaction, wrapped in deadlock retry. The
   * {@code DeadlockRetry.execute} layer is OUTER (each replay opens a fresh handle) and
   * {@code inTransaction} is INNER, matching the {@code DeadlockRetry} contract that the operation
   * opens its own transaction. The handle-bound {@link CollectionDAO} is exposed through {@link
   * RepositoryTransactionContext} for mutations that must share this transaction.
   *
   * <p>No network side effect (RDF/SPARQL, Elasticsearch, Redis L2) may run inside {@code flushBody}
   * — a pooled connection is held for the whole body, so a network round trip there would pin the
   * connection and starve the pool. The domain/data-product lineage-ES leaf is deferred via {@link
   * LineageUtil#beginLineageDeferral()}, and the Redis-L2 cache invalidation issued by {@code
   * addRelationship}/{@code deleteRelationship}/{@code invalidateCacheForEntity} via {@link
   * #beginCacheInvalidationDeferral()} — the lineage writes drained post-commit on the request
   * thread, the cache keys once the transaction commits or rolls back. Only the cheap local
   * Guava-L1 eviction stays inline. The writer's Redis eviction likewise happens on the request
   * thread after the transaction ends (read-your-write safe).
   *
   * <p>The {@link RdfTagUpdater#beginDeferral()} scope opened/drained alongside these is now
   * vestigial: it used to defer inline tag-RDF SPARQL writes, but that writer was removed (#33474)
   * in favor of the async snapshot writer ({@code RdfUpdater.updateEntity}), so the scope always
   * drains an empty closure list today. Left in place rather than torn out here — see the PR
   * description for the follow-up to remove it along with {@code ownsRdf}/{@code rdfCheckpoint}.
   */
  private void runInTransactionWithRetry(final Runnable flushBody) {
    final TransactionIsolationLevel isolation = transactionIsolation();
    final boolean ownsRetry = enterRetryableBoundary(isolation);
    try {
      if (!ownsRetry) {
        flushBody.run();
      } else {
        DeadlockRetry.execute(() -> runJdbiTransactionAttempt(isolation, flushBody));
      }
    } finally {
      exitRetryableBoundary(ownsRetry);
    }
  }

  private Void runJdbiTransactionAttempt(
      final TransactionIsolationLevel isolation, final Runnable flushBody) {
    final HandleCallback<Void, RuntimeException> attempt =
        handle ->
            TransactionRollbackTracker.runAttempt(
                () -> {
                  RepositoryTransactionContext.runWith(
                      handle.attach(CollectionDAO.class), flushBody);
                  return null;
                });
    return isolation == null
        ? Entity.getJdbi().inTransaction(attempt)
        : Entity.getJdbi().inTransaction(isolation, attempt);
  }

  /**
   * True while a retryable transaction boundary is already open on this thread.
   *
   * <p>JDBI joins a nested {@code inTransaction} to the handle already bound to the thread instead
   * of opening a savepoint, so the inner and outer boundaries are one database transaction. A
   * deadlock rolls that whole transaction back, which makes a nested {@link DeadlockRetry} actively
   * harmful: it would replay only the inner body against a transaction the database has already
   * discarded, committing a fragment of the unit of work while the outer writes stay lost. Only the
   * outermost boundary retries, and it replays everything. Nesting is reachable — a hard delete runs
   * {@link #entitySpecificCleanup} inside its own boundary, and those hooks cascade into full entity
   * deletes of their own (ingestion pipelines for an app, residual test cases for a table).
   */
  private static final ThreadLocal<Boolean> RETRYABLE_BOUNDARY_OPEN =
      ThreadLocal.withInitial(() -> Boolean.FALSE);

  private static final ThreadLocal<TransactionIsolationLevel> ACTIVE_TRANSACTION_ISOLATION =
      new ThreadLocal<>();

  /** {@code true} when this call opened the outermost boundary and therefore owns the retry. */
  static boolean enterRetryableBoundary() {
    return enterRetryableBoundary(null);
  }

  /**
   * Opens the outermost boundary with {@code isolation}, or joins an open transaction after
   * verifying that any explicit isolation requirement matches the outer transaction.
   */
  static boolean enterRetryableBoundary(final TransactionIsolationLevel isolation) {
    final boolean ownsRetry;
    if (Boolean.TRUE.equals(RETRYABLE_BOUNDARY_OPEN.get())) {
      final TransactionIsolationLevel active = ACTIVE_TRANSACTION_ISOLATION.get();
      if (isolation != null && !Objects.equals(isolation, active)) {
        throw new IllegalStateException(
            "Cannot join an open transaction at isolation "
                + active
                + " from a repository requiring "
                + isolation);
      }
      ownsRetry = false;
    } else {
      RETRYABLE_BOUNDARY_OPEN.set(Boolean.TRUE);
      ACTIVE_TRANSACTION_ISOLATION.set(isolation);
      ownsRetry = true;
    }
    return ownsRetry;
  }

  /** Package-private so a test can reset a boundary stranded by an earlier failure. */
  static void exitRetryableBoundary(boolean ownsRetry) {
    if (ownsRetry) {
      RETRYABLE_BOUNDARY_OPEN.remove();
      ACTIVE_TRANSACTION_ISOLATION.remove();
    }
  }

  protected T createNewEntity(T entity) {
    evaluateRulesDeferredUntilInherited(entity);
    setCreationAudit(entity);
    createNewEntityFlush(entity);
    try (var ignored = phase("createPostCreate")) {
      postCreate(entity);
    }
    return entity;
  }

  private void createNewEntityFlush(T entity) {
    List<HeldTerm> heldTerms = holdUnapprovedGlossaryTerms(null, entity);
    assignInitialEntityStatus(entity);
    flushInOneTransaction(
        List.of(entity),
        () -> {
          createNewEntityFlushBody(entity);
          storePendingGlossaryTerms(heldTerms, entity.getUpdatedBy());
        });
    try (var ignored = phase("createSetInheritedFields")) {
      setInheritedFields(entity, new Fields(allowedFields));
    }
  }

  /**
   * Takes out of {@code entity} each glossary term that is not Approved and that it newly applies
   * to the entity or one of its fields, for {@link #storePendingGlossaryTerms} to keep as pending
   * (ADR:2026-11-06-only-approved-glossary-terms-can-be-newly-applied-to-an-asset). {@code stored}
   * is the entity as stored, or null for a create.
   */
  final List<HeldTerm> holdUnapprovedGlossaryTerms(T stored, T entity) {
    return ApprovedGlossaryTermGuard.holdNewlyApplied(
        new TaggedEntity(entity, taggedFieldContainers(entity)),
        stored == null ? null : new TaggedEntity(stored, taggedFieldContainers(stored)));
  }

  /**
   * Stores held terms as pending labels, which no tag read returns until the term is approved. Once
   * the write commits, a term approved while it ran is shown: its approval may have finished before
   * these labels existed.
   */
  final void storePendingGlossaryTerms(List<HeldTerm> heldTerms, String appliedBy) {
    if (!heldTerms.isEmpty()) {
      Map<String, List<TagLabel>> labelsByTarget = new HashMap<>();
      heldTerms.forEach(
          held ->
              labelsByTarget
                  .computeIfAbsent(held.targetFqn(), target -> new ArrayList<>())
                  .add(JsonUtils.deepCopy(held.label(), TagLabel.class).withAppliedBy(appliedBy)));
      daoCollection.tagUsageDAO().applyPendingTagsBatch(labelsByTarget);
      Set<String> termFqns = new HashSet<>();
      heldTerms.forEach(held -> termFqns.add(held.label().getTagFQN()));
      PostCommitActionQueue.runOrDefer(() -> GlossaryTermPendingLabels.showIfApproved(termFqns));
    }
  }

  /**
   * Shows an approved glossary term the entity holds as pending, as an ordinary edit by {@code
   * user}: the term is added to the targets {@code labelsByTargetHash} names and the entity is
   * patched, so it records a version and a change event and updates the cache, search and RDF like
   * any other edit. The write's upsert turns the pending rows into shown ones. Returns whether there
   * was anything to add.
   */
  public final boolean showApprovedTerm(
      UUID id, Map<String, TagLabel> labelsByTargetHash, String user) {
    T original = get(null, id, patchFields, NON_DELETED, false);
    T updated = JsonUtils.deepCopy(original, entityClass);
    boolean added =
        ApprovedGlossaryTermGuard.addToTargets(
                new TaggedEntity(updated, taggedFieldContainers(updated)), labelsByTargetHash)
            > 0;
    if (added) {
      // The patch names columns by position, so it applies only to the version it was built from: a
      // newer one is refused and the asset stays pending for the next attempt.
      PatchResponse<T> response =
          patch(
              null,
              id,
              user,
              JsonUtils.getJsonPatch(original, updated),
              null,
              EntityETag.generateWeakETag(original),
              null);
      // A background write has no response for the response filter to record a change event from.
      storeChangeEventForAsyncOperation(response.entity(), response.changeType(), false, user);
    }
    return added;
  }

  /**
   * The FQNs of the entity and of every inline field it holds labels on: its own targets, not those
   * of other entities nested under its FQN.
   */
  public final Set<String> ownTargetFqns(UUID id) {
    T entity = find(id, ALL);
    return new HashSet<>(glossaryTagsByTarget(entity).keySet());
  }

  /** Labels on the entity and its tagged inline fields, keyed by target FQN. */
  final Map<String, List<TagLabel>> glossaryTagsByTarget(T entity) {
    return ApprovedGlossaryTermGuard.tagsByTarget(entity, taggedFieldContainers(entity));
  }

  /**
   * Whether entities of this type have inline fields that carry their own tags: the type-level
   * answer to {@link #taggedFieldContainers}, so a repository that overrides that hook for fields
   * outside the {@link ChildFieldResolver} registry overrides this one too.
   */
  protected boolean hasTaggedFields() {
    return ChildFieldResolver.supports(entityType);
  }

  /**
   * The inline fields that carry their own tags, by the container path that holds them. The
   * default reads the {@link ChildFieldResolver} registry; a repository whose tagged fields are not
   * registered there overrides it, or the approved-term guard would not see their labels.
   */
  protected Map<String, List<? extends FieldInterface>> taggedFieldContainers(T entity) {
    Map<String, List<? extends FieldInterface>> fieldsByContainer = new LinkedHashMap<>();
    if (ChildFieldResolver.supports(entityType)) {
      for (String containerPath : ChildFieldResolver.specFor(entityType).containerPaths()) {
        fieldsByContainer.put(containerPath, fieldsAt(entity, containerPath));
      }
    }
    return fieldsByContainer;
  }

  // The registry declares each container's element class as a FieldInterface type, but walks the
  // POJO reflectively and hands the list back untyped.
  @SuppressWarnings("unchecked")
  private static List<? extends FieldInterface> fieldsAt(
      EntityInterface<?> entity, String containerPath) {
    return (List<? extends FieldInterface>)
        listOrEmpty(ChildFieldResolver.containerListFor(entity, containerPath));
  }

  private void createNewEntityFlushBody(T entity) {
    try (var ignored = phase("createStoreEntity")) {
      storeEntity(entity, false);
      storeExtension(entity);
      storeColumnExtensions(entity.getId(), getColumnsForExtensionPersistence(entity));
    }
    try (var ignored = phase("createStoreRelationships")) {
      storeRelationshipsInternal(entity);
    }
  }

  /**
   * Run {@code flushBody} as one wrapped DB transaction with the post-commit side-effect collectors
   * (tag RDF + domain/data-product lineage-ES + rename-cascade search + post-commit actions) opened
   * fresh for each deadlock-retry attempt and drained exactly once, synchronously on the request
   * thread, after the final successful commit — so search/lineage stay read-your-write visible by
   * the time the request returns. A rolled-back attempt clears them so a replay never
   * double-enqueues, and they are (re-)opened inside the transactional runnable so each replay
   * starts empty. The Redis-L2 cache collector instead keeps every attempt's keys and is drained
   * whether the transaction commits or rolls back (see {@link DeferralScope}).
   */
  protected void flushInOneTransaction(Runnable flushBody) {
    DeferralScope scope = new DeferralScope();
    boolean committed = false;
    try {
      runInTransactionWithRetry(
          () -> {
            scope.reopenForAttempt();
            flushBody.run();
          });
      committed = true;
    } finally {
      scope.finish(committed);
    }
  }

  /** Adds entity-specific locking around a complete mutation, including cascades and imports. */
  protected <R> R executeEntityWrite(List<T> entities, Supplier<R> work) {
    return work.get();
  }

  protected void flushInOneTransaction(List<T> entities, Runnable work) {
    executeEntityWrite(
        entities,
        () -> {
          flushInOneTransaction(work);
          return null;
        });
  }

  /**
   * Runs multi-repository work through the retained SQL-object root so every child DAO joins the
   * callback handle. Opening this boundary directly on {@link Entity#getJdbi()} does not bind the
   * on-demand DAO graph, allowing nested repository writes to commit independently of the outer
   * unit of work.
   */
  public final <R> R executeInTransaction(final Supplier<R> work) {
    final DeferralScope scope = new DeferralScope();
    boolean committed = false;
    final boolean ownsRetry = enterRetryableBoundary(transactionIsolation());
    try {
      final R result =
          ownsRetry ? retryingInTransaction(scope, work) : joinOpenTransaction(scope, work);
      committed = true;
      return result;
    } finally {
      exitRetryableBoundary(ownsRetry);
      scope.finish(committed);
    }
  }

  protected TransactionIsolationLevel transactionIsolation() {
    return null;
  }

  private <R> R retryingInTransaction(final DeferralScope scope, final Supplier<R> work) {
    final TransactionIsolationLevel isolation = transactionIsolation();
    return DeadlockRetry.execute(() -> runAttemptInTransaction(isolation, scope, work));
  }

  private <R> R runAttemptInTransaction(
      final TransactionIsolationLevel isolation,
      final DeferralScope scope,
      final Supplier<R> work) {
    final Supplier<R> attempt =
        () -> TransactionRollbackTracker.runAttempt(() -> runTransactionWork(scope, work));
    return isolation == null
        ? daoCollection.inTransaction(ignored -> attempt.get())
        : daoCollection.inTransaction(isolation, ignored -> attempt.get());
  }

  /** Nested boundary: the outermost one owns the retry, so this only joins its transaction. */
  private <R> R joinOpenTransaction(final DeferralScope scope, final Supplier<R> work) {
    return daoCollection.inTransaction(ignored -> runTransactionWork(scope, work));
  }

  private <R> R runTransactionWork(final DeferralScope scope, final Supplier<R> work) {
    scope.reopenForAttempt();
    // Reads in a grouped write must see its uncommitted rows. Each retry gets a new request
    // cache, and no read from the transaction can populate a shared cache before commit.
    try (var fresh = FreshReadScope.enter();
        var cache = EntityCacheBypass.skip()) {
      return work.get();
    }
  }

  /**
   * Holds the per-thread deferral collectors for one flush: RDF, lineage-ES, rename-cascade search,
   * post-commit actions and the Redis-L2 cache. {@link #reopenForAttempt()} resets the closure
   * collectors at the start of every deadlock-retry attempt so a replayed body never inherits
   * closures captured by a rolled-back attempt. {@link #finish(boolean)} drains every collector once
   * on success (running the captured work post-commit on the request thread) or clears the closure
   * collectors on failure. The cache collector is the exception: it keeps a
   * rolled-back attempt's keys and evicts them even when the transaction fails, because a read inside
   * the transaction may have cached the row the rollback undid
   * (ADR:2026-10-19-a-rolled-back-transaction-evicts-the-cache-keys-it-wrote). A scope only owns (and
   * therefore drains) the collectors it actually opened — an inner flush nested under an outer scope
   * leaves draining to the outer owner, so a retried inner flush never double-enqueues into the outer
   * collector.
   */
  private final class DeferralScope {
    private boolean opened;
    private boolean ownsRdf;
    private boolean ownsLineageEs;
    private boolean ownsSearchWrite;
    private boolean ownsCache;
    private boolean ownsPostCommitActions;
    private int rdfCheckpoint;
    private int lineageEsCheckpoint;
    private int searchWriteCheckpoint;
    private int postCommitActionCheckpoint;

    private void reopenForAttempt() {
      if (opened) {
        resetForReplay();
      } else {
        openCollectors();
        opened = true;
      }
    }

    /** First attempt: take ownership of any collector not already open and checkpoint the rest. */
    private void openCollectors() {
      rdfCheckpoint = RdfTagUpdater.checkpoint();
      lineageEsCheckpoint = LineageUtil.checkpoint();
      searchWriteCheckpoint = SearchRepository.searchWriteCheckpoint();
      postCommitActionCheckpoint = PostCommitActionQueue.checkpoint();
      ownsRdf = RdfTagUpdater.beginDeferral();
      ownsLineageEs = LineageUtil.beginLineageDeferral();
      ownsSearchWrite = SearchRepository.beginSearchWriteDeferral();
      ownsCache = beginCacheInvalidationDeferral();
      ownsPostCommitActions = PostCommitActionQueue.begin();
    }

    /**
     * Deadlock replay: clear an owned collector outright, but for a collector owned by an outer
     * scope only roll back this flush's own contributions (back to the entry checkpoint) so the
     * inner replay never double-enqueues into the outer owner's collector. The cache collector
     * de-duplicates by (type, id), so re-recording a key on replay is idempotent and needs no
     * checkpoint; it keeps the abandoned attempt's keys, which are evicted with the final attempt's.
     */
    private void resetForReplay() {
      if (ownsRdf) {
        RdfTagUpdater.clearDeferred();
        RdfTagUpdater.beginDeferral();
      } else {
        RdfTagUpdater.rollbackToCheckpoint(rdfCheckpoint);
      }
      if (ownsLineageEs) {
        LineageUtil.clearLineageDeferred();
        LineageUtil.beginLineageDeferral();
      } else {
        LineageUtil.rollbackToCheckpoint(lineageEsCheckpoint);
      }
      if (ownsSearchWrite) {
        SearchRepository.clearSearchWriteDeferred();
        SearchRepository.beginSearchWriteDeferral();
      } else {
        SearchRepository.rollbackSearchWriteToCheckpoint(searchWriteCheckpoint);
      }
      if (ownsPostCommitActions) {
        PostCommitActionQueue.clear();
        PostCommitActionQueue.begin();
      } else {
        PostCommitActionQueue.rollbackToCheckpoint(postCommitActionCheckpoint);
      }
    }

    private void finish(boolean committed) {
      if (committed) {
        drain();
      } else {
        clear();
      }
    }

    /**
     * Drain all post-commit externals synchronously on the request thread: Cache-L2 invalidation
     * first (so the next GET-by-id/by-name rebuilds fresh from DB), then the RDF / lineage-ES /
     * rename-cascade search rewrites. Running inline post-commit keeps search and lineage
     * read-your-write visible by the time the request returns. Every collector's thread-local is
     * removed UP FRONT and each run step is guarded, so one failing step (e.g. a Redis round trip in
     * {@code drainCacheInvalidations}) can never strand a later collector's thread-local on a reused
     * request thread, which would otherwise silently drop the next request's deferred writes.
     */
    private void drain() {
      List<Runnable> rdfClosures = ownsRdf ? RdfTagUpdater.drainDeferredToList() : List.of();
      List<LineageUtil.DeferredLineageEsWrite> lineageClosures =
          ownsLineageEs ? LineageUtil.drainLineageDeferred() : List.of();
      List<SearchRepository.DeferredSearchWrite> searchClosures =
          ownsSearchWrite ? SearchRepository.drainSearchWriteDeferred() : List.of();
      List<Runnable> postCommitActions =
          ownsPostCommitActions ? PostCommitActionQueue.drain() : List.of();
      if (ownsCache) {
        runGuarded(EntityRepository::drainCacheInvalidations);
      }
      runGuarded(() -> RdfTagUpdater.runDeferredClosures(rdfClosures));
      runGuarded(() -> runLineageEsClosures(lineageClosures));
      runGuarded(() -> runSearchWriteClosures(searchClosures));
      runGuarded(() -> PostCommitActionQueue.run(postCommitActions));
    }

    private void clear() {
      if (ownsRdf) {
        RdfTagUpdater.clearDeferred();
      }
      if (ownsLineageEs) {
        LineageUtil.clearLineageDeferred();
      }
      if (ownsSearchWrite) {
        SearchRepository.clearSearchWriteDeferred();
      }
      if (ownsPostCommitActions) {
        PostCommitActionQueue.clear();
      }
      if (ownsCache) {
        runGuarded(EntityRepository::drainCacheInvalidations);
      }
    }
  }

  private static void runGuarded(Runnable drainStep) {
    try {
      drainStep.run();
    } catch (Exception e) {
      LOG.error("Deferral drain step failed", e);
    }
  }

  /**
   * Run the rename/move/domain-change cascade ES rewrites that were captured during the wrapped
   * transaction, now that it has committed. A failure is recoverable from the committed DB rows, so
   * — for the closures that carry an entity locator — enqueue that entity to the durable, entity-keyed
   * search-index retry outbox instead of losing the cascade rewrite. Closures whose underlying {@code
   * SearchRepository.update*} method already self-enqueues on failure carry a {@code null} locator,
   * so the catch only logs and the inner enqueue stands.
   */
  private void runSearchWriteClosures(List<SearchRepository.DeferredSearchWrite> closures) {
    for (SearchRepository.DeferredSearchWrite closure : closures) {
      try {
        closure.run();
      } catch (Exception e) {
        enqueueSearchWriteRetry(closure, e);
      }
    }
  }

  private void enqueueSearchWriteRetry(
      SearchRepository.DeferredSearchWrite closure, Exception failure) {
    LOG.warn(
        "Deferred search-index cascade {} failed for {}; enqueuing retry",
        closure.operation(),
        entityType,
        failure);
    if (closure.entityId() != null || !nullOrEmpty(closure.entityFqn())) {
      SearchIndexRetryQueue.enqueue(
          closure.entityId(),
          closure.entityFqn(),
          closure.entityType() == null ? "" : closure.entityType(),
          SearchIndexRetryQueue.failureReason(closure.operation(), failure));
    }
  }

  private void runLineageEsClosures(List<LineageUtil.DeferredLineageEsWrite> closures) {
    for (LineageUtil.DeferredLineageEsWrite closure : closures) {
      try {
        closure.run();
      } catch (Exception e) {
        enqueueLineageEsRetry(closure.toEntity(), e);
      }
    }
  }

  /**
   * The DB lineage rows are committed but the post-commit ES {@code updateLineage}/{@code
   * updateChildren} round trip failed. Enqueue the affected entity to the durable, entity-keyed
   * search-index retry outbox so its document (which carries the lineage edges) is rebuilt from the
   * source-of-truth DB rows on retry — matching the direct entity-index recovery path — instead of
   * losing the edge with only a log line.
   */
  private void enqueueLineageEsRetry(EntityReference toEntity, Exception failure) {
    LOG.warn("Deferred lineage-ES update failed for {}; enqueuing retry", entityType, failure);
    if (toEntity != null) {
      String toId = toEntity.getId() != null ? toEntity.getId().toString() : null;
      SearchIndexRetryQueue.enqueue(
          toId,
          toEntity.getFullyQualifiedName(),
          toEntity.getType(),
          SearchIndexRetryQueue.failureReason("lineage", failure));
    }
  }

  private List<T> createManyEntities(List<T> entities) {
    String impersonatedBy = ImpersonationContext.getImpersonatedBy();
    entities.forEach(entity -> entity.setImpersonatedBy(impersonatedBy));
    entities.forEach(this::evaluateRulesDeferredUntilInherited);
    entities.forEach(this::setCreationAudit);
    createManyEntitiesFlush(entities);
    try (var ignored = phase("postCreate")) {
      postCreate(entities);
    }

    return entities;
  }

  private void createManyEntitiesFlush(List<T> entities) {
    // Each chunk commits on its own, so each stores its own held terms with its entities.
    List<List<HeldTerm>> heldTerms = new ArrayList<>();
    entities.forEach(entity -> heldTerms.add(holdUnapprovedGlossaryTerms(null, entity)));
    entities.forEach(this::assignInitialEntityStatus);
    for (int start = 0; start < entities.size(); start += BULK_CREATE_TXN_CHUNK_SIZE) {
      int end = Math.min(start + BULK_CREATE_TXN_CHUNK_SIZE, entities.size());
      List<T> chunk = entities.subList(start, end);
      List<List<HeldTerm>> chunkHeldTerms = heldTerms.subList(start, end);
      try {
        flushInOneTransaction(
            chunk,
            () -> {
              createManyEntitiesFlushBody(chunk);
              for (int i = 0; i < chunk.size(); i++) {
                storePendingGlossaryTerms(chunkHeldTerms.get(i), chunk.get(i).getUpdatedBy());
              }
            });
      } catch (RuntimeException e) {
        // The rollback dropped this chunk's pending rows and later chunks never ran, and callers
        // retry or fall back with these same entities: give them their terms back so that write
        // holds them again.
        restoreHeldTerms(
            entities.subList(start, entities.size()), heldTerms.subList(start, entities.size()));
        throw e;
      }
    }
    try (var ignored = phase("setInheritedFields")) {
      setInheritedFields(entities, new Fields(allowedFields));
    }
  }

  private void restoreHeldTerms(List<T> entities, List<List<HeldTerm>> heldTerms) {
    for (int i = 0; i < entities.size(); i++) {
      TaggedEntity tagged =
          new TaggedEntity(entities.get(i), taggedFieldContainers(entities.get(i)));
      heldTerms
          .get(i)
          .forEach(
              held ->
                  ApprovedGlossaryTermGuard.addToTargets(
                      tagged,
                      Map.of(FullyQualifiedName.buildHash(held.targetFqn()), held.label())));
    }
  }

  private void createManyEntitiesFlushBody(List<T> entities) {
    try (var ignored = phase("storeEntities")) {
      storeEntities(entities);
      storeExtensions(entities);
      storeColumnExtensionsOf(entities);
    }
    try (var ignored = phase("storeRelationships")) {
      storeRelationshipsInternal(entities);
    }
  }

  private static final List<String> FIELDS_STORED_AS_RELATIONSHIPS =
      List.of(
          "href",
          "owners",
          "children",
          "tags",
          "domains",
          "dataProducts",
          "dataContract",
          "followers",
          "experts",
          "reviewers",
          "certification");

  /** The top-level fields stored in the entity's own row, which a PUT or an import rewrites. */
  public Set<String> getStoredFieldNames(UUID id) {
    Set<String> names = new HashSet<>();
    String json = dao.findById(dao.getTableName(), id, dao.getCondition(ALL));
    if (json != null) {
      JsonUtils.readTree(json).fieldNames().forEachRemaining(names::add);
    }
    return names;
  }

  /** Relationship fields a human PUT replaces with what it sends, so leaving one out clears it. */
  public Set<String> getRelationsReplacedByPut() {
    return Set.of(FIELD_REVIEWERS, FIELD_EXPERTS, FIELD_DATA_PRODUCTS, FIELD_CERTIFICATION);
  }

  /** Stored fields a human PUT keeps when it leaves them out. */
  public Set<String> getFieldsKeptByPut() {
    return Set.of(FIELD_STYLE, FIELD_LIFE_CYCLE, FIELD_ENTITY_STATUS, FIELD_EXTENSION);
  }

  /** Relationship fields a CSV import replaces with the row's values. */
  public Set<String> getRelationsReplacedByImport() {
    return Set.of(FIELD_TAGS, FIELD_OWNERS, FIELD_DOMAINS, FIELD_REVIEWERS, FIELD_DATA_PRODUCTS);
  }

  /**
   * Relations an approval can hold that the entity's JSON does not carry, such as a data product's
   * ports. A change request names them as list fields of the entity.
   * ADR:2026-10-19-a-data-product-port-change-is-held-as-a-list-field-of-the-data-product
   */
  public Set<String> getStagedRelationFields() {
    return Set.of();
  }

  /** Adds {@code fields}, relations of {@link #getStagedRelationFields()}, to the entity's JSON. */
  public void addStagedRelations(
      final ObjectNode entityJson, final UUID entityId, final Set<String> fields) {
    // Entities without staged relations carry everything a change request names in their JSON.
  }

  /** Refuses, without saving anything, staged relation changes that can no longer be made. */
  public void validateStagedRelations(final UUID entityId, final List<MutationOp> ops) {
    throw new IllegalArgumentException(
        "%s has no relations an approval can hold".formatted(entityType));
  }

  /**
   * Publishes approved changes of staged relations, as {@code requestedBy} would have. {@code
   * withFieldChanges}: the same approval has just published field changes, which the relation
   * changes join in the entity's change description.
   */
  public void applyStagedRelations(
      final UUID entityId,
      final List<MutationOp> ops,
      final String requestedBy,
      final boolean withFieldChanges) {
    throw new IllegalArgumentException(
        "%s has no relations an approval can hold".formatted(entityType));
  }

  protected List<String> getFieldsStrippedFromStorageJson() {
    return Collections.emptyList();
  }

  /**
   * A parent reference kept in a child's stored JSON carries the parent's name, displayName and
   * description from when the child was last written. Re-read it so a parent renamed since then
   * shows its current labels; a parent that is gone keeps its stored copy
   * (ADR:2026-11-27-stored-parent-references-are-resolved-on-read).
   */
  protected static EntityReference currentReference(EntityReference storedReference) {
    EntityReference current = storedReference;
    if (storedReference != null && storedReference.getId() != null) {
      try {
        current =
            Entity.getEntityReferenceById(storedReference.getType(), storedReference.getId(), ALL);
      } catch (EntityNotFoundException e) {
        LOG.debug("Stored parent reference not found, keeping stored copy: {}", e.getMessage());
      }
    }
    return current;
  }

  /**
   * Bulk form of {@link #currentReference}: one query per parent type for the parents of a page of
   * entities. A field can point at several types (a data contract's entity), so ids are grouped by
   * the type each stored reference names.
   */
  protected static <E> void refreshStoredReferences(
      List<E> entities,
      Function<E, EntityReference> getter,
      BiConsumer<E, EntityReference> setter) {
    final Map<String, Set<UUID>> parentIdsByType = new HashMap<>();
    entities.stream()
        .map(getter)
        .filter(EntityRepository::isResolvableReference)
        .forEach(
            ref ->
                parentIdsByType
                    .computeIfAbsent(ref.getType(), type -> new LinkedHashSet<>())
                    .add(ref.getId()));
    final Map<UUID, EntityReference> currentById = new HashMap<>();
    parentIdsByType.forEach(
        (type, ids) ->
            Entity.getEntityReferencesByIds(type, List.copyOf(ids), ALL)
                .forEach(ref -> currentById.put(ref.getId(), ref)));
    entities.forEach(
        entity -> {
          final EntityReference stored = getter.apply(entity);
          if (isResolvableReference(stored)) {
            setter.accept(entity, currentById.getOrDefault(stored.getId(), stored));
          }
        });
  }

  // A reference whose type has no repository (a pseudo-type) keeps its stored copy instead of
  // failing the whole read.
  private static boolean isResolvableReference(EntityReference reference) {
    return reference != null
        && reference.getId() != null
        && reference.getType() != null
        && Entity.hasEntityRepository(reference.getType());
  }

  /**
   * A parent reference an entity keeps in its stored JSON
   * (ADR:2026-11-27-stored-parent-references-are-resolved-on-read). {@code readsReferenceRow} reads
   * a single entity's parent with the reference-only query instead of the entity cache, for parents
   * whose JSON can be large (a data contract's table): the cache holds JSON, and rebuilding the
   * reference from it deserializes the whole parent.
   */
  public record StoredParentReference<E>(
      Function<E, EntityReference> getter,
      BiConsumer<E, EntityReference> setter,
      boolean readsReferenceRow) {
    public StoredParentReference(
        Function<E, EntityReference> getter, BiConsumer<E, EntityReference> setter) {
      this(getter, setter, false);
    }
  }

  /**
   * The parent references this entity keeps in its stored JSON. Every read replaces them with the
   * parent's current reference: {@link #setFieldsInternal} for one entity and the default {@link
   * #setFieldsInBulk(Fields, List)} for a page. A repository that overrides the bulk method without
   * calling it keeps the declared references current itself (StoredParentReferenceCoverageTest
   * lists those repositories and the test that covers each).
   */
  protected List<StoredParentReference<T>> getStoredParentReferences() {
    return List.of();
  }

  protected final void refreshStoredParentReferences(List<T> entities) {
    getStoredParentReferences()
        .forEach(parent -> refreshStoredReferences(entities, parent.getter(), parent.setter()));
  }

  private void refreshStoredParentReferences(T entity) {
    for (StoredParentReference<T> parent : getStoredParentReferences()) {
      if (parent.readsReferenceRow()) {
        refreshStoredReferences(List.of(entity), parent.getter(), parent.setter());
      } else if (isResolvableReference(parent.getter().apply(entity))) {
        parent.setter().accept(entity, currentReference(parent.getter().apply(entity)));
      }
    }
  }

  protected ObjectNode storageJsonNode(T entity) {
    ObjectNode node = (ObjectNode) JsonUtils.valueToTree(entity);
    node.remove(FIELDS_STORED_AS_RELATIONSHIPS);
    // Reference values live in custom_property_reference only; reads mask this copy anyway.
    if (node.get(FIELD_EXTENSION) instanceof ObjectNode extension) {
      CustomPropertyReferences.extractReferences(extension, referenceTyped());
    }
    if (CustomPropertyReferences.columnTypeOf(entityType) != null) {
      stripColumnReferences(node.get("columns"));
    }
    List<String> extraStrippedFields = getFieldsStrippedFromStorageJson();
    if (!nullOrEmpty(extraStrippedFields)) {
      node.remove(extraStrippedFields);
    }
    return node;
  }

  /** Applies entity-specific preparation to ordinary, conditional, and bulk storage writes. */
  protected T prepareForStorage(T entity) {
    return entity;
  }

  protected boolean isStoragePreparationSideEffecting() {
    return false;
  }

  protected String serializeForStorage(T entity) {
    return JsonStorageUtils.sanitizeNulCharacters(
        storageJsonNode(prepareForStorage(entity)).toString());
  }

  /** Fields of this entity type that no version shows, besides the ones its schema masks. */
  protected List<String> getFieldsHiddenFromHistory() {
    return Collections.emptyList();
  }

  /**
   * Fields its schema masks that its versions still hold. A mask keeps a field out of change
   * events. A version is read through the entity's own endpoints, which decide who may read it, so
   * an entity whose masked field is its content, such as the operations of a draft, keeps it there.
   */
  protected List<String> getMaskedFieldsShownInHistory() {
    return Collections.emptyList();
  }

  /** Stores each entity as the version it was before an update. The only writer of versions. */
  protected final void storeVersions(final List<T> originals) {
    storeVersions(versionRows(originals));
  }

  /**
   * The rows {@link #storeVersions(List)} writes, column by column. Only {@link #versionRows} builds
   * them, so every stored version goes through {@link #serializeForVersionHistory}.
   */
  private record VersionRows(List<UUID> ids, List<String> extensions, List<String> jsons) {}

  /** Serializes the versions ahead of the write, so a caller can keep that work out of its transaction. */
  private VersionRows versionRows(final List<T> originals) {
    final List<UUID> ids = new ArrayList<>(originals.size());
    final List<String> extensions = new ArrayList<>(originals.size());
    final List<String> jsons = new ArrayList<>(originals.size());
    for (T original : originals) {
      ids.add(original.getId());
      extensions.add(EntityUtil.getVersionExtension(entityType, original.getVersion()));
      jsons.add(serializeForVersionHistory(original));
    }
    return new VersionRows(ids, extensions, jsons);
  }

  private void storeVersions(final VersionRows rows) {
    if (!rows.ids().isEmpty()) {
      daoCollection
          .entityExtensionDAO()
          .insertMany(rows.ids(), rows.extensions(), entityType, rows.jsons());
    }
  }

  /** The copy of an entity a version stores, before the fields no version shows leave it. */
  protected T prepareForVersionHistory(final T entity) {
    return entity;
  }

  final String serializeForVersionHistory(final T entity) {
    return withoutFieldsHiddenFromHistory(JsonUtils.pojoToJson(prepareForVersionHistory(entity)));
  }

  /**
   * Fields no version of this entity shows: the ones its schema marks secret as a whole, and the
   * ones its repository hides. Versions are stored without them, and every read of a version or of
   * the entity history leaves them out, older rows included. A field that only holds secrets inside
   * it, such as a service connection, stays; its resource masks those secrets for each caller.
   */
  private List<String> fieldsHiddenFromHistory() {
    final List<String> hidden = new ArrayList<>(MaskedFields.wholeFieldsOf(entityClass));
    hidden.removeAll(getMaskedFieldsShownInHistory());
    hidden.addAll(getFieldsHiddenFromHistory());
    return hidden;
  }

  private String withoutFieldsHiddenFromHistory(final String versionJson) {
    final List<String> hidden = fieldsHiddenFromHistory();
    final ObjectNode node =
        nullOrEmpty(hidden) ? null : (ObjectNode) JsonUtils.readTree(versionJson);
    return node == null ? versionJson : node.remove(hidden).toString();
  }

  private T withoutFieldsHiddenFromHistory(final T entity) {
    return nullOrEmpty(fieldsHiddenFromHistory())
        ? entity
        : JsonUtils.readValue(
            withoutFieldsHiddenFromHistory(JsonUtils.pojoToJson(entity)), entityClass);
  }

  // A stored version has no hidden fields, so one read back to merge a session's edits takes the
  // current values: otherwise the merged change would report them as changed.
  private String withHiddenFieldsOf(final T current, final String versionJson) {
    final List<String> hidden = fieldsHiddenFromHistory();
    final boolean shouldRestore = versionJson != null && !nullOrEmpty(hidden);
    final ObjectNode version = shouldRestore ? (ObjectNode) JsonUtils.readTree(versionJson) : null;
    if (shouldRestore) {
      final JsonNode currentNode = JsonUtils.valueToTree(current);
      hidden.stream()
          .filter(currentNode::hasNonNull)
          .forEach(field -> version.set(field, currentNode.get(field)));
    }
    return shouldRestore ? version.toString() : versionJson;
  }

  @Transaction
  protected void store(T entity, boolean update) {
    store(entity, update, null);
  }

  protected EntityDAO<T> entityDAOForWrite() {
    return dao;
  }

  protected void store(T entity, boolean update, Double expectedVersion) {
    EntityDAO<T> writeDAO = entityDAOForWrite();
    if (update && expectedVersion != null && isStoragePreparationSideEffecting()) {
      lockAndValidateVersion(writeDAO, entity, expectedVersion);
    }
    String json = serializeForStorage(entity);

    if (update) {
      if (expectedVersion != null) {
        int rowsUpdated =
            writeDAO.updateWithVersion(
                writeDAO.getTableName(),
                writeDAO.getNameHashColumn(),
                entity.getFullyQualifiedName(),
                entity.getId().toString(),
                json,
                expectedVersion.toString());

        if (rowsUpdated == 0) {
          RequestEntityCache.invalidate(entityType, entity.getId(), entity.getFullyQualifiedName());
          throw new PreconditionFailedException(
              "The entity has been modified by another user. Please refresh and retry.");
        }
        LOG.info(
            "Updated {}:{}:{} with version check (expected: {}, actual: {})",
            entityType,
            entity.getId(),
            entity.getFullyQualifiedName(),
            expectedVersion,
            entity.getVersion());
      } else {
        writeDAO.update(entity.getId(), entity.getFullyQualifiedName(), json);
        LOG.info("Updated {}:{}:{}", entityType, entity.getId(), entity.getFullyQualifiedName());
      }
      invalidate(entity);
    } else {
      writeDAO.insert(
          writeDAO.getTableName(),
          writeDAO.getNameHashColumn(),
          entity.getFullyQualifiedName(),
          json);
      LOG.info("Created {}:{}:{}", entityType, entity.getId(), entity.getFullyQualifiedName());
    }
  }

  private void lockAndValidateVersion(EntityDAO<T> writeDAO, T entity, Double expectedVersion) {
    // Secret preparation can mutate an external vault before the conditional SQL update.
    String currentVersion =
        writeDAO.findVersionByIdForUpdate(writeDAO.getTableName(), entity.getId());
    if (!expectedVersion.toString().equals(currentVersion)) {
      RequestEntityCache.invalidate(entityType, entity.getId(), entity.getFullyQualifiedName());
      throw new PreconditionFailedException(
          "The entity has been modified by another user. Please refresh and retry.");
    }
  }

  protected void storeMany(List<T> entities) {
    List<String> fqns = new ArrayList<>(entities.size());
    List<String> jsons = new ArrayList<>(entities.size());
    for (T entity : entities) {
      fqns.add(entity.getFullyQualifiedName());
      jsons.add(serializeForStorage(entity));
    }
    EntityDAO<T> writeDAO = entityDAOForWrite();
    writeDAO.insertMany(writeDAO.getTableName(), writeDAO.getNameHashColumn(), fqns, jsons);
  }

  protected void updateMany(List<T> entities) {
    List<String> fqns = new ArrayList<>(entities.size());
    List<UUID> ids = new ArrayList<>(entities.size());
    List<String> jsons = new ArrayList<>(entities.size());
    for (T entity : entities) {
      fqns.add(entity.getFullyQualifiedName());
      ids.add(entity.getId());
      jsons.add(serializeForStorage(entity));
    }
    EntityDAO<T> writeDAO = entityDAOForWrite();
    writeDAO.updateMany(writeDAO.getTableName(), writeDAO.getNameHashColumn(), fqns, ids, jsons);
  }

  @Transaction
  protected void storeTimeSeries(
      String fqn, String extension, String jsonSchema, String entityJson) {
    daoCollection.entityExtensionTimeSeriesDao().insert(fqn, extension, jsonSchema, entityJson);
  }

  @Transaction
  public final String getExtensionAtTimestamp(String fqn, String extension, Long timestamp) {
    return daoCollection
        .entityExtensionTimeSeriesDao()
        .getExtensionAtTimestamp(fqn, extension, timestamp);
  }

  public final String getLatestExtensionFromTimeSeries(String fqn, String extension) {
    return daoCollection.entityExtensionTimeSeriesDao().getLatestExtension(fqn, extension);
  }

  public final Map<String, String> getLatestExtensionFromTimeSeriesBatch(
      List<String> fqnHashes, String extension) {
    return daoCollection
        .entityExtensionTimeSeriesDao()
        .getLatestExtensionBatch(fqnHashes, extension);
  }

  public final Map<String, List<String>> getLatestExtensionsFromTimeSeriesBatch(
      List<String> fqnHashes, String extension, int limit) {
    return daoCollection
        .entityExtensionTimeSeriesDao()
        .getLatestExtensionsBatch(fqnHashes, extension, limit);
  }

  public final List<String> getResultsFromAndToTimestamps(
      String fullyQualifiedName, String extension, Long startTs, Long endTs) {
    return getResultsFromAndToTimestamps(
        fullyQualifiedName, extension, startTs, endTs, EntityTimeSeriesDAO.OrderBy.DESC);
  }

  public final List<String> getResultsFromAndToTimestamps(
      String fqn, String extension, Long startTs, Long endTs, EntityTimeSeriesDAO.OrderBy orderBy) {
    return daoCollection
        .entityExtensionTimeSeriesDao()
        .listBetweenTimestampsByOrder(fqn, extension, startTs, endTs, orderBy);
  }

  public final List<String> getResultsFromAndToTimestampsWithLimit(
      String fqn,
      String extension,
      Long startTs,
      Long endTs,
      EntityTimeSeriesDAO.OrderBy orderBy,
      int limit) {
    return daoCollection
        .entityExtensionTimeSeriesDao()
        .listBetweenTimestampsByOrderWithLimit(fqn, extension, startTs, endTs, orderBy, limit);
  }

  @Transaction
  public ResultList<T> getEntitiesWithTestSuite(
      ListFilter filter, Integer limit, String offset, Fields fields) {
    CollectionDAO.TestSuiteDAO testSuiteDAO = daoCollection.testSuiteDAO();
    return listWithOffset(
        (filterParam, limitParam, offsetParam) ->
            testSuiteDAO.listEntitiesWithTestsuite(
                filterParam, dao.getTableName(), entityType, limitParam, offsetParam),
        (filterParam) -> testSuiteDAO.countEntitiesWithTestsuite(filterParam, entityType),
        filter,
        limit,
        offset,
        false,
        fields,
        null);
  }

  @Transaction
  public final void deleteExtensionAtTimestamp(String fqn, String extension, Long timestamp) {
    daoCollection.entityExtensionTimeSeriesDao().deleteAtTimestamp(fqn, extension, timestamp);
  }

  @Transaction
  public final void deleteExtensionBeforeTimestamp(String fqn, String extension, Long timestamp) {
    daoCollection.entityExtensionTimeSeriesDao().deleteBeforeTimestamp(fqn, extension, timestamp);
  }

  /**
   * Public utility method to validate custom properties extension for any entity type.
   * This method can be used by other repositories that need to validate extensions
   * without extending EntityRepository.
   */
  public static void validateExtension(Object extension, String entityTypeName) {
    if (extension == null) {
      return;
    }

    JsonNode jsonNode = JsonUtils.valueToTree(extension);
    Iterator<Entry<String, JsonNode>> customFields = jsonNode.fields();

    while (customFields.hasNext()) {
      Entry<String, JsonNode> entry = customFields.next();
      String fieldName = entry.getKey();
      JsonNode fieldValue = entry.getValue();

      // Validate that the custom property exists for this entity type
      Schema jsonSchema = TypeRegistry.instance().getSchema(entityTypeName, fieldName);
      if (jsonSchema == null) {
        throw new IllegalArgumentException(CatalogExceptionMessage.unknownCustomField(fieldName));
      }

      // Validate against JSON schema - this handles all validation including type-specific rules
      List<Error> validationMessages = jsonSchema.validate(fieldValue);
      if (!validationMessages.isEmpty()) {
        throw new IllegalArgumentException(
            CatalogExceptionMessage.jsonValidationError(fieldName, validationMessages.toString()));
      }
    }
  }

  public static Object validateAndTransformExtension(Object extension, String entityTypeName) {
    if (extension == null) {
      return null;
    }

    // Validate custom properties existence and schema compliance
    validateExtension(extension, entityTypeName);

    // Apply property type-specific transformations (date formatting, enum sorting, etc.)
    JsonNode extensionNode = JsonUtils.valueToTree(extension);
    if (!extensionNode.isObject()) {
      return null;
    }
    ObjectNode jsonNode = (ObjectNode) extensionNode;
    Iterator<Entry<String, JsonNode>> customFields = jsonNode.fields();

    while (customFields.hasNext()) {
      Entry<String, JsonNode> entry = customFields.next();
      String fieldName = entry.getKey();
      JsonNode fieldValue = entry.getValue();

      String customPropertyType = TypeRegistry.getCustomPropertyType(entityTypeName, fieldName);
      String propertyConfig = TypeRegistry.getCustomPropertyConfig(entityTypeName, fieldName);

      switch (customPropertyType) {
        case "date-cp", "dateTime-cp", "time-cp" -> {
          String formattedValue =
              getFormattedDateTimeField(
                  fieldValue.textValue(), customPropertyType, propertyConfig, fieldName);
          jsonNode.put(fieldName, formattedValue);
        }
        case "table-cp" -> validateTableType(fieldValue, propertyConfig, fieldName);
        case "enum" -> {
          validateEnumKeys(fieldName, fieldValue, propertyConfig);
          List<String> enumValues =
              StreamSupport.stream(fieldValue.spliterator(), false)
                  .map(JsonNode::asText)
                  .sorted()
                  .collect(Collectors.toList());
          jsonNode.set(fieldName, JsonUtils.valueToTree(enumValues));
        }
        case "hyperlink-cp" -> validateHyperlinkUrl(fieldValue, fieldName);
        case "entityReference" -> validateCustomPropertyEntityReference(fieldValue, fieldName);
        case "entityReferenceList" -> validateCustomPropertyEntityReferenceList(
            fieldValue, fieldName);
        default -> {}
      }
    }

    return JsonUtils.treeToValue(jsonNode, Object.class);
  }

  protected void validateExtension(T entity, boolean update) {
    // Validate complete extension field only on POST
    if (entity.getExtension() == null || update) {
      return;
    }

    Object transformedExtension = validateAndTransformExtension(entity.getExtension(), entityType);
    entity.setExtension(transformedExtension);
  }

  /** A hyperlink custom property's URL must use http or https; the CSV import checks it too. */
  public static void validateHyperlinkUrl(JsonNode fieldValue, String fieldName) {
    if (fieldValue == null || fieldValue.isNull()) {
      return;
    }
    JsonNode urlNode = fieldValue.get("url");
    if (urlNode == null || urlNode.isNull() || urlNode.asText().isEmpty()) {
      return;
    }
    String url = urlNode.asText();
    try {
      java.net.URI uri = new java.net.URI(url);
      String scheme = uri.getScheme();
      if (scheme == null
          || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
        throw new IllegalArgumentException(
            String.format(
                "Invalid URL protocol for field '%s': URL must use http or https protocol",
                fieldName));
      }
    } catch (java.net.URISyntaxException e) {
      throw new IllegalArgumentException(
          String.format("Invalid URL format for field '%s': %s", fieldName, e.getMessage()));
    }
  }

  private static String getFormattedDateTimeField(
      String fieldValue, String customPropertyType, String propertyConfig, String fieldName) {
    DateTimeFormatter formatter;

    try {
      return switch (customPropertyType) {
        case "date-cp" -> {
          DateTimeFormatter inputFormatter =
              DateTimeFormatter.ofPattern(propertyConfig, Locale.ENGLISH);
          TemporalAccessor date = inputFormatter.parse(fieldValue);
          DateTimeFormatter outputFormatter =
              DateTimeFormatter.ofPattern(propertyConfig, Locale.ENGLISH);
          yield outputFormatter.format(date);
        }
        case "dateTime-cp" -> {
          formatter = DateTimeFormatter.ofPattern(propertyConfig);
          LocalDateTime dateTime = LocalDateTime.parse(fieldValue, formatter);
          yield dateTime.format(formatter);
        }
        case "time-cp" -> {
          formatter = DateTimeFormatter.ofPattern(propertyConfig);
          LocalTime time = LocalTime.parse(fieldValue, formatter);
          yield time.format(formatter);
        }
        default -> throw new IllegalArgumentException(
            "Unsupported customPropertyType: " + customPropertyType);
      };
    } catch (DateTimeParseException e) {
      throw new IllegalArgumentException(
          CatalogExceptionMessage.dateTimeValidationError(fieldName, propertyConfig));
    }
  }

  private static void validateTableType(
      JsonNode fieldValue, String propertyConfig, String fieldName) {
    TableConfig tableConfig =
        JsonUtils.convertValue(JsonUtils.readTree(propertyConfig), TableConfig.class);
    org.openmetadata.schema.type.customProperties.Table tableValue =
        JsonUtils.convertValue(
            JsonUtils.readTree(String.valueOf(fieldValue)),
            org.openmetadata.schema.type.customProperties.Table.class);
    Set<String> configColumns = tableConfig.getColumns();

    try {
      JsonUtils.validateJsonSchema(
          tableValue, org.openmetadata.schema.type.customProperties.Table.class);

      Set<String> fieldColumns = new HashSet<>();
      fieldValue.get("columns").forEach(column -> fieldColumns.add(column.asText()));

      Set<String> undefinedColumns = new HashSet<>(fieldColumns);
      undefinedColumns.removeAll(configColumns);
      if (!undefinedColumns.isEmpty()) {
        throw new IllegalArgumentException(
            "Expected columns: "
                + configColumns
                + ", but found undefined columns: "
                + undefinedColumns);
      }

      Set<String> rowFieldNames = new HashSet<>();
      fieldValue.get("rows").forEach(row -> row.fieldNames().forEachRemaining(rowFieldNames::add));

      undefinedColumns = new HashSet<>(rowFieldNames);
      undefinedColumns.removeAll(configColumns);
      if (!undefinedColumns.isEmpty()) {
        throw new IllegalArgumentException("Rows contain undefined columns: " + undefinedColumns);
      }
    } catch (ConstraintViolationException e) {
      String validationErrors =
          e.getConstraintViolations().stream()
              .map(violation -> violation.getPropertyPath() + " " + violation.getMessage())
              .collect(Collectors.joining(", "));

      throw new IllegalArgumentException(
          CatalogExceptionMessage.jsonValidationError(fieldName, validationErrors));
    }
  }

  public static void validateEnumKeys(
      String fieldName, JsonNode fieldValue, String propertyConfig) {
    JsonNode propertyConfigNode = JsonUtils.readTree(propertyConfig);
    EnumConfig config = JsonUtils.treeToValue(propertyConfigNode, EnumConfig.class);

    if (!config.getMultiSelect() && fieldValue.size() > 1) {
      throw new IllegalArgumentException(
          String.format("Only one value allowed for non-multiSelect %s property", fieldName));
    }
    Set<String> validValues = new HashSet<>(config.getValues());
    Set<String> fieldValues = new HashSet<>();
    fieldValue.forEach(value -> fieldValues.add(value.asText()));

    if (!validValues.containsAll(fieldValues)) {
      fieldValues.removeAll(validValues);
      throw new IllegalArgumentException(
          String.format("Values '%s' not supported for property %s", fieldValues, fieldName));
    }
  }

  public final void storeExtension(EntityInterface<?> entity) {
    ObjectNode fields = extensionFields(entity);
    ObjectNode references = CustomPropertyReferences.extractReferences(fields, referenceTyped());
    fields.fields().forEachRemaining(e -> storeCustomProperty(entity, e.getKey(), e.getValue()));
    if (!references.isEmpty()) {
      dropUnstored(entity, customPropertyReferences().write(entityScope(entity), references));
    }
  }

  /** The entity a write returns and indexes carries only the references that were stored. */
  private void dropUnstored(EntityInterface<?> entity, Set<String> dropped) {
    if (!dropped.isEmpty()) {
      entity.setExtension(
          CustomPropertyReferences.withoutTargets(
              entity.getExtension(), referenceTyped(), dropped));
    }
  }

  public final void storeExtensions(List<T> entities) {
    storeNonReferenceExtensions(entities);
    Map<CustomPropertyReferences.Scope, ObjectNode> references = new LinkedHashMap<>();
    for (T entity : entities) {
      ObjectNode values = referenceFields(entity);
      if (!values.isEmpty()) {
        references.put(entityScope(entity), values);
      }
    }
    Set<String> dropped = customPropertyReferences().writeMany(references);
    entities.forEach(entity -> dropUnstored(entity, dropped));
  }

  /**
   * Replaces a holder's stored values with the updated ones. Reference values are diffed against
   * their rows rather than deleted and re-inserted, so a retained reference is never re-proven.
   */
  final void replaceExtension(EntityInterface<?> original, EntityInterface<?> updated) {
    removeExtension(original);
    ObjectNode fields = extensionFields(updated);
    ObjectNode references = CustomPropertyReferences.extractReferences(fields, referenceTyped());
    fields.fields().forEachRemaining(e -> storeCustomProperty(updated, e.getKey(), e.getValue()));
    if (!references.isEmpty() || !referenceFields(original).isEmpty()) {
      dropUnstored(updated, customPropertyReferences().write(entityScope(updated), references));
    }
  }

  /** Bulk counterpart of {@link #replaceExtension}, for the import update path. */
  final void replaceExtensions(List<T> originals, List<T> updated) {
    removeExtensions(originals);
    storeNonReferenceExtensions(updated);
    Map<CustomPropertyReferences.Scope, ObjectNode> references = new LinkedHashMap<>();
    updated.forEach(entity -> references.put(entityScope(entity), referenceFields(entity)));
    Set<String> dropped = customPropertyReferences().writeMany(references);
    updated.forEach(entity -> dropUnstored(entity, dropped));
  }

  private void storeNonReferenceExtensions(List<T> entities) {
    List<UUID> entityIds = new ArrayList<>();
    List<String> fieldFQNs = new ArrayList<>();
    List<String> jsons = new ArrayList<>();
    for (EntityInterface<?> entity : entities) {
      ObjectNode fields = extensionFields(entity);
      CustomPropertyReferences.extractReferences(fields, referenceTyped());
      Iterator<Entry<String, JsonNode>> customFields = fields.fields();
      while (customFields.hasNext()) {
        Entry<String, JsonNode> entry = customFields.next();
        fieldFQNs.add(TypeRegistry.getCustomPropertyFQN(entityType, entry.getKey()));
        jsons.add(JsonUtils.pojoToJson(entry.getValue()));
        entityIds.add(entity.getId());
      }
    }
    storeCustomProperties(entityIds, fieldFQNs, jsons);
  }

  /** A copy of the entity's extension as an object node; empty when it has none. */
  private static ObjectNode extensionFields(EntityInterface<?> entity) {
    JsonNode node =
        entity.getExtension() == null ? null : JsonUtils.valueToTree(entity.getExtension());
    return node instanceof ObjectNode objectNode
        ? objectNode.deepCopy()
        : JsonUtils.getObjectNode();
  }

  private ObjectNode referenceFields(EntityInterface<?> entity) {
    return CustomPropertyReferences.extractReferences(extensionFields(entity), referenceTyped());
  }

  private Predicate<String> referenceTyped() {
    return CustomPropertyReferences.referencePropertiesOf(entityType);
  }

  private CustomPropertyReferences.Scope entityScope(EntityInterface<?> entity) {
    return new CustomPropertyReferences.Scope(
        entityType, entity.getId(), CustomPropertyReferences.ENTITY_LEVEL);
  }

  protected final CustomPropertyReferences customPropertyReferences() {
    return new CustomPropertyReferences(daoCollection);
  }

  /** Enrichment of a page served by the generic child-field endpoint. Default: none. */
  public ChildFieldPageReader.ChildPageEnricher childPageEnricher() {
    return ChildFieldPageReader.ChildPageEnricher.NONE;
  }

  /** Columns (or schema fields) whose extensions are persisted on initial create. Default: empty. */
  protected List<? extends ExtensibleFieldInterface> getColumnsForExtensionPersistence(T entity) {
    return Collections.emptyList();
  }

  /**
   * Replaces one column's stored value; the update path calls it for a changed column. Reference
   * properties go to their own rows, the rest to the column's {@code entity_extension} row.
   */
  protected final void storeColumnExtension(UUID entityId, ExtensibleFieldInterface column) {
    if (entityId == null
        || column == null
        || column.getExtension() == null
        || column.getFullyQualifiedName() == null) {
      return;
    }
    String extensionKey = FullyQualifiedName.buildHash(column.getFullyQualifiedName());
    ObjectNode references = storeColumnValues(entityId, extensionKey, column, true);
    if (CustomPropertyReferences.columnTypeOf(entityType) != null) {
      dropUnstored(
          column,
          customPropertyReferences().write(columnScope(entityId, extensionKey), references));
    }
  }

  private void dropUnstored(ExtensibleFieldInterface column, Set<String> dropped) {
    if (!dropped.isEmpty()) {
      column.setExtension(
          CustomPropertyReferences.withoutTargets(
              column.getExtension(), columnReferenceTyped(), dropped));
    }
  }

  /** Persists the values of new columns (and nested children); nothing is stored for them yet. */
  protected final void storeColumnExtensions(
      UUID entityId, List<? extends ExtensibleFieldInterface> columns) {
    if (entityId == null || columns == null || columns.isEmpty()) {
      return;
    }
    Map<CustomPropertyReferences.Scope, ObjectNode> references = new LinkedHashMap<>();
    for (ExtensibleFieldInterface column : EntityUtil.getFlattenedEntityField(columns)) {
      if (column.getExtension() == null || column.getFullyQualifiedName() == null) {
        continue;
      }
      String extensionKey = FullyQualifiedName.buildHash(column.getFullyQualifiedName());
      ObjectNode columnReferences = storeColumnValues(entityId, extensionKey, column, false);
      if (!columnReferences.isEmpty()) {
        references.put(columnScope(entityId, extensionKey), columnReferences);
      }
    }
    Set<String> dropped = customPropertyReferences().writeMany(references);
    EntityUtil.getFlattenedEntityField(columns).forEach(column -> dropUnstored(column, dropped));
  }

  /** Bulk create stores column values the way single create does. */
  private void storeColumnExtensionsOf(List<T> entities) {
    entities.forEach(
        entity -> storeColumnExtensions(entity.getId(), getColumnsForExtensionPersistence(entity)));
  }

  /** Removes everything stored for one column, such as a column the update dropped. */
  protected final void deleteColumnExtension(UUID entityId, String columnFqn) {
    String extensionKey = FullyQualifiedName.buildHash(columnFqn);
    daoCollection.entityExtensionDAO().delete(entityId, extensionKey);
    if (CustomPropertyReferences.columnTypeOf(entityType) != null) {
      customPropertyReferences().deleteColumn(entityId, extensionKey);
    }
  }

  /**
   * Removes everything stored for a dropped column and every column nested under it. Values are
   * keyed by FQN, so a nested row left behind would come back if the column were re-added.
   */
  protected final void deleteColumnTreeExtensions(
      UUID entityId, ExtensibleFieldInterface droppedColumn) {
    EntityUtil.getFlattenedEntityField(List.of(droppedColumn))
        .forEach(column -> deleteColumnExtension(entityId, column.getFullyQualifiedName()));
  }

  /**
   * Stores a column's non-reference values in its {@code entity_extension} row and returns its
   * reference values, name-only ones completed with their id. {@code replace} also deletes the row
   * when no non-reference value is left.
   */
  private ObjectNode storeColumnValues(
      UUID entityId, String extensionKey, ExtensibleFieldInterface column, boolean replace) {
    ObjectNode values = columnExtensionFields(column);
    ObjectNode references =
        CustomPropertyReferences.extractReferences(values, columnReferenceTyped());
    references.elements().forEachRemaining(EntityUtil::fillCustomPropertyReferenceIds);
    if (!values.isEmpty()) {
      daoCollection
          .entityExtensionDAO()
          .insert(
              entityId,
              extensionKey,
              TableRepository.COLUMN_EXTENSION_JSON_SCHEMA,
              values.toString());
    } else if (replace) {
      daoCollection.entityExtensionDAO().delete(entityId, extensionKey);
    }
    return references;
  }

  private static ObjectNode columnExtensionFields(ExtensibleFieldInterface column) {
    JsonNode node = JsonUtils.valueToTree(column.getExtension());
    return node instanceof ObjectNode objectNode
        ? objectNode.deepCopy()
        : JsonUtils.getObjectNode();
  }

  private Predicate<String> columnReferenceTyped() {
    return CustomPropertyReferences.columnReferencePropertiesOf(entityType);
  }

  private CustomPropertyReferences.Scope columnScope(UUID entityId, String columnKey) {
    return new CustomPropertyReferences.Scope(entityType, entityId, columnKey);
  }

  /** Reference values are kept out of the inline column copy; their rows are the only home. */
  protected final void stripColumnReferences(JsonNode columns) {
    if (!(columns instanceof ArrayNode columnArray)) {
      return;
    }
    for (JsonNode column : columnArray) {
      if (column instanceof ObjectNode columnNode) {
        if (columnNode.get(FIELD_EXTENSION) instanceof ObjectNode extension) {
          CustomPropertyReferences.extractReferences(extension, columnReferenceTyped());
          if (extension.isEmpty()) {
            columnNode.remove(FIELD_EXTENSION);
          }
        }
        stripColumnReferences(columnNode.get("children"));
      }
    }
  }

  /**
   * Bulk reads serve the inline column copy; reference values are merged in from their rows when
   * the caller asked for {@code extension}, and dropped otherwise.
   */
  protected final void applyColumnReferences(
      List<T> entities,
      Function<T, List<? extends ExtensibleFieldInterface>> columnsOf,
      boolean includeReferences) {
    String columnType = CustomPropertyReferences.columnTypeOf(entityType);
    if (columnType == null || nullOrEmpty(entities)) {
      return;
    }
    Map<UUID, Map<String, ObjectNode>> referencesByHolder =
        includeReferences
            ? customPropertyReferences().readColumns(columnType, entityIds(entities))
            : Map.of();
    Predicate<String> isReference = columnReferenceTyped();
    for (T entity : entities) {
      Map<String, ObjectNode> byColumn = referencesByHolder.getOrDefault(entity.getId(), Map.of());
      for (ExtensibleFieldInterface column :
          EntityUtil.getFlattenedEntityField(listOrEmpty(columnsOf.apply(entity)))) {
        ObjectNode values =
            column.getFullyQualifiedName() == null
                ? null
                : byColumn.get(FullyQualifiedName.buildHash(column.getFullyQualifiedName()));
        if (values != null || column.getExtension() != null) {
          column.setExtension(
              CustomPropertyReferences.withReferences(column.getExtension(), values, isReference));
        }
      }
    }
  }

  /**
   * Removes the stored values of every property the entity has. For reference properties this only
   * clears a legacy row left by the 2.1 migration; their rows are diffed by the next write.
   */
  public final void removeExtension(EntityInterface<?> entity) {
    extensionFields(entity)
        .fieldNames()
        .forEachRemaining(name -> removeCustomProperty(entity, name));
  }

  public final void removeExtensions(List<T> entities) {
    if (entities.isEmpty()) {
      return;
    }

    List<String> entityIds =
        entities.stream()
            .filter(entity -> entity.getExtension() != null)
            .map(entity -> entity.getId().toString())
            .toList();

    // Batch-delete only the entities' own custom-property rows (jsonSchema "customFieldSchema") in
    // one statement per chunk. deleteAllBatch() would delete EVERY entity_extension row for the id
    // -- including columnExtension rows -- so a bulk import update of a table that carries
    // table-level extension would silently wipe its column-level custom properties.
    if (!entityIds.isEmpty()) {
      daoCollection.entityExtensionDAO().deleteByJsonSchemaBatch(entityIds, "customFieldSchema");
    }
  }

  private void storeCustomProperty(EntityInterface<?> entity, String fieldName, JsonNode value) {
    String fieldFQN = TypeRegistry.getCustomPropertyFQN(entityType, fieldName);
    daoCollection
        .entityExtensionDAO()
        .insert(entity.getId(), fieldFQN, "customFieldSchema", JsonUtils.pojoToJson(value));
  }

  private void storeCustomProperties(
      List<UUID> uuids, List<String> fieldFQNs, List<String> values) {
    daoCollection.entityExtensionDAO().insertMany(uuids, fieldFQNs, "customFieldSchema", values);
  }

  private void removeCustomProperty(EntityInterface<?> entity, String fieldName) {
    String fieldFQN = TypeRegistry.getCustomPropertyFQN(entityType, fieldName);
    daoCollection.entityExtensionDAO().delete(entity.getId(), fieldFQN);
  }

  public final Object getExtension(T entity) {
    if (!supportsExtension || entity == null || entity.getId() == null) {
      return null;
    }
    ReadBundle readBundle = ReadBundleContext.getCurrent();
    if (readBundle != null && readBundle.hasExtension(entity.getId())) {
      return readBundle.getExtensionOrNull(entity.getId());
    }
    String fieldFQNPrefix = TypeRegistry.getCustomPropertyFQNPrefix(entityType);
    List<ExtensionRecord> records =
        daoCollection.entityExtensionDAO().getExtensions(entity.getId(), fieldFQNPrefix);
    ObjectNode references =
        customPropertyReferences().read(entityType, List.of(entity.getId())).get(entity.getId());
    if (records.isEmpty() && references == null) {
      return null;
    }
    ObjectNode objectNode = references == null ? JsonUtils.getObjectNode() : references;
    for (ExtensionRecord extensionRecord : records) {
      String fieldName = TypeRegistry.getPropertyName(extensionRecord.extensionName());
      JsonNode fieldValue = JsonUtils.readTree(extensionRecord.extensionJson());
      String customPropertyType = TypeRegistry.getCustomPropertyType(entityType, fieldName);
      if ("enum".equals(customPropertyType) && fieldValue.isArray() && fieldValue.size() > 1) {
        List<String> sortedEnumValues =
            StreamSupport.stream(fieldValue.spliterator(), false)
                .map(JsonNode::asText)
                .sorted()
                .collect(Collectors.toList());
        fieldValue = JsonUtils.valueToTree(sortedEnumValues);
      }

      // Reference rows win over a legacy entity_extension record the migration left in place.
      if (!objectNode.has(fieldName)) {
        objectNode.set(fieldName, fieldValue);
      }
    }
    return objectNode;
  }

  protected void applyColumnTags(List<Column> columns) {
    if (columns == null || columns.isEmpty()) {
      return;
    }
    Map<String, List<TagLabel>> tagsByTarget = new LinkedHashMap<>();
    collectColumnTags(columns, tagsByTarget);
    applyTagsBatch(tagsByTarget);
  }

  protected void applyTagsBatch(Map<String, List<TagLabel>> tagsByTarget) {
    if (tagsByTarget == null || tagsByTarget.isEmpty()) {
      return;
    }
    daoCollection.tagUsageDAO().applyTagsBatchMultiTarget(tagsByTarget);
  }

  protected void collectColumnTags(List<Column> columns, Map<String, List<TagLabel>> tagsByTarget) {
    if (columns == null || columns.isEmpty()) {
      return;
    }
    for (Column column : columns) {
      List<TagLabel> tags = column.getTags();
      if (tags != null && !tags.isEmpty()) {
        tagsByTarget.put(column.getFullyQualifiedName(), new ArrayList<>(tags));
      }
      if (column.getChildren() != null) {
        collectColumnTags(column.getChildren(), tagsByTarget);
      }
    }
  }

  protected void applyTags(T entity) {
    if (supportsTags) {
      applyTagsAdd(entity.getTags(), entity.getFullyQualifiedName());
    }
  }

  /**
   * Apply tags {@code tagLabels} to the entity or field identified by {@code targetFQN}
   */
  @Transaction
  public final void applyTags(List<TagLabel> tagLabels, String targetFQN) {
    for (TagLabel tagLabel : listOrEmpty(tagLabels)) {
      if (!TagLabelUtil.isSystemGenerated(tagLabel)) {
        daoCollection
            .tagUsageDAO()
            .applyTag(
                tagLabel.getSource().ordinal(),
                tagLabel.getTagFQN(),
                tagLabel.getTagFQN(),
                targetFQN,
                tagLabel.getLabelType().ordinal(),
                tagLabel.getState().ordinal(),
                tagLabel.getReason(),
                tagLabel.getAppliedBy(),
                tagLabel.getMetadata());
      }
    }
  }

  /**
   * Apply multiple tags in batch to improve performance
   */
  @Transaction
  public final void applyTagsAdd(List<TagLabel> tagLabels, String targetFQN) {
    if (nullOrEmpty(tagLabels)) {
      return;
    }
    // Filter out DERIVED tags as they are system-generated
    List<TagLabel> nonDerivedTags =
        tagLabels.stream()
            .filter(tag -> !TagLabelUtil.isSystemGenerated(tag))
            .collect(Collectors.toList());

    if (!nonDerivedTags.isEmpty()) {
      daoCollection.tagUsageDAO().applyTagsBatch(nonDerivedTags, targetFQN);
    }
  }

  /**
   * Delete multiple tags in batch to improve performance
   */
  @Transaction
  public final void applyTagsDelete(List<TagLabel> tagLabels, String targetFQN) {
    if (nullOrEmpty(tagLabels)) {
      return;
    }
    // Filter out DERIVED tags as they are system-generated
    List<TagLabel> nonDerivedTags =
        tagLabels.stream()
            .filter(tag -> !TagLabelUtil.isSystemGenerated(tag))
            .collect(Collectors.toList());

    if (!nonDerivedTags.isEmpty()) {
      daoCollection.tagUsageDAO().deleteTagsBatch(nonDerivedTags, targetFQN);
    }
  }

  protected AssetCertification getCertification(T entity) {
    if (!supportsCertification) return null;
    // Fast path: the read bundle populates certification from the same tag query it already
    // runs. If the bundle entry exists for this entity (including an explicit "no cert" entry),
    // skip the extra DB round-trip.
    ReadBundle readBundle = ReadBundleContext.getCurrent();
    if (readBundle != null && readBundle.hasCertification(entity.getId())) {
      return readBundle.getCertificationOrNull(entity.getId());
    }
    String certClassification = getCertificationClassification();
    if (certClassification == null) return null;
    List<CollectionDAO.TagUsageDAO.TagLabelWithFQNHash> certTags =
        daoCollection
            .tagUsageDAO()
            .getCertTagsInternalBatch(
                TagLabel.TagSource.CLASSIFICATION.ordinal(),
                List.of(entity.getFullyQualifiedName()),
                FullyQualifiedName.buildHash(certClassification) + ".%");
    if (nullOrEmpty(certTags)) return null;
    return buildCertificationFromCertTag(certTags.get(0).toTagLabel());
  }

  private void fetchAndPutTagsWithCertification(EntityInterface<?> entity, ReadBundle bundle) {
    String fqn = entity.getFullyQualifiedName();
    Map<String, List<TagLabel>> byHash =
        populateTagLabel(
            listOrEmpty(daoCollection.tagUsageDAO().getTagsInternalBatch(List.of(fqn))));
    String targetHash = FullyQualifiedName.buildHash(fqn);
    List<TagLabel> all = new ArrayList<>(byHash.getOrDefault(targetHash, Collections.emptyList()));
    String certClassification = supportsCertification ? getCertificationClassification() : null;
    AssetCertification certification = null;
    if (certClassification != null) {
      List<TagLabel> normal = new ArrayList<>(all.size());
      for (TagLabel tag : all) {
        if (certification == null
            && certClassification.equals(FullyQualifiedName.getParentFQN(tag.getTagFQN()))) {
          certification = buildCertificationFromCertTag(tag);
        } else {
          normal.add(tag);
        }
      }
      bundle.putTags(entity.getId(), normal);
    } else {
      bundle.putTags(entity.getId(), all);
    }
    if (supportsCertification) {
      bundle.putCertification(entity.getId(), certification);
    }
  }

  /**
   * Lean, cert-only variant of {@link #fetchAndPutTagsWithCertification} used to back-fill the
   * certification slot of a warmer-seeded {@link ReadBundle} entry whose tags were served from
   * cache. Issues the single {@code getCertTagsInternalBatch} query the warmer javadoc budgets and
   * stores the result (or an explicit null) via {@link ReadBundle#putCertification} so {@link
   * #buildBundleDto} can mark {@code certificationLoaded=true} on the write-back.
   */
  private void fetchAndPutCertificationOnly(EntityInterface entity, ReadBundle bundle) {
    String certClassification = getCertificationClassification();
    AssetCertification certification = null;
    if (certClassification != null) {
      List<CollectionDAO.TagUsageDAO.TagLabelWithFQNHash> certTags =
          daoCollection
              .tagUsageDAO()
              .getCertTagsInternalBatch(
                  TagLabel.TagSource.CLASSIFICATION.ordinal(),
                  List.of(entity.getFullyQualifiedName()),
                  FullyQualifiedName.buildHash(certClassification) + ".%");
      if (!nullOrEmpty(certTags)) {
        certification = buildCertificationFromCertTag(certTags.get(0).toTagLabel());
      }
    }
    bundle.putCertification(entity.getId(), certification);
  }

  /**
   * Certification is read from any tag_usage row under the configured classification, but rows
   * applied as plain tags (on create, by a dbt data model, or under a classification that became the
   * certification one later) carry no expiry. The schema requires both dates, so a row that lacks
   * them reads as the server would have stamped it
   * (ADR:2026-11-20-certification-reads-derive-a-missing-expiry-from-the-validity-period).
   */
  private static AssetCertification buildCertificationFromCertTag(TagLabel tagLabel) {
    TagLabelUtil.applyTagCommonFieldsGracefully(tagLabel);
    // appliedAt is NULL on pre-1.11.5 Postgres rows and on rows the 1.12.5 migration moved with no
    // appliedDate; the epoch makes them read as expired.
    long appliedDate = tagLabel.getAppliedAt() != null ? tagLabel.getAppliedAt().getTime() : 0L;
    Long storedExpiry =
        tagLabel.getMetadata() != null ? tagLabel.getMetadata().getExpiryDate() : null;
    return new AssetCertification()
        .withTagLabel(tagLabel)
        .withAppliedDate(appliedDate)
        .withExpiryDate(
            storedExpiry != null
                ? storedExpiry
                : derivedExpiry(appliedDate, getCertificationSettings().getValidityPeriod()));
  }

  /** A read must not fail on a validity period that today only breaks certification writes. */
  static long derivedExpiry(long appliedDate, String validityPeriod) {
    String period = Objects.requireNonNullElse(validityPeriod, DEFAULT_CERTIFICATION_VALIDITY);
    try {
      return expiryFor(appliedDate, period);
    } catch (DateTimeParseException e) {
      LOG.warn(
          "Certification validityPeriod '{}' is not an ISO-8601 period; deriving expiry with {}",
          period,
          DEFAULT_CERTIFICATION_VALIDITY);
      return expiryFor(appliedDate, DEFAULT_CERTIFICATION_VALIDITY);
    }
  }

  static long expiryFor(long appliedDate, String validityPeriod) {
    return LocalDateTime.ofInstant(Instant.ofEpochMilli(appliedDate), ZoneOffset.UTC)
        .plus(Period.parse(validityPeriod))
        .toInstant(ZoneOffset.UTC)
        .toEpochMilli();
  }

  /**
   * Validate a request-supplied certification and replace its {@code appliedDate}/{@code
   * expiryDate} with the server-computed validity window.
   *
   * <p>Both the create and the update paths have to run this. {@link
   * EntityUpdater#updateCertification} reaches it for an entity that already exists, but create and
   * bulk-create go straight from {@code storeRelationshipsInternal} to {@link #applyCertification}
   * without ever constructing an updater — so without a second call site a certification supplied
   * on a create request would be written to {@code tag_usage} with no classification check and with
   * whatever dates the client happened to send.
   */
  protected void validateAndStampCertification(AssetCertification certification) {
    AssetCertificationSettings settings = getCertificationSettings();
    validateCertification(certification.getTagLabel().getTagFQN(), settings);

    long appliedDate = System.currentTimeMillis();
    certification.setAppliedDate(appliedDate);
    certification.setExpiryDate(expiryFor(appliedDate, settings.getValidityPeriod()));
  }

  protected static void validateCertification(
      String certificationLabel, AssetCertificationSettings assetCertificationSettings) {
    if (Optional.ofNullable(assetCertificationSettings).isEmpty()) {
      throw new IllegalArgumentException(
          "Certification is not configured. Please configure the Classification used for Certification in the Settings.");
    } else {
      String allowedClassification = assetCertificationSettings.getAllowedClassification();
      String[] fqnParts = FullyQualifiedName.split(certificationLabel);
      String parentFqn = FullyQualifiedName.getParentFQN(fqnParts);
      if (!allowedClassification.equals(parentFqn)) {
        throw new IllegalArgumentException(
            String.format(
                "Invalid Classification: %s is not valid for Certification.", certificationLabel));
      }
    }
  }

  /**
   * Certification arriving on a create request never passes through {@link EntityUpdater}, so
   * validate it and stamp the server-authoritative dates here instead. Mirrors {@link
   * #applyCertification} in tolerating a certification with no usable tag rather than failing the
   * create — that shape is already a no-op downstream.
   */
  protected void prepareCertification(T entity) {
    if (!supportsCertification || entity.getCertification() == null) {
      return;
    }
    AssetCertification certification = entity.getCertification();
    if (certification.getTagLabel() == null
        || nullOrEmpty(certification.getTagLabel().getTagFQN())) {
      return;
    }
    validateAndStampCertification(certification);
  }

  protected void applyCertification(T entity) {
    if (!supportsCertification || entity.getCertification() == null) return;
    if (entity.getCertification().getTagLabel() == null
        || entity.getCertification().getTagLabel().getTagFQN() == null) return;
    AssetCertification existing = getCertification(entity);
    AssetCertification incoming = entity.getCertification();
    if (existing != null
        && existing.getTagLabel() != null
        && incoming.getTagLabel() != null
        && existing.getTagLabel().getTagFQN().equals(incoming.getTagLabel().getTagFQN())
        && Objects.equals(existing.getExpiryDate(), incoming.getExpiryDate())) {
      return;
    }
    deleteCertificationTag(entity.getFullyQualifiedName());
    AssetCertification cert = entity.getCertification();
    TagLabel tagLabel = cert.getTagLabel();
    TagLabelMetadata metadata = new TagLabelMetadata().withExpiryDate(cert.getExpiryDate());
    daoCollection
        .tagUsageDAO()
        .applyTag(
            TagLabel.TagSource.CLASSIFICATION.ordinal(),
            tagLabel.getTagFQN(),
            tagLabel.getTagFQN(),
            entity.getFullyQualifiedName(),
            TagLabel.LabelType.AUTOMATED.ordinal(),
            TagLabel.State.CONFIRMED.ordinal(),
            null,
            entity.getUpdatedBy(),
            metadata);
  }

  protected void applyCertificationBatch(List<T> entities) {
    if (!supportsCertification) return;
    String certClassification = getCertificationClassification();
    if (certClassification == null) return;

    List<T> certEntities =
        entities.stream()
            .filter(
                e ->
                    e.getCertification() != null
                        && e.getCertification().getTagLabel() != null
                        && e.getCertification().getTagLabel().getTagFQN() != null)
            .toList();
    if (certEntities.isEmpty()) return;

    List<String> targetFQNs =
        certEntities.stream().map(EntityInterface<?>::getFullyQualifiedName).toList();
    daoCollection
        .tagUsageDAO()
        .deleteTagsByPrefixAndTargets(
            TagLabel.TagSource.CLASSIFICATION.ordinal(), certClassification + ".%", targetFQNs);

    Map<String, List<TagLabel>> certTagsByTarget = new LinkedHashMap<>();
    for (T entity : certEntities) {
      AssetCertification cert = entity.getCertification();
      TagLabel tagLabel =
          new TagLabel()
              .withSource(TagLabel.TagSource.CLASSIFICATION)
              .withTagFQN(cert.getTagLabel().getTagFQN())
              .withLabelType(TagLabel.LabelType.AUTOMATED)
              .withState(TagLabel.State.CONFIRMED)
              .withAppliedBy(entity.getUpdatedBy())
              .withMetadata(new TagLabelMetadata().withExpiryDate(cert.getExpiryDate()));
      certTagsByTarget.put(entity.getFullyQualifiedName(), List.of(tagLabel));
    }
    daoCollection.tagUsageDAO().applyTagsBatchMultiTarget(certTagsByTarget);
  }

  /**
   * Certification is stored as a {@code tag_usage} row but is surfaced as its own entity field, so
   * every tags read path filters it out. A caller that wipes tags with the prefix-agnostic
   * {@code deleteTagsByTarget} and re-applies from {@code entity.getTags()} would therefore drop the
   * certification permanently (issue #30545). Use this instead when replacing an entity's tags
   * outside the {@code EntityUpdater} path.
   */
  protected void deleteTagsPreservingCertification(String entityFQN) {
    String certClassification = getCertificationClassification();
    if (certClassification == null) {
      daoCollection.tagUsageDAO().deleteShownTagsByTarget(entityFQN);
    } else {
      daoCollection
          .tagUsageDAO()
          .deleteTagsByTargetExcludingPrefix(
              TagLabel.TagSource.CLASSIFICATION.ordinal(), certClassification + ".%", entityFQN);
    }
  }

  protected void deleteCertificationTag(String entityFQN) {
    String certClassification = getCertificationClassification();
    if (certClassification == null) return;
    daoCollection
        .tagUsageDAO()
        .deleteTagsByPrefixAndTarget(
            TagLabel.TagSource.CLASSIFICATION.ordinal(), certClassification + ".%", entityFQN);
  }

  private static AssetCertificationSettings getCertificationSettings() {
    return SettingsCache.getSettingOrDefault(
        SettingsType.ASSET_CERTIFICATION_SETTINGS,
        new AssetCertificationSettings()
            .withAllowedClassification("Certification")
            .withValidityPeriod(DEFAULT_CERTIFICATION_VALIDITY),
        AssetCertificationSettings.class);
  }

  protected String getCertificationClassification() {
    if (!supportsCertification) return null;
    return getCertificationSettings().getAllowedClassification();
  }

  private Optional<List<EntityReference>> getRelationsFromReadBundle(
      T entity, String field, Include include) {
    if (entity == null || entity.getId() == null) {
      return Optional.empty();
    }
    ReadBundle readBundle = ReadBundleContext.getCurrent();
    if (readBundle == null) {
      recordReadBundleFallback(field, "no_bundle");
      return Optional.empty();
    }
    Optional<List<EntityReference>> relationRefs =
        readBundle.getRelations(entity.getId(), field, include);
    if (relationRefs.isPresent()) {
      return relationRefs;
    }

    Include requestedInclude = include == null ? ALL : include;
    if (readBundle.hasLoadedRelationForField(entity.getId(), field)) {
      Set<Include> loadedIncludes = readBundle.getLoadedIncludesForField(entity.getId(), field);
      if (!loadedIncludes.isEmpty() && !loadedIncludes.contains(requestedInclude)) {
        LOG.debug(
            "ReadBundle include mismatch for {}:{} field={} requestedInclude={} loadedIncludes={}. Falling back to DAO.",
            entityType,
            entity.getId(),
            field,
            requestedInclude,
            loadedIncludes);
        recordReadBundleFallback(field, "include_mismatch");
        return Optional.empty();
      }
    }
    recordReadBundleFallback(field, "not_loaded");
    return Optional.empty();
  }

  private Optional<List<TagLabel>> getTagsFromReadBundle(T entity) {
    if (entity == null || entity.getId() == null) {
      return Optional.empty();
    }
    ReadBundle readBundle = ReadBundleContext.getCurrent();
    if (readBundle == null) {
      recordReadBundleFallback(FIELD_TAGS, "no_bundle");
      return Optional.empty();
    }
    Optional<List<TagLabel>> tags = readBundle.getTags(entity.getId());
    if (tags.isEmpty()) {
      recordReadBundleFallback(FIELD_TAGS, "not_loaded");
    }
    return tags;
  }

  private Optional<Votes> getVotesFromReadBundle(T entity) {
    if (entity == null || entity.getId() == null) {
      return Optional.empty();
    }
    ReadBundle readBundle = ReadBundleContext.getCurrent();
    if (readBundle == null) {
      recordReadBundleFallback(FIELD_VOTES, "no_bundle");
      return Optional.empty();
    }
    Optional<Votes> votes = readBundle.getVotes(entity.getId());
    if (votes.isEmpty()) {
      recordReadBundleFallback(FIELD_VOTES, "not_loaded");
    }
    return votes;
  }

  private void recordReadBundleFallback(String field, String reason) {
    Metrics.counter(
            "readbundle.fallback",
            "entity",
            entityType,
            "field",
            field == null ? "unknown" : field,
            "reason",
            reason == null ? "unknown" : reason)
        .increment();
  }

  protected List<TagLabel> getTags(T entity) {
    if (!supportsTags) {
      return null;
    }

    // Tag-cache eligibility must match Redis invalidation; uncached types read fresh tags instead.
    var cachedTagUsageDao =
        isCacheableEntityType(entityType) ? CacheBundle.getCachedTagUsageDao() : null;
    boolean propagationEnabled = SettingsCache.isGlossaryTagPropagationEnabled();
    if (cachedTagUsageDao != null) {
      List<TagLabel> cached =
          cachedTagUsageDao.getTags(entityType, entity.getId(), propagationEnabled);
      if (cached != null) {
        LOG.debug("CACHE HIT: Retrieved tags from cache for {} {}", entityType, entity.getId());
        return cached;
      }
    }

    List<TagLabel> tags =
        getTagsFromReadBundle(entity)
            .map(bundleTags -> addDerivedTagsGracefully(bundleTags, propagationEnabled))
            .orElseGet(() -> getTags(entity.getFullyQualifiedName(), propagationEnabled));

    // Cache the result for next time
    if (cachedTagUsageDao != null
        && tags != null
        && propagationEnabled == SettingsCache.isGlossaryTagPropagationEnabled()) {
      String tagsJson = JsonUtils.pojoToJson(tags);
      cachedTagUsageDao.putTags(entityType, entity.getId(), tagsJson, propagationEnabled);
    }

    return tags;
  }

  protected List<TagLabel> getTags(String fqn) {
    return getTags(fqn, SettingsCache.isGlossaryTagPropagationEnabled());
  }

  private List<TagLabel> getTags(String fqn, boolean propagationEnabled) {
    if (!supportsTags) {
      return null;
    }

    List<TagLabel> tags =
        addDerivedTagsGracefully(daoCollection.tagUsageDAO().getTags(fqn), propagationEnabled);
    String certClassification = getCertificationClassification();
    if (certClassification != null && tags != null) {
      tags = new ArrayList<>(tags);
      tags.removeIf(
          tag -> certClassification.equals(FullyQualifiedName.getParentFQN(tag.getTagFQN())));
    }
    return tags;
  }

  public final Map<String, List<TagLabel>> getTagsByPrefix(String prefix, String postfix) {
    if (!supportsTags) {
      return null;
    }
    Map<String, List<TagLabel>> result =
        daoCollection.tagUsageDAO().getTagsByPrefix(prefix, postfix, true);
    String certClassification = getCertificationClassification();
    if (certClassification != null && result != null) {
      result
          .values()
          .forEach(
              tags ->
                  tags.removeIf(
                      tag ->
                          certClassification.equals(
                              FullyQualifiedName.getParentFQN(tag.getTagFQN()))));
    }
    return result;
  }

  protected List<EntityReference> getFollowers(T entity) {
    return getFollowers(entity, NON_DELETED);
  }

  protected List<EntityReference> getFollowers(T entity, Include include) {
    Optional<List<EntityReference>> bundleFollowers =
        getRelationsFromReadBundle(entity, FIELD_FOLLOWERS, include);
    return bundleFollowers.orElseGet(
        () ->
            !supportsFollower || entity == null
                ? Collections.emptyList()
                : findFrom(entity.getId(), entityType, Relationship.FOLLOWS, USER, include));
  }

  protected Votes getVotes(T entity) {
    if (!supportsVotes || entity == null) {
      return new Votes();
    }

    Optional<Votes> bundleVotes = getVotesFromReadBundle(entity);
    if (bundleVotes.isPresent()) {
      return bundleVotes.get();
    }

    List<EntityRelationshipRecord> upVoterRecords = new ArrayList<>();
    List<EntityRelationshipRecord> downVoterRecords = new ArrayList<>();
    List<EntityRelationshipRecord> records =
        findFromRecords(entity.getId(), entityType, Relationship.VOTED, USER);
    for (EntityRelationshipRecord entityRelationshipRecord : records) {
      VoteType type = JsonUtils.readValue(entityRelationshipRecord.getJson(), VoteType.class);
      if (type == VoteType.VOTED_UP) {
        upVoterRecords.add(entityRelationshipRecord);
      } else if (type == VoteType.VOTED_DOWN) {
        downVoterRecords.add(entityRelationshipRecord);
      }
    }
    List<EntityReference> upVoters = getEntityReferences(upVoterRecords);
    List<EntityReference> downVoters = getEntityReferences(downVoterRecords);
    return new Votes()
        .withUpVotes(upVoters.size())
        .withDownVotes(downVoters.size())
        .withUpVoters(upVoters)
        .withDownVoters(downVoters);
  }

  public final T withHref(UriInfo uriInfo, T entity) {
    if (uriInfo == null) {
      return entity;
    }
    return entity.withHref(getHref(uriInfo, entity.getId()));
  }

  public final URI getHref(UriInfo uriInfo, UUID id) {
    return RestUtil.getHref(uriInfo, collectionPath, id);
  }

  public final PutResponse<T> restoreEntity(String updatedBy, UUID id) {
    // Repositories are instantiated directly rather than as JDBI SQL-object proxies, so an
    // annotation here would not create a transaction. The explicit boundary also drains deferred
    // credential/cache work only after the restore commits.
    return executeInTransaction(() -> restoreEntityInternal(updatedBy, id));
  }

  private PutResponse<T> restoreEntityInternal(String updatedBy, UUID id) {
    // Confirm the entity exists at all (in any state). If the row is truly gone
    // (e.g., hard-deleted), propagate EntityNotFoundException so the caller surfaces
    // a clean 404 instead of running children / hooks against a non-existent id and
    // potentially surfacing a 500 from a hook side-effect.
    T restoredEntity = find(id, ALL);
    return RdfUpdater.restoring(
        () ->
            executeEntityWrite(
                List.of(restoredEntity), () -> restoreLoadedEntity(updatedBy, id, restoredEntity)));
  }

  private PutResponse<T> restoreLoadedEntity(String updatedBy, UUID id, T restoredEntity) {
    // If an entity being restored contains other **deleted** children entities, restore them
    restoreChildren(id, updatedBy);

    // Finally set entity deleted flag to false
    LOG.info("Restoring the {} {}", entityType, id);

    PutResponse<T> response = null;
    try {
      T original = find(id, DELETED);
      // Populate fields with Include.ALL so HAS-style children that were soft-deleted as
      // part of this entity's cascade remain in the loaded child lists (e.g.,
      // dashboard.charts). If we used the default NON_DELETED filter, those lists would
      // come back empty, and the PUT updater's diff would see "no children" on both
      // sides and call deleteFrom(...) to wipe every HAS relationship row before the
      // additional-children hook ever runs to restore them. Charts attached to the
      // dashboard being restored would then have nothing to walk back from, and the
      // restore cascade would silently no-op (DashboardResourceIT#test_deleteDashboard_
      // chartBelongsToSingleDashboard_chartIsDeletedThenRestored guards against this).
      setFieldsInternal(original, putFields, ALL);
      setInheritedFields(original, putFields);
      T updated = JsonUtils.readValue(JsonUtils.pojoToJson(original), entityClass);
      EntityUtil.recordWriter(updated, updatedBy);
      updated.setUpdatedAt(System.currentTimeMillis());
      EntityUpdater updater = getUpdater(original, updated, Operation.PUT, null);
      updater.update();
      RdfUpdater.recordRestored(List.of(updated));
      // Restore moves the row from deleted=true to deleted=false, changing the listing total.
      ListCountCache.invalidate(entityType);
      response = new PutResponse<>(Status.OK, updated, ENTITY_RESTORED);
      restoredEntity = updated;
    } catch (EntityNotFoundException e) {
      // Entity exists (verified above) but is not in DELETED state — already restored.
      LOG.info("Entity already restored or not in deleted state {} {}", entityType, id);
    }
    // Run the per-entity hook because the entity exists (the find(ALL) guard ensures
    // that). A re-entered cascade where this level is already restored must still
    // reconcile HAS-related children (e.g., dashboard charts) of nested descendants.
    restoreAdditionalChildren(id, updatedBy);
    postRestore(restoredEntity);
    return response;
  }

  @Transaction
  protected void restoreChildren(UUID id, String updatedBy) {
    // Walk CONTAINS + PARENT_OF so the restore cascade is symmetric with deleteChildren
    // and the bulk subtree walkers — Team → Team, KnowledgePage → KnowledgePage,
    // Classification → Tag etc. express their hierarchy via PARENT_OF, and a CONTAINS-only
    // probe would skip them on restore even though delete already cascades through them.
    List<CoreRelationshipDAOs.EntityRelationshipRecord> records =
        daoCollection
            .relationshipDAO()
            .findTo(
                id,
                entityType,
                List.of(Relationship.CONTAINS.ordinal(), Relationship.PARENT_OF.ordinal()));
    if (records.isEmpty()) {
      return;
    }
    Map<String, List<UUID>> idsByType = new HashMap<>();
    for (CoreRelationshipDAOs.EntityRelationshipRecord record : records) {
      idsByType.computeIfAbsent(record.getType(), k -> new ArrayList<>()).add(record.getId());
    }
    for (var entry : idsByType.entrySet()) {
      // Time-series children (e.g., TestCase --PARENT_OF--> testCaseResolutionStatus) carry no
      // deleted flag and have no repository in ENTITY_REPOSITORY_MAP — skip them, mirroring
      // dispatchToContainedChildren, instead of failing the whole subtree restore.
      String childType = entry.getKey();
      if (!Entity.isTimeSeriesEntity(childType)) {
        EntityRepository<?> repo = Entity.getEntityRepository(childType);
        repo.bulkRestoreSubtree(entry.getValue(), updatedBy);
      }
    }
  }

  /**
   * Bulk-restore a set of soft-deleted entities of this repository's type along with their entire
   * subtree of CONTAINS-related descendants. Replaces the per-entity recursive path that was
   * O(descendants) HTTP-request-bound work with a per-level batched walk that uses the existing
   * deferred-store bulk update infrastructure.
   *
   * <p>For a database with N descendants, the previous implementation issued ~N find calls,
   * ~N updates and ~N search index writes, all serialized inside one HTTP request. This path
   * does one batched DB load, one batched DB write and one batched change-event insert per
   * level, and relies on {@link #restoreFromSearch(EntityInterface)} at the top-level to
   * cascade the deleted flag flip across child indexes in a single ES update_by_query.
   *
   * <p>Subclasses that link non-CONTAINS related entities (e.g., charts attached to dashboards
   * via HAS) should implement the {@link #restoreAdditionalChildren(UUID, String)} hook —
   * the CONTAINS subtree is restored by the bulk path itself, so per-entity overrides of
   * {@code restoreChildren} are no longer invoked from inside the bulk walk.
   *
   * <p><b>Operational ceiling:</b> the entire walk runs inside a single JDBI
   * {@code @Transaction}, which holds one connection from the pool for the duration. The
   * async restore endpoint ({@code ?async=true}) moves the work onto a virtual thread but
   * keeps the same single-transaction shape — it just lets the client get a 202 back.
   * Back-pressure under load comes from the JDBI connection pool itself: virtual threads
   * are cheap, so under saturation tasks queue on connection acquisition (with the pool's
   * own timeout) rather than at the executor. Chunked-transaction support is tracked as a
   * follow-up if this becomes a real bottleneck.
   */
  @Transaction
  public final void bulkRestoreSubtree(List<UUID> ids, String updatedBy) {
    if (ids == null || ids.isEmpty()) {
      return;
    }
    // Load with ALL — we still need to walk children when the parents at this level are
    // already restored (or never deleted), in case deeper descendants are deleted and
    // must be flipped. Matches the previous recursive path that always called
    // restoreChildren before checking the parent's deleted state.
    List<T> entities = loadForBulk(ids, ALL, "bulkRestoreLoad");
    if (entities.isEmpty()) {
      return;
    }
    executeEntityWrite(
        entities,
        () -> {
          restoreSubtreeContents(entities, updatedBy);
          return null;
        });
  }

  private void restoreSubtreeContents(List<T> entities, String updatedBy) {
    dispatchToContainedChildren(
        entities,
        "bulkRestoreFindChildren",
        (childRepo, childIds) -> childRepo.bulkRestoreSubtree(childIds, updatedBy));

    List<T> deletedEntities =
        entities.stream().filter(e -> Boolean.TRUE.equals(e.getDeleted())).toList();
    if (!deletedEntities.isEmpty()) {
      // Hydrate relationship fields with Include.ALL before the PUT updater diff runs.
      // loadForBulk returned only the storage JSON, so HAS-style children
      // (e.g., dashboard.charts, dashboard.dataModels) are null on the parsed entity.
      // The PUT updater's compareAndUpdate("charts", ...) fires unconditionally and the
      // update(...) lambda does deleteFrom(... HAS ...) followed by re-adding from
      // updated.getCharts() — if updated.getCharts() is null/empty, every HAS row is
      // wiped before the restoreAdditionalChildren hook ever runs to restore them.
      // Using Include.ALL ensures the cascade-deleted charts/dataModels are visible to
      // both sides of the diff so the relationships round-trip cleanly. Matches the
      // single-entity restoreEntity contract (see the comment at the find/setFields call
      // earlier in this file).
      hydrateRelationsForBulkUpdater(deletedEntities);
      List<EntityUpdater> updaters =
          buildBulkUpdaters(deletedEntities, updatedBy, Operation.PUT, "bulkRestoreUpdaters", null);
      List<EntityUpdater> changed = filterChanged(updaters);
      if (!changed.isEmpty()) {
        persistBulkUpdaters(changed, "bulkRestore");
        RdfUpdater.recordRestored(changed.stream().map(EntityUpdater::getUpdated).toList());
        ListCountCache.invalidate(entityType);
      }
    }
    // Always run per-entity hooks even when nothing at THIS level needed flipping —
    // a re-entered cascade may still have HAS-related children attached to nested
    // descendants that require reconciliation.
    runRestoreAdditionalChildren(entities, updatedBy);
    for (T entity : entities) {
      postRestore(entity);
    }
  }

  private void runRestoreAdditionalChildren(List<T> entities, String updatedBy) {
    for (T entity : entities) {
      restoreAdditionalChildren(entity.getId(), updatedBy);
    }
  }

  /**
   * Default relation set walked when descending into a parent's subtree. CONTAINS covers the
   * service → DB → schema → table chain and most other parent → child hierarchies; PARENT_OF
   * covers recursive shapes like Glossary → GlossaryTerm, Team → Team, Classification → Tag,
   * Domain → DataProduct. Walking both keeps every entity type's hierarchy in scope without
   * subclass-specific overrides.
   */
  private static final List<Integer> SUBTREE_RELATIONS =
      List.of(Relationship.CONTAINS.ordinal(), Relationship.PARENT_OF.ordinal());

  /**
   * Find all subtree children (CONTAINS + PARENT_OF) for every entity in {@code parents} with one
   * batched query, then apply {@code dispatcher} to each (childRepo, childIds) group. Replaces the
   * per-parent {@code findTo} round-trip that used to fire once per descendant — for a 12k-table
   * database that's 12k DB hits collapsed into one per tree level. Shared between bulk restore,
   * bulk soft-delete and bulk hard-delete; the only thing that varies is the terminal call on the
   * child repo.
   *
   * <p>Time-series children (e.g., {@code TestCase --PARENT_OF--> testCaseResolutionStatus},
   * {@code AIApplication --CONTAINS--> agentExecution}, {@code McpServer --CONTAINS-->
   * mcpExecution}) are intentionally not walked here. Restore and soft-delete have nothing to
   * do — time-series rows are immutable and carry no {@code deleted} state. Hard-delete also
   * skips: the tables can hold millions of rows per parent under active ingestion (agent /
   * MCP executions, profile + queryCost time-series), and a synchronous bulk DELETE would
   * lock those tables for the duration of the parent cascade and stall the delete request.
   * Orphan rows whose parent ref no longer resolves degrade safely via
   * {@code getFromEntityRef} returning {@code null} + the per-repo
   * {@code shouldSkipSearchResultOnInheritedFieldError} guard. The {@code DataRetention} app
   * is responsible for sweeping these orphans on its regular cadence (see TODO #28367 for
   * the orphan time-series cleanup follow-up).
   */
  private void dispatchToContainedChildren(
      List<T> parents, String phaseName, BiConsumer<EntityRepository<?>, List<UUID>> dispatcher) {
    dispatchToContainedChildren(parents, phaseName, dispatcher, false, null);
  }

  private void dispatchToContainedChildren(
      List<T> parents,
      String phaseName,
      BiConsumer<EntityRepository<?>, List<UUID>> dispatcher,
      boolean hardDelete,
      String updatedBy) {
    List<String> parentIds = new ArrayList<>(parents.size());
    for (T parent : parents) {
      parentIds.add(parent.getId().toString());
    }
    List<CollectionDAO.EntityRelationshipObject> relationships;
    try (var ignored = phase(phaseName)) {
      relationships =
          daoCollection.relationshipDAO().findToBatchAllTypes(parentIds, SUBTREE_RELATIONS, ALL);
    }
    if (hardDelete) {
      relationships = prepareChildrenForHardDeleteCascade(parents, relationships, updatedBy);
    }
    if (relationships.isEmpty()) {
      return;
    }
    Map<String, List<UUID>> idsByChildType = new HashMap<>();
    for (var rel : relationships) {
      if (!entityType.equals(rel.getFromEntity())) {
        continue;
      }
      idsByChildType
          .computeIfAbsent(rel.getToEntity(), k -> new ArrayList<>())
          .add(UUID.fromString(rel.getToId()));
    }
    for (var entry : idsByChildType.entrySet()) {
      String childType = entry.getKey();
      List<UUID> childIds = entry.getValue();
      if (!Entity.isTimeSeriesEntity(childType)) {
        EntityRepository<?> repo = Entity.getEntityRepository(childType);
        dispatcher.accept(repo, childIds);
      }
    }
  }

  protected List<EntityRelationshipRecord> prepareChildrenForHardDeleteCascade(
      UUID parentId, List<EntityRelationshipRecord> children, String updatedBy) {
    return children;
  }

  protected List<CollectionDAO.EntityRelationshipObject> prepareChildrenForHardDeleteCascade(
      List<T> parents, List<CollectionDAO.EntityRelationshipObject> children, String updatedBy) {
    return children;
  }

  protected Runnable enterBulkHardDeleteCascade(List<T> entities) {
    return () -> {};
  }

  /**
   * Hook called once per restored entity for repositories that have non-CONTAINS related
   * entities that need to be restored alongside the parent. Default: no-op.
   */
  protected void restoreAdditionalChildren(UUID id, String updatedBy) {
    // No-op. Override in subclasses for HAS-style related-entity restore.
  }

  /**
   * Bulk soft-delete the given entities of this repository's type along with their CONTAINS
   * subtree. Symmetric to {@link #bulkRestoreSubtree(List, String)}: replaces the per-entity
   * recursive {@code Entity.deleteEntity} loop in
   * {@link #deleteChildren(List, boolean, String)} with a per-level batched walk that uses
   * the deferred-store bulk update infrastructure.
   *
   * <p>Per-level shape: one batched {@code findToBatchAllTypes}, one batched DB load (NON
   * deleted only — already-deleted entities are skipped, mirroring the per-entity guard),
   * one batched {@code updateMany} that flips {@code deleted = true}, one batched version
   * history insert, one batched change-event insert, one batched cache invalidation.
   * Per-descendant ES writes are skipped — the top-level
   * {@link #deleteFromSearch(EntityInterface, boolean)} cascade flips the deleted flag on
   * descendant ES indexes in a single update_by_query.
   *
   * <p>Entity types where {@code supportsSoftDelete} is false fall back to the per-entity
   * hard-delete path (matches the existing per-entity {@code delete()} fallback). Subclasses
   * with non-CONTAINS linked entities should override
   * {@link #softDeleteAdditionalChildren(UUID, String)}.
   *
   * <p><b>Operational ceiling:</b> see {@link #bulkRestoreSubtree(List, String)} — the same
   * single-{@code @Transaction} shape applies on the delete side. Chunked-transaction
   * support is tracked as a follow-up.
   */
  @Transaction
  public final void bulkSoftDeleteSubtree(List<UUID> ids, String updatedBy) {
    if (ids == null || ids.isEmpty()) {
      return;
    }
    if (!supportsSoftDelete) {
      hardDeleteAtLevelOnly(ids, updatedBy);
      return;
    }
    List<T> allEntities = loadForBulk(ids, ALL, "bulkSoftDeleteLoad");
    if (allEntities.isEmpty()) {
      return;
    }
    List<T> entities =
        allEntities.stream().filter(e -> !Boolean.TRUE.equals(e.getDeleted())).toList();
    executeEntityWrite(
        allEntities,
        () -> {
          softDeleteSubtreeContents(allEntities, entities, updatedBy);
          return null;
        });
  }

  private void softDeleteSubtreeContents(List<T> allEntities, List<T> entities, String updatedBy) {
    for (T entity : entities) {
      checkSystemEntityDeletion(entity);
    }
    try (DeleteLifecycle ignored = beginDeleteLifecycles(entities, updatedBy, false)) {
      dispatchToContainedChildren(
          allEntities,
          "bulkSoftDeleteFindChildren",
          (childRepo, childIds) -> childRepo.bulkSoftDeleteSubtree(childIds, updatedBy));
      applyBulkSoftDelete(entities, updatedBy);
      // Always run per-entity hooks even when nothing at THIS level needed flipping —
      // descendants restored independently before the cascade still need to be re-deleted
      // by the per-entity hook.
      runSoftDeleteAdditionalChildren(allEntities, updatedBy);
    }
  }

  // This type can't be soft-deleted, so each entity at this level must be hard
  // deleted instead. Pass hardDelete=false through to the per-entity delete so
  // descendant levels that *do* support soft delete remain soft-deleted — the
  // per-entity flow handles the asymmetry by inspecting each level's own
  // supportsSoftDelete flag.
  private void hardDeleteAtLevelOnly(List<UUID> ids, String updatedBy) {
    for (UUID id : ids) {
      Entity.deleteEntity(updatedBy, entityType, id, true, false);
    }
  }

  private void applyBulkSoftDelete(List<T> entities, String updatedBy) {
    if (entities.isEmpty()) {
      return;
    }
    // Same reason as hydrateRelationsForBulkUpdater — buildBulkUpdaters uses bare JSON, and a
    // PUT-style updater (e.g. DashboardUpdater.entitySpecificUpdate) calls
    // deleteFrom(... HAS ...) then re-adds from updated.getCharts(). Without hydration
    // both lists are empty and the soft-delete wipes the HAS rows that softDeleteAdditional-
    // Children later needs to walk. Include.ALL handles both shapes: charts that are still
    // live (parent soft-deleted in isolation) and charts already cascade-soft-deleted
    // (parent soft-deleted as part of a wider sweep).
    hydrateRelationsForBulkUpdater(entities);
    List<EntityUpdater> updaters =
        buildBulkUpdaters(
            entities,
            updatedBy,
            Operation.SOFT_DELETE,
            "bulkSoftDeleteUpdaters",
            e -> e.setDeleted(true));
    List<EntityUpdater> changed = filterChanged(updaters);
    if (!changed.isEmpty()) {
      persistBulkUpdaters(changed, "bulkSoftDelete");
      ListCountCache.invalidate(entityType);
    }
  }

  private void runSoftDeleteAdditionalChildren(List<T> entities, String updatedBy) {
    for (T entity : entities) {
      softDeleteAdditionalChildren(entity.getId(), updatedBy);
    }
  }

  /**
   * Hook called once per soft-deleted entity for repositories that have non-CONTAINS related
   * entities that need to be soft-deleted alongside the parent (e.g., charts attached to
   * dashboards via HAS). Default: no-op.
   */
  protected void softDeleteAdditionalChildren(UUID id, String updatedBy) {
    // No-op. Override in subclasses for HAS-style related-entity soft delete.
  }

  /**
   * Bulk hard-delete the given entities of this repository's type along with their entire
   * CONTAINS + PARENT_OF subtree. Replaces the legacy per-entity {@link #cleanup} loop driven by
   * {@code processDeletionBatch} / {@code batchDeleteChildren} — that path opened an independent
   * JDBI transaction per descendant and fired ~10 SQL statements per entity, so a 12k-table
   * database needed ~120,000 round-trips and produced the hours-long deletes reported by users.
   *
   * <p>Per-level shape: one batched {@code findToBatchAllTypes} that walks both CONTAINS
   * (service → DB → schema → table) and PARENT_OF (Glossary → GlossaryTerm, Team → Team, recursive
   * Container) so every entity hierarchy is in scope without per-subclass overrides; one batched
   * DB load; recursive descent into each child type; one
   * {@link CollectionDAO.EntityRelationshipDAO#batchDeleteRelationships} per type to wipe both
   * {@code (id, *)} and {@code (*, id)} entity_relationship rows in a single statement; one
   * batched extension delete; one batched entity row delete; per-entity loops for tag_usage /
   * usage / field_relationship / feed threads (those tables key on FQN strings rather than ids
   * so they can't share a single IN-list query, but they run as a tight per-entity loop rather than
   * the independent JDBI transaction per descendant that dominated the old path).
   *
   * <p>Subclasses with non-CONTAINS related entities (e.g., dashboard charts attached via HAS)
   * should override {@link #hardDeleteAdditionalChildren(UUID, String)}. Subclasses that need true
   * batched external cleanup (Airflow DAGs, S3, secrets stores) can override
   * {@link #bulkEntitySpecificCleanup(List, String)}; the default loops the per-entity hook.
   *
   * <p><b>Concurrency:</b> relationship rows and entity rows are deleted as separate auto-committed
   * statements (these are plain {@code EntityRepository} calls, not JDBI SqlObject proxies, so a
   * {@code @Transaction} annotation would be inert). A concurrent reader resolving a required parent
   * via {@link #getContainer(UUID)} therefore tolerates the relationship row being already gone — it
   * returns {@code null} rather than throwing a 500, mirroring the parent-entity-gone handling in
   * {@link #getFromEntityRef}. See also {@link #bulkRestoreSubtree(List, String)} for the operational
   * ceiling note around single-connection holding for the duration of the walk.
   */
  public final void bulkHardDeleteSubtree(List<UUID> ids, String updatedBy) {
    if (ids == null || ids.isEmpty()) {
      return;
    }
    // Process the level in bounded chunks rather than hydrating it whole. Each chunk discovers
    // and recursively deletes its own children (depth-first) before purging its own rows, so peak
    // heap stays at ~BULK_HARD_DELETE_TXN_CHUNK_SIZE hydrated entities per tree level and no single
    // transaction scales with subtree size. See BULK_HARD_DELETE_TXN_CHUNK_SIZE.
    for (int start = 0; start < ids.size(); start += BULK_HARD_DELETE_TXN_CHUNK_SIZE) {
      int end = Math.min(start + BULK_HARD_DELETE_TXN_CHUNK_SIZE, ids.size());
      bulkHardDeleteSubtreeChunk(ids.subList(start, end), updatedBy);
    }
  }

  private void bulkHardDeleteSubtreeChunk(List<UUID> ids, String updatedBy) {
    List<T> entities = loadForBulk(ids, ALL, "bulkHardDeleteLoad");
    if (entities.isEmpty()) {
      return;
    }
    executeEntityWrite(
        entities,
        () -> {
          hardDeleteSubtreeContents(entities, updatedBy);
          return null;
        });
  }

  private void hardDeleteSubtreeContents(List<T> entities, String updatedBy) {
    Runnable exitHardDeleteCascade = enterBulkHardDeleteCascade(entities);
    // Restored rather than cleared: this method recurses through dispatchToContainedChildren, so
    // an inner frame must not un-flag the outer cascade on its way out.
    boolean outerCascade = isInHardDeleteCascade();
    IN_HARD_DELETE_CASCADE.set(Boolean.TRUE);
    try {
      // Populate relation fields up front so the same subclass hooks the legacy
      // Entity.deleteEntity path called against a fully-loaded entity (e.g.,
      // TestCaseRepository.updateTestSuite reading testCase.getTestSuite()) see the
      // expected shape. bulkCleanupReferences wipes these relationship rows later, so
      // hooks running after that point must remain null-safe.
      populateRelationFields(entities);
      for (T entity : entities) {
        checkSystemEntityDeletion(entity);
      }
      try (DeleteLifecycle ignored = beginDeleteLifecycles(entities, updatedBy, true)) {
        dispatchToContainedChildren(
            entities,
            "bulkHardDeleteFindChildren",
            (childRepo, childIds) -> childRepo.bulkHardDeleteSubtree(childIds, updatedBy),
            true,
            updatedBy);
        bulkEntitySpecificCleanup(entities, updatedBy);
        // Run BEFORE bulkCleanupReferences: hooks like DashboardRepository.cascadeChartCleanup
        // walk HAS relationships to discover linked entities, and bulkCleanupReferences wipes
        // those relationship rows.
        runHardDeleteAdditionalChildren(entities, updatedBy);
        // This chunk's reference wipes (entity_relationship, extensions, tag_usage, usage,
        // field_relationship, feed) and its entity-row delete commit together in one transaction.
        // bulkCleanupReferences skips the FQN-keyed satellite deletes for cascade-covered types
        // (see descendantsCoveredByAncestorCascade) and batches usage by id-set. Children were
        // already deleted by the recursion above, so this transaction is bounded to this chunk.
        Runnable postDeleteCleanup = prepareHardDeleteCleanup(entities);
        bulkDeleteReferencesAndRows(entities);
        PostCommitActionQueue.runOrDefer(postDeleteCleanup);
        bulkInvalidate(entities);
        // When an ancestor's deleteFromSearch cascade already removes these docs in a single
        // delete-by-query (SearchRepository.deleteOrUpdateChildren wipes child indexes by
        // service.id / parent.id — see the DATABASE_SERVICE / default cases), firing one
        // onEntityDeleted per descendant is pure overhead: it serializes a snapshot of every
        // entity and submits a lane task each, which dominated the wall-clock of large recursive
        // hard deletes (≈ N search dispatches for an N-entity subtree). Repos whose descendants are
        // covered by that ancestor cascade override descendantsCoveredByAncestorCascade() to
        // skip the per-entity dispatch; the root entity's own deleteFromSearch (fired by the
        // top-level delete()) still runs and triggers the covering cascade.
        boolean skipPerEntitySearch = descendantsCoveredByAncestorCascade;
        ChangeRequestService.cancelForDeletedEntities(
            entities.stream().map(EntityInterface::getId).toList());
        for (T entity : entities) {
          postDelete(entity, true);
          if (!skipPerEntitySearch) {
            deleteFromSearch(entity, true);
          }
        }
      }
    } finally {
      if (outerCascade) {
        IN_HARD_DELETE_CASCADE.set(Boolean.TRUE);
      } else {
        IN_HARD_DELETE_CASCADE.remove();
      }
      exitHardDeleteCascade.run();
    }
  }

  private void populateRelationFields(List<T> entities) {
    try {
      setFieldsInBulk(putFields, entities);
    } catch (Exception e) {
      LOG.debug(
          "Bulk field population failed during bulk hard delete for {}, falling back per-entity: {}",
          entityType,
          e.getMessage());
      for (T entity : entities) {
        try {
          setFieldsInternal(entity, putFields);
        } catch (Exception ignored) {
          // postDelete subclass overrides must remain null-safe for cascade-deleted parents.
        }
      }
    }
  }

  /**
   * Per-entity hydration with {@link Include#ALL} for the bulk restore path. The bulk
   * {@link #setFieldsInBulk} variant hard-codes {@code NON_DELETED} when batch-fetching
   * relationship references (see {@code DashboardRepository.batchFetchCharts}), so a
   * cascade-deleted chart wouldn't show up in {@code dashboard.charts} — exactly the
   * scenario where we need it to. Falling back to per-entity {@link #setFieldsInternal}
   * routes through the subclass's {@code setFields(entity, fields, relationIncludes)} which
   * honours the include passed in. Restore batches are typically small (single subtree
   * level), so the extra DB round-trips are acceptable for the correctness this buys.
   */
  private void hydrateRelationsForBulkUpdater(List<T> entities) {
    for (T entity : entities) {
      try {
        setFieldsInternal(entity, putFields, ALL);
      } catch (Exception ex) {
        // Best-effort: if hydration fails on a single entity the PUT updater may wipe its
        // HAS rows. restoreAdditionalChildren will still attempt to put them back, but log
        // so operators can correlate any missing-relationship reports with hydration noise
        // rather than digging through change-event history.
        LOG.warn(
            "Hydration failed for {} {}; HAS rows may be wiped before restore hook runs",
            entityType,
            entity.getId(),
            ex);
      }
    }
  }

  private void bulkDeleteReferencesAndRows(List<T> entities) {
    final List<UUID> ids = entityIds(entities);
    if (Entity.getJdbi() == null) {
      bulkCleanupReferences(entities);
      bulkDeleteEntityRows(entities);
      deleteCustomPropertyReferences(ids);
      cancelWorkflowInstances(ids);
      return;
    }
    // Same boundary as cleanup(): deadlock retry plus a deferral scope, since the cascade rewrites
    // the same hot relationship rows and the per-entity hooks it runs defer search writes.
    AtomicReference<Set<UUID>> holders = new AtomicReference<>(Set.of());
    flushInOneTransaction(
        () -> {
          lockRowsForDelete(entities);
          bulkCleanupReferences(entities);
          bulkDeleteEntityRows(entities);
          // After the entity rows' X locks, like the single-entity cleanup.
          holders.set(deleteCustomPropertyReferences(ids));
        });
    // Keep Flowable's separate transaction after the owning entity commit. See cleanup().
    PostCommitActionQueue.runOrDefer(() -> cancelWorkflowInstances(ids));
    removeCustomPropertyReferencesFromSearch(holders.get(), ids);
  }

  private List<UUID> entityIds(List<T> entities) {
    List<UUID> entityIds = new ArrayList<>(entities.size());
    for (T entity : entities) {
      entityIds.add(entity.getId());
    }
    return entityIds;
  }

  private void cancelWorkflowInstances(Collection<UUID> entityIds) {
    // Workflow-engine failures must never wedge a hard-delete; the entity rows are the source of
    // truth and the workflow cleanup is best effort.
    if (!WorkflowHandler.isInitialized()) {
      return;
    }
    try (var ignored = phase("bulkHardDeleteWorkflows")) {
      WorkflowHandler.getInstance().cancelInstancesForEntities(entityIds, "Entity deleted");
    } catch (Exception cancelEx) {
      LOG.warn(
          "Failed to cancel workflow instances for {} entities: {}",
          entityIds.size(),
          cancelEx.getMessage());
    }
  }

  private void bulkCleanupReferences(List<T> entities) {
    List<UUID> entityIds = new ArrayList<>(entities.size());
    List<String> entityIdStrings = new ArrayList<>(entities.size());
    for (T entity : entities) {
      entityIds.add(entity.getId());
      entityIdStrings.add(entity.getId().toString());
    }
    // The table order here is shared with cleanup() — entity_relationship, entity_extension, then
    // the FQN-prefix deletes — because the two paths delete the same rows whenever a direct delete
    // races a cascade over an overlapping subtree. Reorder one and you reintroduce an AB-BA
    // deadlock between them; change both together.
    //
    // Must run before batchDeleteRelationships: the Task 2.0 artifacts are found via the
    // entity --MENTIONED_IN--> artifact edge, which the relationship delete below removes.
    try (var ignored = phase("bulkHardDeleteFeedArtifacts")) {
      bulkDeleteFeedArtifactsAbout(entityIds);
    }
    try (var ignored = phase("bulkHardDeleteRelationships")) {
      daoCollection.relationshipDAO().batchDeleteRelationships(entityIds, entityType);
    }
    try (var ignored = phase("bulkHardDeleteExtensions")) {
      daoCollection.entityExtensionDAO().deleteAllBatch(entityIdStrings);
    }
    // field_relationship and tag_usage are keyed by FQN hash, so a single prefix delete on an
    // ancestor's FQN clears the whole subtree. For FQN-nested types the recursive delete root's
    // cleanup() already issues that prefix delete (deleteAllByPrefix /
    // deleteTagLabelsByTargetPrefix
    // on the root FQN covers every descendant), making these per-entity calls redundant — N no-op
    // round-trips for an N-entity subtree. Skip them for cascade-covered types and rely on the root
    // cleanup() prefix delete, unless the root keeps rows under its FQN for an entity the delete
    // leaves in place (CASCADE_ROOT_FQN_SHARED). Types not FQN-nested under their delete root
    // (e.g. flat-FQN teams) keep the per-entity path.
    if (shouldCleanupFqnDependents() && !reliesOnCascadeRootFqnCleanup()) {
      try (var ignored = phase("bulkHardDeleteFqnDependents")) {
        fqnKeyedRowCleanup()
            .delete(entities.stream().map(EntityInterface::getFullyQualifiedName).toList());
      }
    }
    try (var ignored = phase("bulkHardDeleteUsage")) {
      // entity_usage is keyed by id (not covered by the root's FQN-prefix cleanup), so descendants
      // must be cleared here — but in one IN-list delete per chunk instead of one per entity.
      daoCollection.usageDAO().deleteByIds(entityIds);
    }
    try (var ignored = phase("bulkHardDeleteConversations")) {
      Entity.getConversationRepository().deleteByEntity(entityType, entityIds);
    }
  }

  /**
   * Delete the Task 2.0 feed artifacts (tasks and announcements) that are about this entity.
   *
   * <p>The legacy feed cleanup only cleared the pre-2.0 {@code thread_entity} table, which no longer
   * exists now that conversations own their storage. Tasks and announcements moved to their own
   * tables in Task 2.0, so a hard delete left them behind as orphans whose {@code about} no longer
   * resolves. Both are reached through {@code entity --MENTIONED_IN--> artifact}, so they must be
   * collected here, before the entity's own relationship rows are removed.
   */
  private void deleteFeedArtifactsAbout(UUID entityId) {
    deleteFeedArtifacts(entityId, Entity.TASK, daoCollection.taskDAO());
    deleteFeedArtifacts(entityId, Entity.ANNOUNCEMENT, daoCollection.announcementDAO());
  }

  /** Best-effort, mirroring the legacy feed cleanup: a failure must not abort the hard delete. */
  private void deleteFeedArtifacts(UUID entityId, String artifactType, EntityDAO<?> artifactDao) {
    try {
      List<EntityRelationshipRecord> artifacts =
          daoCollection
              .relationshipDAO()
              .findTo(entityId, entityType, Relationship.MENTIONED_IN.ordinal(), artifactType);
      for (EntityRelationshipRecord artifact : artifacts) {
        daoCollection.relationshipDAO().deleteAll(artifact.getId(), artifactType);
        artifactDao.delete(artifact.getId());
      }
    } catch (Exception ex) {
      LOG.warn("Failed to delete {} about {} {}", artifactType, entityType, entityId, ex);
    }
  }

  /**
   * Bulk variant of {@link #deleteFeedArtifactsAbout(UUID)}: one batched {@code findTo} per artifact
   * type over the whole id set (2 lookups per chunk) instead of 2 per entity, keeping this path
   * consistent with the surrounding IN-list bulk deletes.
   */
  private void bulkDeleteFeedArtifactsAbout(List<UUID> entityIds) {
    bulkDeleteFeedArtifacts(entityIds, Entity.TASK, daoCollection.taskDAO());
    bulkDeleteFeedArtifacts(entityIds, Entity.ANNOUNCEMENT, daoCollection.announcementDAO());
  }

  /** Best-effort, mirroring the legacy feed cleanup: a failure must not abort the hard delete. */
  private void bulkDeleteFeedArtifacts(
      List<UUID> entityIds, String artifactType, EntityDAO<?> artifactDao) {
    try {
      List<String> fromIds = entityIds.stream().map(UUID::toString).toList();
      List<CollectionDAO.EntityRelationshipObject> artifacts =
          daoCollection
              .relationshipDAO()
              .findToBatch(fromIds, Relationship.MENTIONED_IN.ordinal(), entityType, artifactType);
      if (!artifacts.isEmpty()) {
        List<UUID> artifactIds =
            artifacts.stream().map(artifact -> UUID.fromString(artifact.getToId())).toList();
        daoCollection.relationshipDAO().batchDeleteRelationships(artifactIds, artifactType);
        artifactDao.deleteByIds(artifactIds);
      }
    } catch (Exception ex) {
      LOG.warn(
          "Failed to bulk delete {} about {} {} entities",
          artifactType,
          entityType,
          entityIds.size(),
          ex);
    }
  }

  private void bulkDeleteEntityRows(List<T> entities) {
    try (var ignored = phase("bulkHardDeleteRows")) {
      List<UUID> entityIds = new ArrayList<>(entities.size());
      for (T entity : entities) {
        entityIds.add(entity.getId());
      }
      dao.deleteByIds(entityIds);
    }
  }

  private void bulkInvalidate(List<T> entities) {
    for (T entity : entities) {
      invalidate(entity);
      // Mirror cleanup()'s NotFoundCache marker so a concurrent reader that re-populates
      // L1/Redis between bulkDeleteEntityRows and the next invalidate doesn't keep
      // returning a stale "found" entity. Without this the next get_by_name/find against
      // the same id or FQN can still hit the cache and return a deleted entity, which
      // breaks fixture teardown (DELETE returns 404 because the row is gone but Redis
      // still hands out the entity to the get_by_name probe). Deferred like cleanup()'s so an
      // enclosing rollback cannot leave a surviving row marked missing.
      PostCommitActionQueue.runOrDefer(() -> markEntityNotFound(entity));
    }
  }

  private void runHardDeleteAdditionalChildren(List<T> entities, String updatedBy) {
    for (T entity : entities) {
      hardDeleteAdditionalChildren(entity.getId(), updatedBy);
    }
  }

  /**
   * Hook called once per hard-deleted entity for repositories that have non-CONTAINS related
   * entities that need to be hard-deleted alongside the parent (e.g., charts attached to
   * dashboards via HAS). Default: no-op.
   */
  protected void hardDeleteAdditionalChildren(UUID id, String updatedBy) {
    // No-op. Override in subclasses for HAS-style related-entity hard delete.
  }

  /**
   * Hook for entity-type-specific cleanup invoked once per bulk-hard-delete batch. Default
   * implementation loops {@link #entitySpecificCleanup(String, EntityInterface)} so subclasses
   * keep current behavior. Override for true batching where external resources warrant it (e.g.,
   * Airflow DAG deregistration, S3 object cleanup, secrets-store purges).
   */
  protected void bulkEntitySpecificCleanup(List<T> entities, String deletedBy) {
    for (T entity : entities) {
      // Must be the deletedBy-aware overload: TableRepository overrides only that one (its
      // residual test case / test suite sweep credits the operator), and dispatching to the
      // no-arg variant silently skipped it for every entity deleted through an ancestor cascade.
      entitySpecificCleanup(deletedBy, entity);
    }
  }

  // ---- Shared phase helpers used by bulkRestoreSubtree / bulkSoftDeleteSubtree ----

  private List<T> loadForBulk(List<UUID> ids, Include include, String phaseName) {
    try (var ignored = phase(phaseName)) {
      return find(ids, include);
    }
  }

  private List<EntityUpdater> buildBulkUpdaters(
      List<T> originals, String updatedBy, Operation op, String phaseName, Consumer<T> mutator) {
    long now = System.currentTimeMillis();
    List<EntityUpdater> updaters = new ArrayList<>(originals.size());
    try (var ignored = phase(phaseName)) {
      for (T original : originals) {
        T updated = JsonUtils.readValue(JsonUtils.pojoToJson(original), entityClass);
        EntityUtil.recordWriter(updated, updatedBy);
        updated.setUpdatedAt(now);
        if (mutator != null) {
          mutator.accept(updated);
        }
        EntityUpdater updater = getUpdater(original, updated, op, null);
        updater.updateWithDeferredStore();
        updaters.add(updater);
      }
    }
    return updaters;
  }

  private List<EntityUpdater> filterChanged(List<EntityUpdater> updaters) {
    return updaters.stream().filter(u -> u.isVersionChanged() || u.isEntityChanged()).toList();
  }

  /**
   * Apply a batch of {@link EntityUpdater}s already in deferred-store state: write version
   * history, persist entity rows, invalidate caches, dispatch the bulk lifecycle event so
   * the search index handler updates ES, then emit change events. {@code phasePrefix} is
   * used to tag latency phases (e.g. {@code "bulkRestore"} →
   * {@code "bulkRestoreVersionHistory"}).
   *
   * <p>The lifecycle dispatch is required because the top-level
   * {@code restoreFromSearch}/{@code deleteFromSearch} cascade only flips the deleted flag on
   * child indexes whose docs join on the parent's id field. HAS-style descendants (e.g.,
   * charts attached to dashboards) and entity types without a {@code parent.id} field in
   * their ES mapping would otherwise drift — DB shows restored / soft-deleted, but ES still
   * reflects the previous state. {@code SearchIndexHandler.onEntitiesUpdated} batches the
   * writes via {@code updateEntitiesIndex}, so this is still bulk on the ES side. The RDF graph
   * gets the same descendants for the same reason: no cascade hook reaches it otherwise.
   */
  private void persistBulkUpdaters(List<EntityUpdater> changed, String phasePrefix) {
    writeBulkVersionHistory(changed, phasePrefix);
    List<T> changedEntities = changed.stream().map(EntityUpdater::getUpdated).toList();
    try (var ignored = phase(phasePrefix + "UpdateMany")) {
      updateMany(changedEntities);
    }
    try (var ignored = phase(phasePrefix + "Invalidate")) {
      invalidateMany(changedEntities);
    }
    try (var ignored = phase(phasePrefix + "LifecycleDispatch")) {
      hydrateForSearchIndex(changedEntities);
      EntityLifecycleEventDispatcher.getInstance().onEntitiesUpdated(changedEntities, null, null);
    }
    RdfUpdater.updateEntities(changedEntities);
    // Cascade children of a recursive delete/restore intentionally do NOT emit per-entity change
    // events. A single change event is recorded for the user-targeted root entity (see the delete
    // and restore paths in EntityResource). This keeps deleting a service with 100k descendants to
    // one audit-log entry and avoids 100k change_event inserts on the delete hot path.
  }

  /**
   * The search handler indexes the dispatched entities as they are, and a bulk updater loads only
   * what a PUT touches. Without the rest of what their documents carry (followers, votes, the owners
   * and domains a descendant inherits), the rewrite would blank those fields.
   */
  public final void hydrateForSearchIndex(List<T> entities) {
    if (!supportsSearch || searchRepository == null) {
      return;
    }
    setFieldsInBulk(
        getOnlySupportedFields(
            String.join(
                ",", searchRepository.getSearchIndexFactory().getReindexFieldsFor(entityType))),
        entities);
  }

  /**
   * Loads each indexed field that any of {@code entities} lacks, for the whole batch, and {@code
   * alwaysLoaded}. A write after a narrow read (e.g. a CSV import) then keeps the rest of its search
   * document without reloading the fields every entity holds (e.g. a table's columns). An unset
   * field the read covers (a patch field) is stored as written, so it is not read again. Returns
   * false, loading nothing, when an unset field is neither a patch field nor has a fetcher.
   */
  public final boolean loadUnsetFieldsForSearchIndex(List<T> entities, Set<String> alwaysLoaded) {
    Set<String> indexed =
        getOnlySupportedFields(
                String.join(
                    ",", searchRepository.getSearchIndexFactory().getReindexFieldsFor(entityType)))
            .getFieldList();
    Set<String> unset =
        indexed.stream()
            .filter(field -> entities.stream().anyMatch(entity -> isUnset(entity, field)))
            .collect(Collectors.toCollection(TreeSet::new));
    Set<String> toLoad = new TreeSet<>(alwaysLoaded);
    unset.stream().filter(fieldFetchers::containsKey).forEach(toLoad::add);
    boolean loadable =
        fieldFetchers.keySet().containsAll(alwaysLoaded)
            && unset.stream()
                .allMatch(
                    field ->
                        fieldFetchers.containsKey(field)
                            || patchFields.getFieldList().contains(field));
    if (loadable && !entities.isEmpty()) {
      loadFieldsForSearchIndex(entities, toLoad);
      // Owners and domains an entity has none of come from its parent, as a read fills them in
      Set<String> inherited = new TreeSet<>(toLoad);
      Stream.of(FIELD_OWNERS, FIELD_DOMAINS).filter(indexed::contains).forEach(inherited::add);
      setInheritedFields(entities, getFields(inherited));
    }
    return loadable;
  }

  // The getter of each indexed field, keyed by entity class and field name
  private static final Map<String, Optional<Method>> FIELD_GETTERS =
      Caffeine.newBuilder().maximumSize(1000).<String, Optional<Method>>build().asMap();

  private static boolean isUnset(EntityInterface<?> entity, String field) {
    Optional<Method> getter =
        FIELD_GETTERS.computeIfAbsent(
            entity.getClass().getName() + "#" + field, key -> getterOf(entity.getClass(), field));
    boolean unset = true;
    if (getter.isPresent()) {
      try {
        unset = getter.get().invoke(entity) == null;
      } catch (ReflectiveOperationException e) {
        LOG.debug("Could not read {} of {}", field, entity.getClass().getSimpleName(), e);
      }
    }
    return unset;
  }

  private static Optional<Method> getterOf(Class<?> type, String field) {
    String name = "get" + Character.toUpperCase(field.charAt(0)) + field.substring(1);
    return Arrays.stream(type.getMethods())
        .filter(method -> method.getName().equals(name) && method.getParameterCount() == 0)
        .findFirst();
  }

  private void writeBulkVersionHistory(List<EntityUpdater> changed, String phasePrefix) {
    try (var ignored = phase(phasePrefix + "VersionHistory")) {
      storeVersions(originalsOfNewVersions(changed));
    }
  }

  private List<T> originalsOfNewVersions(final List<EntityUpdater> updaters) {
    return updaters.stream()
        .filter(EntityUpdater::isVersionChanged)
        .map(EntityUpdater::getOriginal)
        .toList();
  }

  public final void addRelationship(
      UUID fromId, UUID toId, String fromEntity, String toEntity, Relationship relationship) {
    addRelationship(fromId, toId, fromEntity, toEntity, relationship, false);
  }

  public final void addRelationship(
      UUID fromId,
      UUID toId,
      String fromEntity,
      String toEntity,
      Relationship relationship,
      boolean bidirectional) {
    addRelationship(fromId, toId, fromEntity, toEntity, relationship, null, bidirectional);
  }

  public final void addRelationship(
      UUID fromId,
      UUID toId,
      String fromEntity,
      String toEntity,
      Relationship relationship,
      String json,
      boolean bidirectional) {
    addRelationship(fromId, toId, fromEntity, toEntity, relationship, "", json, bidirectional);
  }

  @Transaction
  public final void addRelationship(
      UUID fromId,
      UUID toId,
      String fromEntity,
      String toEntity,
      Relationship relationship,
      String relationType,
      String json,
      boolean bidirectional) {
    UUID from = fromId;
    UUID to = toId;
    if (bidirectional && fromId.compareTo(toId) > 0) {
      // For bidirectional relationship, instead of adding two row fromId -> toId and toId ->
      // fromId, just add one row where fromId is alphabetically less than toId
      from = toId;
      to = fromId;
    }
    daoCollection
        .relationshipDAO()
        .insert(
            from,
            to,
            fromEntity,
            toEntity,
            relationship.ordinal(),
            relationType == null ? "" : relationType,
            json);

    // Update RDF
    EntityRelationship entityRelationship =
        new EntityRelationship()
            .withFromId(fromId)
            .withToId(toId)
            .withFromEntity(fromEntity)
            .withToEntity(toEntity)
            .withRelationshipType(relationship);
    RdfUpdater.addRelationship(entityRelationship);

    if (bidirectional) {
      // Also add the reverse relationship to RDF
      EntityRelationship reverseRelationship =
          new EntityRelationship()
              .withFromId(toId)
              .withToId(fromId)
              .withFromEntity(toEntity)
              .withToEntity(fromEntity)
              .withRelationshipType(relationship);
      RdfUpdater.addRelationship(reverseRelationship);
    }
    // Drop cached bundle/owners/domains/container for both sides — relationship just changed and
    // any cached EntityReference list on either side is now stale. The FQN is unknown here so
    // by-name eviction is skipped; by-id and bundle eviction is what callers actually need.
    invalidateCacheForEntity(fromEntity, fromId, null);
    invalidateCacheForEntity(toEntity, toId, null);
  }

  @Transaction
  public final void bulkAddToRelationship(
      UUID fromId, List<UUID> toId, String fromEntity, String toEntity, Relationship relationship) {
    daoCollection
        .relationshipDAO()
        .bulkInsertToRelationship(fromId, toId, fromEntity, toEntity, relationship.ordinal());
    RdfUpdater.addRelationships(edgesTo(fromId, fromEntity, toId, toEntity, relationship));
    invalidateForBulkRelationship(fromId, toId, fromEntity, toEntity);
  }

  @Transaction
  public final void bulkRemoveToRelationship(
      UUID fromId, List<UUID> toId, String fromEntity, String toEntity, Relationship relationship) {
    daoCollection
        .relationshipDAO()
        .bulkRemoveToRelationship(fromId, toId, fromEntity, toEntity, relationship.ordinal());
    RdfUpdater.removeRelationships(edgesTo(fromId, fromEntity, toId, toEntity, relationship));
    invalidateForBulkRelationship(fromId, toId, fromEntity, toEntity);
  }

  /**
   * The graph mirrors relationship rows edge by edge, so a bulk SQL write that skipped it would
   * leave the graph's edges, team membership among them, diverged until the next reindex.
   */
  private static List<EntityRelationship> edgesTo(
      UUID fromId,
      String fromEntity,
      List<UUID> toIds,
      String toEntity,
      Relationship relationship) {
    return listOrEmpty(toIds).stream()
        .map(toId -> relationshipEdge(fromId, fromEntity, toId, toEntity, relationship))
        .toList();
  }

  private static EntityRelationship relationshipEdge(
      UUID fromId, String fromEntity, UUID toId, String toEntity, Relationship relationship) {
    return new EntityRelationship()
        .withFromId(fromId)
        .withToId(toId)
        .withFromEntity(fromEntity)
        .withToEntity(toEntity)
        .withRelationshipType(relationship);
  }

  private static void invalidateForBulkRelationship(
      UUID fromId, List<UUID> toIds, String fromEntity, String toEntity) {
    invalidateCacheForEntity(fromEntity, fromId, null);
    if (toIds == null) {
      return;
    }
    for (UUID toId : toIds) {
      invalidateCacheForEntity(toEntity, toId, null);
    }
  }

  public final List<EntityReference> findBoth(
      UUID entity1, String entityType1, Relationship relationship, String entity2) {
    // Find bidirectional relationship
    List<EntityReference> ids = new ArrayList<>();
    ids.addAll(findFrom(entity1, entityType1, relationship, entity2));
    ids.addAll(findTo(entity1, entityType1, relationship, entity2));
    // Sort the combined list to ensure consistent ordering
    ids.sort(EntityUtil.compareEntityReference);
    return ids;
  }

  public final List<EntityReference> findFrom(
      UUID toId, String toEntityType, Relationship relationship, String fromEntityType) {
    return findFrom(toId, toEntityType, relationship, fromEntityType, NON_DELETED);
  }

  public final List<EntityReference> findFrom(
      UUID toId,
      String toEntityType,
      Relationship relationship,
      String fromEntityType,
      Include include) {
    List<EntityRelationshipRecord> records =
        findFromRecords(toId, toEntityType, relationship, fromEntityType);
    return Entity.getEntityRelationshipRepository().getEntityReferences(records, include);
  }

  public final List<CollectionDAO.EntityRelationshipObject> findFromRecordsBatch(
      Set<String> toIds, String toEntityType, Relationship relationship, String fromEntityType) {
    return daoCollection
        .relationshipDAO()
        .findFromBatch(
            new ArrayList<>(toIds), relationship.ordinal(), fromEntityType, toEntityType);
  }

  public final List<CollectionDAO.EntityRelationshipObject> findToRecordsBatch(
      Set<String> fromIds, String fromEntityType, Relationship relationship, String toEntityType) {
    return daoCollection
        .relationshipDAO()
        .findToBatch(
            new ArrayList<>(fromIds), relationship.ordinal(), fromEntityType, toEntityType);
  }

  public final List<EntityRelationshipRecord> findFromRecords(
      UUID toId, String toEntityType, Relationship relationship, String fromEntityType) {
    // When fromEntityType is null, all the relationships from any entity is returned
    return fromEntityType == null
        ? daoCollection.relationshipDAO().findFrom(toId, toEntityType, relationship.ordinal())
        : daoCollection
            .relationshipDAO()
            .findFrom(toId, toEntityType, relationship.ordinal(), fromEntityType);
  }

  // mustHaveRelationship=false: a read must tolerate the CONTAINS row being concurrently
  // hard-deleted. The reader loads the entity row, then resolves its parent in a separate
  // statement;
  // if the entity is deleted in between, the row was seen but its relationship is gone. Returning
  // null there — rather than a 500 "does not have expected relationship contains" — mirrors
  // getFromEntityRef's existing tolerance of the parent entity being concurrently deleted
  // (EntityNotFoundException -> null), and deflakes concurrent list/get vs cascade hard-delete.
  public final EntityReference getContainer(UUID toId) {
    return getFromEntityRef(toId, Relationship.CONTAINS, null, false);
  }

  public final EntityReference getContainer(UUID toId, String fromEntityType) {
    return getFromEntityRef(toId, Relationship.CONTAINS, fromEntityType, false);
  }

  protected final Map<UUID, EntityReference> batchFetchContainers(
      List<T> entities, String fromEntityType, Include include) {
    Map<UUID, EntityReference> containerMap = new HashMap<>();
    if (entities == null || entities.isEmpty()) {
      return containerMap;
    }

    List<CollectionDAO.EntityRelationshipObject> relations =
        fromEntityType == null
            ? daoCollection
                .relationshipDAO()
                .findFromBatch(
                    entityListToStrings(entities), Relationship.CONTAINS.ordinal(), include)
            : daoCollection
                .relationshipDAO()
                .findFromBatch(
                    entityListToStrings(entities),
                    Relationship.CONTAINS.ordinal(),
                    fromEntityType,
                    include);

    if (nullOrEmpty(relations)) {
      return containerMap;
    }

    Map<String, Set<UUID>> idsByType = new HashMap<>();
    for (var relation : relations) {
      if (relation.getFromEntity() == null || relation.getFromId() == null) {
        continue;
      }
      idsByType
          .computeIfAbsent(relation.getFromEntity(), k -> new HashSet<>())
          .add(UUID.fromString(relation.getFromId()));
    }

    Map<String, Map<UUID, EntityReference>> refsByType = new HashMap<>();
    for (var entry : idsByType.entrySet()) {
      List<EntityReference> refs =
          Entity.getEntityReferencesByIds(
              entry.getKey(), new ArrayList<>(entry.getValue()), include);
      refsByType.put(
          entry.getKey(), refs.stream().collect(Collectors.toMap(EntityReference::getId, r -> r)));
    }

    for (var relation : relations) {
      if (relation.getFromEntity() == null
          || relation.getFromId() == null
          || relation.getToId() == null) {
        continue;
      }
      var refs = refsByType.get(relation.getFromEntity());
      if (refs == null) {
        continue;
      }
      EntityReference containerRef = refs.get(UUID.fromString(relation.getFromId()));
      if (containerRef != null) {
        containerMap.putIfAbsent(UUID.fromString(relation.getToId()), containerRef);
      }
    }

    return containerMap;
  }

  /**
   * Resolve each entity's inheritance parent from its live CONTAINS relationship. Used for ancestors
   * loaded via find() whose {@link #getParentReference} is not hydrated (e.g. a schema pulled in to
   * inherit a database service's domain). Only the parent id and type are taken from the relation
   * row -- {@link Entity#getEntitiesForInheritance} reloads the full parent -- so no extra reference
   * lookup is issued. If an entity has several live CONTAINS parents (a corrupt/duplicate edge) the
   * first is used and a warning logged, matching the single-entity read path
   * {@link #resolveParentReferenceFromToRecords}.
   */
  protected final Map<UUID, EntityReference> batchFetchInheritanceParents(List<T> entities) {
    Map<UUID, EntityReference> parentByEntityId = new HashMap<>();
    if (nullOrEmpty(entities)) {
      return parentByEntityId;
    }
    List<CollectionDAO.EntityRelationshipObject> relations =
        daoCollection
            .relationshipDAO()
            .findFromBatch(
                entityListToStrings(entities),
                Relationship.CONTAINS.ordinal(),
                Include.NON_DELETED);
    Set<UUID> warnedMultipleParents = new HashSet<>();
    for (var relation : relations) {
      if (relation.getToId() == null
          || nullOrEmpty(relation.getFromEntity())
          || nullOrEmpty(relation.getFromId())) {
        continue;
      }
      UUID entityId = UUID.fromString(relation.getToId());
      EntityReference parentRef =
          new EntityReference()
              .withId(UUID.fromString(relation.getFromId()))
              .withType(relation.getFromEntity());
      // putIfAbsent keeps the first parent; warn once per entity if more than one live edge exists.
      if (parentByEntityId.putIfAbsent(entityId, parentRef) != null
          && warnedMultipleParents.add(entityId)) {
        LOG.warn(
            "{} {} has multiple live CONTAINS parents; inheriting from the first "
                + "(possible duplicate/stale relationship rows)",
            entityType,
            entityId);
      }
    }
    return parentByEntityId;
  }

  public final EntityReference getFromEntityRef(
      UUID toId,
      String toEntity,
      Relationship relationship,
      String fromEntityType,
      boolean mustHaveRelationship) {
    // Container fast-path: cacheable only for hierarchical CONTAINS resolution where the
    // parent identity is stable. Other relationship types (OWNS, HAS, FOLLOWS, ...) change
    // per-write and must always hit the DB so downstream inheritance sees the freshest record.
    CachedRelationshipDao cacheDao =
        (fromEntityType == null
                && relationship == Relationship.CONTAINS
                && isCacheableEntityType(toEntity))
            ? CacheBundle.getCachedRelationshipDao()
            : null;
    if (cacheDao != null) {
      EntityReference cached = cacheDao.getContainer(toEntity, toId, relationship.ordinal());
      if (cached != null) {
        return cached;
      }
    }
    List<EntityRelationshipRecord> records =
        findFromRecords(toId, toEntity, relationship, fromEntityType);
    ensureSingleRelationship(
        toEntity, toId, records, relationship.value(), fromEntityType, mustHaveRelationship);
    if (!records.isEmpty()) {
      try {
        EntityReference parent =
            Entity.getEntityReferenceById(records.get(0).getType(), records.get(0).getId(), ALL);
        if (cacheDao != null && parent != null) {
          cacheDao.putContainer(toEntity, toId, relationship.ordinal(), parent);
        }
        return parent;
      } catch (EntityNotFoundException e) {
        // Entity was deleted but relationship still exists - return null
        LOG.debug(
            "Skipping deleted entity reference: {} {}",
            records.get(0).getType(),
            records.get(0).getId());
        return null;
      }
    }
    return null;
  }

  public final EntityReference getFromEntityRef(
      UUID toId, Relationship relationship, String fromEntityType, boolean mustHaveRelationship) {
    List<EntityRelationshipRecord> records =
        findFromRecords(toId, entityType, relationship, fromEntityType);
    ensureSingleRelationship(
        entityType, toId, records, relationship.value(), fromEntityType, mustHaveRelationship);
    if (!records.isEmpty()) {
      try {
        return Entity.getEntityReferenceById(records.get(0).getType(), records.get(0).getId(), ALL);
      } catch (EntityNotFoundException e) {
        // Entity was deleted but relationship still exists - return null
        LOG.info(
            "Skipping deleted entity reference in getFromEntityRef: {} {} - {}",
            records.get(0).getType(),
            records.get(0).getId(),
            e.getMessage());
        return null;
      }
    }
    return null;
  }

  public final List<EntityReference> getFromEntityRefs(
      UUID toId, Relationship relationship, String fromEntityType) {
    return getFromEntityRefs(toId, relationship, fromEntityType, NON_DELETED);
  }

  public final List<EntityReference> getFromEntityRefs(
      UUID toId, Relationship relationship, String fromEntityType, Include include) {
    List<EntityRelationshipRecord> records =
        findFromRecords(toId, entityType, relationship, fromEntityType);
    if (!records.isEmpty()) {
      List<EntityReference> refs =
          Entity.getEntityRelationshipRepository().getEntityReferences(records, include);
      return refs.isEmpty() ? null : refs;
    }
    return null;
  }

  public final EntityReference getToEntityRef(
      UUID fromId, Relationship relationship, String toEntityType, boolean mustHaveRelationship) {
    List<EntityRelationshipRecord> records =
        findToRecords(fromId, entityType, relationship, toEntityType);
    ensureSingleRelationship(
        entityType, fromId, records, relationship.value(), toEntityType, mustHaveRelationship);
    if (!records.isEmpty()) {
      try {
        return getEntityReferenceById(records.get(0).getType(), records.get(0).getId(), ALL);
      } catch (EntityNotFoundException e) {
        // Entity was deleted but relationship still exists - return null
        LOG.debug(
            "Skipping deleted entity reference: {} {}",
            records.get(0).getType(),
            records.get(0).getId());
        return null;
      }
    }
    return null;
  }

  public static void ensureSingleRelationship(
      String entityType,
      UUID id,
      List<EntityRelationshipRecord> relations,
      String relationshipName,
      String toEntityType,
      boolean mustHaveRelationship) {
    // An entity can have only one relationship
    if (mustHaveRelationship && relations.isEmpty()) {
      throw new EntityRelationshipNotFoundException(
          CatalogExceptionMessage.entityRelationshipNotFound(
              entityType, id, relationshipName, toEntityType));
    }
    if (!mustHaveRelationship && relations.isEmpty()) {
      return;
    }
    if (relations.size() != 1) {
      LOG.warn(
          "Possible database issues - multiple relations {} for entity {}:{}",
          relationshipName,
          entityType,
          id);
    }
  }

  public final List<EntityReference> findTo(
      UUID fromId, String fromEntityType, Relationship relationship, String toEntityType) {
    return findTo(fromId, fromEntityType, relationship, toEntityType, NON_DELETED);
  }

  public final List<EntityReference> findTo(
      UUID fromId,
      String fromEntityType,
      Relationship relationship,
      String toEntityType,
      Include include) {
    // When toEntityType is null, all the relationships to any entity is returned
    List<EntityRelationshipRecord> records =
        findToRecords(fromId, fromEntityType, relationship, toEntityType);
    return Entity.getEntityRelationshipRepository().getEntityReferences(records, include);
  }

  public final List<EntityRelationshipRecord> findToRecords(
      UUID fromId, String fromEntityType, Relationship relationship, String toEntityType) {
    // When toEntityType is null, all the relationships to any entity is returned
    return toEntityType == null
        ? daoCollection.relationshipDAO().findTo(fromId, fromEntityType, relationship.ordinal())
        : daoCollection
            .relationshipDAO()
            .findTo(fromId, fromEntityType, relationship.ordinal(), toEntityType);
  }

  public final void deleteRelationship(
      UUID fromId,
      String fromEntityType,
      UUID toId,
      String toEntityType,
      Relationship relationship) {
    daoCollection
        .relationshipDAO()
        .delete(fromId, fromEntityType, toId, toEntityType, relationship.ordinal());

    // Update RDF
    EntityRelationship entityRelationship =
        new EntityRelationship()
            .withFromId(fromId)
            .withToId(toId)
            .withFromEntity(fromEntityType)
            .withToEntity(toEntityType)
            .withRelationshipType(relationship);
    RdfUpdater.removeRelationship(entityRelationship);
    // Drop cached bundle/owners/domains/container on both sides — same reason as addRelationship.
    invalidateCacheForEntity(fromEntityType, fromId, null);
    invalidateCacheForEntity(toEntityType, toId, null);
  }

  public final void deleteTo(
      UUID toId, String toEntityType, Relationship relationship, String fromEntityType) {
    final List<EntityRelationship> removed =
        RdfUpdater.mirrorsRelationship(fromEntityType, toEntityType, relationship)
            ? liveEdgesTo(toId, toEntityType, relationship, fromEntityType)
            : List.of();
    if (fromEntityType == null) {
      daoCollection.relationshipDAO().deleteTo(toId, toEntityType, relationship.ordinal());
    } else {
      daoCollection
          .relationshipDAO()
          .deleteTo(toId, toEntityType, relationship.ordinal(), fromEntityType);
    }
    RdfUpdater.removeRelationships(removed);
  }

  public final void deleteFrom(
      UUID fromId, String fromEntityType, Relationship relationship, String toEntityType) {
    final List<EntityRelationship> removed =
        RdfUpdater.mirrorsRelationship(fromEntityType, toEntityType, relationship)
            ? liveEdgesFrom(fromId, fromEntityType, relationship, toEntityType)
            : List.of();
    daoCollection
        .relationshipDAO()
        .deleteFrom(fromId, fromEntityType, relationship.ordinal(), toEntityType);
    RdfUpdater.removeRelationships(removed);
  }

  private List<EntityRelationship> liveEdgesTo(
      UUID toId, String toEntityType, Relationship relationship, String fromEntityType) {
    final List<EntityRelationshipRecord> rows =
        fromEntityType == null
            ? daoCollection.relationshipDAO().findFrom(toId, toEntityType, relationship.ordinal())
            : daoCollection
                .relationshipDAO()
                .findFrom(toId, toEntityType, relationship.ordinal(), fromEntityType);
    return rows.stream()
        .map(row -> relationshipEdge(row.getId(), row.getType(), toId, toEntityType, relationship))
        .toList();
  }

  private List<EntityRelationship> liveEdgesFrom(
      UUID fromId, String fromEntityType, Relationship relationship, String toEntityType) {
    return daoCollection
        .relationshipDAO()
        .findTo(fromId, fromEntityType, relationship.ordinal(), toEntityType)
        .stream()
        .map(
            row ->
                relationshipEdge(fromId, fromEntityType, row.getId(), row.getType(), relationship))
        .toList();
  }

  public final void validateUsers(List<EntityReference> entityReferences) {
    if (entityReferences != null) {
      for (EntityReference entityReference : entityReferences) {
        EntityReference ref =
            entityReference.getId() != null
                ? getEntityReferenceById(USER, entityReference.getId(), ALL)
                : Entity.getEntityReferenceByName(
                    USER, entityReference.getFullyQualifiedName(), ALL);
        EntityUtil.copy(ref, entityReference);
      }
      entityReferences.sort(EntityUtil.compareEntityReference);
    }
  }

  private static boolean validateIfAllRefsAreEntityType(
      List<EntityReference> list, String entityType) {
    return list.stream().allMatch(obj -> obj.getType().equals(entityType));
  }

  public static void validateReviewers(List<EntityReference> entityReferences) {
    if (!nullOrEmpty(entityReferences)) {
      boolean areAllTeam = validateIfAllRefsAreEntityType(entityReferences, TEAM);
      boolean areAllUsers = validateIfAllRefsAreEntityType(entityReferences, USER);
      if (areAllTeam) {
        // If all are team then only one team is allowed
        if (entityReferences.size() > 1) {
          throw new IllegalArgumentException("Only one team can be assigned as reviewer.");
        } else {
          EntityReference ref =
              entityReferences.get(0).getId() != null
                  ? getEntityReferenceById(TEAM, entityReferences.get(0).getId(), ALL)
                  : Entity.getEntityReferenceByName(
                      TEAM, entityReferences.get(0).getFullyQualifiedName(), ALL);
          EntityUtil.copy(ref, entityReferences.get(0));
        }
      } else if (areAllUsers) {
        for (EntityReference entityReference : entityReferences) {
          EntityReference ref =
              entityReference.getId() != null
                  ? getEntityReferenceById(USER, entityReference.getId(), ALL)
                  : Entity.getEntityReferenceByName(
                      USER, entityReference.getFullyQualifiedName(), ALL);
          EntityUtil.copy(ref, entityReference);
        }
      } else {
        throw new IllegalArgumentException(
            "Invalid Reviewer Type. Only one team or multiple users can be assigned as reviewer.");
      }
      entityReferences.sort(EntityUtil.compareEntityReference);
    }
  }

  public final void validateRoles(List<EntityReference> roles) {
    if (roles != null) {
      for (EntityReference entityReference : roles) {
        EntityReference ref = getEntityReferenceById(Entity.ROLE, entityReference.getId(), ALL);
        EntityUtil.copy(ref, entityReference);
      }
      roles.sort(EntityUtil.compareEntityReference);
    }
  }

  final void validatePolicies(List<EntityReference> policies) {
    if (policies != null) {
      for (EntityReference entityReference : policies) {
        EntityReference ref = getEntityReferenceById(Entity.POLICY, entityReference.getId(), ALL);
        EntityUtil.copy(ref, entityReference);
      }
      policies.sort(EntityUtil.compareEntityReference);
    }
  }

  public final List<EntityReference> getOwners(T entity) {
    return getOwners(entity, NON_DELETED);
  }

  public final List<EntityReference> getOwners(T entity, Include include) {
    if (!supportsOwners) {
      return Collections.emptyList();
    }

    Optional<List<EntityReference>> bundleOwners =
        getRelationsFromReadBundle(entity, FIELD_OWNERS, include);
    if (bundleOwners.isPresent()) {
      return bundleOwners.get();
    }

    // Try to get from cache first (only for NON_DELETED as cache stores non-deleted data)
    var cachedRelationshipDao =
        isCacheableEntityType(entityType) ? CacheBundle.getCachedRelationshipDao() : null;
    if (include == NON_DELETED && cachedRelationshipDao != null) {
      List<EntityReference> cached = cachedRelationshipDao.getOwners(entityType, entity.getId());
      if (cached != null) {
        LOG.debug("CACHE HIT: Retrieved owners from cache for {} {}", entityType, entity.getId());
        return cached;
      }
    }

    // Fall back to database
    List<EntityReference> owners =
        findFrom(entity.getId(), entityType, Relationship.OWNS, null, include);

    // Cache the result for next time (only for NON_DELETED)
    if (include == NON_DELETED && cachedRelationshipDao != null && owners != null) {
      String ownersJson = JsonUtils.pojoToJson(owners);
      cachedRelationshipDao.putOwners(entityType, entity.getId(), ownersJson);
    }

    return owners;
  }

  public final List<EntityReference> getOwners(EntityReference ref) {
    return getOwners(ref, NON_DELETED);
  }

  public final List<EntityReference> getOwners(EntityReference ref, Include include) {
    return supportsOwners ? getFromEntityRefs(ref.getId(), Relationship.OWNS, null, include) : null;
  }

  protected List<EntityReference> getDomains(T entity) {
    return getDomains(entity, NON_DELETED);
  }

  protected List<EntityReference> getDomains(T entity, Include include) {
    if (!supportsDomains) {
      return null;
    }

    Optional<List<EntityReference>> bundleDomains =
        getRelationsFromReadBundle(entity, FIELD_DOMAINS, include);
    if (bundleDomains.isPresent()) {
      return bundleDomains.get();
    }

    if (entity.getId() == null) {
      LOG.error(
          "Entity has null ID when getting domains! Entity type: {}, Entity: {}",
          entityType,
          entity);
      return null;
    }

    // Try to get from cache first (only for NON_DELETED as cache stores non-deleted data)
    var cachedRelationshipDao =
        isCacheableEntityType(entityType) ? CacheBundle.getCachedRelationshipDao() : null;
    if (include == NON_DELETED && cachedRelationshipDao != null) {
      List<EntityReference> cached = cachedRelationshipDao.getDomains(entityType, entity.getId());
      if (cached != null) {
        LOG.debug("CACHE HIT: Retrieved domains from cache for {} {}", entityType, entity.getId());
        return cached;
      }
    }

    // Fall back to database
    List<EntityReference> domains =
        getFromEntityRefs(entity.getId(), Relationship.HAS, DOMAIN, include);

    // Cache the result for next time (only for NON_DELETED)
    if (include == NON_DELETED && cachedRelationshipDao != null && domains != null) {
      String domainsJson = JsonUtils.pojoToJson(domains);
      cachedRelationshipDao.putDomains(entityType, entity.getId(), domainsJson);
    }

    return domains;
  }

  private List<EntityReference> getDataProducts(T entity) {
    return getDataProducts(entity, NON_DELETED);
  }

  private List<EntityReference> getDataProducts(T entity, Include include) {
    if (!supportsDataProducts) {
      return null;
    }

    Optional<List<EntityReference>> bundleDataProducts =
        getRelationsFromReadBundle(entity, FIELD_DATA_PRODUCTS, include);
    return bundleDataProducts.orElseGet(
        () -> findFrom(entity.getId(), entityType, Relationship.HAS, DATA_PRODUCT, include));
  }

  protected List<EntityReference> getDataProducts(UUID entityId, String entityType) {
    return getDataProducts(entityId, entityType, NON_DELETED);
  }

  protected List<EntityReference> getDataProducts(
      UUID entityId, String entityType, Include include) {
    return findFrom(entityId, entityType, Relationship.HAS, DATA_PRODUCT, include);
  }

  protected EntityReference getDataContract(T entity) {
    return getDataContract(entity, NON_DELETED);
  }

  protected EntityReference getDataContract(T entity, Include include) {
    if (!supportsDataContract) {
      return null;
    }

    Optional<List<EntityReference>> bundleDataContract =
        getRelationsFromReadBundle(entity, FIELD_DATA_CONTRACT, include);
    if (bundleDataContract.isPresent()) {
      List<EntityReference> refs = bundleDataContract.get();
      return (refs == null || refs.isEmpty()) ? null : refs.get(0);
    }

    List<EntityReference> refs =
        findTo(entity.getId(), entityType, Relationship.CONTAINS, DATA_CONTRACT, include);
    return refs.isEmpty() ? null : refs.get(0);
  }

  public EntityInterface<?> getParentEntity(T entity, String fields) {
    return null;
  }

  public final EntityReference getParent(T entity) {
    return getFromEntityRef(entity.getId(), Relationship.CONTAINS, entityType, false);
  }

  protected List<EntityReference> getChildren(T entity) {
    return getChildren(entity, NON_DELETED);
  }

  protected List<EntityReference> getChildren(T entity, Include include) {
    Optional<List<EntityReference>> bundleChildren =
        getRelationsFromReadBundle(entity, FIELD_CHILDREN, include);
    return bundleChildren.orElseGet(
        () -> findTo(entity.getId(), entityType, Relationship.CONTAINS, entityType, include));
  }

  protected List<EntityReference> getReviewers(T entity) {
    return getReviewers(entity, NON_DELETED);
  }

  protected List<EntityReference> getReviewers(T entity, Include include) {
    Optional<List<EntityReference>> bundleReviewers =
        getRelationsFromReadBundle(entity, FIELD_REVIEWERS, include);
    return bundleReviewers.orElseGet(
        () ->
            supportsReviewers
                ? findFrom(entity.getId(), entityType, Relationship.REVIEWS, null, include)
                : null);
  }

  protected List<EntityReference> getExperts(T entity) {
    return getExperts(entity, NON_DELETED);
  }

  protected List<EntityReference> getExperts(T entity, Include include) {
    Optional<List<EntityReference>> bundleExperts =
        getRelationsFromReadBundle(entity, FIELD_EXPERTS, include);
    return bundleExperts.orElseGet(
        () ->
            supportsExperts
                ? findTo(entity.getId(), entityType, Relationship.EXPERT, USER, include)
                : null);
  }

  public final void inheritDomains(T entity, Fields fields, EntityInterface<?> parent) {
    if (fields.contains(FIELD_DOMAINS) && nullOrEmpty(entity.getDomains()) && parent != null) {
      entity.setDomains(inheritedEntityReferences(parent.getDomains()));
    }
  }

  public final void inheritDataProducts(T entity, Fields fields, EntityInterface<?> parent) {
    if (fields.contains(FIELD_DATA_PRODUCTS)
        && nullOrEmpty(entity.getDataProducts())
        && parent != null) {
      entity.setDataProducts(inheritedEntityReferences(parent.getDataProducts()));
    }
  }

  public final void inheritFollowers(T entity, Fields fields, EntityInterface<?> parent) {
    if (fields.contains(FIELD_FOLLOWERS) && nullOrEmpty(entity.getFollowers()) && parent != null) {
      entity.setFollowers(inheritedEntityReferences(parent.getFollowers()));
    }
  }

  public final void inheritOwners(T entity, Fields fields, EntityInterface<?> parent) {
    if (fields.contains(FIELD_OWNERS) && nullOrEmpty(entity.getOwners()) && parent != null) {
      entity.setOwners(getInheritedOwners(entity, fields, parent));
    }
  }

  public final List<EntityReference> getInheritedOwners(
      T entity, Fields fields, EntityInterface<?> parent) {
    if (fields.contains(FIELD_OWNERS) && nullOrEmpty(entity.getOwners()) && parent != null) {
      return inheritedEntityReferences(parent.getOwners());
    }
    return entity.getOwners();
  }

  public final void inheritExperts(T entity, Fields fields, EntityInterface<?> parent) {
    if (fields.contains(FIELD_EXPERTS) && nullOrEmpty(entity.getExperts()) && parent != null) {
      entity.setExperts(getInheritedExperts(entity, fields, parent));
    }
  }

  public final List<EntityReference> getInheritedExperts(
      T entity, Fields fields, EntityInterface<?> parent) {
    if (fields.contains(FIELD_EXPERTS) && nullOrEmpty(entity.getExperts()) && parent != null) {
      return inheritedEntityReferences(parent.getExperts());
    }
    return entity.getExperts();
  }

  public final void inheritReviewers(T entity, Fields fields, EntityInterface<?> parent) {
    if (fields.contains(FIELD_REVIEWERS) && parent != null) {
      entity.setReviewers(
          mergedInheritedEntityRefs(
              entity.getReviewers(), inheritedEntityReferences(parent.getReviewers())));
    }
  }

  /**
   * Merges the parent's tags into the entity's own, when tag propagation is enabled.
   *
   * <p>Merge rather than replace, unlike {@link #inheritDomains}: a tag from the service is an
   * addition to whatever the asset carries, not a fallback for an asset that has none. Applied at
   * each hop, so a service tag reaches a table through database and schema.
   *
   * <p>Inherited labels are stamped {@code DERIVED}, which the platform already treats as
   * not-user-editable, so a propagated tag cannot be removed from the asset — only from the parent
   * it came from. Nothing is persisted; this is a read-time view, so turning the setting off
   * restores the previous answer immediately and no {@code tag_usage} rows are written.
   */
  public final void inheritTags(T entity, Fields fields, EntityInterface<?> parent) {
    if (supportsTags) {
      applyInheritedTags(entity, fields, parent);
    }
  }

  /**
   * The propagation rules themselves, free of any repository state so they can be exercised
   * directly. Package-private for {@code InheritTagsTest}.
   */
  static void applyInheritedTags(
      EntityInterface<?> entity, Fields fields, EntityInterface<?> parent) {
    if (fields == null || !fields.contains(FIELD_TAGS) || parent == null) {
      return;
    }
    List<TagLabel> inherited = inheritedTagLabels(parent.getTags());
    if (!inherited.isEmpty()) {
      entity.setTags(mergeInheritedTags(entity.getTags(), inherited));
    }
  }

  /**
   * Adds labels inherited from a parent to an asset's own. Shared by entity inheritance and by the
   * glossary terms a field inherits from its entity ({@code Entity#populateEntityFieldTags}), so the
   * two follow the same rules.
   */
  public static List<TagLabel> mergeInheritedTags(
      List<TagLabel> ownTags, List<TagLabel> inherited) {
    List<TagLabel> merged = new ArrayList<>(listOrEmpty(ownTags));
    Set<String> existing =
        merged.stream().map(TagLabel::getTagFQN).collect(Collectors.toCollection(HashSet::new));
    Set<String> ownParents =
        merged.stream()
            .map(tag -> FullyQualifiedName.getParentFQN(tag.getTagFQN()))
            .collect(Collectors.toSet());
    for (TagLabel tag : listOrEmpty(inherited)) {
      // The asset's own label wins; an inherited duplicate would otherwise shadow it as read-only.
      if (existing.contains(tag.getTagFQN()) || conflictsWithOwnTag(tag, ownParents)) {
        continue;
      }
      existing.add(tag.getTagFQN());
      merged.add(tag);
    }
    return merged;
  }

  /**
   * Whether an inherited label would put the entity in two classes at once. Under a mutually
   * exclusive classification an entity may carry only one tag -- {@code Tier.Tier1} or
   * {@code Tier.Tier2}, never both -- and the asset's own, more specific choice is the one to keep.
   *
   * <p>Inheritance runs on the read path, where {@code checkMutuallyExclusive} never does: that
   * guard validates writes. Without this, a table tagged {@code Tier.Tier2} under a database tagged
   * {@code Tier.Tier1} reports both, a combination the write path would have rejected. {@code Tier}
   * is a system classification and mutually exclusive out of the box, so this needs no unusual
   * setup to reach.
   *
   * <p>The cheap string comparison comes first so the classification lookup behind {@link
   * TagLabelUtil#mutuallyExclusive} only happens for a label that actually collides.
   */
  private static boolean conflictsWithOwnTag(TagLabel inherited, Set<String> ownParents) {
    return ownParents.contains(FullyQualifiedName.getParentFQN(inherited.getTagFQN()))
        && TagLabelUtil.mutuallyExclusive(inherited);
  }

  /** Copies so the parent's own labels are not mutated, and marks the copies as derived. */
  public static List<TagLabel> inheritedTagLabels(List<TagLabel> tags) {
    if (nullOrEmpty(tags)) {
      return Collections.emptyList();
    }
    return tags.stream().map(EntityRepository::derivedTagLabel).toList();
  }

  /**
   * Field-by-field rather than {@link JsonUtils#deepCopy}, which serializes the label into a token
   * buffer and parses it back. This runs once per parent label per entity, so a thousand-row list
   * page under a service carrying a handful of tags would otherwise pay thousands of Jackson round
   * trips per hop to change one enum. {@code style} and {@code metadata} are the only non-scalar
   * fields and are copied in turn when set, so the parent still shares nothing mutable with the
   * copy.
   */
  private static TagLabel derivedTagLabel(TagLabel tag) {
    return new TagLabel()
        .withTagFQN(tag.getTagFQN())
        .withName(tag.getName())
        .withDisplayName(tag.getDisplayName())
        .withDescription(tag.getDescription())
        .withStyle(tag.getStyle() == null ? null : JsonUtils.deepCopy(tag.getStyle(), Style.class))
        .withSource(tag.getSource())
        .withLabelType(TagLabel.LabelType.DERIVED)
        .withState(tag.getState())
        .withHref(tag.getHref())
        .withReason(tag.getReason())
        .withAppliedAt(tag.getAppliedAt())
        .withAppliedBy(tag.getAppliedBy())
        .withMetadata(
            tag.getMetadata() == null
                ? null
                : JsonUtils.deepCopy(tag.getMetadata(), TagLabelMetadata.class));
  }

  private List<EntityReference> inheritedEntityReferences(List<EntityReference> references) {
    if (nullOrEmpty(references)) {
      return Collections.emptyList();
    }
    return references.stream()
        .map(
            reference -> {
              EntityReference copy = JsonUtils.deepCopy(reference, EntityReference.class);
              copy.setInherited(true);
              return copy;
            })
        .toList();
  }

  protected List<EntityReference> getValidatedOwners(List<EntityReference> owners) {
    if (nullOrEmpty(owners)) {
      return owners;
    }
    // Check if owners are inherited. If so, ignore the validation
    if (owners.stream().allMatch(owner -> owner.getInherited() != null && owner.getInherited())) {
      return owners;
    }

    // populate owner entityRefs with all fields
    List<EntityReference> refs = validateOwners(owners);
    if (nullOrEmpty(refs)) {
      return owners;
    }
    refs.sort(Comparator.comparing(EntityReference::getName));
    return refs;
  }

  protected List<EntityReference> getValidatedDomains(List<EntityReference> domains) {
    if (nullOrEmpty(domains)) {
      return domains;
    }
    // Check if owners are inherited. If so, ignore the validation
    if (domains.stream()
        .allMatch(domain -> domain.getInherited() != null && domain.getInherited())) {
      return domains;
    }

    // populate owner entityRefs with all fields
    List<EntityReference> refs = validateDomainsByRef(domains);
    if (nullOrEmpty(refs)) {
      return domains;
    }
    refs.sort(Comparator.comparing(EntityReference::getName));
    return refs;
  }

  /**
   * The own domains an update leaves on {@code original}, or null when it keeps the stored ones:
   * only a PATCH clears them by sending none, and a bot's PUT never replaces a non-empty
   * assignment. The updater stores domains by this rule, and a domain move is authorized against
   * it.
   */
  protected List<EntityReference> writtenDomains(
      final T original, final T updated, final Operation operation, final boolean byBot) {
    final List<EntityReference> sent = EntityUpdater.getEntityReferences(updated.getDomains());
    final boolean keepsStored =
        (!operation.isPatch() && sent.isEmpty())
            || (operation.isPut() && byBot && !nullOrEmpty(original.getDomains()));
    return keepsStored ? null : sent;
  }

  public final boolean preservesOwnersOnPut(T original, String updatedBy) {
    return updatedBy != null
        && !nullOrEmpty(original.getOwners())
        && preservesOwnersOnPut(
            original.getOwners(), Boolean.TRUE.equals(authorOf(updatedBy).getIsBot()), false);
  }

  private boolean preservesOwnersOnPut(
      List<EntityReference> owners, boolean byBot, boolean overrideMetadata) {
    return byBot && !overrideMetadata && !EntityUpdater.getEntityReferences(owners).isEmpty();
  }

  /** The user a write records as its author; {@code admin} is the system, an unknown name a user. */
  protected static User authorOf(final String userName) {
    final User author =
        SecurityUtil.sameIdentifier(userName, ADMIN_USER_NAME)
            ? new User().withName(ADMIN_USER_NAME).withIsAdmin(true)
            : findEntityByNameOrNull(USER, userName, ALL);
    return author == null ? new User().withName(userName).withIsAdmin(false) : author;
  }

  /**
   * Refuses a write that moves {@code original} into domains its author may not move it into:
   * EditDomains, evaluated on the entity as the write leaves it. Every way of writing an entity
   * calls this before the write is stored or held for approval. A system write is not checked.
   */
  protected final void authorizeDomainWrite(
      final T original, final T updated, final ChangeActor actor, final Edit.Kind kind) {
    final List<EntityReference> written =
        checksDomainsWrittenBy(actor) ? domainsWrittenBy(original, updated, actor, kind) : null;
    final List<EntityReference> own = EntityUpdater.getEntityReferences(original.getDomains());
    final List<List<EntityReference>> targets =
        written == null ? List.of() : moveTargets(own, domainsLeftBy(original, own, written));
    if (!targets.isEmpty()) {
      authorizeDomains(original, targets, actor);
    }
  }

  /**
   * The domains a write leaves the entity in. Clearing its own domains leaves it in the ones it then
   * inherits, so the clear is authorized as a move into them.
   */
  private List<EntityReference> domainsLeftBy(
      final T original, final List<EntityReference> own, final List<EntityReference> written) {
    return written.isEmpty() && !own.isEmpty() ? inheritedDomains(original) : written;
  }

  /**
   * The domain lists a write is authorized against, given the entity's own domains and the ones the
   * write leaves. Each domain the write adds is a target of its own, because hasDomain() passes when
   * any domain matches. A write that only removes domains is authorized against the domains it
   * leaves, and one that keeps them needs no check. See
   * ADR:2026-10-21-domain-moves-are-authorized-in-the-write-pipeline.
   */
  static List<List<EntityReference>> moveTargets(
      final List<EntityReference> ownDomains, final List<EntityReference> written) {
    final Set<UUID> storedIds = referenceIds(ownDomains);
    final List<List<EntityReference>> added =
        written.stream()
            .filter(domain -> !storedIds.contains(domain.getId()))
            .map(List::of)
            .toList();
    final boolean removesOnly = added.isEmpty() && !storedIds.equals(referenceIds(written));
    return removesOnly ? List.of(written) : added;
  }

  private boolean checksDomainsWrittenBy(final ChangeActor actor) {
    return authorDecidesDomains() && !actor.system();
  }

  /**
   * Whether the author of a write decides this entity's domains. A repository whose entities take
   * them from another entity on every write returns false, so following that entity into a new
   * domain is never authorized as the author's move.
   */
  protected boolean authorDecidesDomains() {
    return supportsDomains;
  }

  private List<EntityReference> domainsWrittenBy(
      final T original, final T updated, final ChangeActor actor, final Edit.Kind kind) {
    return switch (kind) {
      case PATCH -> writtenDomains(original, updated, Operation.PATCH, false);
      case PUT -> writtenDomains(
          original,
          updated,
          Operation.PUT,
          Boolean.TRUE.equals(authorOf(actor.userName()).getIsBot()));
      case IMPORT_UPDATE, IMPORT_ROW -> EntityUpdater.getEntityReferences(updated.getDomains());
    };
  }

  private static Set<UUID> referenceIds(final List<EntityReference> references) {
    return references.stream().map(EntityReference::getId).collect(Collectors.toSet());
  }

  // A user's write is never let through unchecked: without an authorizer it is refused.
  private void authorizeDomains(
      final T original, final List<List<EntityReference>> targets, final ChangeActor actor) {
    final Authorizer authorizer = Entity.getAuthorizer();
    if (authorizer == null) {
      throw new IllegalStateException(
          "No authorizer is registered to check the domain change by " + actor.userName());
    }
    // Loaded by id as a request is authorized: a PUT or bulk original carries no inherited owners,
    // so an owner through the parent would not be seen.
    final ResourceContextInterface stored =
        new ResourceContext<>(entityType, original.getId(), null, ALL);
    for (final List<EntityReference> target : targets) {
      authorizeMove(authorizer, actor, stored, target);
    }
  }

  private void authorizeMove(
      final Authorizer authorizer,
      final ChangeActor actor,
      final ResourceContextInterface stored,
      final List<EntityReference> target) {
    final OperationContext editDomains =
        new OperationContext(entityType, MetadataOperation.EDIT_DOMAINS);
    try {
      authorizer.authorizeActor(
          actor, editDomains, new UpdatedDomainsResourceContext(stored, target));
    } catch (AuthorizationException e) {
      throw new AuthorizationException(
          CatalogExceptionMessage.domainPermissionNotAllowed(
              actor.userName(), target, List.of(MetadataOperation.EDIT_DOMAINS)),
          e);
    }
  }

  private static final Set<Edit.Kind> CSV_IMPORT_KINDS =
      Set.of(Edit.Kind.IMPORT_UPDATE, Edit.Kind.IMPORT_ROW);

  /**
   * Admits a write of {@code original}, loaded with the fields policies read: its domain move and
   * the repository's own write checks are authorized, then an approval workflow may hold it.
   */
  public final Optional<StagedChange> admit(
      final T original, final T updated, final ChangeActor actor, final Edit edit) {
    authorizeDomainWrite(original, updated, actor, edit.kind());
    if (!CSV_IMPORT_KINDS.contains(edit.kind())) {
      authorizeUserWrite(original, updated, actor, edit);
    }
    return ApprovalGate.admit(original, updated, actor.userName(), actor.impersonatedBy(), edit);
  }

  /**
   * The checks a repository adds to a user's write of one of its entities, on top of the request's
   * policy check and the domain move check. {@code original} is the entity as stored, with the
   * fields the write loads, and {@code edit} the kind of write; both are null for a create. {@code
   * updated} is the prepared entity the write stores. {@code createInternal}, the create branch of
   * {@code createOrUpdate}, {@code admit} (PUT and PATCH), the patch preview and bulk PUT run it;
   * {@code createMany} does not, and a CSV row is checked by the entity's {@code EntityCsv}
   * instead, because a dry run checks rows against earlier rows that are not stored. A system write
   * is not checked. See ADR:2026-11-03-metric-writes-run-the-same-checks-through-rest-and-mcp.
   */
  protected void authorizeWrite(
      final T original, final T updated, final ChangeActor actor, final Edit edit) {}

  private void authorizeUserWrite(
      final T original, final T updated, final ChangeActor actor, final Edit edit) {
    if (!actor.system()) {
      authorizeWrite(original, updated, actor, edit);
    }
  }

  /**
   * The checks a repository adds to a patch before the patch is applied. Applying it reads {@code
   * original}, the entity as stored with the patch fields, so a check on what an operation may
   * read, which a failed {@code test} or a JSON-P error would otherwise answer, runs here rather
   * than in {@link #authorizeWrite}. PATCH, bulk edits and the patch preview run it for every
   * actor, so a refusal of the patch itself holds for every account; a permission check skips
   * {@code actor.system()}, as {@code authorizeWrite} does, since REST records {@code admin} as
   * one. The publishing of an approved change is not checked. See
   * ADR:2026-11-03-metric-hierarchy-and-membership-patches-are-authorized-before-they-apply.
   */
  protected void authorizePatch(final T original, final JsonPatch patch, final ChangeActor actor) {}

  /**
   * The patch that makes, on {@code original} as stored, the change {@code patch} makes on the
   * entity as its author was shown it. A repository whose reads hide part of a field from a caller
   * overrides this, so an index, a {@code test} and a {@code copy} mean what the author saw and the
   * write keeps what the author was not shown. PATCH, bulk edits and the patch preview apply the
   * patch returned here and hand it to {@link #authorizePatch}; the default is the patch as sent.
   * See ADR:2026-11-03-a-reference-list-names-only-entities-the-caller-may-view.
   */
  protected JsonPatch patchAsShownTo(
      final T original, final JsonPatch patch, final ChangeActor actor) {
    return patch;
  }

  private JsonPatch authorizedPatch(
      final T original, final JsonPatch sent, final ChangeActor actor) {
    JsonPatch patch = sent;
    // preparePatched refuses a document-root patch with a 400, which must come before any check.
    if (!replacesWholeDocument(sent)) {
      patch = patchAsShownTo(original, sent, actor);
      authorizePatch(original, patch, actor);
    }
    return patch;
  }

  /**
   * Whether the author of a write answers for it to the checks a repository adds. The author of a
   * system write does not. REST and MCP record every write by the account named {@code admin} as
   * one, so that account still answers when it exists and is not an admin.
   */
  protected static boolean answersForWrite(final ChangeActor actor) {
    return !actor.system() || isAccountWithoutAdminRights(actor.userName());
  }

  private static boolean isAccountWithoutAdminRights(final String userName) {
    final User account =
        SecurityUtil.sameIdentifier(userName, ADMIN_USER_NAME)
            ? findEntityByNameOrNull(USER, userName, ALL)
            : null;
    return account != null && !Boolean.TRUE.equals(account.getIsAdmin());
  }

  /** Authorizes the author of a write; without a registered authorizer the write is refused. */
  protected static void authorizeAuthor(
      final ChangeActor actor,
      final OperationContext operation,
      final ResourceContextInterface resource) {
    final Authorizer authorizer = Entity.getAuthorizer();
    if (authorizer == null) {
      throw new IllegalStateException(
          "No authorizer is registered to check the write by " + actor.userName());
    }
    authorizer.authorizeActor(actor, operation, resource);
  }

  /**
   * Refuses imported rows that move their entities into domains the importer may not move them
   * into. A batched import replaces each row's domains, and only a row that sends some can move an
   * entity into one. Every such row is checked, two rows for one entity included, because the batch
   * stores the domains of both. Each entity is loaded once, with the fields a PATCH authorizes on. A
   * CSV dry run calls this too, so it refuses what the import would.
   */
  public final void authorizeImportedDomains(
      final List<T> originals, final List<T> updates, final ChangeActor actor) {
    final List<Integer> rows =
        checksDomainsWrittenBy(actor) ? rowsSendingDomains(updates) : List.of();
    if (!rows.isEmpty()) {
      final Map<UUID, T> stored = storedEntities(originals, rows);
      for (final int row : rows) {
        authorizeDomainWrite(
            storedEntity(stored, originals.get(row).getId()),
            updates.get(row),
            actor,
            Edit.Kind.IMPORT_UPDATE);
      }
    }
  }

  private List<Integer> rowsSendingDomains(final List<T> updates) {
    return IntStream.range(0, updates.size())
        .filter(row -> !EntityUpdater.getEntityReferences(updates.get(row).getDomains()).isEmpty())
        .boxed()
        .toList();
  }

  private Map<UUID, T> storedEntities(final List<T> originals, final List<Integer> rows) {
    final List<UUID> ids = rows.stream().map(row -> originals.get(row).getId()).distinct().toList();
    return get(null, ids, patchFields, ALL).stream()
        .collect(Collectors.toMap(EntityInterface::getId, Function.identity()));
  }

  // An entity deleted while the import ran is refused, not let through unchecked.
  private T storedEntity(final Map<UUID, T> stored, final UUID id) {
    final T entity = stored.get(id);
    if (entity == null) {
      throw EntityNotFoundException.byMessage(
          CatalogExceptionMessage.entityNotFound(entityType, id));
    }
    return entity;
  }

  @Transaction
  protected void storeOwners(T entity, List<EntityReference> owners) {
    if (supportsOwners && !nullOrEmpty(owners)) {
      // Batch add all owner relationships in a single operation
      LOG.info("Adding {} owners for entity {}:{}", owners.size(), entityType, entity.getId());

      List<CollectionDAO.EntityRelationshipObject> ownerRelationships =
          owners.stream()
              .map(
                  owner ->
                      CollectionDAO.EntityRelationshipObject.builder()
                          .fromId(owner.getId().toString())
                          .toId(entity.getId().toString())
                          .fromEntity(owner.getType())
                          .toEntity(entityType)
                          .relation(Relationship.OWNS.ordinal())
                          .build())
              .collect(Collectors.toList());

      bulkInsertRelationships(ownerRelationships);
    }
  }

  @Transaction
  protected void storeDomains(T entity, List<EntityReference> domains) {
    if (supportsDomains && !nullOrEmpty(domains)) {
      validateDomainsByRef(domains);
      // Add relationship domain --- has ---> entity
      for (EntityReference domain : domains) {
        LOG.info(
            "Adding domain {} for entity {}:{}",
            domain.getFullyQualifiedName(),
            entityType,
            entity.getId());
        addRelationship(domain.getId(), entity.getId(), DOMAIN, entityType, Relationship.HAS);
      }
    }
  }

  @Transaction
  protected void storeReviewers(T entity, List<EntityReference> reviewers) {
    if (supportsReviewers && !nullOrEmpty(reviewers)) {
      // Batch add all reviewer relationships in a single operation
      List<CollectionDAO.EntityRelationshipObject> reviewerRelationships =
          reviewers.stream()
              .map(
                  reviewer ->
                      CollectionDAO.EntityRelationshipObject.builder()
                          .fromId(reviewer.getId().toString())
                          .toId(entity.getId().toString())
                          .fromEntity(reviewer.getType())
                          .toEntity(entityType)
                          .relation(Relationship.REVIEWS.ordinal())
                          .build())
              .collect(Collectors.toList());

      bulkInsertRelationships(reviewerRelationships);
    }
  }

  @Transaction
  protected void storeDataProducts(T entity, List<EntityReference> dataProducts) {
    if (supportsDataProducts && !nullOrEmpty(dataProducts)) {
      lockDataProducts(dataProducts);
      // Batch add all data product relationships
      LOG.info(
          "Adding {} data products for entity {}:{}",
          dataProducts.size(),
          entityType,
          entity.getId());

      List<CollectionDAO.EntityRelationshipObject> dataProductRelationships =
          dataProducts.stream()
              .map(
                  dataProduct ->
                      CollectionDAO.EntityRelationshipObject.builder()
                          .fromId(dataProduct.getId().toString())
                          .toId(entity.getId().toString())
                          .fromEntity(DATA_PRODUCT)
                          .toEntity(entityType)
                          .relation(Relationship.HAS.ordinal())
                          .build())
              .collect(Collectors.toList());

      bulkInsertRelationships(dataProductRelationships);
    }
  }

  @Transaction
  protected BulkOperationResult bulkAssetsOperation(
      UUID entityId,
      String fromEntity,
      Relationship relationship,
      BulkAssets request,
      boolean isAdd) {
    return bulkAssetsOperation(entityId, fromEntity, relationship, request, isAdd, null);
  }

  @Transaction
  protected BulkOperationResult bulkAssetsOperation(
      UUID entityId,
      String fromEntity,
      Relationship relationship,
      BulkAssets request,
      boolean isAdd,
      String userName) {
    boolean dryRun = Boolean.TRUE.equals(request.getDryRun());
    BulkOperationResult result =
        new BulkOperationResult().withStatus(ApiStatus.SUCCESS).withDryRun(dryRun);
    List<BulkResponse> success = new ArrayList<>();

    if (nullOrEmpty(request.getAssets())) {
      // Nothing to Validate — schema marks assets optional, so a request without it is valid
      return result.withSuccessRequest(
          List.of(new BulkResponse().withMessage(AssetEditService.NOTHING_TO_VALIDATE)));
    }

    // Validate Assets
    EntityUtil.populateEntityReferences(request.getAssets());

    for (EntityReference ref : request.getAssets()) {
      // Update Result Processed
      result.setNumberOfRowsProcessed(result.getNumberOfRowsProcessed() + 1);

      if (dryRun) {
        success.add(new BulkResponse().withRequest(ref));
        result.setNumberOfRowsPassed(result.getNumberOfRowsPassed() + 1);
        continue;
      }

      if (isAdd) {
        addRelationship(entityId, ref.getId(), fromEntity, ref.getType(), relationship);
      } else {
        deleteRelationship(entityId, fromEntity, ref.getId(), ref.getType(), relationship);
      }

      // The asset's stored JSON embeds inherited fields driven by the relationship we just
      // wrote (domains, dataProducts, owners, ...). The relationship row is fresh, but the
      // asset's cached entity JSON is now stale — a follow-up read served from Redis would
      // still show the old domain. Drop the asset's cache so the next read reloads from DB
      // and re-derives the inherited view. Same is true for the by-name cache and the
      // shared per-pod Guava caches; invalidateCacheForEntity does all of them.
      invalidateCacheForEntity(ref.getType(), ref.getId(), ref.getFullyQualifiedName());

      success.add(new BulkResponse().withRequest(ref));
      result.setNumberOfRowsPassed(result.getNumberOfRowsPassed() + 1);

      // Update ES
      EntityLifecycleEventDispatcher.getInstance().onEntityUpdated(ref, null);
    }

    result.withSuccessRequest(success);

    // Create a Change Event on successful addition/removal of assets (skip when dryRun)
    if (!dryRun && result.getStatus().equals(ApiStatus.SUCCESS)) {
      recordBulkAssetsChange(fromEntity, entityId, isAdd, request.getAssets(), userName);
    }

    return result;
  }

  /**
   * Records assets added to or removed from an entity as one change event on that entity, named for
   * the request's user and its bot. Without a user, it names the entity's last writer.
   */
  protected void recordBulkAssetsChange(
      String fromEntity,
      UUID entityId,
      boolean isAdd,
      List<EntityReference> assets,
      String userName) {
    EntityInterface<?> entityInterface = Entity.getEntity(fromEntity, entityId, "id", ALL);
    ChangeDescription change =
        addBulkAddRemoveChangeDescription(entityInterface.getVersion(), isAdd, assets, null);
    ChangeEvent changeEvent =
        getChangeEvent(entityInterface, change, fromEntity, entityInterface.getVersion());
    if (userName != null) {
      changeEvent
          .withUserName(userName)
          .withImpersonatedBy(ImpersonationContext.getImpersonatedBy());
    }
    Entity.getCollectionDAO().changeEventDAO().insert(JsonUtils.pojoToJson(changeEvent));
  }

  /**
   * Applies an edit made on this entity's Assets tab to each selected asset, as that asset's own
   * PATCH, then records the assets it changed as one "assets" change on this entity.
   */
  protected final BulkOperationResult applyAssetEdit(
      UUID entityId,
      BulkAssets request,
      boolean isAdd,
      AssetEditService.AssetEdit edit,
      PatchRequester requester) {
    boolean dryRun = Boolean.TRUE.equals(request.getDryRun());
    BulkOperationResult result =
        AssetEditService.apply(
            new AssetEditService.Request(request.getAssets(), dryRun, requester), edit);
    List<EntityReference> changed = AssetEditService.succeededAssets(result);
    if (!dryRun && !changed.isEmpty()) {
      recordBulkAssetsChange(entityType, entityId, isAdd, changed, requester.actor().userName());
    }
    return result;
  }

  protected ChangeDescription addBulkAddRemoveChangeDescription(
      Double version, boolean isAdd, Object newValue, Object oldValue) {
    FieldChange fieldChange =
        new FieldChange().withName("assets").withNewValue(newValue).withOldValue(oldValue);
    ChangeDescription change = new ChangeDescription().withPreviousVersion(version);
    if (isAdd) {
      change.getFieldsAdded().add(fieldChange);
    } else {
      change.getFieldsDeleted().add(fieldChange);
    }
    return change;
  }

  /** A change event naming the entity's writer: the user it records and that user's bot. */
  protected ChangeEvent getChangeEvent(
      EntityInterface<?> updated, ChangeDescription change, String entityType, Double prevVersion) {
    return getChangeEvent(updated, change, entityType, prevVersion, updated.getUpdatedBy())
        .withImpersonatedBy(updated.getImpersonatedBy());
  }

  protected ChangeEvent getChangeEvent(
      EntityInterface<?> updated,
      ChangeDescription change,
      String entityType,
      Double prevVersion,
      String userName) {
    return new ChangeEvent()
        .withId(UUID.randomUUID())
        .withEntity(updated)
        .withChangeDescription(change)
        .withEventType(ENTITY_UPDATED)
        .withEntityType(entityType)
        .withEntityId(updated.getId())
        .withEntityFullyQualifiedName(updated.getFullyQualifiedName())
        .withUserName(userName)
        .withTimestamp(System.currentTimeMillis())
        .withCurrentVersion(updated.getVersion())
        .withPreviousVersion(prevVersion);
  }

  protected void createAndInsertChangeEvent(
      T original, T updated, ChangeDescription changeDescription, EventType eventType) {
    if (isNullOrEmptyChangeDescription(changeDescription)) {
      return;
    }

    if (changeDescription.getPreviousVersion() == null) {
      changeDescription.withPreviousVersion(original.getVersion());
    }

    ChangeEvent changeEvent =
        new ChangeEvent()
            .withId(UUID.randomUUID())
            .withEventType(eventType)
            .withEntityType(entityType)
            .withEntityId(updated.getId())
            .withEntityFullyQualifiedName(updated.getFullyQualifiedName())
            .withUserName(updated.getUpdatedBy())
            .withImpersonatedBy(updated.getImpersonatedBy())
            .withTimestamp(System.currentTimeMillis())
            .withCurrentVersion(updated.getVersion())
            .withPreviousVersion(changeDescription.getPreviousVersion())
            .withChangeDescription(changeDescription)
            .withEntity(JsonUtils.pojoToMaskedJson(updated));

    daoCollection.changeEventDAO().insert(JsonUtils.pojoToJson(changeEvent));
    LOG.debug(
        "Inserted incremental ChangeEvent for {} version {}", entityType, updated.getVersion());
  }

  /** Remove owner relationship for a given entity */
  @Transaction
  private void removeOwners(T entity, List<EntityReference> owners) {
    if (!nullOrEmpty(owners)) {
      // Batch remove all owner relationships
      LOG.info("Removing {} owners for entity {}", owners.size(), entity.getId());

      // Group by type for bulk removal
      Map<String, List<EntityReference>> ownersByType =
          owners.stream().collect(Collectors.groupingBy(EntityReference::getType));

      for (Map.Entry<String, List<EntityReference>> entry : ownersByType.entrySet()) {
        String ownerType = entry.getKey();
        List<UUID> ownerIds =
            entry.getValue().stream().map(EntityReference::getId).collect(Collectors.toList());

        if (!ownerIds.isEmpty()) {
          daoCollection
              .relationshipDAO()
              .bulkRemoveFromRelationship(
                  ownerIds, entity.getId(), ownerType, entityType, Relationship.OWNS.ordinal());
        }
      }
    }
  }

  @Transaction
  public final void updateOwners(
      T ownedEntity, List<EntityReference> originalOwners, List<EntityReference> newOwners) {
    List<EntityReference> addedOwners =
        diffLists(
            newOwners,
            originalOwners,
            EntityReference::getId,
            EntityReference::getId,
            Function.identity());
    List<EntityReference> removedOwners =
        diffLists(
            originalOwners,
            newOwners,
            EntityReference::getId,
            EntityReference::getId,
            Function.identity());
    if (nullOrEmpty(addedOwners) && nullOrEmpty(removedOwners)) {
      return;
    }
    removeOwners(ownedEntity, removedOwners);
    storeOwners(ownedEntity, newOwners);
  }

  public final Fields getFields(String fields) {
    if ("*".equals(fields)) {
      return new Fields(allowedFields, String.join(",", allowedFields));
    }
    return new Fields(allowedFields, fields);
  }

  public final Fields getOnlySupportedFields(String fields) {
    if ("*".equals(fields)) {
      return new Fields(allowedFields, String.join(",", allowedFields), true);
    }
    return new Fields(allowedFields, fields, true);
  }

  protected final Fields getFields(Set<String> fields) {
    return new Fields(allowedFields, fields);
  }

  public final Set<String> getAllowedFieldsCopy() {
    return new HashSet<>(allowedFields);
  }

  protected String getCustomPropertyFQNPrefix(String entityType) {
    return FullyQualifiedName.build(entityType, "customProperties");
  }

  protected String getCustomPropertyFQN(String entityType, String propertyName) {
    return FullyQualifiedName.build(entityType, "customProperties", propertyName);
  }

  protected List<EntityReference> getIngestionPipelines(T service) {
    return findTo(service.getId(), entityType, Relationship.CONTAINS, Entity.INGESTION_PIPELINE);
  }

  protected void checkSystemEntityDeletion(T entity) {
    if (ProviderType.SYSTEM.equals(
        entity.getProvider())) { // System provided entity can't be deleted
      throw new IllegalArgumentException(
          CatalogExceptionMessage.systemEntityDeleteNotAllowed(entity.getName(), entityType));
    }
  }

  public static List<EntityReference> validateOwners(List<EntityReference> owners) {
    if (nullOrEmpty(owners)) {
      return null;
    }

    return owners.stream()
        .map(
            owner -> {
              if (owner.getType() == null) {
                throw new IllegalArgumentException(
                    String.format(
                        "Owner type must be specified for owner with id [%s]", owner.getId()));
              }
              if (owner.getType().equals(TEAM)) {
                // Use NON_DELETED to throw EntityNotFoundException if team is deleted
                Team team = Entity.getEntity(TEAM, owner.getId(), "", NON_DELETED);
                if (!team.getTeamType().equals(CreateTeam.TeamType.GROUP)) {
                  throw new IllegalArgumentException(
                      CatalogExceptionMessage.invalidTeamOwner(team.getTeamType()));
                }
              } else if (!owner.getType().equals(USER)) {
                throw new IllegalArgumentException(
                    CatalogExceptionMessage.invalidOwnerType(owner.getType()));
              }
              // Use NON_DELETED to throw EntityNotFoundException if entity is deleted
              return getEntityReferenceById(owner.getType(), owner.getId(), NON_DELETED);
            })
        .collect(Collectors.toList());
  }

  protected void validateTags(T entity) {
    if (!supportsTags) {
      return;
    }
    validateTags(entity.getTags());
    entity.setTags(addDerivedTags(entity.getTags()));
    checkMutuallyExclusive(entity.getTags());
    checkDisabledTags(entity.getTags());
  }

  protected void validateTags(List<TagLabel> labels) {
    for (TagLabel label : listOrEmpty(labels)) {
      TagLabelUtil.applyTagCommonFields(label);
    }
  }

  public final List<EntityReference> validateDomains(List<String> domainFqns) {
    if (!supportsDomains || nullOrEmpty(domainFqns)) {
      return null;
    }

    return domainFqns.stream()
        .map(domainFqn -> Entity.getEntityReferenceByName(DOMAIN, domainFqn, NON_DELETED))
        .filter(Objects::nonNull)
        .collect(Collectors.toList());
  }

  public final List<EntityReference> validateDomainsByRef(List<EntityReference> domains) {
    if (!supportsDomains) {
      throw new IllegalArgumentException(CatalogExceptionMessage.invalidField(FIELD_DOMAINS));
    }
    if (nullOrEmpty(domains)) {
      return null;
    }

    return domains.stream()
        .map(domain -> Entity.getEntityReferenceById(DOMAIN, domain.getId(), NON_DELETED))
        .filter(Objects::nonNull)
        .collect(Collectors.toList());
  }

  /**
   * Validates each data product and hydrates the supplied reference in place.
   *
   * <p>Lifecycle handlers receive these references before relationships are reloaded, so search
   * indexing requires a fully populated reference at this stage.
   */
  public final void validateDataProducts(List<EntityReference> dataProducts) {
    if (!supportsDataProducts) {
      throw new IllegalArgumentException(CatalogExceptionMessage.invalidField(FIELD_DATA_PRODUCTS));
    }

    if (!nullOrEmpty(dataProducts)) {
      for (EntityReference dataProduct : dataProducts) {
        EntityReference validatedDataProduct =
            getEntityReferenceById(DATA_PRODUCT, dataProduct.getId(), NON_DELETED);
        EntityUtil.copy(validatedDataProduct, dataProduct);
      }
    }
  }

  /**
   * Share-locks the data products an entity is about to be linked to, inside the writer's
   * transaction. A concurrent hard delete of one of them, which locks the row before it sweeps the
   * data product's relationships, then either waits for this commit and removes the new edge, or
   * commits first and this write fails; either way no edge outlives its data product. {@link
   * #validateDataProducts} can be answered from the cache, so it cannot give that guarantee.
   */
  private void lockDataProducts(List<EntityReference> dataProducts) {
    if (!nullOrEmpty(dataProducts)) {
      EntityDAO<?> dataProductDao = daoCollection.dataProductDAO();
      List<String> ids =
          dataProducts.stream()
              .map(dataProduct -> dataProduct.getId().toString())
              .distinct()
              .toList();
      Set<String> existing =
          new HashSet<>(
              EntityDAO.queryInChunks(
                  ids,
                  chunk -> dataProductDao.lockExistingIds(dataProductDao.getTableName(), chunk)));
      ids.stream()
          .filter(id -> !existing.contains(id))
          .findFirst()
          .ifPresent(
              id -> {
                throw EntityNotFoundException.byMessage(
                    CatalogExceptionMessage.entityNotFound(DATA_PRODUCT, id));
              });
    }
  }

  public static <A, B, R, ID> List<R> diffLists(
      List<A> l1, List<B> l2, Function<A, ID> aID, Function<B, ID> bID, Function<A, R> r) {

    Set<ID> b = l2.stream().map(bID).collect(Collectors.toSet());
    return l1.stream().filter(a -> !b.contains(aID.apply(a))).map(r).collect(Collectors.toList());
  }

  /**
   * Indicates whether this repository's bulk CSV import should create version history.
   * Most repositories import entities into a parent entity (e.g., Glossary, Team, Table)
   * and should version that parent. Some repositories (e.g., User) import entities without
   * a versionable parent entity and should return false.
   *
   * @return true if bulk import should create version history (default), false otherwise
   */
  public boolean supportsBulkImportVersioning() {
    return true; // Default: most repositories version the parent entity during bulk import
  }

  /**
   * Override this method to support downloading CSV functionality
   */
  public String exportToCsv(String name, String user, boolean recursive) throws IOException {
    return exportToCsv(name, user, recursive, null);
  }

  public String exportToCsv(
      String name, String user, boolean recursive, CsvExportProgressCallback callback)
      throws IOException {
    throw new IllegalArgumentException(csvNotSupported(entityType));
  }

  /**
   * Load CSV provided for bulk upload
   */
  public CsvImportResult importFromCsv(
      String name, String csv, boolean dryRun, String user, boolean recursive) throws IOException {
    return importFromCsv(name, csv, dryRun, user, recursive, (CsvImportProgressCallback) null);
  }

  public CsvImportResult importFromCsv(
      String name,
      String csv,
      boolean dryRun,
      String user,
      boolean recursive,
      CsvImportProgressCallback callback)
      throws IOException {
    throw new IllegalArgumentException(csvNotSupported(entityType));
  }

  public CsvImportResult importFromCsv(
      String name,
      String csv,
      boolean dryRun,
      String user,
      boolean recursive,
      String targetEntityType)
      throws IOException {
    return importFromCsv(name, csv, dryRun, user, recursive, targetEntityType, null);
  }

  public CsvImportResult importFromCsv(
      String name,
      String csv,
      boolean dryRun,
      String user,
      boolean recursive,
      String targetEntityType,
      CsvImportProgressCallback callback)
      throws IOException {
    throw new IllegalArgumentException(csvNotSupported(entityType));
  }

  public List<TagLabel> getAllTags(EntityInterface<?> entity) {
    return entity.getTags();
  }

  /**
   * The fields {@link #getAllTags} needs loaded: the entity's tags and, in repositories whose inline
   * children (columns, tasks, schema fields) carry tags, those children
   * (ADR:2026-11-03-tag-conditions-see-the-tags-of-inline-children).
   */
  public Fields getPolicyTagFields() {
    return supportsTags ? getFields(FIELD_TAGS) : Fields.EMPTY_FIELDS;
  }

  /** Whether a tag condition has to read tags on inline children as well as on the entity. */
  public final boolean hasNestedPolicyTags() {
    return getPolicyTagFields().getFieldList().size() > 1;
  }

  /**
   * Every tag a policy condition reads for each of {@code entities}, as {@link #getAllTags} merges
   * them, inherited ones included. Read from copies loaded with {@link #getPolicyTagFields}, so the
   * entities themselves keep the projection they were loaded with.
   */
  public Map<UUID, List<TagLabel>> loadPolicyTags(List<T> entities) {
    List<UUID> ids =
        entities.stream().map(EntityInterface::getId).filter(Objects::nonNull).distinct().toList();
    Map<UUID, List<TagLabel>> tags = new HashMap<>();
    if (!ids.isEmpty()) {
      for (T copy : get(null, ids, getPolicyTagFields(), ALL)) {
        tags.put(copy.getId(), listOrEmpty(getAllTags(copy)));
      }
    }
    return tags;
  }

  protected void validateColumnTags(List<Column> columns) {
    // Add column level tags by adding tag to column relationship
    for (Column column : listOrEmpty(columns)) {
      validateTags(column.getTags());
      column.setTags(addDerivedTags(column.getTags()));
      checkMutuallyExclusiveForUserAppliedTags(column.getTags());
      if (column.getChildren() != null) {
        validateColumnTags(column.getChildren());
      }
    }
  }

  public BulkOperationResult bulkAddAndValidateTagsToAssets(
      UUID entityId, BulkAssetsRequestInterface request, PatchRequester requester) {
    throw new UnsupportedOperationException("Bulk Add tags to Asset operation not supported");
  }

  public BulkOperationResult bulkRemoveAndValidateTagsToAssets(
      UUID entityId, BulkAssetsRequestInterface request, PatchRequester requester) {
    throw new UnsupportedOperationException("Bulk Remove tags to Asset operation not supported");
  }

  public enum Operation {
    PUT,
    PATCH,
    SOFT_DELETE;

    public boolean isPatch() {
      return this == PATCH;
    }

    public boolean isPut() {
      return this == PUT;
    }

    public boolean isDelete() {
      return this == SOFT_DELETE;
    }
  }

  /**
   * Class that performs PUT and PATCH update operation. It takes an <i>updated</i> entity and <i>original</i> entity.
   * Performs comparison between then and updates the stored entity and also updates all the relationships. This class
   * also tracks the changes between original and updated to version the entity and produce change events. <br>
   * <br>
   * Common entity attributes such as description, displayName, owner, tags are handled by this class. Override {@code
   * entitySpecificUpdate()} to add additional entity specific fields to be updated. <br>
   * EntityUpdater supports consolidation of changes done by a user within session timeout. It is done as follows:
   *
   * <ol>
   *   <li>First, entity is reverted from current version (original) to previous version without recording any changes.
   *       Hence changeDescription is null in this phase.
   *   <li>Second, entity is updated from current version (original) to updated to carry forward changes from original
   *       to updated again without recording changes. Hence changeDescription is null in this phase.
   *   <li>Finally, entity is updated from previous version to updated to consolidate the changes in a session. Hence
   *       changeDescription is **NOT** null in this phase.
   * </ol>
   * <p>
   * Here are the cases for consolidation:
   *
   * <ol>
   *   <li>Entity goes from v0 -> v1 -> v1 again where consolidation of changes in original and updated happens
   *       resulting in new version of the entity that remains the same. In this case stored previous version remains v0
   *       and new version v1 is stored that has consolidated updates.
   *   <li>Entity goes from v0 -> v1 -> v0 where v1 -> v0 undoes the changes from v0 -> v1. Example a user added a
   *       description to create v1. Then removed the description in the next update. In this case stored previous
   *       version goes to v-1 and new version v0 replaces v1 for the entity.
   * </ol>
   *
   * @see TableRepository.TableUpdater::entitySpecificUpdate() for example.
   */
  public class EntityUpdater {
    // Glossary terms updateWithDeferredStore held back, stored once the caller writes the entity,
    // and the user whose write held them.
    private List<HeldTerm> heldTerms = List.of();
    private String heldBy;

    private static volatile long sessionTimeoutMillis = 10L * 60 * 1000; // 10 minutes
    protected T previous;
    protected T original;
    protected T updated;
    protected final Operation operation;
    protected ChangeDescription changeDescription = null;
    protected boolean majorVersionChange = false;
    protected final User updatingUser;
    private boolean entityChanged = false;
    private boolean versionChanged = false;
    private boolean entityStored = false;
    private boolean movesOwnStage = false;

    /**
     * Diff produced by THIS request. Every {@code EntityUpdater} entry point must populate this
     * before its caller classifies the change: {@link #getChangeType()} reads it, and a null value
     * is indistinguishable from "nothing changed", which silently drops the ChangeEvent (see
     * #32092).
     */
    @Getter protected ChangeDescription incrementalChangeDescription = null;

    private final ChangeSource changeSource;
    @Setter private boolean useOptimisticLocking;
    @Setter private Set<String> patchedFields;

    // Set when the update applies a change request a reviewer approved: its stage change was
    // decided by the review, so only the lifecycle's moves still apply to it.
    @Setter
    @Getter(AccessLevel.PROTECTED)
    private boolean approvedChange;

    private String permittedStageOwner;

    // When set (bulk path with overrideMetadata=true), bot updates are allowed to overwrite
    // user-curated metadata that PUT-as-bot would otherwise preserve (description, displayName).
    // Protected so ColumnEntityUpdater can honour it for column-level description/displayName too.
    @Setter protected boolean overrideMetadata;
    private final List<Runnable> deferredReactOperations = new ArrayList<>();
    private boolean deferredReactExecuted;

    /**
     * Set once the react phase has filled {@code updated}'s inherited fields with every field, as
     * a PUT that changed something does before indexing it; its caller need not do it again.
     */
    @Getter private boolean allInheritedFieldsSet;

    /**
     * True while the diff pass being run has the persisted entity as its baseline — the state the
     * search index and the stored lineage rows mirror. Consolidation replays the diff against
     * reverted baselines (see {@link #flushUpdateBody}); side effects that reconcile an external
     * store against {@code original} are only correct on a baseline pass. Defaults to true so the
     * single-pass paths (no consolidation, bulk {@code updateWithDeferredStore}) need no opt-in.
     */
    private boolean indexBaselinePass = true;

    // Store the original FQN at construction time, before any modifications or revert.
    // This is needed because during change consolidation, revert() reassigns 'original' to
    // 'previous',
    // which would cause original.getFullyQualifiedName() to return an outdated value.
    @Getter private final String originalFqn;

    /**
     * Call when this update itself moves the stage, along with any field that mirrors it. A patch
     * that did not name them still records the change, and the later passes of a session
     * consolidation do not check the move as if the user had asked for it.
     */
    protected final void trackOwnStageMove(String... mirroredFields) {
      movesOwnStage = true;
      if (patchedFields != null) {
        final Set<String> tracked = new HashSet<>(patchedFields);
        tracked.add(FIELD_ENTITY_STATUS);
        tracked.addAll(List.of(mirroredFields));
        patchedFields = tracked;
      }
    }

    protected boolean shouldCompare(String fieldName) {
      if (patchedFields == null || fieldName == null) {
        return true;
      }

      if (patchedFields.contains(fieldName)) {
        return true;
      }

      // PATCH stores top-level field names (for example "columns"), while change tracking may use
      // nested names (for example "columns.colA.description"). Match both hierarchies.
      int fieldPathSeparator = fieldName.indexOf(Entity.SEPARATOR);
      if (fieldPathSeparator > 0
          && patchedFields.contains(fieldName.substring(0, fieldPathSeparator))) {
        return true;
      }

      for (String patchedField : patchedFields) {
        if (fieldName.startsWith(patchedField + Entity.SEPARATOR)
            || patchedField.startsWith(fieldName + Entity.SEPARATOR)) {
          return true;
        }
      }
      return false;
    }

    /**
     * Blocks downgrading a system entity's provider to user, which would strip its delete/rename
     * protection (#29974). Both update paths prevent it, only the response differs: a PATCH change is
     * deliberate and rejected with a 400; a PUT's provider defaults to user when omitted (ambiguous),
     * so the system provider is kept silently rather than break PUTs that never meant to change it.
     */
    protected final void restrictSystemProviderChange(Consumer<ProviderType> providerSetter) {
      if (!ProviderType.SYSTEM.equals(original.getProvider())) {
        return;
      }
      if (operation.isPatch()) {
        if (!ProviderType.SYSTEM.equals(updated.getProvider())) {
          throw new IllegalArgumentException(
              CatalogExceptionMessage.systemEntityModifyNotAllowed(original.getName(), entityType));
        }
        return;
      }
      providerSetter.accept(original.getProvider());
    }

    /**
     * Keeps a system entity that may not be deleted undeletable. No create request carries
     * allowDelete, so a PUT keeps the stored value; a PATCH that lifts a stored false on a system
     * entity is rejected with a 400.
     */
    protected final void restrictAllowDeleteChange(
        Boolean originalAllowDelete,
        Boolean updatedAllowDelete,
        Consumer<Boolean> allowDeleteSetter) {
      boolean liftsSystemDeleteProtection =
          ProviderType.SYSTEM.equals(original.getProvider())
              && Boolean.FALSE.equals(originalAllowDelete)
              && !Boolean.FALSE.equals(updatedAllowDelete);
      if (operation.isPut()) {
        allowDeleteSetter.accept(originalAllowDelete);
      } else if (operation.isPatch() && liftsSystemDeleteProtection) {
        throw new IllegalArgumentException(
            CatalogExceptionMessage.systemEntityModifyNotAllowed(original.getName(), entityType));
      }
    }

    protected final void compareAndUpdate(String fieldName, Runnable updater) {
      if (shouldCompare(fieldName)) {
        updater.run();
      }
    }

    protected final void compareAndUpdateAny(Runnable updater, String... fieldNames) {
      if (fieldNames == null) {
        return;
      }
      for (String fieldName : fieldNames) {
        if (shouldCompare(fieldName)) {
          updater.run();
          return;
        }
      }
    }

    public EntityUpdater(T original, T updated, Operation operation) {
      this(original, updated, operation, null);
    }

    public EntityUpdater(T original, T updated, Operation operation, ChangeSource changeSource) {
      this(original, updated, operation, changeSource, false);
    }

    public EntityUpdater(
        T original,
        T updated,
        Operation operation,
        ChangeSource changeSource,
        boolean useOptimisticLocking) {
      this.original = original;
      this.updated = updated;
      this.operation = operation;
      this.originalFqn = original.getFullyQualifiedName();
      this.updatingUser = authorOf(updated.getUpdatedBy());
      this.changeSource = changeSource;
      this.useOptimisticLocking = useOptimisticLocking;
      this.deferredReactExecuted = false;
    }

    /**
     * Whether the diff pass currently running is baselined on the persisted entity. See {@link
     * #indexBaselinePass}.
     */
    protected final boolean isIndexBaselinePass() {
      return indexBaselinePass;
    }

    protected final void deferReactOperation(Runnable operation) {
      if (operation != null) {
        deferredReactOperations.add(operation);
      }
    }

    public final void runDeferredReactOperations() {
      if (deferredReactExecuted || deferredReactOperations.isEmpty()) {
        return;
      }
      deferredReactExecuted = true;
      for (Runnable operation : deferredReactOperations) {
        try {
          operation.run();
        } catch (Exception e) {
          LOG.warn(
              "Deferred react operation failed for {}:{}",
              EntityRepository.this.entityType,
              updated != null ? updated.getId() : null,
              e);
        }
      }
    }

    /** Compare original and updated entities and persist update. */
    public final void update() {
      try (var ignored = phase("entityUpdateFlush")) {
        flushUpdate(false, false);
      }
      try (var ignored = phase("entityUpdateReact")) {
        reactUpdate();
      }
    }

    /** Update with optimistic locking - ensures no concurrent modifications. */
    public final void updateWithOptimisticLocking() {
      try (var ignored = phase("entityUpdateFlushOptimistic")) {
        flushUpdate(true, false);
      }
      try (var ignored = phase("entityUpdateReact")) {
        reactUpdate();
      }
    }

    public final void updateForImport() {
      try (var ignored = phase("entityUpdateFlushImport")) {
        flushUpdate(false, true);
      }
      try (var ignored = phase("entityUpdateReact")) {
        reactUpdate();
      }
    }

    public final void updateForImportWithOptimisticLocking() {
      try (var ignored = phase("entityUpdateFlushImportOptimistic")) {
        flushUpdate(true, true);
      }
      try (var ignored = phase("entityUpdateReact")) {
        reactUpdate();
      }
    }

    /**
     * Flush phase: all canonical writes stay in one transaction (entity row, relations, tags,
     * extensions, history), wrapped in a single JDBI transaction + deadlock retry. Tag RDF and the
     * domain/data-product lineage-ES leaf are deferred and run post-commit, so the wrapped body
     * holds no network call.
     *
     * <p>The flush body destructively mutates the updater baseline ({@code original/updated/
     * previous} and the change-tracking flags) via {@code revert()}/{@code updateInternal()}. A
     * deadlock retry replays the body, so we snapshot the baseline before the first attempt and
     * restore it before each replay — otherwise a replay would diff from a half-mutated baseline and
     * double-bump the version. Non-entity flags are reset on the first attempt as well, while the
     * unchanged caller POJOs avoid a redundant restore.
     */
    private void flushUpdate(boolean useOptimisticStore, boolean importMode) {
      List<HeldTerm> heldTerms = holdUnapprovedGlossaryTerms();
      // Read before the flush: a write that changes nothing reverts `updated`, and its updatedBy
      // with it, to the stored version's.
      String writer = updated.getUpdatedBy();
      UpdaterSnapshot snapshot = snapshotUpdaterState();
      boolean[] firstAttempt = {true};
      boolean movesDomains = movesOwnDomains(importMode);
      boolean optimistic = useOptimisticStore || useOptimisticLocking;
      final Runnable firstLocks = locksBeforeFlush();
      flushInOneTransaction(
          List.of(original),
          () -> {
            if (movesDomains) {
              LineageDomainCoordinator.lockDomainMoves();
            }
            firstLocks.run();
            restoreUpdaterState(snapshot, !firstAttempt[0]);
            firstAttempt[0] = false;
            if (importMode && optimistic) {
              // An import can rewrite tag usage even when its entity diff is empty.
              lockAndValidateVersion(entityDAOForWrite(), original, original.getVersion());
            }
            flushUpdateBody(optimistic, importMode);
            storePendingGlossaryTerms(heldTerms, writer);
          });
      if (entityStored) {
        try (var ignored = phase("entityUpdateCacheEvict")) {
          invalidateRequestCacheAfterStore();
          PostCommitActionQueue.runOrDefer(this::invalidateCachesAfterStore);
        }
      }
    }

    /**
     * The row locks this write takes as the first statements of its transaction; none by default.
     * It is decided here, before the transaction opens and before the flush rebases {@code
     * original} and {@code updated}, for the reason {@link #movesOwnDomains} is: on MySQL a read
     * made before the lock fixes a snapshot that hides what committed while the write waited.
     */
    protected Runnable locksBeforeFlush() {
      return () -> {};
    }

    /**
     * Whether this write replaces the entity's own domains, so it moves domain lineage rollups. It is
     * decided before the transaction opens, by the rule {@link #updateDomains()} or {@link
     * #updateDomainsForImport()} applies, so the domain move lock can be the transaction's first
     * statement: on MySQL a REPEATABLE READ snapshot taken before the lock would hide the lineage
     * writes that committed while the write waited for it. A write this misses still takes the lock
     * when it moves rollups, later in its transaction.
     * ADR:2026-11-26-domain-lineage-rollup-writers-lock-guard-rows-in-one-order
     */
    private boolean movesOwnDomains(final boolean importMode) {
      final List<EntityReference> written = supportsDomains ? domainsWritten(importMode) : null;
      return written != null && !ownDomainIds(original.getDomains()).equals(ownDomainIds(written));
    }

    private List<EntityReference> domainsWritten(final boolean importMode) {
      return importMode
          ? getEntityReferences(updated.getDomains())
          : writtenDomains(original, updated, operation, updatedByBot());
    }

    private static Set<UUID> ownDomainIds(final List<EntityReference> domains) {
      return listOrEmpty(domains).stream()
          .filter(domain -> !Boolean.TRUE.equals(domain.getInherited()))
          .map(EntityReference::getId)
          .collect(Collectors.toSet());
    }

    // Runs before any write, and before consolidation rebases `original` onto the pre-session
    // version, so the baseline is the stored entity this request changes. A held term leaves
    // `updated`, so it is not in the diff, the change description, the response or search.
    private List<HeldTerm> holdUnapprovedGlossaryTerms() {
      return EntityRepository.this.holdUnapprovedGlossaryTerms(original, updated);
    }

    /**
     * Stores the terms {@link #updateWithDeferredStore} held back, once the caller has written the
     * entity: a write that fails must not leave a pending label for its approval to show later.
     */
    public final void storeHeldGlossaryTerms() {
      storePendingGlossaryTerms(heldTerms, heldBy);
    }

    private UpdaterSnapshot snapshotUpdaterState() {
      UpdaterSnapshot snapshot = new UpdaterSnapshot();
      snapshot.canonicalOriginal = original;
      snapshot.canonicalUpdated = updated;
      snapshot.originalTokens = JsonUtils.toTokenBuffer(original);
      snapshot.updatedTokens = JsonUtils.toTokenBuffer(updated);
      snapshot.previous = deepCopyEntity(previous);
      snapshot.changeDescription = deepCopyChange(changeDescription);
      snapshot.incrementalChangeDescription = deepCopyChange(incrementalChangeDescription);
      snapshot.patchedFields = patchedFields == null ? null : new HashSet<>(patchedFields);
      snapshot.entityChanged = entityChanged;
      snapshot.versionChanged = versionChanged;
      snapshot.entityStored = entityStored;
      snapshot.majorVersionChange = majorVersionChange;
      return snapshot;
    }

    /**
     * Reset the updater baseline at the start of every deadlock-retry attempt. The {@code original}
     * and {@code updated} field references are restored to the SAME caller-supplied objects (callers
     * of {@code update()}/{@code patch()} read the mutated {@code updated} back through their own
     * reference, so identity must be preserved) and, on retry, their contents are overwritten in
     * place from the pre-first-attempt token streams. {@code previous} is updater-internal, so a
     * fresh deep copy is fine.
     */
    private void restoreUpdaterState(UpdaterSnapshot snapshot, boolean restoreEntityContents) {
      original = snapshot.canonicalOriginal;
      updated = snapshot.canonicalUpdated;
      if (restoreEntityContents) {
        JsonUtils.overwriteFromTokenBuffer(original, snapshot.originalTokens);
        JsonUtils.overwriteFromTokenBuffer(updated, snapshot.updatedTokens);
      }
      previous = deepCopyEntity(snapshot.previous);
      changeDescription = deepCopyChange(snapshot.changeDescription);
      incrementalChangeDescription = deepCopyChange(snapshot.incrementalChangeDescription);
      patchedFields = snapshot.patchedFields == null ? null : new HashSet<>(snapshot.patchedFields);
      entityChanged = snapshot.entityChanged;
      versionChanged = snapshot.versionChanged;
      entityStored = snapshot.entityStored;
      majorVersionChange = snapshot.majorVersionChange;
      movesOwnStage = false;
      // The flush body repopulates deferredReactOperations via deferReactOperation; clear them
      // so a deadlock replay does not double-enqueue.
      deferredReactOperations.clear();
      deferredReactExecuted = false;
      indexBaselinePass = true;
      resetForRetryAttempt();
    }

    /**
     * Reset subclass-specific run-once guard state at the start of every deadlock-retry attempt.
     * The base updater snapshots/restores only its own mutable fields; subclasses that carry guards
     * gating a side-effectful rename or domain-change cascade (so it runs once across the multiple
     * {@code updateInternal} passes within ONE attempt) must override this to clear those guards,
     * otherwise a replay after a rolled-back attempt skips the cascade and commits a corrupted row.
     * Default is a no-op — only updaters with such guards override it.
     */
    protected void resetForRetryAttempt() {
      // No subclass guards on the base updater.
    }

    private T deepCopyEntity(T entity) {
      return entity == null ? null : JsonUtils.deepCopy(entity, entityClass);
    }

    private ChangeDescription deepCopyChange(ChangeDescription change) {
      return change == null ? null : JsonUtils.deepCopy(change, ChangeDescription.class);
    }

    /**
     * Baseline of the destructively-mutated updater fields, captured before the first deadlock-retry
     * attempt and re-applied at the start of every attempt (see {@link #flushUpdate}). Holds the
     * canonical caller object references plus their pre-first-attempt token streams so a replay
     * restores both identity and contents, and deep copies of the internal state so an in-place
     * mutation during one attempt cannot corrupt the snapshot used by the next.
     */
    private final class UpdaterSnapshot {
      private T canonicalOriginal;
      private T canonicalUpdated;
      private TokenBuffer originalTokens;
      private TokenBuffer updatedTokens;
      private T previous;
      private ChangeDescription changeDescription;
      private ChangeDescription incrementalChangeDescription;
      private Set<String> patchedFields;
      private boolean entityChanged;
      private boolean versionChanged;
      private boolean entityStored;
      private boolean majorVersionChange;
    }

    private void flushUpdateBody(boolean useOptimisticStore, boolean importMode) {
      boolean consolidateChanges;
      try (var ignored = phase("entityUpdateConsolidate")) {
        consolidateChanges = consolidateChanges(original, updated, operation);
      }

      if (consolidateChanges) {
        // Consolidation requires request-local incremental diff before reverting to previous
        // session state.
        if (importMode) {
          try (var ignored = phase("entityUpdateIncrementalChangeImport")) {
            incrementalChangeForImport();
          }
          indexBaselinePass = false;
          try (var ignored = phase("entityUpdateRevertImport")) {
            revertForImport();
          }
        } else {
          try (var ignored = phase("entityUpdateIncrementalChange")) {
            incrementalChange();
          }
          // Everything from here on diffs against a reverted baseline the external stores never
          // saw: revert() inverts this request, replays it, then rebases original onto the
          // pre-session version.
          indexBaselinePass = false;
          try (var ignored = phase("entityUpdateRevert")) {
            revert();
          }
        }

        // Consolidation compares previous (pre-session) to updated — must compare all fields
        patchedFields = null;
        // Now updated from previous/original to updated one
        changeDescription = new ChangeDescription();
        if (importMode) {
          try (var ignored = phase("entityUpdateDiffImport")) {
            updateInternalForImport();
          }
        } else {
          try (var ignored = phase("entityUpdateDiff")) {
            updateInternal();
          }
        }
      } else {
        // Common path: single diff pass. Derive incremental description from final diff to avoid
        // duplicate side-effectful update traversal.
        changeDescription = new ChangeDescription();
        if (importMode) {
          try (var ignored = phase("entityUpdateDiffImport")) {
            updateInternalForImport();
          }
          try (var ignored = phase("entityUpdateIncrementalChangeImport")) {
            captureIncrementalFromCurrentChange();
          }
        } else {
          try (var ignored = phase("entityUpdateDiff")) {
            updateInternal();
          }
          try (var ignored = phase("entityUpdateIncrementalChange")) {
            captureIncrementalFromCurrentChange();
          }
        }
      }

      if (useOptimisticStore) {
        try (var ignored = phase("entityUpdateStoreOptimistic")) {
          storeUpdateWithOptimisticLocking();
        }
      } else {
        try (var ignored = phase("entityUpdateStore")) {
          storeUpdate();
        }
      }
    }

    /** React phase: post-commit side effects. */
    private void reactUpdate() {
      // No-op updates should not fan out search/RDF work.
      // Must also check incrementalFieldsChanged() because session consolidation may net
      // to zero change (previous == updated) while intermediate operations already modified
      // the search index. The incremental description captures the per-request change that
      // needs to be reconciled in ES even when the consolidated version doesn't change.
      if (!versionChanged && !entityChanged && !incrementalFieldsChanged()) {
        postUnchangedUpdate(updated);
        return;
      }
      // Post-update work, search included, sees the entity as a read returns it: one that drops its
      // own domain is indexed, and hands down to its children, the domain it now inherits. A PUT
      // resolves every field here, which its response needs as well.
      if (operation.isPatch()) {
        try (var ignored = phase("updateSetInheritedFields")) {
          setInheritedFields(updated, patchFields);
        }
      } else if (operation.isPut()) {
        try (var ignored = phase("updateSetInheritedFields")) {
          setInheritedFields(updated, new Fields(allowedFields));
        }
        allInheritedFieldsSet = true;
      }
      try (var ignored = phase("entityUpdatePostUpdate")) {
        postUpdate(original, updated);
      }
      ChangeRequestService.afterEntityChanged(entityType, updated.getId());
      try (var ignored = phase("entityUpdateDeferredReact")) {
        runDeferredReactOperations();
      }
    }

    /**
     * Run update logic (relationships + change description) but defer entity row writes. Used by
     * bulk update path to batch DB writes across multiple entities.
     *
     * <p>Skips consolidateChanges/revert — those are for interactive user sessions where the same
     * user edits the same entity multiple times within a session window. Bulk API is used by
     * ingestion connectors where each run is a distinct update.
     *
     * <p>Still captures the incremental change description: skipping consolidation does not mean
     * skipping the per-request diff, which is what the caller classifies the change event from.
     * Omitting it made every bulk update look like ENTITY_NO_CHANGE (see #32092).
     */
    @Transaction
    public final void updateWithDeferredStore() {
      heldTerms = holdUnapprovedGlossaryTerms();
      heldBy = updated.getUpdatedBy();
      changeDescription = new ChangeDescription();
      try (var ignored = phase("entityUpdateDiffDeferred")) {
        updateInternal();
      }
      try (var ignored = phase("entityUpdateIncrementalChangeDeferred")) {
        captureIncrementalFromCurrentChange();
      }

      versionChanged = updateVersion(original.getVersion());
      if (!versionChanged && entityChanged) {
        keepCurrentVersionAttribution();
      } else if (!versionChanged) {
        updated.setChangeDescription(original.getChangeDescription());
        updated.setUpdatedBy(original.getUpdatedBy());
        updated.setImpersonatedBy(original.getImpersonatedBy());
        updated.setUpdatedAt(original.getUpdatedAt());
      }
    }

    /**
     * A non-versioned change (lifeCycle) keeps the current version's change description, author and
     * timestamp; otherwise the writer's next PATCH consolidates over a version it did not make.
     */
    private void keepCurrentVersionAttribution() {
      if (updated.getVersion().equals(changeDescription.getPreviousVersion())) {
        updated.setChangeDescription(original.getChangeDescription());
      }
      updated.setUpdatedBy(original.getUpdatedBy());
      updated.setImpersonatedBy(original.getImpersonatedBy());
      updated.setUpdatedAt(original.getUpdatedAt());
    }

    public boolean isVersionChanged() {
      return versionChanged;
    }

    public boolean isEntityChanged() {
      return entityChanged;
    }

    public T getOriginal() {
      return original;
    }

    public T getUpdated() {
      return updated;
    }

    private void incrementalChange() {
      changeDescription = new ChangeDescription();
      updateInternal(false);
      incrementalChangeDescription = changeDescription;
      incrementalChangeDescription.setPreviousVersion(original.getVersion());
      updated.setIncrementalChangeDescription(incrementalChangeDescription);
    }

    private void incrementalChangeForImport() {
      changeDescription = new ChangeDescription();
      updateInternalForImport(false);
      incrementalChangeDescription = changeDescription;
      incrementalChangeDescription.setPreviousVersion(original.getVersion());
      updated.setIncrementalChangeDescription(incrementalChangeDescription);
    }

    private void captureIncrementalFromCurrentChange() {
      incrementalChangeDescription = JsonUtils.deepCopy(changeDescription, ChangeDescription.class);
      incrementalChangeDescription.setPreviousVersion(original.getVersion());
      updated.setIncrementalChangeDescription(incrementalChangeDescription);
    }

    private void updateChangeSummary() {
      if (isNullOrEmptyChangeDescription(changeDescription)) {
        return;
      }
      // build new change summary
      List<FieldChange> changes = new ArrayList<>();
      changes.addAll(CommonUtil.listOrEmpty(changeDescription.getFieldsUpdated()));
      changes.addAll(CommonUtil.listOrEmpty(changeDescription.getFieldsAdded()));

      ChangeSummaryMap current =
          Optional.ofNullable(original.getChangeDescription())
              .map(ChangeDescription::getChangeSummary)
              .map(changeSummaryMap -> JsonUtils.deepCopy(changeSummaryMap, ChangeSummaryMap.class))
              .orElse(new ChangeSummaryMap());
      changeDescription.setChangeSummary(current);

      Map<String, ChangeSummary> addedSummaries =
          changeSummarizer.summarizeChanges(
              current.getAdditionalProperties(),
              changes,
              changeSource,
              updated.getUpdatedBy(),
              updated.getUpdatedAt());
      changeDescription.getChangeSummary().getAdditionalProperties().putAll(addedSummaries);

      Set<String> keysToDelete =
          changeSummarizer
              .processDeleted(listOrEmpty(changeDescription.getFieldsDeleted()))
              .stream()
              .filter(k -> current.getAdditionalProperties().containsKey(k))
              .collect(Collectors.toSet());

      if (!keysToDelete.isEmpty()) {
        changeDescription.setChangeSummary(
            Optional.ofNullable(changeDescription.getChangeSummary()).orElse(current));
        keysToDelete.forEach(
            k -> changeDescription.getChangeSummary().getAdditionalProperties().remove(k));
      }
    }

    @Transaction
    private void revert() {
      // Revert from current version to previous version to go back to the previous version
      // set changeDescription to null
      T updatedOld = updated;
      previous = getPreviousVersion(original);
      if (previous != null) {
        LOG.debug(
            "In session change consolidation. Reverting to previous version {}",
            previous.getVersion());
        changeDescription = new ChangeDescription();
        updated = previous;
        updateInternal(true);
        LOG.info(
            "In session change consolidation. Reverting to previous version {} completed",
            previous.getVersion());

        // Now go from original to updated
        updated = updatedOld;
        updateInternal();

        // Finally, go from previous to the latest updated entity to consolidate changes
        deferMoveCheckAgainstRequestOriginal();
        original = previous;
        entityChanged = false;
      }
    }

    /**
     * After a consolidation, postUpdate compares the pre-session version with the update, which
     * misses a counting parent this request moved the entity away from. So the move is also checked
     * against the request's own original.
     */
    private void deferMoveCheckAgainstRequestOriginal() {
      T requestOriginal = original;
      T requestUpdated = updated;
      deferReactOperation(() -> refreshCountingParentsOnMove(requestOriginal, requestUpdated));
    }

    @Transaction
    private void revertForImport() {
      // Revert from current version to previous version to go back to the previous version
      // set changeDescription to null
      T updatedOld = updated;
      previous = getPreviousVersion(original);
      if (previous != null) {
        LOG.debug(
            "In session change consolidation. Reverting to previous version {}",
            previous.getVersion());
        changeDescription = new ChangeDescription();
        updated = previous;
        updateInternalForImport(true);
        LOG.info(
            "In session change consolidation. Reverting to previous version {} completed",
            previous.getVersion());

        // Now go from original to updated
        updated = updatedOld;
        updateInternalForImport();

        // Finally, go from previous to the latest updated entity to consolidate changes
        deferMoveCheckAgainstRequestOriginal();
        original = previous;
        entityChanged = false;
      }
    }

    /**
     * Compare original and updated entities and perform updates. Update the entity version and track changes.
     */
    @Transaction
    private void updateInternal() {
      updateInternal(false);
    }

    @Transaction
    private void updateInternalForImport() {
      updateInternalForImport(false);
    }

    /**
     * Compare original and updated entities and perform updates. Update the entity version and track changes.
     */
    @Transaction
    private void updateInternal(boolean consolidatingChanges) {
      if (operation.isDelete()) { // Soft DELETE Operation
        updateDeleted();
      } else { // PUT or PATCH operations
        updated.setId(original.getId());
        carryCreationAudit(original, updated);
        keepFieldsPutCannotChange();
        updateDeleted();
        compareAndUpdate(FIELD_DESCRIPTION, this::updateDescription);
        compareAndUpdate(FIELD_DISPLAY_NAME, this::updateDisplayName);
        compareAndUpdate(FIELD_ENTITY_STATUS, () -> updateEntityStatus(consolidatingChanges));
        compareAndUpdate(FIELD_OWNERS, this::updateOwners);
        compareAndUpdate(FIELD_EXTENSION, () -> updateExtension(consolidatingChanges));
        compareAndUpdate(
            FIELD_TAGS,
            () ->
                updated.setTags(
                    updateTags(
                        updated.getFullyQualifiedName(),
                        FIELD_TAGS,
                        original.getTags(),
                        updated.getTags())));
        compareAndUpdate(FIELD_DOMAINS, this::updateDomains);
        compareAndUpdate(FIELD_DATA_PRODUCTS, this::updateDataProducts);
        compareAndUpdate(FIELD_EXPERTS, this::updateExperts);
        compareAndUpdate(FIELD_REVIEWERS, this::updateReviewers);
        compareAndUpdate(FIELD_STYLE, this::updateStyle);
        compareAndUpdate(FIELD_LIFE_CYCLE, this::updateLifeCycle);
        compareAndUpdate(FIELD_CERTIFICATION, this::updateCertification);
        entitySpecificUpdate(consolidatingChanges);
        updateChangeSummary();
      }
    }

    @Transaction
    private void updateInternalForImport(boolean consolidatingChanges) {
      if (operation.isDelete()) { // Soft DELETE Operation
        updateDeleted();
      } else { // PUT or PATCH operations
        updated.setId(original.getId());
        carryCreationAudit(original, updated);
        keepFieldsPutCannotChange();
        updateDeleted();
        updateDescription();
        updateDisplayName();
        updateEntityStatus(consolidatingChanges);
        updateOwnersForImport();
        updateExtension(consolidatingChanges);
        updateTagsForImport(
            updated.getFullyQualifiedName(), FIELD_TAGS, original.getTags(), updated.getTags());
        updateDomainsForImport();
        updateDataProducts();
        updateExperts();
        updateReviewers();
        updateStyle();
        updateLifeCycle();
        updateCertification();
        entitySpecificUpdate(consolidatingChanges);
        updateChangeSummary();
      }
    }

    /**
     * Followers and votes change only through their own endpoints, so a PUT never carries them.
     * Keep the original's on the updated entity, which is what gets indexed.
     */
    private void keepFieldsPutCannotChange() {
      if (operation.isPut()) {
        updated.setFollowers(original.getFollowers());
        updated.setVotes(original.getVotes());
      }
    }

    protected void entitySpecificUpdate(boolean consolidatingChanges) {
      // Default implementation. Override this to add any entity specific field updates
    }

    /**
     * Whether a bot write must keep a non-empty description. A bot PUT never changes it without
     * overrideMetadata; with it (a bulk force-sync) a real source value may replace it, but an empty
     * one must not blank it - a connector that finds no comment omits the field, and that absence
     * is not "delete the description". An ingestion-bot PATCH follows the same rule: pre-2.0
     * clients still patch existing tables with the source's empty column comments under
     * overrideMetadata. App bots are exempt, since some (the Automator's remove-description action)
     * clear descriptions on purpose.
     */
    protected final boolean keepsStoredDescription(String stored, String incoming) {
      boolean botPut =
          operation.isPut() && updatedByBot() && (!overrideMetadata || nullOrEmpty(incoming));
      boolean ingestionPatchBlanking =
          operation.isPatch()
              && INGESTION_BOT_NAME.equals(updatingUser.getName())
              && nullOrEmpty(incoming);
      return !nullOrEmpty(stored) && (botPut || ingestionPatchBlanking);
    }

    private void updateDescription() {
      if (keepsStoredDescription(original.getDescription(), updated.getDescription())) {
        updated.setDescription(original.getDescription());
        return;
      }
      String sanitized =
          org.openmetadata.service.util.DescriptionSanitizer.sanitize(updated.getDescription());
      updated.setDescription(sanitized);
      recordChange(FIELD_DESCRIPTION, original.getDescription(), sanitized);
    }

    private void updateDeleted() {
      if (operation.isPut() || operation.isPatch()) {
        // Update operation can't set delete attributed to true. This can only be done as part of
        // delete operation
        if (!Objects.equals(updated.getDeleted(), original.getDeleted())
            && Boolean.TRUE.equals(updated.getDeleted())
            && isNullOrEmptyChangeDescription(changeDescription)
            && (Objects.equals(original.getVersion(), updated.getVersion()))) {
          throw new IllegalArgumentException(
              CatalogExceptionMessage.readOnlyAttribute(entityType, FIELD_DELETED));
        }
        // PUT or PATCH is restoring the soft-deleted entity
        if (Boolean.TRUE.equals(original.getDeleted())) {
          updated.setDeleted(false);
          recordChange(FIELD_DELETED, true, false);
        }
      } else {
        recordChange(FIELD_DELETED, original.getDeleted(), updated.getDeleted());
      }
    }

    private void updateDisplayName() {
      // A bot whose policy denies EditDisplayName (e.g. the ingestion bot via DefaultBotPolicy /
      // IngestionBotPolicy) must not clobber a user-curated displayName. A PUT or bulk update
      // authorizes with the coarse EDIT_ALL operation, which does not intersect that field-level
      // deny, so re-apply it here. Bots the policy allows - for example the SCIM bot syncing
      // identity attributes through the repository - fall through and update it. A bulk force-sync
      // (overrideMetadata=true) also bypasses this guard, unless it would blank the displayName.
      boolean preserveUserDisplayName =
          updatedByBot()
              && !nullOrEmpty(original.getDisplayName())
              && (!overrideMetadata || nullOrEmpty(updated.getDisplayName()))
              && !Objects.equals(original.getDisplayName(), updated.getDisplayName())
              && updatingBotDeniedOperation(MetadataOperation.EDIT_DISPLAY_NAME);
      if (preserveUserDisplayName) {
        updated.setDisplayName(original.getDisplayName());
      } else {
        recordChange(FIELD_DISPLAY_NAME, original.getDisplayName(), updated.getDisplayName());
      }
    }

    void updateEntityStatus(boolean consolidatingChanges) {
      if (!supportsEntityStatus) {
        return;
      }
      keepStoredEntityStatusWhenOmitted();
      String from = entityLifecycle.adapter().read(original);
      String to = entityLifecycle.adapter().read(updated);
      if (!Objects.equals(from, to)) {
        if (!consolidatingChanges && !isDiffFromSessionStart() && !movesOwnStage) {
          validateEntityStatusChange(from, to);
        }
        recordChange(FIELD_ENTITY_STATUS, original.getEntityStatus(), updated.getEntityStatus());
      }
    }

    // A consolidated update diffs from the version before the user's session, so its stage change
    // can include one an earlier version made, such as a workflow approving on the user's behalf.
    // This request's own stage change was already validated against the stored entity.
    protected boolean isDiffFromSessionStart() {
      return previous != null && original == previous;
    }

    // Most create requests cannot carry a stage, so a PUT, bulk or import update built from one
    // arrives without it and must not reset the stage the entity is in.
    private void keepStoredEntityStatusWhenOmitted() {
      if (updated.getEntityStatus() == null) {
        entityLifecycle.adapter().write(updated, entityLifecycle.adapter().read(original));
      }
    }

    private void validateEntityStatusChange(String from, String to) {
      if (approvedChange) {
        requireMoveInLifecycle(from, to);
      } else {
        EntityRepository.this.validateEntityStatusChange(
            original, updated, from, to, permittedStageOwner);
      }
    }

    private void updateOwners() {
      // A bot PUT only fills owners on an entity that has none: owners sent by ingestion
      // (ownerConfig, includeOwners) must not replace the ones a user assigned, as includeOwners
      // documents. This can't be left to the bot policy - no shipped bot policy denies EditOwners,
      // so a policy check never fired. A PATCH, or a bulk run with overrideMetadata=true, still
      // reassigns them.
      boolean preserveUserOwners =
          operation.isPut()
              && preservesOwnersOnPut(original.getOwners(), updatedByBot(), overrideMetadata);
      if (preserveUserOwners) {
        updated.setOwners(original.getOwners());
        return;
      }
      List<EntityReference> origOwners = getEntityReferences(original.getOwners());
      List<EntityReference> updatedOwners = getEntityReferences(updated.getOwners());
      List<EntityReference> addedOwners = new ArrayList<>();
      List<EntityReference> removedOwners = new ArrayList<>();
      if ((operation.isPatch() || !nullOrEmpty(updatedOwners))
          && recordListChange(
              FIELD_OWNERS,
              origOwners,
              updatedOwners,
              addedOwners,
              removedOwners,
              entityReferenceMatch)) {
        // Update owner for all PATCH operations. For PUT operations, ownership can't be removed
        EntityRepository.this.updateOwners(original, origOwners, updatedOwners);
        updated.setOwners(updatedOwners);
      } else {
        updated.setOwners(original.getOwners()); // Restore original owner
      }
    }

    private void updateOwnersForImport() {
      List<EntityReference> origOwners = getEntityReferences(original.getOwners());
      List<EntityReference> updatedOwners = getEntityReferences(updated.getOwners());
      List<EntityReference> addedOwners = new ArrayList<>();
      List<EntityReference> removedOwners = new ArrayList<>();
      if (recordListChange(
          FIELD_OWNERS,
          origOwners,
          updatedOwners,
          addedOwners,
          removedOwners,
          entityReferenceMatch)) {
        // Update owner for all PATCH operations. For PUT operations, ownership can't be removed
        EntityRepository.this.updateOwners(original, origOwners, updatedOwners);
        updated.setOwners(updatedOwners);
      } else {
        updated.setOwners(origOwners); // Restore original owner
      }
    }

    /**
     * Applies the tag changes for {@code fqn} and returns the tags it ends up with. A PUT merges the
     * stored tags into the requested ones, and when the request carried no tags that merge lands in
     * a new list, so callers must keep the returned list rather than the one they passed in.
     */
    protected List<TagLabel> updateTags(
        String fqn, String fieldName, List<TagLabel> origTags, List<TagLabel> updatedTags) {
      final List<TagLabel> requestedTags = updatedTags;
      // `original` comes off the read path, so it carries its ancestors' tags as DERIVED, while
      // `updated` has been through prepareInternal, whose addDerivedTags strips that label class.
      // Diffing the two as-is sees an inherited label on one side only and calls it a deletion:
      // editing a table's tags under a tagged database recorded the database's tag as removed from
      // the table in the version history and in the ChangeEvent, on every tag edit. Nothing was
      // written -- applyTags skips DERIVED as well -- so the tag was still there on the next read
      // and only the record of it was wrong.
      //
      // No DERIVED label is ever persisted, so the persisted state is exactly the non-derived
      // subset and that is what the diff has to compare. Mirrors how owners and domains are lined
      // up before comparison.
      //
      // Both sides need it. `restoreEntity` builds `updated` as a deep copy of the already
      // inherited `original` and never runs it through prepareInternal, so there the derived
      // labels sit on the updated side instead -- and diffing that way records the same inherited
      // tag as an addition on every restore. `updatedTags` itself is left alone: the PUT branch
      // merges into that list and returns it, so only the two diff reads are narrowed.
      origTags = getNonDerivedTags(listOrEmpty(origTags));
      // updatedTags cannot be immutable list, as we are adding the origTags to updatedTags even if
      // its empty.
      updatedTags = Optional.ofNullable(updatedTags).orElse(new ArrayList<>());
      if (origTags.isEmpty() && updatedTags.isEmpty()) {
        return requestedTags; // Nothing to update
      }

      List<TagLabel> addedTags = new ArrayList<>();
      List<TagLabel> deletedTags = new ArrayList<>();

      boolean shouldMergeTags =
          operation.isPut() && (!overrideMetadata || nullOrEmpty(updatedTags));
      if (shouldMergeTags) {
        // A regular PUT merges tags in the request with what already exists.
        // Calculate what needs to be added (tags in updatedTags but not in origTags)
        // Use Set for O(1) lookup performance instead of O(n) stream().anyMatch()
        Set<String> origTagKeys = createTagKeySet(origTags);
        for (TagLabel updatedTag : getNonDerivedTags(updatedTags)) {
          if (!origTagKeys.contains(createTagKey(updatedTag))) {
            addedTags.add(updatedTag);
          }
        }
        // For PUT, we don't delete any existing tags
        // Merge the tags for validation and recording purposes
        EntityUtil.mergeTags(updatedTags, origTags);
        checkMutuallyExclusiveForUserAppliedTags(updatedTags);
      } else {
        // PATCH and an explicit PUT override replace tags.
        if (operation.isPut()) {
          keepTagsOutsideRequestedClassifications(origTags, updatedTags);
        }
        // Use Set for O(1) lookup performance instead of O(n) stream().anyMatch()
        List<TagLabel> persistableUpdatedTags = getNonDerivedTags(updatedTags);
        Set<String> updatedTagKeys = createTagKeySet(persistableUpdatedTags);
        Set<String> origTagKeys = createTagKeySet(origTags);

        // Calculate what needs to be deleted (tags in origTags but not in updatedTags)
        for (TagLabel origTag : origTags) {
          if (!updatedTagKeys.contains(createTagKey(origTag))) {
            deletedTags.add(origTag);
          }
        }
        // Calculate what needs to be added (tags in updatedTags but not in origTags)
        for (TagLabel updatedTag : persistableUpdatedTags) {
          if (!origTagKeys.contains(createTagKey(updatedTag))) {
            addedTags.add(updatedTag);
          }
        }
        checkMutuallyExclusiveForUserAppliedTags(updatedTags);
      }

      // Filter out certification tags — handled exclusively by updateCertification()
      String certClassification = getCertificationClassification();
      if (certClassification != null) {
        addedTags.removeIf(
            tag -> certClassification.equals(FullyQualifiedName.getParentFQN(tag.getTagFQN())));
        deletedTags.removeIf(
            tag -> certClassification.equals(FullyQualifiedName.getParentFQN(tag.getTagFQN())));
      }

      // Apply differential updates - only modify what changed
      if (!deletedTags.isEmpty()) {
        applyTagsDeleteInFlush(deletedTags, fqn);
      }
      if (!addedTags.isEmpty()) {
        applyTagsAddInFlush(
            addedTags.stream().map(tag -> tag.withAppliedBy(updatingUser.getName())).toList(), fqn);
      }

      // Record changes for audit trail.
      //
      // This diffs the two lists directly rather than reusing addedTags/deletedTags, so it needs
      // the same persistable view: the version history and the ChangeEvent are exactly what was
      // wrong before. Taken after the PUT merge above, so on that path it still sees the request's
      // tags unioned with what already existed. `updatedTags` itself stays the live list -- it is
      // what this method returns, ordered by the sort below.
      recordListChange(
          fieldName,
          origTags,
          getNonDerivedTags(updatedTags),
          new ArrayList<>(),
          new ArrayList<>(),
          tagLabelMatch);
      updatedTags.sort(compareTagLabel);
      return updatedTags;
    }

    /**
     * An override run replaces tags only within the classifications and glossaries it sends. Tier,
     * automator-propagated and user-applied tags from any other one are never emitted by a source,
     * so their absence from the request must not delete them.
     */
    private void keepTagsOutsideRequestedClassifications(
        List<TagLabel> origTags, List<TagLabel> updatedTags) {
      Set<String> requestedRoots =
          getNonDerivedTags(updatedTags).stream()
              .map(tag -> FullyQualifiedName.getRoot(tag.getTagFQN()))
              .collect(Collectors.toSet());
      EntityUtil.mergeTags(
          updatedTags,
          origTags.stream()
              .filter(tag -> !requestedRoots.contains(FullyQualifiedName.getRoot(tag.getTagFQN())))
              .toList());
    }

    protected void updateTagsForImport(
        String fqn, String fieldName, List<TagLabel> origTags, List<TagLabel> updatedTags) {
      // Remove current entity tags in the database. It will be added back later from the merged tag
      // list.
      origTags = listOrEmpty(origTags);
      // updatedTags cannot be immutable list, as we are adding the origTags to updatedTags even if
      // its empty.
      updatedTags = Optional.ofNullable(updatedTags).orElse(new ArrayList<>());
      if (origTags.isEmpty() && updatedTags.isEmpty()) {
        return; // Nothing to update
      }

      // Remove current entity tags in the database. It will be added back later from the merged tag
      // list.
      daoCollection.tagUsageDAO().deleteShownTagsByTarget(fqn);

      List<TagLabel> addedTags = new ArrayList<>();
      List<TagLabel> deletedTags = new ArrayList<>();
      recordListChange(fieldName, origTags, updatedTags, addedTags, deletedTags, tagLabelMatch);
      updatedTags.sort(compareTagLabel);
      applyTagsAddInFlush(updatedTags, fqn);
    }

    private List<TagLabel> getNonDerivedTags(List<TagLabel> tags) {
      if (nullOrEmpty(tags)) {
        return Collections.emptyList();
      }
      return tags.stream().filter(tag -> !TagLabelUtil.isSystemGenerated(tag)).toList();
    }

    protected final void applyTagsAddInFlush(List<TagLabel> tagLabels, String targetFqn) {
      List<TagLabel> nonDerivedTags = getNonDerivedTags(tagLabels);
      if (nonDerivedTags.isEmpty()) {
        return;
      }
      daoCollection.tagUsageDAO().applyTagsBatch(nonDerivedTags, targetFqn);
    }

    protected final void applyTagsDeleteInFlush(List<TagLabel> tagLabels, String targetFqn) {
      List<TagLabel> nonDerivedTags = getNonDerivedTags(tagLabels);
      if (nonDerivedTags.isEmpty()) {
        return;
      }
      daoCollection.tagUsageDAO().deleteTagsBatch(nonDerivedTags, targetFqn);
    }

    /**
     * Whether a bot PUT must keep the stored extension. Without overrideMetadata a bot never
     * replaces it, so a scheduled re-sync cannot clobber custom properties a user curated in the
     * UI. With overrideMetadata - an explicit bulk force-sync - a connector-supplied extension may
     * replace it, but an empty one must not blank it: a connector that is not collecting custom
     * properties sends no extension, and that absence is not "delete the stored ones". Matches the
     * guard on description, displayName, tags and certification.
     */
    private boolean keepsStoredExtension(Object incomingExtension) {
      return !overrideMetadata || nullOrEmpty(JsonUtils.valueToTree(incomingExtension));
    }

    /**
     * The force-sync view of an incoming extension: the properties the connector sends win, and
     * stored properties it does not mention are kept. Ingestion only ever sends the properties its
     * own source produces, and the server records no ownership for a custom property, so reading an
     * absent key as a deletion would drop the ones a user curated in the UI - the very loss the bot
     * guard exists to prevent. A property removed at the source therefore lingers until someone
     * deletes it; that needs per-key provenance, which is tracked separately. Do not turn this into
     * a wholesale replace to match tags - see
     * ADR:2026-10-16-a-force-sync-merges-connector-supplied-custom-properties.
     */
    private Object mergedOverStoredExtension(Object storedExtension, Object incomingExtension) {
      JsonNode stored = JsonUtils.valueToTree(storedExtension);
      JsonNode incoming = JsonUtils.valueToTree(incomingExtension);
      if (!stored.isObject() || !incoming.isObject()) {
        return incomingExtension;
      }
      ObjectNode merged = stored.deepCopy();
      merged.setAll((ObjectNode) incoming);
      return JsonUtils.treeToValue(merged, Object.class);
    }

    private void updateExtension(boolean consolidatingChanges) {
      Object origExtension = original.getExtension();
      Object updatedExtension = updated.getExtension();
      if (origExtension == updatedExtension) {
        return;
      }
      if (updatedByBot() && operation == Operation.PUT) {
        if (keepsStoredExtension(updatedExtension)) {
          // Revert extension field, if being updated by a bot with a PUT request to avoid
          // overwriting custom extension
          updated.setExtension(origExtension);
          return;
        }
        updatedExtension = mergedOverStoredExtension(origExtension, updatedExtension);
        updated.setExtension(updatedExtension);
      }

      if (operation == Operation.PUT && updatedExtension == null) {
        // Revert change to non-empty extension if it is being updated by a PUT request
        // For PUT operations, existing extension can't be removed.
        updated.setExtension(origExtension);
        return;
      }

      List<JsonNode> addedFields = new ArrayList<>();
      List<JsonNode> deletedFields = new ArrayList<>();
      List<JsonNode> updatedFields = new ArrayList<>();
      JsonNode origExtensionFields = JsonUtils.valueToTree(origExtension);
      JsonNode updatedExtensionFields = JsonUtils.valueToTree(updatedExtension);
      Set<String> allKeys = new HashSet<>();
      if (origExtensionFields.isObject()) {
        origExtensionFields.fieldNames().forEachRemaining(allKeys::add);
      }
      if (updatedExtensionFields.isObject()) {
        updatedExtensionFields.fieldNames().forEachRemaining(allKeys::add);
      }

      for (String key : allKeys) {
        JsonNode origValue = origExtensionFields.get(key);
        JsonNode updatedValue = updatedExtensionFields.get(key);

        if (origValue == null) {
          addedFields.add(JsonUtils.getObjectNode(key, updatedValue));
        } else if (updatedValue == null) {
          deletedFields.add(JsonUtils.getObjectNode(key, origValue));
        } else if (!origValue.equals(updatedValue)) {
          updatedFields.add(JsonUtils.getObjectNode(key, updatedValue));
          recordChange(getExtensionField(key), origValue.toString(), updatedValue.toString());
        }
      }

      if (!consolidatingChanges) {
        JsonNode extensionJsonNode = JsonUtils.valueToTree(updated.getExtension());
        if (extensionJsonNode.isObject()) {
          ObjectNode extensionNode = (ObjectNode) extensionJsonNode;
          for (JsonNode node :
              Stream.of(addedFields, updatedFields).flatMap(List::stream).toList()) {
            node.fields()
                .forEachRemaining(
                    field -> {
                      Map<String, Object> singleField = new HashMap<>();
                      singleField.put(
                          field.getKey(), JsonUtils.treeToValue(field.getValue(), Object.class));
                      Object transformedField =
                          validateAndTransformExtension(singleField, entityType);
                      JsonNode transformedNode = JsonUtils.valueToTree(transformedField);
                      if (transformedNode.isObject()) {
                        extensionNode.set(field.getKey(), transformedNode.get(field.getKey()));
                      }
                    });
          }
          for (JsonNode node : deletedFields) {
            node.fields().forEachRemaining(field -> extensionNode.remove(field.getKey()));
          }
          if (extensionNode.isEmpty()) {
            updated.setExtension(null);
          } else {
            updated.setExtension(JsonUtils.treeToValue(extensionNode, Object.class));
          }
        }
      }
      if (!addedFields.isEmpty()) {
        fieldAdded(changeDescription, FIELD_EXTENSION, JsonUtils.pojoToJson(addedFields));
      }
      if (!deletedFields.isEmpty()) {
        fieldDeleted(changeDescription, FIELD_EXTENSION, JsonUtils.pojoToJson(deletedFields));
      }
      replaceExtension(original, updated);
    }

    protected void updateDomains() {
      storeWrittenDomains(writtenDomains(original, updated, operation, updatedByBot()));
    }

    // Stores the domains a write leaves, or keeps the stored ones when it leaves them alone.
    private void storeWrittenDomains(final List<EntityReference> writtenDomains) {
      final List<EntityReference> origDomains = getEntityReferences(original.getDomains());
      final List<EntityReference> addedDomains = new ArrayList<>();
      final List<EntityReference> removedDomains = new ArrayList<>();
      if (writtenDomains != null
          && recordListChange(
              FIELD_DOMAINS,
              origDomains,
              writtenDomains,
              addedDomains,
              removedDomains,
              entityReferenceMatch)) {
        final LineageDomainInheritors inheritors = inheritorsBeforeWrite();
        updateDomains(original, origDomains, writtenDomains);
        moveDomainRollups(origDomains, writtenDomains, inheritors);
        // Inherited domains are not written, but an entity without its own still holds them.
        updated.setDomains(
            writtenDomains.isEmpty() ? inheritedOnly(updated.getDomains()) : writtenDomains);
      } else {
        updated.setDomains(original.getDomains());
      }
    }

    private LineageDomainInheritors inheritorsBeforeWrite() {
      return isIndexBaselinePass()
          ? LineageDomainInheritors.of(List.of(original.getEntityReference()))
          : LineageDomainInheritors.NONE;
    }

    // Consolidation replays this diff against reverted baselines the stored rollups never saw.
    private void moveDomainRollups(
        final List<EntityReference> ownBefore,
        final List<EntityReference> ownAfter,
        final LineageDomainInheritors inheritors) {
      if (isIndexBaselinePass()) {
        LineageDomainRollups.move(
            inheritors.followedBy(
                List.of(
                    new DomainMove(
                        original.getEntityReference(),
                        domainsInEffect(original, ownBefore),
                        domainsInEffect(updated, ownAfter)))));
        inheritors.recordDriftWhenOverCap();
        LineageDomainCoordinator.reach(
            LineageDomainCoordinator.Stage.DOMAIN_ROLLUPS_MOVED, original.getId());
      }
    }

    @Transaction
    public final void updateDomains(
        T entity, List<EntityReference> originalDomains, List<EntityReference> newDomains) {
      List<EntityReference> addedDomains =
          diffLists(
              newDomains,
              originalDomains,
              EntityReference::getId,
              EntityReference::getId,
              Function.identity());
      List<EntityReference> removedDomains =
          diffLists(
              originalDomains,
              newDomains,
              EntityReference::getId,
              EntityReference::getId,
              Function.identity());
      if (nullOrEmpty(addedDomains) && nullOrEmpty(removedDomains)) {
        return;
      }
      removeDomains(entity, removedDomains);
      storeDomains(entity, newDomains);
    }

    /** Remove domain relationship for a given entity */
    @Transaction
    private void removeDomains(T entity, List<EntityReference> domains) {
      if (!nullOrEmpty(domains)) {
        for (EntityReference domain : domains) {
          LOG.info(
              "Removing domain {}:{} for entity {}",
              domain.getType(),
              domain.getFullyQualifiedName(),
              entity.getId());
          deleteRelationship(domain.getId(), DOMAIN, entity.getId(), entityType, Relationship.HAS);
        }
      }
    }

    // An import replaces the domains with the ones it sends.
    protected void updateDomainsForImport() {
      storeWrittenDomains(getEntityReferences(updated.getDomains()));
    }

    private void updateDataProducts() {
      if (supportsDataProducts) {
        validateDataProducts(listOrEmpty(updated.getDataProducts()));
        if (operation.isPut() && !nullOrEmpty(original.getDataProducts()) && updatedByBot()) {
          // Revert change to non-empty DataProduct if it is being updated by a bot
          // This is to prevent bots from overwriting the DataProduct. DataProduct need to be
          // updated with a PATCH request
          updated.setDataProducts(original.getDataProducts());
        } else {
          storeDataProductChange();
        }
      }
    }

    private void storeDataProductChange() {
      List<EntityReference> origDataProducts = listOrEmpty(original.getDataProducts());
      List<EntityReference> updatedDataProducts = listOrEmpty(updated.getDataProducts());
      if (!nullOrEmpty(updatedDataProducts) && belongsToNoDomain(updated)) {
        throw new IllegalArgumentException(
            "Domain cannot be empty when data products are provided.");
      }

      List<EntityReference> origDomains = getEntityReferences(original.getDomains());
      List<EntityReference> updatedDomains = getEntityReferences(updated.getDomains());
      List<EntityReference> removedDomains =
          diffLists(
              origDomains,
              updatedDomains,
              EntityReference::getId,
              EntityReference::getId,
              Function.identity());

      // Clean up data products associated with the old domain
      if (!nullOrEmpty(removedDomains)
          && recordChange(
              FIELD_DATA_PRODUCTS,
              origDataProducts,
              updatedDataProducts,
              true,
              entityReferenceListMatch)) {
        updatedDataProducts = listOrEmpty(updated.getDataProducts());
      }
      lockDataProducts(
          diffLists(
              updatedDataProducts,
              origDataProducts,
              EntityReference::getId,
              EntityReference::getId,
              Function.identity()));
      updateFromRelationships(
          FIELD_DATA_PRODUCTS,
          DATA_PRODUCT,
          origDataProducts,
          updatedDataProducts,
          Relationship.HAS,
          entityType,
          original.getId());
      // The rollups follow the persisted entity; consolidation replays this diff against reverted
      // baselines they never saw.
      if (isIndexBaselinePass()) {
        Set<UUID> before = referenceIds(origDataProducts);
        Set<UUID> after = referenceIds(updatedDataProducts);
        adjustDataProductsLineage(
            original.getId(), entityType, missingFrom(after, before), missingFrom(before, after));
      }
    }

    private void updateExperts() {
      if (!supportsExperts) {
        return;
      }
      List<EntityReference> origExperts = getEntityReferences(original.getExperts());
      List<EntityReference> updatedExperts =
          keptWhenBotPutNamesNone(origExperts, getEntityReferences(updated.getExperts()));
      validateUsers(updatedExperts);
      updateToRelationships(
          FIELD_EXPERTS,
          entityType,
          original.getId(),
          Relationship.EXPERT,
          USER,
          origExperts,
          updatedExperts,
          false);
      updated.setExperts(updatedExperts);
    }

    /**
     * Users curate reviewers and experts and no connector sends them, so a bot PUT that names none
     * keeps the stored ones. See ADR:2026-11-12-a-bot-put-never-removes-reviewers-or-experts.
     */
    private List<EntityReference> keptWhenBotPutNamesNone(
        List<EntityReference> stored, List<EntityReference> requested) {
      boolean botPutNamesNone = operation.isPut() && updatedByBot() && nullOrEmpty(requested);
      return botPutNamesNone ? new ArrayList<>(listOrEmpty(stored)) : requested;
    }

    protected void updateReviewers() {
      if (!supportsReviewers) {
        return;
      }
      List<EntityReference> origReviewers = getEntityReferences(original.getReviewers());
      List<EntityReference> updatedReviewers =
          keptWhenBotPutNamesNone(origReviewers, getEntityReferences(updated.getReviewers()));
      validateReviewers(updatedReviewers);
      // Either all users or team which is one team at a time, assuming all ref to have same type,
      // validateReviewer checks it
      updateFromRelationships(
          "reviewers",
          null,
          origReviewers,
          updatedReviewers,
          Relationship.REVIEWS,
          entityType,
          original.getId());
      updated.setReviewers(updatedReviewers);
    }

    private static EntityReference getEntityReference(EntityReference reference) {
      // Don't use the inherited entity reference in update
      return reference == null || Boolean.TRUE.equals(reference.getInherited()) ? null : reference;
    }

    private static List<EntityReference> inheritedOnly(List<EntityReference> references) {
      return listOrEmpty(references).stream()
          .filter(r -> Boolean.TRUE.equals(r.getInherited()))
          .collect(Collectors.toList());
    }

    private static List<EntityReference> getEntityReferences(List<EntityReference> references) {
      // Don't use the inherited entity references in update
      return listOrEmpty(references).stream()
          .filter(r -> !Boolean.TRUE.equals(r.getInherited()))
          .collect(Collectors.toList());
    }

    private void updateStyle() {
      if (supportsStyle) {
        Style originalStyle = original.getStyle();
        Style updatedStyle = updated.getStyle();

        if (originalStyle == updatedStyle) return;
        if (operation == Operation.PUT && updatedStyle == null) {
          updatedStyle = originalStyle;
          updated.setStyle(updatedStyle);
        }
        recordChange(FIELD_STYLE, original.getStyle(), updated.getStyle(), true);
      }
    }

    /**
     * Updates a field only users set and no connector sends, such as retentionPeriod. A bot PUT
     * always omits it, so - override or not - that absence keeps the stored value instead of
     * blanking it.
     */
    protected final <V> void updateUserOnlyField(
        String fieldName, V origValue, V updatedValue, Consumer<V> setUpdated) {
      if (operation.isPut() && updatedByBot() && updatedValue == null && origValue != null) {
        setUpdated.accept(origValue);
        return;
      }
      recordChange(fieldName, origValue, updatedValue);
    }

    private void updateLifeCycle() {
      if (!supportsLifeCycle) {
        return;
      }
      LifeCycle origLifeCycle = original.getLifeCycle();
      LifeCycle updatedLifeCycle = updated.getLifeCycle();

      if (operation == Operation.PUT && updatedLifeCycle == null) {
        updatedLifeCycle = origLifeCycle;
        updated.setLifeCycle(origLifeCycle);
      }

      if (origLifeCycle == updatedLifeCycle) return;

      if (origLifeCycle != null && updatedLifeCycle != null) {
        if (origLifeCycle.getCreated() != null
            && (updatedLifeCycle.getCreated() == null
                || updatedLifeCycle.getCreated().getTimestamp()
                    > origLifeCycle.getCreated().getTimestamp())) {
          updatedLifeCycle.setCreated(origLifeCycle.getCreated());
        }

        if (origLifeCycle.getAccessed() != null
            && (updatedLifeCycle.getAccessed() == null
                || updatedLifeCycle.getAccessed().getTimestamp()
                    < origLifeCycle.getAccessed().getTimestamp())) {
          updatedLifeCycle.setAccessed(origLifeCycle.getAccessed());
        }

        if (origLifeCycle.getUpdated() != null
            && (updatedLifeCycle.getUpdated() == null
                || updatedLifeCycle.getUpdated().getTimestamp()
                    < origLifeCycle.getUpdated().getTimestamp())) {
          updatedLifeCycle.setUpdated(origLifeCycle.getUpdated());
        }
      }
      // Use updateVersion=false to prevent version pollution from lifecycle-only changes
      // See: https://github.com/open-metadata/OpenMetadata/issues/21326
      recordChange(FIELD_LIFE_CYCLE, origLifeCycle, updatedLifeCycle, true, objectMatch, false);
    }

    private void updateCertification() {
      if (!supportsCertification) {
        return;
      }
      AssetCertification origCertification = original.getCertification();
      AssetCertification updatedCertification = updated.getCertification();

      LOG.debug(
          "Updating certification - Original: {}, Updated: {}",
          origCertification,
          updatedCertification);

      if (operation.isPut()
          && !nullOrEmpty(original.getCertification())
          && updatedByBot()
          && (!overrideMetadata || updatedCertification == null)) {
        // Revert change to non-empty certification if it is being updated by a bot, matching the
        // guard on description/owners: a stored value wins over anything a scheduled re-sync
        // sends. Certification can still be updated with a PATCH request, or via the bulk path
        // with overrideMetadata=true when the request carries one.
        updated.setCertification(original.getCertification());
        return;
      }

      if (updatedCertification == null) {
        LOG.debug("Setting certification to null");
        deleteCertificationTag(updated.getFullyQualifiedName());
        recordChange(FIELD_CERTIFICATION, origCertification, null, true);
        return;
      }

      // Compare by tagLabel.tagFQN only, not full-object equality: appliedDate/expiryDate are
      // always recomputed server-side below and stored back, so a request that legitimately
      // doesn't know the server's current dates (e.g. an ingestion connector re-sending the same
      // certification every run) would otherwise never compare equal, causing a spurious
      // version bump and re-apply on every non-bulk PUT. Other TagLabel fields (labelType,
      // state, etc.) are ignored - only the certification tag's identity matters here.
      boolean certificationTagUnchanged =
          origCertification != null
              && origCertification.getTagLabel() != null
              && updatedCertification.getTagLabel() != null
              && Objects.equals(
                  origCertification.getTagLabel().getTagFQN(),
                  updatedCertification.getTagLabel().getTagFQN());
      if (certificationTagUnchanged) {
        LOG.debug("Certification unchanged");
        // Restore the stored (server-authoritative) certification, including its real
        // appliedDate/expiryDate, so the request's arbitrary date fields are never persisted -
        // this method only skips the re-apply/recordChange, not the eventual entity write.
        updated.setCertification(origCertification);
        return;
      }

      validateAndStampCertification(updatedCertification);

      applyCertification(updated);

      recordChange(FIELD_CERTIFICATION, origCertification, updatedCertification, true);
    }

    public final boolean updateVersion(Double oldVersion) {
      Double newVersion = oldVersion;
      if (majorVersionChange) {
        newVersion = nextMajorVersion(oldVersion);
      } else if (fieldsChanged()) {
        newVersion = nextVersion(oldVersion);
      }
      LOG.debug(
          "{} {}->{} - Fields added {}, updated {}, deleted {}",
          original.getId(),
          oldVersion,
          newVersion,
          changeDescription.getFieldsAdded(),
          changeDescription.getFieldsUpdated(),
          changeDescription.getFieldsDeleted());
      changeDescription.withPreviousVersion(oldVersion);
      updated.setVersion(newVersion);
      updated.setChangeDescription(changeDescription);
      return !newVersion.equals(oldVersion);
    }

    public final boolean fieldsChanged() {
      if (changeDescription == null) {
        return false;
      }
      return !changeDescription.getFieldsAdded().isEmpty()
          || !changeDescription.getFieldsUpdated().isEmpty()
          || !changeDescription.getFieldsDeleted().isEmpty();
    }

    public final boolean incrementalFieldsChanged() {
      if (incrementalChangeDescription == null) {
        return false;
      }
      return !incrementalChangeDescription.getFieldsAdded().isEmpty()
          || !incrementalChangeDescription.getFieldsUpdated().isEmpty()
          || !incrementalChangeDescription.getFieldsDeleted().isEmpty();
    }

    /** Event type produced by this update: ENTITY_UPDATED when this request changed any field. */
    public final EventType getChangeType() {
      return incrementalFieldsChanged() ? ENTITY_UPDATED : ENTITY_NO_CHANGE;
    }

    public final <K> boolean recordChange(String field, K orig, K updated) {
      return recordChange(field, orig, updated, false, objectMatch, true);
    }

    public final <K> boolean recordChange(String field, K orig, K updated, boolean jsonValue) {
      return recordChange(field, orig, updated, jsonValue, objectMatch, true);
    }

    public final <K> boolean recordChange(
        String field, K orig, K updated, boolean jsonValue, BiPredicate<K, K> typeMatch) {
      return recordChange(field, orig, updated, jsonValue, typeMatch, true);
    }

    public final <K> boolean recordChange(
        String field,
        K orig,
        K updated,
        boolean jsonValue,
        BiPredicate<K, K> typeMatch,
        boolean updateVersion) {
      if (!shouldCompare(field)) {
        return false;
      }
      if (orig == updated) {
        return false;
      }
      if (!updateVersion && entityChanged) {
        return false;
      }
      Object oldValue = jsonValue ? JsonUtils.pojoToJson(orig) : orig;
      Object newValue = jsonValue ? JsonUtils.pojoToJson(updated) : updated;
      if (orig == null) {
        entityChanged = true;
        if (updateVersion) {
          fieldAdded(changeDescription, field, newValue);
        }
        return true;
      } else if (updated == null) {
        entityChanged = true;
        if (updateVersion) {
          fieldDeleted(changeDescription, field, oldValue);
        }
        return true;
      } else if (!typeMatch.test(orig, updated)) {
        entityChanged = true;
        if (updateVersion) {
          fieldUpdated(changeDescription, field, oldValue, newValue);
        }
        return true;
      }
      return false;
    }

    public final <K> boolean recordListChange(
        String field,
        List<K> origList,
        List<K> updatedList,
        List<K> addedItems,
        List<K> deletedItems,
        BiPredicate<K, K> typeMatch) {
      if (!shouldCompare(field)) {
        return false;
      }
      origList = listOrEmpty(origList);
      updatedList = listOrEmpty(updatedList);
      List<K> updatedItems = new ArrayList<>();

      for (K stored : origList) {
        // If an entry in the original list is not in updated list, then it is deleted during update
        K u = updatedList.stream().filter(c -> typeMatch.test(c, stored)).findAny().orElse(null);
        if (u == null) {
          deletedItems.add(stored);
        }
      }

      for (K U : updatedList) {
        // If an entry in the updated list is not in original list, then it is added during update
        K stored = origList.stream().filter(c -> typeMatch.test(c, U)).findAny().orElse(null);
        if (stored == null) { // New entry added
          addedItems.add(U);
        } else if (!typeMatch.test(stored, U)) {
          updatedItems.add(U);
        }
      }
      if (!addedItems.isEmpty()) {
        fieldAdded(changeDescription, field, JsonUtils.pojoToJson(addedItems));
      }
      if (!updatedItems.isEmpty()) {
        fieldUpdated(
            changeDescription,
            field,
            JsonUtils.pojoToJson(origList),
            JsonUtils.pojoToJson(updatedItems));
      }
      if (!deletedItems.isEmpty()) {
        fieldDeleted(changeDescription, field, JsonUtils.pojoToJson(deletedItems));
      }
      return !addedItems.isEmpty() || !deletedItems.isEmpty();
    }

    /**
     * Remove `fromEntityType:fromId` -- `relationType` ---> `toEntityType:origToRefs` Add `fromEntityType:fromId` --
     * `relationType` ---> `toEntityType:updatedToRefs` and record it as change for entity field `field`.
     *
     * <p>When `bidirectional` is set to true, relationship from both side are replaced
     */
    public final void updateToRelationships(
        String field,
        String fromEntityType,
        UUID fromId,
        Relationship relationshipType,
        String toEntityType,
        List<EntityReference> origToRefs,
        List<EntityReference> updatedToRefs,
        boolean bidirectional) {
      List<EntityReference> added = new ArrayList<>();
      List<EntityReference> deleted = new ArrayList<>();
      if (!recordListChange(
          field, origToRefs, updatedToRefs, added, deleted, entityReferenceMatch)) {
        return; // No changes between original and updated.
      }

      // Batch delete removed relationships
      if (!deleted.isEmpty()) {
        // Group by entity type for bulk removal
        Map<String, List<EntityReference>> deletedByType =
            deleted.stream().collect(Collectors.groupingBy(EntityReference::getType));

        for (Map.Entry<String, List<EntityReference>> entry : deletedByType.entrySet()) {
          List<UUID> typeIds =
              entry.getValue().stream().map(EntityReference::getId).collect(Collectors.toList());
          daoCollection
              .relationshipDAO()
              .bulkRemoveToRelationship(
                  fromId, typeIds, fromEntityType, entry.getKey(), relationshipType.ordinal());
          if (bidirectional) {
            daoCollection
                .relationshipDAO()
                .bulkRemoveFromRelationship(
                    typeIds, fromId, entry.getKey(), fromEntityType, relationshipType.ordinal());
          }
        }
        RdfUpdater.removeRelationships(
            edgesOf(fromEntityType, fromId, relationshipType, deleted, bidirectional));
      }

      // Batch add new relationships
      if (!added.isEmpty()) {
        if (bidirectional) {
          // For bidirectional relationships, apply the optimization where smaller UUID is always
          // fromId
          List<CollectionDAO.EntityRelationshipObject> optimizedRelationships = new ArrayList<>();
          for (EntityReference ref : added) {
            UUID id1 = fromId;
            UUID id2 = ref.getId();
            String entity1 = fromEntityType;
            String entity2 = ref.getType();

            // Ensure smaller UUID is always fromId for bidirectional relationships
            if (id1.compareTo(id2) > 0) {
              // Swap the IDs and entities
              UUID tempId = id1;
              id1 = id2;
              id2 = tempId;
              String tempEntity = entity1;
              entity1 = entity2;
              entity2 = tempEntity;
            }

            optimizedRelationships.add(
                CollectionDAO.EntityRelationshipObject.builder()
                    .fromId(id1.toString())
                    .toId(id2.toString())
                    .fromEntity(entity1)
                    .toEntity(entity2)
                    .relation(relationshipType.ordinal())
                    .build());
          }
          bulkInsertRelationships(optimizedRelationships);
        } else {
          // For non-bidirectional relationships, just create forward relationships
          List<UUID> addedIds =
              added.stream().map(EntityReference::getId).collect(Collectors.toList());
          daoCollection
              .relationshipDAO()
              .bulkInsertToRelationship(
                  fromId, addedIds, fromEntityType, toEntityType, relationshipType.ordinal());
        }
        RdfUpdater.addRelationships(
            edgesOf(fromEntityType, fromId, relationshipType, added, bidirectional));
      }
      sortEntityReferencesForDeterminism(updatedToRefs);
      sortEntityReferencesForDeterminism(origToRefs);
    }

    /** A bidirectional row is projected in both directions, as addRelationship writes it. */
    private static List<EntityRelationship> edgesOf(
        String fromEntityType,
        UUID fromId,
        Relationship relationshipType,
        List<EntityReference> toRefs,
        boolean bidirectional) {
      final List<EntityRelationship> edges = new ArrayList<>();
      for (EntityReference toRef : toRefs) {
        edges.add(
            relationshipEdge(
                fromId, fromEntityType, toRef.getId(), toRef.getType(), relationshipType));
        if (bidirectional) {
          edges.add(
              relationshipEdge(
                  toRef.getId(), toRef.getType(), fromId, fromEntityType, relationshipType));
        }
      }
      return edges;
    }

    public final void updateToRelationship(
        String field,
        String fromEntityType,
        UUID fromId,
        Relationship relationshipType,
        String toEntityType,
        EntityReference origToRef,
        EntityReference updatedToRef,
        boolean bidirectional) {
      if (!recordChange(field, origToRef, updatedToRef, true, entityReferenceMatch)) {
        return; // No changes between original and updated.
      }
      // Remove relationships from original
      deleteFrom(fromId, fromEntityType, relationshipType, toEntityType);
      if (bidirectional) {
        deleteTo(fromId, fromEntityType, relationshipType, toEntityType);
      }
      // Add relationships from updated
      if (updatedToRef != null) {
        addRelationship(
            fromId,
            updatedToRef.getId(),
            fromEntityType,
            toEntityType,
            relationshipType,
            bidirectional);
      }
    }

    /**
     * Remove `fromEntityType:origFromRefs` -- `relationType` ---> `toEntityType:toId` Add
     * `fromEntityType:updatedFromRefs` -- `relationType` ---> `toEntityType:toId` and record it as change for entity
     * field `field`.
     */
    public final void updateFromRelationships(
        String field,
        String fromEntityType,
        List<EntityReference> originFromRefs,
        List<EntityReference> updatedFromRefs,
        Relationship relationshipType,
        String toEntityType,
        UUID toId) {
      List<EntityReference> added = new ArrayList<>();
      List<EntityReference> deleted = new ArrayList<>();
      if (!recordListChange(
          field, originFromRefs, updatedFromRefs, added, deleted, entityReferenceMatch)) {
        return; // No changes between original and updated.
      }
      // Batch delete removed relationships
      if (!deleted.isEmpty()) {
        // Group by entity type for bulk removal
        Map<String, List<EntityReference>> deletedByType =
            deleted.stream().collect(Collectors.groupingBy(EntityReference::getType));

        for (Map.Entry<String, List<EntityReference>> entry : deletedByType.entrySet()) {
          List<UUID> typeIds =
              entry.getValue().stream().map(EntityReference::getId).collect(Collectors.toList());
          daoCollection
              .relationshipDAO()
              .bulkRemoveFromRelationship(
                  typeIds, toId, entry.getKey(), toEntityType, relationshipType.ordinal());
        }
      }

      // Batch add new relationships
      if (!added.isEmpty()) {
        // Use bulkInsertTo for true batch operation
        List<CollectionDAO.EntityRelationshipObject> relationships =
            added.stream()
                .map(
                    ref ->
                        CollectionDAO.EntityRelationshipObject.builder()
                            .fromId(ref.getId().toString())
                            .toId(toId.toString())
                            .fromEntity(ref.getType())
                            .toEntity(toEntityType)
                            .relation(relationshipType.ordinal())
                            .build())
                .collect(Collectors.toList());

        bulkInsertRelationships(relationships);
      }
      sortEntityReferencesForDeterminism(updatedFromRefs);
      sortEntityReferencesForDeterminism(originFromRefs);
    }

    private void sortEntityReferencesForDeterminism(List<EntityReference> refs) {
      if (nullOrEmpty(refs) || refs.size() < 2) {
        return;
      }
      List<EntityReference> sorted = new ArrayList<>(refs);
      sorted.sort(
          Comparator.comparing(EntityReference::getName, Comparator.nullsLast(String::compareTo))
              .thenComparing(EntityReference::getType, Comparator.nullsLast(String::compareTo))
              .thenComparing(EntityReference::getId, Comparator.nullsLast(UUID::compareTo)));
      try {
        refs.clear();
        refs.addAll(sorted);
      } catch (UnsupportedOperationException ignored) {
        // Lists loaded from ReadBundle are immutable snapshots (List.copyOf). Preserve the
        // sorted copy locally without mutating the immutable source list.
      }
    }

    public final void updateFromRelationship(
        String field,
        String fromEntityType,
        EntityReference originFromRef,
        EntityReference updatedFromRef,
        Relationship relationshipType,
        String toEntityType,
        UUID toId) {
      if (!recordChange(field, originFromRef, updatedFromRef, true, entityReferenceMatch)) {
        return; // No changes between original and updated.
      }
      // Remove relationships from original
      deleteTo(toId, toEntityType, relationshipType, fromEntityType);

      // Add relationships from updated
      if (updatedFromRef != null) {
        addRelationship(
            updatedFromRef.getId(), toId, fromEntityType, toEntityType, relationshipType);
      }
    }

    public final void storeUpdate() {
      try (var ignored = phase("storeUpdateVersioning")) {
        this.versionChanged = updateVersion(original.getVersion());
      }
      LOG.info(
          "storeUpdate: versionChanged={}, entityChanged={}, entityType={}, id={}",
          this.versionChanged,
          entityChanged,
          entityType,
          updated.getId());

      if (this.versionChanged) { // Update changed the entity version
        try (var ignored = phase("storeUpdateHistory")) {
          storeEntityHistory(); // Store old version for listing previous versions of the entity
        }
        try (var ignored = phase("storeUpdateCurrent")) {
          storeNewVersion(); // Store the update version of the entity
        }
      } else if (entityChanged) {
        keepCurrentVersionAttribution();
        try (var ignored = phase("storeUpdateCurrent")) {
          storeNewVersion();
        }
      } else { // Update did not change the entity version
        LOG.info("No version change and entityChanged=false, checking previous");
        updated.setChangeDescription(original.getChangeDescription());
        updated.setUpdatedBy(original.getUpdatedBy());
        updated.setImpersonatedBy(original.getImpersonatedBy());
        updated.setUpdatedAt(original.getUpdatedAt());
        // Remove entity history recorded when going from previous -> original (and now back to
        // previous)
        if (previous != null && previous.getVersion().equals(updated.getVersion())) {
          revertToPreviousVersion();
        }
      }
      repointTasksAndWorkflowInstancesIfFqnChanged();
    }

    /**
     * {@code originalFqn} is the FQN the entity had when this request started, which is what its
     * tasks and workflow instances still point at; {@code original} may already be the rebased
     * pre-session version by now. Nothing moves unless the update was stored: a dropped rename
     * leaves the FQN in the database unchanged.
     */
    private void repointTasksAndWorkflowInstancesIfFqnChanged() {
      String newFqn = updated.getFullyQualifiedName();
      if (entityStored && originalFqn != null && newFqn != null && !originalFqn.equals(newFqn)) {
        repointTasksAndWorkflowInstancesForFqnChange(originalFqn, newFqn);
      }
    }

    /**
     * Deletes the history row before rewriting the entity row. A version bump inserts that row and
     * then rewrites the entity row, so taking the two in the opposite order here deadlocked the same
     * user's overlapping updates of one entity.
     */
    private void revertToPreviousVersion() {
      try (var ignored = phase("storeUpdateHistoryCleanup")) {
        removeEntityHistory(updated.getVersion());
      }
      try (var ignored = phase("storeUpdateCurrent")) {
        storeNewVersion();
      }
    }

    public final void storeUpdateWithOptimisticLocking() {
      // During session consolidation, we need to bypass version checking
      // because we're intentionally reverting to a previous version
      boolean isConsolidating =
          previous != null
              && changeDescription != null
              && changeDescription.getPreviousVersion() != null
              && changeDescription.getPreviousVersion().equals(previous.getVersion());

      try (var ignored = phase("storeUpdateVersioning")) {
        this.versionChanged = updateVersion(original.getVersion());
      }

      if (this.versionChanged) { // Update changed the entity version
        try (var ignored = phase("storeUpdateHistory")) {
          storeEntityHistory(); // Store old version for listing previous versions of the entity
        }
        if (isConsolidating) {
          // During consolidation, use regular store without version check
          try (var ignored = phase("storeUpdateCurrent")) {
            storeNewVersion();
          }
        } else {
          try (var ignored = phase("storeUpdateCurrentOptimistic")) {
            storeNewVersionWithOptimisticLocking(); // Store with version check
          }
        }
      } else if (entityChanged) {
        keepCurrentVersionAttribution();
        if (isConsolidating) {
          try (var ignored = phase("storeUpdateCurrent")) {
            storeNewVersion();
          }
        } else {
          try (var ignored = phase("storeUpdateCurrentOptimistic")) {
            storeNewVersionWithOptimisticLocking();
          }
        }
      } else { // Update did not change the entity version
        updated.setChangeDescription(original.getChangeDescription());
        updated.setUpdatedBy(original.getUpdatedBy());
        updated.setImpersonatedBy(original.getImpersonatedBy());
        updated.setUpdatedAt(original.getUpdatedAt());
        // Remove entity history recorded when going from previous -> original (and now back to
        // previous)
        if (previous != null && previous.getVersion().equals(updated.getVersion())) {
          revertToPreviousVersion();
        }
      }
      repointTasksAndWorkflowInstancesIfFqnChanged();
    }

    private void storeEntityHistory() {
      storeVersions(List.of(original));
    }

    private void removeEntityHistory(Double version) {
      String extensionName = EntityUtil.getVersionExtension(entityType, version);
      daoCollection.entityExtensionDAO().delete(original.getId(), extensionName);
    }

    private void storeNewVersion() {
      LOG.debug(
          "storeNewVersion called for entity: {} {}, changeDescription={}",
          entityType,
          updated.getId(),
          updated.getChangeDescription());
      EntityRepository.this.storeEntity(updated, true);
      entityStored = true;
    }

    private void storeNewVersionWithOptimisticLocking() {
      // Pass the original version to enable optimistic locking
      // This ensures no other process has modified the entity between read and write
      EntityRepository.this.storeEntityWithVersion(
          updated, true, original.getVersion(), original.getUpdatedAt());
      entityStored = true;
    }

    private void invalidateRequestCacheAfterStore() {
      final String fqn = updated.getFullyQualifiedName();
      RequestEntityCache.invalidate(entityType, updated.getId(), fqn);
      if (originalFqn != null && !originalFqn.equals(fqn)) {
        RequestEntityCache.invalidate(entityType, null, originalFqn);
      }
    }

    /**
     * Cache eviction. MUST run post-commit on the request thread (not inside the flush transaction
     * and not async): {@code GET /entity/{id}} and {@code /name/{fqn}} read the entity cache, so
     * evicting before the response returns is what preserves read-your-write. The next read misses
     * and loads the committed row. It is a sub-millisecond-to-low-ms set of Redis ops and degrades to
     * a near-instant no-op via the circuit breaker when Redis is down. It is therefore called from
     * {@link #flushUpdate} after the transaction commits, never from inside {@code storeNewVersion}
     * where a pooled DB connection is still held.
     *
     * <p>Writers only evict; only readers load entities into the cache, from the database and under
     * the write-epoch guard. Concurrent writers commit in one order and can finish this post-commit
     * work in the other, so a writer that also stored its own copy could leave the cache on an older
     * committed version whenever it finished last. Neither the version nor {@code updatedAt} can
     * order those copies: a same-session revert moves both back. Evictions commute, so the order in
     * which writers finish no longer matters.
     */
    @VisibleForTesting
    void invalidateCachesAfterStore() {
      UUID id = updated.getId();
      String fqn = updated.getFullyQualifiedName();

      // Bump the write-epoch BEFORE invalidating so any in-flight loader sees the new epoch
      // when it does its end-of-load check. Pair with the loader-side race guard in
      // EntityLoaderWithId / EntityLoaderWithName. Cheap (per-entity AtomicLong increment).
      bumpWriteEpochs(id, fqn);

      // Drop the Redis entries so the next read misses, goes to the DB, and loads the committed
      // row. A stale base hash field would otherwise serve old values, including old owners and
      // domains consumed by downstream inheritance.
      var cachedEntityDao = CacheBundle.getCachedEntityDao();
      if (cachedEntityDao != null) {
        cachedEntityDao.invalidateBase(entityType, id);
        if (fqn != null) {
          cachedEntityDao.invalidateByName(entityType, fqn);
        }
        if (originalFqn != null && !originalFqn.equals(fqn)) {
          cachedEntityDao.invalidateByName(entityType, originalFqn);
        }
      }

      var cachedRelationshipDao = CacheBundle.getCachedRelationshipDao();
      if (cachedRelationshipDao != null) {
        cachedRelationshipDao.invalidateOwners(entityType, id);
        cachedRelationshipDao.invalidateDomains(entityType, id);
        // Children of this entity cache its reference under "who contains me" - drop on write so
        // inherited chains (e.g. table inherits owner from database) re-resolve via fresh lookup.
        cachedRelationshipDao.invalidateContainer(entityType, id);
      }

      var cachedReadBundle = CacheBundle.getCachedReadBundle();
      if (cachedReadBundle != null) {
        cachedReadBundle.invalidate(entityType, id);
      }
      var cachedLineage = CacheBundle.getCachedLineage();
      if (cachedLineage != null) {
        cachedLineage.invalidate(id);
      }

      // Evict L1 only once Redis has dropped the old JSON. Evicting it first let a concurrent
      // read, in the gap before the Redis delete above, reload the pre-commit copy from Redis
      // into L1, where it outlived this write until EntityCacheRepair ran. A read that fetched
      // that copy before the delete can still put it after this eviction, and it took its epoch
      // after the first bump, so bump again: its re-check after the put then drops the copy.
      bumpWriteEpochs(id, fqn);
      CACHE_WITH_ID.invalidate(new ImmutablePair<>(entityType, id));
      CACHE_WITH_NAME.invalidate(cacheNameKey(entityType, fqn));
      // A rename leaves the old FQN pointing at the now-stale entity; drop that key too so
      // getByName(oldFqn) misses and falls through to a 404 from DB.
      if (originalFqn != null && !originalFqn.equals(fqn)) {
        CACHE_WITH_NAME.invalidate(cacheNameKey(entityType, originalFqn));
      }
      invalidateRequestCacheAfterStore();
      deferCacheBundleInvalidation(entityType, id, fqn);
      if (originalFqn != null && !originalFqn.equals(fqn)) {
        deferCacheBundleInvalidation(entityType, id, originalFqn);
      }

      EntityCacheRepair.scheduleRepair(entityType, id, fqn, originalFqn);

      var pubsub = CacheBundle.getCacheInvalidationPubSub();
      if (pubsub != null) {
        pubsub.publish(entityType, id, fqn, "update");
        if (originalFqn != null && !originalFqn.equals(fqn)) {
          pubsub.publish(entityType, id, originalFqn, "rename-old");
        }
      }
    }

    private void bumpWriteEpochs(UUID id, String fqn) {
      bumpWriteEpoch(entityType, id, fqn);
      if (originalFqn != null && !originalFqn.equals(fqn)) {
        bumpWriteEpoch(entityType, null, originalFqn);
      }
    }

    public final boolean updatedByBot() {
      return Boolean.TRUE.equals(updatingUser.getIsBot());
    }

    /**
     * Whether the bot performing this update is denied {@code operation} by policy. A PUT or bulk
     * update authorizes with the coarse EDIT_ALL operation, which does not intersect a field-level
     * deny (e.g. DisplayName-Deny on the ingestion bot), so callers re-apply the field-level check
     * here. Returns false for users the policy does not explicitly deny (including the SCIM bot).
     */
    private boolean updatingBotDeniedOperation(MetadataOperation operation) {
      boolean denied = false;
      if (updatingUser != null) {
        SubjectContext subjectContext = SubjectContext.getSubjectContext(updatingUser.getName());
        ResourcePermission permission = PolicyEvaluator.getPermission(subjectContext, entityType);
        denied =
            permission.getPermissions().stream()
                .anyMatch(
                    p ->
                        operation.equals(p.getOperation())
                            && Permission.Access.DENY.equals(p.getAccess()));
      }
      return denied;
    }

    @VisibleForTesting
    public static void setSessionTimeout(long timeout) {
      sessionTimeoutMillis = timeout;
    }

    @VisibleForTesting
    public static long getSessionTimeout() {
      return sessionTimeoutMillis;
    }

    protected boolean consolidateChanges(T original, T updated, Operation operation) {
      // Skip consolidation if optimistic locking is being used
      if (useOptimisticLocking) {
        return false;
      }

      // Skip consolidation if the name is being changed in this update.
      // Renaming updates FQN and related entity references (assets, relationships).
      // Consolidation would revert to a previous version with the old name/FQN,
      // causing inconsistencies with already-updated references.
      if (!original.getName().equals(updated.getName())) {
        LOG.debug("Skipping consolidation for {} - name change detected", original.getId());
        return false;
      }

      // Skip consolidation if a previous session update changed the FQN. The previous version
      // would have the stale FQN, and reverting to it would strand already-repointed references.
      if (wasRenamedInSession(original)) {
        LOG.debug(
            "Skipping consolidation for {} - entity FQN changed in session", original.getId());
        return false;
      }

      ChangeDescription changeDescription = original.getChangeDescription();
      if (changeDescription == null || changeDescription.getPreviousVersion() == null) {
        LOG.debug(
            "Skipping consolidation for {} - missing previous change version", original.getId());
        return false;
      }

      // If user is the same and the new update is with in the user session timeout
      return original.getVersion() > 0.1 // First update on an entity that
          && operation == Operation.PATCH
          && !Boolean.TRUE.equals(original.getDeleted()) // Entity is not soft deleted
          && !operation.isDelete() // Operation must be an update
          && isSameActor(original, updated)
          && updated.getUpdatedAt() - original.getUpdatedAt()
              <= sessionTimeoutMillis // With in session timeout
          && diffChangeSource();
      // changes to children
    }

    /**
     * A user's own edits and the edits a bot makes on their behalf stay separate versions, so the
     * version history keeps naming the bot behind each change instead of only the last writer.
     */
    private boolean isSameActor(T original, T updated) {
      return original.getUpdatedBy().equals(updated.getUpdatedBy())
          && Objects.equals(original.getImpersonatedBy(), updated.getImpersonatedBy());
    }

    private boolean wasRenamedInSession(T original) {
      return hasFqnAffectingChange(original.getChangeDescription())
          || hasFqnAffectingChange(original.getIncrementalChangeDescription());
    }

    private boolean hasFqnAffectingChange(ChangeDescription changeDescription) {
      boolean affected = false;
      if (changeDescription != null) {
        affected =
            Stream.of(
                    listOrEmpty(changeDescription.getFieldsAdded()),
                    listOrEmpty(changeDescription.getFieldsUpdated()),
                    listOrEmpty(changeDescription.getFieldsDeleted()))
                .flatMap(List::stream)
                .anyMatch(
                    fieldChange ->
                        "name".equals(fieldChange.getName())
                            || MOVE_FIELDS
                                .getOrDefault(entityType, Set.of())
                                .contains(fieldChange.getName()));
      }
      return affected;
    }

    /**
     * Check if the change source is different from the latest change source in the entity.
     * Will return true if the latest change source is different from the current change source or
     * if the latest change source is not present in the entity (effectively ignoring the change source in this case).
     */
    private boolean diffChangeSource() {
      return Optional.ofNullable(original.getChangeDescription())
          .map(ChangeDescription::getChangeSummary)
          .map(ChangeSummaryMap::getAdditionalProperties)
          .map(this::latestChangeSource)
          .map(latestChangeSource -> !Objects.equals(latestChangeSource, changeSource))
          .orElse(true);
    }

    private ChangeSource latestChangeSource(Map<String, ChangeSummary> changeSummary) {
      return Optional.ofNullable(changeSummary)
          .flatMap(
              summary ->
                  summary.values().stream()
                      .map(c -> Pair.of(c.getChangeSource(), c.getChangedAt()))
                      .reduce((p1, p2) -> p1.getRight() > p2.getRight() ? p1 : p2)
                      .map(Pair::getLeft))
          .orElse(null);
    }

    protected T getPreviousVersion(T original) {
      String extensionName =
          EntityUtil.getVersionExtension(
              entityType, original.getChangeDescription().getPreviousVersion());
      String json =
          daoCollection.entityExtensionDAO().getExtension(original.getId(), extensionName);

      // IMPORTANT: Do NOT call setFieldsInternal here!
      // The JSON already contains the correct historical state of all fields including experts.
      // Calling setFieldsInternal would fetch current relationships from DB which is wrong.
      // The version history JSON is a complete snapshot of the entity at that point in time.
      return JsonUtils.readValue(withHiddenFieldsOf(original, json), entityClass);
    }
  }

  /**
   * Handle column-specific updates for entities such as Tables, Containers' dataModel or Dashboard Model Entities.
   */
  abstract class ColumnEntityUpdater extends EntityUpdater {

    protected ColumnEntityUpdater(T original, T updated, Operation operation) {
      super(original, updated, operation, null);
    }

    protected ColumnEntityUpdater(
        T original, T updated, Operation operation, ChangeSource changeSource) {
      super(original, updated, operation, changeSource);
    }

    public void updateColumns(
        String fieldName,
        List<Column> origColumns,
        List<Column> updatedColumns,
        BiPredicate<Column, Column> columnMatch) {
      ColumnLineageChanges lineageChanges = new ColumnLineageChanges();
      updateColumns(fieldName, origColumns, updatedColumns, columnMatch, lineageChanges);
      handleColumnLineageUpdates(
          lineageChanges.deletedColumnFqns(), lineageChanges.renamedColumnFqns());
    }

    private void updateColumns(
        String fieldName,
        List<Column> origColumns,
        List<Column> updatedColumns,
        BiPredicate<Column, Column> columnMatch,
        ColumnLineageChanges lineageChanges) {
      origColumns = listOrEmpty(origColumns);
      updatedColumns = listOrEmpty(updatedColumns);
      UUID entityId = updated.getId();
      List<Column> deletedColumns = new ArrayList<>();
      List<Column> addedColumns = new ArrayList<>();
      HashMap<String, String> originalUpdatedColumnFqns = new HashMap<>();
      final BiPredicate<Column, Column> siblingColumnMatch =
          ColumnUtil.disambiguateColumnMatch(origColumns, updatedColumns, columnMatch);
      recordListChange(
          fieldName, origColumns, updatedColumns, addedColumns, deletedColumns, siblingColumnMatch);
      // carry forward tags and description if deletedColumns matches added column
      Map<String, Column> addedColumnMap =
          addedColumns.stream().collect(Collectors.toMap(Column::getName, Function.identity()));

      for (Column deleted : deletedColumns) {
        if (addedColumnMap.containsKey(deleted.getName())) {
          Column addedColumn = addedColumnMap.get(deleted.getName());
          if (nullOrEmpty(addedColumn.getDescription())) {
            addedColumn.setDescription(deleted.getDescription());
          }
          // Carry the tags forward only when the re-added column has none of its own and the
          // deleted one actually had some. A column is re-added rather than updated whenever its
          // dataType changes (see EntityUtil.columnMatch), and the deleteTagsByTarget below would
          // otherwise drop user-applied tags from a column that still exists under the same FQN.
          if (nullOrEmpty(addedColumn.getTags()) && !nullOrEmpty(deleted.getTags())) {
            addedColumn.setTags(deleted.getTags());
          }
        }
      }

      // Delete tags related to deleted columns
      deletedColumns.forEach(
          deleted -> {
            daoCollection
                .tagUsageDAO()
                .deleteFieldTags(
                    deleted.getFullyQualifiedName(), addedColumnMap.containsKey(deleted.getName()));
            deleteColumnTreeExtensions(entityId, deleted);
          });

      // Add tags related to newly added columns
      for (Column added : addedColumns) {
        applyTagsAddInFlush(
            listOrEmpty(added.getTags()).stream()
                .map(tag -> tag.withAppliedBy(updatingUser.getName()))
                .toList(),
            added.getFullyQualifiedName());
      }
      // Added columns are skipped by the existing-column loop below.
      storeColumnExtensions(entityId, addedColumns);

      // Carry forward the user generated metadata from existing columns to new columns
      for (Column updated : updatedColumns) {
        Column stored =
            origColumns.stream()
                .filter(c -> siblingColumnMatch.test(c, updated))
                .findAny()
                .orElse(null);
        if (stored == null) { // New column added
          continue;
        }
        // Store Original and Updated Column Map. Objects.equals because a column persisted before
        // its repository set column FQNs on the write path carries a null one, and re-ingesting
        // that row would otherwise NPE here. The update repopulates the FQN, so rows written by
        // an older version repair themselves on the next run.
        //
        // A null stored FQN is not a rename: this map is a from -> to for rewriting lineage edges
        // that already exist, and a column being given an FQN for the first time has no prior edge
        // to rewrite. Skipping it also keeps a null key out of the map handed to
        // handleColumnLineageUpdates.
        if (stored.getFullyQualifiedName() != null
            && !Objects.equals(stored.getFullyQualifiedName(), updated.getFullyQualifiedName())) {
          originalUpdatedColumnFqns.putIfAbsent(
              stored.getFullyQualifiedName(), updated.getFullyQualifiedName());
        }

        String columnPrefix = EntityFieldPath.childKey(fieldName, updated.getName());
        updateColumnDescription(columnPrefix, stored, updated);
        updateColumnDisplayName(columnPrefix, stored, updated);
        updateColumnDataLength(columnPrefix, stored, updated);
        updateColumnPrecision(columnPrefix, stored, updated);
        updateColumnScale(columnPrefix, stored, updated);
        updated.setTags(
            updateTags(
                stored.getFullyQualifiedName(),
                EntityUtil.getFieldName(columnPrefix, FIELD_TAGS),
                stored.getTags(),
                updated.getTags()));
        updateColumnConstraint(columnPrefix, stored, updated);
        updateColumnExtension(entityId, columnPrefix, stored, updated);

        if (updated.getChildren() != null && stored.getChildren() != null) {
          updateColumns(
              columnPrefix,
              stored.getChildren(),
              updated.getChildren(),
              columnMatch,
              lineageChanges);
        }
      }

      majorVersionChange = majorVersionChange || !deletedColumns.isEmpty();
      lineageChanges.include(deletedColumns, originalUpdatedColumnFqns);
    }

    protected void handleColumnLineageUpdates(
        List<String> deletedColumns, HashMap<String, String> originalUpdatedColumnFqnMap) {
      // NO-OP – to be overridden by entity-specific updaters when needed.
    }

    /**
     * Whether column custom-property (extension) changes are recorded as FieldChanges. Only
     * entities that hydrate column extension on read and register a column custom-property type
     * (Table via {@code tableColumn}, DashboardDataModel via {@code dashboardDataModelColumn},
     * Topic schema fields via {@code topicField}) override this to {@code true}. For the rest the
     * read path never loads the baseline, so recording would emit a spurious change on every
     * update; they keep the persist-only behavior.
     */
    protected boolean supportsColumnExtension() {
      return false;
    }

    protected final void updateColumnExtension(
        UUID entityId,
        String columnPrefix,
        ExtensibleFieldInterface origColumn,
        ExtensibleFieldInterface updatedColumn) {
      if (!supportsColumnExtension()) {
        if (!Objects.equals(origColumn.getExtension(), updatedColumn.getExtension())) {
          storeColumnExtension(entityId, updatedColumn);
        }
        return;
      }
      // A PUT never removes an existing column custom property (mirrors entity-level
      // updateExtension): a connector re-ingesting the table omits the field, and that absence
      // must not be read as a deletion.
      if (operation == Operation.PUT
          && updatedColumn.getExtension() == null
          && origColumn.getExtension() != null) {
        updatedColumn.setExtension(origColumn.getExtension());
      } else if (operation == Operation.PUT) {
        keepOmittedReferences(origColumn, updatedColumn);
      }
      boolean changed =
          recordChange(
              EntityUtil.getFieldName(columnPrefix, FIELD_EXTENSION),
              origColumn.getExtension(),
              updatedColumn.getExtension(),
              true);
      if (changed) {
        if (updatedColumn.getExtension() == null) {
          deleteColumnExtension(entityId, updatedColumn.getFullyQualifiedName());
        } else {
          storeColumnExtension(entityId, updatedColumn);
        }
      }
    }

    /**
     * Reads without {@code extension} serve a column's other values but not its references, so a
     * client that PUTs such a read back omits them; like a missing extension, that is not a delete.
     */
    private void keepOmittedReferences(
        ExtensibleFieldInterface origColumn, ExtensibleFieldInterface updatedColumn) {
      ObjectNode original = columnExtensionFields(origColumn);
      ObjectNode updatedValues = columnExtensionFields(updatedColumn);
      ObjectNode references =
          CustomPropertyReferences.extractReferences(original, columnReferenceTyped());
      references
          .fieldNames()
          .forEachRemaining(name -> updatedValues.putIfAbsent(name, references.get(name)));
      if (!references.isEmpty()) {
        updatedColumn.setExtension(JsonUtils.treeToValue(updatedValues, Object.class));
      }
    }

    private static final class ColumnLineageChanges {
      private final Set<String> deletedColumnFqns = new LinkedHashSet<>();
      private final HashMap<String, String> renamedColumnFqns = new HashMap<>();

      private void include(
          List<Column> deletedColumns, HashMap<String, String> originalUpdatedColumnFqns) {
        deletedColumns.stream()
            .map(Column::getFullyQualifiedName)
            .filter(Objects::nonNull)
            .forEach(deletedColumnFqns::add);
        renamedColumnFqns.putAll(originalUpdatedColumnFqns);
      }

      private List<String> deletedColumnFqns() {
        return List.copyOf(deletedColumnFqns);
      }

      private HashMap<String, String> renamedColumnFqns() {
        return new HashMap<>(renamedColumnFqns);
      }
    }

    private void updateColumnDescription(
        String fieldPrefix, Column origColumn, Column updatedColumn) {
      if (keepsStoredDescription(origColumn.getDescription(), updatedColumn.getDescription())) {
        updatedColumn.setDescription(origColumn.getDescription());
        return;
      }
      recordChange(
          EntityUtil.getFieldName(fieldPrefix, FIELD_DESCRIPTION),
          origColumn.getDescription(),
          updatedColumn.getDescription());
    }

    private void updateColumnDisplayName(
        String fieldPrefix, Column origColumn, Column updatedColumn) {
      if (operation.isPut() && !nullOrEmpty(origColumn.getDisplayName()) && updatedByBot()) {
        updatedColumn.setDisplayName(origColumn.getDisplayName());
        return;
      }
      recordChange(
          EntityUtil.getFieldName(fieldPrefix, FIELD_DISPLAY_NAME),
          origColumn.getDisplayName(),
          updatedColumn.getDisplayName());
    }

    private void updateColumnConstraint(
        String fieldPrefix, Column origColumn, Column updatedColumn) {
      recordChange(
          EntityUtil.getFieldName(fieldPrefix, "constraint"),
          origColumn.getConstraint(),
          updatedColumn.getConstraint());
    }

    protected void updateColumnDataLength(
        String fieldPrefix, Column origColumn, Column updatedColumn) {
      String columnField = EntityUtil.getFieldName(fieldPrefix, "dataLength");
      boolean updated =
          recordChange(columnField, origColumn.getDataLength(), updatedColumn.getDataLength());

      if (updated) {
        Integer origDataLength = origColumn.getDataLength();
        Integer updatedDataLength = updatedColumn.getDataLength();

        if (origDataLength == null
            || (updatedDataLength != null && updatedDataLength < origDataLength)) {
          majorVersionChange = true;
        }
      }
    }

    private void updateColumnPrecision(
        String fieldPrefix, Column origColumn, Column updatedColumn) {
      String columnField = EntityUtil.getFieldName(fieldPrefix, "precision");
      boolean updated =
          recordChange(columnField, origColumn.getPrecision(), updatedColumn.getPrecision());
      if (origColumn.getPrecision() != null
          && updated
          && (updatedColumn.getPrecision() == null
              || updatedColumn.getPrecision() < origColumn.getPrecision())) {
        majorVersionChange = true;
      }
    }

    private void updateColumnScale(String fieldPrefix, Column origColumn, Column updatedColumn) {
      String columnField = EntityUtil.getFieldName(fieldPrefix, "scale");
      boolean updated = recordChange(columnField, origColumn.getScale(), updatedColumn.getScale());
      if (origColumn.getScale() != null
          && updated
          && (updatedColumn.getScale() == null
              || updatedColumn.getScale() < origColumn.getScale())) {
        majorVersionChange = true;
      }
    }
  }

  static class EntityLoaderWithName extends CacheLoader<Pair<String, String>, String> {
    @Override
    public @NonNull String load(@NotNull Pair<String, String> fqnPair) {
      // Race guard — epoch mismatch means a writer ran during the load; throw so Guava skips
      // caching the now-stale value and find() re-reads via the bypass path.
      long startEpoch = readEpochByName(fqnPair);
      String json = loadInternal(fqnPair, startEpoch);
      if (readEpochByName(fqnPair) != startEpoch) {
        evictExternalCache(fqnPair, json);
        throw new LoaderRaceException("Concurrent write during loadByName: " + fqnPair);
      }
      return json;
    }

    @NonNull
    private String loadInternal(@NotNull Pair<String, String> fqnPair, long startEpoch) {
      String entityType = fqnPair.getLeft();
      String fqn = fqnPair.getRight();
      EntityRepository<? extends EntityInterface<?>> repository =
          Entity.getEntityRepository(entityType);
      EntityDAO<?> dao = repository.getDao();

      // Try to load from external cache first (read-through) for cacheable entity types.
      if (isCacheableEntityType(entityType) && readEpochByName(fqnPair) == startEpoch) {
        var cachedEntityDao = CacheBundle.getCachedEntityDao();
        if (cachedEntityDao != null) {
          Optional<String> cachedJson = cachedEntityDao.getByName(entityType, fqn);
          if (cachedJson.isPresent()) {
            LOG.debug("CACHE HIT: Loading entity by name from Redis cache: {} {}", entityType, fqn);
            try {
              Class<? extends EntityInterface<?>> entityClass = repository.getEntityClass();
              EntityInterface<?> entity = JsonUtils.readValue(cachedJson.get(), entityClass);
              if (entity.getId() == null || entity.getFullyQualifiedName() == null) {
                LOG.error(
                    "CACHE ERROR: Cached entity from name lookup is invalid! Evicting. Type: {}, Name: {}",
                    entityType,
                    fqn);
                cachedEntityDao.deleteByName(entityType, fqn);
              } else if (!fqnMatches(entityType, fqn, entity.getFullyQualifiedName())) {
                LOG.debug(
                    "Stale cached name pointer (FQN mismatch), evicting and reloading from database. Type: {}, Expected: {}, Cached: {}",
                    entityType,
                    fqn,
                    entity.getFullyQualifiedName());
                cachedEntityDao.deleteByName(entityType, fqn);
              } else {
                return cachedJson.get();
              }
            } catch (Exception e) {
              LOG.warn(
                  "Failed to deserialize cached entity, evicting and falling back to database: {} {}",
                  entityType,
                  fqn,
                  e);
              try {
                cachedEntityDao.deleteByName(entityType, fqn);
              } catch (Exception evictError) {
                LOG.debug(
                    "Failed to evict bad cache entry by name: {} {}", entityType, fqn, evictError);
              }
            }
          }
          LOG.debug("CACHE MISS: Entity not in Redis cache by name: {} {}", entityType, fqn);
        }
      }

      // Load raw JSON from database. User entities store nameHash off the lowercased FQN —
      // UserDAO.findEntityByName lowercases the input. We call dao.findByName directly here
      // to stay in the JSON-only path, so mirror the same case-fold for user types.
      String lookupFqn = "user".equals(entityType) ? fqn.toLowerCase() : fqn;
      LOG.debug("Loading entity by name from database: {} {}", entityType, lookupFqn);
      String json =
          dao.findByName(
              dao.getTableName(), dao.getNameHashColumn(), lookupFqn, dao.getCondition(ALL));
      if (json == null) {
        throw new EntityNotFoundException(
            String.format("Entity not found: %s %s", entityType, fqn));
      }

      // Validate
      EntityInterface<?> entity = JsonUtils.readValue(json, repository.getEntityClass());
      if (!isValidEntityForCache(entity)) {
        LOG.error(
            "CRITICAL: Entity loaded from database by name is invalid! Type: {}, Name: {}, ID: {}",
            entityType,
            fqn,
            entity == null ? "null" : entity.getId());
        throw new IllegalStateException(
            String.format("Invalid entity from database: %s %s", entityType, fqn));
      }

      // Populate Redis on miss: write the single JSON copy by ID first, then the tiny FQN -> UUID
      // pointer so a concurrent reader following the pointer immediately sees the payload.
      if (isCacheableEntityType(entityType) && readEpochByName(fqnPair) == startEpoch) {
        var cachedEntityDao = CacheBundle.getCachedEntityDao();
        if (cachedEntityDao != null && entity.getId() != null) {
          try {
            if (cachedEntityDao.putBase(entityType, entity.getId(), json)) {
              cachedEntityDao.putByName(entityType, fqn, entity.getId());
            }
          } catch (Exception e) {
            LOG.debug("Failed to populate Redis on byName miss: {} {}", entityType, fqn, e);
          }
        }
      }

      return json;
    }

    private static boolean fqnMatches(
        final String entityType, final String requestedFqn, final String cachedFqn) {
      if (requestedFqn == null || cachedFqn == null) {
        return false;
      }
      final String normalizedRequested =
          USER.equals(entityType) ? requestedFqn.toLowerCase(Locale.ROOT) : requestedFqn;
      final String normalizedCached =
          USER.equals(entityType) ? cachedFqn.toLowerCase(Locale.ROOT) : cachedFqn;
      return FullyQualifiedName.buildHash(normalizedRequested)
          .equals(FullyQualifiedName.buildHash(normalizedCached));
    }

    private void evictExternalCache(Pair<String, String> fqnPair, String json) {
      var cachedEntityDao = CacheBundle.getCachedEntityDao();
      if (cachedEntityDao == null) {
        return;
      }
      cachedEntityDao.deleteByName(fqnPair.getLeft(), fqnPair.getRight());
      try {
        EntityRepository<? extends EntityInterface<?>> repository =
            Entity.getEntityRepository(fqnPair.getLeft());
        EntityInterface<?> entity = JsonUtils.readValue(json, repository.getEntityClass());
        if (entity.getId() != null) {
          cachedEntityDao.deleteBase(fqnPair.getLeft(), entity.getId());
        }
      } catch (Exception e) {
        LOG.debug("Failed to evict raced cache entry by id for {}", fqnPair, e);
      }
    }
  }

  static class EntityLoaderWithId extends CacheLoader<Pair<String, UUID>, String> {
    @Override
    public @NonNull String load(@NotNull Pair<String, UUID> idPair) {
      // See EntityLoaderWithName.load for the race-guard rationale.
      long startEpoch = readEpochById(idPair);
      String json = loadInternal(idPair, startEpoch);
      if (readEpochById(idPair) != startEpoch) {
        evictExternalCache(idPair, json);
        throw new LoaderRaceException("Concurrent write during loadById: " + idPair);
      }
      return json;
    }

    private void evictExternalCache(Pair<String, UUID> idPair, String json) {
      var cachedEntityDao = CacheBundle.getCachedEntityDao();
      if (cachedEntityDao == null) {
        return;
      }
      cachedEntityDao.deleteBase(idPair.getLeft(), idPair.getRight());
      try {
        EntityRepository<? extends EntityInterface<?>> repository =
            Entity.getEntityRepository(idPair.getLeft());
        EntityInterface<?> entity = JsonUtils.readValue(json, repository.getEntityClass());
        if (entity.getFullyQualifiedName() != null) {
          cachedEntityDao.deleteByName(idPair.getLeft(), entity.getFullyQualifiedName());
        }
      } catch (Exception e) {
        LOG.debug("Failed to evict raced cache entry by name for {}", idPair, e);
      }
    }

    @NonNull
    private String loadInternal(@NotNull Pair<String, UUID> idPair, long startEpoch) {
      String entityType = idPair.getLeft();
      UUID id = idPair.getRight();
      EntityRepository<? extends EntityInterface<?>> repository =
          Entity.getEntityRepository(entityType);
      EntityDAO<?> dao = repository.getDao();

      // Try to load from external cache first (read-through) for cacheable entity types.
      if (isCacheableEntityType(entityType)) {
        var cachedEntityDao = CacheBundle.getCachedEntityDao();
        if (cachedEntityDao != null) {
          Optional<String> cachedJson = cachedEntityDao.getBase(id, entityType);
          if (cachedJson.isPresent()) {
            LOG.debug("CACHE HIT: Loading entity from Redis cache: {} {}", entityType, id);
            try {
              Class<? extends EntityInterface<?>> entityClass = repository.getEntityClass();
              EntityInterface<?> entity = JsonUtils.readValue(cachedJson.get(), entityClass);
              if (entity.getId() == null) {
                LOG.error(
                    "CACHE ERROR: Cached entity has null ID! Evicting. Type: {}, Expected ID: {}",
                    entityType,
                    id);
                cachedEntityDao.deleteBase(entityType, id);
              } else {
                return cachedJson.get();
              }
            } catch (Exception e) {
              LOG.warn(
                  "Failed to deserialize cached entity, evicting and falling back to database: {} {}",
                  entityType,
                  id,
                  e);
              try {
                cachedEntityDao.deleteBase(entityType, id);
              } catch (Exception evictError) {
                LOG.debug("Failed to evict bad cache entry: {} {}", entityType, id, evictError);
              }
            }
          }
          LOG.debug("CACHE MISS: Entity not in Redis cache: {} {}", entityType, id);
        }
      }

      // Load raw JSON from database
      LOG.debug("Loading entity from database: {} {}", entityType, id);
      String json = dao.findById(dao.getTableName(), id, dao.getCondition(ALL));
      if (json == null) {
        throw new EntityNotFoundException(String.format("Entity not found: %s %s", entityType, id));
      }

      // Validate
      EntityInterface<?> entity = JsonUtils.readValue(json, repository.getEntityClass());
      if (!isValidEntityForCache(entity)) {
        if (entity.getId() == null) {
          LOG.error(
              "CRITICAL: Entity loaded from database has null ID! Type: {}, Expected ID: {}, FQN: {}",
              entityType,
              id,
              entity.getFullyQualifiedName());
          entity.setId(id);
          json = JsonUtils.pojoToJson(entity);
        }
        entity = JsonUtils.readValue(json, repository.getEntityClass());
        if (!isValidEntityForCache(entity)) {
          LOG.error("Entity from database is invalid for caching: {} {}", entityType, id);
          throw new IllegalStateException(
              String.format("Invalid entity from database: %s %s", entityType, id));
        }
      }

      if (isCacheableEntityType(entityType) && readEpochById(idPair) == startEpoch) {
        var cachedEntityDao = CacheBundle.getCachedEntityDao();
        if (cachedEntityDao != null
            && cachedEntityDao.putBase(entityType, id, json)
            && entity.getFullyQualifiedName() != null) {
          cachedEntityDao.putByName(entityType, entity.getFullyQualifiedName(), id);
        }
      }

      return json;
    }
  }

  public static void validateColumn(List<Column> columns, String columnName) {
    validateColumn(columns, columnName, Boolean.TRUE);
  }

  public static void validateColumn(
      List<Column> columns, String columnName, Boolean caseSensitive) {
    if (columns == null) {
      throw new IllegalArgumentException("Columns list cannot be null");
    }
    if (Boolean.FALSE.equals(caseSensitive)) {
      boolean validColumn =
          columns.stream()
              .filter(Objects::nonNull)
              .anyMatch(col -> col.getName().equalsIgnoreCase(columnName));
      if (!validColumn && !columnName.equalsIgnoreCase("all")) {
        throw new IllegalArgumentException("Invalid column name " + columnName);
      }
    } else {
      boolean validColumn =
          columns.stream()
              .filter(Objects::nonNull)
              .anyMatch(col -> col.getName().equals(columnName));
      if (!validColumn && !columnName.equalsIgnoreCase("all")) {
        throw new IllegalArgumentException("Invalid column name " + columnName);
      }
    }
  }

  public static void validateColumn(Table table, String columnName) {
    validateColumn(table, columnName, Boolean.TRUE);
  }

  public static void validateColumn(Table table, String columnName, Boolean caseSensitive) {
    validateColumn(table.getColumns(), columnName, caseSensitive);
  }

  protected void fetchAndSetFields(List<T> entities, Fields fields) {
    fetchAndSetFieldsExcept(entities, fields, Collections.emptySet());
  }

  /**
   * Same as {@link #fetchAndSetFields} but skips the fetchers for {@code excludedFields}, letting
   * the caller populate those fields itself (e.g. with a filtered query). Excluded fields are
   * expected to be per-field fetchers, not relationship-bulk fields, so the batched relationship
   * fetch still runs to keep fields like {@code domains}/{@code owners} populated and to avoid N+1.
   */
  protected void fetchAndSetFieldsExcept(
      List<T> entities, Fields fields, Set<String> excludedFields) {
    Set<String> relationshipFieldsHandled = fetchAndSetRelationshipFieldsInBulk(entities, fields);
    for (Entry<String, BiConsumer<List<T>, Fields>> entry : fieldFetchers.entrySet()) {
      if (excludedFields.contains(entry.getKey())
          || relationshipFieldsHandled.contains(entry.getKey())) {
        continue;
      }
      entry.getValue().accept(entities, fields);
    }
  }

  private Set<String> fetchAndSetRelationshipFieldsInBulk(List<T> entities, Fields fields) {
    if (nullOrEmpty(entities) || fields == null) {
      return Collections.emptySet();
    }

    boolean loadOwners = supportsOwners && fields.contains(FIELD_OWNERS);
    boolean loadFollowers = supportsFollower && fields.contains(FIELD_FOLLOWERS);
    boolean loadDomains = supportsDomains && fields.contains(FIELD_DOMAINS);
    boolean loadReviewers = supportsReviewers && fields.contains(FIELD_REVIEWERS);
    boolean loadDataProducts = supportsDataProducts && fields.contains(FIELD_DATA_PRODUCTS);
    boolean loadDataContract = supportsDataContract && fields.contains(FIELD_DATA_CONTRACT);
    boolean loadVotes = supportsVotes && fields.contains(FIELD_VOTES);
    boolean loadChildren = supportsChildren && fields.contains(FIELD_CHILDREN);
    boolean loadExperts = supportsExperts && fields.contains(FIELD_EXPERTS);

    if (!loadOwners
        && !loadFollowers
        && !loadDomains
        && !loadReviewers
        && !loadDataProducts
        && !loadDataContract
        && !loadVotes
        && !loadChildren
        && !loadExperts) {
      return Collections.emptySet();
    }

    List<Integer> incomingRelations = new ArrayList<>();
    if (loadOwners) {
      incomingRelations.add(Relationship.OWNS.ordinal());
    }
    if (loadFollowers) {
      incomingRelations.add(Relationship.FOLLOWS.ordinal());
    }
    if (loadDomains || loadDataProducts) {
      incomingRelations.add(Relationship.HAS.ordinal());
    }
    if (loadReviewers) {
      incomingRelations.add(Relationship.REVIEWS.ordinal());
    }
    if (loadVotes) {
      incomingRelations.add(Relationship.VOTED.ordinal());
    }

    List<Integer> outgoingRelations = new ArrayList<>();
    if (loadChildren || loadDataContract) {
      outgoingRelations.add(Relationship.CONTAINS.ordinal());
    }
    if (loadExperts) {
      outgoingRelations.add(Relationship.EXPERT.ordinal());
    }

    List<String> entityIds = entityListToStrings(entities);
    List<CollectionDAO.EntityRelationshipObject> incomingRecords =
        incomingRelations.isEmpty()
            ? Collections.emptyList()
            : daoCollection
                .relationshipDAO()
                .findFromBatchWithRelations(entityIds, entityType, incomingRelations, ALL);
    List<CollectionDAO.EntityRelationshipObject> outgoingRecords =
        outgoingRelations.isEmpty()
            ? Collections.emptyList()
            : daoCollection
                .relationshipDAO()
                .findToBatchWithRelations(entityIds, entityType, outgoingRelations, ALL);

    Map<String, Map<UUID, EntityReference>> incomingRefsByType =
        resolveRelationshipEntityReferencesByType(incomingRecords, true, NON_DELETED);
    Map<String, Map<UUID, EntityReference>> outgoingRefsByType =
        resolveRelationshipEntityReferencesByType(outgoingRecords, false, NON_DELETED);

    Map<UUID, List<EntityReference>> ownersByEntity = loadOwners ? new HashMap<>() : null;
    Map<UUID, List<EntityReference>> followersByEntity = loadFollowers ? new HashMap<>() : null;
    Map<UUID, List<EntityReference>> domainsByEntity = loadDomains ? new HashMap<>() : null;
    Map<UUID, List<EntityReference>> reviewersByEntity = loadReviewers ? new HashMap<>() : null;
    Map<UUID, List<EntityReference>> dataProductsByEntity =
        loadDataProducts ? new HashMap<>() : null;
    Map<UUID, List<EntityReference>> upVotersByEntity = loadVotes ? new HashMap<>() : null;
    Map<UUID, List<EntityReference>> downVotersByEntity = loadVotes ? new HashMap<>() : null;
    Map<UUID, List<EntityReference>> childrenByEntity = loadChildren ? new HashMap<>() : null;
    Map<UUID, EntityReference> dataContractByEntity = loadDataContract ? new HashMap<>() : null;
    Map<UUID, List<EntityReference>> expertsByEntity = loadExperts ? new HashMap<>() : null;

    for (CollectionDAO.EntityRelationshipObject record : incomingRecords) {
      UUID entityId = UUID.fromString(record.getToId());
      UUID sourceId = UUID.fromString(record.getFromId());
      String sourceType = record.getFromEntity();
      EntityReference sourceRef = lookupRelationshipRef(incomingRefsByType, sourceType, sourceId);
      if (sourceRef == null) {
        continue;
      }

      Relationship relationship = relationshipFromOrdinal(record.getRelation());
      if (relationship == null) {
        continue;
      }
      switch (relationship) {
        case OWNS -> {
          if (loadOwners) {
            ownersByEntity.computeIfAbsent(entityId, ignored -> new ArrayList<>()).add(sourceRef);
          }
        }
        case FOLLOWS -> {
          if (loadFollowers && USER.equals(sourceType)) {
            followersByEntity
                .computeIfAbsent(entityId, ignored -> new ArrayList<>())
                .add(sourceRef);
          }
        }
        case HAS -> {
          if (loadDomains && DOMAIN.equals(sourceType)) {
            domainsByEntity.computeIfAbsent(entityId, ignored -> new ArrayList<>()).add(sourceRef);
          } else if (loadDataProducts && DATA_PRODUCT.equals(sourceType)) {
            dataProductsByEntity
                .computeIfAbsent(entityId, ignored -> new ArrayList<>())
                .add(sourceRef);
          }
        }
        case REVIEWS -> {
          if (loadReviewers) {
            reviewersByEntity
                .computeIfAbsent(entityId, ignored -> new ArrayList<>())
                .add(sourceRef);
          }
        }
        case VOTED -> {
          if (loadVotes && USER.equals(sourceType)) {
            VoteType voteType = JsonUtils.readValue(record.getJson(), VoteType.class);
            if (voteType == VoteType.VOTED_UP) {
              upVotersByEntity
                  .computeIfAbsent(entityId, ignored -> new ArrayList<>())
                  .add(sourceRef);
            } else if (voteType == VoteType.VOTED_DOWN) {
              downVotersByEntity
                  .computeIfAbsent(entityId, ignored -> new ArrayList<>())
                  .add(sourceRef);
            }
          }
        }
        default -> {
          // no-op
        }
      }
    }

    for (CollectionDAO.EntityRelationshipObject record : outgoingRecords) {
      UUID entityId = UUID.fromString(record.getFromId());
      UUID targetId = UUID.fromString(record.getToId());
      String targetType = record.getToEntity();
      EntityReference targetRef = lookupRelationshipRef(outgoingRefsByType, targetType, targetId);
      if (targetRef == null) {
        continue;
      }

      Relationship relationship = relationshipFromOrdinal(record.getRelation());
      if (relationship == null) {
        continue;
      }
      switch (relationship) {
        case CONTAINS -> {
          if (loadChildren && entityType.equals(targetType)) {
            childrenByEntity.computeIfAbsent(entityId, ignored -> new ArrayList<>()).add(targetRef);
          } else if (loadDataContract && DATA_CONTRACT.equals(targetType)) {
            dataContractByEntity.putIfAbsent(entityId, targetRef);
          }
        }
        case EXPERT -> {
          if (loadExperts && USER.equals(targetType)) {
            expertsByEntity.computeIfAbsent(entityId, ignored -> new ArrayList<>()).add(targetRef);
          }
        }
        default -> {
          // no-op
        }
      }
    }

    Set<String> handledFields = new HashSet<>();
    for (T entity : entities) {
      UUID entityId = entity.getId();
      if (loadOwners) {
        entity.setOwners(ownersByEntity.getOrDefault(entityId, Collections.emptyList()));
      }
      if (loadFollowers) {
        entity.setFollowers(followersByEntity.getOrDefault(entityId, Collections.emptyList()));
      }
      if (loadDomains) {
        entity.setDomains(domainsByEntity.getOrDefault(entityId, Collections.emptyList()));
      }
      if (loadReviewers) {
        entity.setReviewers(reviewersByEntity.getOrDefault(entityId, Collections.emptyList()));
      }
      if (loadDataProducts) {
        entity.setDataProducts(
            dataProductsByEntity.getOrDefault(entityId, Collections.emptyList()));
      }
      if (loadVotes) {
        List<EntityReference> upVoters =
            upVotersByEntity.getOrDefault(entityId, Collections.emptyList());
        List<EntityReference> downVoters =
            downVotersByEntity.getOrDefault(entityId, Collections.emptyList());
        entity.setVotes(
            new Votes()
                .withUpVotes(upVoters.size())
                .withDownVotes(downVoters.size())
                .withUpVoters(upVoters)
                .withDownVoters(downVoters));
      }
      if (loadChildren) {
        entity.setChildren(childrenByEntity.get(entityId));
      }
      if (loadDataContract) {
        entity.setDataContract(dataContractByEntity.get(entityId));
      }
      if (loadExperts) {
        entity.setExperts(expertsByEntity.getOrDefault(entityId, Collections.emptyList()));
      }
    }

    if (loadOwners) {
      handledFields.add(FIELD_OWNERS);
    }
    if (loadFollowers) {
      handledFields.add(FIELD_FOLLOWERS);
    }
    if (loadDomains) {
      handledFields.add(FIELD_DOMAINS);
    }
    if (loadReviewers) {
      handledFields.add(FIELD_REVIEWERS);
    }
    if (loadDataProducts) {
      handledFields.add(FIELD_DATA_PRODUCTS);
    }
    if (loadVotes) {
      handledFields.add(FIELD_VOTES);
    }
    if (loadChildren) {
      handledFields.add(FIELD_CHILDREN);
    }
    if (loadDataContract) {
      handledFields.add(FIELD_DATA_CONTRACT);
    }
    if (loadExperts) {
      handledFields.add(FIELD_EXPERTS);
    }
    return handledFields;
  }

  /**
   * Groups the target references of {@code records} under their source ids, keeping row order.
   * Targets are resolved with one batched lookup per entity type rather than one read per row, so
   * a page of teams owning thousands of assets costs a query per asset type. Rows whose target no
   * longer exists are dropped.
   */
  protected Map<UUID, List<EntityReference>> resolveTargetsBySource(
      List<CollectionDAO.EntityRelationshipObject> records, Include include) {
    Map<String, Map<UUID, EntityReference>> refsByType =
        resolveRelationshipEntityReferencesByType(records, false, include);
    Map<UUID, List<EntityReference>> targetsBySource = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject record : records) {
      EntityReference target =
          lookupRelationshipRef(
              refsByType, record.getToEntity(), UUID.fromString(record.getToId()));
      if (target != null) {
        targetsBySource
            .computeIfAbsent(UUID.fromString(record.getFromId()), k -> new ArrayList<>())
            .add(target);
      }
    }
    return targetsBySource;
  }

  private Map<String, Map<UUID, EntityReference>> resolveRelationshipEntityReferencesByType(
      List<CollectionDAO.EntityRelationshipObject> records, boolean fromSide, Include include) {
    if (records == null || records.isEmpty()) {
      return Collections.emptyMap();
    }

    Map<String, Set<UUID>> idsByType = new HashMap<>();
    for (CollectionDAO.EntityRelationshipObject record : records) {
      String entityTypeForRef = fromSide ? record.getFromEntity() : record.getToEntity();
      String entityId = fromSide ? record.getFromId() : record.getToId();
      if (nullOrEmpty(entityTypeForRef)
          || nullOrEmpty(entityId)
          || !Entity.hasEntityRepository(entityTypeForRef)) {
        continue;
      }
      idsByType
          .computeIfAbsent(entityTypeForRef, ignored -> new HashSet<>())
          .add(UUID.fromString(entityId));
    }

    if (idsByType.isEmpty()) {
      return Collections.emptyMap();
    }

    Map<String, Map<UUID, EntityReference>> refsByType = new HashMap<>();
    for (Entry<String, Set<UUID>> entry : idsByType.entrySet()) {
      List<EntityReference> refs =
          Entity.getEntityReferencesByIds(
              entry.getKey(), new ArrayList<>(entry.getValue()), include);
      refsByType.put(
          entry.getKey(),
          refs.stream()
              .collect(Collectors.toMap(EntityReference::getId, Function.identity(), (a, b) -> a)));
    }
    return refsByType;
  }

  private EntityReference lookupRelationshipRef(
      Map<String, Map<UUID, EntityReference>> refsByType, String entityType, UUID id) {
    if (refsByType == null || nullOrEmpty(entityType) || id == null) {
      return null;
    }
    Map<UUID, EntityReference> refs = refsByType.get(entityType);
    return refs == null ? null : refs.get(id);
  }

  private Relationship relationshipFromOrdinal(int relationOrdinal) {
    Relationship[] values = Relationship.values();
    return relationOrdinal >= 0 && relationOrdinal < values.length ? values[relationOrdinal] : null;
  }

  private void fetchAndSetOwners(List<T> entities, Fields fields) {
    if (!fields.contains(FIELD_OWNERS) || !supportsOwners) {
      return;
    }
    Map<UUID, List<EntityReference>> ownersMap = batchFetchOwners(entities);
    for (T entity : entities) {
      entity.setOwners(ownersMap.getOrDefault(entity.getId(), Collections.emptyList()));
    }
  }

  private void fetchAndSetFollowers(List<T> entities, Fields fields) {
    if (!fields.contains(FIELD_FOLLOWERS) || !supportsFollower) {
      return;
    }
    Map<UUID, List<EntityReference>> followersMap = batchFetchFollowers(entities);
    for (T entity : entities) {
      entity.setFollowers(followersMap.getOrDefault(entity.getId(), Collections.emptyList()));
    }
  }

  private void fetchAndSetTags(List<T> entities, Fields fields) {
    if (!fields.contains(FIELD_TAGS) || !supportsTags) {
      return;
    }

    List<String> entityFQNs =
        entities.stream().map(EntityInterface<?>::getFullyQualifiedName).toList();

    Map<String, List<TagLabel>> tagsMap = batchFetchTags(entityFQNs);

    // Batch fetch all derived tags in ONE query instead of N queries
    List<TagLabel> allTags =
        tagsMap.values().stream().flatMap(List::stream).collect(Collectors.toList());
    Map<String, List<TagLabel>> derivedTagsMap = TagLabelUtil.batchFetchDerivedTags(allTags);

    for (T entity : entities) {
      List<TagLabel> entityTags =
          tagsMap.getOrDefault(entity.getFullyQualifiedName(), Collections.emptyList());
      entity.setTags(TagLabelUtil.addDerivedTagsWithPreFetched(entityTags, derivedTagsMap));
    }
  }

  private void fetchAndSetDomains(List<T> entities, Fields fields) {
    if (!fields.contains(FIELD_DOMAINS) || !supportsDomains) {
      return;
    }

    Map<UUID, List<EntityReference>> domainsMap = batchFetchDomains(entities);

    for (T entity : entities) {
      entity.setDomains(domainsMap.getOrDefault(entity.getId(), Collections.emptyList()));
    }
  }

  private void fetchAndSetExtension(List<T> entities, Fields fields) {
    if (!fields.contains(FIELD_EXTENSION)
        || !supportsExtension
        || entities == null
        || entities.isEmpty()) {
      return;
    }

    Map<UUID, Object> extensionsMap = batchFetchExtensions(entities);

    for (T entity : entities) {
      Object extension = extensionsMap.get(entity.getId());
      entity.setExtension(extension);
    }
  }

  protected void fetchAndSetChildren(List<T> entities, Fields fields) {
    if (!fields.contains(FIELD_CHILDREN) || entities == null || nullOrEmpty(entities)) {
      return;
    }

    Map<UUID, List<EntityReference>> childrenMap = batchFetchChildren(entities);

    for (T entity : entities) {
      entity.setChildren(childrenMap.get(entity.getId()));
    }
  }

  private void fetchAndSetExperts(List<T> entities, Fields fields) {
    if (!fields.contains(FIELD_EXPERTS) || !supportsExperts || nullOrEmpty(entities)) {
      return;
    }

    Map<UUID, List<EntityReference>> expertsMap = batchFetchExperts(entities);

    for (T entity : entities) {
      entity.setExperts(expertsMap.getOrDefault(entity.getId(), Collections.emptyList()));
    }
  }

  private void fetchAndSetReviewers(List<T> entities, Fields fields) {
    if (!fields.contains(FIELD_REVIEWERS) || !supportsReviewers || nullOrEmpty(entities)) {
      return;
    }

    Map<UUID, List<EntityReference>> reviewersMap = batchFetchReviewers(entities);

    for (T entity : entities) {
      List<EntityReference> reviewers =
          reviewersMap.getOrDefault(entity.getId(), Collections.emptyList());
      entity.setReviewers(reviewers);
    }
  }

  private void fetchAndSetVotes(List<T> entities, Fields fields) {
    if (!fields.contains(FIELD_VOTES) || !supportsVotes || nullOrEmpty(entities)) {
      return;
    }

    Map<UUID, Votes> votesMap = batchFetchVotes(entities);

    for (T entity : entities) {
      entity.setVotes(votesMap.getOrDefault(entity.getId(), new Votes()));
    }
  }

  /**
   * Loads the policy fields a single-entity authorization loads ({@link
   * ResourceContext#authorizationFields}), inherited values included, in one batch per field. Not
   * {@link #setFieldsInBulk}: that also clears unrequested fields (e.g. a table's schemaDefinition)
   * on these same objects, which the bulk write reuses as its originals.
   */
  public void enrichEntitiesForAuth(List<T> entities) {
    if (!nullOrEmpty(entities)) {
      Fields fields = ResourceContext.authorizationFields(this);
      fetchAndSetFields(entities, fields);
      setInheritedFields(entities, fields);
    }
  }

  /**
   * Batch-loads tags onto these entities in one query, for authorization. Used by the bulk path so a
   * tag policy evaluates against tags fetched once for the whole request rather than once per entity.
   */
  public void batchLoadTags(List<T> entities) {
    Fields tagFields = getFields(FIELD_TAGS);
    fetchAndSetTags(entities, tagFields);
    // Inherited tags (from a service, database, ...) must be visible to a tag-based deny rule in
    // the
    // bulk authorization path too, just as the single-entity ResourceContext loads them.
    setInheritedFields(entities, tagFields);
  }

  private void fetchAndSetDataProducts(List<T> entities, Fields fields) {
    if (!fields.contains(FIELD_DATA_PRODUCTS) || !supportsDataProducts || nullOrEmpty(entities)) {
      return;
    }

    Map<UUID, List<EntityReference>> dataProductsMap = batchFetchDataProducts(entities);

    for (T entity : entities) {
      entity.setDataProducts(dataProductsMap.getOrDefault(entity.getId(), Collections.emptyList()));
    }
  }

  private void fetchAndSetCertification(List<T> entities, Fields fields) {
    if (!supportsCertification || nullOrEmpty(entities)) {
      return;
    }
    // A raw entity-row write can leave a stale certification copy in the row, so always overwrite
    // it: with the tag_usage value when tags or certification is requested, otherwise with null.
    Map<UUID, AssetCertification> certificationMap =
        fields.contains(FIELD_TAGS) || fields.contains(FIELD_CERTIFICATION)
            ? batchFetchCertification(entities)
            : Map.of();
    for (T entity : entities) {
      entity.setCertification(certificationMap.get(entity.getId()));
    }
  }

  private Map<UUID, List<EntityReference>> batchFetchOwners(List<T> entities) {
    var ownersMap = new HashMap<UUID, List<EntityReference>>();

    if (entities == null || entities.isEmpty()) {
      return ownersMap;
    }
    // Use Include.ALL to get all relationships including those for soft-deleted entities
    // Use the 3-parameter version to find owners of any entity type (equivalent to passing null in
    // single entity version)
    var records =
        daoCollection
            .relationshipDAO()
            .findFromBatch(entityListToStrings(entities), Relationship.OWNS.ordinal(), ALL);

    LOG.debug(
        "batchFetchOwners: Found {} owner relationships for {} entities",
        records.size(),
        entities.size());

    // Cache UUID conversions to avoid repeated parsing
    Map<String, UUID> uuidCache = new HashMap<>();

    // Group records by entity type to batch fetch entity references (with deduplication)
    var ownerIdsByType = new HashMap<String, Set<UUID>>();
    records.forEach(
        rec -> {
          var fromEntity = rec.getFromEntity();
          var fromId = uuidCache.computeIfAbsent(rec.getFromId(), UUID::fromString);
          ownerIdsByType.computeIfAbsent(fromEntity, k -> new HashSet<>()).add(fromId);
        });

    // Batch fetch entity references for each entity type
    var ownerRefsByType = new HashMap<String, Map<UUID, EntityReference>>();
    ownerIdsByType.forEach(
        (entityType, ownerIds) -> {
          var ownerRefs =
              Entity.getEntityReferencesByIds(entityType, new ArrayList<>(ownerIds), NON_DELETED);
          var refMap =
              ownerRefs.stream()
                  .collect(Collectors.toMap(EntityReference::getId, ref -> ref, (a, b) -> a));
          ownerRefsByType.put(entityType, refMap);
        });

    // Map owners to entities (reuse cached UUIDs)
    records.forEach(
        rec -> {
          var toId = uuidCache.computeIfAbsent(rec.getToId(), UUID::fromString);
          var fromId = uuidCache.get(rec.getFromId()); // Already cached
          var fromEntity = rec.getFromEntity();

          var refMap = ownerRefsByType.get(fromEntity);
          if (refMap != null) {
            var ownerRef = refMap.get(fromId);
            if (ownerRef != null) {
              ownersMap.computeIfAbsent(toId, k -> new ArrayList<>()).add(ownerRef);
            }
          }
        });

    return ownersMap;
  }

  private Map<UUID, List<EntityReference>> batchFetchFollowers(List<T> entities) {
    if (entities == null || entities.isEmpty()) {
      return Collections.emptyMap();
    }

    List<CollectionDAO.EntityRelationshipObject> records =
        daoCollection
            .relationshipDAO()
            .findFromBatch(
                entityListToStrings(entities), Relationship.FOLLOWS.ordinal(), Include.ALL);

    Map<UUID, List<EntityReference>> followersMap = new HashMap<>();

    List<UUID> followerIds =
        records.stream()
            .map(record -> UUID.fromString(record.getFromId()))
            .collect(Collectors.toList());

    Map<UUID, EntityReference> followerRefs =
        Entity.getEntityReferencesByIds(USER, followerIds, NON_DELETED).stream()
            .collect(Collectors.toMap(EntityReference::getId, Function.identity()));

    records.forEach(
        record -> {
          UUID entityId = UUID.fromString(record.getToId());
          UUID followerId = UUID.fromString(record.getFromId());
          EntityReference followerRef = followerRefs.get(followerId);
          if (followerRef != null) {
            followersMap.computeIfAbsent(entityId, k -> new ArrayList<>()).add(followerRef);
          }
        });

    return followersMap;
  }

  private Map<UUID, Votes> batchFetchVotes(List<T> entities) {
    var votesMap = new HashMap<UUID, Votes>();
    if (entities == null || entities.isEmpty()) {
      return votesMap;
    }

    var records =
        daoCollection
            .relationshipDAO()
            .findFromBatch(
                entityListToStrings(entities), Relationship.VOTED.ordinal(), Entity.USER, ALL);

    var upVoterIds = new HashMap<UUID, List<UUID>>();
    var downVoterIds = new HashMap<UUID, List<UUID>>();
    records.forEach(
        rec -> {
          UUID entityId = UUID.fromString(rec.getToId());
          UUID userId = UUID.fromString(rec.getFromId());
          VoteType type = JsonUtils.readValue(rec.getJson(), VoteType.class);
          if (type == VoteType.VOTED_UP) {
            upVoterIds.computeIfAbsent(entityId, k -> new ArrayList<>()).add(userId);
          } else if (type == VoteType.VOTED_DOWN) {
            downVoterIds.computeIfAbsent(entityId, k -> new ArrayList<>()).add(userId);
          }
        });

    Set<UUID> allUserIds = new HashSet<>();
    upVoterIds.values().forEach(allUserIds::addAll);
    downVoterIds.values().forEach(allUserIds::addAll);
    Map<UUID, EntityReference> userRefs =
        Entity.getEntityReferencesByIds(Entity.USER, new ArrayList<>(allUserIds), NON_DELETED)
            .stream()
            .collect(Collectors.toMap(EntityReference::getId, Function.identity()));

    for (T entity : entities) {
      List<EntityReference> up =
          upVoterIds.getOrDefault(entity.getId(), Collections.emptyList()).stream()
              .map(userRefs::get)
              .filter(Objects::nonNull)
              .toList();
      List<EntityReference> down =
          downVoterIds.getOrDefault(entity.getId(), Collections.emptyList()).stream()
              .map(userRefs::get)
              .filter(Objects::nonNull)
              .toList();
      votesMap.put(
          entity.getId(),
          new Votes()
              .withUpVotes(up.size())
              .withDownVotes(down.size())
              .withUpVoters(up)
              .withDownVoters(down));
    }

    return votesMap;
  }

  private Map<UUID, List<EntityReference>> batchFetchDataProducts(List<T> entities) {
    return batchFetchToIdsOneToMany(entities, Relationship.HAS, Entity.DATA_PRODUCT);
  }

  private Map<UUID, AssetCertification> batchFetchCertification(List<T> entities) {
    var result = new HashMap<UUID, AssetCertification>();
    if (entities == null || entities.isEmpty() || !supportsCertification) {
      return result;
    }

    long startTime = System.currentTimeMillis();

    String certClassification = getCertificationClassification();
    if (certClassification == null) {
      return result;
    }

    // Build FQN hash → entity ID map (batch query uses hashed FQNs for lookup)
    Map<String, UUID> entityIdByFqnHash = new HashMap<>();
    List<String> fqnList = new ArrayList<>();
    for (T entity : entities) {
      fqnList.add(entity.getFullyQualifiedName());
      entityIdByFqnHash.put(
          FullyQualifiedName.buildHash(entity.getFullyQualifiedName()), entity.getId());
    }

    List<CollectionDAO.TagUsageDAO.TagLabelWithFQNHash> certTags;
    try {
      certTags =
          daoCollection
              .tagUsageDAO()
              .getCertTagsInternalBatch(
                  TagLabel.TagSource.CLASSIFICATION.ordinal(),
                  fqnList,
                  FullyQualifiedName.buildHash(certClassification) + ".%");
    } catch (Exception e) {
      LOG.warn(
          "batchFetchCertification: batch query failed, falling back to individual fetch: {}",
          e.getMessage());
      for (T entity : entities) {
        result.put(entity.getId(), getCertification(entity));
      }
      return result;
    }

    for (CollectionDAO.TagUsageDAO.TagLabelWithFQNHash tagWithHash : certTags) {
      UUID entityId = entityIdByFqnHash.get(tagWithHash.getTargetFQNHash());
      if (entityId == null || result.containsKey(entityId)) {
        continue;
      }
      result.put(entityId, buildCertificationFromCertTag(tagWithHash.toTagLabel()));
    }

    LOG.debug(
        "batchFetchCertification: {} entities, {} certs found in {}ms",
        entities.size(),
        result.size(),
        System.currentTimeMillis() - startTime);

    return result;
  }

  /**
   * Creates a unique key for a TagLabel combining TagFQN and Source for fast Set-based lookups.
   * This replaces O(n) stream().anyMatch() operations with O(1) Set.contains() operations.
   */
  private String createTagKey(TagLabel tag) {
    return tag.getTagFQN() + ":" + tag.getSource();
  }

  /**
   * Creates a Set of tag keys from a list of TagLabels for efficient O(1) lookups.
   */
  private Set<String> createTagKeySet(List<TagLabel> tags) {
    return tags.stream().map(this::createTagKey).collect(Collectors.toSet());
  }

  protected Map<String, List<TagLabel>> batchFetchTags(List<String> entityFQNs) {
    if (entityFQNs == null || entityFQNs.isEmpty()) {
      return Collections.emptyMap();
    }

    Map<String, List<TagLabel>> targetHashToTagLabel =
        populateTagLabel(listOrEmpty(daoCollection.tagUsageDAO().getTagsInternalBatch(entityFQNs)));
    String certClassification = getCertificationClassification();
    return entityFQNs.stream()
        .collect(
            Collectors.toMap(
                Function.identity(),
                fqn -> {
                  String targetFQNHash = FullyQualifiedName.buildHash(fqn);
                  List<TagLabel> tags =
                      Optional.ofNullable(targetHashToTagLabel.get(targetFQNHash))
                          .filter(list -> !list.isEmpty())
                          .orElseGet(ArrayList::new);
                  if (certClassification != null) {
                    tags.removeIf(
                        tag ->
                            certClassification.equals(
                                FullyQualifiedName.getParentFQN(tag.getTagFQN())));
                  }
                  return tags;
                },
                (a, b) -> a));
  }

  private Map<UUID, List<EntityReference>> batchFetchDomains(List<T> entities) {
    Map<UUID, List<EntityReference>> domainsMap = new HashMap<>();

    if (entities == null || entities.isEmpty()) {
      return domainsMap;
    }
    List<CollectionDAO.EntityRelationshipObject> records =
        daoCollection
            .relationshipDAO()
            .findFromBatch(entityListToStrings(entities), Relationship.HAS.ordinal(), DOMAIN, ALL);

    // Collect all unique domain IDs first
    var domainIds =
        records.stream().map(rec -> UUID.fromString(rec.getFromId())).distinct().toList();

    // Batch fetch all domain entity references
    var domainRefs = Entity.getEntityReferencesByIds(DOMAIN, domainIds, ALL);
    var domainRefMap =
        domainRefs.stream().collect(Collectors.toMap(EntityReference::getId, ref -> ref));

    for (CollectionDAO.EntityRelationshipObject rec : records) {
      UUID toId = UUID.fromString(rec.getToId());
      UUID fromId = UUID.fromString(rec.getFromId());
      EntityReference domainRef = domainRefMap.get(fromId);
      domainsMap.computeIfAbsent(toId, k -> new ArrayList<>()).add(domainRef);
    }

    return domainsMap;
  }

  private Map<UUID, List<EntityReference>> batchFetchReviewers(List<T> entities) {
    if (entities == null || entities.isEmpty()) {
      return new HashMap<>();
    }

    // Use Include.ALL to get all relationships including those for soft-deleted entities
    var records =
        daoCollection
            .relationshipDAO()
            .findFromBatch(entityListToStrings(entities), Relationship.REVIEWS.ordinal(), ALL);

    var reviewersMap = new HashMap<UUID, List<EntityReference>>();

    // Cache UUID conversions to avoid repeated parsing
    Map<String, UUID> uuidCache = new HashMap<>();

    // Group records by entity type to batch fetch entity references (with deduplication)
    var reviewerIdsByType = new HashMap<String, Set<UUID>>();
    records.forEach(
        rec -> {
          var fromEntity = rec.getFromEntity();
          var fromId = uuidCache.computeIfAbsent(rec.getFromId(), UUID::fromString);
          reviewerIdsByType.computeIfAbsent(fromEntity, k -> new HashSet<>()).add(fromId);
        });

    // Batch fetch entity references for each entity type
    var reviewerRefsByType = new HashMap<String, Map<UUID, EntityReference>>();
    reviewerIdsByType.forEach(
        (entityType, reviewerIds) -> {
          var reviewerRefs =
              Entity.getEntityReferencesByIds(
                  entityType, new ArrayList<>(reviewerIds), NON_DELETED);
          var refMap =
              reviewerRefs.stream()
                  .collect(Collectors.toMap(EntityReference::getId, ref -> ref, (a, b) -> a));
          reviewerRefsByType.put(entityType, refMap);
        });

    // Map reviewers to entities (reuse cached UUIDs)
    records.forEach(
        rec -> {
          var entityId = uuidCache.computeIfAbsent(rec.getToId(), UUID::fromString);
          var fromId = uuidCache.get(rec.getFromId()); // Already cached
          var fromEntity = rec.getFromEntity();

          var refMap = reviewerRefsByType.get(fromEntity);
          if (refMap != null) {
            var reviewerRef = refMap.get(fromId);
            if (reviewerRef != null) {
              reviewersMap.computeIfAbsent(entityId, k -> new ArrayList<>()).add(reviewerRef);
            }
          }
        });

    return reviewersMap;
  }

  private Map<UUID, Object> batchFetchExtensions(List<T> entities) {
    if (!supportsExtension || entities == null || entities.isEmpty()) {
      return Collections.emptyMap();
    }
    String fieldFQNPrefix = TypeRegistry.getCustomPropertyFQNPrefix(entityType);

    List<CoreRelationshipDAOs.ExtensionRecordWithId> records =
        daoCollection
            .entityExtensionDAO()
            .getExtensionsBatch(entityListToStrings(entities), fieldFQNPrefix);

    Map<UUID, List<CoreRelationshipDAOs.ExtensionRecordWithId>> extensionsMap =
        records.stream()
            .collect(Collectors.groupingBy(CoreRelationshipDAOs.ExtensionRecordWithId::id));

    Map<UUID, Object> result =
        new HashMap<>(customPropertyReferences().read(entityType, entityIds(entities)));

    for (Entry<UUID, List<CoreRelationshipDAOs.ExtensionRecordWithId>> entry :
        extensionsMap.entrySet()) {
      UUID entityId = entry.getKey();
      List<CoreRelationshipDAOs.ExtensionRecordWithId> extensionRecords = entry.getValue();

      ObjectNode objectNode =
          result.get(entityId) instanceof ObjectNode references
              ? references
              : JsonUtils.getObjectNode();
      for (CoreRelationshipDAOs.ExtensionRecordWithId record : extensionRecords) {
        String fieldName = TypeRegistry.getPropertyName(record.extensionName());
        JsonNode extensionJsonNode = JsonUtils.readTree(record.extensionJson());
        if (!objectNode.has(fieldName)) {
          objectNode.set(fieldName, extensionJsonNode);
        }
      }

      result.put(entityId, objectNode);
    }

    return result;
  }

  private Map<UUID, List<EntityReference>> batchFetchExperts(List<T> entities) {
    if (!supportsExperts || nullOrEmpty(entities)) {
      return Collections.emptyMap();
    }

    // Batch fetch all expert relationships - experts are TO relationships
    List<CollectionDAO.EntityRelationshipObject> records =
        daoCollection
            .relationshipDAO()
            .findToBatch(entityListToStrings(entities), Relationship.EXPERT.ordinal(), USER);

    Map<UUID, List<EntityReference>> expertsMap = new HashMap<>();

    // Cache UUID conversions to avoid repeated parsing
    Map<String, UUID> uuidCache = new HashMap<>();

    // findToBatch returns fromId=entity, toId=user — collect user IDs from toId
    List<UUID> expertIds =
        records.stream()
            .map(record -> uuidCache.computeIfAbsent(record.getToId(), UUID::fromString))
            .distinct()
            .collect(Collectors.toList());

    // Batch fetch all expert references, filtering out soft-deleted users
    Map<UUID, EntityReference> expertRefs =
        Entity.getEntityReferencesByIds(USER, expertIds, NON_DELETED).stream()
            .collect(Collectors.toMap(EntityReference::getId, Function.identity(), (a, b) -> a));

    // Group experts by entity
    records.forEach(
        record -> {
          UUID entityId = uuidCache.computeIfAbsent(record.getFromId(), UUID::fromString);
          UUID expertId = uuidCache.get(record.getToId()); // Already cached above
          EntityReference expertRef = expertRefs.get(expertId);
          if (expertRef != null) {
            expertsMap.computeIfAbsent(entityId, k -> new ArrayList<>()).add(expertRef);
          }
        });

    LOG.debug(
        "batchFetchExperts: Found {} expert relationships for {} entities",
        records.size(),
        entities.size());

    return expertsMap;
  }

  private Map<UUID, List<EntityReference>> batchFetchChildren(List<T> entities) {
    if (entities == null || entities.isEmpty()) {
      return new HashMap<>();
    }

    // Use Include.ALL to get all relationships including those for soft-deleted entities
    var records =
        daoCollection
            .relationshipDAO()
            .findToBatch(
                entityListToStrings(entities), Relationship.CONTAINS.ordinal(), entityType, ALL);

    var childrenMap = new HashMap<UUID, List<EntityReference>>();

    if (CollectionUtils.isEmpty(records)) {
      return childrenMap;
    }

    var idReferenceMap =
        Entity.getEntityReferencesByIds(
                records.get(0).getToEntity(),
                records.stream().map(e -> UUID.fromString(e.getToId())).distinct().toList(),
                ALL)
            .stream()
            .collect(Collectors.toMap(e -> e.getId().toString(), Function.identity()));

    records.forEach(
        rec -> {
          var entityId = UUID.fromString(rec.getFromId());
          var childrenRef = idReferenceMap.get(rec.getToId());
          if (childrenRef != null) {
            childrenMap.computeIfAbsent(entityId, k -> new ArrayList<>()).add(childrenRef);
          }
        });

    return childrenMap;
  }

  List<String> entityListToStrings(List<T> entities) {
    return entities.stream().map(EntityInterface<?>::getId).map(UUID::toString).toList();
  }

  private Iterator<Either<T, EntityError>> serializeJsons(
      List<String> jsons, Fields fields, UriInfo uriInfo, ListFilter filter) {
    List<Either<T, EntityError>> results = new ArrayList<>();
    List<T> entities = new ArrayList<>();

    for (String json : jsons) {
      try {
        T entity = JsonUtils.readValue(json, entityClass);
        entities.add(entity);
      } catch (Exception e) {
        EntityError entityError =
            new EntityError()
                .withMessage("Failed to deserialize entity: " + e.getMessage())
                .withEntity(null);
        results.add(Either.right(entityError));
      }
    }

    if (!entities.isEmpty()) {
      try {
        setFieldsInBulk(fields, entities, filter);
        if (!nullOrEmpty(uriInfo)) {
          entities.forEach(entity -> withHref(uriInfo, entity));
        }

        for (T entity : entities) {
          results.add(Either.left(entity));
        }
      } catch (Exception e) {
        LOG.warn("setFieldsInBulk failed in serializeJsons, falling back to per-entity loading", e);
        for (T entity : entities) {
          try {
            setFieldsInternal(entity, fields);
            setInheritedFields(entity, fields);
            clearFieldsInternal(entity, fields);
            if (!nullOrEmpty(uriInfo)) {
              entity = withHref(uriInfo, entity);
            }
            results.add(Either.left(entity));
          } catch (Exception individualError) {
            clearFieldsInternal(entity, fields);
            EntityError entityError =
                new EntityError().withMessage(individualError.getMessage()).withEntity(entity);
            results.add(Either.right(entityError));
          }
        }
      }
    }
    return results.iterator();
  }

  protected <V> void setFieldFromMap(
      boolean includeField, List<T> entities, Map<UUID, V> valueMap, BiConsumer<T, V> setter) {
    if (!includeField || entities.isEmpty()) {
      return;
    }
    for (T entity : entities) {
      V value = valueMap.get(entity.getId());
      setter.accept(entity, value);
    }
  }

  protected <V> void setFieldFromMapSingleRelation(
      boolean includeField, List<T> entities, Map<UUID, V> valueMap, BiConsumer<T, V> setter) {
    if (!includeField || entities.isEmpty()) {
      return;
    }
    for (T entity : entities) {
      V value = valueMap.get(entity.getId());
      setter.accept(entity, value);
    }
  }

  protected Map<UUID, List<EntityReference>> batchFetchFromIdsManyToOne(
      List<T> entities, Relationship relationship, String toEntityType) {
    // Use Include.ALL to get all relationships including those for soft-deleted entities
    return batchFetchFromIdsManyToOne(entities, relationship, toEntityType, ALL);
  }

  protected Map<UUID, List<EntityReference>> batchFetchFromIdsManyToOne(
      List<T> entities, Relationship relationship, String toEntityType, Include edgeInclude) {
    var resultMap = new HashMap<UUID, List<EntityReference>>();
    if (entities == null || entities.isEmpty()) {
      return resultMap;
    }

    var records =
        daoCollection
            .relationshipDAO()
            .findToBatch(
                entityListToStrings(entities), relationship.ordinal(), toEntityType, edgeInclude);

    var idReferenceMap =
        Entity.getEntityReferencesByIds(
                toEntityType,
                records.stream().map(e -> UUID.fromString(e.getToId())).distinct().toList(),
                ALL)
            .stream()
            .collect(Collectors.toMap(e -> e.getId().toString(), Function.identity()));

    records.forEach(
        record -> {
          var entityId = UUID.fromString(record.getFromId());
          var relatedRef = idReferenceMap.get(record.getToId());
          if (relatedRef != null) {
            resultMap.computeIfAbsent(entityId, k -> new ArrayList<>()).add(relatedRef);
          }
        });

    return resultMap;
  }

  protected Map<UUID, List<EntityReference>> batchFetchToIdsOneToMany(
      List<T> entities, Relationship relationship, String fromEntityType) {
    return batchFetchToIdsOneToMany(entities, relationship, fromEntityType, ALL, ALL);
  }

  protected Map<UUID, List<EntityReference>> batchFetchToIdsOneToMany(
      List<T> entities,
      Relationship relationship,
      String fromEntityType,
      Include edgeInclude,
      Include referenceInclude) {
    final var resultMap = new HashMap<UUID, List<EntityReference>>();
    if (!nullOrEmpty(entities)) {
      var records =
          daoCollection
              .relationshipDAO()
              .findFromBatch(
                  entityListToStrings(entities),
                  relationship.ordinal(),
                  fromEntityType,
                  edgeInclude);

      var idReferenceMap =
          Entity.getEntityReferencesByIds(
                  fromEntityType,
                  records.stream().map(e -> UUID.fromString(e.getFromId())).distinct().toList(),
                  referenceInclude)
              .stream()
              .collect(Collectors.toMap(e -> e.getId().toString(), Function.identity()));

      records.forEach(
          record -> {
            var entityId = UUID.fromString(record.getToId());
            var relatedRef = idReferenceMap.get(record.getFromId());
            if (relatedRef != null) {
              resultMap.computeIfAbsent(entityId, k -> new ArrayList<>()).add(relatedRef);
            }
          });
    }

    return resultMap;
  }

  protected Map<UUID, EntityReference> batchFetchFromIdsAndRelationSingleRelation(
      List<T> entities, Relationship relationship) {
    var resultMap = new HashMap<UUID, EntityReference>();
    if (entities == null || entities.isEmpty()) {
      return resultMap;
    }

    // Use Include.ALL to get all relationships including those for soft-deleted entities
    var records =
        daoCollection
            .relationshipDAO()
            .findFromBatch(entityListToStrings(entities), relationship.ordinal(), ALL);

    var idReferenceMap = new HashMap<String, EntityReference>();

    // Group by entity type to make efficient batch calls
    var entityTypeToIds =
        records.stream()
            .collect(
                Collectors.groupingBy(
                    CollectionDAO.EntityRelationshipObject::getFromEntity,
                    Collectors.mapping(
                        CollectionDAO.EntityRelationshipObject::getFromId, Collectors.toList())));

    entityTypeToIds.forEach(
        (entityType, idStrings) -> {
          var ids = idStrings.stream().map(UUID::fromString).distinct().toList();
          var refs = Entity.getEntityReferencesByIds(entityType, ids, ALL);
          refs.forEach(ref -> idReferenceMap.put(ref.getId().toString(), ref));
        });

    records.forEach(
        record -> {
          var entityId = UUID.fromString(record.getToId());
          var relatedRef = idReferenceMap.get(record.getFromId());
          if (relatedRef != null) {
            resultMap.put(entityId, relatedRef);
          }
        });

    return resultMap;
  }

  /** Bulk populate field tags for multiple entities using chunked exact-match IN on field FQN hashes. */
  protected <F extends FieldInterface> void bulkPopulateEntityFieldTags(
      List<T> entities, java.util.function.Function<T, List<F>> fieldExtractor) {

    if (entities == null || entities.isEmpty()) {
      return;
    }

    Set<String> fieldFQNs = new LinkedHashSet<>();
    Map<T, List<F>> flatFieldsByEntity = new HashMap<>();
    for (T entity : entities) {
      List<F> fields = fieldExtractor.apply(entity);
      if (fields != null) {
        List<F> flattenedFields = EntityUtil.getFlattenedEntityField(fields);
        flatFieldsByEntity.put(entity, flattenedFields);
        for (F field : listOrEmpty(flattenedFields)) {
          if (field.getFullyQualifiedName() != null) {
            fieldFQNs.add(field.getFullyQualifiedName());
          }
        }
      }
    }

    if (fieldFQNs.isEmpty()) {
      return;
    }

    // Fetch tags in chunked IN queries, then enrich once
    List<String> fieldFQNList = new ArrayList<>(fieldFQNs);
    int batchSize = 5000;
    List<CollectionDAO.TagUsageDAO.TagLabelWithFQNHash> tagUsages = new ArrayList<>();
    for (int i = 0; i < fieldFQNList.size(); i += batchSize) {
      List<String> chunk = fieldFQNList.subList(i, Math.min(i + batchSize, fieldFQNList.size()));
      tagUsages.addAll(listOrEmpty(daoCollection.tagUsageDAO().getTagsInternalBatch(chunk)));
    }
    Map<String, List<TagLabel>> tagsByFieldHash = populateTagLabel(tagUsages);

    Map<String, List<TagLabel>> derivedTagsMap;
    try {
      List<TagLabel> tagLabels =
          tagsByFieldHash.values().stream().flatMap(List::stream).collect(Collectors.toList());
      derivedTagsMap = TagLabelUtil.batchFetchDerivedTags(tagLabels);
    } catch (Exception ex) {
      LOG.warn("Failed to batch fetch derived tags for fields. Skipping derived tags.", ex);
      derivedTagsMap = Collections.emptyMap();
    }

    for (T entity : entities) {
      List<F> flattenedFields = flatFieldsByEntity.get(entity);
      if (flattenedFields != null) {
        for (F field : listOrEmpty(flattenedFields)) {
          String fieldHash = FullyQualifiedName.buildHash(field.getFullyQualifiedName());
          List<TagLabel> fieldTags = tagsByFieldHash.get(fieldHash);
          if (fieldTags == null) {
            field.setTags(new ArrayList<>());
          } else {
            field.setTags(TagLabelUtil.addDerivedTagsWithPreFetched(fieldTags, derivedTagsMap));
          }
        }
      }
    }
  }

  /**
   * Has each field inherit its entity's glossary terms, as {@link Entity#populateEntityFieldTags}
   * does on a single read, so a list returns the same field tags as a get. Expects the fields' tags
   * to be loaded already. The entities' own tags are read here rather than taken from the entities:
   * the bulk field fetchers run in no fixed order, so the tags fetcher may not have run yet, and a
   * list may not ask for {@code tags} at all.
   */
  protected <F extends FieldInterface> void inheritEntityTermsOnFields(
      List<T> entities, Function<T, List<F>> fieldExtractor) {
    List<String> entityFqns =
        listOrEmpty(entities).stream().map(EntityInterface::getFullyQualifiedName).toList();
    inheritEntityTermsOnFields(entities, fieldExtractor, batchFetchTags(entityFqns));
  }

  /**
   * {@link #inheritEntityTermsOnFields(List, Function)} for a caller that has just read the
   * entities' own tags with {@link #batchFetchTags}, keyed by entity FQN.
   */
  protected static <E extends EntityInterface<?>, F extends FieldInterface>
      void inheritEntityTermsOnFields(
          List<E> entities,
          Function<E, List<F>> fieldExtractor,
          Map<String, List<TagLabel>> ownTagsByEntityFqn) {
    for (E entity : listOrEmpty(entities)) {
      inheritEntityTerms(
          ownTagsByEntityFqn.get(entity.getFullyQualifiedName()), fieldExtractor.apply(entity));
    }
  }

  /** One entity's step of {@link #inheritEntityTermsOnFields}. Package-private for tests. */
  static <F extends FieldInterface> void inheritEntityTerms(
      List<TagLabel> entityTags, List<F> fields) {
    List<TagLabel> inheritedTerms = Entity.inheritedParentTerms(entityTags);
    if (!inheritedTerms.isEmpty() && fields != null) {
      for (F field : EntityUtil.getFlattenedEntityField(fields)) {
        field.setTags(mergeInheritedTags(field.getTags(), inheritedTerms));
      }
    }
  }

  protected List<UUID> entityListToUUID(List<T> entities) {
    return entities.stream().map(EntityInterface<?>::getId).toList();
  }

  private boolean isEntityNotFoundError(EntityError error) {
    if (error == null || error.getMessage() == null) {
      return false;
    }
    String message = error.getMessage().toLowerCase();
    return message.contains("not found")
        || message.contains("instance for")
        || message.contains("does not exist")
        || message.contains("entitynotfoundexception");
  }

  public T findMatchForImport(T entity) {
    return findByNameOrNull(entity.getFullyQualifiedName(), Include.ALL);
  }

  public boolean isUpdateForImport(T entity) {
    T original = findMatchForImport(entity);
    if (original != null) {
      entity.setId(original.getId());
      return true;
    }
    return false;
  }

  @Transaction
  public void createChangeEventForBulkOperation(
      T original, CsvImportResult result, String updatedBy) {
    // Get a complete view of the entity for history
    original = find(original.getId(), NON_DELETED, false);
    setFieldsInternal(original, getPutFields());
    setInheritedFields(original, getPutFields());

    T updated = JsonUtils.deepCopy(original, entityClass);

    // Create a lean version of the CsvImportResult for storage in ChangeDescription
    CsvImportResult leanResult = createLeanCsvImportResult(result);

    ChangeDescription change = new ChangeDescription().withPreviousVersion(original.getVersion());
    FieldChange fieldChange = new FieldChange().withName(BULK_IMPORT).withNewValue(leanResult);
    change.getFieldsUpdated().add(fieldChange);

    updated.setChangeDescription(change);
    updated.setVersion(EntityUtil.nextVersion(original.getVersion())); // Manually bump version ONCE
    EntityUtil.recordWriter(updated, updatedBy);
    updated.setUpdatedAt(System.currentTimeMillis());

    storeVersions(List.of(original));

    // Directly update the entity in the database without calling other versioning methods
    dao.update(updated.getId(), updated.getFullyQualifiedName(), serializeForStorage(updated));
    invalidate(updated); // Invalidate cache

    // Create a ChangeEvent for the feed
    ChangeEvent changeEvent =
        getChangeEvent(updated, change, entityType, change.getPreviousVersion());
    changeEvent.setEntity(JsonUtils.pojoToMaskedJson(updated));
    daoCollection.changeEventDAO().insert(JsonUtils.pojoToJson(changeEvent));
  }

  private CsvImportResult createLeanCsvImportResult(CsvImportResult fullResult) {
    CsvImportResult leanResult =
        new CsvImportResult()
            .withDryRun(fullResult.getDryRun())
            .withStatus(fullResult.getStatus())
            .withNumberOfRowsProcessed(fullResult.getNumberOfRowsProcessed())
            .withNumberOfRowsPassed(fullResult.getNumberOfRowsPassed())
            .withNumberOfRowsFailed(fullResult.getNumberOfRowsFailed())
            .withAbortReason(fullResult.getAbortReason());

    if (nullOrEmpty(fullResult.getImportResultsCsv())) {
      return leanResult;
    }

    StringWriter stringWriter = new StringWriter();
    try (CSVParser parser =
        CSVParser.parse(
            fullResult.getImportResultsCsv(), CSVFormat.DEFAULT.withFirstRecordAsHeader())) {
      int nameIndex = -1;
      List<String> headerNames = parser.getHeaderNames();
      for (int i = 0; i < headerNames.size(); i++) {
        if (headerNames.get(i).toLowerCase().contains("name")) {
          nameIndex = i;
          break;
        }
      }

      String[] leanHeaders = {"status", "details", "name"};
      try (CSVPrinter printer =
          new CSVPrinter(stringWriter, CSVFormat.DEFAULT.withHeader(leanHeaders))) {
        for (CSVRecord record : parser) {
          String name = (nameIndex != -1 && nameIndex < record.size()) ? record.get(nameIndex) : "";
          printer.printRecord(record.get("status"), record.get("details"), name);
        }
      }
      leanResult.setImportResultsCsv(stringWriter.toString());
    } catch (IOException | IllegalArgumentException e) {
      // If parsing fails, just return the original CSV to avoid losing data
      LOG.warn("Failed to create lean CSV for change description, returning full CSV", e);
      leanResult.setImportResultsCsv(fullResult.getImportResultsCsv());
    }
    return leanResult;
  }

  private static final ConcurrentHashMap<String, CompletableFuture<BulkOperationResult>> BULK_JOBS =
      new ConcurrentHashMap<>();

  // Cached metrics to avoid Timer.builder overhead on every call
  private static final ConcurrentHashMap<String, Timer> ENTITY_LATENCY_TIMERS =
      new ConcurrentHashMap<>();
  private static final ConcurrentHashMap<String, Timer> ENTITY_QUEUE_WAIT_TIMERS =
      new ConcurrentHashMap<>();
  private static final ConcurrentHashMap<String, Timer> BULK_OPERATION_TIMERS =
      new ConcurrentHashMap<>();
  private static final ConcurrentHashMap<String, DistributionSummary> BATCH_SIZE_SUMMARIES =
      new ConcurrentHashMap<>();
  private static final ConcurrentHashMap<String, DistributionSummary> SUCCESS_RATE_SUMMARIES =
      new ConcurrentHashMap<>();

  private static final int MAX_CONCURRENT_BULK_JOBS = 100;
  private static final Semaphore BULK_JOB_PERMITS = new Semaphore(MAX_CONCURRENT_BULK_JOBS);

  public CompletableFuture<BulkOperationResult> submitAsyncBulkOperation(
      UriInfo uriInfo,
      List<T> entities,
      String userName,
      Map<String, T> existingByFqn,
      boolean overrideMetadata,
      List<BulkResponse> authFailedResponses,
      int totalRequests) {

    // Acquire a permit before scheduling — Semaphore is thread-safe and avoids TOCTOU races
    if (!BULK_JOB_PERMITS.tryAcquire()) {
      throw new jakarta.ws.rs.WebApplicationException(
          "Too many concurrent bulk jobs (max " + MAX_CONCURRENT_BULK_JOBS + "). Retry later.",
          jakarta.ws.rs.core.Response.Status.TOO_MANY_REQUESTS);
    }

    String jobId = UUID.randomUUID().toString();
    LOG.info(
        "Submitting async bulk operation with jobId: {} for {} entities", jobId, entities.size());

    // Policy conditions such as isImpersonated() read the impersonation from the thread, so the
    // job carries the request's into the write checks it runs and clears it when it ends.
    CompletableFuture<BulkOperationResult> job;
    try {
      job =
          CompletableFuture.supplyAsync(
              ImpersonationContext.propagateResult(
                  () -> {
                    try {
                      return bulkCreateOrUpdateEntitiesSequential(
                          uriInfo, entities, userName, existingByFqn, overrideMetadata);
                    } catch (Exception e) {
                      LOG.error("Async bulk operation failed for jobId: {}", jobId, e);
                      BulkOperationResult errorResult = new BulkOperationResult();
                      errorResult.setStatus(ApiStatus.FAILURE);
                      errorResult.setNumberOfRowsFailed(entities.size());
                      errorResult.setNumberOfRowsPassed(0);
                      return errorResult;
                    }
                  }),
              BulkExecutor.getInstance().getExecutor());
    } catch (Exception e) {
      BULK_JOB_PERMITS.release();
      throw e;
    }

    // Merge auth failures into the final result so polling clients see the complete picture
    CompletableFuture<BulkOperationResult> mergedJob =
        job.thenApply(
            result -> {
              if (!authFailedResponses.isEmpty()) {
                result.setNumberOfRowsFailed(
                    result.getNumberOfRowsFailed() + authFailedResponses.size());
                result.setNumberOfRowsProcessed(totalRequests);
                if (result.getFailedRequest() == null) {
                  result.setFailedRequest(new ArrayList<>(authFailedResponses));
                } else {
                  result.getFailedRequest().addAll(authFailedResponses);
                }
                if (result.getNumberOfRowsPassed() > 0) {
                  result.setStatus(ApiStatus.PARTIAL_SUCCESS);
                } else {
                  result.setStatus(ApiStatus.FAILURE);
                }
              }
              return result;
            });

    BULK_JOBS.put(jobId, mergedJob);

    mergedJob.whenComplete(
        (result, throwable) -> {
          BULK_JOB_PERMITS.release();
          CompletableFuture.delayedExecutor(5, TimeUnit.MINUTES)
              .execute(() -> BULK_JOBS.remove(jobId));
        });

    return mergedJob;
  }

  /**
   * Fields used to hydrate inherited relationships for changed entities during bulk updates.
   *
   * <p>Use PUT-update fields as baseline and explicitly include inheritable fields so repositories
   * with inheritance beyond owners/domains (for example retentionPeriod or reviewers) keep behavior
   * intact without loading every allowed field.
   */
  protected Fields getBulkUpdateInheritanceFields() {
    Set<String> bulkFields = new HashSet<>(putFields.getFieldList());
    String inheritableFields = getInheritableFields();
    if (!nullOrEmpty(inheritableFields)) {
      for (String field : inheritableFields.split(",")) {
        String normalized = field.trim();
        if (!normalized.isEmpty() && allowedFields.contains(normalized)) {
          bulkFields.add(normalized);
        }
      }
    }
    return new Fields(allowedFields, bulkFields);
  }

  /**
   * Returns true when a connector-supplied entity is provably unchanged from what is stored, so
   * the bulk update path can skip field hydration and per-field diffing. Requires a non-empty
   * sourceHash on both the incoming entity and the stored original that match, an existing
   * non-deleted original, that the FQN appears only once in the batch (duplicate FQNs need the
   * full updater path so each occurrence diffs against a fresh snapshot), and that the original
   * still holds what the hash covered (see {@link #hasLostSourceFields}).
   */
  private boolean isSourceHashUnchanged(
      T entity, Map<String, T> hydratedOriginalByFqn, Map<String, Integer> updateFrequencyByFqn) {
    String fqn = entity.getFullyQualifiedName();
    if (nullOrEmpty(fqn) || updateFrequencyByFqn.getOrDefault(fqn, 0) > 1) {
      return false;
    }
    String incomingHash = entity.getSourceHash();
    if (nullOrEmpty(incomingHash)) {
      return false;
    }
    T original = hydratedOriginalByFqn.get(fqn);
    if (original == null || Boolean.TRUE.equals(original.getDeleted())) {
      return false;
    }
    return incomingHash.equals(original.getSourceHash()) && !hasLostSourceFields(original, entity);
  }

  /**
   * Whether the stored row lacks a field the incoming entity carries although their sourceHash
   * matches. A write outside the updater can drop such a field and keep the hash, and skipping on
   * the hash would then keep the field missing for good.
   */
  protected boolean hasLostSourceFields(T stored, T incoming) {
    return false;
  }

  private void bulkUpdateEntities(
      UriInfo uriInfo,
      List<T> updateEntities,
      Map<String, T> existingByFqn,
      String userName,
      boolean overrideMetadata,
      List<BulkResponse> successRequests,
      List<BulkResponse> failedRequests,
      List<Long> entityLatenciesNanos) {

    if (updateEntities.isEmpty()) return;

    long batchStartTime = System.nanoTime();

    // Batch load fields once per unique FQN. Duplicate rows in the same bulk request
    // should reuse a hydrated original snapshot.
    Map<String, T> hydratedOriginalByFqn = new LinkedHashMap<>();
    Map<String, Integer> updateFrequencyByFqn = new HashMap<>();
    for (T entity : updateEntities) {
      String fqn = entity.getFullyQualifiedName();
      if (nullOrEmpty(fqn)) {
        continue;
      }
      updateFrequencyByFqn.merge(fqn, 1, Integer::sum);
      T original = existingByFqn.get(fqn);
      if (original != null) {
        hydratedOriginalByFqn.putIfAbsent(fqn, original);
      }
    }

    // sourceHash fast-path: skip entities whose connector-supplied sourceHash matches the
    // stored value. This avoids field hydration and per-field diffing for unchanged entities.
    // A skipped entity is reported as a no-change success - identical to the outcome of a full
    // diff that finds nothing changed - so callers see no behavioral difference. Disabled when
    // overrideMetadata is set: the caller explicitly wants stored metadata overwritten now, so a
    // matching sourceHash must not short-circuit that.
    List<T> entitiesToProcess = new ArrayList<>();
    for (T entity : updateEntities) {
      if (!overrideMetadata
          && isSourceHashUnchanged(entity, hydratedOriginalByFqn, updateFrequencyByFqn)) {
        successRequests.add(
            new BulkResponse()
                .withRequest(entity.getFullyQualifiedName())
                .withStatus(Status.OK.getStatusCode()));
        entityLatenciesNanos.add(0L);
        recordEntityMetrics(entityType, 0L, 0, true);
      } else {
        entitiesToProcess.add(entity);
      }
    }
    if (entitiesToProcess.isEmpty()) return;

    // Hydrate only the originals of entities that still need a full diff.
    Map<String, T> originalsToHydrateByFqn = new LinkedHashMap<>();
    for (T entity : entitiesToProcess) {
      T original = hydratedOriginalByFqn.get(entity.getFullyQualifiedName());
      if (original != null) {
        originalsToHydrateByFqn.putIfAbsent(entity.getFullyQualifiedName(), original);
      }
    }
    List<T> originalsForHydration = new ArrayList<>(originalsToHydrateByFqn.values());
    try {
      setFieldsInBulk(putFields, originalsForHydration);
    } catch (Exception e) {
      LOG.error("setFieldsInBulk failed, marking all updates as failed", e);
      for (T entity : entitiesToProcess) {
        failedRequests.add(
            new BulkResponse()
                .withRequest(entity.getFullyQualifiedName())
                .withStatus(Status.BAD_REQUEST.getStatusCode())
                .withMessage("Batch field loading failed: " + e.getMessage()));
      }
      return;
    }

    // Per-entity updater (relationships + change description)
    List<EntityUpdater> updaters = new ArrayList<>();

    try (var ignored = phase("entityUpdaters")) {
      for (T entity : entitiesToProcess) {
        try {
          String fqn = entity.getFullyQualifiedName();
          T hydratedOriginal = hydratedOriginalByFqn.get(fqn);
          if (hydratedOriginal == null) {
            failedRequests.add(
                new BulkResponse()
                    .withRequest(fqn)
                    .withStatus(Status.BAD_REQUEST.getStatusCode())
                    .withMessage("Entity does not exist"));
            continue;
          }
          T original =
              updateFrequencyByFqn.getOrDefault(fqn, 0) > 1
                  ? JsonUtils.deepCopy(hydratedOriginal, entityClass)
                  : hydratedOriginal;
          EntityUtil.recordWriter(entity, userName);
          entity.setUpdatedAt(System.currentTimeMillis());
          final ChangeActor actor = ChangeActor.recorded(userName, entity.getImpersonatedBy());
          authorizeDomainWrite(original, entity, actor, Edit.Kind.PUT);
          authorizeUserWrite(original, entity, actor, Edit.bulkPut(overrideMetadata));

          evaluatePutRulesDeferredUntilInherited(original, entity);
          if (Boolean.TRUE.equals(original.getDeleted())) {
            restoreEntity(entity.getUpdatedBy(), original.getId());
          }

          EntityUpdater updater = getUpdater(original, entity, Operation.PUT, null);
          updater.setOverrideMetadata(overrideMetadata);
          updater.updateWithDeferredStore();
          updaters.add(updater);
        } catch (AuthorizationException e) {
          failedRequests.add(
              new BulkResponse()
                  .withRequest(entity.getFullyQualifiedName())
                  .withStatus(Status.FORBIDDEN.getStatusCode())
                  .withMessage(e.getMessage()));
        } catch (Exception e) {
          failedRequests.add(
              new BulkResponse()
                  .withRequest(entity.getFullyQualifiedName())
                  .withStatus(Status.BAD_REQUEST.getStatusCode())
                  .withMessage(e.getMessage()));
        }
      }
    }

    if (updaters.isEmpty()) return;
    List<EntityUpdater> changedUpdaters =
        updaters.stream()
            .filter(updater -> updater.isVersionChanged() || updater.isEntityChanged())
            .toList();
    Fields bulkInheritanceFields = getBulkUpdateInheritanceFields();

    // Batch DB writes
    try {
      try (var ignored = phase("batchDbWrites")) {
        storeVersions(originalsOfNewVersions(changedUpdaters));

        // Batch entity row updates
        List<T> entitiesToStore = new ArrayList<>();
        for (EntityUpdater updater : changedUpdaters) {
          entitiesToStore.add(updater.getUpdated());
        }
        if (!entitiesToStore.isEmpty()) {
          updateMany(entitiesToStore);
        }
        updaters.forEach(EntityUpdater::storeHeldGlossaryTerms);
      }

      List<T> changedEntities = changedUpdaters.stream().map(EntityUpdater::getUpdated).toList();
      if (!changedEntities.isEmpty()) {
        try (var ignored = phase("setInheritedFields")) {
          // Only changed entities need inheritance hydration for downstream side effects.
          setInheritedFields(changedEntities, bulkInheritanceFields);
        }
        try (var ignored = phase("invalidateCacheBulk")) {
          invalidateMany(changedEntities);
        }
        try (var ignored = phase("postUpdateEvents")) {
          List<String> changeEventJsons = new ArrayList<>();
          for (var updater : changedUpdaters) {
            postUpdate(updater.getOriginal(), updater.getUpdated());
            updater.runDeferredReactOperations();
            var changeType = updater.getChangeType();
            buildChangeEventJsonForBulkOperation(updater.getUpdated(), changeType, userName)
                .ifPresent(changeEventJsons::add);
          }
          insertChangeEventsBatch(changeEventJsons);
        }
      }

      // Per-entity success + metrics (includes no-change updates).
      long batchDuration = System.nanoTime() - batchStartTime;
      long perEntityDuration = batchDuration / updaters.size();
      for (var updater : updaters) {
        entityLatenciesNanos.add(perEntityDuration);
        recordEntityMetrics(entityType, perEntityDuration, 0, true);
        successRequests.add(
            new BulkResponse()
                .withRequest(updater.getUpdated().getFullyQualifiedName())
                .withStatus(Status.OK.getStatusCode()));
      }
    } catch (Exception batchError) {
      LOG.warn("Batch update store failed, falling back to per-entity updates", batchError);
      List<EntityUpdater> succeededUpdaters = new ArrayList<>();
      for (var updater : updaters) {
        try {
          if (updater.isVersionChanged() || updater.isEntityChanged()) {
            updater.storeUpdate();
            invalidate(updater.getUpdated());
          }
          updater.storeHeldGlossaryTerms();
          succeededUpdaters.add(updater);
        } catch (Exception e) {
          failedRequests.add(
              new BulkResponse()
                  .withRequest(updater.getUpdated().getFullyQualifiedName())
                  .withStatus(Status.BAD_REQUEST.getStatusCode())
                  .withMessage(e.getMessage()));
        }
      }
      if (!succeededUpdaters.isEmpty()) {
        List<T> fallbackChanged =
            succeededUpdaters.stream()
                .filter(updater -> updater.isVersionChanged() || updater.isEntityChanged())
                .map(EntityUpdater::getUpdated)
                .toList();
        if (!fallbackChanged.isEmpty()) {
          try (var ignored = phase("invalidateCacheBulk")) {
            invalidateMany(fallbackChanged);
          }
          setInheritedFields(fallbackChanged, bulkInheritanceFields);
        }

        List<String> changeEventJsons = new ArrayList<>();
        for (var updater : succeededUpdaters) {
          if (updater.isVersionChanged() || updater.isEntityChanged()) {
            postUpdate(updater.getOriginal(), updater.getUpdated());
            updater.runDeferredReactOperations();
            var changeType = updater.getChangeType();
            buildChangeEventJsonForBulkOperation(updater.getUpdated(), changeType, userName)
                .ifPresent(changeEventJsons::add);
          }
          successRequests.add(
              new BulkResponse()
                  .withRequest(updater.getUpdated().getFullyQualifiedName())
                  .withStatus(Status.OK.getStatusCode()));
        }
        insertChangeEventsBatch(changeEventJsons);
      }
    }
  }

  private BulkOperationResult bulkCreateOrUpdateEntitiesSequential(
      UriInfo uriInfo,
      List<T> entities,
      String userName,
      Map<String, T> existingByFqn,
      boolean overrideMetadata) {

    BulkOperationResult result = new BulkOperationResult();
    result.setStatus(ApiStatus.SUCCESS);

    List<BulkResponse> successRequests = new ArrayList<>();
    List<BulkResponse> failedRequests = new ArrayList<>();

    long bulkStartTime = System.nanoTime();
    List<Long> entityLatenciesNanos = new ArrayList<>();

    // Separate into creates and updates using the pre-fetched map
    // For duplicate FQNs within the batch, first occurrence goes to creates,
    // subsequent occurrences go to updates (processed after creates)
    List<T> newEntities = new ArrayList<>();
    List<T> updateEntities = new ArrayList<>();
    Set<String> seenNewFqns = new HashSet<>();
    for (T entity : entities) {
      String fqn = entity.getFullyQualifiedName();
      if (existingByFqn.containsKey(fqn)) {
        updateEntities.add(entity);
      } else if (seenNewFqns.contains(fqn)) {
        updateEntities.add(entity);
      } else {
        seenNewFqns.add(fqn);
        newEntities.add(entity);
      }
    }

    // A refused create fails alone, with the 403 a refused update in this request gets.
    newEntities.removeIf(entity -> refusesBulkCreate(entity, userName, failedRequests));

    // Batch create new entities
    if (!newEntities.isEmpty()) {
      long batchStartTime = System.nanoTime();
      try {
        createManyEntities(newEntities);
        long batchDuration = System.nanoTime() - batchStartTime;
        long perEntityDuration = batchDuration / newEntities.size();
        List<String> createdChangeEventJsons = new ArrayList<>();
        for (T entity : newEntities) {
          entityLatenciesNanos.add(perEntityDuration);
          recordEntityMetrics(entityType, perEntityDuration, 0, true);
          successRequests.add(
              new BulkResponse()
                  .withRequest(entity.getFullyQualifiedName())
                  .withStatus(Status.OK.getStatusCode()));
          buildChangeEventJsonForBulkOperation(entity, ENTITY_CREATED, userName)
              .ifPresent(createdChangeEventJsons::add);
        }
        insertChangeEventsBatch(createdChangeEventJsons);
      } catch (Exception batchError) {
        LOG.warn("Batch create failed, falling back to per-entity creates", batchError);
        for (T entity : newEntities) {
          long entityStartTime = System.nanoTime();
          try {
            PutResponse<T> putResponse = createOrUpdate(uriInfo, entity, userName);
            long entityDuration = System.nanoTime() - entityStartTime;
            entityLatenciesNanos.add(entityDuration);
            recordEntityMetrics(entityType, entityDuration, 0, true);
            successRequests.add(
                new BulkResponse()
                    .withRequest(entity.getFullyQualifiedName())
                    .withStatus(Status.OK.getStatusCode()));
            createChangeEventForBulkOperation(
                putResponse.getEntity(), putResponse.getChangeType(), userName);
          } catch (Exception e) {
            long entityDuration = System.nanoTime() - entityStartTime;
            entityLatenciesNanos.add(entityDuration);
            if (isDuplicateKeyException(e)) {
              LOG.debug(
                  "Entity already exists (duplicate key), treating as success: {}",
                  entity.getFullyQualifiedName());
              recordEntityMetrics(entityType, entityDuration, 0, true);
              successRequests.add(
                  new BulkResponse()
                      .withRequest(entity.getFullyQualifiedName())
                      .withStatus(Status.OK.getStatusCode()));
            } else {
              recordEntityMetrics(entityType, entityDuration, 0, false);
              failedRequests.add(
                  new BulkResponse()
                      .withRequest(entity.getFullyQualifiedName())
                      .withStatus(Status.BAD_REQUEST.getStatusCode())
                      .withMessage(e.getMessage()));
            }
          }
        }
      }
    }

    // For duplicate FQNs within the batch, refresh existingByFqn with newly created entities
    if (!updateEntities.isEmpty()) {
      List<String> updateFqns =
          updateEntities.stream()
              .map(T::getFullyQualifiedName)
              .filter(fqn -> !existingByFqn.containsKey(fqn))
              .distinct()
              .collect(Collectors.toList());
      if (!updateFqns.isEmpty()) {
        List<T> newlyCreated = dao.findEntityByNames(updateFqns, Include.ALL);
        for (T created : newlyCreated) {
          existingByFqn.put(created.getFullyQualifiedName(), created);
        }
      }

      // Filter out entities whose original doesn't exist (e.g., duplicate FQN whose
      // first occurrence failed to create). These can't be updated — report as failed.
      Iterator<T> it = updateEntities.iterator();
      while (it.hasNext()) {
        T entity = it.next();
        if (!existingByFqn.containsKey(entity.getFullyQualifiedName())) {
          it.remove();
          failedRequests.add(
              new BulkResponse()
                  .withRequest(entity.getFullyQualifiedName())
                  .withStatus(Status.BAD_REQUEST.getStatusCode())
                  .withMessage("Entity does not exist and could not be created"));
        }
      }
    }

    int pendingApproval =
        stageGatedBulkUpdates(
            updateEntities,
            existingByFqn,
            userName,
            overrideMetadata,
            successRequests,
            failedRequests);

    // Batch update existing entities
    bulkUpdateEntities(
        uriInfo,
        updateEntities,
        existingByFqn,
        userName,
        overrideMetadata,
        successRequests,
        failedRequests,
        entityLatenciesNanos);

    long totalDurationNanos = System.nanoTime() - bulkStartTime;

    result.setNumberOfRowsProcessed(entities.size());
    result.setNumberOfRowsPassed(successRequests.size());
    result.setNumberOfRowsFailed(failedRequests.size());
    result.setNumberOfRowsPendingApproval(pendingApproval);
    result.setSuccessRequest(successRequests);
    result.setFailedRequest(failedRequests);

    if (!failedRequests.isEmpty()) {
      result.setStatus(successRequests.isEmpty() ? ApiStatus.FAILURE : ApiStatus.PARTIAL_SUCCESS);
    }

    // Calculate metrics
    long avgEntityLatencyMs = 0;
    long maxEntityLatencyMs = 0;
    if (!entityLatenciesNanos.isEmpty()) {
      avgEntityLatencyMs =
          entityLatenciesNanos.stream().mapToLong(Long::longValue).sum()
              / entityLatenciesNanos.size()
              / 1_000_000;
      maxEntityLatencyMs =
          entityLatenciesNanos.stream().mapToLong(Long::longValue).max().orElse(0) / 1_000_000;
    }

    recordBulkMetrics(
        entityType,
        entities.size(),
        successRequests.size(),
        totalDurationNanos,
        avgEntityLatencyMs,
        maxEntityLatencyMs);

    LOG.info(
        "Bulk operation completed: {} succeeded, {} failed out of {} total, took {}ms",
        successRequests.size(),
        failedRequests.size(),
        entities.size(),
        totalDurationNanos / 1_000_000);

    return result;
  }

  /**
   * Bulk updates that change a field gated by an approval workflow are submitted as change requests
   * instead of being written. Each is removed from {@code updateEntities} and reported as a
   * successful item carrying its change request id. An update that cannot be admitted or submitted
   * is removed and reported as a failed item, so it never stops the rest of the bulk request.
   * Returns how many were staged.
   */
  private int stageGatedBulkUpdates(
      List<T> updateEntities,
      Map<String, T> existingByFqn,
      String userName,
      boolean overrideMetadata,
      List<BulkResponse> successRequests,
      List<BulkResponse> failedRequests) {
    int staged = 0;
    if (ApprovalGate.mayHold(entityType, userName)) {
      Map<String, T> publishedByFqn = publishedWithPutFields(updateEntities, existingByFqn);
      Iterator<T> candidates = updateEntities.iterator();
      while (candidates.hasNext()) {
        T entity = candidates.next();
        T published = publishedByFqn.get(entity.getFullyQualifiedName());
        entity.setId(published.getId());
        try {
          Optional<StagedChange> change =
              admit(
                  published,
                  entity,
                  ChangeActor.recorded(userName, ImpersonationContext.getImpersonatedBy()),
                  Edit.bulkPut(overrideMetadata));
          if (change.isPresent()) {
            candidates.remove();
            successRequests.add(pendingApprovalResponse(entity, change.get()));
            staged++;
          }
        } catch (AuthorizationException e) {
          candidates.remove();
          failedRequests.add(
              failedBulkItem(entity, Status.FORBIDDEN.getStatusCode(), e.getMessage()));
        } catch (WebApplicationException e) {
          candidates.remove();
          failedRequests.add(failedBulkItem(entity, e.getResponse().getStatus(), e.getMessage()));
        } catch (IllegalArgumentException e) {
          // The entity updater rejects the same invalid update this way, and the bulk write
          // reports it as a failed item.
          candidates.remove();
          failedRequests.add(
              failedBulkItem(entity, Status.BAD_REQUEST.getStatusCode(), e.getMessage()));
        }
      }
    }
    return staged;
  }

  private boolean refusesBulkCreate(
      final T entity, final String userName, final List<BulkResponse> failedRequests) {
    boolean refused = false;
    try {
      authorizeUserWrite(
          null,
          entity,
          ChangeActor.recorded(userName, ImpersonationContext.getImpersonatedBy()),
          null);
    } catch (AuthorizationException e) {
      failedRequests.add(failedBulkItem(entity, Status.FORBIDDEN.getStatusCode(), e.getMessage()));
      refused = true;
    } catch (EntityNotFoundException | IllegalArgumentException e) {
      // A parent or group deleted since the request was prepared fails this item, not the batch.
      failedRequests.add(
          failedBulkItem(entity, Status.BAD_REQUEST.getStatusCode(), e.getMessage()));
      refused = true;
    }
    return refused;
  }

  private BulkResponse failedBulkItem(T entity, int status, String message) {
    return new BulkResponse()
        .withRequest(entity.getFullyQualifiedName())
        .withStatus(status)
        .withMessage(message);
  }

  // The pre-fetched originals carry no relationship fields and are hydrated later by the bulk
  // update itself; copies are hydrated in one batch with the fields a PUT compares, so each change
  // request records the published values it is based on.
  private Map<String, T> publishedWithPutFields(
      List<T> updateEntities, Map<String, T> existingByFqn) {
    Map<String, T> publishedByFqn = new LinkedHashMap<>();
    for (T entity : updateEntities) {
      publishedByFqn.computeIfAbsent(
          entity.getFullyQualifiedName(),
          fqn -> JsonUtils.deepCopy(existingByFqn.get(fqn), entityClass));
    }
    setFieldsInBulk(getPutFields(), new ArrayList<>(publishedByFqn.values()));
    return publishedByFqn;
  }

  private BulkResponse pendingApprovalResponse(T entity, StagedChange change) {
    UUID requestId = ChangeRequestService.submit(change).getId();
    return new BulkResponse()
        .withRequest(entity.getFullyQualifiedName())
        .withStatus(Status.OK.getStatusCode())
        .withMessage(
            "%s: change request %s".formatted(EntityCsv.ENTITY_PENDING_APPROVAL, requestId));
  }

  public Optional<BulkOperationResult> getBulkJobStatus(String jobId) {
    CompletableFuture<BulkOperationResult> job = BULK_JOBS.get(jobId);
    if (job == null) {
      return Optional.empty();
    }

    if (job.isDone() && !job.isCompletedExceptionally()) {
      try {
        return Optional.of(job.get());
      } catch (ExecutionException | InterruptedException e) {
        LOG.error("Error retrieving job status for jobId: {}", jobId, e);
        java.lang.Thread.currentThread().interrupt();
        return Optional.empty();
      }
    }

    BulkOperationResult inProgress = new BulkOperationResult();
    inProgress.setStatus(ApiStatus.RUNNING);
    return Optional.of(inProgress);
  }

  @Transaction
  private PutResponse<T> createOrUpdateWithOriginal(
      UriInfo uriInfo, T updated, T original, String updatedBy) {
    if (lockManager != null) {
      lockManager.checkModificationAllowed(updated);
    }
    if (original == null) {
      EntityUtil.recordWriter(updated, updatedBy);
      return new PutResponse<>(
          Status.CREATED, withHref(uriInfo, createNewEntity(updated)), ENTITY_CREATED);
    }
    return update(uriInfo, original, updated, updatedBy, ImpersonationContext.getImpersonatedBy());
  }

  /**
   * Records the change event for an async delete/restore whose HTTP 202 response bypasses the
   * response filter that records change events for synchronous operations. Without this, async
   * deletes and restores are invisible to audit logs, alerts, and webhooks. Recursive deletes pass
   * a single root event here; cascaded descendants are intentionally not recorded individually (see
   * {@link #persistBulkUpdaters}). Writes that never produce a single-entity REST response, such as
   * internal workflow transitions or per-item bulk updates, record their events here too.
   */
  public final void storeChangeEventForAsyncOperation(
      T entity, EventType eventType, boolean recursive, String userName) {
    if (entity != null && eventType != null) {
      buildChangeEventJsonForBulkOperation(entity, eventType, userName, recursive)
          .ifPresent(this::insertChangeEvent);
    }
  }

  /**
   * The entity as a change event this repository writes records it. A response filter records the
   * change event of a synchronous write from the response, which a resource may mask; an
   * asynchronous or bulk write has no response, so a repository whose entity carries values that
   * must not be served returns the copy its responses would show.
   */
  protected T forChangeEvent(T entity) {
    return entity;
  }

  private void createChangeEventForBulkOperation(T entity, EventType eventType, String userName) {
    buildChangeEventJsonForBulkOperation(entity, eventType, userName)
        .ifPresent(this::insertChangeEvent);
  }

  private void insertChangeEvent(String changeEventJson) {
    try {
      Entity.getCollectionDAO().changeEventDAO().insert(changeEventJson);
    } catch (Exception e) {
      LOG.error("Failed to insert change event", e);
    }
  }

  Optional<String> buildChangeEventJsonForBulkOperation(
      T entity, EventType eventType, String userName) {
    return buildChangeEventJsonForBulkOperation(entity, eventType, userName, false);
  }

  private Optional<String> buildChangeEventJsonForBulkOperation(
      T entity, EventType eventType, String userName, boolean recursive) {
    try {
      if (eventType.equals(ENTITY_NO_CHANGE)) {
        return Optional.empty();
      }

      ChangeEvent changeEvent =
          ChangeEvents.createChangeEventForEntity(userName, eventType, forChangeEvent(entity));

      if (changeEvent.getEntity() != null) {
        Object entityObject = changeEvent.getEntity();
        changeEvent = copyChangeEvent(changeEvent);
        changeEvent.setEntity(JsonUtils.pojoToMaskedJson(entityObject));
      }

      if (recursive) {
        changeEvent.setRecursive(true);
      }

      LOG.debug(
          "Recording change event for bulk operation {}:{}:{}:{}",
          changeEvent.getTimestamp(),
          changeEvent.getEntityId(),
          changeEvent.getEventType(),
          changeEvent.getEntityType());

      return Optional.of(JsonUtils.pojoToJson(changeEvent));
    } catch (Exception e) {
      LOG.error("Failed to create change event for bulk operation", e);
      return Optional.empty();
    }
  }

  void insertChangeEventsBatch(List<String> changeEvents) {
    if (changeEvents == null || changeEvents.isEmpty()) {
      return;
    }
    try {
      Entity.getCollectionDAO().changeEventDAO().insertBatch(changeEvents);
    } catch (Exception batchError) {
      LOG.error("Failed to insert change events batch", batchError);
    }
  }

  private static ChangeEvent copyChangeEvent(ChangeEvent changeEvent) {
    return new ChangeEvent()
        .withId(changeEvent.getId())
        .withEventType(changeEvent.getEventType())
        .withEntityId(changeEvent.getEntityId())
        .withEntityType(changeEvent.getEntityType())
        .withUserName(changeEvent.getUserName())
        .withImpersonatedBy(changeEvent.getImpersonatedBy())
        .withTimestamp(changeEvent.getTimestamp())
        .withChangeDescription(changeEvent.getChangeDescription())
        .withCurrentVersion(changeEvent.getCurrentVersion())
        .withPreviousVersion(changeEvent.getPreviousVersion())
        .withEntityFullyQualifiedName(changeEvent.getEntityFullyQualifiedName());
  }

  public BulkOperationResult bulkCreateOrUpdateEntities(
      UriInfo uriInfo, List<T> entities, String userName, Map<String, T> existingByFqn) {
    return bulkCreateOrUpdateEntities(uriInfo, entities, userName, existingByFqn, false);
  }

  public BulkOperationResult bulkCreateOrUpdateEntities(
      UriInfo uriInfo,
      List<T> entities,
      String userName,
      Map<String, T> existingByFqn,
      boolean overrideMetadata) {
    return bulkCreateOrUpdateEntitiesSequential(
        uriInfo, entities, userName, existingByFqn, overrideMetadata);
  }

  /**
   * Deletes entities of this type within {@code request.scopeFqn} that the ingestion connector did
   * not report in the current run. The connector sends the set of FQNs it saw ({@code
   * request.seenFqns}); any live entity under the scope whose FQN is not in that set is considered
   * stale. By default the deletion is soft; pass {@code hardDelete=true} on the request to
   * hard-delete the stale entities.
   *
   * <p>FQNs are compared by hash so quoting or case differences between the connector-supplied and
   * stored values never cause spurious deletes. An empty {@code seenFqns} yields zero deletions
   * unless the connector sets {@code allowEmptySeenFqns}, confirming its listing was complete
   * (ADR:2026-10-30-an-empty-seen-set-deletes-the-scope-only-when-the-connector-confirms-its-listing).
   * Each delete runs in its own transaction so a single failure does not roll back the rest of the
   * batch.
   */
  public BulkOperationResult bulkDeleteStaleEntities(
      BulkDeleteStaleRequest request, String deletedBy) {
    validateScopeRequest(request.getScopeEntityType(), request.getScopeFqn());
    if (isAmbiguousEmptySeenSet(request)) {
      // An unconfirmed empty seen-set cannot be distinguished from a connector run that crashed or
      // discovered nothing, so it must never be interpreted as "every entity under the scope is
      // stale" - that would silently delete the whole service/database. Treat it as zero
      // deletions, mirroring the scope-not-found path.
      LOG.warn(
          "deleteStale for scope {} '{}' received an empty seenFqns; treating as zero deletions "
              + "rather than marking the entire scope stale",
          request.getScopeEntityType(),
          request.getScopeFqn());
      return buildStaleDeletionResult(
          Boolean.TRUE.equals(request.getDryRun()), new ArrayList<>(), new ArrayList<>());
    }
    if (!scopeExists(request.getScopeEntityType(), request.getScopeFqn())) {
      LOG.warn(
          "deleteStale scope {} '{}' not found; nothing to delete this run",
          request.getScopeEntityType(),
          request.getScopeFqn());
      return buildStaleDeletionResult(
          Boolean.TRUE.equals(request.getDryRun()), new ArrayList<>(), new ArrayList<>());
    }
    boolean dryRun = Boolean.TRUE.equals(request.getDryRun());
    boolean hardDelete = Boolean.TRUE.equals(request.getHardDelete());
    boolean recursive = !Boolean.FALSE.equals(request.getRecursive());
    List<BulkResponse> successRequests = new ArrayList<>();
    List<BulkResponse> failedRequests = new ArrayList<>();
    Set<String> deletedHashes = new HashSet<>();
    for (EntityDAO.EntityIdFqnPair stale :
        findStaleEntities(request.getScopeFqn(), request.getSeenFqns())) {
      String fqnHash = FullyQualifiedName.buildHash(stale.fqn);
      if (dryRun || isCoveredByDeletedAncestor(fqnHash, deletedHashes)) {
        successRequests.add(staleSuccess(stale.fqn));
        continue;
      }
      try {
        // The full delete, not deleteInternal: its post-delete steps take the entity out of search.
        DeleteResponse<T> deleted = delete(deletedBy, stale.id, recursive, hardDelete);
        // A bulk result carries no entity for the response filter to record a change event from,
        // so record it here, as an asynchronous delete does.
        storeChangeEventForAsyncOperation(
            deleted.entity(), deleted.changeType(), recursive, deletedBy);
        deletedHashes.add(fqnHash);
        successRequests.add(staleSuccess(stale.fqn));
      } catch (Exception e) {
        LOG.warn("Failed to delete stale {} '{}': {}", entityType, stale.fqn, e.getMessage());
        failedRequests.add(
            new BulkResponse()
                .withRequest(stale.fqn)
                .withStatus(Status.INTERNAL_SERVER_ERROR.getStatusCode())
                .withMessage(e.getMessage()));
      }
    }
    return buildStaleDeletionResult(dryRun, successRequests, failedRequests);
  }

  private static boolean isAmbiguousEmptySeenSet(BulkDeleteStaleRequest request) {
    return nullOrEmpty(request.getSeenFqns())
        && !Boolean.TRUE.equals(request.getAllowEmptySeenFqns());
  }

  /**
   * Rejects a malformed request before any work runs: {@code scopeFqn} and {@code scopeEntityType}
   * must be present and {@code scopeEntityType} must resolve to a registered entity type. These are
   * caller mistakes (typos, swapped fields) and fail with 400. An empty {@code seenFqns} without
   * {@code allowEmptySeenFqns} is handled separately in {@link #bulkDeleteStaleEntities} as a safe
   * zero-deletion no-op rather than a 400, since it is a well-formed request whose intent is
   * genuinely ambiguous.
   */
  private void validateScopeRequest(String scopeEntityType, String scopeFqn) {
    if (nullOrEmpty(scopeFqn)) {
      throw BadRequestException.of("scopeFqn is required for deleteStale");
    }
    if (nullOrEmpty(scopeEntityType)) {
      throw BadRequestException.of("scopeEntityType is required for deleteStale");
    }
    if (!Entity.hasEntityRepository(resolveScopeEntityType(scopeEntityType))) {
      throw BadRequestException.of(
          String.format("Unsupported scopeEntityType '%s' for deleteStale", scopeEntityType));
    }
  }

  /**
   * Returns whether a live entity with FQN {@code scopeFqn} exists under the resolved scope type. A
   * missing scope is not an error - it means the connector has nothing to reconcile yet (scope not
   * persisted) or the scope was already removed - so the caller treats it as zero deletions.
   */
  private boolean scopeExists(String scopeEntityType, String scopeFqn) {
    EntityRepository<? extends EntityInterface<?>> scopeRepository =
        Entity.getEntityRepository(resolveScopeEntityType(scopeEntityType));
    return scopeRepository.findByNameOrNull(scopeFqn, Include.NON_DELETED) != null;
  }

  /**
   * Resolves a generic {@code service} scope to the concrete service type that owns this entity
   * type (for example {@code pipeline} -> {@code pipelineService}), mirroring how {@link
   * org.openmetadata.service.jdbi3.ListFilter} interprets the {@code service} query param.
   * Connectors scope service-level stale deletion with the generic {@code service} key, so without
   * this the request would be rejected as an unknown entity type. Any concrete scope type is
   * returned unchanged.
   */
  private String resolveScopeEntityType(String scopeEntityType) {
    return Entity.FIELD_SERVICE.equals(scopeEntityType)
        ? Entity.getServiceType(entityType)
        : scopeEntityType;
  }

  /**
   * Returns the live entities under {@code scopeFqn} that are not present in {@code seenFqns},
   * sorted shallowest-FQN-first so a recursive delete of an ancestor is processed before its
   * descendants. Comparison is by FQN hash to be quoting and case insensitive.
   */
  private List<EntityDAO.EntityIdFqnPair> findStaleEntities(
      String scopeFqn, List<String> seenFqns) {
    List<EntityDAO.EntityIdFqnPair> scopeEntities =
        dao.listDescendantIdFqnByPrefixNonDeleted(scopeFqn);
    if (scopeEntities.isEmpty()) {
      return List.of();
    }
    Set<String> seenHashes = new HashSet<>();
    for (String seenFqn : listOrEmpty(seenFqns)) {
      try {
        seenHashes.add(FullyQualifiedName.buildHash(seenFqn));
      } catch (Exception e) {
        LOG.warn("Ignoring malformed seen FQN '{}' in stale deletion request", seenFqn);
      }
    }
    return scopeEntities.stream()
        .filter(pair -> !seenHashes.contains(FullyQualifiedName.buildHash(pair.fqn)))
        .sorted(Comparator.comparingInt(pair -> FullyQualifiedName.split(pair.fqn).length))
        .toList();
  }

  private boolean isCoveredByDeletedAncestor(String fqnHash, Set<String> deletedHashes) {
    if (deletedHashes.isEmpty()) {
      return false;
    }
    int separator = fqnHash.lastIndexOf('.');
    while (separator > 0) {
      String ancestor = fqnHash.substring(0, separator);
      if (deletedHashes.contains(ancestor)) {
        return true;
      }
      separator = ancestor.lastIndexOf('.');
    }
    return false;
  }

  private BulkResponse staleSuccess(String fqn) {
    return new BulkResponse().withRequest(fqn).withStatus(Status.OK.getStatusCode());
  }

  private BulkOperationResult buildStaleDeletionResult(
      boolean dryRun, List<BulkResponse> successRequests, List<BulkResponse> failedRequests) {
    BulkOperationResult result = new BulkOperationResult();
    result.setDryRun(dryRun);
    result.setStatus(failedRequests.isEmpty() ? ApiStatus.SUCCESS : ApiStatus.PARTIAL_SUCCESS);
    result.setNumberOfRowsProcessed(successRequests.size() + failedRequests.size());
    result.setNumberOfRowsPassed(successRequests.size());
    result.setNumberOfRowsFailed(failedRequests.size());
    result.setSuccessRequest(successRequests);
    result.setFailedRequest(failedRequests);
    return result;
  }

  public static boolean isDuplicateKeyException(Exception e) {
    Throwable cause = e.getCause();
    if (cause instanceof SQLException sqlEx) {
      // MySQL: error code 1062 = ER_DUP_ENTRY
      // PostgreSQL: SQL state "23505" = unique_violation
      return sqlEx.getErrorCode() == 1062 || "23505".equals(sqlEx.getSQLState());
    }
    return false;
  }

  private void recordEntityMetrics(
      String entityType, long durationNanos, long queueWaitNanos, boolean success) {
    // Per-entity processing time (cached, no histogram to reduce Prometheus cardinality)
    // This fires for EVERY entity in a bulk operation, so we use simple timers.
    // The bulk.operation.latency metric has histograms for percentile analysis.
    String latencyKey = entityType + "|" + success;
    Timer latencyTimer =
        ENTITY_LATENCY_TIMERS.computeIfAbsent(
            latencyKey,
            k ->
                Timer.builder("bulk.entity.latency")
                    .tag("entity", entityType)
                    .tag("success", String.valueOf(success))
                    .register(Metrics.globalRegistry));
    latencyTimer.record(durationNanos, TimeUnit.NANOSECONDS);

    // Queue wait time (cached, simple timer)
    Timer queueTimer =
        ENTITY_QUEUE_WAIT_TIMERS.computeIfAbsent(
            entityType,
            k ->
                Timer.builder("bulk.entity.queue_wait")
                    .tag("entity", entityType)
                    .register(Metrics.globalRegistry));
    queueTimer.record(queueWaitNanos, TimeUnit.NANOSECONDS);
  }

  private void recordBulkMetrics(
      String entityType,
      int totalEntities,
      int successCount,
      long durationNanos,
      long avgEntityMs,
      long maxEntityMs) {
    // Total bulk operation time (cached)
    Timer operationTimer =
        BULK_OPERATION_TIMERS.computeIfAbsent(
            entityType,
            k ->
                Timer.builder("bulk.operation.latency")
                    .tag("entity", entityType)
                    .publishPercentileHistogram(true)
                    .register(Metrics.globalRegistry));
    operationTimer.record(durationNanos, TimeUnit.NANOSECONDS);

    // Batch size distribution (cached)
    DistributionSummary batchSizeSummary =
        BATCH_SIZE_SUMMARIES.computeIfAbsent(
            entityType,
            k ->
                DistributionSummary.builder("bulk.operation.batch_size")
                    .tag("entity", entityType)
                    .register(Metrics.globalRegistry));
    batchSizeSummary.record(totalEntities);

    // Success rate as distribution (cached, avoids gauge memory leak)
    if (totalEntities > 0) {
      DistributionSummary successRateSummary =
          SUCCESS_RATE_SUMMARIES.computeIfAbsent(
              entityType,
              k ->
                  DistributionSummary.builder("bulk.operation.success_rate")
                      .tag("entity", entityType)
                      .register(Metrics.globalRegistry));
      successRateSummary.record(successCount * 100.0 / totalEntities);
    }

    // Record success and failure counts for alerting (Micrometer caches counters internally)
    Metrics.counter("bulk.operation.entities.success", "entity", entityType)
        .increment(successCount);
    Metrics.counter("bulk.operation.entities.failed", "entity", entityType)
        .increment(totalEntities - successCount);
  }

  private void handleBulkOperationError(T entity, Exception e, List<BulkResponse> failedRequests) {
    String fqn = entity.getFullyQualifiedName();
    int statusCode;
    String message;

    // Categorize errors properly
    if (e instanceof jakarta.ws.rs.WebApplicationException wae) {
      statusCode = wae.getResponse().getStatus();
      message = e.getMessage();
      LOG.warn("Entity {} failed with status {}: {}", fqn, statusCode, message);
    } else if (e instanceof java.sql.SQLException) {
      statusCode = Status.INTERNAL_SERVER_ERROR.getStatusCode();
      message = "Database error: " + e.getMessage();
      LOG.error("Database error processing entity {}", fqn, e);
    } else if (e instanceof IllegalArgumentException || e instanceof IllegalStateException) {
      statusCode = Status.BAD_REQUEST.getStatusCode();
      message = e.getMessage();
      LOG.warn("Validation error for entity {}: {}", fqn, message);
    } else {
      statusCode = Status.INTERNAL_SERVER_ERROR.getStatusCode();
      message = "Unexpected error: " + e.getMessage();
      LOG.error("Unexpected error processing entity {}", fqn, e);
    }

    failedRequests.add(
        new BulkResponse().withRequest(fqn).withStatus(statusCode).withMessage(message));
  }
}
