/*
 *  Copyright 2025 Collate.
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

import { get, omit, pick } from 'lodash';
import type { ExploreQuickFilterField } from '../../components/Explore/ExplorePage.interface';
import type { ColumnLevelLineageNode } from '../../components/Lineage/Lineage.interface';
import { LineageDirection } from '../../generated/api/lineage/lineageDirection';
import type { Column } from '../../generated/entity/data/table';
import type { TagLabel } from '../../generated/type/tagLabel';
import type {
  EdgeDetails,
  LineageConfig,
  LineageSearchMatch,
  NodeData,
} from '../../interface/lineage.interface';
import type {
  Aggregations,
  TableSearchSource,
} from '../../interface/search.interface';
import type { QueryFieldInterface } from '../../pages/ExplorePage/ExplorePage.interface';
import { getQuickFilterQuery } from '../ExplorePureUtils';

const buildColumnTagMap = <T>(
  entityData: T & { columns?: Column[] }
): Map<string, TagLabel[]> => {
  const map = new Map<string, TagLabel[]>();
  const columns = entityData.columns;
  if (columns) {
    for (const col of columns) {
      if (col.children) {
        buildColumnTagMap({
          columns: col.children,
        }).forEach((tags, fqn) => {
          map.set(fqn, tags);
        });
      }
      if (col.fullyQualifiedName && col.tags) {
        map.set(col.fullyQualifiedName, col.tags);
      }
    }
  }

  return map;
};

type PickedEntityFields = Pick<
  TableSearchSource,
  'tags' | 'tier' | 'domains' | 'description' | 'owners' | 'id'
>;

const buildColumnLevelNodesForColumns = (
  node: EdgeDetails,
  nodeDepth: number,
  picked: PickedEntityFields,
  columnTagMap: Map<string, TagLabel[]>,
  direction: LineageDirection
): ColumnLevelLineageNode[] => {
  const columnLevelNodes: ColumnLevelLineageNode[] = [];

  for (const col of node.columns ?? []) {
    for (const fromCol of col.fromColumns || []) {
      const columnFqn =
        direction === LineageDirection.Downstream ? col.toColumn : fromCol;
      const columnTags = columnFqn ? columnTagMap.get(columnFqn) ?? [] : [];

      columnLevelNodes.push({
        ...omit(node, 'columns'),
        fromColumn: fromCol,
        toColumn: col.toColumn,
        docId: fromCol + '->' + col.toColumn,
        nodeDepth,
        ...picked,
        tags: columnTags,
      } as ColumnLevelLineageNode);
    }
  }

  return columnLevelNodes;
};

const buildColumnLevelNodesForEdge = (
  node: EdgeDetails,
  nodes: Record<string, NodeData>,
  entityKey: 'fromEntity' | 'toEntity',
  direction: LineageDirection
): ColumnLevelLineageNode[] => {
  if ((node.columns?.length ?? 0) === 0) {
    return [];
  }

  const entityData = get(
    nodes[node[entityKey].fullyQualifiedName ?? ''],
    'entity'
  );
  const nodeDepth = get(
    nodes[node[entityKey].fullyQualifiedName ?? ''],
    'nodeDepth',
    0
  );

  if (!entityData) {
    return [];
  }

  const picked = pick<NodeData['entity']>(
    entityData,
    'owners',
    'tier',
    'tags',
    'domains',
    'description'
  ) as PickedEntityFields;

  const columnTagMap = buildColumnTagMap(entityData);

  return buildColumnLevelNodesForColumns(
    node,
    nodeDepth,
    picked,
    columnTagMap,
    direction
  );
};

export const prepareColumnLevelNodesFromEdges = (
  edges: EdgeDetails[],
  nodes: Record<string, NodeData>,
  direction: LineageDirection = LineageDirection.Downstream
) => {
  const entityKey =
    direction === LineageDirection.Upstream ? 'fromEntity' : 'toEntity';

  return edges.reduce((acc: ColumnLevelLineageNode[], node: EdgeDetails) => {
    acc.push(
      ...buildColumnLevelNodesForEdge(node, nodes, entityKey, direction)
    );

    return acc;
  }, []);
};

export const prepareDownstreamColumnLevelNodesFromDownstreamEdges = (
  edges: EdgeDetails[],
  nodes: Record<string, NodeData>
) => {
  return prepareColumnLevelNodesFromEdges(
    edges,
    nodes,
    LineageDirection.Downstream
  );
};

export const prepareUpstreamColumnLevelNodesFromUpstreamEdges = (
  edges: EdgeDetails[],
  nodes: Record<string, NodeData>
) => {
  return prepareColumnLevelNodesFromEdges(
    edges,
    nodes,
    LineageDirection.Upstream
  );
};

export const getSearchNameEsQuery = (
  searchText: string
): QueryFieldInterface => {
  return {
    bool: {
      should: [
        {
          wildcard: {
            ['name.keyword']: {
              value: `*${searchText}*`,
            },
          },
        },
        {
          wildcard: {
            ['displayName.keyword']: {
              value: `*${searchText}*`,
            },
          },
        },
      ],
    },
  };
};

export interface LineageNodeRef {
  fqn: string;
  entityType: string;
}

export interface LoadMoreRequest extends LineageNodeRef {
  /** The node whose children are paged, when the lineage is walked from the root. */
  parentFqn?: string;
  config: LineageConfig;
  /** Added to the depth of each returned node to place it in the graph. */
  baseDepth: number;
}

