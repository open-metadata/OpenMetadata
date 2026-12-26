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
import type { Transaction } from '@tiptap/pm/state';
import { AxiosError } from 'axios';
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
import { isTypedInput, TYPING_ID } from './reviewMarks';
import {
  getTypedChange,
  holdsComposedText,
  showTypedChange,
} from './suggestTyping';
import { hasCursorLeft, leaveOutSent, TypedChange } from './typedChange.utils';
import { isRefusedForGood } from './unsentSuggestions.utils';
import { AddReview } from './useArticleReviews';
import { useUnsentSuggestions } from './useUnsentSuggestions';

interface Sending {
  /** The change as it stands in the text now; unset once its words were deleted. */
  change?: TypedChange;
  request: CreateInlineReview;
  result: Promise<InlineReview | undefined>;
  hasFailed?: boolean;
  isRefused?: boolean;
}

const toRequest = (editor: Editor, change: TypedChange) => ({
  kind: Kind.Suggestion,
  anchor: createAnchor(editor.state.doc, change),
  replacement: change.replacement,
});

/**
 * The suggestion being typed. It is on this device from the first key and goes to the server when
 * the cursor leaves it. One that cannot be sent then waits with its own card, and typing starts
 * the next one.
 */
export const useTypedSuggestion = (
  articleId: string,
  editor: Editor | null,
  isSuggesting: boolean,
  add: AddReview,
  { device, keep, sendAll }: ReturnType<typeof useUnsentSuggestions>
) => {
  const currentUser = useApplicationStore((state) => state.currentUser);
  const userId = currentUser?.id ?? '';
  const [change, setChange] = useState<TypedChange>();
  const [startedAt, setStartedAt] = useState(0);
  const sendingRef = useRef<Sending>();
  const isSuggestingRef = useRef(isSuggesting);
  isSuggestingRef.current = isSuggesting;

  const discard = useCallback(() => {
    if (editor && !editor.isDestroyed) {
      showTypedChange(editor.view);
    }
  }, [editor]);

  const start = useCallback(
    (request: CreateInlineReview, change: TypedChange): Sending => {
      const sending: Sending = {
        change,
        request,
        result: Promise.resolve(undefined),
      };
      const send = async () => {
        try {
          const created = await add(request);
          device.remove(request);

          return created;
        } catch (error) {
          sending.hasFailed = true;
          sending.isRefused = isRefusedForGood(
            (error as AxiosError).response?.status
          );
          if (sending.isRefused) {
            device.remove(request);
          }
          showErrorToast(error as AxiosError);

          return undefined;
        }
      };
      device.finish(request);
      sending.result = send();

      return sending;
    },
    [add, device]
  );

  /** Gives one that failed its own card, where it waits to be sent again. */
  const wait = useCallback(
    ({ request, isRefused }: Sending) => {
      device.remove(request);
      keep(request, Boolean(isRefused));
    },
    [device, keep]
  );

  /** Takes a sent change out of the way, or lets one that failed wait once the cursor left it. */
  const settle = useCallback(
    (sending: Sending) => {
      if (!editor || editor.isDestroyed || sendingRef.current !== sending) {
        return;
      }
      const hasLeft =
        !isSuggestingRef.current ||
        !sending.change ||
        hasCursorLeft(sending.change, editor.state.selection);
      if (sending.hasFailed && !hasLeft) {
        return;
      }
      sendingRef.current = undefined;
      if (sending.hasFailed) {
        wait(sending);
      }
      discard();
      if (!sending.hasFailed) {
        sendAll();
      }
    },
    [discard, editor, sendAll, wait]
  );

  /** Sends what is being typed. Asking again while that runs gives the same result. */
  const finish = useCallback(async (): Promise<InlineReview | undefined> => {
    if (!editor || editor.isDestroyed) {
      return undefined;
    }
    const current = getTypedChange(editor.state);
    if (current && sendingRef.current?.change !== current) {
      sendingRef.current = start(toRequest(editor, current), current);
    }
    const sending = current && sendingRef.current;
    const created = await sending?.result;
    if (sending) {
      settle(sending);
    }

    return created;
  }, [editor, settle, start]);

  useEffect(() => {
    if (!editor || editor.isDestroyed) {
      return undefined;
    }
    let previous = getTypedChange(editor.state);
    const getOnItsWay = () => {
      const sending = sendingRef.current;
      const isShown = previous !== undefined && sending?.change === previous;

      return isShown && !sending?.hasFailed ? sending : undefined;
    };
    /**
     * Goes on beside a change that is on its way, which cannot be changed any more. Taking back
     * its words has to wait until it is there.
     */
    const goOnBeside = (sending: Sending, sent: TypedChange) => {
      const next = leaveOutSent(sent, getTypedChange(editor.state));
      if (next) {
        sendingRef.current = undefined;
        previous = undefined;
        void sending.result.then(() => sending.hasFailed && wait(sending));
      }
      showTypedChange(editor.view, next ?? sent);
    };
    const store = (current?: TypedChange) => {
      const sending = sendingRef.current;
      if (sending && sending.change === previous) {
        // Typing went on after a failed attempt, so what is there now replaces the one kept.
        device.remove(sending.request);
        sendingRef.current = undefined;
      }
      device.setTyping(current && toRequest(editor, current));
    };
    const follow = (current?: TypedChange) => {
      if (sendingRef.current?.change === previous && sendingRef.current) {
        sendingRef.current.change = current;
      }
    };
    const changeTo = (current: TypedChange | undefined, isTyped: boolean) => {
      if (isTyped) {
        store(current);
      } else {
        follow(current);
      }
      if (!previous) {
        setStartedAt(Date.now());
      }
      previous = current;
      setChange(current);
    };
    const update = ({ transaction }: { transaction: Transaction }) => {
      const current = getTypedChange(editor.state);
      const isTyped = isTypedInput(transaction);
      const onItsWay = isTyped ? getOnItsWay() : undefined;
      if (current !== previous && previous && onItsWay) {
        goOnBeside(onItsWay, previous);

        return;
      }
      if (current !== previous) {
        changeTo(current, isTyped);
      }
      const hasLeft =
        !holdsComposedText(editor) &&
        current !== undefined &&
        hasCursorLeft(current, editor.state.selection);
      if (hasLeft) {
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
  }, [device, editor, finish, wait]);

  useEffect(() => {
    if (!isSuggesting) {
      void finish();
    }
  }, [finish, isSuggesting]);

  useEffect(() => {
    /** What is on its way may still fail for the connection that was lost. */
    const sendAgain = async () => {
      const sending = sendingRef.current;
      await sending?.result;
      if (!sending?.hasFailed || sending.isRefused) {
        return;
      }
      if (sendingRef.current === sending) {
        // The cursor is still at it, so it is not among those that wait.
        device.remove(sending.request);
        sendingRef.current = undefined;
        void finish();
      } else {
        sendAll();
      }
    };
    window.addEventListener('online', sendAgain);

    return () => window.removeEventListener('online', sendAgain);
  }, [device, finish, sendAll]);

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
