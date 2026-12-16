package org.openmetadata.service.search;

import java.util.List;
import org.openmetadata.schema.api.search.AssetTypeConfiguration;
import org.openmetadata.schema.api.search.SearchSettings;

/** Builds a registry search from each asset type's own matching fields and scoring rules. */
public abstract class AbstractSearchSourceBuilderFactory<S, Q, H, F>
    implements SearchSourceBuilderFactory<S, Q, H, F> {
  protected final SearchSettings searchSettings;

  protected AbstractSearchSourceBuilderFactory(SearchSettings searchSettings) {
    this.searchSettings = searchSettings;
  }

  @Override
  public final S buildRegistrySearchBuilder(
      List<String> types,
      String query,
      int from,
      int size,
      boolean explain,
      boolean includeAggregations) {
    final List<Q> clauses = types.stream().map(type -> scoredTypeClause(type, query)).toList();
    final S request = requestMatchingAny(clauses, from, size, explain);
    if (includeAggregations) {
      addAggregationV2(request);
    }
    return request;
  }

  private Q scoredTypeClause(String type, String query) {
    final AssetTypeConfiguration config = findAssetTypeConfig(type, searchSettings);
    final Q scored = applyFunctionScoringV2(buildBaseQueryV2(query, config), config);
    return filterByEntityType(type, scored);
  }

  protected abstract Q buildBaseQueryV2(String query, AssetTypeConfiguration config);

  protected abstract Q applyFunctionScoringV2(Q baseQuery, AssetTypeConfiguration config);

  protected abstract Q filterByEntityType(String type, Q scored);

  protected abstract S requestMatchingAny(List<Q> clauses, int from, int size, boolean explain);

  protected abstract S addAggregationV2(S request);
}
