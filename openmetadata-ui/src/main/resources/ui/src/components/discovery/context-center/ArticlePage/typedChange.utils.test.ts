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

import { Schema } from '@tiptap/pm/model';
import {
  eraseText,
  getCursor,
  getReplaceable,
  hasCursorLeft,
  keepToOneBlock,
  leaveOutSent,
  typeText,
} from './typedChange.utils';

const schema = new Schema({
  nodes: {
    doc: { content: 'paragraph+' },
    paragraph: { content: 'text*' },
    text: {},
  },
});
const paragraph = (text: string) =>
  schema.node('paragraph', null, [schema.text(text)]);
// "Mask the dob" takes positions 1 to 13, "Next" 15 to 19.
const doc = schema.node('doc', null, [
  paragraph('Mask the dob'),
  paragraph('Next'),
]);
const at = (position: number) => ({ from: position, to: position });

describe('getReplaceable', () => {
  it('ends with the first block of a longer selection', () => {
    expect(getReplaceable(doc, { from: 6, to: 19 })).toEqual({
      from: 6,
      to: 13,
    });
  });

  it('is nothing at the end of a block, where no words of it are selected', () => {
    expect(getReplaceable(doc, { from: 13, to: 19 })).toBeUndefined();
  });

  it('is nothing for a selection with something that is not text', () => {
    const withImage = new Schema({
      nodes: {
        doc: { content: 'paragraph+' },
        paragraph: { content: 'inline*' },
        image: { group: 'inline', inline: true },
        text: { group: 'inline' },
      },
    });
    const node = withImage.node('doc', null, [
      withImage.node('paragraph', null, [
        withImage.text('See '),
        withImage.node('image'),
      ]),
    ]);

    expect(getReplaceable(node, { from: 1, to: 6 })).toBeUndefined();
    expect(getReplaceable(node, { from: 1, to: 5 })).toEqual({
      from: 1,
      to: 5,
    });
  });
});

describe('typeText', () => {
  it('goes on with the same change while the cursor stays at it', () => {
    const first = typeText(undefined, at(13), ' an');

    expect(typeText(first, at(13), 'd')).toEqual({
      ...at(13),
      replacement: ' and',
    });
  });

  it('replaces the selected words', () => {
    expect(typeText(undefined, { from: 10, to: 13 }, 'x')).toEqual({
      from: 10,
      to: 13,
      replacement: 'x',
    });
  });

  it('starts a new change somewhere else', () => {
    const first = typeText(undefined, at(13), 'a');

    expect(typeText(first, at(1), 'b')).toEqual({ ...at(1), replacement: 'b' });
  });
});

describe('eraseText', () => {
  const back = (
    change: Parameters<typeof eraseText>[1],
    position: number,
    unit: 'character' | 'word' | 'line' = 'character'
  ) => eraseText(doc, change, at(position), unit, false);

  it('takes back typed words before it touches approved ones', () => {
    const typed = { ...at(13), replacement: 'ab' };

    expect(back(typed, 13)).toEqual({ ...at(13), replacement: 'a' });
    expect(back({ ...typed, replacement: 'a' }, 13)).toBeUndefined();
  });

  it('marks one more approved character with every step', () => {
    const first = back(undefined, 13);

    expect(first).toEqual({ from: 12, to: 13, replacement: '' });
    expect(back(first, 12)).toEqual({ from: 11, to: 13, replacement: '' });
  });

  it('erases by word and by line', () => {
    expect(back(undefined, 13, 'word')).toMatchObject({ from: 10, to: 13 });
    expect(back(undefined, 13, 'line')).toMatchObject({ from: 1, to: 13 });
  });

  it('erases to the right', () => {
    expect(eraseText(doc, undefined, at(1), 'word', true)).toMatchObject({
      from: 1,
      to: 5,
    });
  });

  it('takes back an emoji in one step', () => {
    expect(back({ ...at(13), replacement: 'a🙂' }, 13)).toMatchObject({
      replacement: 'a',
    });
  });

  it('does nothing at the start of a block', () => {
    expect(back(undefined, 15)).toBeUndefined();
  });
});

describe('the cursor', () => {
  it('follows new words, and goes left while only erasing', () => {
    expect(getCursor({ from: 10, to: 13, replacement: 'x' })).toBe(13);
    expect(getCursor({ from: 10, to: 13, replacement: '' })).toBe(10);
  });

  it('has left when it is neither before nor after the change', () => {
    const change = { from: 10, to: 13, replacement: 'x' };

    expect(hasCursorLeft(change, at(13))).toBe(false);
    expect(hasCursorLeft(change, at(3))).toBe(true);
    expect(hasCursorLeft(change, { from: 10, to: 13 })).toBe(true);
  });
});

it('keeps a selection over several blocks to the first', () => {
  expect(keepToOneBlock(doc, { from: 10, to: 17 })).toEqual({
    from: 10,
    to: 13,
  });
});

it('keeps a selection of everything to the words of the first block', () => {
  expect(keepToOneBlock(doc, { from: 0, to: doc.content.size })).toEqual({
    from: 1,
    to: 13,
  });
});

it('finds no words between two blocks', () => {
  expect(keepToOneBlock(doc, at(14))).toBeUndefined();
});

describe('leaveOutSent', () => {
  const sent = { from: 10, to: 13, replacement: 'year' };

  it('leaves words typed on as a change after the one that was sent', () => {
    expect(leaveOutSent(sent, { ...sent, replacement: 'year only' })).toEqual({
      ...at(13),
      replacement: ' only',
    });
  });

  it('leaves words erased on, on the side they were erased', () => {
    const removal = { ...sent, replacement: '' };

    expect(leaveOutSent(removal, { ...removal, from: 6 })).toEqual({
      from: 6,
      to: 10,
      replacement: '',
    });
    expect(leaveOutSent(sent, { ...sent, to: 14 })).toEqual({
      from: 13,
      to: 14,
      replacement: '',
    });
  });

  it('is nothing when words that were sent are taken back', () => {
    expect(leaveOutSent(sent, { ...sent, replacement: 'yea' })).toBeUndefined();
    expect(leaveOutSent(sent, undefined)).toBeUndefined();
  });
});
