package org.openmetadata.service.search;

import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.commons.lang3.tuple.Pair;
import org.openmetadata.schema.api.entityRelationship.SearchSchemaEntityRelationshipResult;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.service.security.listaccess.AccessScope;

/**
 * Interface for entity management operations in search.
 * This interface defines methods for creating, updating, and deleting entities
 * in Elasticsearch/OpenSearch indices.
 */
public interface EntityManagementClient {

  /**
   * Creates or updates an entity in the specified index.
   *
   * @param indexName the name of the index
   * @param docId the document ID
   * @param doc the document content as JSON string
   */
  void createEntity(String indexName, String docId, String doc) throws IOException;

  /**
   * Creates or updates multiple entities in the specified index.
   *
   * @param indexName the name of the index
   * @param docsAndIds list of document ID and content pairs
   * @throws IOException if there's an error during bulk operation
   */
  void createEntities(String indexName, List<Map<String, String>> docsAndIds) throws IOException;

  /**
   * Writes documents to a staged index. Returns only when every bulk item was acknowledged.
   * Refresh and promotion are the caller's responsibility.
   */
  default void writeRebuildBatch(String indexName, Map<String, Map<String, Object>> documents)
      throws IOException {
    throw new UnsupportedOperationException("Staged bulk writes are not supported");
  }

  /**
   * Creates or updates a time series entity in the specified index.
   *
   * @param indexName the name of the index
   * @param docId the document ID
   * @param doc the document content as JSON string
   */
  void createTimeSeriesEntity(String indexName, String docId, String doc) throws IOException;

  /**
   * Deletes an entity from the specified index.
   *
   * @param indexName the name of the index
   * @param docId the document ID to delete
   */
  void deleteEntity(String indexName, String docId) throws IOException;

  /**
   * Deletes entities from indices based on field values.
   *
   * @param indexNames the list of index names
   * @param fieldAndValue list of field-value pairs to match for deletion
   */
  void deleteEntityByFields(List<String> indexNames, List<Pair<String, String>> fieldAndValue)
      throws IOException;

  /**
   * Deletes entities from an index by FQN prefix.
   *
   * @param indexName the name of the index
   * @param fqnPrefix the FQN prefix to match for deletion
   */
  void deleteEntityByFQNPrefix(String indexName, String fqnPrefix) throws IOException;

  /**
   * Deletes entities from an index using a script query.
   *
   * @param indexName the name of the index
   * @param scriptTxt the script text for the deletion query
   * @param params the parameters for the script
   */
  void deleteByScript(String indexName, String scriptTxt, Map<String, Object> params)
      throws IOException;

  /**
   * Soft deletes or restores an entity using a script update.
   *
   * @param indexName the name of the index
   * @param docId the document ID to update
   * @param scriptTxt the script text for the update operation
   */
  void softDeleteOrRestoreEntity(String indexName, String docId, String scriptTxt)
      throws IOException;

  /**
   * Soft deletes or restores child entities using a script update.
   *
   * <p>The script must give the same result when it runs twice on a document: documents a
   * concurrent write held are retried by running the query again ({@link
   * UpdateByQueryReconciler}).
   *
   * @param indexNames the list of index names
   * @param scriptTxt the script text for the update operation
   * @param fieldAndValue list of field-value pairs to match for the update
   */
  void softDeleteOrRestoreChildren(
      List<String> indexNames, String scriptTxt, List<Pair<String, String>> fieldAndValue)
      throws IOException;

  /**
   * Updates an entity using a script with parameters.
   *
   * @param indexName the index name
   * @param docId the document ID
   * @param doc the document parameters for the script
   * @param scriptTxt the script text for the update
   */
  void updateEntity(String indexName, String docId, Map<String, Object> doc, String scriptTxt);

  /**
   * Updates child entities matching field and value with a script.
   *
   * @param indexName the index name
   * @param fieldAndValue field-value pair to match documents
   * @param updates pair of script text and parameters
   */
  void updateChildren(
      String indexName,
      Pair<String, String> fieldAndValue,
      Pair<String, Map<String, Object>> updates);

  /**
   * Updates child entities matching field and value with a script across multiple indices.
   *
   * @param indexNames list of index names
   * @param fieldAndValue field-value pair to match documents
   * @param updates pair of script text and parameters
   */
  void updateChildren(
      List<String> indexNames,
      Pair<String, String> fieldAndValue,
      Pair<String, Map<String, Object>> updates)
      throws IOException;

