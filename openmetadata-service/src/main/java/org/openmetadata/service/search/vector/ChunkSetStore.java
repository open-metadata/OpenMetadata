package org.openmetadata.service.search.vector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.service.apps.bundles.searchIndex.BulkRetryPolicy;
import org.openmetadata.service.search.indexes.ContextMemoryIndex;

/**
 * Each entity's chunk set in one chunk index: chunk 0 carries the header (fingerprint, chunk count
 * and memory filters), and the header's count bounds every chunk id the entity has. This store
 * reads headers in real time, writes and removes a set with chunk 0 written or deleted only over the
 * version that was read, and sends every by-id chunk request with the {@code vector-chunk-request}
 * retry. It decides nothing about when a set is written; {@link AbstractVectorIndexService} does.
 */
final class ChunkSetStore {
  /** Sends one request to the cluster, in the engine's dialect. */
  @FunctionalInterface
  interface ChunkTransport {
    AbstractVectorIndexService.RawResponse perform(String method, String endpoint, String body)
        throws IOException;
  }

  private static final ObjectMapper MAPPER = new ObjectMapper();
  static final String ALREADY_CLOSED_EXCEPTION = "already_closed_exception";
  // By-id chunk reads and bulks are idempotent, so what a busy or briefly unavailable cluster
  // answers is retried with a growing, jittered pause: about 0.2 s, 0.4 s and 0.8 s.
  private static final Retry CHUNK_REQUEST_RETRY =
      Retry.of(
          "vector-chunk-request",
          RetryConfig.custom()
              .maxAttempts(4)
              .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(200, 2, 0.5))
              .retryExceptions(TransientChunkRequestException.class)
              .build());
  private static final Set<Integer> TRANSIENT_STATUSES = Set.of(429, 502, 503, 504);
  private static final int CONFLICT_STATUS = 409;
  private static final int NOT_FOUND_STATUS = 404;
  private static final int HEADER_WRITE_ATTEMPTS = 3;
  // A partial update reads the chunk and writes it back; the engine retries one another writer
  // changed in between, which it can because the fields written do not depend on what was read.
  private static final int UPDATE_CONFLICT_RETRIES = 3;
  private static final String FINGERPRINT_FIELD = "fingerprint";
  private static final String CHUNK_COUNT_FIELD = "chunkCount";
  private static final String INDEX_NOT_FOUND = "index_not_found_exception";
  private static final List<String> CHUNK_HEADER_FIELDS =
      List.of(
          FINGERPRINT_FIELD,
          CHUNK_COUNT_FIELD,
          "docVersion",
          VectorDocBuilder.ACCESS_FINGERPRINT_FIELD,
          VectorDocBuilder.DESCRIPTION_MARKUP_FINGERPRINT_FIELD,
          ContextMemoryIndex.FIELD_STATUS,
          ContextMemoryIndex.FIELD_ANCHOR_ID,
          ContextMemoryIndex.FIELD_MEMORY_SCOPE,
          ContextMemoryIndex.FIELD_MEMORY_TYPE,
          ContextMemoryIndex.FIELD_PINNED);

  private final ChunkTransport transport;
  private final Supplier<String> engineName;

  ChunkSetStore(ChunkTransport transport, Supplier<String> engineName) {
    this.transport = transport;
    this.engineName = engineName;
  }

  /** Header of an entity's chunk set, read from chunk 0. */
  record ChunkHeader(
      String fingerprint,
      int chunkCount,
      int docVersion,
      String status,
      String anchorId,
      MemoryKind memoryKind,
      String accessFingerprint,
      String descriptionMarkupFingerprint) {
    ChunkHeader(
        String fingerprint,
        int chunkCount,
        int docVersion,
        String status,
        String anchorId,
        MemoryKind memoryKind) {
      this(fingerprint, chunkCount, docVersion, status, anchorId, memoryKind, null, null);
    }
  }

  /** The memory kind a chunk was stamped with; filters read it, the fingerprint does not see it. */
  record MemoryKind(String scope, String type, boolean pinned) {
    static MemoryKind of(ContextMemory memory) {
      return new MemoryKind(
          ContextMemoryIndex.memoryScopeValue(memory),
          ContextMemoryIndex.memoryTypeValue(memory),
          Boolean.TRUE.equals(memory.getPinned()));
    }

    static MemoryKind read(JsonNode source) {
      return new MemoryKind(
          source.path(ContextMemoryIndex.FIELD_MEMORY_SCOPE).asText(null),
          source.path(ContextMemoryIndex.FIELD_MEMORY_TYPE).asText(null),
          source.path(ContextMemoryIndex.FIELD_PINNED).asBoolean(false));
    }
  }

  /** The version a document was read at, so a write can refuse to replace a newer one. */
  record DocVersion(long seqNo, long primaryTerm) {
    static DocVersion of(JsonNode doc) {
      return new DocVersion(doc.path("_seq_no").asLong(), doc.path("_primary_term").asLong());
    }
  }

  /**
   * What an index stores for one parent, read in real time: chunk 0's header and the version it
   * was read at. {@link #NONE} when the index does not exist, so it stores nothing.
   */
  record StoredChunks(ChunkHeader header, DocVersion headerVersion) {
    static final StoredChunks NONE = new StoredChunks(null, null);

    /** The header's bound: every chunk id the parent has is below it. */
    int count() {
      return header == null ? 0 : header.chunkCount();
    }
  }

  /**
   * One realtime multi-get of chunk 0's header fields. It sees writes no refresh has made
   * searchable. A read the cluster answers as busy or unavailable, or not at all, or with an error
   * for the document, is retried; one that still fails throws, so no caller mistakes a header it
   * could not read for a missing one: a write would lower the bound, and a delete would leave
   * chunks behind and report success.
   */
  StoredChunks readStoredChunks(String indexName, String parentId) {
    return readStoredChunks(indexName, List.of(parentId)).get(parentId);
  }

  /** One realtime multi-get of the headers of {@code parentIds}, as above. */
  Map<String, StoredChunks> readStoredChunks(String indexName, List<String> parentIds) {
    JsonNode docs =
        sendChunkRequest(
            "/" + indexName + "/_mget",
            storedChunksRequest(parentIds),
            response -> readHeaderDocs(indexName, parentIds.size(), response));
    Map<String, StoredChunks> stored = new LinkedHashMap<>();
    for (int i = 0; i < parentIds.size(); i++) {
      JsonNode doc = docs.path(i);
      stored.put(parentIds.get(i), isMissingIndex(doc) ? StoredChunks.NONE : storedChunks(doc));
    }
    return stored;
  }

  private static StoredChunks storedChunks(JsonNode doc) {
    ChunkHeader header = chunkHeader(doc);
    return new StoredChunks(header, header == null ? null : DocVersion.of(doc));
  }

  private static String storedChunksRequest(List<String> parentIds) {
    ObjectNode body = MAPPER.createObjectNode();
    ArrayNode docs = body.putArray("docs");
    for (String parentId : parentIds) {
      ObjectNode header = docs.addObject().put("_id", parentId + "_0");
      header.putObject("_source").set("includes", MAPPER.valueToTree(CHUNK_HEADER_FIELDS));
    }
    return body.toString();
  }

  private static boolean isMissingIndex(JsonNode doc) {
    return INDEX_NOT_FOUND.equals(doc.path("error").path("type").asText());
  }

  // A shard that cannot answer for a document reports it on the document, inside a 200. Documents
  // come back in the order they were asked for, so an answer with fewer of them is not read.
  private static JsonNode readHeaderDocs(String indexName, int requested, JsonNode response) {
    JsonNode docs = response.path("docs");
    if (docs.size() < requested) {
      throw new TransientChunkRequestException(
          "Read " + docs.size() + " of " + requested + " chunk headers in " + indexName, null);
    }
    for (JsonNode doc : docs) {
      if (!isMissingIndex(doc) && !doc.path("found").isBoolean()) {
        throw new TransientChunkRequestException(
            "Could not read chunk " + doc.path("_id").asText() + " in " + indexName + ": " + doc,
            null);
      }
    }
    return docs;
  }

  private static ChunkHeader chunkHeader(JsonNode doc) {
    JsonNode source = doc.path("_source");
    return doc.path("found").asBoolean()
        ? new ChunkHeader(
            source.path("fingerprint").asText(null),
            source.path(CHUNK_COUNT_FIELD).asInt(0),
            source.path("docVersion").asInt(0),
            source.path(ContextMemoryIndex.FIELD_STATUS).asText(null),
            source.path(ContextMemoryIndex.FIELD_ANCHOR_ID).asText(null),
            MemoryKind.read(source),
            source.path(VectorDocBuilder.ACCESS_FINGERPRINT_FIELD).asText(null),
            source.path(VectorDocBuilder.DESCRIPTION_MARKUP_FINGERPRINT_FIELD).asText(null))
        : null;
  }

  /**
   * Overwrites chunk ids {@code 0..N-1} and deletes the trailing stale ids {@code N..count-1} left
   * behind by a shrinking body; an empty set removes the parent's chunks. Deletes are by id, so they
   * do not depend on search visibility of prior writes. Chunk 0 is written or deleted only over the
   * version that was read, so of two writers racing on one parent the later one reads the header
   * the other left and applies its set over it, and no write lowers the bound below ids another
   * wrote.
   */
  void replaceChunks(
      String indexName, String parentId, List<Map<String, Object>> chunkDocs, StoredChunks stored)
      throws IOException {
    StoredChunks current = stored;
    boolean replaced = false;
    for (int attempt = 1; !replaced; attempt++) {
      try {
        replaceChunksOver(indexName, parentId, chunkDocs, current);
        replaced = true;
      } catch (ChunkHeaderConflictException conflict) {
        current = rereadAfterConflict(indexName, parentId, chunkDocs, attempt, conflict);
      }
    }
  }

  private void replaceChunksOver(
      String indexName, String parentId, List<Map<String, Object>> chunkDocs, StoredChunks stored)
      throws IOException {
    if (chunkDocs.isEmpty()) {
      removeChunkSet(indexName, parentId, stored);
    } else {
      writeChunkSet(indexName, parentId, chunkDocs, stored);
    }
  }

  private StoredChunks rereadAfterConflict(
      String indexName,
      String parentId,
      List<Map<String, Object>> chunkDocs,
      int attempt,
      ChunkHeaderConflictException conflict)
      throws IOException {
    StoredChunks current = readStoredChunks(indexName, parentId);
    if (attempt >= HEADER_WRITE_ATTEMPTS) {
      String gaveUp = "Chunk 0 of " + parentId + " in " + indexName + " changed under " + attempt;
      IllegalStateException failure = new IllegalStateException(gaveUp + " writes", conflict);
      if (!chunkDocs.isEmpty()) {
        markForRewrite(indexName, parentId, chunkDocs, current, failure);
      }
      throw failure;
    }
    return current;
  }

  /**
   * A writer that gives up has already sent the other chunks and the trailing deletes, over the set
   * of whoever wrote chunk 0 last. That header would still claim a current set, so the next update
   * would rewrite nothing. Chunk 0 is written again without its fingerprint and with a count that
   * covers both sets, as {@link #reserveChunkIds} does, so a trim or delete reaches every id and
   * the next update writes the set again.
   */
  private void markForRewrite(
      String indexName,
      String parentId,
      List<Map<String, Object>> chunkDocs,
      StoredChunks current,
      IllegalStateException failure)
      throws IOException {
    Map<String, Object> pending = new LinkedHashMap<>(chunkDocs.getFirst());
    pending.remove(FINGERPRINT_FIELD);
    pending.put(CHUNK_COUNT_FIELD, Math.max(current.count(), chunkDocs.size()));
    try {
      writeHeader(indexName, parentId, pending, current.headerVersion());
    } catch (RuntimeException notMarked) {
      failure.addSuppressed(notMarked);
    }
  }

  /**
   * Chunk 0 carries the header the next update compares against, and a bulk request is not atomic.
   * So the other chunks and the trailing deletes go first, and chunk 0 follows only when they all
   * succeeded: a rejected chunk leaves the old header, and the next update writes the set again.
   *
   * <p>The header's {@code chunkCount} is also the bound every trim and delete trusts: no chunk id
   * at or past it may be stored. A write that adds ids past the bound first raises it, see {@link
   * #reserveChunkIds}.
   */
  private void writeChunkSet(
      String indexName, String parentId, List<Map<String, Object>> chunkDocs, StoredChunks stored)
      throws IOException {
    DocVersion headerVersion = stored.headerVersion();
    if (chunkDocs.size() > Math.max(stored.count(), 1)) {
      headerVersion = reserveChunkIds(indexName, parentId, chunkDocs.getFirst(), headerVersion);
    }
    StringBuilder bodyChunks = new StringBuilder();
    for (int i = 1; i < chunkDocs.size(); i++) {
      appendChunkIndex(
          bodyChunks, indexName, parentId + "_" + i, chunkDocs.get(i), WriteCondition.ANY);
    }
    appendChunkDeletes(bodyChunks, indexName, parentId, chunkDocs.size(), stored.count());
    sendChunkBulk(indexName, parentId, bodyChunks);
    writeHeader(indexName, parentId, chunkDocs.getFirst(), headerVersion);
  }

  /**
   * Writes chunk 0 with the new {@code chunkCount} and no fingerprint before the ids past the old
   * bound. A write that then stops part way leaves a header that covers every id it wrote, so a
   * later trim or delete reaches them, and that no update reads as current, so the next one writes
   * the set again.
   */
  private DocVersion reserveChunkIds(
      String indexName, String parentId, Map<String, Object> header, DocVersion expected)
      throws IOException {
    Map<String, Object> pending = new LinkedHashMap<>(header);
    pending.remove(FINGERPRINT_FIELD);
    return writeHeader(indexName, parentId, pending, expected);
  }

  /** Writes chunk 0 over {@code expected}, or as a new document when there was none. */
  private DocVersion writeHeader(
      String indexName, String parentId, Map<String, Object> header, DocVersion expected)
      throws IOException {
    StringBuilder bulk = new StringBuilder();
    appendChunkIndex(bulk, indexName, parentId + "_0", header, WriteCondition.over(expected));
    return DocVersion.of(sendHeaderBulk(indexName, parentId, bulk));
  }

  /**
   * Deletes every chunk of a parent, by id up to the header's bound: the chunks past chunk 0, then
   * chunk 0, so a delete that stops part way keeps the header and its bound for the retry. Ids are
   * deleted in real time, so writes no refresh has made searchable go too.
   */
  private void removeChunkSet(String indexName, String parentId, StoredChunks stored) {
    StringBuilder trailing = new StringBuilder();
    appendChunkDeletes(trailing, indexName, parentId, 1, stored.count());
    sendChunkBulk(indexName, parentId, trailing);
    if (stored.header() != null) {
      StringBuilder header = new StringBuilder();
      appendChunkDelete(header, indexName, parentId + "_0", stored.headerVersion());
      sendHeaderBulk(indexName, parentId, header);
    }
  }

  /** What a chunk write may replace: anything, nothing, or one version of the document. */
  private record WriteCondition(String action, DocVersion version) {
    static final WriteCondition ANY = new WriteCondition("index", null);

    /** A write over the version read, or of a new document when none was stored. */
    static WriteCondition over(DocVersion version) {
      return new WriteCondition(version == null ? "create" : "index", version);
    }
  }

  private static void appendChunkIndex(
      StringBuilder bulk,
      String indexName,
      String id,
      Map<String, Object> doc,
      WriteCondition condition)
      throws IOException {
    ObjectNode meta = chunkActionMeta(indexName, id, condition.version());
    ObjectNode action = MAPPER.createObjectNode();
    action.set(condition.action(), meta);
    bulk.append(action.toString()).append('\n');
    bulk.append(MAPPER.writeValueAsString(doc)).append('\n');
  }

  /**
   * The fields to write over every stored chunk of one parent, below its header's bound, with the
   * version chunk 0 was read at.
   */
  record ChunkFieldsUpdate(
      String parentId, int chunkCount, DocVersion headerVersion, Map<String, Object> fields) {}

  /**
   * Writes each update's fields over the parent's stored chunks and leaves the rest of every chunk,
   * its text and vector included, as it is. A null value clears the field.
   *
   * <p>Chunk 0 records the access fingerprint the next update compares against, and a bulk is not
   * atomic, so the other chunks go first and chunk 0 follows only for the parents whose other
   * chunks all took the update, as {@link #writeChunkSet} orders a full write. The engine retries an
   * other chunk that a writer changed between its read and its write. Chunk 0 is updated only over
   * the version that was read: one another writer changed since is left as that writer wrote it,
   * and its parent is returned, to be read again and compared. A chunk deleted since its header was
   * read is skipped. Any other item failure throws, after the headers of the parents that succeeded
   * are written.
   *
   * <p>The other chunks of a parent whose chunk 0 conflicted may by then hold this update's values
   * under the other writer's header, so that header's access fingerprint is cleared before anything
   * throws: every later rewrite, retry or update then sees the set as stale and writes all of it.
   */
  Set<String> updateChunkFields(String indexName, List<ChunkFieldsUpdate> updates)
      throws IOException {
    String label = updates.size() + " parents";
    List<JsonNode> failures = new ArrayList<>(updateOtherChunks(indexName, label, updates));
    Set<String> failedParents = parentIdsOf(failures);
    List<JsonNode> headerItems =
        updateHeaders(
            indexName,
            label,
            updates.stream().filter(update -> !failedParents.contains(update.parentId())).toList());
    Set<String> conflicted =
        parentIdsOf(headerItems.stream().filter(ChunkSetStore::isConflict).toList());
    markAccessStale(indexName, label, conflicted);
    failedFieldUpdates(headerItems).stream()
        .filter(item -> !isConflict(item))
        .forEach(failures::add);
    failOnItemErrors(indexName, label, failures);
    return conflicted;
  }

  /**
   * Clears the access fingerprint of each parent's chunk 0 whatever its version, so no header
   * claims access fields its other chunks may not hold. A chunk 0 deleted meanwhile is skipped.
   */
  private void markAccessStale(String indexName, String label, Set<String> parentIds)
      throws IOException {
    StringBuilder bulk = new StringBuilder();
    for (String parentId : parentIds) {
      ObjectNode meta = chunkActionMeta(indexName, parentId + "_0", null);
      ObjectNode action = MAPPER.createObjectNode();
      action.set("update", meta.put("retry_on_conflict", UPDATE_CONFLICT_RETRIES));
      bulk.append(action.toString()).append('\n');
      Map<String, Object> cleared = new HashMap<>();
      cleared.put(VectorDocBuilder.ACCESS_FINGERPRINT_FIELD, null);
      bulk.append(MAPPER.writeValueAsString(Map.of("doc", cleared))).append('\n');
    }
    failOnItemErrors(
        indexName, label, failedFieldUpdates(sendFieldUpdates(indexName, label, bulk)));
  }

  /** The failed items of the updates of every chunk but chunk 0. */
  private List<JsonNode> updateOtherChunks(
      String indexName, String label, List<ChunkFieldsUpdate> updates) throws IOException {
    StringBuilder bulk = new StringBuilder();
    for (ChunkFieldsUpdate update : updates) {
      for (int i = 1; i < update.chunkCount(); i++) {
        ObjectNode meta = chunkActionMeta(indexName, update.parentId() + "_" + i, null);
        appendChunkUpdate(bulk, meta.put("retry_on_conflict", UPDATE_CONFLICT_RETRIES), update);
      }
    }
    return failedFieldUpdates(sendFieldUpdates(indexName, label, bulk));
  }

  /** Every item of the updates of chunk 0, each over the version it was read at. */
  private List<JsonNode> updateHeaders(
      String indexName, String label, List<ChunkFieldsUpdate> updates) throws IOException {
    StringBuilder bulk = new StringBuilder();
    for (ChunkFieldsUpdate update : updates) {
      String id = update.parentId() + "_0";
      appendChunkUpdate(bulk, chunkActionMeta(indexName, id, update.headerVersion()), update);
    }
    return sendFieldUpdates(indexName, label, bulk);
  }

  private static boolean isConflict(JsonNode item) {
    return item.path("status").asInt() == CONFLICT_STATUS;
  }

  private List<JsonNode> sendFieldUpdates(String indexName, String label, StringBuilder bulk) {
    return bulk.isEmpty() ? List.of() : bulkItems(sendBulk(indexName, label, bulk));
  }

  // A chunk deleted since its header was read went with its parent's set; that is not a failure.
  private static List<JsonNode> failedFieldUpdates(List<JsonNode> items) {
    return items.stream()
        .filter(item -> item.has("error") && item.path("status").asInt() != NOT_FOUND_STATUS)
        .toList();
  }

  private static Set<String> parentIdsOf(List<JsonNode> items) {
    Set<String> parentIds = new LinkedHashSet<>();
    for (JsonNode item : items) {
      String chunkId = item.path("_id").asText();
      parentIds.add(chunkId.substring(0, chunkId.lastIndexOf('_')));
    }
    return parentIds;
  }

  private static void appendChunkUpdate(
      StringBuilder bulk, ObjectNode meta, ChunkFieldsUpdate update) throws IOException {
    ObjectNode action = MAPPER.createObjectNode();
    action.set("update", meta);
    bulk.append(action.toString()).append('\n');
    bulk.append(MAPPER.writeValueAsString(Map.of("doc", update.fields()))).append('\n');
  }

  /** {@code expected} null deletes whatever is stored; a version deletes only that version. */
  static void appendChunkDelete(
      StringBuilder bulk, String indexName, String id, DocVersion expected) {
    ObjectNode meta = chunkActionMeta(indexName, id, expected);
    ObjectNode action = MAPPER.createObjectNode();
    action.set("delete", meta);
    bulk.append(action.toString()).append('\n');
  }

  private static ObjectNode chunkActionMeta(String indexName, String id, DocVersion expected) {
    ObjectNode meta = MAPPER.createObjectNode().put("_index", indexName).put("_id", id);
    if (expected != null) {
      meta.put("if_seq_no", expected.seqNo()).put("if_primary_term", expected.primaryTerm());
    }
    return meta;
  }

  static void appendChunkDeletes(
      StringBuilder bulk, String indexName, String parentId, int fromIndex, int toExclusive) {
    for (int i = fromIndex; i < toExclusive; i++) {
      appendChunkDelete(bulk, indexName, parentId + "_" + i, null);
    }
  }

  private void sendChunkBulk(String indexName, String parentId, StringBuilder bulk) {
    if (!bulk.isEmpty()) {
      failOnItemErrors(indexName, parentId, bulkItems(sendBulk(indexName, parentId, bulk)));
    }
  }

  /** The one item of a chunk 0 write or delete, which a newer version of chunk 0 refuses. */
  private JsonNode sendHeaderBulk(String indexName, String parentId, StringBuilder bulk) {
    List<JsonNode> items = bulkItems(sendBulk(indexName, parentId, bulk));
    if (items.isEmpty()) {
      throw new IllegalStateException(
          "Chunk 0 write for " + parentId + " into " + indexName + " was answered with no item");
    }
    JsonNode item = items.getFirst();
    if (item.path("status").asInt() == CONFLICT_STATUS) {
      throw new ChunkHeaderConflictException(
          "Chunk 0 of " + parentId + " in " + indexName + " changed since it was read");
    }
    failOnItemErrors(indexName, parentId, List.of(item));
    return item;
  }

  /**
   * Deletes {@code chunks} by id, each only at the version it was read at: a chunk written since
   * then belongs to a newer set and stays.
   */
  void deleteChunksUnlessRewritten(
      String indexName, String parentId, Map<String, DocVersion> chunks) {
    StringBuilder bulk = new StringBuilder();
    chunks.forEach((id, version) -> appendChunkDelete(bulk, indexName, id, version));
    List<JsonNode> failures =
        bulkItems(sendBulk(indexName, parentId, bulk)).stream()
            .filter(item -> item.path("status").asInt() != CONFLICT_STATUS)
            .toList();
    failOnItemErrors(indexName, parentId, failures);
  }

  private JsonNode sendBulk(String indexName, String parentId, StringBuilder bulk) {
    return sendChunkRequest(
        "/_bulk", bulk.toString(), response -> retryRejectedItems(indexName, parentId, response));
  }

  /**
   * The bulk API reports per-item failures (rejected executions under load, mapping conflicts) as
   * HTTP 200 with {@code errors:true}, exactly the failure class a heavy reindex produces. An item
   * the cluster turned away for capacity is retried with the whole bulk, which is by id and so safe
   * to send again. ADR:2026-11-24-bulk-items-rejected-for-capacity-are-re-sent
   */
  private static JsonNode retryRejectedItems(String indexName, String parentId, JsonNode response) {
    boolean rejected =
        bulkItems(response).stream()
            .anyMatch(
                item ->
                    BulkRetryPolicy.isCapacityRejection(
                        item.path("status").asInt(), item.path("error").toString()));
    if (rejected) {
      throw new TransientChunkRequestException(
          "Bulk chunk write for "
              + parentId
              + " into "
              + indexName
              + " had rejected items: "
              + firstBulkItemErrors(bulkItems(response)),
          null);
    }
    return response;
  }

  private static List<JsonNode> bulkItems(JsonNode response) {
    List<JsonNode> items = new ArrayList<>();
    for (JsonNode item : response.path("items")) {
      BULK_ACTIONS.stream()
          .map(item::path)
          .filter(JsonNode::isObject)
          .findFirst()
          .ifPresent(items::add);
    }
    return items;
  }

  /**
   * Silently accepting item failures would leave holes with no log trail; throwing surfaces them to
   * the callers' catch-and-log so a partially-written entity is at least visible in the logs.
   */
  private static void failOnItemErrors(String indexName, String parentId, List<JsonNode> items) {
    if (items.stream().anyMatch(item -> item.has("error"))) {
      throw new IllegalStateException(
          "Bulk chunk write for "
              + parentId
              + " into "
              + indexName
              + " had item failures: "
              + firstBulkItemErrors(items));
    }
  }

  private static StringBuilder firstBulkItemErrors(List<JsonNode> items) {
    StringBuilder reasons = new StringBuilder();
    items.stream()
        .filter(item -> item.has("error"))
        .limit(3)
        .forEach(
            item ->
                reasons
                    .append(item.path("status").asInt())
                    .append(' ')
                    .append(item.path("error").path("type").asText("?"))
                    .append(": ")
                    .append(item.path("error").path("reason").asText("?"))
                    .append("; "));
    return reasons;
  }

  private static final List<String> BULK_ACTIONS = List.of("index", "delete", "create", "update");

  /** The items of one bulk of chunk deletes or writes, sent as every chunk request is. */
  List<JsonNode> sendBulkItems(String indexName, String label, String body) {
    return bulkItems(sendBulk(indexName, label, new StringBuilder(body)));
  }

  /**
   * Sends one by-id chunk request (a multi-get, a bulk or a search) and retries what a busy or
   * briefly unavailable cluster answers: 429, 502, 503 and 504, no response at all, and whatever
   * {@code accept} finds transient in the answer. These requests are idempotent, so sending one
   * again is safe. A request still failing after the last attempt throws.
   */
  private JsonNode sendChunkRequest(String endpoint, String body, UnaryOperator<JsonNode> accept) {
    return CHUNK_REQUEST_RETRY.executeSupplier(
        () -> accept.apply(chunkRequestAttempt(endpoint, body)));
  }

  private JsonNode chunkRequestAttempt(String endpoint, String body) {
    AbstractVectorIndexService.RawResponse response = performChunkRequest(endpoint, body);
    String answer = bodyOrEmptyObject(response);
    String failure =
        engineName.get() + " chunk request " + endpoint + " answered " + response.status() + ": ";
    if (isTransient(response)) {
      throw new TransientChunkRequestException(failure + answer, null);
    }
    if (response.status() >= 400) {
      throw new IllegalStateException(failure + answer);
    }
    return parseChunkResponse(endpoint, answer);
  }

  private AbstractVectorIndexService.RawResponse performChunkRequest(String endpoint, String body) {
    AbstractVectorIndexService.RawResponse response;
    try {
      response = transport.perform("POST", endpoint, body);
    } catch (IOException e) {
      throw new TransientChunkRequestException(
          engineName.get() + " chunk request " + endpoint + " got no response", e);
    }
    return response;
  }

  private static boolean isTransient(AbstractVectorIndexService.RawResponse response) {
    return TRANSIENT_STATUSES.contains(response.status())
        || response.status() >= 500
            && bodyOrEmptyObject(response).contains(ALREADY_CLOSED_EXCEPTION);
  }

  private static JsonNode parseChunkResponse(String endpoint, String answer) {
    try {
      return MAPPER.readTree(answer);
    } catch (IOException e) {
      // Conservative: an unparseable 200 could be hiding item failures, and in a staged
      // generation silently accepting it becomes a chunk drop at promotion.
      throw new IllegalStateException(
          "Chunk request " + endpoint + " got an unparseable answer", e);
    }
  }

  /**
   * A shard that fails or a search that times out still answers 200 with what the other shards
   * found. The heal would then miss chunks and record the index as healed, so such an answer is
   * retried like a busy cluster.
   */
  private static JsonNode requireEveryShard(String index, JsonNode response) {
    if (VectorSearchCompleteness.isPartial(response)) {
      throw new TransientChunkRequestException(
          "Search of " + index + " answered without every shard: " + response.path("_shards"),
          null);
    }
    return response;
  }

  /** A search every shard answered in full; a partial or timed out answer is retried, then throws. */
  JsonNode searchEveryShard(String index, String body) {
    return sendChunkRequest(
        "/" + index + "/_search", body, response -> requireEveryShard(index, response));
  }

  /** A chunk request the cluster did not answer, or answered as too busy or unavailable. */
  private static String bodyOrEmptyObject(AbstractVectorIndexService.RawResponse response) {
    return Objects.requireNonNullElse(response.body(), "{}");
  }

  private static final class TransientChunkRequestException extends RuntimeException {
    private TransientChunkRequestException(String message, Throwable cause) {
      super(message, cause);
    }
  }

  /** Chunk 0 changed since it was read: another writer or delete went first. */
  private static final class ChunkHeaderConflictException extends RuntimeException {
    private ChunkHeaderConflictException(String message) {
      super(message);
    }
  }
}
