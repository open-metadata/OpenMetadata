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

package org.openmetadata.service.ontology;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Set;
import org.openmetadata.common.utils.CommonUtil;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.tests.TestDefinition;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ontology.OntologyPartOutcome.Test;
import org.openmetadata.service.resources.feeds.MessageParser.EntityLink;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * The column test definitions the catalog ships with that a shape check can use. Each reads the
 * column data types its definition supports from the seed file the catalog loads the definition
 * from, because creating a test on any other type is refused.
 */
enum OntologyBuiltinTest {
  NOT_NULL("columnValuesToBeNotNull"),
  IN_SET("columnValuesToBeInSet"),
  BETWEEN("columnValuesToBeBetween"),
  MATCH_REGEX("columnValuesToMatchRegex");

  /** The table test that runs a statement written for the check. */
  static final String CUSTOM_SQL = "tableCustomSQLQuery";

  private static final String SEED_FILE = "json/data/tests/%s.json";
  private static final String COLUMNS_FIELD = "columns";
  private final String definition;
  private final Set<ColumnDataType> supported;

  OntologyBuiltinTest(final String definition) {
    this.definition = definition;
    this.supported = Set.copyOf(listOrEmpty(seed(definition).getSupportedDataTypes()));
  }

  private static TestDefinition seed(final String definition) {
    try {
      return JsonUtils.readValue(
          CommonUtil.getResourceAsStream(
              OntologyBuiltinTest.class.getClassLoader(), String.format(SEED_FILE, definition)),
          TestDefinition.class);
    } catch (final IOException unread) {
      throw new UncheckedIOException(unread);
    }
  }

  /**
   * True when the definition takes a test on the column: it is a column of the table itself and
   * not a field inside one, and the definition supports its data type.
   */
  boolean takes(final List<String> path, final Column column) {
    return path.size() == 1 && supported.contains(column.getDataType());
  }

  /** The test on one column of the table, with its parameters. */
  Test.Builtin on(
      final Table table, final String column, final List<TestCaseParameterValue> parameters) {
    final String link =
        new EntityLink(
                Entity.TABLE,
                table.getFullyQualifiedName(),
                COLUMNS_FIELD,
                FullyQualifiedName.quoteName(column),
                null)
            .getLinkString();
    return new Test.Builtin(definition, link, parameters);
  }

  /** The link of a test on the table as a whole. */
  static String tableLink(final Table table) {
    return new EntityLink(Entity.TABLE, table.getFullyQualifiedName()).getLinkString();
  }

  static TestCaseParameterValue parameter(final String name, final String value) {
    return new TestCaseParameterValue().withName(name).withValue(value);
  }
}