/**
 * The request a "Load more" sends for the next children of a parent in one
 * direction. A filtered graph counts a parent's children in the walk from the
 * root, so the next page is asked from that same walk: the root, the graph's
 * depth and the parent named. Its nodes carry their depth from the root.
 * Unfiltered, the parent is asked for one level below it.
 */
export const getLoadMoreRequest = ({
  lineageConfig,
  direction,
  isFiltered,
  root,
  parent,
  parentDepth,
}: {
  lineageConfig: LineageConfig;
  direction: LineageDirection;
  isFiltered: boolean;
  root: LineageNodeRef;
  parent: LineageNodeRef;
  parentDepth: number;
}): LoadMoreRequest => {
  const isUpstream = direction === LineageDirection.Upstream;
  const graphDepth = isUpstream
    ? lineageConfig.upstreamDepth
    : lineageConfig.downstreamDepth;
  const depth = isFiltered ? graphDepth : 1;
  const config = {
    ...lineageConfig,
    upstreamDepth: isUpstream ? depth : 0,
    downstreamDepth: isUpstream ? 0 : depth,
  };

  return isFiltered
    ? { ...root, parentFqn: parent.fqn, config, baseDepth: 0 }
    : { ...parent, config, baseDepth: parentDepth };
};

/**
 * The graph's query filter, narrowed to the node with `fqn`. The server walks
 * the whole lineage for it and returns that node with its path from the root.
 */
export const getQueryFilterWithFqn = (
  queryFilter: string,
  fqn: string
): string => {
  const parsed = queryFilter ? JSON.parse(queryFilter) : {};
  const must: QueryFieldInterface[] = parsed?.query?.bool?.must ?? [];

  return JSON.stringify({
    query: {
      bool: { must: [...must, { term: { fullyQualifiedName: fqn } }] },
    },
  });
};

/** The documents each bucket of a lineage search aggregation names, once each. */
export const getLineageSearchMatches = (
  aggregationsList: Aggregations[]
): LineageSearchMatch[] => {
  const matches = new Map<string, LineageSearchMatch>();
  aggregationsList.forEach((aggregations) =>
    Object.values(aggregations ?? {}).forEach(({ buckets }) =>
      (buckets ?? []).forEach((bucket) => {
        const source = (
          bucket['top_hits#top'] as
            | { hits?: { hits?: Array<{ _source?: LineageSearchMatch }> } }
            | undefined
        )?.hits?.hits?.[0]?._source;
        if (source?.fullyQualifiedName) {
          matches.set(source.fullyQualifiedName, source);
        }
      })
    )
  );

  return Array.from(matches.values());
};

