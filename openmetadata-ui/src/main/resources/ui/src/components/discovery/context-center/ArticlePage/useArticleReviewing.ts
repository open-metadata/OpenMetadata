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
import { partition } from 'lodash';
import { useCallback, useEffect, useMemo } from 'react';
import { Kind, Status } from '../../../../generated/entity/feed/inlineReview';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { hasEditAccess } from '../../../../utils/EntityPermissionUtils';
import { ArticleMode } from './ArticlePage.types';
import { DraftSync } from './draftSync.utils';
import { followRange } from './reviewAnchor.utils';
import { getMovedReviews, reviewMarksKey, TYPING_ID } from './reviewMarks';
import { addsBlocks } from './suggestedBlocks.utils';
import { isUnsent } from './unsentSuggestions.utils';
import { PlacedReview, useArticleReviews } from './useArticleReviews';
import { useBlockHosts } from './useBlockHosts';
import { useNewBlock } from './useNewBlock';
import { useReviewComposer } from './useReviewComposer';
import { useTypedSuggestion } from './useTypedSuggestion';
import { useUnsentSuggestions } from './useUnsentSuggestions';

interface ReviewingOptions {
  /** Unset for someone who may not edit the text. */
  sync?: DraftSync;
  canComment: boolean;
  /** Called when the server refuses a decision this page still offered. */
  onRightsChanged: () => void;
}

/** The comments and suggestions of an article, as its text and its margin show them. */
export const useArticleReviewing = (
  { id: articleId, owners }: Pick<KnowledgePage, 'id' | 'owners'>,
  editor: Editor | null,
  mode: ArticleMode,
  { sync, canComment, onRightsChanged }: ReviewingOptions
) => {
  const currentUser = useApplicationStore((state) => state.currentUser);
  const reviews = useArticleReviews(articleId, editor, sync, onRightsChanged);
  const { accept, add, close, openReviews, shownReviews, undoLastDecision } =
    reviews;
  const composer = useReviewComposer(editor, add, reviews.askAgent);
  const unsent = useUnsentSuggestions(articleId, editor, add);
  const { reviews: waiting, send, drop } = unsent;
  const typed = useTypedSuggestion(
    articleId,
    editor,
    mode === 'suggesting',
    add,
    unsent
  );
  const { discard, finish, review: typedReview } = typed;
  const newBlock = useNewBlock(articleId, editor, mode === 'suggesting', add);
  const selectedId = typedReview ? TYPING_ID : reviews.selectedId;
  const composing = composer.composing?.range;
  const isViewing = mode === 'viewing';
  const isEditing = Boolean(sync) && mode === 'editing';
  // Only owners decide on suggestions, whatever else a person may edit; the server checks the same.
  const decidesOnChanges =
    Boolean(sync) &&
    currentUser !== undefined &&
    hasEditAccess(owners ?? [], currentUser);
  const canDecide = decidesOnChanges && mode === 'editing';

  const inText = useMemo(
    () => [...openReviews, ...waiting, newBlock.review ?? []].flat(),
    [newBlock.review, openReviews, waiting]
  );
  const hosts = useBlockHosts(inText.filter(addsBlocks).map(({ id }) => id));
  const marks = useMemo(
    () => ({
      reviews: inText,
      isHidden: isViewing,
      hosts,
      selectedId,
      canDecide,
      composing,
    }),
    [canDecide, composing, hosts, inText, isViewing, selectedId]
  );

  useEffect(() => {
    sync?.trackReviews(() => (editor ? getMovedReviews(editor.state) : []));
  }, [editor, sync]);

  /** Sends one the server does not have, and follows its words until it does. */
  const sendInPlace = useCallback(
    async (id: string): Promise<PlacedReview[]> => {
      const range =
        editor && reviewMarksKey.getState(editor.state)?.ranges.get(id);
      const getRange = range && followRange(editor, range);
      const review = await (id === TYPING_ID ? finish() : send(id));
      const place = getRange?.();

      return review && place ? [{ review, range: place }] : [];
    },
    [editor, finish, send]
  );

  /** The server decides on suggestions it has, so those that wait are sent first. */
  const acceptAny = useCallback(
    async (ids: string[]) => {
      const [unknown, known] = partition(
        ids,
        (id) => id === TYPING_ID || isUnsent(id)
      );
      const sent = (await Promise.all(unknown.map(sendInPlace))).flat();
      if (known.length + sent.length > 0) {
        await accept(known, sent);
      }
    },
    [accept, sendInPlace]
  );

  const reject = useCallback(
    (id: string) => {
      if (id === TYPING_ID) {
        discard();
      } else if (isUnsent(id)) {
        drop(id);
        // The background send may already be in flight; if it completes, the
        // created review would reappear as open. Wait for it and reject it.
        void send(id).then((created) => {
          if (created) {
            void close(created.id, Status.Rejected);
          }
        });
      } else {
        void close(id, Status.Rejected);
      }
    },
    [close, discard, drop, send]
  );

  const resolve = useCallback(
    (id: string) => void close(id, Status.Resolved),
    [close]
  );

  const undoLast = useCallback(
    // Not only for owners: every editor resolves comments, which can be taken back too.
    () =>
      isEditing &&
      undoLastDecision(({ kind }) => decidesOnChanges || kind === Kind.Comment),
    [decidesOnChanges, isEditing, undoLastDecision]
  );

  const shown = useMemo(() => {
    const all = [...shownReviews, ...waiting, typedReview ?? []].flat();

    // Without the changes in the text, their cards would have nothing to stand beside.
    return isViewing ? all.filter(({ kind }) => kind === Kind.Comment) : all;
  }, [isViewing, shownReviews, typedReview, waiting]);

  return {
    openCount: openReviews.length + waiting.length + (typedReview ? 1 : 0),
    all: reviews.all,
    loadState: reviews.loadState,
    reload: reviews.reload,
    openReviews,
    add,
    shown,
    selectedId,
    marks,
    canDecide,
    decidesOnChanges,
    composer,
    newBlock,
    accept: acceptAny,
    reject,
    resolve,
    reply: canComment ? reviews.reply : undefined,
    select: reviews.select,
    hideDecided: reviews.hideDecided,
    undo: reviews.undo,
    undoLast,
  };
};
