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
import {
  ArchitectureLayerDraft,
  createLayerDraft,
  getLayerDraftErrors,
  hasLayerDraftErrors,
  isLayerWithoutRules,
  MAX_ARCHITECTURE_LAYERS,
  MAX_LAYER_FQN_PATTERNS,
  MAX_LAYER_TAGS,
  moveItem,
  splitFqnPatterns,
  toArchitectureLayers,
  toArchitectureLayersSetting,
  toLayerDrafts,
} from './architectureLayerEditor.utils';

const draft = (
  patch: Partial<ArchitectureLayerDraft> = {}
): ArchitectureLayerDraft => ({
  ...createLayerDraft(),
  name: 'bronze',
  fqnPatterns: '*.*.bronze.*',
  ...patch,
});

describe('architectureLayerEditor.utils', () => {
  it('round-trips stored layers through drafts', () => {
    const layers = [
      {
        name: 'bronze',
        color: '#cd7f32',
        fqnPatterns: ['*.*.bronze.*', '*.*.raw_*'],
        tags: ['dbtTags.layer_raw'],
      },
      { name: 'gold', tags: ['dbtTags.layer_gold'] },
    ];

    expect(toArchitectureLayers(toLayerDrafts(layers))).toEqual(layers);
  });

  it('gives every draft its own key', () => {
    const [first, second] = toLayerDrafts([{ name: 'a' }, { name: 'b' }]);

    expect(first.key).not.toEqual(second.key);
  });

  it('trims values and leaves out empty colour, patterns and tags', () => {
    expect(
      toArchitectureLayers([
        draft({
          name: '  silver ',
          color: ' ',
          fqnPatterns: '\n  \n',
          tags: [],
        }),
      ])
    ).toEqual([{ name: 'silver' }]);
  });

  it('reads one pattern per non-empty line', () => {
    expect(splitFqnPatterns(' a.* \n\n b.?\n')).toEqual(['a.*', 'b.?']);
  });

  it('drops the setting when there are no layers', () => {
    expect(toArchitectureLayersSetting([])).toBeUndefined();
    expect(toArchitectureLayersSetting([draft()])).toEqual([
      { name: 'bronze', fqnPatterns: ['*.*.bronze.*'] },
    ]);
  });

  it('requires a name', () => {
    const empty = draft({ name: '  ' });

    expect(getLayerDraftErrors([empty])[empty.key].name).toEqual({
      key: 'label.field-required',
      values: { field: 'label.name' },
    });
  });

  it('marks every layer that shares a name, ignoring case', () => {
    const first = draft({ name: 'Silver' });
    const second = draft({ name: 'silver ' });
    const third = draft({ name: 'gold' });
    const errors = getLayerDraftErrors([first, second, third]);

    expect(errors[first.key].name?.key).toBe('message.name-already-exists');
    expect(errors[second.key].name?.key).toBe('message.name-already-exists');
    expect(errors[third.key].name).toBeUndefined();
  });

  it('limits the name length', () => {
    const long = draft({ name: 'x'.repeat(65) });

    expect(getLayerDraftErrors([long])[long.key].name?.key).toBe(
      'message.entity-maximum-size'
    );
  });

  it('accepts an empty colour and rejects one that is not #rrggbb', () => {
    const none = draft({ color: '' });
    const short = draft({ name: 'b', color: '#fff' });
    const errors = getLayerDraftErrors([none, short]);

    expect(errors[none.key].color).toBeUndefined();
    expect(errors[short.key].color?.key).toBe('message.hex-color-validation');
  });

  it('limits patterns and tags per layer', () => {
    const many = draft({
      fqnPatterns: Array.from(
        { length: MAX_LAYER_FQN_PATTERNS + 1 },
        (_, i) => `p${i}.*`
      ).join('\n'),
      tags: Array.from({ length: MAX_LAYER_TAGS + 1 }, (_, i) => `t.${i}`),
    });
    const errors = getLayerDraftErrors([many])[many.key];

    expect(errors.fqnPatterns?.key).toBe(
      'message.architecture-layer-pattern-limit'
    );
    expect(errors.tags?.key).toBe('message.architecture-layer-tag-limit');
  });

  it('rejects a layer with no pattern and no tag', () => {
    const empty = draft({ name: 'gold', fqnPatterns: ' \n' });
    const tagged = draft({ name: 'silver', fqnPatterns: '', tags: ['t.a'] });
    const errors = getLayerDraftErrors([empty, tagged]);

    expect(errors[empty.key].fqnPatterns?.key).toBe(
      'message.architecture-layer-no-match-rule'
    );
    expect(errors[tagged.key].fqnPatterns).toBeUndefined();
    expect(hasLayerDraftErrors([empty])).toBe(true);
  });

  it('tells whether any layer has a problem', () => {
    expect(hasLayerDraftErrors([draft(), draft({ name: 'gold' })])).toBe(false);
    expect(hasLayerDraftErrors([draft(), draft()])).toBe(true);
    expect(
      hasLayerDraftErrors(
        Array.from({ length: MAX_ARCHITECTURE_LAYERS + 1 }, (_, i) =>
          draft({ name: `layer${i}` })
        )
      )
    ).toBe(true);
  });

  it('flags a layer with no pattern and no tag', () => {
    expect(isLayerWithoutRules(draft({ fqnPatterns: ' ' }))).toBe(true);
    expect(isLayerWithoutRules(draft())).toBe(false);
    expect(isLayerWithoutRules(draft({ fqnPatterns: '', tags: ['t.a'] }))).toBe(
      false
    );
  });

  it('moves an item one step and stops at the ends', () => {
    expect(moveItem(['a', 'b', 'c'], 1, -1)).toEqual(['b', 'a', 'c']);
    expect(moveItem(['a', 'b', 'c'], 1, 1)).toEqual(['a', 'c', 'b']);
    expect(moveItem(['a', 'b'], 0, -1)).toEqual(['a', 'b']);
    expect(moveItem(['a', 'b'], 1, 1)).toEqual(['a', 'b']);
  });
});
