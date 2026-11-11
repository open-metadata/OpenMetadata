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

import { useCallback, useRef, useState } from 'react';
import { declareUtf8 } from '../utils/BpmnDocumentUtils';

/** Undo steps kept; the history holds one more document, the one before the first step. */
export const MAX_XML_HISTORY_STEPS = 100;
export const MAX_XML_HISTORY_BYTES = 20 * 1024 * 1024;
/** Edits with the same key closer together than this are one undo step. */
export const XML_COALESCE_WINDOW_MS = 1500;

export interface HistoryEntry<C> {
  /** the document as it is sent: a string goes out as UTF-8, so that is what it declares */
  xml: string;
  /**
   * what the step changed beside the document, which an undo reverts and a redo makes again;
   * absent for an edit of the document alone
   */
  change?: C;
}

export interface XmlHistory<C> {
  entries: readonly HistoryEntry<C>[];
  /** UTF-8 size of each entry's document */
  sizes: readonly number[];
  index: number;
  /** the edit that produced the current entry, when it can absorb the next one */
  last?: { key: string; at: number };
}

const byteSize = (xml: string) => new Blob([xml]).size;

export const startHistory = <C>(xml: string): XmlHistory<C> => {
  const held = declareUtf8(xml);

  return { entries: [{ xml: held }], sizes: [byteSize(held)], index: 0 };
};

/**
 * Appends after the current entry, dropping the redo tail, then the oldest
 * entries past either bound. A `key` equal to the previous push's, within the
 * coalescing window, replaces the current entry instead, so the keystrokes of
 * one field undo together.
 */
const append = <C>(
  history: XmlHistory<C>,
  entry: HistoryEntry<C>,
  edit?: { key: string; now: number }
): XmlHistory<C> => {
  const { last, index } = history;
  const coalesces =
    edit !== undefined &&
    last?.key === edit.key &&
    edit.now - last.at < XML_COALESCE_WINDOW_MS;
  const keep = coalesces ? index : index + 1;
  const entries = [...history.entries.slice(0, keep), entry];
  const sizes = [...history.sizes.slice(0, keep), byteSize(entry.xml)];
  let total = sizes.reduce((sum, size) => sum + size, 0);
  while (
    entries.length > 1 &&
    (entries.length > MAX_XML_HISTORY_STEPS + 1 ||
      total > MAX_XML_HISTORY_BYTES)
  ) {
    entries.shift();
    total -= sizes.shift() ?? 0;
  }

  return {
    entries,
    sizes,
    index: entries.length - 1,
    last: edit && { key: edit.key, at: edit.now },
  };
};

/** A new document as one step that changes nothing beside it. */
export const pushXml = <C>(
  history: XmlHistory<C>,
  xml: string,
  edit?: { key: string; now: number }
): XmlHistory<C> => append(history, { xml: declareUtf8(xml) }, edit);

/** A change beside the document as one step, over `xml` or else the same document. */
export const pushChange = <C>(
  history: XmlHistory<C>,
  change: C,
  xml?: string
): XmlHistory<C> =>
  append(history, {
    xml:
      xml === undefined ? history.entries[history.index].xml : declareUtf8(xml),
    change,
  });

/**
 * Gives the step that holds the change `from` the change `to` instead, without adding a step, as
 * once the server answered what of `from` it stored; `to` absent leaves that step a document edit.
 */
export const replaceChange = <C>(
  history: XmlHistory<C>,
  from: C,
  to?: C
): XmlHistory<C> => ({
  ...history,
  entries: history.entries.map((entry) =>
    entry.change === from ? { xml: entry.xml, change: to } : entry
  ),
});

/**
 * Rewrites the document of every step in place, adding no step, so undo and redo never bring back
 * what `rewrite` took out.
 */
export const rewriteAll = <C>(
  history: XmlHistory<C>,
  rewrite: (xml: string) => string
): XmlHistory<C> => {
  const entries = history.entries.map((entry) => ({
    ...entry,
    xml: declareUtf8(rewrite(entry.xml)),
  }));

  return {
    ...history,
    entries,
    sizes: entries.map(({ xml }) => byteSize(xml)),
  };
};

/** Moves to `to` only while `from` is still the current entry, so an edit made meanwhile is never undone. */
export const moveTo = <C>(
  history: XmlHistory<C>,
  from: HistoryEntry<C>,
  to: HistoryEntry<C>
): XmlHistory<C> => {
  const index = history.entries.indexOf(to);

  return history.entries[history.index] === from && index >= 0
    ? { ...history, index, last: undefined }
    : history;
};

/** The current step and the steps an undo and a redo would move to. */
const around = <C>({ entries, index }: XmlHistory<C>) => ({
  entry: entries[index],
  previous: entries[index - 1] as HistoryEntry<C> | undefined,
  next: entries[index + 1] as HistoryEntry<C> | undefined,
});

/**
 * Undo and redo over serialized XML and what each step changed beside it, bounded by step count and
 * total size. `now` reads the history as the last change left it, before React renders it, so work
 * that runs after a change it did not render, such as a save in a queue, sees that change.
 */
export const useXmlHistory = <C>(initial: string) => {
  const latest = useRef<XmlHistory<C>>();
  latest.current ??= startHistory(initial);
  const [history, setHistory] = useState(latest.current);

  const update = useCallback(
    (change: (history: XmlHistory<C>) => XmlHistory<C>) => {
      latest.current = change(latest.current as XmlHistory<C>);
      setHistory(latest.current);
    },
    []
  );
  const now = useCallback(() => around(latest.current as XmlHistory<C>), []);
  const push = useCallback(
    (xml: string, key?: string) =>
      update((h) =>
        pushXml(
          h,
          xml,
          key === undefined ? undefined : { key, now: Date.now() }
        )
      ),
    [update]
  );
  const addChange = useCallback(
    (change: C, xml?: string) => update((h) => pushChange(h, change, xml)),
    [update]
  );
  const setChange = useCallback(
    (from: C, to?: C) => update((h) => replaceChange(h, from, to)),
    [update]
  );
  const rewrite = useCallback(
    (change: (xml: string) => string) => update((h) => rewriteAll(h, change)),
    [update]
  );
  const move = useCallback(
    (from: HistoryEntry<C>, to: HistoryEntry<C>) =>
      update((h) => moveTo(h, from, to)),
    [update]
  );
  const undo = useCallback(
    () =>
      update((h) => ({
        ...h,
        index: Math.max(h.index - 1, 0),
        last: undefined,
      })),
    [update]
  );
  const redo = useCallback(
    () =>
      update((h) => ({
        ...h,
        index: Math.min(h.index + 1, h.entries.length - 1),
        last: undefined,
      })),
    [update]
  );
  const { entries, index } = history;

  return {
    ...around(history),
    xml: entries[index].xml,
    canUndo: index > 0,
    canRedo: index < entries.length - 1,
    now,
    push,
    pushChange: addChange,
    replaceChange: setChange,
    rewriteAll: rewrite,
    moveTo: move,
    undo,
    redo,
  };
};