  /**
   * What a background child update reported, read without waiting for it to finish. A failure is
   * not {@code replayable} when replaying the same script on the same documents would fail the same
   * way: a script the engine could not compile or run (ADR:2026-11-03-a-failed-background-propagation-is-replayed).
   */
  record ChildUpdateStatus(boolean finished, String failure, boolean replayable) {
    private static final String SCRIPT_ERROR = "script_exception";
    // A compile the engine refused because its compile-rate limit was spent succeeds once the limit
    // refills: circuit_breaking_exception on OpenSearch, general_script_exception caused by it on
    // Elasticsearch.
    private static final String COMPILE_LIMIT_REACHED = "circuit_breaking_exception";

    public ChildUpdateStatus(boolean finished, String failure) {
      this(finished, failure, true);
    }

    public static ChildUpdateStatus running() {
      return new ChildUpdateStatus(false, null);
    }

    public static ChildUpdateStatus succeeded() {
      return new ChildUpdateStatus(true, null);
    }

    /** A finished task's failure, given every error type in its error's cause chain. */
    public static ChildUpdateStatus failedWith(String failure, Set<String> errorTypes) {
      boolean scriptError =
          errorTypes.contains(SCRIPT_ERROR) && !errorTypes.contains(COMPILE_LIMIT_REACHED);
      return new ChildUpdateStatus(true, failure, !scriptError);
    }

    public boolean failed() {
      return finished && failure != null;
    }

    /**
     * Why a finished task is incomplete when it proceeded past version conflicts: each conflict is
     * a document a concurrent write changed after the task read it, which the task left as it was.
     */
    public static String skippedOnVersionConflicts(long versionConflicts) {
      return "%d version conflict(s)".formatted(versionConflicts);
    }

    /**
     * Why a finished task is incomplete when it was cancelled, by an operator or because its node
     * shut down: it stopped part of the way through, and the engine still reports it completed.
     */
    public static String cancelled(String reason) {
      return "cancelled: %s".formatted(reason);
    }
  }

  /**
   * Same as {@link #updateChildren(List, Pair, Pair)}, returning the id of the background task the
   * engine runs the update as, or null when it is not tracked.
   */
  default String updateChildrenInBackground(
      List<String> indexNames,
      Pair<String, String> fieldAndValue,
      Pair<String, Map<String, Object>> updates)
      throws IOException {
    updateChildren(indexNames, fieldAndValue, updates);
    return null;
  }

  /** The status of a task started by {@link #updateChildrenInBackground}. */
  default ChildUpdateStatus childUpdateStatus(String taskId) throws IOException {
    return ChildUpdateStatus.succeeded();
  }

  /**
   * Updates child entities whose {@code field} matches ANY of {@code values} with a script across
   * multiple indices, in a single update-by-query. Lets a caller fan a change out to the children of
   * many parents at once instead of issuing one update-by-query per parent.
   *
   * <p>The script must give the same result when it runs twice on a document: documents a
   * concurrent write held are retried by running the query again ({@link
   * UpdateByQueryReconciler}).
   *
   * @param indexNames list of index names
   * @param field field to match documents on
   * @param values parent values to match (any-of / terms)
   * @param updates pair of script text and parameters
   */
  void updateChildren(
      List<String> indexNames,
      String field,
      List<String> values,
      Pair<String, Map<String, Object>> updates)
      throws IOException;

  /**
   * Like {@link #updateChildren(List, String, List, Pair)}, but matches documents by id ({@code
   * docIds}) or where {@code field} under any of {@code nestedPaths}, nested or not, equals any of
   * {@code values}. A path an index does not map is ignored for that index.
   */
  default void updateChildrenByNestedField(
      List<String> indexNames,
      List<String> docIds,
      List<String> nestedPaths,
      String field,
      List<String> values,
      Pair<String, Map<String, Object>> updates)
      throws IOException {
    throw new UnsupportedOperationException("Nested-field child updates are not supported");
  }

  /**
   * Runs {@code updates} on every document where {@code field} under one of {@code nestedPaths}
   * (nested fields, such as owners) or {@code objectPaths} (object fields, such as domains) equals
   * any of {@code values}: the documents holding a copy of a reference. Asynchronous, like {@link
   * #updateChildrenByNestedField}, because a widely used reference fans out to many documents.
   */
  default void updateReferenceCopies(
      List<String> indexNames,
      List<String> nestedPaths,
      List<String> objectPaths,
      String field,
      List<String> values,
      Pair<String, Map<String, Object>> updates)
      throws IOException {
    throw new UnsupportedOperationException("Reference-copy updates are not supported");
  }

  /**
   * Gets a document by ID from the specified index.
   *
   * @param indexName the name of the index
   * @param entityId the document ID to retrieve
   * @return Response containing the document if found
   * @throws IOException if there's an error during retrieval
   */
  Response getDocByID(String indexName, String entityId) throws IOException;

