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

package org.openmetadata.service.migration.utils.v220.lineage;

import org.openmetadata.service.jdbi3.locator.ConnectionType;

/** The SQL that reads a text value out of the {@code json} column, or how large the column is. */
record JsonText(ConnectionType dialect) {

  String at(final String... path) {
    return dialect == ConnectionType.MYSQL
        ? "json ->> '$." + String.join(".", path) + "'"
        : "json #>> '{" + String.join(",", path) + "}'";
  }

  /** In bytes, uncompressed: pg_column_size would give the size PostgreSQL compresses it to. */
  String size() {
    final String size =
        dialect == ConnectionType.MYSQL ? "JSON_STORAGE_SIZE(json)" : "OCTET_LENGTH(json::text)";
    return "COALESCE(" + size + ", 0)";
  }
}
