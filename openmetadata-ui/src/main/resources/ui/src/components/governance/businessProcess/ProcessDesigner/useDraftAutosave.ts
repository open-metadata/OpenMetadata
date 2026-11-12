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

import { AxiosError } from 'axios';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { BusinessProcessDraft } from '../../../../generated/api/data/businessProcessDraft';
import {
  putBusinessProcessDraft,
  putBusinessProcessDraftOnExit,
} from '../../../../rest/businessProcessAPI';
import { getOidcToken } from '../../../../utils/SwTokenStorageUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { PRECONDITION_STATUSES } from '../BusinessProcessDiagram/BusinessProcessDiagram.constants';

export const AUTOSAVE_DELAY_MS = 1000;
// longer than a normal save of a large document, short enough that a save that hangs never hides the list
const CLOSING_SAVE_WAIT_MS = 3000;

let closingSave: Promise<unknown> = Promise.resolve();

/**
 * Settles once the save a designer queued as it closed has, so a list read afterwards sorts that
 * edit first (AC-1.2), or once that save has had its wait since the designer closed.
 */
export const afterClosingSave = () => closingSave;

export type DraftState = Pick<
  BusinessProcessDraft,
  'draft' | 'issues' | 'publicationStatus'
>;

/** An edit the editor shows but has not applied. */
export interface UnappliedEdit {
  /** the document leaving stores, when the edit is one that can be stored */
  xml?: string;
  /** the message that says why leaving did not store it, when it cannot be */
  lost?: string;
}

interface Options {
  id: string;
  /** the document as the editor rendered it last, whose change starts the autosave */
  xml: string;
  /**
   * the document as the editor holds it when a save runs, which is what a save stores; it can be
   * ahead of `xml` while a change the editor made has not rendered yet. Without it, `xml`.
   */
  current?: () => string;
  /** the document the editor opened with, which the server already has */
  initialXml: string;
  /** absent until the first save of a process that has no draft yet */
  initial?: DraftState;
  enabled: boolean;
  /** saves only on request: no autosave, and no save when the page is left */
  isHeld?: boolean;
  /** the server has a newer draft than the one this editor started from */
  onConflict: () => void;
  /** read when the editor closes: leaving stores its `xml` in place of `current`, and the tab asks first */
  unapplied?: () => UnappliedEdit | undefined;
}

/**
 * Saves the editor's document as the draft one second after the last edit, when the page is left
 * and when the tab closes. Saves run one after another, each sending the hash the previous one returned.
 */
