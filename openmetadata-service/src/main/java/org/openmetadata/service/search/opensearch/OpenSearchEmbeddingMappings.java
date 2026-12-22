package org.openmetadata.service.search.opensearch;

import static org.openmetadata.service.search.opensearch.OsUtils.EMBEDDING_FIELD;
import static org.openmetadata.service.search.opensearch.OsUtils.FINGERPRINT_FIELD;

import com.google.common.collect.Lists;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeSet;
import lombok.extern.slf4j.Slf4j;
import os.org.opensearch.client.opensearch.OpenSearchClient;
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

  /**
   * Stops at the first transport failure: a cluster that does not answer would otherwise cost one
   * timeout per batch and per index while startup waits. The skipped targets are reported as not
   * inspected, and validation retries them later.
   */
  public Optional<String> reconcile() {
    Report report = new Report();
    for (List<String> batch : Lists.partition(indexNames, INDEX_BATCH_SIZE)) {
      if (report.unreachable) {
        report.uninspected.addAll(batch);
      } else {
        inspectBatch(batch, report);
      }
    }
    return report.error();
  }

  private void inspectBatch(List<String> batch, Report report) {
    try {
      getIndices(batch).result().forEach((name, index) -> inspect(name, index, report));
    } catch (IOException failure) {
      LOG.warn(
          "Could not reach OpenSearch to inspect embedding mappings for {}: {}",
          batch,
          failure.getMessage());
      LOG.debug("Embedding mapping inspection failure", failure);
      report.unreachable = true;
      report.uninspected.addAll(batch);
    } catch (RuntimeException failure) {
      LOG.warn(
          "Could not inspect OpenSearch embedding mappings for {}: {}",
          batch,
          failure.getMessage());
      LOG.debug("Embedding mapping inspection failure", failure);
      report.uninspected.addAll(batch);
    }
  }

  private void inspect(String name, IndexState index, Report report) {
    if (index.mappings() != null && index.mappings().properties().containsKey(FINGERPRINT_FIELD)) {
      if (report.unreachable) {
        report.uninspected.add(name);
      } else {
        try {
          Property embedding = index.mappings().properties().get(EMBEDDING_FIELD);
          Action action = action(hasKnnEnabled(index), embedding, dimension);
          if (action == Action.REINDEX) {
            report.recreate.add(name);
          } else if (action == Action.ADD && !addEmbeddingField(name, report)) {
            report.repairable.add(name);
          }
        } catch (RuntimeException failure) {
          LOG.warn(
              "Could not inspect OpenSearch embedding mapping of {}: {}",
              name,
              failure.getMessage());
          report.uninspected.add(name);
        }
      }
    }
  }

  private static final class Report {
    private final Set<String> repairable = new TreeSet<>();
    private final Set<String> recreate = new TreeSet<>();
    private final Set<String> uninspected = new TreeSet<>();
    private boolean unreachable;

    private Optional<String> error() {
      StringJoiner message = new StringJoiner(" ");
      if (!repairable.isEmpty()) {
        message.add(
            "Missing OpenSearch embedding fields repairable in place "
                + repairable
                + ". Resolve the mapping warning and rerun Semantic Search validation to retry.");
      }
      if (!recreate.isEmpty()) {
        message.add(
            "OpenSearch indexes that need a recreate reindex "
                + recreate
                + ". Ensure compatible k-NN support, then run the Search Indexing application once for these entities.");
      }
      if (!uninspected.isEmpty()) {
        message.add(
            "Could not inspect OpenSearch embedding mappings for "
                + uninspected
                + ". Check cluster access and rerun Semantic Search validation.");
      }
      return message.length() == 0 ? Optional.empty() : Optional.of(message.toString());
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

  private boolean addEmbeddingField(String index, Report report) {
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
      if (!added) {
        LOG.warn("OpenSearch did not acknowledge the embedding mapping for {}", index);
      }
    } catch (IOException failure) {
      report.unreachable = true;
      LOG.warn(
          "Could not reach OpenSearch to add the embedding mapping to {}: {}",
          index,
          failure.getMessage());
    } catch (RuntimeException failure) {
      LOG.warn(
          "Could not add the embedding mapping to OpenSearch index {}: {}",
          index,
          failure.getMessage());
      LOG.debug("Embedding mapping update failure", failure);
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
