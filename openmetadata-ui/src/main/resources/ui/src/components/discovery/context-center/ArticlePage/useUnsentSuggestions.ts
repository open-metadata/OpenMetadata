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
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { CreateInlineReview } from '../../../../generated/api/feed/createInlineReview';
import {
  InlineReview,
  Status,
} from '../../../../generated/entity/feed/inlineReview';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { createAnchor } from './reviewAnchor.utils';
import { reviewMarksKey } from './reviewMarks';
import {
  createUnsentId,
  createUnsentSuggestions,
  isRefusedForGood,
} from './unsentSuggestions.utils';
import { AddReview } from './useArticleReviews';

interface Waiting {
  id: string;
  request: CreateInlineReview;
  createdAt: number;
  /** The server does not take it, so it is not sent again by itself. */
  isRefused?: boolean;
}

/**
 * Finished suggestions the server does not have yet. Each keeps its place and its card like any
 * other, and is sent again when the connection is back.
 */
export const useUnsentSuggestions = (
  articleId: string,
  editor: Editor | null,
  add: AddReview
) => {
  const currentUser = useApplicationStore((state) => state.currentUser);
  const userId = currentUser?.id ?? '';
  const [waiting, setWaiting] = useState<Waiting[]>([]);
  const waitingRef = useRef<Waiting[]>([]);
  const countRef = useRef(0);
  const sendingRef = useRef(
    new Map<string, Promise<InlineReview | undefined>>()
  );
  const device = useMemo(
    () => createUnsentSuggestions(userId, articleId),
    [articleId, userId]
  );

  const update = useCallback((next: Waiting[]) => {
    waitingRef.current = next;
    setWaiting(next);
  }, []);

  const toWaiting = useCallback(
    (request: CreateInlineReview): Waiting => ({
      id: createUnsentId(countRef.current++),
      request,
      createdAt: Date.now(),
    }),
    []
  );

  const drop = useCallback(
    (id: string) => {
      const dropped = waitingRef.current.find((item) => item.id === id);
      if (dropped) {
        device.remove(dropped.request);
        update(waitingRef.current.filter((item) => item !== dropped));
      }
    },
    [device, update]
  );

  const post = useCallback(
    async ({ id, request }: Waiting, isBackground: boolean) => {
      const range =
        editor && reviewMarksKey.getState(editor.state)?.ranges.get(id);
      try {
        const created = await add(
          // The text may have changed around it since it was written.
          range
            ? { ...request, anchor: createAnchor(editor.state.doc, range) }
            : request,
          { isBackground }
        );
        drop(id);

        return created;
      } catch (error) {
        const isRefused = isRefusedForGood(
          (error as AxiosError).response?.status
        );
        if (isRefused) {
          device.remove(request);
          update(
            waitingRef.current.map((item) =>
              item.id === id ? { ...item, isRefused } : item
            )
          );
        }
        if (isRefused || !isBackground) {
          showErrorToast(error as AxiosError);
        }

        return undefined;
      } finally {
        sendingRef.current.delete(id);
      }
    },
    [add, device, drop, editor, update]
  );

  /** Sends one of them. Asking again while that runs gives the same result. */
  const send = useCallback(
    async (id: string, isBackground = false) => {
      const item = waitingRef.current.find((other) => other.id === id);
      const running = sendingRef.current.get(id);
      if (!item || running) {
        return running;
      }
      const result = post(item, isBackground);
      sendingRef.current.set(id, result);

      return result;
    },
    [post]
  );

  const sendAll = useCallback(
    () =>
      waitingRef.current
        .filter(({ isRefused }) => !isRefused)
        .forEach(({ id }) => void send(id, true)),
    [send]
  );

  /** Takes over a suggestion that could not be sent. */
  const keep = useCallback(
    (request: CreateInlineReview, isRefused: boolean) => {
      if (!isRefused) {
        device.finish(request);
      }
      update([...waitingRef.current, { ...toWaiting(request), isRefused }]);
    },
    [device, toWaiting, update]
  );

  const isLoadedRef = useRef(false);
  useEffect(() => {
    if (editor && !isLoadedRef.current) {
      isLoadedRef.current = true;
      device.finishWriting();
      update(device.getFinished().map(toWaiting));
      sendAll();
    }
  }, [device, editor, sendAll, toWaiting, update]);

  useEffect(() => {
    /** What is on its way may still fail for the connection that was lost. */
    const sendAgain = async () => {
      const running = [...sendingRef.current.values()];
      sendAll();
      if (running.length > 0) {
        await Promise.all(running);
        sendAll();
      }
    };
    window.addEventListener('online', sendAgain);

    return () => window.removeEventListener('online', sendAgain);
  }, [sendAll]);

  const reviews = useMemo<InlineReview[]>(
    () =>
      waiting.map(({ id, request, createdAt }) => ({
        ...request,
        id,
        entityId: articleId,
        status: Status.Open,
        author: {
          id: userId,
          type: 'user',
          name: currentUser?.name,
          displayName: currentUser?.displayName,
        },
        createdAt,
      })),
    [articleId, currentUser, userId, waiting]
  );

  return { reviews, device, keep, send, sendAll, drop };
};
