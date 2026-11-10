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

import { useCallback, useState } from 'react';
import { declareUtf8 } from '../utils/BpmnDocumentUtils';

/** Undo steps kept; the history holds one more document, the one before the first step. */
export const MAX_XML_HISTORY_STEPS = 100;
export const MAX_XML_HISTORY_BYTES = 20 * 1024 * 1024;
/** Edits with the same key closer together than this are one undo step. */
export const XML_COALESCE_WINDOW_MS = 1500;

export interface HistoryEntry<L> {
  /** the document as it is sent: a string goes out as UTF-8, so that is what it declares */
  xml: string;
  /** what the step holds beside the document; an edit of the document keeps the step before's */
  links: L;
}

export interface XmlHistory<L> {
  entries: readonly HistoryEntry<L>[];
  /** UTF-8 size of each entry's document */
  sizes: readonly number[];
  index: number;
  /** the edit that produced the current entry, when it can absorb the next one */
  last?: { key: string; at: number };
}

const byteSize = (xml: string) => new Blob([xml]).size;

export const startHistory = <L>(xml: string, links: L): XmlHistory<L> => {
  const held = declareUtf8(xml);

  return { entries: [{ xml: held, links }], sizes: [byteSize(held)], index: 0 };
};

/**
 * Appends after the current entry, dropping the redo tail, then the oldest
 * entries past either bound. A `key` equal to the previous push's, within the
 * coalescing window, replaces the current entry instead, so the keystrokes of
 * one field undo together.
 */
const append = <L>(
  history: XmlHistory<L>,
  entry: HistoryEntry<L>,
  edit?: { key: string; now: number }
): XmlHistory<L> => {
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

/** A new document as one step; it keeps the links of the step it follows. */
export const pushXml = <L>(
  history: XmlHistory<L>,
  xml: string,
  edit?: { key: string; now: number }
): XmlHistory<L> =>
  append(
    history,
    { xml: declareUtf8(xml), links: history.entries[history.index].links },
    edit
  );

/** New links as one step, over `xml` or else the same document. */
export const pushLinks = <L>(
  history: XmlHistory<L>,
  links: L,
  xml?: string
): XmlHistory<L> =>
  append(history, {
    xml:
      xml === undefined ? history.entries[history.index].xml : declareUtf8(xml),
    links,
  });

/**
 * Gives every entry that holds `from` the links `to` instead, without adding a step. Entries hold
 * links by reference and an edit of the document passes them on, so these are the step that took
 * `from` and every edit made on top of it.
 */
export const replaceLinks = <L>(
  history: XmlHistory<L>,
  from: L,
  to: L
): XmlHistory<L> => ({
  ...history,
  entries: history.entries.map((entry) =>
    entry.links === from ? { ...entry, links: to } : entry
  ),
});

/** Moves to `to` only while `from` is still the current entry, so an edit made meanwhile is never undone. */
export const moveTo = <L>(
  history: XmlHistory<L>,
  from: HistoryEntry<L>,
  to: HistoryEntry<L>
): XmlHistory<L> => {
  const index = history.entries.indexOf(to);

  return history.entries[history.index] === from && index >= 0
    ? { ...history, index, last: undefined }
    : history;
};

/**
 * Undo and redo over serialized XML and what each step holds beside it, bounded by step count and
 * total size.
 */
export const useXmlHistory = <L>(initial: string, initialLinks: L) => {
  const [history, setHistory] = useState<XmlHistory<L>>(() =>
    startHistory(initial, initialLinks)
  );

  const push = useCallback(
    (xml: string, key?: string) =>
      setHistory((h) =>
        pushXml(
          h,
          xml,
          key === undefined ? undefined : { key, now: Date.now() }
        )
      ),
    []
  );
  const addLinks = useCallback(
    (links: L, xml?: string) => setHistory((h) => pushLinks(h, links, xml)),
    []
  );
  const setLinks = useCallback(
    (from: L, to: L) => setHistory((h) => replaceLinks(h, from, to)),
    []
  );
  const move = useCallback(
    (from: HistoryEntry<L>, to: HistoryEntry<L>) =>
      setHistory((h) => moveTo(h, from, to)),
    []
  );
  const undo = useCallback(
    () =>
      setHistory((h) => ({
        ...h,
        index: Math.max(h.index - 1, 0),
        last: undefined,
      })),
    []
  );
  const redo = useCallback(
    () =>
      setHistory((h) => ({
        ...h,
        index: Math.min(h.index + 1, h.entries.length - 1),
        last: undefined,
      })),
    []
  );
  const { entries, index } = history;

  return {
    entry: entries[index],
    previous: entries[index - 1] as HistoryEntry<L> | undefined,
    next: entries[index + 1] as HistoryEntry<L> | undefined,
    xml: entries[index].xml,
    canUndo: index > 0,
    canRedo: index < entries.length - 1,
    push,
    pushLinks: addLinks,
    replaceLinks: setLinks,
    moveTo: move,
    undo,
    redo,
  };
};
