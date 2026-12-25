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
  ThumbsDown,
  ThumbsDownFilled,
  ThumbsUp,
  ThumbsUpFilled,
} from '@openmetadata/ui-core-components/icons';
import { FC, ReactNode } from 'react';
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

interface VoteKind {
  type: QueryVoteType.votedUp | QueryVoteType.votedDown;
  labelKey: string;
  icon: ReactNode;
  pickedIcon: ReactNode;
  pickedClassName: string;
  countKey: 'upVotes' | 'downVotes';
}

const VOTES: VoteKind[] = [
  {
    type: QueryVoteType.votedUp,
    labelKey: 'label.helpful',
    icon: <ThumbsUp size={20} />,
    pickedIcon: <ThumbsUpFilled size={20} />,
    pickedClassName: ARTICLE_SOCIAL.voteOn,
    countKey: 'upVotes',
  },
  {
    type: QueryVoteType.votedDown,
    labelKey: 'label.not-helpful',
    icon: <ThumbsDown size={20} />,
    pickedIcon: (
      <ThumbsDownFilled className="tw:text-fg-warning-primary" size={20} />
    ),
    pickedClassName: ARTICLE_SOCIAL.voteAgainst,
    countKey: 'downVotes',
  },
];

/** Whether readers found the article helpful, and who follows it. */
const ArticleSocial: FC<ArticleSocialProps> = ({
  article: { votes, followers },
  canVote,
  social: { vote, isFollowing, toggleVote, toggleFollow },
}) => {
  const { t } = useTranslation();

  return (
    <div className={ARTICLE_SOCIAL.row} data-testid="article-social">
      {canVote && (
        <fieldset aria-label={t('label.vote')} className={ARTICLE_SOCIAL.votes}>
          {VOTES.map((kind) => {
            const isPicked = vote === kind.type;

            return (
              <button
                aria-label={t(kind.labelKey)}
                aria-pressed={isPicked}
                className={
                  isPicked ? kind.pickedClassName : ARTICLE_SOCIAL.vote
                }
                key={kind.type}
                type="button"
                onClick={() => toggleVote(kind.type)}>
                {isPicked ? kind.pickedIcon : kind.icon}
                <span>{votes?.[kind.countKey] ?? 0}</span>
              </button>
            );
          })}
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
