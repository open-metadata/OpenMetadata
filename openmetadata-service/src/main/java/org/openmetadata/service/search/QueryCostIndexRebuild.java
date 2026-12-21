/*
 *  Copyright 2026 Collate.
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

import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.CollectionDAO;

/**
 * Rebuilds the cost index after an upgrade to populate its query's access fields.
 * ADR:2026-11-19-query-cost-documents-inherit-query-access-fields
 */
public final class QueryCostIndexRebuild {
  public static final int BATCH_SIZE = TimeSeriesIndexRebuild.BATCH_SIZE;

  private QueryCostIndexRebuild() {}

  public static void rebuildIfStale(
      final SearchRepository searchRepository, final CollectionDAO collectionDAO) {
    TimeSeriesIndexRebuild.rebuildIfStale(
        searchRepository, collectionDAO, Entity.QUERY_COST_RECORD);
  }
}
