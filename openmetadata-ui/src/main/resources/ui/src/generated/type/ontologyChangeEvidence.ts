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
/**
 * One piece of catalog metadata that supports a change set operation: a table and, when the
 * support is narrower, some of its columns. A caller of the change set API reads and writes
 * only the entries whose table that caller may view.
 */
export interface OntologyChangeEvidence {
    /**
     * The columns of that table the evidence is about. Absent when it is about the table as a
     * whole.
     */
    columns?: Array<string[]>;
    kind:     EvidenceKind;
    /**
     * The table the evidence is about.
     */
    tableId: string;
}

/**
 * The closed set of metadata that can support an operation. `declaredKey` is a key
 * constraint declared on the table. `storedJoinCount` is a join count that the catalog
 * stores for the columns. `testCase` is a data quality test on the table or its columns.
 * `lineage` is lineage that reaches the table or its columns. `profile` is a stored profile
 * of the table or its columns. `name` is the name of the table or of its columns.
 * `sampleData` is values seen in the sample rows that the catalog stores for the table.
 * `sampleDataFetched` is values seen in sample rows read from the source table because the
 * catalog stores none for it. Those rows are not kept. `measured` is a count or a rate
 * computed by running a query against the source table, such as the distinct and null counts
 * of a key column, or the share of the values of a join column that find a match in the
 * target column.
 */
export enum EvidenceKind {
    DeclaredKey = "declaredKey",
    Lineage = "lineage",
    Measured = "measured",
    Name = "name",
    Profile = "profile",
    SampleData = "sampleData",
    SampleDataFetched = "sampleDataFetched",
    StoredJoinCount = "storedJoinCount",
    TestCase = "testCase",
}
