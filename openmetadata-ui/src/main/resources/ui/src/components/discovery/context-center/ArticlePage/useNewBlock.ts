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
  Anchor,
  InlineReview,
  Kind,
  ReplacementType,
  Status,
} from '../../../../generated/entity/feed/inlineReview';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { createAnchor } from './reviewAnchor.utils';
import { NEW_BLOCK_ID } from './suggestedBlocks.utils';
import { createUnsentSuggestions } from './unsentSuggestions.utils';

/**
 * The block being written as a suggestion. It is on this device from the first key and goes to the
 * server when the person suggests it or leaves Suggesting.
 */
export const useNewBlock = (
  articleId: string,
  editor: Editor | null,
  isSuggesting: boolean,
  add: (request: CreateInlineReview) => Promise<InlineReview>
) => {
  const userId = useApplicationStore((state) => state.currentUser?.id ?? '');
  const [block, setBlock] = useState<{ anchor: Anchor }>();
  const [isSending, setIsSending] = useState(false);
  const writtenRef = useRef('');
  /** What was typed since the block was asked for, until its own editor has the cursor. */
  const earlyRef = useRef<string>();
  const sendingRef = useRef<Promise<boolean>>();
  const unsent = useMemo(
    () => createUnsentSuggestions(userId, articleId),
    [articleId, userId]
  );

  const close = useCallback(() => {
    writtenRef.current = '';
    unsent.setBlock();
    setBlock(undefined);
  }, [unsent]);

  const toRequest = useCallback(
    (anchor: Anchor): CreateInlineReview => ({
      kind: Kind.Suggestion,
      anchor,
      replacement: writtenRef.current,
      replacementType: ReplacementType.Blocks,
    }),
    []
  );

  const change = useCallback(
    (written: string) => {
      writtenRef.current = written;
      unsent.setBlock(written && block ? toRequest(block.anchor) : undefined);
    },
    [block, toRequest, unsent]
  );

  const send = useCallback(
    async (request: CreateInlineReview) => {
      let isSent = false;
      setIsSending(true);
      try {
        await add(request);
        close();
        isSent = true;
      } catch (error) {
        // It stays open and on this device, to be suggested again.
        showErrorToast(error as AxiosError);
      } finally {
        sendingRef.current = undefined;
        setIsSending(false);
      }

      return isSent;
    },
    [add, close]
  );

  /** Suggests what was written, if anything was. False when it could not be sent. */
  const submit = useCallback(async (): Promise<boolean> => {
    if (!block || !writtenRef.current) {
      close();

      return true;
    }
    sendingRef.current ??= send(toRequest(block.anchor));

    return sendingRef.current;
  }, [block, close, send, toRequest]);

  const start = useCallback(
    async (position: number, typed = '') => {
      earlyRef.current = typed;
      if (editor && (await submit())) {
        const place = { from: position, to: position };
        setBlock({ anchor: createAnchor(editor.state.doc, place) });
      } else {
        earlyRef.current = undefined;
      }
    },
    [editor, submit]
  );

  const isOpening = useCallback(() => earlyRef.current !== undefined, []);

  const typeEarly = useCallback((text: string) => {
    earlyRef.current = `${earlyRef.current ?? ''}${text}`;
  }, []);

  /** Hands over what was typed early, once. */
  const takeEarly = useCallback((): string => {
    const early = earlyRef.current ?? '';
    earlyRef.current = undefined;

    return early;
  }, []);

  const cancel = useCallback(() => {
    earlyRef.current = undefined;
    close();
    editor?.commands.focus();
  }, [close, editor]);

  const wasSuggestingRef = useRef(isSuggesting);
  useEffect(() => {
    if (wasSuggestingRef.current && !isSuggesting) {
      earlyRef.current = undefined;
      void submit();
    }
    wasSuggestingRef.current = isSuggesting;
  }, [isSuggesting, submit]);

  /** Stands in the text like a suggestion, so that it keeps its place as one does. */
  const review = useMemo<InlineReview | undefined>(
    () =>
      block && {
        id: NEW_BLOCK_ID,
        entityId: articleId,
        kind: Kind.Suggestion,
        status: Status.Open,
        anchor: block.anchor,
        author: { id: userId, type: 'user' },
        createdAt: 0,
        replacementType: ReplacementType.Blocks,
      },
    [articleId, block, userId]
  );

  return {
    review,
    isSending,
    start,
    isOpening,
    typeEarly,
    takeEarly,
    change,
    submit,
    cancel,
  };
};
