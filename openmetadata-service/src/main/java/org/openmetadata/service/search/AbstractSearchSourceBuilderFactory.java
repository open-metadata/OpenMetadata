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
  public final S buildRegistrySearchBuilder(RegistrySearchRequest request) {
    final List<Q> clauses =
        request.types().stream().map(type -> scoredTypeClause(type, request.query())).toList();
    final S searchRequest =
        requestMatchingAny(
            clauses, request.page().from(), request.page().size(), request.explain());
    if (request.includeAggregations()) {
      addAggregationV2(searchRequest);
    }
    return searchRequest;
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
