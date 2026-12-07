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
 * How each constraint of the shapes that target a class is checked on the tables the class
 * binds. A constraint is answered part by part: by a data quality test that finds a
 * violation exactly when a record breaks the part, by nothing because the mapping already
 * holds it, or not at all, and then with the reason. Nothing is created, scheduled or run
 * (ADR:2026-11-23-a-shape-check-is-exact-or-it-is-not-offered).
 */
export interface OntologyShapeChecks {
    /**
     * IRI of the class.
     */
    classIri: string;
    /**
     * Id of the class.
     */
    conceptId: string;
    /**
     * The shapes of that version that target the class and that the caller may view, in name
     * order. A shape that targets a parent of the class is not listed.
     */
    shapes: CheckedShape[];
    /**
     * The version of the ontology that the class, its shapes and its properties were read from.
     * Table bindings sit outside versions and are always current.
     */
    version: VersionRead;
}

/**
 * One shape that targets the class.
 */
export interface CheckedShape {
    /**
     * The constraints of the shape, in the order the shape holds them.
     */
    constraints: CheckedConstraint[];
    /**
     * Id of the shape.
     */
    id: string;
    /**
     * Name of the shape.
     */
    name:     string;
    severity: Severity;
}

/**
 * One constraint of a shape with the answer for each part it states.
 */
export interface CheckedConstraint {
    /**
     * Id of the constraint within its shape.
     */
    id: string;
    /**
     * The parts the constraint states, in the order `minCount`, `maxCount`, `class`,
     * `datatype`, `range`, `in`, `pattern`.
     */
    parts: CheckedPart[];
    /**
     * IRI of the property the constraint is about. Absent when the caller may not view that
     * property.
     */
    path?: string;
}

/**
 * How one part of a constraint is checked. When the class binds the property in several
 * tables and they do not all give the same answer, the part has one entry for each answer.
 */
export interface CheckedPart {
    /**
     * One test for each table. Present exactly when the outcome is `check`.
     */
    checks?: Check[];
    outcome: Outcome;
    part:    Part;
    /**
     * Present exactly when the outcome is `notEnforceable`.
     */
    reason?: Reason;
}

/**
 * One data quality test on one table: the test `tableCustomSQLQuery` with a statement
 * written for the part. `testDefinition`, `entityLink` and `parameterValues` are what a
 * request to create a test case takes. The result of the test is 0 violations exactly when
 * every record of the class satisfies the part.
 */
export interface Check {
    /**
     * The columns of that table that hold the values the test reads: the bound column of a data
     * property, or the columns of the join of a relation.
     */
    columns: Array<string[]>;
    /**
     * The table that the test is created on.
     */
    entityLink: string;
    /**
     * Lowercase hex SHA-256 of the shape id, the constraint id, the part, the class id, the
     * table id and the bound column path. It names the check and does not depend on a value of
     * the constraint, so a changed bound keeps it.
     */
    identity: string;
    /**
     * The statement that lists the keys of the records in violation, for a person to read.
     */
    inspectionQuery: string;
    /**
     * The parameters of the test: the statement in `sqlExpression`, with every colon written as
     * a backslash and a colon, then `strategy` `COUNT`, `operator` `<=` and `threshold` `0`.
     * The statement returns one number, the records in violation.
     */
    parameterValues: TestCaseParameterValue[];
    /**
     * How the check stands as a test on its table.
     */
    proposal?: Proposal;
    /**
     * Every table binding the check read: the identity table of the class, the table that holds
     * the property, and the identity table of the class a `class` part names. All revisions
     * come from one consistent read.
     */
    readBindings: ReadBinding[];
    /**
     * The table the test belongs to: the one whose binding holds the property, which is a link
     * table when a link table holds a relation.
     */
    table: EntityReference;
    /**
     * Fully qualified name of the test definition, which is `tableCustomSQLQuery` for every
     * check.
     */
    testDefinition: string;
}

/**
 * This schema defines the parameter values that can be passed for a Test Case.
 */
