package org.openmetadata.service.search.lineage;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.api.lineage.SearchLineageRequest;
import org.openmetadata.schema.api.lineage.SearchLineageResult;

/**
 * What search still supplies to lineage that is read from the lineage tables: the documents to
 * show, and which assets a filter matches.
 */
public interface LineageDocuments {
  /** The lineage inside a document. The tables hold it, and it can be most of the document. */
  List<String> LINEAGE_FIELDS = List.of("upstreamLineage", "lineageSqlQueries");

  /**
   * The documents of these assets, by id, without the lineage in them. Empty {@code fields} asks for
   * every field. An asset that is not indexed is left out.
   */
  Map<UUID, Map<String, Object>> documents(Collection<UUID> ids, Collection<String> fields)
      throws IOException;

  /** Those of these assets that a search filter matches. */
  Set<UUID> matching(Collection<UUID> ids, String queryFilter) throws IOException;

  /** As many as one search returns. */
  int MOST_FOUND = 10_000;

  /**
   * The names, by id, of what matches {@code queryFilter} and holds {@code value} in {@code field},
   * up to {@link #MOST_FOUND}. The filter has to say what is looked for: a column, a test case and a tag
   * have documents of their own, and those of a few wide tables' columns fill one search.
   */
  Map<UUID, String> withValue(String field, String value, String queryFilter) throws IOException;

  /**
   * How many of some assets have each value of a field, and how many have none. {@code spelled} has
   * each value as an asset writes it.
   */
  record ValueCounts(Map<String, Integer> byValue, Map<String, String> spelled, int without) {}

  /** Counts these assets by the values of {@code field}, the {@code size} most common ones. */
  ValueCounts countValues(Collection<UUID> ids, String field, int size) throws IOException;

  /** {@code lineage} with only the columns the request's column filter matches. */
  SearchLineageResult filterColumns(SearchLineageResult lineage, SearchLineageRequest request);
}
