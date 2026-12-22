package org.openmetadata.service.audit;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.FIELD_TAGS;
import static org.openmetadata.service.audit.AuditFieldValues.getFieldValue;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import jakarta.ws.rs.core.SecurityContext;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.events.AuditLogger;
import org.openmetadata.service.jdbi3.CollectionDAO;
import org.openmetadata.service.resources.ai.AISkillVisibility;
import org.openmetadata.service.resources.databases.DatasourceConfig;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.mask.PIIMasker;
import org.openmetadata.service.util.AsyncService;
import org.openmetadata.service.util.AsyncService.DatabaseOperation;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.RestUtil;

/** Repository for reading and writing audit log entries. */
@Slf4j
public class AuditLogRepository {
  private static final int MAX_PAGE_SIZE = 200;
  private static final Pattern WORD_SEPARATOR = Pattern.compile("[^\\p{L}\\p{M}\\p{N}]+");

  /**
   * Ceiling on the reported {@code total}. Paging here is keyset-based, so the exact total is
   * only used to render a page count; counting past this would mean scanning the whole matching
   * set on every request. Raise it if a UI ever needs to page beyond this many audit rows.
   */
  private static final int MAX_COUNTED_TOTAL = 10_000;

  private static final Set<EventType> SUPPORTED_EVENT_TYPES =
      Set.of(
          EventType.ENTITY_CREATED,
          EventType.ENTITY_UPDATED,
          EventType.ENTITY_FIELDS_CHANGED,
          EventType.ENTITY_SOFT_DELETED,
          EventType.ENTITY_DELETED,
          EventType.ENTITY_RESTORED,
          EventType.ENTITY_LINEAGE_ADDED,
          EventType.ENTITY_LINEAGE_DELETED,
          EventType.ENTITY_LINEAGE_UPDATED,
          EventType.USER_LOGIN,
          EventType.USER_LOGOUT);

  private static final Set<String> AGENT_INDICATORS =
      Set.of("agent", "documentation", "classification", "automator");

  /**
   * Bounded cache of {@code userName -> isBot}. Without it the audit write path issues one user
   * lookup per change event, and a single ingestion run replays the same handful of actors
   * thousands of times.
   */
  private static final Cache<String, Boolean> IS_BOT_CACHE =
      CacheBuilder.newBuilder().maximumSize(1000).expireAfterWrite(10, TimeUnit.MINUTES).build();

  private static final AuditLogger AUDIT_LOGGER = AuditLogger.getLogger(AuditLogRepository.class);

  private final CollectionDAO.AuditLogDAO auditLogDAO;

  public AuditLogRepository(CollectionDAO daoCollection) {
    this.auditLogDAO = daoCollection.auditLogDAO();
  }

  public void write(ChangeEvent changeEvent) {
    if (!SUPPORTED_EVENT_TYPES.contains(changeEvent.getEventType())) {
      LOG.debug(
          "Skipping unsupported event type {} for change event {}",
          changeEvent.getEventType(),
          changeEvent.getId());
      return;
    }
    UUID changeEventId = changeEvent.getId();
    if (changeEventId == null) {
      LOG.warn(
          "Skipping change event with null ID: type={}, entityType={}",
          changeEvent.getEventType(),
          changeEvent.getEntityType());
      return;
    }

    LOG.debug(
        "Writing audit log for change event {} type {} entity {}",
        changeEventId,
        changeEvent.getEventType(),
        changeEvent.getEntityType());
    try {
      String entityFqn = changeEvent.getEntityFullyQualifiedName();
      String entityFqnHash =
          nullOrEmpty(entityFqn) ? null : FullyQualifiedName.buildHash(entityFqn);

      AuditLogRecord.ActorType actorType = determineActorType(changeEvent.getUserName());
      String serviceName = extractServiceName(entityFqn);

      AuditLogRecord record =
          AuditLogRecord.builder()
              .changeEventId(changeEventId.toString())
              .eventTs(
                  changeEvent.getTimestamp() != null
                      ? changeEvent.getTimestamp()
                      : System.currentTimeMillis())
              .eventType(changeEvent.getEventType().value())
              .userName(changeEvent.getUserName())
              .actorType(actorType.name())
              .impersonatedBy(changeEvent.getImpersonatedBy())
              .serviceName(serviceName)
              .entityType(changeEvent.getEntityType())
              .entityId(
                  changeEvent.getEntityId() != null ? changeEvent.getEntityId().toString() : null)
              .entityFQN(entityFqn)
              .entityFQNHash(entityFqnHash)
              .eventJson(JsonUtils.pojoToJson(changeEvent))
              .searchText(buildSearchText(changeEvent))
              .createdAt(System.currentTimeMillis())
              .build();
      LOG.debug(
          "Inserting audit log record: changeEventId={}, actorType={}, entityType={}, entityId={}",
          record.getChangeEventId(),
          record.getActorType(),
          record.getEntityType(),
          record.getEntityId());
      int inserted = auditLogDAO.insert(record);
      if (inserted > 0) {
        logAuditTrail(record);
      }
      LOG.debug("Successfully inserted audit log for change event {}", changeEvent.getId());
    } catch (Exception ex) {
      LOG.warn("Failed to persist audit log for change event {}", changeEvent.getId(), ex);
    }
  }

