/**
 * Looks for assets that can probably be removed: nothing is recorded downstream of them,
 * and nobody used them lately.
 */
export interface UnusedAssetsRequest {
    /**
     * The type of the assets to look for.
     */
    entityType?: string;
    limit?:      number;
    offset?:     number;
    /**
     * The schema, database or service to look in.
     */
    within: LineageRoot;
}

/**
 * The schema, database or service to look in.
 *
 * An asset the analysis starts at. A schema, database, service or domain stands for the
 * assets inside it.
 */
export interface LineageRoot {
    /**
     * Columns of the asset that change, as fully qualified names. They are followed through
     * renames.
     */
    columns?:            string[];
    fullyQualifiedName?: string;
    /**
     * Id of the asset. Give either the id or the fully qualified name.
     */
    id?: string;
    /**
     * Entity type of the asset.
     */
    type: string;
}
