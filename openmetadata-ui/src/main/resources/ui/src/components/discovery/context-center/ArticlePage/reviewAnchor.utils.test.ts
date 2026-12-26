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
import { Transform } from '@tiptap/pm/transform';
import {
  createAnchor,
  getReplacementMarks,
  locateAnchor,
  mapRange,
  TextRange,
} from './reviewAnchor.utils';

const schema = new Schema({
  nodes: {
    doc: { content: 'block+' },
    paragraph: { group: 'block', content: 'inline*' },
    image: { group: 'inline', inline: true },
    text: { group: 'inline' },
  },
  marks: { bold: {} },
});

const docOf = (...paragraphs: string[]) =>
  schema.node(
    'doc',
    null,
    paragraphs.map((text) =>
      schema.node('paragraph', null, text ? [schema.text(text)] : [])
    )
  );

const textAt = (doc: ReturnType<typeof docOf>, range: TextRange | undefined) =>
  range ? doc.textBetween(range.from, range.to) : undefined;

describe('locateAnchor', () => {
  it('finds the words where they are', () => {
    const doc = docOf('Show names as initials.', 'Withhold address.');
    const range = locateAnchor(doc, { quote: 'Withhold address' });

    expect(range).toEqual({ from: 26, to: 42 });
    expect(textAt(doc, range)).toBe('Withhold address');
  });

  it('finds words that are partly bold', () => {
    const doc = schema.node('doc', null, [
      schema.node('paragraph', null, [
        schema.text('needs a '),
        schema.text('permissible', [schema.mark('bold')]),
        schema.text(' purpose'),
      ]),
    ]);

    expect(
      textAt(doc, locateAnchor(doc, { quote: 'a permissible purpose' }))
    ).toBe('a permissible purpose');
  });

  it('uses the text around them to tell two equal quotes apart', () => {
    const doc = docOf('Mask dob here.', 'Drop dob there.');

    expect(locateAnchor(doc, { quote: 'dob', prefix: 'Drop ' })).toEqual({
      from: 22,
      to: 25,
    });
    expect(locateAnchor(doc, { quote: 'dob', suffix: ' here' })).toEqual({
      from: 6,
      to: 9,
    });
  });

  it('finds nothing when two places fit equally well', () => {
    const doc = docOf('Mask dob.', 'Mask dob.');

    expect(
      locateAnchor(doc, { quote: 'dob', prefix: 'Mask ', suffix: '.' })
    ).toBeUndefined();
  });

  it('does not take the same words elsewhere for the ones that were deleted', () => {
    const doc = docOf('Mask dob here.', 'Something entirely different: dob.');
    const anchor = createAnchor(doc, { from: 6, to: 9 });
    const without = docOf('Something entirely different: dob.');

    expect(locateAnchor(without, anchor)).toBeUndefined();
  });

  it('finds words of which only the text on one side changed', () => {
    const anchor = createAnchor(docOf('Mask dob here.'), { from: 6, to: 9 });

    expect(locateAnchor(docOf('Always hide dob here.'), anchor)).toEqual({
      from: 13,
      to: 16,
    });
  });

  it('finds nothing when the words were deleted', () => {
    expect(
      locateAnchor(docOf('Something else.'), { quote: 'Withhold address' })
    ).toBeUndefined();
  });

  it('does not join the end of one block to the start of the next', () => {
    expect(
      locateAnchor(docOf('Mask', 'dob'), { quote: 'Maskdob' })
    ).toBeUndefined();
  });

  it('finds the gap a suggestion adds words to', () => {
    expect(
      locateAnchor(docOf('dob, ssn in raw'), {
        quote: '',
        prefix: 'ssn',
        suffix: ' in',
      })
    ).toEqual({ from: 9, to: 9 });
  });

  it('finds no gap without any text around it', () => {
    expect(locateAnchor(docOf('dob'), { quote: '' })).toBeUndefined();
  });
});

describe('createAnchor', () => {
  it.each([
    ['words in the middle', docOf('Mask dob here.', 'Drop dob there.'), 22, 25],
    ['the first word', docOf('dob is masked', 'dob is shown'), 1, 4],
    ['the last word', docOf('mask dob', 'show dob'), 16, 19],
    ['words over two blocks', docOf('Mask dob', 'Show ssn'), 6, 15],
    ['a gap', docOf('Mask dob here.', 'Drop dob there.'), 25, 25],
  ])('describes %s so they are found again', (_, doc, from, to) => {
    expect(locateAnchor(doc, createAnchor(doc, { from, to }))).toEqual({
      from,
      to,
    });
  });

  it('keeps an image inside the quote', () => {
    const doc = schema.node('doc', null, [
      schema.node('paragraph', null, [
        schema.text('See '),
        schema.node('image'),
        schema.text(' above'),
      ]),
    ]);

    expect(locateAnchor(doc, createAnchor(doc, { from: 1, to: 12 }))).toEqual({
      from: 1,
      to: 12,
    });
  });
});

describe('getReplacementMarks', () => {
  const bold = schema.mark('bold');
  // "a " takes positions 1 to 3, the bold "big" 3 to 6 and " win" 6 to 10.
  const doc = schema.node('doc', null, [
    schema.node('paragraph', null, [
      schema.text('a '),
      schema.text('big', [bold]),
      schema.text(' win'),
    ]),
  ]);

  it('gives replaced words the format they had', () => {
    expect(getReplacementMarks(doc, { from: 3, to: 6 })).toEqual([bold]);
    expect(getReplacementMarks(doc, { from: 6, to: 10 })).toEqual([]);
  });

  it('formats added words only when they land inside formatted ones', () => {
    expect(getReplacementMarks(doc, { from: 4, to: 4 })).toEqual([bold]);
    expect(getReplacementMarks(doc, { from: 6, to: 6 })).toEqual([]);
    expect(getReplacementMarks(doc, { from: 10, to: 10 })).toEqual([]);
  });
});

describe('mapRange', () => {
  const doc = docOf('Mask dob here.', 'Drop it.');
  const gap = { from: 6, to: 6 };

  it('moves a place between words along with an edit before it', () => {
    const { mapping } = new Transform(doc).insert(1, schema.text('Do '));

    expect(mapRange(gap, mapping)).toEqual({ from: 9, to: 9 });
  });

  it('keeps a place between words when only those on one side go', () => {
    const { mapping } = new Transform(doc).delete(1, 6);

    expect(mapRange(gap, mapping)).toEqual({ from: 1, to: 1 });
  });

  it('leaves nothing of a place whose sentence was deleted', () => {
    const { mapping } = new Transform(doc).delete(1, 15);

    expect(mapRange(gap, mapping)).toBeUndefined();
    expect(mapRange({ from: 6, to: 9 }, mapping)).toBeUndefined();
  });
});