  private void logAuditTrail(AuditLogRecord record) {
    AUDIT_LOGGER.log(
        "eventType={} user={} actorType={} entityType={} entityFQN={} entityId={} service={} ts={}",
        record.getEventType(),
        record.getUserName(),
        record.getActorType(),
        record.getEntityType(),
        record.getEntityFQN(),
        record.getEntityId(),
        record.getServiceName(),
        record.getEventTs());
  }

  public static final EventType AUTH_EVENT_LOGIN = EventType.USER_LOGIN;
  public static final EventType AUTH_EVENT_LOGOUT = EventType.USER_LOGOUT;

  /**
   * Write an authentication event (login/logout) to the audit log. Constructs a proper
   * ChangeEvent and delegates to {@link #write(ChangeEvent)} so that event_json is always
   * populated. Runs asynchronously using a virtual thread to avoid blocking the caller.
   */
  public void writeAuthEvent(EventType eventType, String userName, UUID userId) {
    AsyncService.getInstance()
        .executeDatabaseTask(
            DatabaseOperation.AUDIT_LOG,
            eventType + ":" + userName,
            () -> {
              ChangeEvent changeEvent =
                  new ChangeEvent()
                      .withId(UUID.randomUUID())
                      .withEventType(eventType)
                      .withEntityType(Entity.USER)
                      .withEntityId(userId)
                      .withEntityFullyQualifiedName(userName)
                      .withUserName(userName)
                      .withTimestamp(System.currentTimeMillis());
              write(changeEvent);
            });
  }

  /** Determine actor type from username pattern and user entity — agents, bots, or regular users. */
  private AuditLogRecord.ActorType determineActorType(String userName) {
    if (nullOrEmpty(userName)) {
      return AuditLogRecord.ActorType.USER;
    }
    String lowerName = userName.toLowerCase();
    for (String indicator : AGENT_INDICATORS) {
      if (lowerName.contains(indicator)) {
        return AuditLogRecord.ActorType.AGENT;
      }
    }
    if (lowerName.endsWith("-bot") || lowerName.endsWith("_bot") || lowerName.equals("bot")) {
      return AuditLogRecord.ActorType.BOT;
    }
    try {
      if (Boolean.TRUE.equals(IS_BOT_CACHE.get(userName, () -> lookupIsBot(userName)))) {
        return AuditLogRecord.ActorType.BOT;
      }
    } catch (Exception e) {
      LOG.debug("Could not resolve user entity for actor type detection: {}", userName);
    }
    return AuditLogRecord.ActorType.USER;
  }

  /**
   * Swallows the lookup failure rather than propagating it so that an unresolvable actor — a deleted
   * user, a name that never was one — caches as "not a bot" instead of re-querying on every event.
   */
  private static boolean lookupIsBot(String userName) {
    try {
      org.openmetadata.schema.entity.teams.User user =
          Entity.getEntityByName(Entity.USER, userName, "isBot", Include.ALL);
      return Boolean.TRUE.equals(user.getIsBot());
    } catch (Exception e) {
      LOG.debug("Could not resolve user entity for actor type detection: {}", userName);
      return false;
    }
  }

  private String extractServiceName(String entityFqn) {
    if (nullOrEmpty(entityFqn)) {
      return null;
    }
    String[] parts = FullyQualifiedName.split(entityFqn);
    return parts.length > 0 ? parts[0] : null;
  }

  private static final int MAX_SEARCH_TEXT_LENGTH = 2000;

  private String buildSearchText(ChangeEvent changeEvent) {
    final String text =
        buildSearchText(
            changeEvent.getUserName(),
            changeEvent.getEntityType(),
            changeEvent.getEntityFullyQualifiedName(),
            changeEvent.getEventType() == null ? null : changeEvent.getEventType().value(),
            changeEvent.getChangeDescription());
    return text == null ? null : text.toLowerCase();
  }

  private String buildSearchText(
      final String userName,
      final String entityType,
      final String fqn,
      final String eventType,
      final ChangeDescription desc) {
    String searchText = null;
    try {
      final StringJoiner joiner = new StringJoiner(" ");
      addIfNotEmpty(joiner, userName);
      addIfNotEmpty(joiner, entityType);
      addIfNotEmpty(joiner, fqn);
      addIfNotEmpty(joiner, extractServiceName(fqn));
      addIfNotEmpty(joiner, eventType);
      if (desc != null) {
        appendFieldChanges(joiner, desc.getFieldsAdded());
        appendFieldChanges(joiner, desc.getFieldsUpdated());
        appendFieldChanges(joiner, desc.getFieldsDeleted());
      }
      // Postgres full-text search reads a dotted FQN (e.g. svc.db.schema.orders) as one or two
      // words, so the asset's own name never matches. Added last, so the length cap trims it first.
      if (!nullOrEmpty(fqn) && fqn.contains(".")) {
        joiner.add(fqn.replace('.', ' '));
      }
      String text = joiner.toString();
      if (text.length() > MAX_SEARCH_TEXT_LENGTH) {
        text = text.substring(0, MAX_SEARCH_TEXT_LENGTH);
      }
      searchText = text.isEmpty() ? null : text;
    } catch (Exception ex) {
      LOG.debug("Failed to build audit search text for {} {}", entityType, fqn, ex);
    }
    return searchText;
  }

