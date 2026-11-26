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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.RecordStatement;
import org.openmetadata.service.ontology.OntologyMappingShapes.Ask;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;
import org.openmetadata.service.ontology.sql.SqlEngineFamily;

/**
 * The golden SQL of the statements about records: one file for each engine family, mapping shape
 * and statement. {@link OntologyStatementGoldenWriter} writes a file that does not exist yet, and
 * {@link OntologyStatementGoldenTest} only reads them.
 */
final class OntologyStatementGoldens {
  static final String DIRECTORY = OntologyMappingShapes.GOLDEN_STATEMENTS;

  /** The service type whose statements stand for its engine family. */
  private static final Map<SqlEngineFamily, String> SERVICE_TYPES = serviceTypes();

  private OntologyStatementGoldens() {}

  /** One statement of one shape as one engine family writes it. */
  record Golden(SqlEngineFamily family, Shape shape, Ask ask) {
    /** The path of the file under the test resources. */
    String resource() {
      return shape.golden(family.name().toLowerCase(Locale.ROOT), ask);
    }

    /** The text of the file: the statement for a person to read, and a line break. */
    String text() {
      final RecordStatement statement = statement();
      return statement.family().finish(statement.text()).sql() + "\n";
    }

    /** What each result column of the statement holds, one line for each. */
    List<String> columns() {
      return OntologyMappingShapeModel.plan(statement());
    }

    private RecordStatement statement() {
      return new OntologyMappingShapeModel(shape, SERVICE_TYPES.get(family)).statement(ask);
    }

    @Override
    public String toString() {
      return resource();
    }
  }

  static List<Golden> all() {
    final List<Golden> goldens = new ArrayList<>();
    for (final SqlEngineFamily family : SERVICE_TYPES.keySet()) {
      for (final Shape shape : shapes()) {
        shape.asks().forEach(ask -> goldens.add(new Golden(family, shape, ask)));
      }
    }
    return goldens;
  }

  /** The seven mapping shapes, then the seven that hold the link counts of a relation. */
  static List<Shape> shapes() {
    return Stream.concat(OntologyMappingShapes.all().stream(), OntologyLinkShapes.all().stream())
        .toList();
  }

  private static Map<SqlEngineFamily, String> serviceTypes() {
    final Map<SqlEngineFamily, String> types = new LinkedHashMap<>();
    types.put(SqlEngineFamily.POSTGRES, "Postgres");
    types.put(SqlEngineFamily.REDSHIFT, "Redshift");
    types.put(SqlEngineFamily.TRINO, "Trino");
    types.put(SqlEngineFamily.MYSQL, "Mysql");
    types.put(SqlEngineFamily.CLICKHOUSE, "Clickhouse");
    types.put(SqlEngineFamily.BIGQUERY, "BigQuery");
    types.put(SqlEngineFamily.SNOWFLAKE, "Snowflake");
    types.put(SqlEngineFamily.SPARK, "Databricks");
    types.put(SqlEngineFamily.TSQL, "Mssql");
    return types;
  }
}
