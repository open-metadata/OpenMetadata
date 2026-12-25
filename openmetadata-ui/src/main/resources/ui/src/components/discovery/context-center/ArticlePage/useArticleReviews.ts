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
import { difference, partition, without } from 'lodash';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityType } from '../../../../enums/entity.enum';
import { CreateInlineReview } from '../../../../generated/api/feed/createInlineReview';
import {
  InlineReview,
  Status,
} from '../../../../generated/entity/feed/inlineReview';
import {
  askAgentForSuggestion,
  decideInlineReviews,
  getInlineReviews,
  postInlineReview,
  postInlineReviewReply,
} from '../../../../rest/inlineReviewAPI';
import { formatServerContent } from '../../../../utils/BlockEditorUtils';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import { DraftSync } from './draftSync.utils';
import { replaceText, TextReplacement } from './replaceText.utils';
import { BLOCK_BREAK, locateAnchor, TextRange } from './reviewAnchor.utils';
import { reviewMarksKey } from './reviewMarks';
import { getNextSuggestion, getSuggestionsInOrder } from './reviewOrder.utils';
import {
  addsBlocks,
  findBlocks,
  getBlocksPlace,
  readBlocks,
} from './suggestedBlocks.utils';
import { useDecisionHistory } from './useDecisionHistory';

const TYPE = EntityType.KNOWLEDGE_PAGE;

const isOpen = ({ status }: InlineReview) => status === Status.Open;

type ReviewChange = TextReplacement & { id: string };

/** What accepting a suggestion does to the text. */
const toChange = (
  { schema, state }: Editor,
  { id, replacement = '', replacementType }: InlineReview,
  range: TextRange
): ReviewChange =>
  addsBlocks({ replacementType })
    ? {
        id,
        ...getBlocksPlace(state.doc, range.from),
        text: '',
        blocks: readBlocks(schema, replacement),
      }
    : { id, ...range, text: replacement };

/** What takes an accepted suggestion out again, unless its words or blocks were changed since. */
const toUndo = (
  { schema, state }: Editor,
  { id, anchor, replacement = '', replacementType }: InlineReview
): ReviewChange | undefined => {
  if (!addsBlocks({ replacementType })) {
    const range = locateAnchor(state.doc, { ...anchor, quote: replacement });

    return range && { id, ...range, text: anchor.quote };
  }
  const added = findBlocks(
    state.doc,
    readBlocks(schema, replacement),
    anchor.prefix
  );
  // The blocks took the place of an empty line, or were all the text there is.
  const needsLine =
    anchor.prefix?.endsWith(BLOCK_BREAK) ||
    (added?.from === 0 && added.to === state.doc.content.size);

  return (
    added && {
      id,
      ...added,
      text: '',
      blocks: needsLine ? [schema.nodes.paragraph.create()] : [],
    }
  );
};

