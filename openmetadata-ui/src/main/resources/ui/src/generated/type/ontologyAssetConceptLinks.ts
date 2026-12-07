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
 * The ontology concepts one catalog asset is bound to, each with the columns bound to the
 * concept's properties. Concepts the reader cannot view and archived ontologies contribute
 * nothing.
 */
export interface OntologyAssetConceptLinks {
    links: Link[];
}

export interface Link {
    columns:  ColumnBinding[];
    concept:  EntityReference;
    ontology: EntityReference;
}

export interface ColumnBinding {
    column?:    Column;
    columnPath: string[];
    /**
     * The join as stored, so a client can send the binding back unchanged.
     */
    join?: ColumnJoin;
    /**
     * The join's target table. Absent when the column has no join, or when the table is deleted
     * or hidden from the reader.
     */
    joinTarget?: EntityReference;
    property?:   EntityReference;
    propertyId:  string;
    /**
     * Unresolved when the exact column is missing or the property is unavailable or no longer
     * applicable. No rename inference is performed.
     */
    state: State;
}

export interface Column {
    dataType:            DataType;
    dataTypeDisplay?:    string;
    description?:        string;
    displayName?:        string;
    fullyQualifiedName?: string;
    name:                string;
}

/**
 * This enum defines the type of data stored in a column.
 */
export enum DataType {
    AggState = "AGG_STATE",
    Aggregatefunction = "AGGREGATEFUNCTION",
    Array = "ARRAY",
    Bigint = "BIGINT",
    Binary = "BINARY",
    Bit = "BIT",
    Bitmap = "BITMAP",
    Blob = "BLOB",
    Boolean = "BOOLEAN",
    Bytea = "BYTEA",
    Byteint = "BYTEINT",
    Bytes = "BYTES",
    CIDR = "CIDR",
    Char = "CHAR",
    Clob = "CLOB",
    Date = "DATE",
    Datetime = "DATETIME",
    Datetimerange = "DATETIMERANGE",
    Decimal = "DECIMAL",
    Double = "DOUBLE",
    Enum = "ENUM",
    Error = "ERROR",
    Fixed = "FIXED",
    Float = "FLOAT",
    Geography = "GEOGRAPHY",
    Geometry = "GEOMETRY",
    Heirarchy = "HEIRARCHY",
    Hierarchyid = "HIERARCHYID",
    Hll = "HLL",
    Hllsketch = "HLLSKETCH",
    Image = "IMAGE",
    Inet = "INET",
    Int = "INT",
    Interval = "INTERVAL",
    Ipv4 = "IPV4",
    Ipv6 = "IPV6",
    JSON = "JSON",
    Kpi = "KPI",
    Largeint = "LARGEINT",
    Long = "LONG",
    Longblob = "LONGBLOB",
    Lowcardinality = "LOWCARDINALITY",
    Macaddr = "MACADDR",
    Map = "MAP",
    Measure = "MEASURE",
    MeasureHidden = "MEASURE HIDDEN",
    MeasureVisible = "MEASURE VISIBLE",
    Mediumblob = "MEDIUMBLOB",
    Mediumtext = "MEDIUMTEXT",
    Money = "MONEY",
    Ntext = "NTEXT",
    Null = "NULL",
    Number = "NUMBER",
    Numeric = "NUMERIC",
    PGLsn = "PG_LSN",
    PGSnapshot = "PG_SNAPSHOT",
    Point = "POINT",
    Polygon = "POLYGON",
    QuantileState = "QUANTILE_STATE",
    Record = "RECORD",
    Rowid = "ROWID",
    Set = "SET",
    Smallint = "SMALLINT",
    Spatial = "SPATIAL",
    String = "STRING",
    Struct = "STRUCT",
    Super = "SUPER",
    Table = "TABLE",
    Text = "TEXT",
    Time = "TIME",
    Timestamp = "TIMESTAMP",
    Timestampz = "TIMESTAMPZ",
    Tinyint = "TINYINT",
    Tsquery = "TSQUERY",
    Tsvector = "TSVECTOR",
    Tuple = "TUPLE",
    TxidSnapshot = "TXID_SNAPSHOT",
    UUID = "UUID",
    Uint = "UINT",
    Union = "UNION",
    Unknown = "UNKNOWN",
    Varbinary = "VARBINARY",
    Varchar = "VARCHAR",
    Variant = "VARIANT",
    XML = "XML",
    Year = "YEAR",
}

/**
 * The join as stored, so a client can send the binding back unchanged.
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
 * The join's target table. Absent when the column has no join, or when the table is deleted
 * or hidden from the reader.
 *
 * This schema defines the EntityReference type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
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
 * Unresolved when the exact column is missing or the property is unavailable or no longer
 * applicable. No rename inference is performed.
 */
export enum State {
    Resolved = "resolved",
    Unresolved = "unresolved",
}
