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
import { useArticleMode } from './useArticleMode';

const NONE = { canEdit: false, canSuggest: false, canComment: false };

describe('useArticleMode', () => {
  it.each([
    [
      'edits, suggests and comments',
      { canEdit: true, canSuggest: true, canComment: true },
      ['editing', 'suggesting', 'viewing'],
    ],
    ['edits only', { ...NONE, canEdit: true }, ['editing', 'viewing']],
    [
      'suggests and comments',
      { ...NONE, canSuggest: true, canComment: true },
      ['suggesting', 'viewing'],
    ],
    ['comments only', { ...NONE, canComment: true }, ['commenting', 'viewing']],
    ['only reads', NONE, ['viewing']],
    [
      'opened an archived article',
      { canEdit: true, canSuggest: true, canComment: true, isArchived: true },
      ['viewing'],
    ],
  ])('offers what fits someone who %s', (_who, rights, modes) => {
    const { result } = renderHook(() => useArticleMode(rights));

    expect(result.current.modes).toEqual(modes);
    expect(modes).toContain(result.current.mode);
  });

  it('goes back to Viewing when the right to the chosen mode is gone', () => {
    const { result, rerender } = renderHook(useArticleMode, {
      initialProps: { ...NONE, canSuggest: true },
    });
    act(() => result.current.setMode('suggesting'));

    expect(result.current.mode).toBe('suggesting');

    rerender(NONE);

    expect(result.current.mode).toBe('viewing');
  });
});
