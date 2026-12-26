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

import { renderHook } from '@testing-library/react';
import { Editor } from '@tiptap/core';
import StarterKit from '@tiptap/starter-kit';
import { useDecisionHistory } from './useDecisionHistory';

const renderHistory = () => {
  const editor = new Editor({
    content: '<p>Mask dob.</p>',
    extensions: [StarterKit],
  });
  const { result } = renderHook(() => useDecisionHistory(editor));

  return { editor, history: result.current };
};

describe('useDecisionHistory', () => {
  it('gives back the last decision first', () => {
    const { history } = renderHistory();
    history.add(['a']);
    history.add(['b', 'c']);

    expect(history.takeLast()).toEqual(['b', 'c']);
    expect(history.takeLast()).toEqual(['a']);
    expect(history.takeLast()).toBeUndefined();
  });

  it('forgets decisions once the person types, but not when a decision changes the text', () => {
    const { editor, history } = renderHistory();
    history.add(['a']);
    editor.view.dispatch(
      editor.state.tr.insertText('x', 1).setMeta('addToHistory', false)
    );

    expect(history.takeLast()).toEqual(['a']);

    history.add(['a']);
    editor.view.dispatch(editor.state.tr.insertText('x', 1));

    expect(history.takeLast()).toBeUndefined();
  });

  it('passes over decisions that can no longer be taken back', () => {
    const { history } = renderHistory();
    history.add(['comment']);
    history.add(['comment-2', 'suggestion']);
    history.add(['suggestion-2']);
    const canUndo = (id: string) => id.startsWith('comment');

    expect(history.takeLast(canUndo)).toEqual(['comment']);
    expect(history.takeLast()).toBeUndefined();
  });

  it('leaves out what was taken back on its card', () => {
    const { history } = renderHistory();
    history.add(['a']);
    history.add(['b', 'c']);
    history.remove(['a', 'c']);

    expect(history.takeLast()).toEqual(['b']);
    expect(history.takeLast()).toBeUndefined();
  });
});
