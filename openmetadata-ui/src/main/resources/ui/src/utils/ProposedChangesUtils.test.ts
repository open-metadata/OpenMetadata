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
  extractProposedChanges,
  getProposedChangeText,
  isRichTextProposedValue,
} from './ProposedChangesUtils';

describe('extractProposedChanges', () => {
  it('keeps string values and drops entries that propose nothing', () => {
    expect(
      extractProposedChanges({
        proposedChanges: {
          description: { removed: ['Old'], added: ['New', 3] },
          owners: { removed: [], added: [] },
          tags: 'not an entry',
        },
      })
    ).toEqual({ description: { removed: ['Old'], added: ['New'] } });
  });

  it.each([undefined, null, [], { proposedChanges: [] }, { other: {} }])(
    'returns null for a payload with no proposed changes: %p',
    (payload) => {
      expect(extractProposedChanges(payload)).toBeNull();
    }
  );
});

describe('isRichTextProposedValue', () => {
  it.each([
    ['description', 'Plain **markdown**', true],
    ['columns.customer_id.description', 'Customer id', true],
    [
      'extension.reviewNotes',
      '<p>Reviewed by <strong>finance</strong></p>',
      true,
    ],
    ['displayName', '# of Orders', false],
    ['owners', 'Data Team', false],
  ])('reads %s = %p as rich text: %p', (field, value, expected) => {
    expect(isRichTextProposedValue(field, value)).toBe(expected);
  });
});

describe('getProposedChangeText', () => {
  it.each([
    [
      'extension.notes',
      '<p>Reviewed by the team&#39;s lead</p>',
      "Reviewed by the team's lead",
    ],
    ['description', 'Old **text**', 'Old text'],
    ['displayName', '# of Orders', '# of Orders'],
  ])('reads %s = %p as %p', (field, value, expected) => {
    expect(getProposedChangeText(field, value)).toBe(expected);
  });
});
