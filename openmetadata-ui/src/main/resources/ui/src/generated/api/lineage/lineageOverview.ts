/**
 * How the services, domains, data products or architecture layers of the catalog depend on
 * each other. It is counted from the edges between assets when it is asked for.
 */
export interface LineageOverview {
    by: OverviewBy;
    /**
     * When it was counted. An overview that takes long to count is used again for a few minutes.
     */
    countedAt?: number;
    edges:      OverviewEdge[];
    groups:     OverviewGroup[];
}

/**
 * What the assets are grouped by.
 */
export enum OverviewBy {
    ArchitectureLayer = "architectureLayer",
    DataProduct = "dataProduct",
    Domain = "domain",
    Service = "service",
}

export interface OverviewEdge {
    /**
     * Pairs of assets, one in each group, that an edge joins.
     */
    assetEdges: number;
    from:       string;
    to:         string;
}

export interface OverviewGroup {
    /**
     * Assets in the group that have lineage.
     */
    assets: number;
    /**
     * The service, domain or data product. Not set for an architecture layer.
     */
    entity?: EntityReference;
    /**
     * Names the group within this answer: the id of the entity, or the name of the layer.
     */
    key:  string;
    name: string;
}

/**
 * The service, domain or data product. Not set for an architecture layer.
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
