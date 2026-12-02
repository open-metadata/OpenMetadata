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
import { Edge } from 'reactflow';
import { ArchitectureLayer } from '../../generated/configuration/lineageSettings';
import {
  ARCHITECTURE_LAYER_DEFAULT_COLORS,
  createArchitectureLayerMatcher,
  fqnGlobToRegExp,
  getArchitectureEdgeIssue,
  getArchitectureLayerColor,
  getLayerOrderIssueEdgeIds,
} from './architectureLayer.utils';

const LAYERS: ArchitectureLayer[] = [
  { name: 'bronze', color: '#cd7f32', fqnPatterns: ['*.*.bronze.*'] },
  {
    name: 'silver',
    fqnPatterns: ['*.*.silver.*', 'warehouse.analytics.stg_*'],
  },
  { name: 'gold', fqnPatterns: ['*.*.gold.*', '*.analytics.*'] },
];

describe('fqnGlobToRegExp', () => {
  it('matches the whole FQN, with * spanning dots', () => {
    const regExp = fqnGlobToRegExp('svc.*');

    expect(regExp.test('svc.db.schema.table')).toBe(true);
    expect(regExp.test('other_svc.db.schema.table')).toBe(false);
  });

  it('matches ? as exactly one character', () => {
    const regExp = fqnGlobToRegExp('svc.db.s?.t');

    expect(regExp.test('svc.db.s1.t')).toBe(true);
    expect(regExp.test('svc.db.s12.t')).toBe(false);
  });

  it('ignores case', () => {
    expect(fqnGlobToRegExp('*.BRONZE.*').test('svc.db.bronze.t')).toBe(true);
  });

  it('treats other regular-expression characters literally', () => {
    const regExp = fqnGlobToRegExp('svc.db.schema.t(1)+[a]');

    expect(regExp.test('svc.db.schema.t(1)+[a]')).toBe(true);
    expect(regExp.test('svcXdb.schema.t(1)+[a]')).toBe(false);
  });
});

describe('createArchitectureLayerMatcher', () => {
  const match = createArchitectureLayerMatcher(LAYERS);

  it('returns the layer and its position for a matching FQN', () => {
    expect(match('warehouse.db.bronze.raw_orders')).toEqual({
      layer: LAYERS[0],
      index: 0,
    });
  });

  it('matches any of a layer pattern list', () => {
    expect(match('warehouse.analytics.stg_orders')?.layer.name).toBe('silver');
  });

  it('takes the first layer in order when several match', () => {
    // `warehouse.analytics.stg_orders` also matches gold's `*.analytics.*`.
    expect(match('warehouse.analytics.stg_orders')?.index).toBe(1);
    expect(match('warehouse.analytics.orders')?.layer.name).toBe('gold');
  });

  it('returns no layer when nothing matches or there is no FQN', () => {
    expect(match('warehouse.db.raw.orders')).toBeUndefined();
    expect(match(undefined)).toBeUndefined();
    expect(createArchitectureLayerMatcher()('svc.db.bronze.t')).toBeUndefined();
  });
});

describe('getArchitectureEdgeIssue', () => {
  it('accepts edges within a layer or to the next layer', () => {
    expect(getArchitectureEdgeIssue(0, 0)).toBeUndefined();
    expect(getArchitectureEdgeIssue(0, 1)).toBeUndefined();
  });

  it('flags edges that go to an earlier layer', () => {
    expect(getArchitectureEdgeIssue(2, 0)).toBe('backward');
  });

  it('flags edges that skip a layer', () => {
    expect(getArchitectureEdgeIssue(0, 2)).toBe('skipped');
  });

  it('does not judge edges with an end outside every layer', () => {
    expect(getArchitectureEdgeIssue(undefined, 2)).toBeUndefined();
    expect(getArchitectureEdgeIssue(1, undefined)).toBeUndefined();
  });
});

describe('getArchitectureLayerColor', () => {
  it('uses the configured colour, else a default by position', () => {
    expect(getArchitectureLayerColor({ layer: LAYERS[0], index: 0 })).toBe(
      '#cd7f32'
    );
    expect(getArchitectureLayerColor({ layer: LAYERS[1], index: 1 })).toBe(
      ARCHITECTURE_LAYER_DEFAULT_COLORS[1]
    );
  });
});

describe('getLayerOrderIssueEdgeIds', () => {
  const match = createArchitectureLayerMatcher(LAYERS);
  const edge = (
    id: string,
    from: string,
    to: string,
    isColumnLineage = false
  ): Edge => ({
    id,
    source: from,
    target: to,
    data: {
      isColumnLineage,
      edge: {
        fromEntity: { fullyQualifiedName: from },
        toEntity: { fullyQualifiedName: to },
      },
    },
  });

  it('returns the table edges that go backward or skip a layer', () => {
    const ids = getLayerOrderIssueEdgeIds(
      [
        edge('forward', 'w.db.bronze.a', 'w.db.silver.b'),
        edge('backward', 'w.db.gold.c', 'w.db.bronze.a'),
        edge('skipped', 'w.db.bronze.a', 'w.db.gold.c'),
        edge('no-layer', 'w.db.raw.x', 'w.db.gold.c'),
        edge('column', 'w.db.gold.c', 'w.db.bronze.a', true),
      ],
      match
    );

    expect([...ids]).toEqual(['backward', 'skipped']);
  });
});
