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
import org.openmetadata.schema.api.data.OntologyShapeCheckReason;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.ontology.OntologyShapeCheckFacts.Place;

/**
 * How one part of a shape constraint is checked on the tables of a class
 * (ADR:2026-11-23-a-shape-check-is-exact-or-it-is-not-offered). Only a check holds tests and only
 * a refusal holds a reason.
 */
sealed interface OntologyPartOutcome {
  /** Tests that find a violation exactly when a record breaks the part, one for each table. */
  record Check(List<TableCheck> checks) implements OntologyPartOutcome {}

  /** The table bindings already hold the part for every record, so nothing is tested. */
  record HeldByMapping() implements OntologyPartOutcome {}

  /** The class binds the property in no column, or the version read has no such property. */
  record NotMapped() implements OntologyPartOutcome {}

  /** No test finds exactly the records that break the part. */
  record NotEnforceable(OntologyShapeCheckReason reason) implements OntologyPartOutcome {}

  /**
   * One test on the table that holds the property.
   *
   * @param columns the columns of that table whose values the test reads
   * @param read every binding row the test was built from
   */
  record TableCheck(Place place, List<List<String>> columns, Test test, List<BindingRow> read) {}

  /** What runs: a test definition the catalog ships with, or a statement written for the part. */
  sealed interface Test {
    /** A column test, as a request to create a test case takes it. */
    record Builtin(String definition, String entityLink, List<TestCaseParameterValue> parameters)
        implements Test {}

    /** A statement that counts the records in violation. */
    record Generated(OntologyCheckProbe probe) implements Test {}
  }
}
