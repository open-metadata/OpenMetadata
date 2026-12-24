/**
 * How far the search for the first broken asset has come.
 */
export interface LineageBisection {
    /**
     * About how many more checks it takes.
     */
    checksLeft?: number;
    /**
     * The suspects, nearest first, at most 100.
     */
    data: Suspect[];
    /**
     * The first broken asset, once it is the only suspect.
     */
    found?: EntityReference;
    /**
     * Assets upstream that the caller may not view. The cause can be one of them.
     */
    hiddenAssets?: number;
    /**
     * The asset to check next: it splits the suspects most evenly.
     */
    next?: EntityReference;
    /**
     * Assets that can still be the cause.
     */
    suspects:     number;
    truncatedBy?: any;
}

export interface Suspect {
    asset?: EntityReference;
    /**
     * The asset is known to be wrong, from a check or a failing test.
     */
    bad?: boolean;
    /**
     * Hops upstream of the broken asset.
     */
    depth?: number;
}

/**
 * This schema defines the EntityReference type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
 *
 * The first broken asset, once it is the only suspect.
 *
 * The asset to check next: it splits the suspects most evenly.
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
