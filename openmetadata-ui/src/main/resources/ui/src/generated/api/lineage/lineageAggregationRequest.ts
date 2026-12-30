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
 * Field aggregation over every entity in an entity's lineage within the given depths, not
 * only the entities a lineage page has loaded. The lineage graph uses it to list the values
 * its filters can take.
 */
export interface LineageAggregationRequest {
    /**
     * The aggregation to run over the lineage's entities. Its query further narrows them, for
     * example to the values already selected in other filters. The query must be a search query
     * object, given whole ({"query": {...}}) or as its inner query; a plain-text query is
     * refused.
     */
    aggregation: AggregationRequest;
    /**
     * How many levels of downstream lineage to cover.
     */
    downstreamDepth?: number;
    /**
     * Only follow lineage edges observed at or before this time (epoch millis), as the lineage
     * graph does.
     */
    endTime?: number;
    /**
     * Fully qualified name of the entity whose lineage is aggregated.
     */
    fqn: string;
    /**
     * Include deleted entities in the lineage.
     */
    includeDeleted?: boolean;
    /**
     * Only follow lineage edges observed at or after this time (epoch millis), as the lineage
     * graph does.
     */
    startTime?: number;
    /**
     * Entity type of the root entity.
     */
    type?: string;
    /**
     * How many levels of upstream lineage to cover.
     */
    upstreamDepth?: number;
}

/**
 * The aggregation to run over the lineage's entities. Its query further narrows them, for
 * example to the values already selected in other filters. The query must be a search query
 * object, given whole ({"query": {...}}) or as its inner query; a plain-text query is
 * refused.
 *
 * Request body for performing field aggregations with optional top_hits sub-aggregation.
 */
export interface AggregationRequest {
    /**
     * Whether to include deleted documents.
     */
    deleted?: boolean;
    /**
     * Field name to aggregate on (typically a keyword field like service.displayName.keyword).
     */
    fieldName: string;
    /**
     * Filter value for the aggregation include clause.
     */
    fieldValue?: string;
    /**
     * Name of the index to aggregate on.
     */
    index?: string;
    /**
     * Query string to be sent to the search engine.
     */
    query?: string;
    /**
     * Free-text search query used to scope aggregation results to matching documents.
     */
    queryText?: string;
    /**
     * Size to limit the number of aggregation buckets returned.
     */
    size?: number;
    /**
     * List of fields to include from _source in the response (outside of top_hits).
     */
    sourceFields?: string[];
    /**
     * Optional top_hits sub-aggregation to fetch selected source fields per bucket.
     */
    topHits?: TopHits;
}

/**
 * Optional top_hits sub-aggregation to fetch selected source fields per bucket.
 */
export interface TopHits {
    /**
     * Number of top documents to return per bucket.
     */
    size?: number;
    /**
     * Field to sort the top hits on.
     */
    sortField?: string;
    /**
     * Sort order for top hits - asc or desc.
     */
    sortOrder?: SortOrder;
    [property: string]: any;
}

/**
 * Sort order for top hits - asc or desc.
 */
export enum SortOrder {
    Asc = "asc",
    Desc = "desc",
}
