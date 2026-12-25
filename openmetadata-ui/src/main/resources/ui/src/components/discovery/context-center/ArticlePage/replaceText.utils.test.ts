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
import { replaceText } from './replaceText.utils';

const openEditor = () =>
  new Editor({
    element: document.createElement('div'),
    extensions: [StarterKit],
    content: '<p>Withhold address. Mask <code>dob</code>.</p>',
  });
// "Withhold address" takes positions 1 to 17, "dob" 24 to 27.
const ADDRESS = { from: 1, to: 17, text: 'Hide address' };
const DOB = { from: 24, to: 27, text: 'dob, phone' };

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
