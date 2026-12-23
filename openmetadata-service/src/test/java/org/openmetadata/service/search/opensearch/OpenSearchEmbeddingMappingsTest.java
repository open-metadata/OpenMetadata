package org.openmetadata.service.search.opensearch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.service.search.opensearch.OpenSearchEmbeddingMappings.Action.ADD;
import static org.openmetadata.service.search.opensearch.OpenSearchEmbeddingMappings.Action.KEEP;
import static org.openmetadata.service.search.opensearch.OpenSearchEmbeddingMappings.Action.REINDEX;
import static org.openmetadata.service.search.opensearch.OpenSearchEmbeddingMappings.action;

import org.junit.jupiter.api.Test;
import os.org.opensearch.client.opensearch._types.mapping.Property;

class OpenSearchEmbeddingMappingsTest {
  private static final int DIMENSION = 384;

  @Test
  void addsMissingFieldsOnlyWhenTheIndexWasCreatedWithKnnEnabled() {
    assertEquals(ADD, action(true, null, DIMENSION));
    assertEquals(REINDEX, action(false, null, DIMENSION));
  }

  @Test
  void keepsAnExistingVectorWithTheConfiguredDimension() {
    assertEquals(KEEP, action(true, OsUtils.embeddingProperty(DIMENSION), DIMENSION));
  }

  @Test
  void requiresReindexWhenAnExistingFieldCannotBeUsedForKnn() {
    assertEquals(REINDEX, action(true, Property.of(p -> p.float_(f -> f)), DIMENSION));
    assertEquals(REINDEX, action(true, OsUtils.embeddingProperty(512), DIMENSION));
    assertEquals(REINDEX, action(false, OsUtils.embeddingProperty(DIMENSION), DIMENSION));
  }
}
