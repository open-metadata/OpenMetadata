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
import {
  MAX_XML_HISTORY_BYTES,
  MAX_XML_HISTORY_STEPS,
  moveTo,
  pushLinks,
  pushXml,
  replaceLinks,
  startHistory,
  useXmlHistory,
  XmlHistory,
  XML_COALESCE_WINDOW_MS,
} from './useXmlHistory';

const docs = <L>({ entries }: XmlHistory<L>) => entries.map(({ xml }) => xml);

const pushAll = (start: string, xmls: string[]) =>
  xmls.reduce((h, xml) => pushXml(h, xml), startHistory(start, undefined));

describe('pushXml', () => {
  it('keeps 100 undo steps and drops the oldest document on the 101st edit', () => {
    const edits = Array.from(
      { length: MAX_XML_HISTORY_STEPS },
      (_, i) => `v${i + 1}`
    );
    const full = pushAll('v0', edits);

    expect(full.entries).toHaveLength(101);
    expect(docs(full)[0]).toBe('v0');

    const over = pushXml(full, 'v101');

    expect(over.entries).toHaveLength(101);
    expect(docs(over)[0]).toBe('v1');
    expect(docs(over).at(-1)).toBe('v101');
    expect(over.index).toBe(100);
  });

  it('drops the oldest entries until the total is within 20 MB', () => {
    const big = 'a'.repeat(MAX_XML_HISTORY_BYTES / 4);
    const history = pushAll('start', [big, big, big, big, big]);

    expect(docs(history)).toEqual([big, big, big, big]);
    expect(history.index).toBe(3);
  });

  it('discards the redo tail when pushing after an undo', () => {
    const history = pushXml({ ...pushAll('a', ['b', 'c']), index: 1 }, 'x');

    expect(docs(history)).toEqual(['a', 'b', 'x']);
    expect(history.index).toBe(2);
  });

  it('turns consecutive keystrokes in one field into one undo step', () => {
    const typed = [
      { xml: 'N', at: 0 },
      { xml: 'Ne', at: 200 },
      { xml: 'New', at: 400 },
    ].reduce(
      (h, { xml, at }) => pushXml(h, xml, { key: 'name:Task_1', now: at }),
      startHistory('', undefined)
    );

    expect(docs(typed)).toEqual(['', 'New']);
    expect(typed.index).toBe(1);
  });

  it('holds every document as it is sent, with a declaration that names UTF-8', () => {
    const history = pushXml(
      startHistory(
        '<?xml version="1.0" encoding="ISO-8859-1"?><a/>',
        undefined
      ),
      "<?xml version='1.0' encoding='UTF-16' standalone='no'?><b/>"
    );

    expect(docs(history)).toEqual([
      '<?xml version="1.0" encoding="UTF-8"?><a/>',
      `<?xml version='1.0' encoding="UTF-8" standalone='no'?><b/>`,
    ]);
  });

  it('starts a new step for another field, a pause, or an edit without a key', () => {
    const base = pushXml(startHistory('', undefined), 'a', {
      key: 'name:T',
      now: 0,
    });

    expect(docs(pushXml(base, 'ab', { key: 'doc:T', now: 100 }))).toEqual([
      '',
      'a',
      'ab',
    ]);
    expect(
      docs(pushXml(base, 'ab', { key: 'name:T', now: XML_COALESCE_WINDOW_MS }))
    ).toEqual(['', 'a', 'ab']);
    expect(docs(pushXml(base, 'ab'))).toEqual(['', 'a', 'ab']);
  });
});

describe('useXmlHistory', () => {
  it('walks back and forward through the pushed documents', () => {
    const { result } = renderHook(() => useXmlHistory('v0', undefined));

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

  it('undoes a typed word in one step and does not merge across an undo', () => {
    const { result } = renderHook(() => useXmlHistory('v0', undefined));

    act(() => result.current.push('N', 'name:T'));
    act(() => result.current.push('Ne', 'name:T'));
    act(() => result.current.push('New', 'name:T'));
    act(() => result.current.undo());

    expect(result.current.xml).toBe('v0');

    act(() => result.current.push('X', 'name:T'));
    act(() => result.current.undo());

    expect(result.current.xml).toBe('v0');
    expect(result.current.canUndo).toBe(false);
  });
});

describe('links in the history', () => {
  const linked = ['Task_1 -> orders'];
  const imported = ['Task_9 -> customers'];

  it('carries the links of a step through the document edits made on top of it', () => {
    const history = pushXml(pushLinks(startHistory('a', []), linked), 'b');

    expect(history.entries.map(({ links }) => links)).toEqual([
      [],
      linked,
      linked,
    ]);
    expect(docs(history)).toEqual(['a', 'a', 'b']);
  });

  it('records new links over a new document as one step', () => {
    const history = pushLinks(startHistory('a', linked), imported, 'b');

    expect(history.entries).toEqual([
      { xml: 'a', links: linked },
      { xml: 'b', links: imported },
    ]);
  });

  it('puts the stored links in place of the asked ones in that step and the edits after it', () => {
    const stored = ['Task_9 -> customers (stored)'];
    const asked = pushXml(
      pushLinks(startHistory('a', linked), imported, 'b'),
      'c'
    );
    const history = replaceLinks(asked, imported, stored);

    expect(history.entries.map(({ links }) => links)).toEqual([
      linked,
      stored,
      stored,
    ]);
    expect(history.index).toBe(2);
  });

  it('moves to a step only while the step it left from is still the current one', () => {
    const history = pushXml(startHistory('a', linked), 'b');
    const [first, second] = history.entries;

    expect(moveTo(history, second, first).index).toBe(0);

    const edited = pushXml(history, 'c');

    expect(moveTo(edited, second, first)).toBe(edited);
  });
});

describe('useXmlHistory with links', () => {
  it('exposes the steps around the current one with their links', () => {
    const { result } = renderHook(() => useXmlHistory('v0', ['none']));

    act(() => result.current.pushLinks(['one'], 'v1'));

    expect(result.current.previous).toEqual({ xml: 'v0', links: ['none'] });
    expect(result.current.entry).toEqual({ xml: 'v1', links: ['one'] });
    expect(result.current.next).toBeUndefined();

    const { entry, previous } = result.current;
    act(() => previous && result.current.moveTo(entry, previous));

    expect(result.current.xml).toBe('v0');
    expect(result.current.next).toEqual({ xml: 'v1', links: ['one'] });
  });
});
