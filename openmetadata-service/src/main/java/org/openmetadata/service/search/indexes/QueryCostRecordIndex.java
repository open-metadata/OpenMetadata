package org.openmetadata.service.search.indexes;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.data.Query;
import org.openmetadata.schema.entity.data.QueryCostRecord;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.search.ParseTags;

@Slf4j
public class QueryCostRecordIndex implements SearchIndex {
  /** The query fields a cost record copies to decide who can find it in search. */
  public static final String ACCESS_FIELDS = "owners,tags,domains";

  final QueryCostRecord queryCostRecord;

  public QueryCostRecordIndex(QueryCostRecord queryCostRecord) {
    this.queryCostRecord = queryCostRecord;
  }

  public Map<String, Object> buildSearchIndexDocInternal(Map<String, Object> doc) {
    Query query = measuredQuery();
    query.setChangeDescription(null);
    query.setIncrementalChangeDescription(null);
    doc.put("query", query);
    doc.put("service", query.getService());
    putAccessFields(doc, query);
    doc.put("cost", queryCostRecord.getCost());
    doc.put("count", queryCostRecord.getCount());
    doc.put("timestamp", queryCostRecord.getTimestamp());
    doc.put("@timestamp", queryCostRecord.getTimestamp());
    doc.put("totalDuration", queryCostRecord.getTotalDuration());
    return doc;
  }

  /**
   * The query the record measures. A record without one fails as not found, as a record of a
   * deleted query does, so neither is indexed without the fields that protect it.
   */
  private Query measuredQuery() {
    UUID queryId = queryIdOf(queryCostRecord);
    Query query;
    try {
      query = Entity.getEntity(Entity.QUERY, queryId, "*", Include.NON_DELETED);
    } catch (EntityNotFoundException ex) {
      LOG.warn(
          "Query entity [{}] not found for QueryCostRecord, skipping indexing: {}",
          queryId,
          ex.getMessage());
      throw ex;
    }
    return query;
  }

  private static UUID queryIdOf(QueryCostRecord record) {
    EntityReference reference = record.getQueryReference();
    if (reference == null || reference.getId() == null) {
      throw EntityNotFoundException.byMessage(
          String.format("Query cost record [%s] refers to no query", record.getId()));
    }
    return reference.getId();
  }

  static void putAccessFields(Map<String, Object> doc, Query query) {
    // Lift the query's access-control fields to the top level so search RBAC, which matches
    // top-level owners/tags/domains, hides a cost record exactly as it hides the query. Without a
    // top-level domain, hasDomain() treats the record as domainless and shows it to everyone.
    doc.put("owners", query.getOwners());
    final ParseTags tags = new ParseTags(listOrEmpty(query.getTags()));
    doc.put("tags", tags.getTags());
    doc.put("tier", tags.getTierTag());
    doc.put("domains", query.getDomains());
  }

  /**
   * The fields {@link #putAccessFields} copies, as plain JSON values for the script that refreshes
   * them on the cost records already indexed. The query must be loaded with {@link
   * #ACCESS_FIELDS}.
   */
  @SuppressWarnings("unchecked")
  public static Map<String, Object> accessFields(Query query) {
    Map<String, Object> fields = new HashMap<>();
    putAccessFields(fields, query);
    return JsonUtils.convertValue(fields, Map.class);
  }

  @Override
  public Object getEntity() {
    return queryCostRecord;
  }

  @Override
  public String getEntityTypeName() {
    return Entity.QUERY_COST_RECORD;
  }
}
