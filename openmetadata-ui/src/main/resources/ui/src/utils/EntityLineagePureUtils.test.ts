/*
 *  Copyright 2024 Collate.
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
import { EntityLineageNodeType, EntityType } from '../enums/entity.enum';
import type {
  EdgeDetails,
  LineageData,
  NodeData,
} from '../components/Lineage/Lineage.interface';
import { parseLineageData } from './EntityLineagePureUtils';

jest.mock('../rest/miscAPI', () => ({
  addLineage: jest.fn(),
  deleteLineageEdge: jest.fn(),
}));

jest.mock('./i18next/LocalUtil', () => ({
  t: (key: string, options?: { count?: number }) =>
    options?.count === undefined ? key : `${key}:${options.count}`,
}));

const ROOT = 'svc.db.schema.root';

const tableNode = (
  fqn: string,
  nodeDepth: number,
  paging: NodeData['paging'] = {}
): NodeData => ({
  entity: {
    id: `id-${fqn}`,
    type: EntityType.TABLE,
    name: fqn,
    fullyQualifiedName: fqn,
    entityType: EntityType.TABLE,
    columns: [],
  } as NodeData['entity'],
  paging,
  nodeDepth,
});

const lineageEdge = (
  from: string,
  to: string,
  extra: Partial<EdgeDetails> = {}
): EdgeDetails => ({
  fromEntity: {
    id: `id-${from}`,
    type: EntityType.TABLE,
    fullyQualifiedName: from,
  },
  toEntity: { id: `id-${to}`, type: EntityType.TABLE, fullyQualifiedName: to },
  ...extra,
});

const lineage = (
  nodes: NodeData[],
  downstream: EdgeDetails[] = [],
  upstream: EdgeDetails[] = []
): LineageData => ({
  nodes: Object.fromEntries(
    nodes.map((node, index) => [
      `${node.entity.fullyQualifiedName}-${index}`,
      node,
    ])
  ),
  downstreamEdges: Object.fromEntries(
    downstream.map((e, index) => [`down-${index}`, e])
  ),
  upstreamEdges: Object.fromEntries(
    upstream.map((e, index) => [`up-${index}`, e])
  ),
});

describe('parseLineageData', () => {
  it('does not count an edge a search revealed as a loaded child', () => {
    const { nodes } = parseLineageData(
      lineage(
        [
          tableNode(ROOT, 0, { entityDownstreamCount: 3 }),
          tableNode('svc.a', 1),
          tableNode('svc.far', 1),
        ],
        [
          lineageEdge(ROOT, 'svc.a'),
          lineageEdge(ROOT, 'svc.far', { revealed: true }),
        ]
      ),
      ROOT,
      ROOT
    );

    const loadMore = nodes.find(
      (node) => node.type === EntityLineageNodeType.LOAD_MORE
    );

    expect(loadMore?.pagination_data).toEqual({
      index: 1,
      parentId: `id-${ROOT}`,
      childrenLength: 2,
    });
  });

  it('draws a cross edge once both its ends are loaded, without counting it as a child', () => {
    // a has one child not loaded yet; a -> b is a cross edge, which must not
    // stand in for that child and hide a's Load more.
    const { nodes, edges } = parseLineageData(
      {
        ...lineage(
          [
            tableNode(ROOT, 0, { entityDownstreamCount: 2 }),
            tableNode('svc.a', 1, { entityDownstreamCount: 1 }),
            tableNode('svc.b', 1),
          ],
          [lineageEdge(ROOT, 'svc.a'), lineageEdge(ROOT, 'svc.b')]
        ),
        crossEdges: {
          ab: lineageEdge('svc.a', 'svc.b'),
          fromOtherPage: lineageEdge('svc.notLoaded', 'svc.b'),
        },
      },
      ROOT,
      ROOT
    );

    expect(
      edges
        .filter((e) => e.toEntity.fullyQualifiedName === 'svc.b')
        .map((e) => e.fromEntity.fullyQualifiedName)
    ).toEqual([ROOT, 'svc.a']);
    expect(
      nodes
        .filter((node) => node.type === EntityLineageNodeType.LOAD_MORE)
        .map((node) => node.pagination_data)
    ).toEqual([{ index: 0, parentId: 'id-svc.a', childrenLength: 1 }]);
  });
});
