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

import { act, renderHook } from '@testing-library/react';
import { TYPING_ID } from './reviewMarks';
import { useArticlePanel } from './useArticlePanel';

const NOTHING = { isComposing: false, select: jest.fn() };

const renderClosed = () => {
  const view = renderHook(useArticlePanel, { initialProps: NOTHING });
  act(() => view.result.current.setPanel(undefined));

  return view;
};

describe('useArticlePanel', () => {
  it('opens the comments for a new comment, whatever is open', () => {
    const { result, rerender } = renderClosed();
    act(() => result.current.setPanel('markdown'));
    rerender({ ...NOTHING, isComposing: true });

    expect(result.current.panel).toBe('comments');
  });

  it('opens the comments when a suggestion is typed and nothing is open', () => {
    const { result, rerender } = renderClosed();
    rerender({ ...NOTHING, selectedId: TYPING_ID } as typeof NOTHING);

    expect(result.current.panel).toBe('comments');
  });

  it('opens the card of marked words that are clicked', () => {
    const { result } = renderClosed();
    act(() => result.current.selectInText('review-1'));

    expect(NOTHING.select).toHaveBeenCalledWith('review-1');
    expect(result.current.panel).toBe('comments');
  });

  it('keeps the Markdown open when marked words are clicked', () => {
    const { result } = renderClosed();
    act(() => result.current.setPanel('markdown'));
    act(() => result.current.selectInText('review-1'));

    expect(result.current.panel).toBe('markdown');
  });
});
