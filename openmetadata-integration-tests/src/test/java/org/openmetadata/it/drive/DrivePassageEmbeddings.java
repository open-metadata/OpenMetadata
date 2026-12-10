package org.openmetadata.it.drive;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.sdk.test.util.TestNamespace;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.SearchClient;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.elasticsearch.ElasticSearchClient;
import org.openmetadata.service.search.opensearch.OpenSearchClient;
import org.openmetadata.service.search.vector.AbstractVectorIndexService;
import org.openmetadata.service.search.vector.ElasticSearchVectorService;
import org.openmetadata.service.search.vector.OpenSearchVectorService;
import org.openmetadata.service.search.vector.client.EmbeddingClient;

/** Points the passage endpoint at a real, test-specific chunk index. */
final class DrivePassageEmbeddings implements AutoCloseable {
  static final String FACT_TERM = "tailcheckpoint";

  private final SearchRepository previous = Entity.getSearchRepository();
  private final SearchRepository search = spy(previous);
  private final AbstractVectorIndexService vectors =
      createVectorService(previous.getSearchClient());

  DrivePassageEmbeddings(TestNamespace namespace) {
    doReturn(namespace.shortPrefix("passages")).when(search).getClusterAlias();
    doReturn(vectors).when(search).getVectorIndexService();
    setEnabled(true);
    Entity.setSearchRepository(search);
  }

  AbstractVectorIndexService vectors() {
    return vectors;
  }

  void setEnabled(boolean enabled) {
    doReturn(enabled).when(search).isVectorEmbeddingEnabled();
  }

  void index(ContextFile file) {
    assertTrue(vectors.backfillEntityChunks(file, null), "Could not write file chunks");
    vectors.executeGenericRequest("POST", chunkIndexPath() + "/_refresh", null);
  }

  @Override
  public void close() {
    try {
      vectors.executeGenericRequest("DELETE", chunkIndexPath(), null);
    } finally {
      Entity.setSearchRepository(previous);
    }
  }

  private String chunkIndexPath() {
    return "/" + vectors.getChunkIndexName();
  }

  private static AbstractVectorIndexService createVectorService(SearchClient client) {
    final EmbeddingClient embeddings = new TestEmbeddingClient();
    return client instanceof ElasticSearchClient elastic
        ? new ElasticSearchVectorService(elastic.getNewClient(), embeddings)
        : new OpenSearchVectorService(((OpenSearchClient) client).getNewClient(), embeddings);
  }

  private static final class TestEmbeddingClient extends EmbeddingClient {
    @Override
    protected float[] doEmbed(String text) {
      return text.contains(FACT_TERM) ? new float[] {1, 0, 0} : new float[] {0, 1, 0};
    }

    @Override
    public int getDimension() {
      return 3;
    }

    @Override
    public String getModelId() {
      return "drive-passages";
    }
  }
}