  private void appendFieldChanges(StringJoiner joiner, List<FieldChange> fields) {
    if (fields == null) {
      return;
    }
    for (FieldChange field : fields) {
      addIfNotEmpty(joiner, field.getName());
      boolean tagField = field.getName() != null && field.getName().endsWith(FIELD_TAGS);
      addFieldValue(joiner, getFieldValue(field.getNewValue()), tagField);
      addFieldValue(joiner, getFieldValue(field.getOldValue()), tagField);
    }
  }

  // Postgres full-text search reads a dotted tag FQN (e.g. glossary.term) as one word, so tag
  // values also go in with spaces for dots; then the glossary or classification name finds them.
  private void addFieldValue(StringJoiner joiner, String value, boolean tagField) {
    if (!nullOrEmpty(value) && value.length() <= 200) {
      joiner.add(value);
      if (tagField && value.contains(".")) {
        joiner.add(value.replace('.', ' '));
      }
    }
  }

  private void addIfNotEmpty(StringJoiner joiner, String value) {
    if (!nullOrEmpty(value)) {
      joiner.add(value);
    }
  }

  private UUID parseUuid(String value) {
    if (nullOrEmpty(value)) {
      return null;
    }
    try {
      return UUID.fromString(value);
    } catch (IllegalArgumentException ex) {
      LOG.warn("Invalid UUID value: {}", value);
      return null;
    }
  }

  private static final int EXPORT_BATCH_SIZE = 1000;
  private static final long EXPORT_TIMEOUT_MS = 5 * 60 * 1000; // 5 minutes timeout

  /** Functional interface for export progress callbacks. */
  @FunctionalInterface
  public interface ExportProgressCallback {
    void onProgress(int fetched, int total, String message);
  }

  /**
   * Export audit logs in batches to avoid long-running queries that could cause resource
   * contention with concurrent writes. Uses cursor-based pagination for efficient batching.
   *
   * @param readsUserEmails whether the requester reads user emails; otherwise events about users
   *     carry them masked, as in the listing
   * @param progressCallback Optional callback for progress notifications (can be null)
   */
  public int streamExportAsJson(
      OutputStream outputStream,
      String userName,
      String actorType,
      String serviceName,
      String entityType,
      String eventType,
      Long startTs,
      Long endTs,
      String searchTerm,
      int totalLimit,
      boolean readsUserEmails,
      ExportProgressCallback progressCallback)
      throws IOException {

    long startTime = System.currentTimeMillis();
    Writer writer = new OutputStreamWriter(outputStream, StandardCharsets.UTF_8);
    writer.write("[");
    int exported = 0;
    String afterCursor = null;
    int remaining = totalLimit;

    // Count for progress reporting, bounded by the export limit — the caller caps the export at
    // totalLimit anyway, so counting past it is work whose result is thrown away.
    int actualTotal =
        auditLogDAO.count(
            buildBaseCondition(
                userName,
                actorType,
                serviceName,
                entityType,
                null,
                eventType,
                startTs,
                endTs,
                searchTerm,
                null),
            totalLimit,
            userName,
            actorType,
            serviceName,
            entityType,
            null,
            null,
            eventType,
            startTs,
            endTs,
            searchTerm);

    // Send initial progress
    if (progressCallback != null) {
      progressCallback.onProgress(0, actualTotal, "Starting export...");
    }

    int batchNumber = 0;
    while (remaining > 0) {
      // Check timeout
      if (System.currentTimeMillis() - startTime > EXPORT_TIMEOUT_MS) {
        LOG.warn(
            "Export timed out after {} ms, returning {} records fetched so far",
            EXPORT_TIMEOUT_MS,
            exported);
        break;
      }

      int batchSize = Math.min(EXPORT_BATCH_SIZE, remaining);

      ResultList<AuditLogEntry> batch =
          list(
              userName,
              actorType,
              serviceName,
              entityType,
              null, // entityFqn
              eventType,
              startTs,
              endTs,
              searchTerm,
              batchSize,
              null, // before
              afterCursor,
              false, // skip the count — it would re-run once per batch
              readsUserEmails,
              null);

      if (batch.getData().isEmpty()) {
        break;
      }

      for (AuditLogEntry entry : batch.getData()) {
        if (exported > 0) {
          writer.write(",");
        }
        writer.write(JsonUtils.pojoToJson(entry));
        exported++;
      }
      remaining -= batch.getData().size();
      batchNumber++;

      // Send progress update every batch
      if (progressCallback != null) {
        String message =
            String.format(
                "Fetched %d of %d records (batch %d)", exported, actualTotal, batchNumber);
        progressCallback.onProgress(exported, actualTotal, message);
      }

      // Get cursor for next batch
      afterCursor = batch.getPaging().getAfter();
      if (afterCursor == null) {
        break;
      }
    }

    writer.write("]");
    writer.flush();
    return exported;
  }

  public ResultList<AuditLogEntry> list(
      String userName,
      String actorType,
      String serviceName,
      String entityType,
      String entityFqn,
      String eventType,
      Long startTs,
      Long endTs,
      String searchTerm,
      int limitParam,
      String before,
      String after) {
    return list(
        userName,
        actorType,
        serviceName,
        entityType,
        entityFqn,
        eventType,
        startTs,
        endTs,
        searchTerm,
        limitParam,
        before,
        after,
        true);
  }

