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
package org.openmetadata.service.search.vector;

import java.util.List;
import java.util.Map;
import org.openmetadata.service.search.SearchAccessDecision;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/** Inputs shared by vector search implementations, including an optional compiled query filter. */
public record VectorSearchParameters(
    String query,
    Map<String, List<String>> filters,
    int size,
    int from,
    int k,
    double threshold,
    String preference,
    SubjectContext subjectContext,
    String queryFilter,
    SearchAccessDecision searchAccessDecision) {

  public VectorSearchParameters(
      String query,
      Map<String, List<String>> filters,
      int size,
      int from,
      int k,
      double threshold,
      String preference,
      SubjectContext subjectContext,
      String queryFilter) {
    this(query, filters, size, from, k, threshold, preference, subjectContext, queryFilter, null);
  }

  boolean skipsSearchPolicy() {
    return searchAccessDecision == SearchAccessDecision.NOT_ENFORCED;
  }

  /** Derive the raw hit page used while over-fetching distinct parent entities. */
  public VectorSearchParameters withPagination(int size, int from) {
    return new VectorSearchParameters(
        query,
        filters,
        size,
        from,
        k,
        threshold,
        preference,
        subjectContext,
        queryFilter,
        searchAccessDecision);
  }

  VectorSearchParameters withFilters(Map<String, List<String>> filters) {
    return new VectorSearchParameters(
        query,
        filters,
        size,
        from,
        k,
        threshold,
        preference,
        subjectContext,
        queryFilter,
        searchAccessDecision);
  }
}
