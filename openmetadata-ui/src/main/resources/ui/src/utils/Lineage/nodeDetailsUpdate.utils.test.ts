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
import type {
  EntityLineageResponse,
  LineageNodeType,
} from '../../interface/lineage.interface';
import { applyEntityUpdateToLineage } from './nodeDetailsUpdate.utils';

const lineageNode = (id: string): LineageNodeType =>
  ({
    id,
    fullyQualifiedName: `db.${id}`,
    tags: [],
  } as unknown as LineageNodeType);

const LINEAGE: EntityLineageResponse = {
  entity: lineageNode('root'),
  nodes: [lineageNode('a'), lineageNode('b')],
  edges: [],
};
const TAGS = { tags: [{ tagFQN: 'Tier.Gold' }] } as never;

describe('applyEntityUpdateToLineage', () => {
  it('applies a drawer save to the stored node', () => {
    const updated = applyEntityUpdateToLineage(LINEAGE, 'a', TAGS);

    expect(updated.nodes?.[0]).toMatchObject({
      tags: [{ tagFQN: 'Tier.Gold' }],
    });
    expect(updated.nodes?.[1]).toBe(LINEAGE.nodes?.[1]);
    expect(updated.entity).toBe(LINEAGE.entity);
  });

  it('applies a save to the lineage entity', () => {
    const updated = applyEntityUpdateToLineage(LINEAGE, 'root', TAGS);

    expect(updated.entity).toMatchObject({
      tags: [{ tagFQN: 'Tier.Gold' }],
    });
  });

  it('returns the lineage unchanged for an id it does not hold', () => {
    expect(applyEntityUpdateToLineage(LINEAGE, 'missing', TAGS)).toBe(LINEAGE);
    expect(applyEntityUpdateToLineage(LINEAGE, '', TAGS)).toBe(LINEAGE);
  });
});
