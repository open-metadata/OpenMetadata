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

import { Editor } from '@tiptap/core';
import StarterKit from '@tiptap/starter-kit';
import { leaveOutOverlapping, replaceText } from './replaceText.utils';

const openEditor = () =>
  new Editor({
    element: document.createElement('div'),
    extensions: [StarterKit],
    content: '<p>Withhold address. Mask <code>dob</code>.</p>',
  });
// "Withhold address" takes positions 1 to 17, "dob" 24 to 27.
const ADDRESS = { from: 1, to: 17, text: 'Hide address' };
const DOB = { from: 24, to: 27, text: 'dob, phone' };

describe('leaveOutOverlapping', () => {
  const change = (from: number, to: number) => ({ from, to, text: 'x' });

  it('keeps the first in the text of those for the same words', () => {
    expect(
      leaveOutOverlapping([change(8, 14), change(1, 10), change(10, 12)])
    ).toEqual([change(1, 10), change(10, 12)]);
  });

  it('keeps words added right beside the replaced ones, and not between them', () => {
    expect(
      leaveOutOverlapping([
        change(5, 9),
        change(5, 5),
        change(7, 7),
        change(9, 9),
      ])
    ).toEqual([change(5, 5), change(5, 9), change(9, 9)]);
  });

  it('keeps blocks, which go beside the words', () => {
    const block = { ...change(0, 10), blocks: [] };

    expect(leaveOutOverlapping([change(1, 5), block])).toHaveLength(2);
  });
});

describe('replaceText', () => {
  it('replaces every range and keeps the format of the words it replaces', () => {
    const editor = openEditor();
    replaceText(editor, [ADDRESS, DOB]).keep();

    expect(editor.getHTML()).toBe(
      '<p>Hide address. Mask <code>dob, phone</code>.</p>'
    );
  });

  it('puts the old text back around what was typed in the meantime', () => {
    const editor = openEditor();
    const replaced = replaceText(editor, [ADDRESS, DOB]);
    editor.commands.insertContentAt(1, 'Always: ');
    editor.commands.insertContentAt(editor.state.doc.content.size - 1, ' Ok');
    replaced.revert();

    expect(editor.getHTML()).toBe(
      '<p>Always: Withhold address. Mask <code>dob</code>. Ok</p>'
    );
  });

  it('puts words added in front of replaced ones there in order', () => {
    const editor = openEditor();
    replaceText(editor, [
      { from: 1, to: 1, text: 'Always ' },
      { from: 1, to: 1, text: 'and only ' },
      ADDRESS,
    ]).keep();

    expect(editor.getHTML()).toContain('<p>Always and only Hide address.');
  });

  it('says where each new part is, also of those in one place', () => {
    const editor = openEditor();
    const always = { from: 1, to: 1, text: 'Always ' };
    const only = { from: 1, to: 1, text: 'and only ' };
    const { keep, places } = replaceText(editor, [always, only, ADDRESS, DOB]);
    keep();
    const wordsAt = (change: typeof ADDRESS) => {
      const { from = 0, to = 0 } = places.get(change) ?? {};

      return editor.state.doc.textBetween(from, to);
    };

    expect([always, only, ADDRESS, DOB].map(wordsAt)).toEqual([
      'Always ',
      'and only ',
      'Hide address',
      'dob, phone',
    ]);
  });

  it('gives what it replaced, to put it back with its formats', () => {
    const editor = openEditor();
    const wholeLine = { from: 1, to: 28, text: 'Hide both.' };
    const { keep, places, removed } = replaceText(editor, [wholeLine]);
    keep();
    replaceText(editor, [
      {
        ...(places.get(wholeLine) ?? wholeLine),
        text: 'Withhold address. Mask dob.',
        content: removed.get(wholeLine),
      },
    ]).keep();

    expect(editor.getHTML()).toBe(
      '<p>Withhold address. Mask <code>dob</code>.</p>'
    );
  });

  it('puts blocks for one place there in order, after the words of the same step', () => {
    const editor = new Editor({
      element: document.createElement('div'),
      extensions: [StarterKit],
      content: '<p>Mask dob.</p><p></p><p>End</p>',
    });
    const heading = (text: string) =>
      editor.schema.nodes.heading.create(
        { level: 2 },
        editor.schema.text(text)
      );
    // The empty line takes positions 11 to 13.
    const emptyLine = { from: 11, to: 13, text: '' };
    const replaced = replaceText(editor, [
      { ...emptyLine, blocks: [heading('One')] },
      { ...emptyLine, blocks: [heading('Two')] },
      { from: 6, to: 9, text: 'year' },
    ]);

    expect(editor.getHTML()).toBe(
      '<p>Mask year.</p><h2>One</h2><h2>Two</h2><p>End</p>'
    );

    replaced.revert();

    expect(editor.getHTML()).toBe('<p>Mask dob.</p><p></p><p>End</p>');
  });

  it('keeps an empty line that got words in the same step', () => {
    const editor = new Editor({
      element: document.createElement('div'),
      extensions: [StarterKit],
      content: '<p></p><p>End</p>',
    });
    replaceText(editor, [
      {
        from: 0,
        to: 2,
        text: '',
        blocks: [editor.schema.nodes.heading.create({ level: 2 })],
      },
      { from: 1, to: 1, text: 'Intro' },
    ]).keep();

    expect(editor.getHTML()).toBe('<p>Intro</p><h2></h2><p>End</p>');
  });

  it('leaves what was typed before it to the undo of the editor', () => {
    const editor = openEditor();
    editor.commands.insertContentAt(1, 'X');
    replaceText(editor, [{ from: 25, to: 28, text: 'year' }]).keep();
    editor.commands.undo();

    expect(editor.getHTML()).toBe(
      '<p>Withhold address. Mask <code>year</code>.</p>'
    );
  });
});