export const useDraftAutosave = ({
  id,
  xml,
  current,
  initialXml,
  initial,
  enabled: canSave,
  isHeld,
  onConflict,
  unapplied,
}: Options) => {
  const enabled = canSave && !isHeld;
  const { t } = useTranslation();
  const [saved, setSaved] = useState({ xml: initialXml, state: initial });
  const [isSaving, setIsSaving] = useState(false);
  const sha256 = useRef(initial?.draft.sha256);
  const savedXml = useRef(initialXml);
  const latestXml = useRef(xml);
  latestXml.current = xml;
  const reader = useRef(current);
  reader.current = current;
  /** the document a save stores, read as the save runs */
  const currentXml = useCallback(
    () => reader.current?.() ?? latestXml.current,
    []
  );
  const conflict = useRef(onConflict);
  conflict.current = onConflict;
  const pending = useRef(unapplied);
  pending.current = unapplied;
  /** what leaving the page stores: the editor's document, or an edit it shows unapplied */
  const leavingXml = useCallback(
    () => pending.current?.()?.xml ?? currentXml(),
    [currentXml]
  );
  const draftRef = useRef(initial);
  const queue = useRef<Promise<boolean>>(Promise.resolve(true));
  const inFlight = useRef(0);
  // a save met a newer draft: any later save of this document would overwrite it, so none is sent
  const conflicted = useRef(false);
  // the user chose to open the server's draft, so the edits left behind are no news
  const isAbandoned = useRef(false);
  const abandon = useCallback(() => {
    isAbandoned.current = true;
  }, []);
  // the server's draft is known to equal a document only with no save on the wire
  const isUnsaved = useCallback(
    (body: string) => inFlight.current > 0 || body !== savedXml.current,
    []
  );
  // the exit save cannot await the async token read, so the latest token is held here
  const token = useRef('');
  const refreshToken = useCallback(async () => {
    token.current = await getOidcToken();
  }, []);

  /** `isLeaving`: the editor is gone, so a conflict dialog would never show */
  const write = useCallback(
    async (body: string, isLeaving = false): Promise<boolean> => {
      if (conflicted.current) {
        // an explicit save asks again for the choice the user closed; the editor leaving can only say what was lost
        if (!isLeaving) {
          conflict.current();
        } else if (!isAbandoned.current && body !== savedXml.current) {
          showErrorToast(t('message.business-process-not-saved-on-leave'));
        }

        return false;
      }
      if (body === savedXml.current) {
        return true;
      }
      setIsSaving(true);
      inFlight.current += 1;
      try {
        await refreshToken();
        const { draft, issues, publicationStatus } =
          await putBusinessProcessDraft(id, body, sha256.current);
        sha256.current = draft.sha256;
        savedXml.current = body;
        draftRef.current = { draft, issues, publicationStatus };
        setSaved({ xml: body, state: draftRef.current });

        return true;
      } catch (error) {
        const isConflict = PRECONDITION_STATUSES.includes(
          (error as AxiosError).response?.status ?? 0
        );
        conflicted.current ||= isConflict;
        if (isConflict && isLeaving) {
          showErrorToast(t('message.business-process-not-saved-on-leave'));
        } else if (isConflict) {
          conflict.current();
        } else {
          showErrorToast(error as AxiosError);
        }

        return false;
      } finally {
        inFlight.current -= 1;
        setIsSaving(false);
      }
    },
    [id, refreshToken, t]
  );

  /** a save met a newer draft, so nothing this editor holds may be stored over it */
  const isConflicted = useCallback(() => conflicted.current, []);

  /** Another request met a newer draft, which no later save may overwrite either. */
  const meetConflict = useCallback(() => {
    conflicted.current = true;
    conflict.current();
  }, []);

  /**
   * Saves `body`, or the editor's current document, after any save already running and, once it is
   * stored, runs `next` before any later save or a publish waiting on the queue starts, so nothing
   * replaces `body` meanwhile. Resolves to what `next` returned, or undefined when the save failed.
   */
  const saveThen = useCallback(
    <T>(
      body: string | undefined,
      next: () => Promise<T>
    ): Promise<T | undefined> => {
      const run = queue.current.then(async () =>
        (await write(body ?? currentXml())) ? next() : undefined
      );
      queue.current = run.then(
        (result) => result !== undefined,
        () => false
      );

      return run;
    },
    [currentXml, write]
  );

  /** Saves the editor's document as it is once any save already running is done. */
  const saveNow = useCallback(() => {
    queue.current = queue.current.then(() => write(currentXml()));

    return queue.current;
  }, [currentXml, write]);

  /** Takes the server's word for the draft, as after a publish changed its status. */
  const adopt = useCallback((state: DraftState) => {
    sha256.current = state.draft.sha256;
    draftRef.current = state;
    setSaved((current) => ({ ...current, state }));
  }, []);

  // runs again when a save answers, so an edit back to the document before that save is saved too
  useEffect(() => {
    if (!enabled || xml === saved.xml || conflicted.current) {
      return undefined;
    }
    const timer = setTimeout(() => void saveNow(), AUTOSAVE_DELAY_MS);

    return () => clearTimeout(timer);
  }, [enabled, xml, saved.xml, saveNow]);

  useEffect(() => {
    if (!enabled) {
      return undefined;
    }
    void refreshToken();
    const saveOnExit = () => {
      const body = leavingXml();
      if (isUnsaved(body) && !conflicted.current) {
        void putBusinessProcessDraftOnExit(
          id,
          body,
          sha256.current,
          token.current
        );
      }
    };
    // keepalive bodies are capped near 64 KB, so a large document may not survive; ask before leaving
    const confirmLeave = (event: BeforeUnloadEvent) => {
      if (isUnsaved(currentXml()) || pending.current?.()) {
        event.preventDefault();
        event.returnValue = '';
      }
    };
    window.addEventListener('pagehide', saveOnExit);
    window.addEventListener('beforeunload', confirmLeave);

    return () => {
      window.removeEventListener('pagehide', saveOnExit);
      window.removeEventListener('beforeunload', confirmLeave);
      // read when its turn comes, so a change still in flight as the editor closes is what it stores
      queue.current = queue.current.then(() => {
        const lost = pending.current?.()?.lost;
        if (lost && !isAbandoned.current) {
          showErrorToast(t(lost));
        }

        return write(leavingXml(), true);
      });
      // the wait counts from the close, so a save that never answers holds back only the reads right after it
      closingSave = Promise.race([
        queue.current,
        new Promise((resolve) => setTimeout(resolve, CLOSING_SAVE_WAIT_MS)),
      ]);
    };
  }, [currentXml, enabled, id, isUnsaved, leavingXml, refreshToken, t, write]);

  return {
    abandon,
    adopt,
    draft: saved.state,
    draftRef,
    isConflicted,
    isDirty: xml !== saved.xml,
    isSaving,
    meetConflict,
    saveNow,
    saveThen,
  };
};