  /**
   * A page of entries; for a caller who does not read user emails, events about users carry them
   * masked, in the event, its raw JSON and its summary.
   */
  public ResultList<AuditLogEntry> list(
      String userName,
      String actorType,
      String serviceName,
      String entityType,
      String entityFqn,
      String eventType,
      Long startTs,
      Long endTs,
      String searchTerm,
      int limitParam,
      String before,
      String after,
      boolean readsUserEmails) {
    return list(
        userName,
        actorType,
        serviceName,
        entityType,
        entityFqn,
        eventType,
        startTs,
        endTs,
        searchTerm,
        limitParam,
        before,
        after,
        readsUserEmails,
        null);
  }

  /**
   * As above, limited to the rows of one entity when {@code entityId} is set. A name can be held by
   * an entity that no longer exists and by another that took it, and the rows of the two are not
   * the same reader's to see.
   */
  public ResultList<AuditLogEntry> list(
      String userName,
      String actorType,
      String serviceName,
      String entityType,
      String entityFqn,
      String eventType,
      Long startTs,
      Long endTs,
      String searchTerm,
      int limitParam,
      String before,
      String after,
      boolean readsUserEmails,
      UUID entityId) {
    return list(
        new AuditLogFilter(
            userName,
            actorType,
            serviceName,
            entityType,
            entityFqn,
            eventType,
            startTs,
            endTs,
            entityId),
        new PageRequest(limitParam, before, after),
        searchTerm,
        readsUserEmails);
  }

  public record AuditLogFilter(
      String userName,
      String actorType,
      String serviceName,
      String entityType,
      String entityFqn,
      String eventType,
      Long startTs,
      Long endTs,
      UUID entityId) {}

  public record PageRequest(int limit, String before, String after) {
    public PageRequest {
      limit = sanitizeLimit(limit);
    }
  }

  public ResultList<AuditLogEntry> list(
      final AuditLogFilter filters,
      final PageRequest page,
      final String searchTerm,
      final boolean readsUserEmails) {
    return readPage(filters, page, searchTerm, true, readsUserEmails);
  }

  /** Applies current skill and reference permissions before matching or returning audit evidence. */
  public ResultList<AuditLogEntry> listSkillEvents(
      final AuditLogFilter filters,
      final PageRequest page,
      final String searchTerm,
      final ViewPermissionFilter permissions,
      final SecurityContext caller) {
    final ResultList<AuditLogEntry> result;
    if (nullOrEmpty(searchTerm)) {
      result = list(filters, page, null, false);
      showSkillEvents(result.getData(), permissions, caller);
    } else {
      result = searchSkillEvents(filters, page, searchTerm, permissions, caller);
    }
    return result;
  }

  // The stored full-text index contains changes the caller may no longer read. Walk this
  // skill's filtered history in key order and apply the same current-policy view as the response.
  private ResultList<AuditLogEntry> searchSkillEvents(
      final AuditLogFilter filters,
      final PageRequest page,
      final String searchTerm,
      final ViewPermissionFilter permissions,
      final SecurityContext caller) {
    RestUtil.validateCursors(page.before(), page.after());
    final ProjectedPage matches = new ProjectedPage(page);
    final Set<String> terms = searchWords(searchTerm);
    if (!terms.isEmpty()) {
      String after = null;
      do {
        final ResultList<AuditLogEntry> batch =
            readPage(filters, new PageRequest(MAX_PAGE_SIZE, null, after), null, false, false);
        showSkillEvents(batch.getData(), permissions, caller);
        batch.getData().stream()
            .filter(entry -> matchesProjectedText(entry, terms))
            .forEach(matches::add);
        after = batch.getPaging().getAfter();
      } while (after != null && !matches.isComplete());
    }
    return matches.result();
  }

  private static Set<String> searchWords(final String text) {
    return WORD_SEPARATOR
        .splitAsStream(text.toLowerCase(Locale.ROOT))
        .filter(word -> !word.isEmpty())
        .collect(Collectors.toSet());
  }

  private boolean matchesProjectedText(final AuditLogEntry entry, final Set<String> terms) {
    // The envelope remains visible even when a historical event cannot be decoded.
    final ChangeEvent event = entry.getChangeEvent();
    final String text =
        buildSearchText(
            entry.getUserName(),
            entry.getEntityType(),
            entry.getEntityFQN(),
            entry.getEventType(),
            event == null ? null : event.getChangeDescription());
    return text != null && searchWords(text).containsAll(terms);
  }

  private static final class ProjectedPage {
    private final Deque<AuditLogEntry> entries = new ArrayDeque<>();
    private final int limit;
    private final AuditLogCursor before;
    private final AuditLogCursor after;
    private int total;
    private boolean hasNewer;
    private boolean hasOlder;

    private ProjectedPage(final PageRequest page) {
      limit = page.limit();
      before = AuditLogCursor.fromEncoded(page.before());
      after = AuditLogCursor.fromEncoded(page.after());
    }

    private void add(final AuditLogEntry entry) {
      total = Math.min(total + 1, MAX_COUNTED_TOTAL);
      if (after != null && after.compareTo(entry) <= 0) {
        hasNewer = true;
      } else if (before != null && before.compareTo(entry) >= 0) {
        hasOlder = true;
      } else if (entries.size() < limit) {
        entries.addLast(entry);
      } else if (before != null) {
        // Scanning newest first: keep the nearest page of matches above the before cursor.
        entries.removeFirst();
        entries.addLast(entry);
        hasNewer = true;
      } else {
        hasOlder = true;
      }
    }

    private boolean isComplete() {
      return total == MAX_COUNTED_TOTAL && hasOlder;
    }

