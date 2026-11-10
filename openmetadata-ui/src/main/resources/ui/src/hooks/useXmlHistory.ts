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

export interface XmlHistory {
  /** each document as it is sent: a string goes out as UTF-8, so that is what it declares */
  entries: readonly string[];
  /** UTF-8 size of each entry */
  sizes: readonly number[];
  index: number;
  /** the edit that produced the current entry, when it can absorb the next one */
  last?: { key: string; at: number };
}

const byteSize = (xml: string) => new Blob([xml]).size;

export const startHistory = (xml: string): XmlHistory => {
  const held = declareUtf8(xml);

  return { entries: [held], sizes: [byteSize(held)], index: 0 };
};

/**
 * Appends after the current entry, dropping the redo tail, then the oldest
 * entries past either bound. A `key` equal to the previous push's, within the
 * coalescing window, replaces the current entry instead, so the keystrokes of
 * one field undo together.
 */
export const pushXml = (
  history: XmlHistory,
  xml: string,
  edit?: { key: string; now: number }
): XmlHistory => {
  const { last, index } = history;
  const coalesces =
    edit !== undefined &&
    last?.key === edit.key &&
    edit.now - last.at < XML_COALESCE_WINDOW_MS;
  const keep = coalesces ? index : index + 1;
  const held = declareUtf8(xml);
  const entries = [...history.entries.slice(0, keep), held];
  const sizes = [...history.sizes.slice(0, keep), byteSize(held)];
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

/** Undo and redo over serialized XML, bounded by step count and total size. */
export const useXmlHistory = (initial: string) => {
  const [history, setHistory] = useState<XmlHistory>(() =>
    startHistory(initial)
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

  return {
    xml: history.entries[history.index],
    canUndo: history.index > 0,
    canRedo: history.index < history.entries.length - 1,
    push,
    undo,
    redo,
  };
};
