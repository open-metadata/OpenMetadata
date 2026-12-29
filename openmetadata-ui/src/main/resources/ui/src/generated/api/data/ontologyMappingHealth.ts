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
 * One page of what an editor must fix before the table bindings of an ontology's classes
 * can be read as records. The check reads catalog metadata only and never queries a bound
 * table. It examines table bindings in class then table id order, a bounded number per
 * request, and names only tables the caller may view. A hidden or deleted table contributes
 * no entry, name or count.
 */
export interface OntologyMappingHealth {
    /**
     * Cursor for the next page. Absent when no table bindings follow. A page can hold no
     * entries while a cursor follows.
     */
    after?:  string;
    entries: Entry[];
    /**
     * The ontology's mapping source, when it names one.
     */
    mappingSource?: EntityReference;
}

/**
 * One finding. `type` decides which of the other fields are present.
 */
export interface Entry {
    /**
     * The bound table the finding is about. Absent on `noIdentityTable` and `multipleDatabases`.
     */
    asset?: EntityReference;
    /**
     * A column of `asset`: the bound column on `relationColumnWithoutJoin`, `joinNotConfirmed`
     * and `columnTypeMismatch`, the key column on `keyTypeMismatch` and `sensitiveKeyColumn`,
     * and the child column on `joinTypeMismatch`.
     */
    columnPath?: string[];
    /**
     * The class the finding is about. Absent on `multipleDatabases`.
     */
    concept?: EntityReference;
    /**
     * The database of `asset` on `outsideMappingSource`, and every database found so far on
     * `multipleDatabases`.
     */
    databases?: EntityReference[];
    /**
     * Data type of `columnPath` on the type findings and on `columnTypeMismatch`.
     */
    dataType?: DataType;
    /**
     * Number of subject key columns of `asset`, on `keyLengthMismatch`.
     */
    keyLength?: number;
    /**
     * The property of the bound column on the relation column, join and `columnTypeMismatch`
     * findings, when the caller may view it.
     */
    property?: EntityReference;
    /**
     * The IRI of the XSD datatype that is the range of `property`, on `columnTypeMismatch`.
     */
    propertyDatatype?: string;
    /**
     * The identity table on the key findings, and the join target on the join findings when the
     * caller may view it.
     */
    relatedAsset?: EntityReference;
    /**
     * The column of `relatedAsset` that `columnPath` is paired with, on `keyTypeMismatch` and
     * `joinTypeMismatch`.
     */
    relatedColumnPath?: string[];
    /**
     * Data type of `relatedColumnPath` on the type findings.
     */
    relatedDataType?: DataType;
    /**
     * Number of subject key columns of the identity table, on `keyLengthMismatch`.
     */
    relatedKeyLength?: number;
    type:              EntryType;
}

/**
 * The bound table the finding is about. Absent on `noIdentityTable` and
 * `multipleDatabases`.
 *
 * This schema defines the EntityReference type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
 *
 * The class the finding is about. Absent on `multipleDatabases`.
 *
 * The property of the bound column on the relation column, join and `columnTypeMismatch`
 * findings, when the caller may view it.
 *
 * The identity table on the key findings, and the join target on the join findings when the
 * caller may view it.
 *
 * The ontology's mapping source, when it names one.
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
 * Data type of `columnPath` on the type findings and on `columnTypeMismatch`.
 *
 * This enum defines the type of data stored in a column.
 *
 * Data type of `relatedColumnPath` on the type findings.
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
 * What is wrong. `noIdentityTable`: the class has table bindings and none is its identity
 * table. `unassignedBinding`: the table binding has no role. `relationColumnWithoutJoin`: a
 * column bound to an OBJECT property has no join. `relationWithoutJoin`: an OBJECT property
 * whose domain class and range class both have an identity table has no table binding
 * joining them. `joinNotConfirmed`: a join is still `inferred`. `keyLengthMismatch`: a
 * contributing table's subject key has a different number of columns than the identity
 * table's. `keyTypeMismatch`: a contributing table's key column and the identity table's
 * key column at the same position hold different kinds of data. `joinTypeMismatch`: the two
 * columns of a join pair hold different kinds of data. `outsideMappingSource`: the bound
 * table sits outside the ontology's mapping source. `multipleDatabases`: the ontology names
 * no mapping source and its bound tables sit in more than one database. It is reported on
 * each page that finds a database no earlier page found, once two are known.
 * `sensitiveKeyColumn`: a subject key column of a table that has a role is tagged
 * `PII.Sensitive`, or sits under a column that is, or its table is, so its sample data and
 * profile are masked. `columnTypeMismatch`: a column bound to a DATA property whose range
 * is one XSD datatype holds a kind of data that datatype does not fit, for example a text
 * column for an integer property. Both are advice and refuse nothing.
 */
export enum EntryType {
    ColumnTypeMismatch = "columnTypeMismatch",
    JoinNotConfirmed = "joinNotConfirmed",
    JoinTypeMismatch = "joinTypeMismatch",
    KeyLengthMismatch = "keyLengthMismatch",
    KeyTypeMismatch = "keyTypeMismatch",
    MultipleDatabases = "multipleDatabases",
    NoIdentityTable = "noIdentityTable",
    OutsideMappingSource = "outsideMappingSource",
    RelationColumnWithoutJoin = "relationColumnWithoutJoin",
    RelationWithoutJoin = "relationWithoutJoin",
    SensitiveKeyColumn = "sensitiveKeyColumn",
    UnassignedBinding = "unassignedBinding",
}