    private ResultList<AuditLogEntry> result() {
      final String beforeOut =
          hasNewer && !entries.isEmpty() ? AuditLogCursor.encode(entries.getFirst()) : null;
      final String afterOut =
          hasOlder && !entries.isEmpty() ? AuditLogCursor.encode(entries.getLast()) : null;
      return new ResultList<>(List.copyOf(entries), beforeOut, afterOut, total);
    }
  }

  private ResultList<AuditLogEntry> readPage(
      final AuditLogFilter filters,
      final PageRequest page,
      final String searchTerm,
      final boolean countTotal,
      final boolean readsUserEmails) {
    return list(
        filters.userName(),
        filters.actorType(),
        filters.serviceName(),
        filters.entityType(),
        filters.entityFqn(),
        filters.eventType(),
        filters.startTs(),
        filters.endTs(),
        searchTerm,
        page.limit(),
        page.before(),
        page.after(),
        countTotal,
        readsUserEmails,
        filters.entityId());
  }

  private ResultList<AuditLogEntry> list(
      String userName,
      String actorType,
      String serviceName,
      String entityType,
      String entityFqn,
      String eventType,
      Long startTs,
      Long endTs,
      String searchTerm,
      int limitParam,
      String before,
      String after,
      boolean countTotal,
      boolean readsUserEmails,
      UUID entityId) {
    RestUtil.validateCursors(before, after);

    int limit = Math.max(1, limitParam);

    AuditLogCursor beforeCursor = AuditLogCursor.fromEncoded(before);
    AuditLogCursor afterCursor = AuditLogCursor.fromEncoded(after);

    String entityFqnHash = nullOrEmpty(entityFqn) ? null : FullyQualifiedName.buildHash(entityFqn);
    String baseCondition =
        buildBaseCondition(
            userName,
            actorType,
            serviceName,
            entityType,
            entityFqnHash,
            eventType,
            startTs,
            endTs,
            searchTerm,
            entityId);

    List<AuditLogRecord> records;
    boolean isBackward = beforeCursor != null;

    if (isBackward) {
      // Backward pagination: get records before the cursor (newer records)
      String condition = baseCondition + buildBeforeCondition();

      records =
          auditLogDAO.list(
              condition,
              ORDER_ASC,
              ORDER_ASC_QUALIFIED,
              userName,
              actorType,
              serviceName,
              entityType,
              entityFqn,
              entityFqnHash,
              eventType,
              startTs,
              endTs,
              searchTerm,
              beforeCursor.eventTs(),
              beforeCursor.id(),
              limit + 1);

      // Reverse to maintain consistent DESC ordering in response
      records = new java.util.ArrayList<>(records);
      java.util.Collections.reverse(records);
    } else {
      // Forward pagination: get records after the cursor (older records)
      String condition = baseCondition + (afterCursor != null ? buildAfterCondition() : "");

      records =
          auditLogDAO.list(
              condition,
              ORDER_DESC,
              ORDER_DESC_QUALIFIED,
              userName,
              actorType,
              serviceName,
              entityType,
              entityFqn,
              entityFqnHash,
              eventType,
              startTs,
              endTs,
              searchTerm,
              afterCursor != null ? afterCursor.eventTs() : null,
              afterCursor != null ? afterCursor.id() : null,
              limit + 1);
    }

    boolean hasMore = records.size() > limit;
    if (hasMore) {
      if (isBackward) {
        // For backward pagination, remove from the beginning (oldest of the fetched newer records)
        records.remove(0);
      } else {
        // For forward pagination, remove from the end (oldest record)
        records.remove(limit);
      }
    }

    int total =
        countTotal
            ? auditLogDAO.count(
                baseCondition,
                MAX_COUNTED_TOTAL,
                userName,
                actorType,
                serviceName,
                entityType,
                entityFqn,
                entityFqnHash,
                eventType,
                startTs,
                endTs,
                searchTerm)
            : records.size();

    List<AuditLogEntry> resultEntries =
        records.stream().map(record -> toAuditLogEntry(record, readsUserEmails)).toList();

    // Compute cursors for navigation
    String beforeCursorOut = null;
    String afterCursorOut = null;

    if (!resultEntries.isEmpty()) {
      AuditLogEntry first = resultEntries.get(0);
      AuditLogEntry last = resultEntries.get(resultEntries.size() - 1);

      // Before cursor points to the first (newest) record for backward navigation
      if (afterCursor != null || isBackward) {
        beforeCursorOut = AuditLogCursor.encode(first);
      }

      // After cursor points to the last (oldest) record for forward navigation
      if (hasMore || isBackward) {
        afterCursorOut = AuditLogCursor.encode(last);
      }
    }

    return new ResultList<>(resultEntries, beforeCursorOut, afterCursorOut, total);
  }

