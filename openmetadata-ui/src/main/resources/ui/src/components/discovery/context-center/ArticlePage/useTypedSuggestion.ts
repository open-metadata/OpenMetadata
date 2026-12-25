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

import type { Editor } from '@tiptap/core';
import { AxiosError } from 'axios';
import { isEqual } from 'lodash';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { CreateInlineReview } from '../../../../generated/api/feed/createInlineReview';
import {
  InlineReview,
  Kind,
  Status,
} from '../../../../generated/entity/feed/inlineReview';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { createAnchor } from './reviewAnchor.utils';
import { TYPING_ID } from './reviewMarks';
import { getTypedChange, showTypedChange } from './suggestTyping';
import { hasCursorLeft, TypedChange } from './typedChange.utils';
import { createUnsentSuggestions } from './unsentSuggestions.utils';

interface Sending {
  change: TypedChange;
  request: CreateInlineReview;
  result: Promise<InlineReview | undefined>;
}

const toRequest = (editor: Editor, change: TypedChange) => ({
  kind: Kind.Suggestion,
  anchor: createAnchor(editor.state.doc, change),
  replacement: change.replacement,
});

/**
 * The suggestion being typed. It is on this device from the first key and goes to the server when
 * the cursor leaves it. While the server cannot be reached it stays on screen and is sent later.
 */
export const useTypedSuggestion = (
  articleId: string,
  editor: Editor | null,
  isSuggesting: boolean,
  add: (request: CreateInlineReview) => Promise<InlineReview>
) => {
  const currentUser = useApplicationStore((state) => state.currentUser);
  const userId = currentUser?.id ?? '';
  const [change, setChange] = useState<TypedChange>();
  const [startedAt, setStartedAt] = useState(0);
  const sendingRef = useRef<Sending>();
  const unsent = useMemo(
    () => createUnsentSuggestions(userId, articleId),
    [articleId, userId]
  );

  const discard = useCallback(() => {
    if (editor && !editor.isDestroyed) {
      showTypedChange(editor.view);
    }
  }, [editor]);

  const send = useCallback(
    async (request: CreateInlineReview) => {
      try {
        const created = await add(request);
        unsent.remove(request);

        return created;
      } catch (error) {
        if ((error as AxiosError).response) {
          unsent.remove(request);
        }
        showErrorToast(error as AxiosError);

        return undefined;
      }
    },
    [add, unsent]
  );

  /** Sends what is being typed. Asking again while that runs gives the same result. */
  const finish = useCallback(async (): Promise<InlineReview | undefined> => {
    if (!editor || editor.isDestroyed) {
      return undefined;
    }
    const current = getTypedChange(editor.state);
    if (!current) {
      return undefined;
    }
    if (sendingRef.current?.change !== current) {
      const request = toRequest(editor, current);
      unsent.finish(request);
      sendingRef.current = { change: current, request, result: send(request) };
    }
    const created = await sendingRef.current.result;
    if (created && getTypedChange(editor.state) === current) {
      discard();
    }

    return created;
  }, [discard, editor, send, unsent]);

  useEffect(() => {
    if (!editor || editor.isDestroyed) {
      return undefined;
    }
    let previous = getTypedChange(editor.state);
    const store = (current?: TypedChange) => {
      const sending = sendingRef.current;
      if (sending && sending.change === previous && current) {
        // Typing went on after a failed attempt, so the longer text replaces the one kept.
        unsent.remove(sending.request);
      }
      unsent.setTyping(current && toRequest(editor, current));
    };
    const update = () => {
      const current = getTypedChange(editor.state);
      if (current !== previous) {
        store(current);
        if (!previous) {
          setStartedAt(Date.now());
        }
        previous = current;
        setChange(current);
      }
      if (current && hasCursorLeft(current, editor.state.selection)) {
        void finish();
      }
    };
    const leave = () => void finish();
    editor.on('transaction', update);
    editor.on('blur', leave);

    return () => {
      editor.off('transaction', update);
      editor.off('blur', leave);
    };
  }, [editor, finish, unsent]);

  useEffect(() => {
    if (!isSuggesting) {
      void finish();
    }
  }, [finish, isSuggesting]);

  useEffect(() => {
    const sendFinished = () =>
      unsent.getFinished().forEach(async (request) => {
        const created = await send(request);
        if (
          created &&
          isEqual(sendingRef.current?.request, request) &&
          editor &&
          getTypedChange(editor.state) === sendingRef.current?.change
        ) {
          discard();
        }
      });
    unsent.finishWriting();
    sendFinished();
    window.addEventListener('online', sendFinished);

    return () => window.removeEventListener('online', sendFinished);
  }, [discard, editor, send, unsent]);

  const review = useMemo<InlineReview | undefined>(
    () =>
      change && editor
        ? {
            ...toRequest(editor, change),
            id: TYPING_ID,
            entityId: articleId,
            status: Status.Open,
            author: {
              id: userId,
              type: 'user',
              name: currentUser?.name,
              displayName: currentUser?.displayName,
            },
            createdAt: startedAt,
          }
        : undefined,
    [articleId, change, currentUser, editor, startedAt, userId]
  );

  return { change, review, finish, discard };
};
