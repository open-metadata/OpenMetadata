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

package org.openmetadata.service.jdbi3;

import java.util.function.Supplier;
import org.openmetadata.service.Entity;

/**
 * One lineage write as one {@link UnitOfWork}, so the locks its domain lineage rollups need hold
 * until it commits. A write that waited on a guard row reads what the writer it waited for
 * committed, because every connection runs at READ COMMITTED
 * (ADR:2026-12-20-every-connection-runs-at-read-committed). Its search writes and other post-commit
 * actions run once, after the commit. Inside a unit that is already open the work joins it.
 * ADR:2026-11-26-domain-lineage-rollup-writers-lock-guard-rows-in-one-order
 */
final class LineageWriteTransaction {

  private LineageWriteTransaction() {}

  static <R> R run(final Supplier<R> work) {
    // Unit tests build LineageRepository without a database.
    return Entity.getJdbi() == null ? work.get() : UnitOfWork.run(work);
  }
}