  private AuditLogEntry toAuditLogEntry(AuditLogRecord record, boolean readsUserEmails) {
    ChangeEvent changeEvent = deserializeChangeEvent(record);
    // Only admins and bots read user emails; the summary is computed from the masked event.
    boolean masked = Entity.APPLICATION.equals(record.getEntityType());
    if (masked) {
      changeEvent = AppAuditProjection.apply(changeEvent);
    } else if (!readsUserEmails && Entity.USER.equals(record.getEntityType())) {
      changeEvent = PIIMasker.maskUserChangeEvent(changeEvent);
      masked = true;
    }

    if (record.getEntityFQN() == null) {
      resolveMissingFqn(record, changeEvent);
    }

    return AuditLogEntry.builder()
        .id(record.getId())
        .changeEventId(parseUuid(record.getChangeEventId()))
        .eventTs(record.getEventTs())
        .eventType(record.getEventType())
        .userName(record.getUserName())
        .actorType(record.getActorType() != null ? record.getActorType() : "USER")
        .impersonatedBy(record.getImpersonatedBy())
        .serviceName(record.getServiceName())
        .entityType(record.getEntityType())
        .entityId(parseUuid(record.getEntityId()))
        .entityFQN(record.getEntityFQN())
        .createdAt(record.getCreatedAt())
        .changeEvent(changeEvent)
        .summary(computeSummary(changeEvent, record))
        .rawEventJson(masked ? maskedEventJson(changeEvent) : record.getEventJson())
        .build();
  }

  /**
   * Shows the entry's change event to its reader as {@code view} shows it, in the event, its raw
   * JSON and its summary. A stored event records what its write stored, so a view filters it for
   * a reader who may not see all of it.
   */
  public void showThrough(final AuditLogEntry entry, final UnaryOperator<ChangeEvent> view) {
    final ChangeEvent stored = entry.getChangeEvent();
    final ChangeEvent shown = stored == null ? null : view.apply(stored);
    if (shown != stored) {
      showEvent(entry, shown);
    }
  }

  /** Projects skill evidence from its recorded ID, including rows whose raw event no longer parses. */
  public void showSkillEvents(
      List<AuditLogEntry> entries, ViewPermissionFilter permissions, SecurityContext caller) {
    final Map<AuditLogEntry, ChangeEvent> skills = new LinkedHashMap<>();
    for (final AuditLogEntry entry : entries) {
      if (Entity.AI_SKILL.equals(entry.getEntityType())) {
        skills.put(entry, recordedSkillEvent(entry));
      }
    }
    if (!skills.isEmpty()) {
      final List<ChangeEvent> events = skills.values().stream().filter(Objects::nonNull).toList();
      AISkillVisibility.redactAuditEvents(events, permissions, caller);
      skills.forEach(this::showEvent);
    }
  }

  private static ChangeEvent recordedSkillEvent(AuditLogEntry entry) {
    final ChangeEvent event = entry.getChangeEvent();
    return event != null
            && Entity.AI_SKILL.equals(event.getEntityType())
            && Objects.equals(entry.getEntityId(), event.getEntityId())
        ? event
        : null;
  }

  private void showEvent(AuditLogEntry entry, ChangeEvent event) {
    entry.setChangeEvent(event);
    entry.setRawEventJson(maskedEventJson(event));
    entry.setSummary(event == null ? entry.getEventType() : computeSummary(event, null));
  }

  // A raw event that did not parse is withheld rather than returned unmasked.
  private static String maskedEventJson(ChangeEvent maskedEvent) {
    return maskedEvent == null ? null : JsonUtils.pojoToJson(maskedEvent);
  }

  /**
   * Fill a missing entity FQN without a per-row database round trip wherever possible. The stored
   * change event normally carries it, and auth events are recorded against the acting user, whose
   * name is the FQN. Only rows written before either held true fall back to a lookup — without this
   * a page of login events cost one query per row on top of the list and count queries.
   */
  private void resolveMissingFqn(AuditLogRecord record, ChangeEvent changeEvent) {
    if (changeEvent != null && !nullOrEmpty(changeEvent.getEntityFullyQualifiedName())) {
      record.setEntityFQN(changeEvent.getEntityFullyQualifiedName());
      return;
    }
    if (isAuthEvent(record.getEventType()) && !nullOrEmpty(record.getUserName())) {
      record.setEntityFQN(record.getUserName());
      if (changeEvent != null) {
        changeEvent.setEntityFullyQualifiedName(record.getUserName());
      }
      return;
    }
    enrichWithResolvedReference(record, changeEvent, resolveEntityReference(record));
  }

  private boolean isAuthEvent(String eventType) {
    return AUTH_EVENT_LOGIN.value().equals(eventType)
        || AUTH_EVENT_LOGOUT.value().equals(eventType);
  }

  /** Compute a human-readable summary of the change event. */
  private String computeSummary(ChangeEvent changeEvent, AuditLogRecord record) {
    if (changeEvent == null) {
      return formatAuthEventSummary(record);
    }

    EventType eventType = changeEvent.getEventType();
    String entityType = changeEvent.getEntityType();
    String entityFqn = changeEvent.getEntityFullyQualifiedName();
    String recursiveSuffix = Boolean.TRUE.equals(changeEvent.getRecursive()) ? " (recursive)" : "";

    switch (eventType) {
      case ENTITY_CREATED:
        return String.format("Created %s: %s", entityType, entityFqn);
      case ENTITY_DELETED:
        return String.format("Deleted %s: %s%s", entityType, entityFqn, recursiveSuffix);
      case ENTITY_SOFT_DELETED:
        return String.format("Soft deleted %s: %s%s", entityType, entityFqn, recursiveSuffix);
      case ENTITY_RESTORED:
        return String.format("Restored %s: %s", entityType, entityFqn);
      case ENTITY_UPDATED:
      case ENTITY_FIELDS_CHANGED:
        return formatChangeDescription(changeEvent.getChangeDescription());
      case USER_LOGIN:
        return "User logged in";
      case USER_LOGOUT:
        return "User logged out";
      default:
        return eventType.value();
    }
  }

