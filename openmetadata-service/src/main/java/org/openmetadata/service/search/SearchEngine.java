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

import jakarta.json.Json;
import java.io.IOException;
import java.util.List;
import org.openmetadata.schema.dataInsight.custom.DataInsightCustomChartResultList;
import org.openmetadata.schema.tests.DataQualityReport;

/**
 * Single backend port for executing policy-scoped {@link ReadOperation}s. Only {@link
 * SearchGateway} is permitted to invoke {@link #execute(ReadOperation, ReadPolicy)}.
 */
public interface SearchEngine {

  /** Executes {@code operation} enforcing {@code policy} against the search backend. */
  <R> R execute(ReadOperation<R> operation, ReadPolicy policy) throws IOException;

  /** Returns the typed empty result for {@code operation} (e.g. disabled index short-circuit). */
  @SuppressWarnings("unchecked")
  default <R> R empty(ReadOperation<R> operation) {
    Object emptyResult =
        switch (operation) {
          case ReadOperation.Search ignored -> SearchRepository.emptySearchResponse();
          case ReadOperation.PreviewSearch ignored -> SearchRepository.emptySearchResponse();
          case ReadOperation.SourceUrlLookup ignored -> SearchRepository.emptySearchResponse();
          case ReadOperation.FieldLookup ignored -> SearchRepository.emptySearchResponse();
          case ReadOperation.TermsLookup ignored -> SearchRepository.emptySearchResponse();
          case ReadOperation.Aggregate ignored -> SearchRepository.emptySearchResponse();
          case ReadOperation.CountByType ignored -> SearchRepository.emptySearchResponse();
          case ReadOperation.SearchForExport ignored -> new SearchResultListMapper(List.of(), 0L);
          case ReadOperation.OffsetPage ignored -> new SearchResultListMapper(List.of(), 0L);
          case ReadOperation.DeepPage ignored -> new SearchResultListMapper(List.of(), 0L);
          case ReadOperation.RawAggregate ignored -> Json.createObjectBuilder().build();
          case ReadOperation.GenericAggregate ignored -> new DataQualityReport()
              .withData(List.of());
          case ReadOperation.DataInsightChart ignored -> new DataInsightCustomChartResultList()
              .withResults(List.of());
        };
    return (R) emptyResult;
  }
}
