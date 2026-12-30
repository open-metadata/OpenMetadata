package org.openmetadata.service.cache;

import java.util.UUID;
import org.openmetadata.service.util.FullyQualifiedName;

public final class CacheKeys {
  public final String ns;

  public CacheKeys(String keyspace) {
    this.ns = keyspace;
  }

  public String entity(String type, UUID id) {
    return ns + ":e:" + type + ":" + id.toString();
  }

  /**
   * Packed read-bundle key for an entity (relationships + tags in one blob). Uses Redis hash tag
   * braces around the UUID so related keys for the same entity route to the same Redis Cluster
   * slot for MGET/pipelining affinity.
   */
  public String bundle(String type, UUID id) {
    return ns + ":bundle:{" + id.toString() + "}:" + type;
  }

  /**
   * Cached "find my parent via relationship R" lookup — used to serve href assembly without
   * re-reading {@code entity_relationship}. Keyed by the child's id with a Redis hash tag so
   * all parent lookups for the same child route to the same cluster slot.
   */
  public String containerRef(String childType, UUID childId, int relation) {
    return ns + ":parent:{" + childId.toString() + "}:" + childType + ":" + relation;
  }

  public String rel(String type, UUID id, String rel, String dir) {
    return ns + ":rel:" + type + ":" + id.toString() + ":" + rel + ":" + dir;
  }

  public String tags(String type, UUID id) {
    return ns + ":tags:" + type + ":" + id.toString();
  }

  public String ctags(String type, UUID id, String colFqn) {
    String colFqnHash = FullyQualifiedName.buildHash(colFqn);
    return ns + ":ctags:" + type + ":" + id.toString() + ":" + colFqnHash;
  }

  /**
   * Legacy full-JSON by-name key kept for invalidation during rolling upgrades from pods that
   * stored entity JSON directly under {@code :en:}. New writes use {@link #entityIdByName}.
   */
  public String entityByName(String type, String fqn) {
    String fqnHash = FullyQualifiedName.buildHash(fqn);
    return ns + ":en:" + type + ":" + fqnHash;
  }

  /**
   * FQN-to-UUID pointer key for name-based entity lookups. Stores only the 36-char entity UUID
   * instead of duplicating the full entity JSON stored under {@link #entity(String, UUID)}.
   */
  public String entityIdByName(String type, String fqn) {
    String fqnHash = FullyQualifiedName.buildHash(fqn);
    return ns + ":enid:" + type + ":" + fqnHash;
  }

  public String refByName(String type, String fqn) {
    String fqnHash = FullyQualifiedName.buildHash(fqn);
    return ns + ":rn:" + type + ":" + fqnHash;
  }

  public String personaContextMarkdown(UUID personaId, String definitionHash) {
    return ns + ":pctx:" + personaId + ":md:" + definitionHash;
  }

  public String personaContextJson(UUID personaId, String definitionHash) {
    return ns + ":pctx:" + personaId + ":json:" + definitionHash;
  }

  public String personaContextLock(UUID personaId) {
    return ns + ":pctx:lock:" + personaId;
  }

  /**
   * Redis hash holding the current listing-count generation. Its deletion invalidates all
   * filter counts for this entity type, including fills still in flight.
   */
  public String listCount(String entityType) {
    return ns + ":lc:" + entityType;
  }

  /**
   * Cached ancestor chain (topology only) for hierarchical entities, keyed by the descendant's
   * FQN hash. The value is the ordered list of ancestor FQNs.
   *
   * <p><b>What stays fresh:</b> ancestor display names. The {@code List<String>} of FQNs is
   * resolved per-read into {@link org.openmetadata.schema.type.EntityReference}s through
   * {@link #refByName} (the write-through per-entity reference cache, invalidated on every
   * entity write), so an edit to an ancestor's displayName shows up on the next breadcrumb
   * call.
   *
   * <p><b>What does NOT stay fresh:</b> if an ancestor's FQN itself changes (rename), the
   * cached chain still references the old FQN. Hydration drops that entry and the chain
   * comes back shorter until the descendant's own ancestors key expires. There is no
   * reverse index from ancestor → descendant, so we don't proactively invalidate
   * descendants on an ancestor rename — TTL is the backstop.
   *
   * <p><b>Invalidation:</b> descendant-local — each writer drops the key for the FQN it
   * wrote. A rename of the descendant itself is self-healing: the descendant's own FQN
   * changes, so the old key is orphaned and TTL-expires while the new FQN starts cold.
   */
  public String ancestors(String type, String fqn) {
    String fqnHash = FullyQualifiedName.buildHash(fqn);
    return ns + ":anc:" + type + ":" + fqnHash;
  }