  private String formatAuthEventSummary(AuditLogRecord record) {
    String eventType = record.getEventType();
    if (AUTH_EVENT_LOGIN.value().equals(eventType)) {
      return "User logged in";
    } else if (AUTH_EVENT_LOGOUT.value().equals(eventType)) {
      return "User logged out";
    }
    return eventType;
  }

  private String formatChangeDescription(ChangeDescription desc) {
    if (desc == null) {
      return "Entity updated";
    }

    List<String> changes = new ArrayList<>();

    for (FieldChange field : desc.getFieldsAdded()) {
      changes.add(formatFieldChange("Added", field));
    }
    for (FieldChange field : desc.getFieldsUpdated()) {
      changes.add(formatFieldChange("Updated", field));
    }
    for (FieldChange field : desc.getFieldsDeleted()) {
      changes.add(formatFieldChange("Deleted", field));
    }

    if (changes.isEmpty()) {
      return "Entity updated";
    }
    return String.join(", ", changes);
  }

  private String formatFieldChange(String action, FieldChange field) {
    String fieldName = getReadableFieldName(field.getName());
    String value = extractFieldValue(field);
    if (nullOrEmpty(value)) {
      return String.format("%s %s", action, fieldName);
    }
    return String.format("%s %s: %s", action, fieldName, value);
  }

  private String getReadableFieldName(String fieldName) {
    if (nullOrEmpty(fieldName)) {
      return "field";
    }
    // Handle nested field names like "columns.description" or "tags"
    if (fieldName.contains(".")) {
      String[] parts = fieldName.split("\\.");
      return parts[parts.length - 1];
    }
    return fieldName;
  }

  /**
   * Extract a human-readable value from a field change. Reuses the existing formatting logic from
   * {@link AuditFieldValues#getFieldValue}.
   */
  private String extractFieldValue(FieldChange field) {
    Object newValue = field.getNewValue();
    Object oldValue = field.getOldValue();

    // For deletes, use oldValue since newValue will be empty
    Object value = newValue != null ? newValue : oldValue;
    if (value == null) {
      return null;
    }

    // Reuse the existing formatter logic that handles tags, entity references, etc.
    String formattedValue = getFieldValue(value);
    if (nullOrEmpty(formattedValue)) {
      return null;
    }

    // Truncate long values for summary display
    if (formattedValue.length() > 80) {
      return formattedValue.substring(0, 77) + "...";
    }
    return formattedValue;
  }

  private ChangeEvent deserializeChangeEvent(AuditLogRecord record) {
    if (nullOrEmpty(record.getEventJson())) {
      return null;
    }
    try {
      return JsonUtils.readValue(record.getEventJson(), ChangeEvent.class);
    } catch (Exception ex) {
      LOG.warn(
          "Failed to deserialize change event {} stored in audit log",
          record.getChangeEventId(),
          ex);
      return null;
    }
  }

  private EntityReference resolveEntityReference(AuditLogRecord record) {
    if (record.getEntityType() == null) {
      return null;
    }
    try {
      if (record.getEntityFQN() != null) {
        return Entity.getEntityReferenceByName(
            record.getEntityType(), record.getEntityFQN(), Include.NON_DELETED);
      } else if (record.getEntityId() != null) {
        UUID entityId = parseUuid(record.getEntityId());
        if (entityId != null) {
          return Entity.getEntityReferenceById(
              record.getEntityType(), entityId, Include.NON_DELETED);
        }
      }
    } catch (Exception ex) {
      LOG.debug(
          "Failed to resolve entity reference for audit log record {} of type {}",
          record.getId(),
          record.getEntityType(),
          ex);
    }
    return null;
  }

  private void enrichWithResolvedReference(
      AuditLogRecord record, ChangeEvent changeEvent, EntityReference resolvedRef) {
    if (resolvedRef == null) {
      return;
    }
    if (record.getEntityFQN() == null) {
      record.setEntityFQN(resolvedRef.getFullyQualifiedName());
    }
    if (changeEvent != null) {
      if (changeEvent.getEntityFullyQualifiedName() == null) {
        changeEvent.setEntityFullyQualifiedName(resolvedRef.getFullyQualifiedName());
      }
      if (changeEvent.getEntity() == null) {
        changeEvent.setEntity(resolvedRef);
      }
    }
  }

  /**
   * Emit a predicate only for filters that are actually set. The previous
   * {@code (:param IS NULL OR col = :param)} form kept every filter in the plan, so neither MySQL
   * nor PostgreSQL could pick the composite {@code (col, event_ts DESC)} indexes this table has.
   */
  private String buildBaseCondition(
      String userName,
      String actorType,
      String serviceName,
      String entityType,
      String entityFqnHash,
      String eventType,
      Long startTs,
      Long endTs,
      String searchTerm,
      UUID entityId) {
    StringBuilder condition = new StringBuilder("WHERE 1 = 1");
    appendEq(condition, userName, "user_name", "userName");
    appendEq(condition, actorType, "actor_type", "actorType");
    appendEq(condition, serviceName, "service_name", "serviceName");
    appendEq(condition, entityType, "entity_type", "entityType");
    // entity_fqn has no index; its hash does, and the write path always populates both together.
    appendEq(condition, entityFqnHash, "entity_fqn_hash", "entityFQNHASH");
    appendEq(condition, eventType, "event_type", "eventType");
    appendEntityId(condition, entityId);
    if (startTs != null) {
      condition.append(" AND event_ts >= :startTs");
    }
    if (endTs != null) {
      condition.append(" AND event_ts <= :endTs");
    }

    if (!nullOrEmpty(searchTerm)) {
      if (Boolean.TRUE.equals(DatasourceConfig.getInstance().isMySQL())) {
        condition.append(" AND (MATCH(search_text) AGAINST(:searchTerm IN NATURAL LANGUAGE MODE))");
      } else {
        condition.append(
            " AND (to_tsvector('english', coalesce(search_text, '')) @@ plainto_tsquery('english', :searchTerm))");
      }
    }
    return condition.toString();
  }

