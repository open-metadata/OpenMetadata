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
  pushChange,
  pushXml,
  replaceChange,
  rewriteAll,
  startHistory,
  useXmlHistory,
  XmlHistory,
  XML_COALESCE_WINDOW_MS,
} from './useXmlHistory';

const docs = <C>({ entries }: XmlHistory<C>) => entries.map(({ xml }) => xml);

const pushAll = (start: string, xmls: string[]) =>
  xmls.reduce((h, xml) => pushXml(h, xml), startHistory(start));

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
      startHistory('')
    );

    expect(docs(typed)).toEqual(['', 'New']);
    expect(typed.index).toBe(1);
  });

  it('holds every document as it is sent, with a declaration that names UTF-8', () => {
    const history = pushXml(
      startHistory('<?xml version="1.0" encoding="ISO-8859-1"?><a/>'),
      "<?xml version='1.0' encoding='UTF-16' standalone='no'?><b/>"
    );

    expect(docs(history)).toEqual([
      '<?xml version="1.0" encoding="UTF-8"?><a/>',
      `<?xml version='1.0' encoding="UTF-8" standalone='no'?><b/>`,
    ]);
  });

  it('starts a new step for another field, a pause, or an edit without a key', () => {
    const base = pushXml(startHistory(''), 'a', {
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

  it('undoes a typed word in one step and does not merge across an undo', () => {
    const { result } = renderHook(() => useXmlHistory('v0'));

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

describe('rewriteAll', () => {
  it('rewrites every document in place, keeping the steps, their changes and the position', () => {
    const history = {
      ...pushChange(pushAll('<a/>', ['<b/>']), 'linked'),
      index: 1,
    };

    const rewritten = rewriteAll(history, (xml) =>
      xml.replace('/>', ' x="1"/>')
    );

    expect(rewritten.entries).toEqual([
      { xml: '<a x="1"/>' },
      { xml: '<b x="1"/>' },
      { xml: '<b x="1"/>', change: 'linked' },
    ]);
    expect(rewritten.index).toBe(1);
  });
});

describe('changes beside the document', () => {
  const linked = 'add Task_1 -> orders';
  const imported = 'swap for Task_9 -> customers';

  it('holds a change only in the step that made it, never in the document edits after it', () => {
    const history = pushXml(pushChange(startHistory<string>('a'), linked), 'b');

    expect(history.entries).toEqual([
      { xml: 'a' },
      { xml: 'a', change: linked },
      { xml: 'b' },
    ]);
  });

  it('records a change over a new document as one step', () => {
    const history = pushChange(startHistory<string>('a'), imported, 'b');

    expect(history.entries).toEqual([
      { xml: 'a' },
      { xml: 'b', change: imported },
    ]);
  });

  it('puts the stored change in place of the asked one, or leaves a document edit when nothing was stored', () => {
    const asked = pushXml(
      pushChange(startHistory<string>('a'), imported, 'b'),
      'c'
    );

    expect(replaceChange(asked, imported, 'stored').entries).toEqual([
      { xml: 'a' },
      { xml: 'b', change: 'stored' },
      { xml: 'c' },
    ]);
    expect(replaceChange(asked, imported).entries).toEqual([
      { xml: 'a' },
      { xml: 'b', change: undefined },
      { xml: 'c' },
    ]);
    expect(replaceChange(asked, imported).index).toBe(2);
  });

  it('moves to a step only while the step it left from is still the current one', () => {
    const history = pushXml(startHistory<string>('a'), 'b');
    const [first, second] = history.entries;

    expect(moveTo(history, second, first).index).toBe(0);

    const edited = pushXml(history, 'c');

    expect(moveTo(edited, second, first)).toBe(edited);
  });
});

describe('useXmlHistory with changes', () => {
  it('exposes the steps around the current one with their changes', () => {
    const { result } = renderHook(() => useXmlHistory<string>('v0'));

    act(() => result.current.pushChange('one', 'v1'));

    expect(result.current.previous).toEqual({ xml: 'v0' });
    expect(result.current.entry).toEqual({ xml: 'v1', change: 'one' });
    expect(result.current.next).toBeUndefined();

    const { entry, previous } = result.current;
    act(() => previous && result.current.moveTo(entry, previous));

    expect(result.current.xml).toBe('v0');
    expect(result.current.next).toEqual({ xml: 'v1', change: 'one' });
  });
});
