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
  ArticleFollow,
  ArticleHelpful,
  ArticleNotHelpful,
} from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { QueryVoteType } from '../../../../interface/entity/vote.interface';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { ARTICLE_SOCIAL } from './ArticlePage.styles';
import { ArticleSocialActions } from './ArticlePage.types';

interface ArticleSocialProps {
  article: KnowledgePage;
  /** Only a text that readers have can be voted on. */
  canVote: boolean;
  social: ArticleSocialActions;
}

/** Whether readers found the article helpful, and who follows it. */
const ArticleSocial: FC<ArticleSocialProps> = ({
  article: { votes, followers },
  canVote,
  social: { vote, isFollowing, toggleVote, toggleFollow },
}) => {
  const { t } = useTranslation();
  const isHelpful = vote === QueryVoteType.votedUp;
  const isNotHelpful = vote === QueryVoteType.votedDown;

  return (
    <div className={ARTICLE_SOCIAL.row} data-testid="article-social">
      {canVote && (
        <fieldset aria-label={t('label.vote')} className={ARTICLE_SOCIAL.votes}>
          <button
            aria-label={t('label.helpful')}
            aria-pressed={isHelpful}
            className={isHelpful ? ARTICLE_SOCIAL.voteOn : ARTICLE_SOCIAL.vote}
            type="button"
            onClick={() => toggleVote(QueryVoteType.votedUp)}>
            <ArticleHelpful size={16} />
            <span>{votes?.upVotes ?? 0}</span>
          </button>
          <button
            aria-label={t('label.not-helpful')}
            aria-pressed={isNotHelpful}
            className={
              isNotHelpful ? ARTICLE_SOCIAL.voteAgainst : ARTICLE_SOCIAL.vote
            }
            type="button"
            onClick={() => toggleVote(QueryVoteType.votedDown)}>
            <ArticleNotHelpful size={16} />
            <span>{votes?.downVotes ?? 0}</span>
          </button>
        </fieldset>
      )}
      <button
        aria-pressed={isFollowing}
        className={
          isFollowing ? ARTICLE_SOCIAL.followOn : ARTICLE_SOCIAL.follow
        }
        type="button"
        onClick={toggleFollow}>
        <ArticleFollow size={16} />
        {t(isFollowing ? 'label.following' : 'label.follow')}
        <span className="tw:opacity-75">{followers?.length ?? 0}</span>
      </button>
    </div>
  );
};

export default ArticleSocial;