  /**
   * The id is a {@link UUID}, so the literal holds only hex digits and dashes. The row filter binds
   * no parameter because the listing and its count take a fixed set of them.
   */
  private void appendEntityId(StringBuilder condition, UUID entityId) {
    if (entityId != null) {
      condition.append(" AND entity_id = '").append(entityId).append("'");
    }
  }

  private void appendEq(StringBuilder condition, String value, String column, String param) {
    if (!nullOrEmpty(value)) {
      condition.append(" AND ").append(column).append(" = :").append(param);
    }
  }

  private String buildAfterCondition() {
    return " AND (event_ts < :afterEventTs OR (event_ts = :afterEventTs AND id < :afterId))";
  }

  private String buildBeforeCondition() {
    return " AND (event_ts > :afterEventTs OR (event_ts = :afterEventTs AND id > :afterId))";
  }

  private static final String ORDER_DESC = "ORDER BY event_ts DESC, id DESC";
  private static final String ORDER_ASC = "ORDER BY event_ts ASC, id ASC";
  private static final String ORDER_DESC_QUALIFIED = "ORDER BY a.event_ts DESC, a.id DESC";
  private static final String ORDER_ASC_QUALIFIED = "ORDER BY a.event_ts ASC, a.id ASC";

  private static int sanitizeLimit(int requested) {
    int limit = requested <= 0 ? 25 : requested;
    return Math.min(limit, MAX_PAGE_SIZE);
  }

  /** Cursor for keyset pagination - uses Java 21 record for immutability and conciseness. */
  private record AuditLogCursor(long eventTs, long id) {
    /**
     * Decode an encoded cursor string, handling potential double-encoding issues. The method is
     * robust against: - Single base64 encoding (normal case) - Double base64 encoding (can happen
     * in some API chains) - Invalid/corrupted cursors (returns null instead of throwing)
     */
    static AuditLogCursor fromEncoded(String encoded) {
      if (nullOrEmpty(encoded)) {
        return null;
      }
      try {
        String decoded = encoded;

        // Try to decode and parse, handling potential double-encoding
        // Maximum 3 decode attempts to prevent infinite loops with malformed data
        for (int attempt = 0; attempt < 3; attempt++) {
          // First, try to parse as JSON directly
          CursorPayload payload = tryParsePayload(decoded);
          if (payload != null) {
            return new AuditLogCursor(payload.eventTs(), payload.id());
          }

          // If not valid JSON, try to base64 decode
          String nextDecoded = tryBase64Decode(decoded);
          if (nextDecoded == null || nextDecoded.equals(decoded)) {
            // Decoding failed or didn't change the string - stop trying
            break;
          }
          decoded = nextDecoded;
        }

        LOG.warn(
            "Could not parse audit log cursor after decode attempts: original={}, final={}",
            encoded,
            decoded);
        return null;
      } catch (Exception ex) {
        LOG.warn("Failed to parse audit log cursor {}", encoded, ex);
        return null;
      }
    }

    /** Try to parse a string as CursorPayload JSON. Returns null if parsing fails. */
    private static CursorPayload tryParsePayload(String value) {
      if (nullOrEmpty(value) || !value.trim().startsWith("{")) {
        return null;
      }
      try {
        CursorPayload payload = JsonUtils.readValue(value, CursorPayload.class);
        // Validate that we got valid data
        if (payload != null && payload.eventTs() != null && payload.id() != null) {
          return payload;
        }
      } catch (Exception ignored) {
        // Not valid JSON, return null
      }
      return null;
    }

    /** Try to base64 decode a string. Returns null if decoding fails. */
    private static String tryBase64Decode(String value) {
      if (nullOrEmpty(value)) {
        return null;
      }
      try {
        return RestUtil.decodeCursor(value);
      } catch (Exception ignored) {
        return null;
      }
    }

    int compareTo(final AuditLogEntry entry) {
      final int timeOrder = Long.compare(eventTs, entry.getEventTs());
      return timeOrder != 0 ? timeOrder : Long.compare(id, entry.getId());
    }

    static String encode(final AuditLogEntry entry) {
      return encode(entry.getEventTs(), entry.getId());
    }

    static String encode(Long eventTs, Long id) {
      if (eventTs == null || id == null) {
        return null;
      }
      try {
        return RestUtil.encodeCursor(JsonUtils.pojoToJson(new CursorPayload(eventTs, id)));
      } catch (Exception ex) {
        LOG.warn("Failed to encode audit log cursor for ts {} id {}", eventTs, id, ex);
        return null;
      }
    }
  }

  /** JSON payload for cursor serialization - uses Java 21 record. */
  private record CursorPayload(Long eventTs, Long id) {}
}
