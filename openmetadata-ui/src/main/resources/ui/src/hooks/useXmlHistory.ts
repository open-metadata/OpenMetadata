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

export const MAX_XML_HISTORY_ENTRIES = 50;
export const MAX_XML_HISTORY_BYTES = 20 * 1024 * 1024;

export interface XmlHistory {
  entries: readonly string[];
  index: number;
}

const sizeOf = (entries: readonly string[]) =>
  entries.reduce((total, xml) => total + new Blob([xml]).size, 0);

/** Appends after the current entry, dropping the redo tail, then the oldest entries past either bound. */
export const pushXml = (history: XmlHistory, xml: string): XmlHistory => {
  const entries = [...history.entries.slice(0, history.index + 1), xml];
  while (
    entries.length > 1 &&
    (entries.length > MAX_XML_HISTORY_ENTRIES ||
      sizeOf(entries) > MAX_XML_HISTORY_BYTES)
  ) {
    entries.shift();
  }

  return { entries, index: entries.length - 1 };
};

/** Undo and redo over serialized XML, bounded by entry count and total size. */
export const useXmlHistory = (initial: string) => {
  const [history, setHistory] = useState<XmlHistory>({
    entries: [initial],
    index: 0,
  });

  const push = useCallback(
    (xml: string) => setHistory((h) => pushXml(h, xml)),
    []
  );
  const undo = useCallback(
    () => setHistory((h) => ({ ...h, index: Math.max(h.index - 1, 0) })),
    []
  );
  const redo = useCallback(
    () =>
      setHistory((h) => ({
        ...h,
        index: Math.min(h.index + 1, h.entries.length - 1),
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
