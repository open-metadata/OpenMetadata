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
import { readFileSync } from 'fs';
import { resolve } from 'path';
import { Edge, Node } from 'reactflow';
import { ArchitectureLayer } from '../../generated/configuration/lineageSettings';
import {
  ARCHITECTURE_LAYER_DEFAULT_COLORS,
  createArchitectureLayerMatcher,
  fqnGlobToRegExp,
  getArchitectureEdgeIssue,
  getArchitectureLayerColor,
  getArchitectureLayerMatcher,
  getLayerOrderIssueEdgeIds,
} from './architectureLayer.utils';

const LAYERS: ArchitectureLayer[] = [
  {
    name: 'bronze',
    color: '#cd7f32',
    fqnPatterns: ['*.*.bronze.*'],
    tags: ['dbtTags.layer_raw'],
  },
  {
    name: 'silver',
    fqnPatterns: ['*.*.silver.*', 'warehouse.analytics.stg_*'],
  },
  { name: 'gold', fqnPatterns: ['*.*.gold.*', '*.analytics.*'] },
  { name: 'marts', tags: ['dbtTags.layer_mart'] },
];

const asset = (fullyQualifiedName?: string, tags: string[] = []) => ({
  fullyQualifiedName,
  tags: tags.map((tagFQN) => ({ tagFQN })),
});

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
    expect(match(asset('warehouse.db.bronze.raw_orders'))).toEqual({
      layer: LAYERS[0],
      index: 0,
    });
  });

  it('matches any of a layer pattern list', () => {
    expect(match(asset('warehouse.analytics.stg_orders'))?.layer.name).toBe(
      'silver'
    );
  });

  it('takes the first layer in order when several match', () => {
    // `warehouse.analytics.stg_orders` also matches gold's `*.analytics.*`.
    expect(match(asset('warehouse.analytics.stg_orders'))?.index).toBe(1);
    expect(match(asset('warehouse.analytics.orders'))?.layer.name).toBe('gold');
  });

  it('returns no layer when nothing matches or there is no FQN', () => {
    expect(match(asset('warehouse.db.raw.orders'))).toBeUndefined();
    expect(match(undefined)).toBeUndefined();
    expect(
      createArchitectureLayerMatcher()(asset('svc.db.bronze.t'))
    ).toBeUndefined();
  });

  it('matches a tag the asset carries, ignoring case', () => {
    expect(
      match(asset('svc.db.raw.orders', ['dbtTags.LAYER_MART']))?.layer.name
    ).toBe('marts');
  });

  it('takes the first layer in order whether it matched by pattern or tag', () => {
    // gold matches the FQN, but bronze, which comes first, matches the tag.
    expect(
      match(asset('svc.db.gold.orders', ['dbtTags.layer_raw']))?.layer.name
    ).toBe('bronze');
  });

  it('matches by tag when the asset has no FQN', () => {
    expect(match({ tags: [{ tagFQN: 'dbtTags.layer_raw' }] })?.index).toBe(0);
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
  const node = (id: string, tags: string[] = []): Node => ({
    id,
    position: { x: 0, y: 0 },
    data: { node: asset(id, tags) },
  });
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
      [],
      match
    );

    expect([...ids]).toEqual(['backward', 'skipped']);
  });

  it("reads the layer from a node's tags", () => {
    // `w.db.raw.x` has no layer by name; its node's tag puts it in marts,
    // the last layer, so the edge to silver goes backward.
    const ids = getLayerOrderIssueEdgeIds(
      [edge('tagged', 'w.db.raw.x', 'w.db.silver.b')],
      [node('w.db.raw.x', ['dbtTags.layer_mart']), node('w.db.silver.b')],
      match
    );

    expect([...ids]).toEqual(['tagged']);
  });
});

describe('getArchitectureLayerMatcher', () => {
  it('builds one matcher per layer list', () => {
    const matcher = getArchitectureLayerMatcher(LAYERS);

    expect(getArchitectureLayerMatcher(LAYERS)).toBe(matcher);
    expect(getArchitectureLayerMatcher([...LAYERS])).not.toBe(matcher);
    expect(matcher(asset('w.db.bronze.a'))?.layer.name).toBe('bronze');
  });
});

// The server matcher reads the same cases (ArchitectureLayerMatcherTest), so
// the UI and the server always put an asset in the same layer.
const SHARED_CASES_PATH = resolve(
  __dirname,
  '../../../../../../../../openmetadata-service/src/test/resources/lineage/architecture-layer-matcher-cases.json'
);

interface SharedMatcherCase {
  name: string;
  layers: ArchitectureLayer[];
  asset: { fullyQualifiedName?: string; tags?: string[] };
  expected: number | null;
}

describe('architecture layer matcher shared with the server', () => {
  const { cases } = JSON.parse(readFileSync(SHARED_CASES_PATH, 'utf8')) as {
    cases: SharedMatcherCase[];
  };

  it.each(cases.map((c) => [c.name, c] as const))('%s', (_, c) => {
    const match = createArchitectureLayerMatcher(c.layers)({
      fullyQualifiedName: c.asset.fullyQualifiedName,
      tags: (c.asset.tags ?? []).map((tagFQN) => ({ tagFQN })),
    });

    expect(match?.index ?? null).toBe(c.expected);
  });
});
