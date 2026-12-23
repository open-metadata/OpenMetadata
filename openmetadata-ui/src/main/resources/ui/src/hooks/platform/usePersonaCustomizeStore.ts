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

import { create } from 'zustand';
import { Document } from '../../generated/entity/docStore/document';
import { Persona } from '../../generated/entity/teams/persona';
import {
  hasSameLayoutData,
  rebasePersonaDocument,
} from '../../utils/CustomizePage/PersonaPage.utils';

interface PersonaCustomizeState {
  persona?: Persona;
  savedDocument?: Document;
  /** What the sidebar, Home and details editors all write to and render from. */
  draftDocument?: Document;
  /** Changes when the draft is replaced from outside, so open editors reload it. */
  revision: number;
  /** Without it the mode only previews, whatever the URL says. */
  canEdit: boolean;
}

interface PersonaCustomizeStore extends PersonaCustomizeState {
  /**
   * Opens a persona. Unsaved edits to the same persona are resumed on top of
   * what is stored now, so leaving through Back or a link does not lose them,
   * nor does saving them undo what someone else saved since.
   */
  start: (persona: Persona, document: Document, canEdit: boolean) => void;
  updateDraft: (update: (draft: Document) => Document) => void;
  /** Replaces the draft and reloads the open editors. */
  replaceDraft: (update: (draft: Document) => Document) => void;
  discard: () => void;
  /**
   * `document` is what is stored after saving `sentDraft`. Edits made during the
   * save stay in the draft. `hasOthersChanges` says that it also holds what
   * someone else saved, which the open editors then have to load.
   */
  markSaved: (
    document: Document,
    sentDraft: Document,
    hasOthersChanges?: boolean
  ) => void;
  stop: () => void;
}

const INITIAL_STATE: PersonaCustomizeState = {
  persona: undefined,
  savedDocument: undefined,
  draftDocument: undefined,
  revision: 0,
  canEdit: false,
};

export const selectIsDirty = ({
  savedDocument,
  draftDocument,
}: PersonaCustomizeState) => !hasSameLayoutData(savedDocument, draftDocument);

/** The store keeps the last persona until the next one loads. */
export const selectIsReady =
  (personaFqn?: string) =>
  ({ persona, draftDocument }: PersonaCustomizeState) =>
    Boolean(draftDocument) && persona?.fullyQualifiedName === personaFqn;

export const usePersonaCustomizeStore = create<PersonaCustomizeStore>()(
  (set) => ({
    ...INITIAL_STATE,
    start: (persona, document, canEdit) =>
      set(({ savedDocument, draftDocument, revision, ...state }) => {
        const hasEdits =
          state.persona?.id === persona.id &&
          savedDocument &&
          draftDocument &&
          !hasSameLayoutData(savedDocument, draftDocument);

        return {
          persona,
          canEdit,
          savedDocument: document,
          draftDocument: hasEdits
            ? rebasePersonaDocument(savedDocument, draftDocument, document)
            : document,
          revision: revision + 1,
        };
      }),
    updateDraft: (update) =>
      set(({ draftDocument }) =>
        draftDocument ? { draftDocument: update(draftDocument) } : {}
      ),
    replaceDraft: (update) =>
      set(({ draftDocument, revision }) =>
        draftDocument
          ? { draftDocument: update(draftDocument), revision: revision + 1 }
          : {}
      ),
    discard: () =>
      set(({ savedDocument, revision }) => ({
        draftDocument: savedDocument,
        revision: revision + 1,
      })),
    markSaved: (document, sentDraft, hasOthersChanges = false) =>
      set(({ savedDocument, draftDocument, revision }) => {
        // Another persona was opened, or the mode closed, during the save.
        if (
          !savedDocument ||
          !draftDocument ||
          savedDocument.fullyQualifiedName !== document.fullyQualifiedName
        ) {
          return {};
        }

        return {
          savedDocument: document,
          draftDocument:
            draftDocument === sentDraft
              ? document
              : rebasePersonaDocument(sentDraft, draftDocument, document),
          revision: hasOthersChanges ? revision + 1 : revision,
        };
      }),
    stop: () => set(INITIAL_STATE),
  })
);
