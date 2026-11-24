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

import java.util.List;
import java.util.Optional;
import org.openmetadata.service.ontology.OntologyRecordMapping.JoinPair;
import org.openmetadata.service.ontology.OntologyRecordMapping.MappedTable;
import org.openmetadata.service.ontology.sql.SqlEngineFamily;
import org.openmetadata.service.ontology.sql.TypedRowFilter;
import org.openmetadata.service.ontology.sql.TypedValue;

/**
 * Which records of a class a test counts. The compile makes one only from a mapping it
 * has checked: every column a probe names is in its table, every filter and value is parsed, and
 * every table is in one database on an engine that statements are written for. {@link
 * OntologyShapeCheckSql} writes the statement and can refuse nothing.
 */
sealed interface OntologyCheckProbe {
  Reach reach();

  /**
   * A table as a statement reads it.
   *
   * @param filter the row filter of its binding with its values parsed, or null when it has none
   */
  record ReadTable(MappedTable table, TypedRowFilter filter) {}

  /**
   * How a statement gets from the records of the class to the values of a property.
   *
   * @param holder the contributing table that holds the property, or null when the identity table
   *     holds it
   * @param keyPairs each column of the subject key of the identity table with the column of the
   *     holder's subject key that it equals, or no pair when the identity table holds the property
   */
  record Reach(
      SqlEngineFamily family, ReadTable identity, ReadTable holder, List<JoinPair> keyPairs) {
    boolean joinsHolder() {
      return holder != null;
    }
  }

  /** Records with fewer than {@code count} distinct values in {@code columns}. */
  record FewerValues(Reach reach, List<List<String>> columns, int count)
      implements OntologyCheckProbe {}

  /** Records with more than {@code count} distinct values in {@code columns}. */
  record MoreValues(Reach reach, List<List<String>> columns, int count)
      implements OntologyCheckProbe {}

  /** Records with a value in {@code column} that is none of {@code allowed}. */
  record OutsideList(Reach reach, List<String> column, List<TypedValue> allowed)
      implements OntologyCheckProbe {}

  /** Records with a value in {@code column} below {@code min} or above {@code max}. */
  record OutsideRange(
      Reach reach, List<String> column, Optional<TypedValue> min, Optional<TypedValue> max)
      implements OntologyCheckProbe {}

  /**
   * Records with a value in {@code column} that {@code pattern} does not match. The compile makes
   * one for the Postgres service type only, and the statement is written in its syntax.
   *
   * @param pattern the regular expression as Postgres reads it, a text value of the column
   */
  record Unmatched(Reach reach, List<String> column, TypedValue pattern)
      implements OntologyCheckProbe {}

  /**
   * Records with a value of a relation that is no record of the class the relation must reach.
   *
   * @param on each column of the join in the table that holds the relation, with the column of
   *     {@code target} that it equals
   * @param target the identity table of the class the values must be records of
   */
  record NoRecord(Reach reach, List<JoinPair> on, ReadTable target) implements OntologyCheckProbe {}
}
