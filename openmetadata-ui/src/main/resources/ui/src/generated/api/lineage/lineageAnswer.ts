/**
 * The answer to a LineageQuery. Its counts cover every matching asset, whichever page of
 * rows is asked for.
 */
export interface LineageAnswer {
    /**
     * One page of the matching assets.
     */
    data:    ImpactedAsset[];
    depths?: DepthCount[];
    /**
     * The edges among the assets on the page and the roots, when asked for.
     */
    edges?:  EsLineageData[];
    groups?: Group[];
    /**
     * Assets that were met and that the caller may not view. What lies behind them was not
     * followed.
     */
    hiddenAssets?: number;
    /**
     * Matching assets by result.
     */
    results?: any;
    roots?:   EntityReference[];
    steps?:   Step[];
    /**
     * Matching assets, on every page together.
     */
    total: number;
    /**
     * Columns the change reaches in the matching assets.
     */
    totalColumns?: number;
    /**
     * Set when something is missing: the limit that was reached.
     */
    truncatedBy?: any;
    /**
     * Followed edges that record no columns. Only set when columns were followed.
     */
    unmappedEdges?: number;
}

export interface ImpactedAsset {
    /**
     * The asset, with its owners, domains, tier, tags and service.
     */
    asset:    any;
    columns?: ImpactedColumn[];
    /**
     * What the change does to this asset.
     */
    consequence?: Consequence;
    /**
     * Hops from the nearest root, by the shortest way.
     */
    depth: number;
    /**
     * Nothing further depends on it in the direction of the analysis.
     */
    endpoint?: boolean;
    /**
     * How many assets lie behind this one, when the rows are sorted by it.
     */
    furtherAssets?: number;
    result:         ImpactResult;
}

/**
 * A column the change reaches, with the columns one hop nearer that lead to it.
 */
export interface ImpactedColumn {
    depth?: number;
    /**
     * Fully qualified names of the columns it is reached from.
     */
    from?: string[];
    /**
     * The function that makes it from them, when one is recorded.
     */
    function?: string;
    /**
     * Fully qualified name of the column.
     */
    name?: string;
}

/**
 * What the change does to this asset.
 */
export enum Consequence {
    Affected = "affected",
    Breaks = "breaks",
    LosesSource = "losesSource",
    NeedsChecking = "needsChecking",
    Stale = "stale",
    ValuesChange = "valuesChange",
}

/**
 * affected: the change reaches the asset. possiblyAffected: it lies behind an edge that
 * records no columns, so nobody can tell. noRecordedUse: the edge records columns, and none
 * of them comes from a changed one. A column used only in a filter or a join may not be
 * recorded.
 */
export enum ImpactResult {
    Affected = "affected",
    NoRecordedUse = "noRecordedUse",
    PossiblyAffected = "possiblyAffected",
}

/**
 * How many matching assets are this many hops from the nearest root.
 */
export interface DepthCount {
    assets?: number;
    /**
     * The same assets by entity type.
     */
    byType?: any;
    depth?:  number;
}

/**
 * Response object for the search lineage request from Elastic Search.
 */
export interface EsLineageData {
    /**
     * Asset count in case of child assets lineage.
     */
    assetEdges?: number;
    /**
     * Columns associated.
     */
    columns?: ColumnLineage[];
    /**
     * Last update time corresponding to the new version of the entity in Unix epoch time
     * milliseconds.
     */
    createdAt?: number;
    /**
     * User who created the node.
     */
    createdBy?: string;
    /**
     * Description.
     */
    description?: string;
    /**
     * Doc Id for the Lineage.
     */
    docId?: string;
    /**
     * Doc Unique Id for the Lineage.
     */
    docUniqueId?: string;
    /**
     * From Entity.
     */
    fromEntity?: RelationshipRef;
    /**
     * Pipeline in case pipeline is present between entities.
     */
    pipeline?: any;
    /**
     * Pipeline Entity or Stored procedure.
     */
    pipelineEntityType?: string;
    /**
     * Source of the Lineage.
     */
    source?: string;
    /**
     * Sql Query associated.
     */
    sqlQuery?: string;
    /**
     * Key referencing the full SQL text in the parent document's lineageSqlQueries map. Set
     * when the same SQL appears in multiple edges to avoid storing it repeatedly. Look up the
     * actual SQL in lineageSqlQueries[sqlQueryKey].
     */
    sqlQueryKey?: string;
    /**
     * Lineage path through temporary/intermediate tables. Each element represents a hop with
     * fromEntity and toEntity fields.
     */
    tempLineageTables?: TempLineageTable[];
    /**
     * To Entity.
     */
    toEntity?: RelationshipRef;
    /**
     * Last update time corresponding to the new version of the entity in Unix epoch time
     * milliseconds.
     */
    updatedAt?: number;
    /**
     * User who made the update.
     */
    updatedBy?: string;
}

export interface ColumnLineage {
    /**
     * One or more source columns identified by fully qualified column name used by
     * transformation function to create destination column.
     */
    fromColumns?: string[];
    /**
     * Transformation function applied to source columns to create destination column. That is
     * `function(fromColumns) -> toColumn`.
     */
    function?: string;
    /**
     * Destination column identified by fully qualified column name created by the
     * transformation of source columns.
     */
    toColumn?: string;
    [property: string]: any;
}

/**
 * From Entity.
 *
 * Relationship Reference to an Entity.
 *
 * To Entity.
 */
export interface RelationshipRef {
    /**
     * FullyQualifiedName Hash of the entity.
     */
    fqnHash?: string;
    /**
     * FullyQualifiedName of the entity.
     */
    fullyQualifiedName?: string;
    /**
     * Unique identifier of this entity instance.
     */
    id?: string;
    /**
     * Type of the entity.
     */
    type?: string;
    [property: string]: any;
}

/**
 * A single hop in a temporary table lineage path.
 */
export interface TempLineageTable {
    /**
     * Source entity or table name for this hop.
     */
    fromEntity: string;
    /**
     * Target entity or table name for this hop.
     */
    toEntity: string;
    [property: string]: any;
}

export interface Group {
    by?: ImpactGroup;
    /**
     * The search field to filter by for one of the values. Not set for a group that is not a
     * search field.
     */
    field?:  string;
    values?: GroupCount[];
    /**
     * Matching assets that have no value, such as those with no owner.
     */
    without?: number;
}

/**
 * A property of the reached assets that they can be counted by.
 */
export enum ImpactGroup {
    Certification = "certification",
    DataProduct = "dataProduct",
    Database = "database",
    DatabaseSchema = "databaseSchema",
    Depth = "depth",
    Domain = "domain",
    EntityType = "entityType",
    GlossaryTerm = "glossaryTerm",
    Owner = "owner",
    Result = "result",
    Service = "service",
    ServiceType = "serviceType",
    Tag = "tag",
    Tier = "tier",
}

export interface GroupCount {
    assets?: number;
    label?:  string;
    /**
     * The value as a search filter takes it.
     */
    value?: string;
}

/**
 * This schema defines the EntityReferenceList type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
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
 * One step of explain.
 */
export interface Step {
    items?:  number;
    millis?: number;
    name?:   string;
}
