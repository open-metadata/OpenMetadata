/**
 * Looks for the first broken asset upstream of one that is wrong, as git bisect finds a bad
 * commit. Send it again with each asset you checked added to good or bad. It assumes one
 * cause, and that a fault travels downstream.
 */
export interface LineageBisectRequest {
    /**
     * Assets that were checked and are wrong. The cause is one of them or upstream of them.
     */
    bad?: LineageRoot[];
    /**
     * The asset that is wrong.
     */
    broken: LineageRoot;
    /**
     * Assets that were checked and are right. Neither they nor anything upstream of them is the
     * cause.
     */
    good?:     LineageRoot[];
    maxDepth?: number;
    /**
     * Take an asset with a failing data quality test as wrong.
     */
    useTests?: boolean;
}

/**
 * An asset the analysis starts at. A schema, database, service or domain stands for the
 * assets inside it.
 *
 * The asset that is wrong.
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
