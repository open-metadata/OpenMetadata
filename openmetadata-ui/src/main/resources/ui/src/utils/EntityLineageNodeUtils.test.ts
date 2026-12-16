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
import type { EntityReference } from '../generated/type/entityReference';
import type {
  EdgeDetails,
  LineageNodeType,
} from '../interface/lineage.interface';
import {
  createNodes,
  getNodeLineageData,
  getUpstreamDownstreamNodesEdges,
} from './EntityLineageNodeUtils';

const ref = (fqn: string): EntityReference => ({
  id: `id-${fqn}`,
  type: 'table',
  fullyQualifiedName: fqn,
});

const edge = (from: string, to: string): EdgeDetails => ({
  fromEntity: ref(from) as EdgeDetails['fromEntity'],
  toEntity: ref(to) as EdgeDetails['toEntity'],
});

describe('getNodeLineageData', () => {
  it('should keep lineageSqlQueries on the node so the edge drawer can resolve sqlQueryKey', () => {
    const lineageSqlQueries = {
      '1': 'CREATE TABLE t AS SELECT * FROM s',
    };
    const node = {
      id: 'n1',
      name: 'target',
      fullyQualifiedName: 'svc.db.sch.target',
      lineageSqlQueries,
    } as unknown as EntityReference;

    const result = getNodeLineageData(node) as {
      lineageSqlQueries?: Record<string, string>;
    };

    expect(result.lineageSqlQueries).toEqual(lineageSqlQueries);
  });

  it('should keep fqnHash on the node so the layout breaks name ties the way the server pages', () => {
    const node = {
      id: 'n1',
      name: 'orders',
      fullyQualifiedName: 'svc.db.sch.orders',
      fqnHash: 'a1.b2.c3.d4',
    } as unknown as EntityReference;

    const result = getNodeLineageData(node) as { fqnHash?: string };

    expect(result.fqnHash).toBe('a1.b2.c3.d4');
  });

  it('should keep tags on the node so architecture layers can match them', () => {
    const tags = [{ tagFQN: 'dbtTags.layer_mart' }];
    const node = {
      id: 'n1',
      name: 'revenue_finance_mart',
      fullyQualifiedName: 'svc.db.reporting.revenue_finance_mart',
      tags,
    } as unknown as EntityReference;

    const result = getNodeLineageData(node) as { tags?: typeof tags };

    expect(result.tags).toEqual(tags);
  });

  // A lineage node is a search document; one without a `columns` array used
  // to throw inside the layout and blank the whole canvas.
  it.each(['table', 'dashboardDataModel'])(
    'should give a %s without columns no children instead of throwing',
    (entityType) => {
      const node = {
        id: 'n1',
        name: 'target',
        fullyQualifiedName: 'svc.db.sch.target',
        entityType,
      } as unknown as EntityReference;

      expect(getNodeLineageData(node).flattenChildren).toEqual([]);
    }
  );
});

describe('getUpstreamDownstreamNodesEdges', () => {
  it('visits each node of a cycle once and stops', () => {
    const nodes = ['root', 'a', 'b'].map(ref);
    const edges = [edge('root', 'a'), edge('a', 'b'), edge('b', 'root')];

    const { downstreamNodes, upstreamNodes } = getUpstreamDownstreamNodesEdges(
      edges,
      nodes,
      'root'
    );

    expect(downstreamNodes.map((node) => node.fullyQualifiedName)).toEqual([
      'a',
      'b',
      'root',
    ]);
    expect(upstreamNodes.map((node) => node.fullyQualifiedName)).toEqual([
      'b',
      'a',
      'root',
    ]);
  });

  it('keeps edges to nodes that were not returned but does not walk past them', () => {
    const nodes = ['root', 'a'].map(ref);
    const edges = [edge('unfetched', 'a'), edge('a', 'root')];

    const { upstreamEdges, upstreamNodes } = getUpstreamDownstreamNodesEdges(
      edges,
      nodes,
      'root'
    );

    expect(upstreamEdges).toEqual([edge('a', 'root'), edge('unfetched', 'a')]);
    expect(upstreamNodes.map((node) => node.fullyQualifiedName)).toEqual(['a']);
  });

  describe('at the size a busy table returns', () => {
    // Counts endpoint reads instead of timing the walk: a wall-clock bound
    // flaked on loaded CI runners, while the read count tells the indexed walk
    // (a few reads per edge) from the quadratic scan (every edge per visited
    // node, #34904) on any machine.
    it('walks 2,551 nodes and 52,550 edges reading each edge a bounded number of times', () => {
      const nodes = [ref('root')];
      const edges: EdgeDetails[] = [];
      for (let i = 0; i < 50; i++) {
        nodes.push(ref(`u${i}`));
        edges.push(edge(`u${i}`, 'root'));
        for (let j = 0; j < 50; j++) {
          nodes.push(ref(`u${i}.u${j}`));
          edges.push(edge(`u${i}.u${j}`, `u${i}`));
          for (let k = 0; k < 20; k++) {
            edges.push(edge(`unfetched.u${i}.u${j}.u${k}`, `u${i}.u${j}`));
          }
        }
      }

      let endpointReads = 0;
      const countedEdges = edges.map(({ fromEntity, toEntity }) => ({
        get fromEntity() {
          endpointReads++;

          return fromEntity;
        },
        get toEntity() {
          endpointReads++;

          return toEntity;
        },
      }));

      const { upstreamNodes, upstreamEdges } = getUpstreamDownstreamNodesEdges(
        countedEdges,
        nodes,
        'root'
      );

      expect(upstreamNodes).toHaveLength(2550);
      expect(upstreamEdges).toHaveLength(52550);
      expect(endpointReads).toBeLessThanOrEqual(edges.length * 4);
    });
  });
});

describe('createNodes', () => {
  it('orders nodes the way the server pages them: lower-cased name by code point, then FQN', () => {
    const lineageNode = (fqn: string, displayName?: string) =>
      ({
        id: fqn,
        name: fqn.split('.').pop(),
        displayName,
        fullyQualifiedName: fqn,
      } as LineageNodeType);

    const nodes = createNodes(
      [
        lineageNode('svc.db.émile'),
        lineageNode('svc.db.Zeta', 'A display name'),
        lineageNode('svc.staging.orders'),
        lineageNode('svc.db.alpha'),
        lineageNode('svc.raw.orders'),
      ],
      [],
      'svc.db.root',
      new Map(),
      new Map()
    );

    expect(nodes.map((node) => node.id)).toEqual([
      'svc.db.alpha',
      'svc.raw.orders',
      'svc.staging.orders',
      'svc.db.Zeta',
      'svc.db.émile',
    ]);
  });
});
