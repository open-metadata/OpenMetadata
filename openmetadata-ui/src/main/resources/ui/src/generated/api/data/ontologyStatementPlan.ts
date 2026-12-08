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
 * One generated SELECT about the records of a class, with a column plan that says what each
 * result column holds. A record is a row of the identity table of its class, and its id is
 * the class IRI with the values of the subject key of that table. OpenMetadata writes the
 * statement and never runs it
 * (ADR:2026-11-22-record-statements-start-from-the-identity-table).
 */
export interface OntologyStatementPlan {
    /**
     * The binding revision of every class whose bindings the statement read. A statement that
     * follows a relation names both classes.
     */
    bindingRevisions: BindingRevision[];
    /**
     * The result columns in order.
     */
    columns: Column[];
    dialect: Dialect;
    /**
     * The same statement with every colon written as a backslash and a colon. It is the only
     * form to run through a SQLAlchemy `text()` call, which reads `\:` as a colon and would
     * read a bare colon as the start of a bind parameter.
     */
    escapedSql: string;
    /**
     * Whether the statement asks for one row more than `rowCap`. That row is not part of the
     * answer. It says only that more rows exist.
     */
    extraRow: boolean;
    family:   EngineFamily;
    /**
     * What an aggregate over a relation counts. Absent on every other statement, including the
     * count of a class.
     */
    measure?: Measure;
    /**
     * The indexes of the result columns that hold the key of the related record, in key order,
     * for a client to send the values of these columns in the last row it keeps as `after` and
     * read the next page. Only an `expand` statement sets it, and only when every column of its
     * related key has a type the generator writes values for, such as a number or a string and
     * not JSON. Every other statement leaves it empty, `topRecords` too, though it orders by
     * its count. An empty list means the statement takes no `after`.
     */
    orderedBy?: number[];
    relation?:  Relation;
    /**
     * The most rows a reader takes from the result. `find` and `expand` take 25, `open` takes
     * 100, a relation count takes 8, and a class count and a link count take 1.
     */
    rowCap: number;
    /**
     * Name of the database service that holds the tables the statement reads.
     */
    service: string;
    /**
     * Type of that database service.
     */
    serviceType: string;
    /**
     * The statement for a person to read, with every colon written as a colon. It is a single
     * SELECT in the dialect of the engine and carries its own `LIMIT` or `TOP`. Do not pass it
     * to a library that reads `:name` as a bind parameter.
     */
    sql:       string;
    statement: StatementKind;
    /**
     * Fully qualified names of the tables the statement reads, in join order. A table the
     * caller may not view is never listed.
     */
    tables:  string[];
    version: VersionRead;
}

/**
 * The binding revision of one class whose bindings the statement was built from.
 */
export interface BindingRevision {
    /**
     * IRI of the class.
     */
    classIri: string;
    /**
     * Id of the class.
     */
    conceptId: string;
    /**
     * Revision of the bindings of the class, as the bindings endpoint returns it.
     */
    revision: number;
}

/**
 * One result column of the statement.
 */
export interface Column {
    /**
     * IRI of the class whose record the column describes. A `count` column of a class count
     * carries the counted class, and a `count` column of a relation carries the class of the
     * records that were counted.
     */
    classIri: string;
    /**
     * Position of the column in each result row, from zero.
     */
    index: number;
    /**
     * Whether the column is part of a record key. It is true for every `key` column, and a key
     * column always holds its real value.
     */
    key?: boolean;
    /**
     * For a `key` column, its position in the subject key of the class, from zero.
     */
    keyPart?: number;
    kind:     ColumnKind;
    /**
     * Whether the request's mask withholds the column. A masked column that is not a key column
     * is written as `NULL`, so its value never leaves the database. A masked key column is
     * still written as the column, because the caller needs the key to identify the record.
     */
    masked?: boolean;
    /**
     * For a `displayName` or `property` column, the IRI of the data property it holds.
     */
    propertyIri?: string;
}

/**
 * What a result column holds. `key` is one part of a record key. `displayName` is the value
 * of the display name property of the class. `property` is the value of one data property.
 * `count` is a number of records.
 */
export enum ColumnKind {
    Count = "count",
    DisplayName = "displayName",
    Key = "key",
    Property = "property",
}

/**
 * Identifier quoting family of the bound table's service.
 */
export enum Dialect {
    ANSI = "ansi",
    Bigquery = "bigquery",
    Mysql = "mysql",
    Snowflake = "snowflake",
    Spark = "spark",
    Tsql = "tsql",
}

/**
 * The engines that read a name, a string and a `LIKE` pattern the same way. The family of
 * the service writes every name and every value of the statement.
 */
export enum EngineFamily {
    Bigquery = "bigquery",
    Clickhouse = "clickhouse",
    Mysql = "mysql",
    Postgres = "postgres",
    Redshift = "redshift",
    Snowflake = "snowflake",
    Spark = "spark",
    Trino = "trino",
    Tsql = "tsql",
}

/**
 * What an aggregate over a relation counts. Absent on every other statement, including the
 * count of a class.
 *
 * What an aggregate over a relation counts. `topRecords` returns the 8 records of the class
 * that relate to the most records along the relation, each with its count. Each record's
 * number counts its joined rows, so a pair that two rows hold counts twice. In either
 * direction the related record must exist, with a whole key, and pass the row filter of its
 * class, which a forward link count does not ask. So the numbers need not add up to
 * `linkCount`. `linkCount` returns one number, the links of the relation. A link is a pair
 * of a record of the class that binds the relation and an object key with no null part. The
 * record passes the row filter of its class, and a row of a link table or another
 * contributing table counts only when it passes that table's own row filter. Forward from
 * the binding class the count is every link. Inverse from the other class it is the links
 * whose object is a record of the start class, and the object need not be a record when the
 * count starts from the binding class. A request that names none asks for `topRecords`.
 */
export enum Measure {
    LinkCount = "linkCount",
    TopRecords = "topRecords",
}

/**
 * The relation a statement follows.
 */
export interface Relation {
    direction: Direction;
    /**
     * IRI of the object property.
     */
    propertyIri: string;
    /**
     * IRI of the class at the far end of the relation.
     */
    relatedClassIri: string;
}

/**
 * Which way a statement follows a relation. `forward` goes from a record of the class that
 * binds the relation to the records it names. `inverse` goes from a named record back to
 * the records that name it.
 */
export enum Direction {
    Forward = "forward",
    Inverse = "inverse",
}

/**
 * What a statement asks. `find` lists records of a class. `expand` lists the records that
 * one record relates to. `open` reads every bound column of one record. `aggregate` counts.
 */
export enum StatementKind {
    Aggregate = "aggregate",
    Expand = "expand",
    Find = "find",
    Open = "open",
}

/**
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