/** The comments and suggestions of an article, and what people do with them. */
export const useArticleReviews = (
  articleId: string,
  editor: Editor | null,
  sync?: DraftSync
) => {
  const { t } = useTranslation();
  const [reviews, setReviews] = useState<InlineReview[]>([]);
  /** Decided a moment ago; their cards stay for a while so that the decision can be undone. */
  const [decidedIds, setDecidedIds] = useState<string[]>([]);
  const [selectedId, setSelectedId] = useState<string>();

  useEffect(() => {
    let isCurrent = true;
    getInlineReviews(TYPE, articleId)
      .then((loaded) => isCurrent && setReviews(loaded))
      .catch((error) => showErrorToast(error as AxiosError));

    return () => {
      isCurrent = false;
    };
  }, [articleId]);

  const decisions = useDecisionHistory(editor);

  const openReviews = useMemo(() => reviews.filter(isOpen), [reviews]);
  const shownReviews = useMemo(
    () =>
      reviews.filter(
        ({ id, ...rest }) => isOpen({ id, ...rest }) || decidedIds.includes(id)
      ),
    [decidedIds, reviews]
  );

  const replaceReviews = useCallback((changed: InlineReview[]) => {
    const byId = new Map(changed.map((review) => [review.id, review]));
    setReviews((previous) =>
      previous.map((review) => byId.get(review.id) ?? review)
    );
  }, []);

  const add = useCallback(
    async (request: CreateInlineReview) => {
      const created = await postInlineReview(TYPE, articleId, request);
      setReviews((previous) => [...previous, created]);
      setSelectedId(created.id);

      return created;
    },
    [articleId]
  );

  /** Has the agent answer a comment; its suggestion shows once it is there. */
  const askAgent = useCallback(
    async ({ id }: InlineReview) => {
      showSuccessToast(t('message.sent-to-agent'));
      try {
        const suggestion = await askAgentForSuggestion(TYPE, articleId, id);
        setReviews((previous) => [...previous, suggestion]);
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [articleId, t]
  );

  /** Whether the reply was stored; if not, its words are still only in the box. */
  const reply = useCallback(
    async (id: string, message: string): Promise<boolean> => {
      let isSent = false;
      try {
        replaceReviews([
          await postInlineReviewReply(TYPE, articleId, id, message),
        ]);
        isSent = true;
      } catch (error) {
        showErrorToast(error as AxiosError);
      }

      return isSent;
    },
    [articleId, replaceReviews]
  );

  /** Stores a decision that leaves the text as it is. */
  const decide = useCallback(
    async (ids: string[], status: Status) => {
      const { reviews: decided } = await decideInlineReviews(TYPE, articleId, {
        ids,
        status,
      });
      replaceReviews(decided);
    },
    [articleId, replaceReviews]
  );

  /** Stores a decision together with the text it leaves, so that neither exists without the other. */
  const decideWithText = useCallback(
    async (ids: string[], status: Status, changes: TextReplacement[]) => {
      if (!editor || !sync) {
        return;
      }
      const replaced = replaceText(editor, changes);
      await sync.commit(
        formatServerContent(editor.getHTML()),
        async (draft) => {
          const result = await decideInlineReviews(TYPE, articleId, {
            ids,
            status,
            draft,
          });
          replaceReviews(result.reviews);

          return result.draft;
        },
        replaced.revert
      );
      replaced.keep();
    },
    [articleId, editor, replaceReviews, sync]
  );

  /**
   * Which card opens once these are decided. Deciding on the open card goes on to the next change
   * in the text; deciding beside the words of another one opens none. Read before the decision,
   * which takes the change out of the text.
   */
  const getCardAfter = useCallback(
    (ids: string[]) =>
      editor && ids.length === 1 && ids[0] === selectedId
        ? getNextSuggestion(
            getSuggestionsInOrder(editor.state, openReviews),
            ids[0]
          )
        : undefined,
    [editor, openReviews, selectedId]
  );

  const showDecided = useCallback(
    (ids: string[], nextId?: string) => {
      setDecidedIds((previous) => [...previous, ...ids]);
      setSelectedId(nextId);
      decisions.add(ids);
    },
    [decisions]
  );

  const hideDecided = useCallback(
    (id: string) => setDecidedIds((previous) => without(previous, id)),
    []
  );

  /** Accepts suggestions whose words are known to be at these places. */
  const acceptAt = useCallback(
    async (placed: ReviewChange[]) => {
      const ids = placed.map(({ id }) => id);
      const nextId = getCardAfter(ids);
      try {
        await decideWithText(ids, Status.Accepted, placed);
        showDecided(ids, nextId);
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [decideWithText, getCardAfter, showDecided]
  );

  const accept = useCallback(
    async (ids: string[]) => {
      const ranges = editor && reviewMarksKey.getState(editor.state)?.ranges;
      const placed = openReviews.flatMap((review) => {
        const range = ids.includes(review.id) && ranges?.get(review.id);

        return editor && range ? [toChange(editor, review, range)] : [];
      });
      if (placed.length > 0) {
        await acceptAt(placed);
      } else {
        showErrorToast(t('message.suggested-words-not-found'));
      }
    },
    [acceptAt, editor, openReviews, t]
  );

  const close = useCallback(
    async (id: string, status: Status.Rejected | Status.Resolved) => {
      const nextId = getCardAfter([id]);
      try {
        await decide([id], status);
        showDecided([id], nextId);
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [decide, getCardAfter, showDecided]
  );

  /** Puts the old words back; returns the reviews whose new words are still there to be replaced. */
  const undoAccepted = useCallback(
    async (accepted: InlineReview[]): Promise<string[]> => {
      const placed = accepted.flatMap(
        (review) => (editor && toUndo(editor, review)) ?? []
      );
      const ids = placed.map(({ id }) => id);
      if (ids.length > 0) {
        await decideWithText(ids, Status.Open, placed);
      }
      if (ids.length < accepted.length) {
        showErrorToast(t('message.suggested-words-not-found'));
      }

      return ids;
    },
    [decideWithText, editor, t]
  );

  const undo = useCallback(
    async (decided: InlineReview[]) => {
      const [accepted, others] = partition(
        decided,
        ({ status }) => status === Status.Accepted
      );
      const otherIds = others.map(({ id }) => id);
      try {
        const undone = await undoAccepted(accepted);
        if (otherIds.length > 0) {
          await decide(otherIds, Status.Open);
        }
        undone.push(...otherIds);
        setDecidedIds((previous) => difference(previous, undone));
        setSelectedId(undefined);
        decisions.remove(undone);
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [decide, decisions, undoAccepted]
  );

  /** Takes back the last decision; false when typing came after it, which is then undone instead. */
  const undoLastDecision = useCallback((): boolean => {
    const ids = decisions.takeLast();
    if (ids) {
      void undo(reviews.filter(({ id }) => ids.includes(id)));
    }

    return Boolean(ids);
  }, [decisions, reviews, undo]);

  return {
    all: reviews,
    openReviews,
    shownReviews,
    selectedId,
    select: setSelectedId,
    add,
    askAgent,
    reply,
    accept,
    acceptAt,
    close,
    undo,
    undoLastDecision,
    hideDecided,
  };
};