const getDomainClause = (domain: string): QueryFieldInterface => ({
  bool: {
    should: [
      { term: { 'domains.fullyQualifiedName': domain } },
      {
        prefix: { 'domains.fullyQualifiedName': `${domain}.` },
      } as QueryFieldInterface,
    ],
    minimum_should_match: 1,
  },
});

/** The query that keeps only assets of `domain` and its sub-domains. */
export const getLineageDomainQuery = (
  domain?: string
): Record<string, unknown> | undefined =>
  domain ? { query: { bool: { must: [getDomainClause(domain)] } } } : undefined;

/**
 * The lineage graph's query filter: the selected quick filters, scoped to
 * `domain` when there is one. The canvas, its search and its filter options
 * all narrow the lineage with it.
 */
export const getLineageQueryFilter = (
  selectedQuickFilters: ExploreQuickFilterField[],
  domain?: string
): string => {
  const quickFilterQuery = getQuickFilterQuery(selectedQuickFilters);
  if (!domain) {
    return JSON.stringify(quickFilterQuery) ?? '';
  }
  const existingMust = quickFilterQuery?.query?.bool?.must;
  let mustArray: QueryFieldInterface[] = [];
  if (Array.isArray(existingMust)) {
    mustArray = [...existingMust];
  } else if (existingMust) {
    mustArray = [existingMust];
  }

  return JSON.stringify({
    query: {
      bool: {
        ...quickFilterQuery?.query?.bool,
        must: [...mustArray, getDomainClause(domain)],
      },
    },
  });
};

/**
 * What a graph search reveal adds to the drawn lineage: its edges not already
 * drawn, marked as revealed, and its nodes not already drawn, with no child
 * counts. A reveal returns one node and its path, so its counts are not the
 * graph's, and its edges are not a page the server paged.
 */
export const getRevealAdditions = (
  drawn: {
    nodes: Record<string, NodeData>;
    edges: Record<string, EdgeDetails>;
  },
  revealed: {
    nodes: Record<string, NodeData>;
    edges: Record<string, EdgeDetails>;
  }
) => ({
  nodes: Object.fromEntries(
    Object.entries(revealed.nodes)
      .filter(([fqn]) => !(fqn in drawn.nodes))
      .map(([fqn, node]) => [
        fqn,
        {
          ...node,
          paging: { entityDownstreamCount: 0, entityUpstreamCount: 0 },
        },
      ])
  ),
  edges: Object.fromEntries(
    Object.entries(revealed.edges)
      .filter(([key]) => !(key in drawn.edges))
      .map(([key, edge]) => [key, { ...edge, revealed: true }])
  ),
});

/** Search text shorter than this is answered from the drawn nodes only. */
export const LINEAGE_SEARCH_MIN_LENGTH = 2;

/**
 * The query a graph search runs over the lineage: the FQN or the display name
 * contains `text`, within the graph's own filter when it has one.
 */
export const getLineageSearchQuery = (
  text: string,
  graphQueryFilter?: string
): string => {
  const pattern = `*${text.toLowerCase().replace(/[\\*?]/g, '\\$&')}*`;
  const nameMatch = {
    bool: {
      should: ['fullyQualifiedName', 'displayName.keyword'].map((field) => ({
        wildcard: { [field]: { value: pattern, case_insensitive: true } },
      })),
      minimum_should_match: 1,
    },
  };
  const graphQuery = graphQueryFilter
    ? JSON.parse(graphQueryFilter)?.query
    : undefined;

  return JSON.stringify({
    query: {
      bool: { must: graphQuery ? [nameMatch, graphQuery] : [nameMatch] },
    },
  });
};