export interface TestCaseParameterValue {
    /**
     * name of the parameter. Must match the parameter names in testCaseParameterDefinition
     */
    name?: string;
    /**
     * value to be passed for the Parameters. These are input from Users. We capture this in
     * string and convert during the runtime.
     */
    value?: string;
    [property: string]: any;
}

/**
 * How the check stands as a test on its table.
 *
 * How a check stands as a test on its table. A reference is left out when the caller may
 * not view the task or the test case.
 */
export interface Proposal {
    /**
     * Status of the latest result of the test case. Absent when it has no result or the caller
     * may not view the test case.
     */
    latestResultStatus?: TestCaseStatus;
    /**
     * Time of the latest result of the test case.
     */
    latestResultTimestamp?: number;
    state:                  ProposalState;
    /**
     * The suggestion task. Present for `proposed` and `rejected` when the caller may view it.
     */
    task?: EntityReference;
    /**
     * The test case. Present for `accepted` when the caller may view it.
     */
    testCase?: EntityReference;
}

/**
 * Status of the latest result of the test case. Absent when it has no result or the caller
 * may not view the test case.
 *
 * Status of Test Case run.
 */
export enum TestCaseStatus {
    Aborted = "Aborted",
    Failed = "Failed",
    Queued = "Queued",
    Success = "Success",
}

/**
 * Whether a check has reached its table as a test case. `none`: no proposal exists.
 * `proposed`: a suggestion task is open. `rejected`: a person rejected the suggestion of
 * the current content. `accepted`: the test case exists.
 */
export enum ProposalState {
    Accepted = "accepted",
    None = "none",
    Proposed = "proposed",
    Rejected = "rejected",
}

/**
 * The suggestion task. Present for `proposed` and `rejected` when the caller may view it.
 *
 * This schema defines the EntityReference type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
 *
 * The test case. Present for `accepted` when the caller may view it.
 *
 * The table the test belongs to: the one whose binding holds the property, which is a link
 * table when a link table holds a relation.
 */
export interface EntityReference {
    /**
     * If true the entity referred to has been soft-deleted.
     */
    deleted?: boolean;
    /**
     * Optional description of entity.
     */
    description?: string;
    /**
     * Display Name that identifies this entity.
     */
    displayName?: string;
    /**
     * Fully qualified name of the entity instance. For entities such as tables, databases
     * fullyQualifiedName is returned in this field. For entities that don't have name hierarchy
     * such as `user` and `team` this will be same as the `name` field.
     */
    fullyQualifiedName?: string;
    /**
     * Link to the entity resource.
     */
    href?: string;
    /**
     * Unique identifier that identifies an entity instance.
     */
    id: string;
    /**
     * If true the relationship indicated by this entity reference is inherited from the parent
     * entity.
     */
    inherited?: boolean;
    /**
     * Name of the entity instance.
     */
    name?: string;
    /**
     * Entity type/class name - Examples: `database`, `table`, `metrics`, `databaseService`,
     * `dashboardService`...
     */
    type: string;
}

/**
 * One table binding that a check was built from, with the binding revision of its class.
 */
export interface ReadBinding {
    /**
     * Id of the bound table.
     */
    assetId: string;
    /**
     * Id of the class that binds the table.
     */
    conceptId: string;
    /**
     * Revision of the bindings of the class, as the bindings endpoint returns it.
     */
    revision: number;
}

/**
 * How a part is checked. `check` carries the tests that check it. `heldByMapping` needs no
 * test, because the table bindings already hold the part for every record. `notMapped`
 * means the class binds the property in no column, or the version read has no such
 * property. `notEnforceable` means no test finds exactly the records that break the part,
 * and `reason` says why. `hidden` means the caller may not view a table the answer rests
 * on, or the property the constraint is about.
 */
export enum Outcome {
    Check = "check",
    HeldByMapping = "heldByMapping",
    Hidden = "hidden",
    NotEnforceable = "notEnforceable",
    NotMapped = "notMapped",
}

