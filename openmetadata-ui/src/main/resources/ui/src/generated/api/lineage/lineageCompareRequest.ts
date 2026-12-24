/**
 * Compares the answer to a query with what it was at an earlier time, or with the answer to
 * another query. Give one of asOf and before.
 */
export interface LineageCompareRequest {
    /**
     * Compare with the lineage as it was at this time. Works for assets, not for columns.
     */
    asOf?: number;
    /**
     * Compare with the answer to this query, such as the same roots under another name or with
     * another filter.
     */
    before?: LineageQuery;
    /**
     * The query whose answer counts as after. Its paging applies to the differences.
     */
    query: LineageQuery;
}

/**
 * Compare with the answer to this query, such as the same roots under another name or with
 * another filter.
 *
 * One question about lineage: where to start, what is changing, how far to look and what to
 * answer with. The impact analysis screen, its link, its CSV, an agent and a build all send
 * the same query. Only the roots are required.
 *
 * The query whose answer counts as after. Its paging applies to the differences.
 */
export interface LineageQuery {
    /**
     * Unspecified unless given.
     */
    change?: LineageChange;
    /**
     * Downstream, unless given, finds what depends on the roots. Upstream finds what they
     * depend on.
     */
    direction?: LineageDirection;
    /**
     * Which edges to follow. Everything left out follows them all.
     */
    edges?: Edges;
    /**
     * Answer only with assets that have nothing further in this direction, such as reports.
     */
    endpointsOnly?: boolean;
    /**
     * Also answer with the time and size of every step. Admins only.
     */
    explain?: boolean;
    /**
     * The nearest hop to answer with. Nearer assets are still followed.
     */
    fromDepth?: number;
    /**
     * Count the matching assets by each of these properties.
     */
    groupBy?: ImpactGroup[];
    /**
     * Also follow and answer with soft-deleted assets.
     */
    includeDeleted?: boolean;
    /**
     * Answer with the edges among the assets on the page and the roots, to draw them as a graph.
     */
    includeEdges?: boolean;
    /**
     * How many rows to answer with. 0 answers with counts only.
     */
    limit?: number;
    /**
     * Which of the reached assets to answer with. It never changes what is followed.
     */
    match?:  Match;
    offset?: number;
    /**
     * Leave these entity types out of the answer, and keep following what lies beyond them.
     */
    passThrough?: string[];
    /**
     * Where to start. Several roots give one merged result, as for a pull request that changes
     * several assets.
     */
    roots: LineageRoot[];
    /**
     * By depth unless given.
     */
    sort?: ImpactSort;
    /**
     * Answer with these assets, and do not go past them.
     */
    stopAt?: StopAt;
    /**
     * The farthest hop. Leave it out to go as far as the limits of one request allow.
     */
    toDepth?: number;
}

/**
 * Unspecified unless given.
 *
 * What happens to the roots. It decides which edges are followed and how each result is
 * worded.
 */
export enum LineageChange {
    BadLoad = "badLoad",
    ChangeCalculation = "changeCalculation",
    ChangeColumnType = "changeColumnType",
    DeleteAsset = "deleteAsset",
    DropColumn = "dropColumn",
    Unspecified = "unspecified",
}

/**
 * Downstream, unless given, finds what depends on the roots. Upstream finds what they
 * depend on.
 *
 * Lineage Direction Schema.
 */
export enum LineageDirection {
    Downstream = "Downstream",
    Upstream = "Upstream",
}

/**
 * Which edges to follow. Everything left out follows them all.
 */
export interface Edges {
    /**
     * Ids of the pipelines or stored procedures that run the edge.
     */
    pipelines?: string[];
    /**
     * Only edges that were there at this time or later.
     */
    seenFrom?: number;
    /**
     * Only edges that were there at this time or earlier.
     */
    seenTo?: number;
    /**
     * What reported the edge, such as QueryLineage or Manual.
     */
    sources?:        string[];
    withoutColumns?: UnmappedEdges;
}

/**
 * What to say of an asset behind an edge that records no columns, when following columns.
 */
export enum UnmappedEdges {
    Affected = "affected",
    Hide = "hide",
    PossiblyAffected = "possiblyAffected",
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

/**
 * Which of the reached assets to answer with. It never changes what is followed.
 */
export interface Match {
    /**
     * Only assets with a path that does not go through this one.
     */
    avoiding?: LineageRoot;
    /**
     * Part of a column name, when following columns.
     */
    column?: string;
    /**
     * Only assets with a failing data quality test.
     */
    failingTests?: boolean;
    /**
     * A search query, as the lineage endpoints take in query_filter.
     */
    filter?:  string;
    results?: ImpactResult[];
    /**
     * Only assets with a path that goes through this one.
     */
    through?: LineageRoot;
}

/**
 * Only assets with a path that does not go through this one.
 *
 * An asset the analysis starts at. A schema, database, service or domain stands for the
 * assets inside it.
 *
 * Only assets with a path that goes through this one.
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
 * By depth unless given.
 *
 * The order of the rows. Rows that are equal follow by name.
 */
export enum ImpactSort {
    Depth = "depth",
    FurtherAssets = "furtherAssets",
    Name = "name",
    Result = "result",
    Tier = "tier",
    Usage = "usage",
}

/**
 * Answer with these assets, and do not go past them.
 */
export interface StopAt {
    entityTypes?: string[];
    /**
     * Fully qualified names of services.
     */
    services?: string[];
}
