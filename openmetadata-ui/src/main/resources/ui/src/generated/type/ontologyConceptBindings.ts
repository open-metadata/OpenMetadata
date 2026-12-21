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
 * The binding revision of a native concept, stored separately from semantic definitions and
 * releases. Documents written before 2.1 also carried the bindings themselves, which now
 * live in ontology_concept_binding rows.
 */
export interface OntologyConceptBindings {
    /**
     * Bindings of documents written before 2.1. Read only by the migration that copies them
     * into rows.
     */
    assets?:  AssetBinding[];
    revision: number;
}

export interface AssetBinding {
    assetId:   string;
    assetType: AssetType;
    columns?:  ColumnBinding[];
    /**
     * Tables only. Absent on bindings written before roles existed and on bindings nobody has
     * assigned.
     */
    role?: Role;
    /**
     * Tables only. Setting or changing it also requires ViewSampleData on the table.
     */
    rowFilter?: RowFilter;
    /**
     * Tables only. Present exactly when the binding has a role.
     */
    subjectKey?: Array<string[]>;
}

export enum AssetType {
    APIEndpoint = "apiEndpoint",
    Chart = "chart",
    Container = "container",
    Dashboard = "dashboard",
    DashboardDataModel = "dashboardDataModel",
    Metric = "metric",
    Mlmodel = "mlmodel",
    Pipeline = "pipeline",
    SearchIndex = "searchIndex",
    StoredProcedure = "storedProcedure",
    Table = "table",
    Topic = "topic",
}

export interface ColumnBinding {
    columnPath: string[];
    /**
     * Required when the property is an OBJECT property, and not allowed otherwise. Columns
     * bound before joins existed carry none.
     */
    join?:      ColumnJoin;
    propertyId: string;
}

/**
 * Required when the property is an OBJECT property, and not allowed otherwise. Columns
 * bound before joins existed carry none.
 *
 * How a column bound to an OBJECT property reaches the table that holds the related
 * records. A key of several columns takes one pair per column.
 */
export interface ColumnJoin {
    on:     JoinColumnPair[];
    status: JoinStatus;
    /**
     * The table that holds the related records. It sits in the same database as the bound table.
     */
    targetAssetId: string;
}

/**
 * One equality of a join. `child` is a column of the bound table and `parent` is a column
 * of the target table.
 */
export interface JoinColumnPair {
    child:  string[];
    parent: string[];
}

/**
 * Whether a join is confirmed. A join is `confirmed` when a person confirmed it through the
 * bindings API, or when a change set wrote it and the bound table declares that foreign
 * key. An `inferred` join is a proposal.
 */
export enum JoinStatus {
    Confirmed = "confirmed",
    Inferred = "inferred",
}

/**
 * Tables only. Absent on bindings written before roles existed and on bindings nobody has
 * assigned.
 *
 * How a bound table takes part in the records of its class. An `identity` table defines the
 * records, and a class has at most one. A `contributing` table adds columns or relations to
 * records the identity table defines. A binding without a role is unassigned.
 */
export enum Role {
    Contributing = "contributing",
    Identity = "identity",
}

/**
 * Tables only. Setting or changing it also requires ViewSampleData on the table.
 *
 * One comparison on one column of the bound table that says which rows belong to the class.
 * A write that sets or changes it parses each value as the data type of the column and
 * refuses a value that does not parse. The value is stored as written.
 */
export interface RowFilter {
    column:   string[];
    operator: RowFilterOperator;
    /**
     * The value the column is compared with. A string of at most 1024 characters, a number or a
     * boolean for the comparison operators, an array of 1 to 100 of those for `in`, and absent
     * for `isNull` and `isNotNull`.
     */
    value?: any;
}

/**
 * The closed set of row filter comparisons. `equals`, `notEquals`, `lessThan`,
 * `lessThanOrEquals`, `greaterThan` and `greaterThanOrEquals` compare the column with one
 * value. `in` matches any of a list of values. `isNull` and `isNotNull` take no value.
 */
export enum RowFilterOperator {
    Equals = "equals",
    GreaterThan = "greaterThan",
    GreaterThanOrEquals = "greaterThanOrEquals",
    In = "in",
    IsNotNull = "isNotNull",
    IsNull = "isNull",
    LessThan = "lessThan",
    LessThanOrEquals = "lessThanOrEquals",
    NotEquals = "notEquals",
}