  /**
   * Updates entity relationship data in documents matching field and value.
   *
   * @param indexName the name of the index
   * @param fieldAndValue field-value pair to match documents
   * @param entityRelationshipData the relationship data to update
   */
  void updateEntityRelationship(
      String indexName,
      Pair<String, String> fieldAndValue,
      Map<String, Object> entityRelationshipData);

  /**
   * Reindexes specific entities from source indices to destination index with optional pipeline.
   *
   * @param sourceIndices list of source index names
   * @param destinationIndex destination index name
   * @param pipelineName pipeline name to apply during reindexing
   * @param entityType the type of entities being reindex
   * @param entityIds list of entity UUIDs to reindex
   */
  void reindexWithEntityIds(
      List<String> sourceIndices,
      String destinationIndex,
      String pipelineName,
      String entityType,
      List<UUID> entityIds);

  /**
   * Updates entities by FQN prefix by replacing old parent FQN with new parent FQN.
   *
   * @param indexName the name of the index
   * @param oldParentFQN the old parent FQN to be replaced
   * @param newParentFQN the new parent FQN to replace with
   * @param prefixFieldCondition the field name to match for prefix query
   */
  void updateByFqnPrefix(
      String indexName, String oldParentFQN, String newParentFQN, String prefixFieldCondition);

  /**
   * Updates lineage information for entities.
   *
   * @param indexName the name of the index
   * @param fieldAndValue field and value pair to match entities
   * @param lineageData the lineage data to update
   */
  default void updateLineage(
      String indexName, Pair<String, String> fieldAndValue, EsLineageData lineageData) {
    updateLineage(indexName, fieldAndValue, List.of(lineageData), true);
  }

  /**
   * As above, for several edges into the same documents, in one update. {@code refresh} makes the
   * index searchable at once. That takes longer than the update, so of several only the last does it.
   */
  void updateLineage(
      String indexName,
      Pair<String, String> fieldAndValue,
      List<EsLineageData> lineageData,
      boolean refresh);

  /**
   * Deletes entities matching a range query on a specific field.
   *
   * @param index the index name
   * @param fieldName the field name to apply the range query on
   * @param gt greater than value (exclusive), can be null
   * @param gte greater than or equal to value (inclusive), can be null
   * @param lt less than value (exclusive), can be null
   * @param lte less than or equal to value (inclusive), can be null
   * @throws IOException if there's an error during the delete operation
   */
  void deleteByRangeQuery(
      String index, String fieldName, Object gt, Object gte, Object lt, Object lte)
      throws IOException;

  /**
   * Deletes entities matching both a range query and a term query.
   * This combines a range condition on a timestamp field with an exact match on a term field.
   *
   * @param index the index name
   * @param rangeFieldName the field name to apply the range query on
   * @param gt greater than value (exclusive), can be null
   * @param gte greater than or equal to value (inclusive), can be null
   * @param lt less than value (exclusive), can be null
   * @param lte less than or equal to value (inclusive), can be null
   * @param termKey the field name for the term query
   * @param termValue the value for the term query
   * @throws IOException if there's an error during the delete operation
   */
  void deleteByRangeAndTerm(
      String index,
      String rangeFieldName,
      Object gt,
      Object gte,
      Object lt,
      Object lte,
      String termKey,
      String termValue)
      throws IOException;

  /**
   * Updates column FQNs in upstream lineage data across all documents in the index.
   * This method updates both toColumn and fromColumns fields in the lineage column mappings.
   *
   * @param indexName the name of the index
   * @param originalUpdatedColumnFqnMap map of original column FQN to updated column FQN
   */
  void updateColumnsInUpstreamLineage(
      String indexName, HashMap<String, String> originalUpdatedColumnFqnMap);

  /**
   * Deletes columns from upstream lineage data across all documents in the index.
   * This method removes column FQNs from both toColumn and fromColumns fields in the lineage
   * column mappings.
   *
   * @param indexName the name of the index
   * @param deletedColumns list of column FQNs to be deleted
   */
  void deleteColumnsInUpstreamLineage(String indexName, List<String> deletedColumns);

  /**
   * Applies a column diff in one search write per matching document, so a rename cannot invalidate
   * the snapshot used to delete another column in the same diff.
   */
  void reconcileColumnsInUpstreamLineage(
      String indexName, Map<String, String> renamedColumns, List<String> deletedColumns);

