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
 * One table binding of one class, as a change set operation carries it. The class and each
 * property are named by IRI, so the operation can refer to definitions that the same change
 * set creates. Applying it adds or replaces the binding of this table and keeps the other
 * bindings of the class.
 */
export interface OntologyBindingChange {
    /**
     * Full IRI of the class the table is bound to.
     */
    classIri: string;
    columns?: ColumnBinding[];
    role?:    Role;
    /**
     * Applying an operation that sets or changes it also requires ViewSampleData on the table.
     */
    rowFilter?: RowFilter;
    /**
     * Present exactly when the binding has a role.
     */
    subjectKey?: Array<string[]>;
    /**
     * The table that holds records of the class.
     */
    tableId: string;
}

/**
 * One property bound to one column of the table.
 */
export interface ColumnBinding {
    columnPath: string[];
    /**
     * Required when the property is an OBJECT property, and not allowed otherwise.
     */
    join?: Join;
    /**
     * Full IRI of a DATA or OBJECT property of the ontology.
     */
    propertyIri: string;
}

/**
 * Required when the property is an OBJECT property, and not allowed otherwise.
 *
 * How a column bound to an OBJECT property reaches the table that holds the related
 * records. It carries no status. A join that a change set writes is stored as `confirmed`
 * when the bound table declares a foreign key onto the target table on exactly these column
 * pairs, in any order, and as `inferred` otherwise. The change set cannot ask for either.
 */
export interface Join {
    on: JoinColumnPair[];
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
 * How a bound table takes part in the records of its class. An `identity` table defines the
 * records, and a class has at most one. A `contributing` table adds columns or relations to
 * records the identity table defines. A binding without a role is unassigned.
 */
export enum Role {
    Contributing = "contributing",
    Identity = "identity",
}

/**
 * Applying an operation that sets or changes it also requires ViewSampleData on the table.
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
