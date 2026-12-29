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

import { ArticlePrevious } from '@openmetadata/ui-core-components/icons';
import type { Editor } from '@tiptap/core';
import classNames from 'classnames';
import { FC, useCallback, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { CreateInlineReview } from '../../../../generated/api/feed/createInlineReview';
import {
  Anchor,
  InlineReview,
  Kind,
  Status,
} from '../../../../generated/entity/feed/inlineReview';
import { ARTICLE_BUTTON, REVIEW_STYLES } from './ArticlePage.styles';
import { ComposeKind } from './ArticlePage.types';
import NoReviews from './NoReviews';
import ReviewCard, { ReviewActions } from './ReviewCard';
import ReviewComposer from './ReviewComposer';
import ReviewsNotLoaded from './ReviewsNotLoaded';
import { scrollToReview } from './scrollToReview.utils';
import { ComposeOnArticle } from './useArticleComment';
import { ReviewsLoadState } from './useArticleReviews';
import { NEW_CARD_ID, useCardPlaces } from './useCardPlaces';

interface ReviewColumnProps extends ReviewActions {
  editor: Editor | null;
  reviews: InlineReview[];
  loadState: ReviewsLoadState;
  onReload: () => void;
  selectedId?: string;
  /** The agent answers with suggestions, so only for someone who may suggest too. */
  canAskAgent: boolean;
  canDecide: boolean;
  canUndoChanges: boolean;
  isEditor: boolean;
  /** The words and kind of the comment or suggestion being written. */
  composing?: { kind: ComposeKind; anchor: Anchor };
  onCancelNew: () => void;
  /** Unset for someone who only reads. */
  onComposeOnArticle?: ComposeOnArticle;
  onSubmitNew: (request: CreateInlineReview) => Promise<void>;
}

/** Comments and suggestions, each beside the words it is about. */
const ReviewColumn: FC<ReviewColumnProps> = ({
  editor,
  reviews,
  loadState,
  onReload,
  selectedId,
  canAskAgent,
  canDecide,
  canUndoChanges,
  isEditor,
  composing,
  onCancelNew,
  onComposeOnArticle,
  onSubmitNew,
  ...actions
}) => {
  const { t } = useTranslation();
  const { onAccept, onSelect } = actions;
  const columnRef = useRef<HTMLElement>(null);
  const selectedCard = composing ? NEW_CARD_ID : selectedId;
  const { tops, height } = useCardPlaces(columnRef, editor, selectedCard);
  const changes = reviews.filter(
    ({ kind, status }) => kind === Kind.Suggestion && status === Status.Open
  );

  const step = useCallback(
    (by: 1 | -1) => {
      const inOrder = [...changes].sort(
        (left, right) => (tops[left.id] ?? 0) - (tops[right.id] ?? 0)
      );
      const current = inOrder.findIndex(({ id }) => id === selectedId);
      const start = by > 0 ? -1 : 0;
      const next =
        ((current < 0 ? start : current) + by + inOrder.length) %
        inOrder.length;
      const { id } = inOrder[next];
      onSelect(id);
      if (editor) {
        scrollToReview(editor.view.dom, id);
      }
    },
    [changes, editor, onSelect, selectedId, tops]
  );

  const cardProps = (id: string) => ({
    className: classNames(REVIEW_STYLES.card, REVIEW_STYLES.cardMotion, {
      [REVIEW_STYLES.cardSelected]: id === selectedCard,
    }),
    'data-review-card': id,
    style: { top: tops[id] ?? 0 },
  });

  return (
    <aside
      aria-label={t('label.comment-plural')}
      className={REVIEW_STYLES.column}
      ref={columnRef}
      style={{ minHeight: height }} // style-guard-allow: as tall as its measured cards
    >
      {loadState === 'failed' && <ReviewsNotLoaded onRetry={onReload} />}
      {changes.length > 0 && (
        <div className={REVIEW_STYLES.bar}>
          <button
            aria-label={t('label.previous-change')}
            className={ARTICLE_BUTTON.iconSmall}
            type="button"
            onClick={() => step(-1)}>
            <ArticlePrevious size={16} />
          </button>
          <span className="tw:text-[13px]/[19.5px] tw:font-medium tw:whitespace-nowrap">
            {t('label.change-with-count', { count: changes.length })}
          </span>
          <button
            aria-label={t('label.next-change')}
            className={ARTICLE_BUTTON.iconSmall}
            type="button"
            onClick={() => step(1)}>
            <ArticlePrevious className="tw:rotate-180" size={16} />
          </button>
          {canDecide && (
            <button
              className={classNames(ARTICLE_BUTTON.neutralSmall, 'tw:ml-auto')}
              type="button"
              onClick={() => onAccept(changes.map(({ id }) => id))}>
              {t('label.accept-all-changes')}
            </button>
          )}
        </div>
      )}
      {composing && (
        <div {...cardProps(NEW_CARD_ID)}>
          <ReviewComposer
            {...composing}
            key={`${composing.kind}-${Boolean(composing.anchor.quote)}`}
            onCancel={onCancelNew}
            onSubmit={onSubmitNew}
          />
        </div>
      )}
      {reviews.map((review) => (
        <article key={review.id} {...cardProps(review.id)}>
          <ReviewCard
            {...actions}
            canDecide={canDecide}
            canUndoChanges={canUndoChanges}
            isEditor={isEditor}
            isSelected={review.id === selectedId}
            review={review}
          />
        </article>
      ))}
      {loadState === 'loaded' && reviews.length === 0 && !composing && (
        <NoReviews canAskAgent={canAskAgent} onCompose={onComposeOnArticle} />
      )}
    </aside>
  );
};

export default ReviewColumn;
