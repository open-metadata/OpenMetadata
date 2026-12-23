/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.search;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.service.configuration.elasticsearch.ElasticSearchConfiguration;
import org.openmetadata.schema.service.configuration.elasticsearch.NaturalLanguageSearchConfiguration;
import org.openmetadata.schema.system.StepStats;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.IndexMappingLanguage;
import org.openmetadata.search.IndexMappingLoader;
import org.openmetadata.service.apps.bundles.searchIndex.BulkSink;
import org.openmetadata.service.search.indexes.DocBuildContext;

/**
 * A {@link SearchRepository} on the shipped index mappings, over a given engine client, which
 * records the domains each data contract is written with.
 */
final class RecordingSearchRepository extends SearchRepository {
  private final Map<UUID, List<EntityReference>> domainsWritten = new LinkedHashMap<>();

  private RecordingSearchRepository(final EngineConfiguration config) {
    super(config, 4);
  }

  /** Index names start with {@code cluster_}. */
  static RecordingSearchRepository over(final SearchClient engine) throws IOException {
    IndexMappingLoader.init();
    final EngineConfiguration config = new EngineConfiguration(engine);
    config.setSearchIndexMappingLanguage(IndexMappingLanguage.EN);
    config.setClusterAlias("cluster");
    config.setSearchType(ElasticSearchConfiguration.SearchType.ELASTICSEARCH);
    config.setNaturalLanguageSearch(new NaturalLanguageSearchConfiguration().withEnabled(false));
    return new RecordingSearchRepository(config);
  }

  /** The domains of each contract written, by contract id. */
  Map<UUID, List<EntityReference>> domainsWritten() {
    return Map.copyOf(domainsWritten);
  }

  @Override
  public SearchClient buildSearchClient(final ElasticSearchConfiguration config) {
    return ((EngineConfiguration) config).engine;
  }

  @Override
  public BulkSink createBulkSink(
      final int batchSize, final int maxConcurrentRequests, final long maxPayloadSizeBytes) {
    return new RecordingSink();
  }

  // The super constructor asks for the client before a field here could be set.
  private static final class EngineConfiguration extends ElasticSearchConfiguration {
    private final transient SearchClient engine;

    EngineConfiguration(final SearchClient engine) {
      this.engine = engine;
    }
  }

  private final class RecordingSink implements BulkSink {
    @Override
    @SuppressWarnings("unchecked")
    public void write(final List<?> entities, final Map<String, Object> contextData) {
      final Map<UUID, DocBuildContext> contexts =
          (Map<UUID, DocBuildContext>) contextData.get(DOC_BUILD_CONTEXT_KEY);
      entities.stream()
          .map(DataContract.class::cast)
          .map(DataContract::getId)
          .forEach(id -> domainsWritten.put(id, contexts.get(id).prefetchedDomains()));
    }

    @Override
    public void updateStats(final int currentSuccess, final int currentFailed) {}

    @Override
    public StepStats getStats() {
      return new StepStats().withFailedRecords(0);
    }

    @Override
    public void close() {}
  }
}
