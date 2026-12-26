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

import {
  ArticleCheck,
  ArticleClose,
  ArticleEvidence,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { FC, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  InlineReview,
  Kind,
  Status,
} from '../../../../generated/entity/feed/inlineReview';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import {
  ARTICLE_BUTTON,
  ARTICLE_MARK,
  ARTICLE_STYLES,
  REVIEW_STYLES,
} from './ArticlePage.styles';
import { isOnWholeArticle } from './reviewAnchor.utils';
import ReviewAuthor from './ReviewAuthor';
import { TYPING_ID } from './reviewMarks';
import { addsBlocks, getBlocksText } from './suggestedBlocks.utils';
import { isUnsent } from './unsentSuggestions.utils';

export interface ReviewActions {
  onSelect: (id: string) => void;
  onAccept: (ids: string[]) => void;
  onReject: (id: string) => void;
  onResolve: (id: string) => void;
  /** Resolves to whether the reply was stored; unset for someone who may not comment. */
  onReply?: (id: string, message: string) => Promise<boolean>;
  onUndo: (reviews: InlineReview[]) => void;
  /** Takes away the card of something decided, once its undo button was there long enough. */
  onHideDecided: (id: string) => void;
}

interface ReviewCardProps extends ReviewActions {
  review: InlineReview;
  isSelected: boolean;
  /** Whether changes can be accepted and rejected now. */
  canDecide: boolean;
  /** Whether this person's accepted and rejected changes can be taken back. */
  canUndoChanges: boolean;
  /** An editor closes every comment, anyone else their own. */
  isEditor: boolean;
}

const DECIDED_LABEL_KEYS: Record<Exclude<Status, Status.Open>, string> = {
  [Status.Accepted]: 'label.accepted',
  [Status.Rejected]: 'label.rejected',
  [Status.Resolved]: 'label.resolved',
};

const UNDO_SHOWN_FOR_MS = 10_000;

const DecidedReview: FC<
  Pick<ReviewCardProps, 'onHideDecided' | 'review'> &
    Partial<Pick<ReviewCardProps, 'onUndo'>>
> = ({ review, onHideDecided, onUndo }) => {
  const { t } = useTranslation();
  /** The button does not go away under the pointer or the keyboard focus. */
  const [isReached, setIsReached] = useState(false);

  useEffect(() => {
    const timer = isReached
      ? undefined
      : setTimeout(() => onHideDecided(review.id), UNDO_SHOWN_FOR_MS);

    return () => clearTimeout(timer);
  }, [isReached, onHideDecided, review.id]);

  return (
    <div
      className={classNames(
        ARTICLE_STYLES.meta,
        'tw:flex tw:items-center tw:gap-2 tw:text-[13px]/[19.5px]'
      )}>
      <ArticleCheck size={15} />
      <span className="tw:min-w-0 tw:truncate">
        {t(
          DECIDED_LABEL_KEYS[review.status as keyof typeof DECIDED_LABEL_KEYS]
        )}
      </span>
      {onUndo && (
        <button
          className={classNames(ARTICLE_STYLES.textButton, REVIEW_STYLES.undo)}
          type="button"
          onBlur={() => setIsReached(false)}
          onClick={() => onUndo([review])}
          onFocus={() => setIsReached(true)}
          onMouseEnter={() => setIsReached(true)}
          onMouseLeave={() => setIsReached(false)}>
          {t('label.undo')}
        </button>
      )}
    </div>
  );
};

const ReviewReply: FC<
  Pick<ReviewCardProps, 'isEditor' | 'onReply' | 'onResolve' | 'review'>
> = ({ review, isEditor, onReply, onResolve }) => {
  const { t } = useTranslation();
  const currentUser = useApplicationStore((state) => state.currentUser);
  const [message, setMessage] = useState('');
  const [isSending, setIsSending] = useState(false);
  const canResolve =
    review.kind === Kind.Comment &&
    (isEditor || review.author.id === currentUser?.id);

  const send = async () => {
    setIsSending(true);
    if (await onReply?.(review.id, message.trim())) {
      setMessage('');
    }
    setIsSending(false);
  };

  return (
    <div className="tw:mt-[11px]">
      {onReply && (
        <textarea
          aria-label={t('label.reply')}
          className={REVIEW_STYLES.input}
          placeholder={t('label.reply')}
          rows={1}
          value={message}
          onChange={(event) => setMessage(event.target.value)}
        />
      )}
      <div className="tw:mt-2 tw:flex tw:items-center tw:gap-2">
        {onReply && (
          <button
            className={ARTICLE_BUTTON.neutralSmall}
            disabled={isSending || !message.trim()}
            type="button"
            onClick={send}>
            {t('label.reply')}
          </button>
        )}
        {canResolve && (
          <button
            className={classNames(ARTICLE_BUTTON.neutralSmall, 'tw:ml-auto')}
            type="button"
            onClick={() => onResolve(review.id)}>
            <ArticleCheck size={15} />
            {t('label.resolve')}
          </button>
        )}
      </div>
    </div>
  );
};

const ReviewDecision: FC<
  Pick<ReviewCardProps, 'canDecide' | 'onAccept' | 'onReject' | 'review'>
> = ({ review: { id }, canDecide, onAccept, onReject }) => {
  const { t } = useTranslation();

  // One that was never sent is only on this device, so whoever wrote it can drop it.
  return canDecide || isUnsent(id) ? (
    <div className="tw:mt-[11px] tw:flex tw:items-center tw:gap-2">
      {canDecide && (
        <button
          className={ARTICLE_BUTTON.mainSmall}
          type="button"
          onClick={() => onAccept([id])}>
          <ArticleCheck size={15} />
          {t('label.accept')}
        </button>
      )}
      <button
        className={ARTICLE_BUTTON.neutralSmall}
        type="button"
        onClick={() => onReject(id)}>
        <ArticleClose size={15} />
        {t('label.reject')}
      </button>
    </div>
  ) : null;
};

/** What a selected card adds: the reason and the decision, then the discussion under them. */
const ReviewThread: FC<
  Omit<
    ReviewCardProps,
    'canUndoChanges' | 'isSelected' | 'onHideDecided' | 'onSelect' | 'onUndo'
  >
> = ({
  review,
  canDecide,
  isEditor,
  onAccept,
  onReject,
  onReply,
  onResolve,
}) => {
  const { t } = useTranslation();
  const isSuggestion = review.kind === Kind.Suggestion;

  return (
    <>
      {isSuggestion && review.message && (
        <p className={classNames(ARTICLE_STYLES.paragraph, 'tw:mt-2')}>
          {review.message}
        </p>
      )}
      {review.evidence && (
        <div className={REVIEW_STYLES.evidence}>
          <ArticleEvidence className="tw:flex-none" size={14} />
          <span className="tw:wrap-anywhere">{review.evidence}</span>
        </div>
      )}
      {isSuggestion && (
        <ReviewDecision
          canDecide={canDecide}
          review={review}
          onAccept={onAccept}
          onReject={onReject}
        />
      )}
      {review.replies?.map((reply) => (
        <div className={REVIEW_STYLES.reply} key={reply.id}>
          <ReviewAuthor
            author={reply.author}
            createdAt={reply.createdAt}
            isAgent={false}
          />
          <p className={ARTICLE_STYLES.paragraph}>{reply.message}</p>
        </div>
      ))}
      {/* The server takes replies once it has the suggestion. */}
      {isUnsent(review.id) && (
        <p className={classNames(ARTICLE_STYLES.meta, 'tw:mt-[7px]')}>
          {t('label.not-sent-yet')}
        </p>
      )}
      {review.id !== TYPING_ID && !isUnsent(review.id) && (
        <ReviewReply
          isEditor={isEditor}
          review={review}
          onReply={onReply}
          onResolve={onResolve}
        />
      )}
    </>
  );
};

const SuggestedChange: FC<Pick<ReviewCardProps, 'review'>> = ({ review }) => {
  const { t } = useTranslation();
  const isBlock = addsBlocks(review);
  const added = isBlock
    ? getBlocksText(review.replacement)
    : review.replacement;

  return (
    <span
      className={classNames('tw:text-[14px]/[1.55] tw:wrap-anywhere', {
        'tw:line-clamp-4': isBlock,
      })}>
      {isBlock && t('label.new-block')}
      {review.anchor.quote && (
        <del className={ARTICLE_MARK.removed}>{review.anchor.quote}</del>
      )}{' '}
      {added && <ins className={ARTICLE_MARK.added}>{added}</ins>}
    </span>
  );
};

const ReviewCard: FC<ReviewCardProps> = ({
  review,
  isSelected,
  canUndoChanges,
  onHideDecided,
  onSelect,
  onUndo,
  ...thread
}) => {
  const { t } = useTranslation();
  const replyCount = review.replies?.length ?? 0;

  if (review.status !== Status.Open) {
    const canUndo = canUndoChanges || review.kind === Kind.Comment;

    return (
      <DecidedReview
        review={review}
        onHideDecided={onHideDecided}
        onUndo={canUndo ? onUndo : undefined}
      />
    );
  }

  return (
    <>
      <ReviewAuthor
        author={review.author}
        createdAt={review.createdAt}
        isAgent={Boolean(review.byAgent)}
        isOnArticle={isOnWholeArticle(review)}
      />
      <button
        aria-expanded={isSelected}
        className={REVIEW_STYLES.summary}
        type="button"
        onClick={() => onSelect(review.id)}>
        {review.kind === Kind.Suggestion ? (
          <SuggestedChange review={review} />
        ) : (
          <span className={ARTICLE_STYLES.paragraph}>{review.message}</span>
        )}
      </button>
      {!isSelected && replyCount > 0 && (
        <div className={classNames(ARTICLE_STYLES.meta, 'tw:mt-[7px]')}>
          {t('label.reply-with-count', { count: replyCount })}
        </div>
      )}
      {isSelected && <ReviewThread review={review} {...thread} />}
    </>
  );
};

export default ReviewCard;
