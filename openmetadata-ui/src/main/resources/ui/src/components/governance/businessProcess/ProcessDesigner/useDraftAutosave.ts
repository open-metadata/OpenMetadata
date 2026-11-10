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
import { BusinessProcessDraft } from '../../../../generated/api/data/businessProcessDraft';
import {
  putBusinessProcessDraft,
  putBusinessProcessDraftOnExit,
} from '../../../../rest/businessProcessAPI';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { PRECONDITION_STATUSES } from '../BusinessProcessDiagram/BusinessProcessDiagram.constants';

export const AUTOSAVE_DELAY_MS = 1000;

export type DraftState = Pick<
  BusinessProcessDraft,
  'draft' | 'issues' | 'publicationStatus'
>;

interface Options {
  id: string;
  /** the document as it is in the editor */
  xml: string;
  /** the document the editor opened with, which the server already has */
  initialXml: string;
  /** absent until the first save of a process that has no draft yet */
  initial?: DraftState;
  enabled: boolean;
  /** the server has a newer draft than the one this editor started from */
  onConflict: () => void;
}

/**
 * Saves the editor's document as the draft one second after the last edit, when the page is left
 * and when the tab closes. Saves run one after another, each sending the hash the previous one returned.
 */
export const useDraftAutosave = ({
  id,
  xml,
  initialXml,
  initial,
  enabled,
  onConflict,
}: Options) => {
  const [saved, setSaved] = useState({ xml: initialXml, state: initial });
  const [isSaving, setIsSaving] = useState(false);
  const sha256 = useRef(initial?.draft.sha256);
  const savedXml = useRef(initialXml);
  const latestXml = useRef(xml);
  latestXml.current = xml;
  const conflict = useRef(onConflict);
  conflict.current = onConflict;
  const draftRef = useRef(initial);
  const queue = useRef<Promise<boolean>>(Promise.resolve(true));

  const write = useCallback(
    async (body: string): Promise<boolean> => {
      if (body === savedXml.current) {
        return true;
      }
      setIsSaving(true);
      try {
        const { draft, issues, publicationStatus } =
          await putBusinessProcessDraft(id, body, sha256.current);
        sha256.current = draft.sha256;
        savedXml.current = body;
        draftRef.current = { draft, issues, publicationStatus };
        setSaved({ xml: body, state: draftRef.current });

        return true;
      } catch (error) {
        if (
          PRECONDITION_STATUSES.includes(
            (error as AxiosError).response?.status ?? 0
          )
        ) {
          conflict.current();
        } else {
          showErrorToast(error as AxiosError);
        }

        return false;
      } finally {
        setIsSaving(false);
      }
    },
    [id]
  );

  /** Saves `body`, or the editor's current document, after any save already running. */
  const saveNow = useCallback(
    (body?: string) => {
      queue.current = queue.current.then(() =>
        write(body ?? latestXml.current)
      );

      return queue.current;
    },
    [write]
  );

  /** Takes the server's word for the draft, as after a publish changed its status. */
  const adopt = useCallback((state: DraftState) => {
    sha256.current = state.draft.sha256;
    draftRef.current = state;
    setSaved((current) => ({ ...current, state }));
  }, []);

  useEffect(() => {
    if (!enabled || xml === savedXml.current) {
      return undefined;
    }
    const timer = setTimeout(() => void saveNow(), AUTOSAVE_DELAY_MS);

    return () => clearTimeout(timer);
  }, [enabled, xml, saveNow]);

  useEffect(() => {
    if (!enabled) {
      return undefined;
    }
    const saveOnExit = () => {
      if (latestXml.current !== savedXml.current) {
        void putBusinessProcessDraftOnExit(
          id,
          latestXml.current,
          sha256.current
        );
      }
    };
    window.addEventListener('pagehide', saveOnExit);

    return () => {
      window.removeEventListener('pagehide', saveOnExit);
      void saveNow();
    };
  }, [enabled, id, saveNow]);

  return {
    adopt,
    draft: saved.state,
    draftRef,
    isDirty: xml !== saved.xml,
    isSaving,
    saveNow,
  };
};
