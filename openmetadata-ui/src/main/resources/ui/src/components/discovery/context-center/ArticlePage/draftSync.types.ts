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

import { SaveContentDraft } from '../../../../generated/api/data/saveContentDraft';
import { ContentDraft } from '../../../../generated/type/contentDraft';

export type DraftSaveState =
  | 'saved'
  | 'saving'
  | 'offline'
  /** The server answered that it does not take the text: the article is gone, or closed to them. */
  | 'refused'
  /** The server answered, but not with a saved text. */
  | 'failed'
  | 'conflict';

/** Text kept on this device until the server has it, with the state it was typed on. */
export interface LocalText {
  content: string;
  base: string;
  revision?: string;
  /** When it was typed. */
  typedAt?: number;
}

/** Keeps unsent text on this device. */
export interface LocalTextStore {
  read: (entityId: string) => LocalText | undefined;
  /** Whether there was room for the text. */
  write: (entityId: string, text: LocalText) => boolean;
  remove: (entityId: string) => void;
}

export interface DraftServer {
  load: () => Promise<ContentDraft>;
  save: (request: SaveContentDraft) => Promise<ContentDraft>;
  /** Answers with what is left: no draft, or this one while it waits for an approval. */
  publish: (revision: string) => Promise<ContentDraft>;
  discard: () => Promise<void>;
  /** The text readers and agents get now. */
  loadPublished: () => Promise<string>;
}

export interface DraftSnapshot {
  saveState: DraftSaveState;
  /** Whether this browser has a copy of the text the server does not have yet. */
  isKeptOnDevice: boolean;
  /** Whether there is text that readers do not see yet. */
  hasDraft: boolean;
  savedAt?: number;
  /** When the draft was started; unset while there is none. */
  startedAt?: number;
  /** When text was typed that this visit brought back from the device; unset once dismissed. */
  recoveredFrom?: number;
  /** The other version of the text, while the person has to choose between two. */
  otherText?: string;
  /** Whether the other version changed again after the person was asked to choose. */
  hasOtherChanged?: boolean;
  /** Changes when the text was replaced from outside the editor, which then has to show it. */
  textVersion: number;
}
