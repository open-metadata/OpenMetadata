package org.openmetadata.service.search.opensearch;

import static org.openmetadata.service.search.opensearch.OsUtils.EMBEDDING_FIELD;
import static org.openmetadata.service.search.opensearch.OsUtils.FINGERPRINT_FIELD;

import com.google.common.collect.Lists;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import lombok.extern.slf4j.Slf4j;
import os.org.opensearch.client.opensearch.OpenSearchClient;
import os.org.opensearch.client.opensearch._types.OpenSearchException;
import os.org.opensearch.client.opensearch._types.mapping.Property;
import os.org.opensearch.client.opensearch.indices.GetIndexResponse;
import os.org.opensearch.client.opensearch.indices.IndexState;

@Slf4j
public final class OpenSearchEmbeddingMappings {
  // Keep the request line below OpenSearch's default 4 KiB limit, including long index names.
  private static final int INDEX_BATCH_SIZE = 12;

  private static final String INDEX_FILTER =
      "*.settings.index.knn,*.mappings.properties."
          + FINGERPRINT_FIELD
          + ",*.mappings.properties."
          + EMBEDDING_FIELD;

  private final OpenSearchClient client;
  private final List<String> indexNames;
  private final int dimension;

  public OpenSearchEmbeddingMappings(
      OpenSearchClient client, List<String> indexNames, int dimension) {
    this.client = client;
    this.indexNames = List.copyOf(indexNames);
    this.dimension = dimension;
  }

  public Optional<String> check(boolean reconcile) {
    Optional<String> error;
    try {
      Set<String> incompatible = new TreeSet<>();
      for (List<String> batch : Lists.partition(indexNames, INDEX_BATCH_SIZE)) {
        inspectBatch(batch, reconcile, incompatible);
      }
      error =
          incompatible.isEmpty()
              ? Optional.empty()
              : Optional.of(
                  "OpenSearch embedding mappings are missing or incompatible on "
                      + incompatible
                      + ". Recreate the affected indexes with the Search Indexing application.");
    } catch (IOException | OpenSearchException failure) {
      LOG.debug("Could not inspect OpenSearch embedding mappings", failure);
      error =
          Optional.of(
              "Could not inspect OpenSearch embedding mappings. Check search cluster access.");
    }
    return error;
  }

  private void inspectBatch(List<String> batch, boolean reconcile, Set<String> incompatible)
      throws IOException {
    for (var entry : getIndices(batch).result().entrySet()) {
      IndexState index = entry.getValue();
      if (index.mappings() != null
          && index.mappings().properties().containsKey(FINGERPRINT_FIELD)) {
        Action action =
            action(
                hasKnnEnabled(index),
                index.mappings().properties().get(EMBEDDING_FIELD),
                dimension);
        if (action == Action.REINDEX
            || (action == Action.ADD && (!reconcile || !addEmbeddingField(entry.getKey())))) {
          incompatible.add(entry.getKey());
        }
      }
    }
  }

  private GetIndexResponse getIndices(List<String> batch) throws IOException {
    return client
        .withTransportOptions(
            client
                ._transport()
                .options()
                .with(options -> options.setParameter("filter_path", INDEX_FILTER)))
        .indices()
        .get(request -> request.index(batch).ignoreUnavailable(true).allowNoIndices(true));
  }

  private static boolean hasKnnEnabled(IndexState index) {
    return index.settings() != null
        && index.settings().index() != null
        && Boolean.TRUE.equals(index.settings().index().knn());
  }

  private boolean addEmbeddingField(String index) {
    boolean added = false;
    try {
      added =
          client
              .indices()
              .putMapping(
                  request ->
                      request
                          .index(index)
                          .properties(EMBEDDING_FIELD, OsUtils.embeddingProperty(dimension)))
              .acknowledged();
    } catch (IOException | OpenSearchException failure) {
      LOG.debug("Could not add the embedding mapping to OpenSearch index {}", index, failure);
    }
    return added;
  }

  enum Action {
    KEEP,
    ADD,
    REINDEX
  }

  static Action action(boolean knnEnabled, Property liveEmbedding, int dimension) {
    Action action = Action.REINDEX;
    if (knnEnabled && liveEmbedding == null) {
      action = Action.ADD;
    } else if (knnEnabled
        && liveEmbedding.isKnnVector()
        && liveEmbedding.knnVector().dimension() == dimension) {
      action = Action.KEEP;
    }
    return action;
  }
}