/**
 * One part of a constraint. `range` is `minInclusive` and `maxInclusive` together.
 */
export enum Part {
    Class = "class",
    Datatype = "datatype",
    In = "in",
    MaxCount = "maxCount",
    MinCount = "minCount",
    Pattern = "pattern",
    Range = "range",
}

/**
 * Present exactly when the outcome is `notEnforceable`.
 *
 * Why a part has no exact test. `noIdentityTable`: the class binds the property and has no
 * identity table, so it has no records. `severalTables`: the class binds the property in
 * several columns, and a count over all of them has no test. `boundOnInverse`: the class
 * does not bind the relation and another class binds its inverse. `noJoin` and
 * `joinNotConfirmed`: the relation has no join, or one that is only inferred.
 * `notARelation` and `notADataProperty`: the part asks for the other kind of property.
 * `targetClassNotOnJoin`: the class the part names has no identity table where the join
 * arrives. `subclassOnJoinTable`: a subclass of that class has its identity table there
 * too, and the filter of the class would leave its records out. `valuesAreRecords`: the
 * list names records by IRI. `valueDoesNotFitColumn`: a value does not parse as the data
 * type of the column. `tooManyValues`: the list has more than 1,000 values.
 * `columnTypeNotSupported`: the data type of the column takes no such comparison.
 * `datatypeNotSupported`: the datatype is not one this answer reads. `datatypeMismatch`:
 * nothing shows that every value the column can store is of the datatype, because its data
 * type stores other values on this engine or was not read for it. `patternNotPortable`: the
 * pattern leaves the constructs that are known to be read as SHACL reads them, or is too
 * long for a statement. `columnMissing`: a column of the binding left the table.
 * `otherDatabase`: a table sits in another database than the identity table.
 * `engineNotSupported`: no statement is written for the service type, or none that asks
 * this part. A pattern is matched on Postgres only.
 */
export enum Reason {
    BoundOnInverse = "boundOnInverse",
    ColumnMissing = "columnMissing",
    ColumnTypeNotSupported = "columnTypeNotSupported",
    DatatypeMismatch = "datatypeMismatch",
    DatatypeNotSupported = "datatypeNotSupported",
    EngineNotSupported = "engineNotSupported",
    JoinNotConfirmed = "joinNotConfirmed",
    NoIdentityTable = "noIdentityTable",
    NoJoin = "noJoin",
    NotADataProperty = "notADataProperty",
    NotARelation = "notARelation",
    OtherDatabase = "otherDatabase",
    PatternNotPortable = "patternNotPortable",
    SeveralTables = "severalTables",
    SubclassOnJoinTable = "subclassOnJoinTable",
    TargetClassNotOnJoin = "targetClassNotOnJoin",
    TooManyValues = "tooManyValues",
    ValueDoesNotFitColumn = "valueDoesNotFitColumn",
    ValuesAreRecords = "valuesAreRecords",
}

/**
 * How serious a failed constraint is, as SHACL defines the severities.
 */
export enum Severity {
    Info = "Info",
    Violation = "Violation",
    Warning = "Warning",
}

/**
 * The version of the ontology that the class, its shapes and its properties were read from.
 * Table bindings sit outside versions and are always current.
 *
 * The version of the ontology that the statement was built from.
 */
export interface VersionRead {
    kind: Version;
    /**
     * Id of the active release, when the statement read a release.
     */
    releaseId?: string;
    /**
     * Release number of that release.
     */
    releaseRevision?: number;
    /**
     * Semantic version of that release. Absent on a release that has none.
     */
    semanticVersion?: string;
    /**
     * Working revision of the ontology, when the statement read the draft.
     */
    workingRevision?: number;
}

/**
 * Which version of the ontology a statement reads. `release` is the active release. `draft`
 * is the working draft, and reading it takes `EditAll` on the ontology. The class, its
 * properties, the display name flag and the relations come from that version. Bindings sit
 * outside versions and are always current.
 */
export enum Version {
    Draft = "draft",
    Release = "release",
}
