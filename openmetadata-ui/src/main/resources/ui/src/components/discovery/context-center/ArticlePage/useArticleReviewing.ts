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
import { useCallback, useEffect, useMemo } from 'react';
import { Kind, Status } from '../../../../generated/entity/feed/inlineReview';
import { ArticleMode } from './ArticlePage.types';
import { DraftSync } from './draftSync.utils';
import { getMovedReviews, TYPING_ID } from './reviewMarks';
import { addsBlocks } from './suggestedBlocks.utils';
import { useArticleReviews } from './useArticleReviews';
import { useBlockHosts } from './useBlockHosts';
import { useNewBlock } from './useNewBlock';
import { useReviewComposer } from './useReviewComposer';
import { useTypedSuggestion } from './useTypedSuggestion';

/** The comments and suggestions of an article, as its text and its margin show them. */
export const useArticleReviewing = (
  articleId: string,
  editor: Editor | null,
  mode: ArticleMode,
  sync?: DraftSync
) => {
  const reviews = useArticleReviews(articleId, editor, sync);
  const {
    accept,
    acceptAt,
    add,
    close,
    openReviews,
    shownReviews,
    undoLastDecision,
  } = reviews;
  const composer = useReviewComposer(editor, add, reviews.askAgent);
  const typed = useTypedSuggestion(
    articleId,
    editor,
    mode === 'suggesting',
    add
  );
  const { change, discard, finish, review: typedReview } = typed;
  const newBlock = useNewBlock(articleId, editor, mode === 'suggesting', add);
  const selectedId = typedReview ? TYPING_ID : reviews.selectedId;
  const composing = composer.composing?.range;
  const isViewing = mode === 'viewing';
  const canDecide = Boolean(sync) && mode === 'editing';

  const inText = useMemo(
    () => (isViewing ? [] : [...openReviews, newBlock.review ?? []].flat()),
    [isViewing, newBlock.review, openReviews]
  );
  const hosts = useBlockHosts(inText.filter(addsBlocks).map(({ id }) => id));
  const marks = useMemo(
    () => ({ reviews: inText, hosts, selectedId, canDecide, composing }),
    [canDecide, composing, hosts, inText, selectedId]
  );

  useEffect(() => {
    sync?.trackReviews(() => (editor ? getMovedReviews(editor.state) : []));
  }, [editor, sync]);

  /** The server decides on suggestions it has, so the one being typed is sent first. */
  const acceptAny = useCallback(
    async (ids: string[]) => {
      if (change && ids.includes(TYPING_ID)) {
        const created = await finish();
        if (created) {
          await acceptAt([
            {
              id: created.id,
              from: change.from,
              to: change.to,
              text: change.replacement,
            },
          ]);
        }
      }
      const known = ids.filter((id) => id !== TYPING_ID);
      if (known.length > 0) {
        await accept(known);
      }
    },
    [accept, acceptAt, change, finish]
  );

  const reject = useCallback(
    (id: string) =>
      id === TYPING_ID ? discard() : void close(id, Status.Rejected),
    [close, discard]
  );

  const resolve = useCallback(
    (id: string) => void close(id, Status.Resolved),
    [close]
  );

  const undoLast = useCallback(
    () => canDecide && undoLastDecision(),
    [canDecide, undoLastDecision]
  );

  const shown = useMemo(() => {
    const all = typedReview ? [...shownReviews, typedReview] : shownReviews;

    // Without the changes in the text, their cards would have nothing to stand beside.
    return isViewing ? all.filter(({ kind }) => kind === Kind.Comment) : all;
  }, [isViewing, shownReviews, typedReview]);

  return {
    openCount: openReviews.length + (typedReview ? 1 : 0),
    all: reviews.all,
    openReviews,
    add,
    shown,
    selectedId,
    marks,
    canDecide,
    composer,
    newBlock,
    accept: acceptAny,
    reject,
    resolve,
    reply: reviews.reply,
    select: reviews.select,
    hideDecided: reviews.hideDecided,
    undo: reviews.undo,
    undoLast,
  };
};
