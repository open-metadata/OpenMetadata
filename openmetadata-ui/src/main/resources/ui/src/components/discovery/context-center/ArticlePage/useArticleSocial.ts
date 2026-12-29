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
import { AxiosError } from 'axios';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityType } from '../../../../enums/entity.enum';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { QueryVoteType } from '../../../../interface/entity/vote.interface';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import {
  followKnowledgePage,
  unFollowKnowledgePage,
  updateKnowledgePageVote,
} from '../../../../rest/knowledgeCenterAPI';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import { ArticleChange } from './ArticlePage.types';
import { getVote, isFollowedBy, withFollower } from './articleSocial.utils';

/** The votes and followers of an article, and what the person reading it does with them. */
export const useArticleSocial = (
  article: KnowledgePage,
  onArticleChange: ArticleChange
) => {
  const { t } = useTranslation();
  const currentUser = useApplicationStore((state) => state.currentUser);
  const [isBusy, setIsBusy] = useState(false);
  const userId = currentUser?.id ?? '';
  const vote = getVote(article, userId);
  const isFollowing = isFollowedBy(article, userId);

  // One change at a time, so a double click never leaves the page and the server apart.
  const run = async (change: () => Promise<void>) => {
    if (isBusy) {
      return;
    }
    setIsBusy(true);
    try {
      await change();
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsBusy(false);
    }
  };

  const toggleVote = (next: QueryVoteType) =>
    run(async () => {
      const { entity } = await updateKnowledgePageVote(article.id, {
        updatedVoteType: next === vote ? QueryVoteType.unVoted : next,
      });
      onArticleChange(article.id, () => ({ votes: entity.votes }));
    });

  const toggleFollow = () =>
    run(async () => {
      const save = isFollowing ? unFollowKnowledgePage : followKnowledgePage;
      await save(article.id, userId);
      const person = {
        id: userId,
        type: EntityType.USER,
        name: currentUser?.name,
        displayName: currentUser?.displayName,
      };
      onArticleChange(article.id, ({ followers }) => ({
        followers: withFollower(followers, person, !isFollowing),
      }));
      showSuccessToast(
        t(
          isFollowing
            ? 'message.article-no-longer-followed'
            : 'message.article-now-followed'
        )
      );
    });

  return { vote, isFollowing, toggleVote, toggleFollow };
};
