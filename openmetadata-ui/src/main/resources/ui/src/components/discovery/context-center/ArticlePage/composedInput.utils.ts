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
import type { Node } from '@tiptap/pm/model';
import { TextRange } from './reviewAnchor.utils';

/** The text and the selection from before an input method started to write in it. */
export interface BeforeComposing {
  doc: Node;
  selection: TextRange;
}

export interface ComposedText {
  /** The words it takes the place of, in the text from before. */
  replaced: TextRange;
  /** Where it ends in the text as it is now; it starts where the replaced words do. */
  end: number;
  text: string;
}

/**
 * What an input method wrote: several keys for one letter, such as an accent or a Japanese word.
 * It starts at the cursor, or before it when the method changed a word that was already there.
 */
export const findComposedText = (
  { doc, selection }: BeforeComposing,
  now: Node
): ComposedText | undefined => {
  const start = doc.content.findDiffStart(now.content);
  const end = doc.content.findDiffEnd(now.content);
  if (start === null || !end) {
    return undefined;
  }
  const from = Math.min(start, selection.from);
  // Repeated letters can make the difference end before the place where it was written.
  const missed = Math.max(0, selection.to - end.a, from - end.a, from - end.b);

  return {
    replaced: { from, to: end.a + missed },
    end: end.b + missed,
    text: now.textBetween(from, end.b + missed),
  };
};