  /**
   * Per-parent version stamp for the children-page cache. Bumped on any change to the
   * parent's children list (a child create / update / delete or move). Old page keys
   * (which embed the previous version) become unreachable; they TTL-expire.
   */
  public String childrenVersion(String type, String parentFqn) {
    String fqnHash = FullyQualifiedName.buildHash(parentFqn);
    return ns + ":kidsver:" + type + ":" + fqnHash;
  }

  /**
   * Prefix for cached {@code GET /api/v1/search/query} responses. Per-principal,
   * per-(query+filters+pagination) entries hash-suffixed in {@link CachedSearchLayer}.
   */
  public String search() {
    return ns + ":search";
  }

  /**
   * Cached lineage graph keyed by the root entity. Variants ({@code upstreamDepth},
   * {@code downstreamDepth}, {@code includeDeleted}) are stored as fields of one Redis hash
   * per root — {@link #lineageGraphHash} returns the hash key, this returns the field name.
   * Invalidation is a single {@code DEL hashKey} (O(1)), which matters because it runs on the
   * hot write path. The earlier per-key + SCAN-and-delete scheme was O(N) over the cache
   * keyspace per invalidate and spiked under load.
   */
  public String lineageGraphField(int upstreamDepth, int downstreamDepth, boolean includeDeleted) {
    return "up=" + upstreamDepth + ":down=" + downstreamDepth + ":incDel=" + includeDeleted;
  }

  /**
   * Hash key holding every cached lineage variant for {@code rootId}. The {@code rootId} is
   * still wrapped in Redis hash-tag braces so a Redis Cluster keeps all related keys on the
   * same slot if we ever co-locate other per-root caches.
   */
  public String lineageGraphHash(java.util.UUID rootId) {
    return ns + ":lineage:graph:{" + rootId.toString() + "}";
  }

  /**
   * Hash key holding cached search-lineage graph variants rooted at {@code fqn}. Uses a Redis
   * hash tag around the FQN hash so all operations on one root stay on a single Redis Cluster
   * slot (ADR:2026-10-15-redis-commands-keep-their-keys-in-one-hash-slot). Distinct from
   * {@link #lineageGraphHash(UUID)} (used by {@link CachedLineage} for DB lineage responses).
   */
  public String searchLineageGraphHash(String fqn) {
    return ns + ":lineage:sgraph:{" + FullyQualifiedName.buildHash(fqn) + "}";
  }

  /**
   * Version stamp folded into every cached search-lineage field. Rotating it makes every cached
   * variant of every root unreachable at once; the old fields expire with their hash.
   */
  public String searchLineageGraphVersion() {
    return ns + ":lineage:sgver";
  }

  /** Glob pattern matching all search-lineage graph hash keys in this keyspace. */
  public String searchLineageGraphPattern() {
    return ns + ":lineage:sgraph:*";
  }

  /**
   * Negative cache marker — present means "we looked, this entity doesn't exist." Short TTL so
   * a freshly-created entity isn't shadowed for long. Invalidated on entity create via the
   * {@link Invalidatable} registry.
   */
  public String notFoundById(String type, java.util.UUID id) {
    return ns + ":nx:" + type + ":id:" + id.toString();
  }

  public String notFoundByName(String type, String fqn) {
    return ns + ":nx:" + type + ":fqn:" + FullyQualifiedName.buildHash(fqn);
  }

  /**
   * Cached page of {@code /v1/&lt;entityType&gt;/name/{parentFqn}/children}. Keyed by the
   * parent's FQN hash + the per-parent version + page coordinates so a single version bump
   * orphans every cached page in one shot.
   * The payload namespace separates reads from older servers that stamp pages after their query.
   * Both server versions invalidate the same parent version key.
   *
   * <p>{@code includeTag} (a 1-2 char tag — "nd" / "a" / "d", derived from the
   * {@link org.openmetadata.schema.type.Include} enum value) is part of the key because the
   * page result depends on whether soft-deleted children are included. Without this,
   * toggling the UI's "Deleted" switch would return a stale page from the other side until
   * the version stamp rotates.
   */
  public String childrenPage(
      String type, String parentFqn, String version, int limit, int offset, String includeTag) {
    String fqnHash = FullyQualifiedName.buildHash(parentFqn);
    return ns
        + ":kids2:"
        + type
        + ":"
        + fqnHash
        + ":v"
        + version
        + ":i"
        + includeTag
        + ":l"
        + limit
        + ":o"
        + offset;
  }
}
