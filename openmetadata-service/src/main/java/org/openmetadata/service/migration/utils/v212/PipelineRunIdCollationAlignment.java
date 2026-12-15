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

package org.openmetadata.service.migration.utils.v212;

import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;

/**
 * Gives {@code pipeline_status_time_series.pipelineId} the character set and collation of {@code
 * pipeline_entity.id}, the column it is joined to. The table is created with the schema's
 * collation, but an install whose database had another default when it was first set up keeps that
 * collation on {@code pipeline_entity}, and MySQL refuses to compare two columns with different
 * collations ("Illegal mix of collations"). The run table is still empty when this runs, so the
 * change is instant. (ADR:2026-12-11-each-time-series-kind-has-its-own-table-and-contract)
 */
@Slf4j
public final class PipelineRunIdCollationAlignment {

  public static final String STEP_NAME = "alignPipelineRunIdCollation";

  private static final Pattern MYSQL_NAME = Pattern.compile("[a-z0-9_]+");

  private static final String COLUMN_STATE_QUERY =
      """
      SELECT pipeline.CHARACTER_SET_NAME, pipeline.COLLATION_NAME, run.COLLATION_NAME
      FROM information_schema.COLUMNS pipeline
      JOIN information_schema.COLUMNS run ON run.TABLE_SCHEMA = pipeline.TABLE_SCHEMA
      WHERE pipeline.TABLE_SCHEMA = DATABASE()
        AND pipeline.TABLE_NAME = 'pipeline_entity' AND pipeline.COLUMN_NAME = 'id'
        AND run.TABLE_NAME = 'pipeline_status_time_series' AND run.COLUMN_NAME = 'pipelineId'
      """;

  private static final String ALIGN_STATEMENT =
      "ALTER TABLE pipeline_status_time_series MODIFY COLUMN pipelineId VARCHAR(36)"
          + " CHARACTER SET %s COLLATE %s NOT NULL";

  record ColumnState(String pipelineCharset, String pipelineCollation, String runCollation) {
    boolean isAligned() {
      return pipelineCollation.equals(runCollation);
    }
  }

  private PipelineRunIdCollationAlignment() {}

  /** Returns whether the column had to be aligned. */
  public static boolean alignOnMySql(final Handle handle) {
    final ColumnState state = readColumnState(handle);
    final boolean needsAlignment = !state.isAligned();
    if (needsAlignment) {
      LOG.info(
          "Aligning pipeline_status_time_series.pipelineId from {} to {}, the collation of"
              + " pipeline_entity.id",
          state.runCollation(),
          state.pipelineCollation());
      handle.execute(alignStatement(state));
    }
    return needsAlignment;
  }

  static ColumnState readColumnState(final Handle handle) {
    return handle
        .createQuery(COLUMN_STATE_QUERY)
        .map((rs, ctx) -> new ColumnState(rs.getString(1), rs.getString(2), rs.getString(3)))
        .one();
  }

  static String alignStatement(final ColumnState state) {
    return ALIGN_STATEMENT.formatted(
        mysqlName(state.pipelineCharset()), mysqlName(state.pipelineCollation()));
  }

  // The names come from information_schema, but they are spliced into DDL, so only plain names
  // pass.
  private static String mysqlName(final String name) {
    if (name == null || !MYSQL_NAME.matcher(name).matches()) {
      throw new IllegalStateException("Unexpected MySQL charset or collation name: " + name);
    }
    return name;
  }
}
