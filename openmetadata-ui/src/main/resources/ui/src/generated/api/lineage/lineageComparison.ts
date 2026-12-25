/**
 * What differs between two answers.
 */
export interface LineageComparison {
    /**
     * Assets that are only in the answer after.
     */
    added: number;
    /**
     * Assets in both, at another depth or with another result.
     */
    changed: number;
    /**
     * One page of the differences: removed first, then added, then changed.
     */
    data: Difference[];
    /**
     * Assets met on either side that the caller may not view.
     */
    hiddenAssets?: number;
    /**
     * Assets that are only in the answer before.
     */
    removed: number;
    /**
     * Set when something is missing: the limit that was reached.
     */
    truncatedBy?: any;
    unchanged:    number;
}

export interface Difference {
    asset:         EntityReference;
    depthAfter?:   number;
    depthBefore?:  number;
    kind:          DifferenceKind;
    resultAfter?:  ImpactResult;
    resultBefore?: ImpactResult;
}

/**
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

export enum DifferenceKind {
    Added = "added",
    Changed = "changed",
    Removed = "removed",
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
