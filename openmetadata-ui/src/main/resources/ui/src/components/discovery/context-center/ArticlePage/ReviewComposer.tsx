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

import { FC, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Anchor, Kind } from '../../../../generated/entity/feed/inlineReview';
import { CreateInlineReview } from '../../../../generated/api/feed/createInlineReview';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import {
  ARTICLE_BUTTON,
  ARTICLE_STYLES,
  REVIEW_STYLES,
} from './ArticlePage.styles';
import { ComposeKind } from './ArticlePage.types';
import ReviewAvatar from './ReviewAvatar';
import { isOnWholeArticle } from './reviewAnchor.utils';
import { useReviewAgent } from './useReviewAgent';

interface ComposerWords {
  titleKey: string;
  hintKey: string;
  actionKey: string;
}

const WORDS: Record<ComposeKind, ComposerWords> = {
  comment: {
    titleKey: 'label.add-a-comment',
    hintKey: 'label.comment',
    actionKey: 'label.comment',
  },
  suggestion: {
    titleKey: 'label.suggest-an-edit',
    hintKey: 'label.new-text',
    actionKey: 'label.suggest',
  },
  ask: {
    titleKey: 'label.ask-an-agent',
    hintKey: 'message.ask-agent-what-should-change',
    actionKey: 'label.ask',
  },
};

const ON_ARTICLE_TITLES: Partial<Record<ComposeKind, string>> = {
  comment: 'label.comment-on-whole-article',
  ask: 'label.ask-agent-to-review',
};

interface ReviewComposerProps {
  kind: ComposeKind;
  anchor: Anchor;
  onCancel: () => void;
  onSubmit: (request: CreateInlineReview) => Promise<void>;
}

const getKind = (kind: ComposeKind) =>
  kind === 'suggestion' ? Kind.Suggestion : Kind.Comment;

const getFirstText = (kind: ComposeKind, { quote }: Anchor) =>
  kind === 'suggestion' ? quote : '';

/** The new words stay in the line of the old ones; a new line is a new block of the article. */
const keepToOneLine = (text: string) => text.replace(/\s*\n\s*/g, ' ');

/** Writes a new comment on, or suggested change to, the selected words or the whole article. */
const ReviewComposer: FC<ReviewComposerProps> = ({
  kind,
  anchor,
  onCancel,
  onSubmit,
}) => {
  const { t } = useTranslation();
  const currentUser = useApplicationStore((state) => state.currentUser);
  const agent = useReviewAgent();
  const isSuggestion = kind === 'suggestion';
  const isOnArticle = isOnWholeArticle({ anchor, kind: getKind(kind) });
  const { titleKey, hintKey, actionKey } = WORDS[kind];
  const [text, setText] = useState(() =>
    kind === 'ask' && isOnArticle
      ? t('message.review-article-request')
      : getFirstText(kind, anchor)
  );
  const [reason, setReason] = useState('');
  const [isSending, setIsSending] = useState(false);
  const title = t((isOnArticle && ON_ARTICLE_TITLES[kind]) || titleKey);
  const isUnchanged = isSuggestion ? text === anchor.quote : !text.trim();

  const submit = async () => {
    setIsSending(true);
    try {
      await onSubmit(
        isSuggestion
          ? {
              anchor,
              kind: Kind.Suggestion,
              replacement: text,
              message: reason.trim() || undefined,
            }
          : {
              anchor,
              kind: Kind.Comment,
              message:
                kind === 'ask'
                  ? `@${getEntityName(agent)} ${text.trim()}`
                  : text.trim(),
            }
      );
    } finally {
      setIsSending(false);
    }
  };

  return (
    <>
      <div className="tw:mb-[9px] tw:flex tw:items-center tw:gap-2">
        <ReviewAvatar person={currentUser} />
        <span className={REVIEW_STYLES.name}>{title}</span>
      </div>
      {isSuggestion && (
        <>
          <p className={ARTICLE_STYLES.meta}>{t('label.current-text')}</p>
          <p className={REVIEW_STYLES.currentText}>{anchor.quote}</p>
          <p className={ARTICLE_STYLES.meta}>{t('label.replace-with')}</p>
        </>
      )}
      <textarea
        // The person asked to write here, so the cursor belongs in the field.
        // eslint-disable-next-line jsx-a11y/no-autofocus
        autoFocus
        aria-label={title}
        className={REVIEW_STYLES.input}
        placeholder={t(hintKey)}
        rows={3}
        value={text}
        onChange={({ target: { value } }) =>
          setText(isSuggestion ? keepToOneLine(value) : value)
        }
        onFocus={({ target }) =>
          target.setSelectionRange(target.value.length, target.value.length)
        }
      />
      {isSuggestion && (
        <>
          <p className={`${ARTICLE_STYLES.meta} tw:mt-2.5 tw:mb-[5px]`}>
            {t('label.reason')}
          </p>
          <textarea
            aria-label={t('label.reason')}
            className={REVIEW_STYLES.input}
            placeholder={t('message.why-this-change')}
            rows={2}
            value={reason}
            onChange={(event) => setReason(event.target.value)}
          />
        </>
      )}
      <div className="tw:mt-2.5 tw:flex tw:items-center tw:gap-2">
        <button
          className={ARTICLE_BUTTON.mainSmall}
          disabled={isUnchanged || isSending}
          type="button"
          onClick={submit}>
          {t(actionKey)}
        </button>
        <button
          className={ARTICLE_BUTTON.neutralSmall}
          type="button"
          onClick={onCancel}>
          {t('label.cancel')}
        </button>
      </div>
    </>
  );
};

export default ReviewComposer;
