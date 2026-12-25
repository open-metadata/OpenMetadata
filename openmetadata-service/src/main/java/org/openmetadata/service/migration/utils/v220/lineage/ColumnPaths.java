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

import java.util.Arrays;
import org.openmetadata.service.migration.utils.v220.lineage.CopiedFact.ColumnName;
import org.openmetadata.service.util.FullyQualifiedName;

/** Names a column by where it is inside its asset, so renaming the asset leaves the name correct. */
final class ColumnPaths {
  private static final String DASHBOARD = "dashboard";

  private ColumnPaths() {}

  /**
   * A column's path inside its asset. A container that moved left its old name in the row; it kept
   * its own last name, which is where the path starts. A dashboard's charts are named in full, and
   * a metric is its own only column.
   */
  static ColumnName columnName(final String column, final String type, final String asset) {
    final String path = asset == null ? null : pathInside(column, asset);
    final boolean mayHaveMoved = path == null && asset != null && !DASHBOARD.equals(type);
    final String found = mayHaveMoved ? pathAfterAMove(column, asset) : path;
    return found == null ? new ColumnName(column, true) : new ColumnName(found, false);
  }

  private static String pathInside(final String column, final String asset) {
    return column.startsWith(asset + ".") ? column.substring(asset.length() + 1) : null;
  }

  private static String pathAfterAMove(final String column, final String asset) {
    final String[] parts = FullyQualifiedName.split(column);
    final String[] assetParts = FullyQualifiedName.split(asset);
    final int own = Arrays.asList(parts).lastIndexOf(assetParts[assetParts.length - 1]);
    final boolean sameService = parts[0].equals(assetParts[0]);
    return sameService && own > 0 && own < parts.length - 1
        ? String.join(".", Arrays.copyOfRange(parts, own + 1, parts.length))
        : null;
  }
}