  /**
   * Updates glossary term tags by FQN prefix in the specified index.
   * This method finds all documents matching the prefix condition and updates glossary term tags
   * that start with the old FQN prefix to use the new FQN prefix.
   *
   * @param indexName the name of the index
   * @param oldFqnPrefix the old fully qualified name prefix to be replaced
   * @param newFqnPrefix the new fully qualified name prefix to replace with
   * @param prefixFieldCondition the field to match on (e.g., "fullyQualifiedName")
   */
  void updateGlossaryTermByFqnPrefix(
      String indexName, String oldFqnPrefix, String newFqnPrefix, String prefixFieldCondition);

  /**
   * Updates classification tags across all entities by replacing old FQN prefix with new FQN prefix.
   * This method finds all documents matching the prefix condition and updates classification tags
   * that start with the old FQN prefix to use the new FQN prefix.
   *
   * @param indexName the name of the index
   * @param oldFqnPrefix the old fully qualified name prefix to be replaced
   * @param newFqnPrefix the new fully qualified name prefix to replace with
   * @param prefixFieldCondition the field to match on (e.g., "fullyQualifiedName")
   */
  void updateClassificationTagByFqnPrefix(
      String indexName, String oldFqnPrefix, String newFqnPrefix, String prefixFieldCondition);

  /**
   * Updates data product references in search indexes when a data product is renamed.
   * This method finds all assets that have the data product in their dataProducts array
   * and updates the fullyQualifiedName to the new value.
   *
   * @param oldFqn the old fully qualified name of the data product
   * @param newFqn the new fully qualified name of the data product
   */
  void updateDataProductReferences(String oldFqn, String newFqn);

  /**
   * Updates domain references for assets when a data product's domain changes. This method finds
   * all assets linked to the data product and updates their domains array to replace old domains
   * with new domains.
   *
   * @param dataProductFqn the fully qualified name of the data product
   * @param oldDomainFqns list of old domain FQNs to remove from assets
   * @param newDomains list of new domain references to add to assets
   */
  default void updateAssetDomainsForDataProduct(
      String dataProductFqn, List<String> oldDomainFqns, List<EntityReference> newDomains) {
    // Default no-op implementation - overridden by search-specific implementations
  }

  /**
   * Updates domain references for assets by their IDs. This method performs a bulk update using
   * document IDs rather than querying by data product FQN.
   *
   * @param assetIds list of asset document IDs to update
   * @param oldDomainFqns list of old domain FQNs to remove from assets
   * @param newDomains list of new domain references to add to assets
   */
  default void updateAssetDomainsByIds(
      List<UUID> assetIds, List<String> oldDomainFqns, List<EntityReference> newDomains) {
    // Default no-op implementation - overridden by search-specific implementations
  }

  /**
   * Updates domain entity FQNs in the search index by prefix replacement.
   * This is used during domain renaming to update all nested domain documents.
   *
   * @param oldFqn the old domain FQN prefix to replace
   * @param newFqn the new domain FQN prefix
   */
  default void updateDomainFqnByPrefix(String oldFqn, String newFqn) {
    // Default no-op implementation - overridden by search-specific implementations
  }

  /**
   * Updates asset domain references in the search index by prefix replacement.
   * This is used during domain renaming to update domain references in all asset documents.
   *
   * @param oldFqn the old domain FQN prefix to replace
   * @param newFqn the new domain FQN prefix
   */
  default void updateAssetDomainFqnByPrefix(String oldFqn, String newFqn) {
    // Default no-op implementation - overridden by search-specific implementations
  }

  /**
   * Reindexes multiple entities across indices.
   * This method takes a list of entity references, fetches the full entity data,
   * rebuilds the search index documents, and performs a bulk update.
   *
   * @param entities list of entity references to reindex
   */
  void reindexEntities(List<EntityReference> entities) throws IOException;

  /**
   * Gets schema entity relationship information for a database schema.
   * This method searches for tables within a schema and retrieves their relationships.
   *
   * @param schemaFqn the fully qualified name of the schema
   * @param queryFilter optional query filter to apply
   * @param includeSourceFields comma-separated list of source fields to include
   * @param offset pagination offset for table results
   * @param limit pagination limit for table results
   * @param from pagination offset for relationships
   * @param size pagination limit for relationships
   * @param deleted whether to include deleted entities
   * @param scope the caller's access, applied to the schema's tables, so the offset, the page and
   *     the total count only the tables the caller's search would return
   * @return SearchSchemaEntityRelationshipResult containing tables and their relationships
   * @throws IOException if there's an error during the search operation
   */
  SearchSchemaEntityRelationshipResult getSchemaEntityRelationship(
      String schemaFqn,
      String queryFilter,
      String includeSourceFields,
      int offset,
      int limit,
      int from,
      int size,
      boolean deleted,
      AccessScope scope)
      throws IOException;
}
