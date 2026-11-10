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
import { TFunction } from 'i18next';
import { PALETTE_GROUPS } from './bpmnEdit.constants';
import { filterPalette, paletteGlyph } from './ProcessPalette.utils';

// Labels and hints are keys here, so a hint can be matched without its translation.
const t = ((key: string) => key.split('.').pop()) as unknown as TFunction;

const kindsOf = (query: string) =>
  filterPalette(PALETTE_GROUPS, query, t).flatMap((g) =>
    g.items.map((i) => i.kind)
  );

describe('filterPalette', () => {
  it('returns every group for a blank query', () => {
    expect(filterPalette(PALETTE_GROUPS, '  ', t)).toEqual(PALETTE_GROUPS);
  });

  it('matches the label ignoring case and drops groups left empty', () => {
    const groups = filterPalette(PALETTE_GROUPS, 'GATEWAY', t);

    expect(groups.map((g) => g.title)).toEqual(['label.gateways']);
    expect(kindsOf('GATEWAY')).toEqual([
      'exclusiveGateway',
      'parallelGateway',
      'inclusiveGateway',
      'eventBasedGateway',
    ]);
  });

  it('matches the hint as well as the label', () => {
    expect(kindsOf('bpmn-hint-data-store')).toEqual(['dataStoreReference']);
  });

  it('returns nothing when no label or hint matches', () => {
    expect(filterPalette(PALETTE_GROUPS, 'zzz', t)).toEqual([]);
  });
});

describe('paletteGlyph', () => {
  it('draws a timer and a message catch event as intermediate catch events with their definition', () => {
    expect(paletteGlyph('intermediateTimer').info).toMatchObject({
      kind: 'intermediateCatchEvent',
      event: { definition: 'timer' },
    });
    expect(paletteGlyph('intermediateMessage').info).toMatchObject({
      kind: 'intermediateCatchEvent',
      event: { definition: 'message' },
    });
  });

  it('gives a task its default size and a start event no definition', () => {
    expect(paletteGlyph('task').shape.bounds).toMatchObject({
      width: 132,
      height: 76,
    });
    expect(paletteGlyph('startEvent').info.event?.definition).toBe('none');
  });
});
