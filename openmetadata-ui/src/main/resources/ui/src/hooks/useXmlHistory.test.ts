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
import { MAX_XML_HISTORY_BYTES, pushXml, useXmlHistory } from './useXmlHistory';

describe('pushXml', () => {
  it('drops the oldest entry when the 51st is pushed', () => {
    const history = Array.from({ length: 50 }, (_, i) => `v${i + 1}`).reduce(
      pushXml,
      { entries: ['v0'], index: 0 }
    );

    expect(history.entries).toHaveLength(50);
    expect(history.entries[0]).toBe('v1');
    expect(history.entries.at(-1)).toBe('v50');
    expect(history.index).toBe(49);
  });

  it('drops the oldest entries until the total is within 20 MB', () => {
    const big = 'a'.repeat(MAX_XML_HISTORY_BYTES / 4);
    const history = [big, big, big, big, big].reduce(pushXml, {
      entries: ['start'],
      index: 0,
    });

    expect(history.entries).toEqual([big, big, big, big]);
    expect(history.index).toBe(3);
  });

  it('discards the redo tail when pushing after an undo', () => {
    const history = pushXml({ entries: ['a', 'b', 'c'], index: 1 }, 'x');

    expect(history).toEqual({ entries: ['a', 'b', 'x'], index: 2 });
  });
});

describe('useXmlHistory', () => {
  it('walks back and forward through the pushed documents', () => {
    const { result } = renderHook(() => useXmlHistory('v0'));

    act(() => result.current.push('v1'));
    act(() => result.current.push('v2'));

    expect(result.current.xml).toBe('v2');
    expect(result.current.canRedo).toBe(false);

    act(() => result.current.undo());
    act(() => result.current.undo());
    act(() => result.current.undo());

    expect(result.current.xml).toBe('v0');
    expect(result.current.canUndo).toBe(false);

    act(() => result.current.redo());

    expect(result.current.xml).toBe('v1');
    expect(result.current.canRedo).toBe(true);
  });
});
