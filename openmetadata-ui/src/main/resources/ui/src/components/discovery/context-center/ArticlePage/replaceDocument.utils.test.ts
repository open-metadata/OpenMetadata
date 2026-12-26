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
import { createDocument, Editor } from '@tiptap/core';
import StarterKit from '@tiptap/starter-kit';
import { replaceDocument } from './replaceDocument.utils';

const openEditor = (content: string) =>
  new Editor({
    element: document.createElement('div'),
    extensions: [StarterKit],
    content,
  });

const change = (from: string, to: string) => {
  const editor = openEditor(from);
  const steps: number[] = [];
  editor.on('transaction', ({ transaction }) =>
    transaction.steps.forEach((step) =>
      step.getMap().forEach((start, end) => steps.push(start, end))
    )
  );
  replaceDocument(editor, createDocument(to, editor.schema));

  return { editor, steps };
};

describe('replaceDocument', () => {
  it.each([
    [
      'a changed word',
      '<p>One two</p><p>Three</p>',
      '<p>One six</p><p>Three</p>',
    ],
    ['a new block', '<p>One</p><p>Two</p>', '<p>One</p><h2>New</h2><p>Two</p>'],
    ['repeated letters added', '<p>aa</p>', '<p>aaaa</p>'],
    ['repeated letters removed', '<p>aaaa</p>', '<p>aa</p>'],
  ])('makes the text the given one: %s', (_, from, to) => {
    expect(change(from, to).editor.getHTML()).toBe(to);
  });

  it('touches only the part that differs', () => {
    const { steps } = change(
      '<p>One two</p><p>Three</p>',
      '<p>One six</p><p>Three</p>'
    );

    expect(steps).toEqual([5, 8]);
  });

  it('changes nothing when the texts are the same', () => {
    expect(change('<p>Same</p>', '<p>Same</p>').steps).toEqual([]);
  });

  it('is taken back by one undo', () => {
    const { editor } = change('<p>One</p>', '<h2>Two</h2><p>Three</p>');
    editor.commands.undo();

    expect(editor.getHTML()).toBe('<p>One</p>');
  });
});
