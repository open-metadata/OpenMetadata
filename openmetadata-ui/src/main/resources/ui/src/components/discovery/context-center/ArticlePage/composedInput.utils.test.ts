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
import { findComposedText } from './composedInput.utils';

const schema = new Schema({
  nodes: {
    doc: { content: 'paragraph+' },
    paragraph: { content: 'text*' },
    text: {},
  },
});

const docOf = (text: string) =>
  schema.node('doc', null, [
    schema.node('paragraph', null, text ? [schema.text(text)] : []),
  ]);

/** What was found when a text with its cursor or selection became another one. */
const compose = (before: string, from: number, to: number, now: string) =>
  findComposedText({ doc: docOf(before), selection: { from, to } }, docOf(now));

describe('findComposedText', () => {
  it('finds nothing when the text is as it was', () => {
    expect(compose('Mask dob', 9, 9, 'Mask dob')).toBeUndefined();
  });

  it('finds what was written at the cursor', () => {
    expect(compose('Mask dob', 6, 6, 'Mask かなdob')).toEqual({
      replaced: { from: 6, to: 6 },
      end: 8,
      text: 'かな',
    });
  });

  it('finds what was written over a selection', () => {
    expect(compose('Mask dob', 6, 9, 'Mask か')).toEqual({
      replaced: { from: 6, to: 9 },
      end: 7,
      text: 'か',
    });
  });

  it('finds a letter that is the same as the ones beside it', () => {
    expect(compose('caffe', 4, 4, 'cafffe')).toEqual({
      replaced: { from: 4, to: 4 },
      end: 5,
      text: 'f',
    });
  });

  it('finds a selection that was replaced by its own first letter', () => {
    expect(compose('aab', 1, 3, 'ab')).toEqual({
      replaced: { from: 1, to: 3 },
      end: 2,
      text: 'a',
    });
  });

  it('finds the word before the cursor that an input method changed', () => {
    expect(compose('Mask teh', 9, 9, 'Mask the')).toEqual({
      replaced: { from: 7, to: 9 },
      end: 9,
      text: 'he',
    });
  });
});
