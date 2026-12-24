/**
 * Search Lineage Response for the Lineage Request
 */
export interface SearchLineageResult {
    /**
     * On a filtered graph page: edges between kept nodes that are not links from a parent to a
     * child it pages, such as an edge between two nodes of the same level, or one on a second,
     * longer path from the root to a match. Drawn alongside the page, but not counted when
     * paging a node's children. One end may be a node on another page.
     */
    crossEdges?: any;
    /**
     * Downstream Edges for the node.
     */
    downstreamEdges?: any;
    /**
     * How many assets were met that the caller may not view. They are left out, and so is what
     * lies behind them.
     */
    hiddenAssets?: number;
    /**
     * Nodes in the lineage response.
     */
    nodes?: any;
    /**
     * Optional pagination information for table-mode impact analysis.
     */
    paginationInfo?: any;
    /**
     * Set when the lineage is larger than what one request may read, so that something is
     * missing: the limit that was reached.
     */
    truncatedBy?: TruncatedBy;
    /**
     * Upstream Edges for the entity.
     */
    upstreamEdges?: any;
}

/**
 * Set when the lineage is larger than what one request may read, so that something is
 * missing: the limit that was reached.
 */
export enum TruncatedBy {
    Busy = "busy",
    EdgeLimit = "edgeLimit",
    NodeLimit = "nodeLimit",
    TimeLimit = "timeLimit",
}
