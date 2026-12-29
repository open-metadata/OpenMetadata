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
  ArticleExpand,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { FC, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityStatus } from '../../../../generated/entity/data/page';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { patchKnowledgePage } from '../../../../rest/knowledgeCenterAPI';
import { showErrorToast } from '../../../../utils/ToastUtils';
import {
  ARTICLE_STATUSES,
  ARTICLE_STATUS_LABELS,
} from '../ArticlesList/ArticlesList.constants';
import { getArticleStatus } from '../ArticlesList/articleStatus.utils';
import { ARTICLE_STATUS, ARTICLE_TAG } from './ArticlePage.styles';
import { ArticleChange } from './ArticlePage.types';
import { useIsStatusSetByPeople } from './useStatusOwner';

interface ArticleStatusProps {
  article: KnowledgePage;
  /** Whether there is text that is not published yet. */
  hasDraft: boolean;
  /** The suggestions that were accepted into the draft. */
  acceptedCount: number;
  canEdit: boolean;
  onArticleChange: ArticleChange;
}

const TAG_CLASS_NAMES: Partial<Record<EntityStatus, string>> = {
  [EntityStatus.Approved]: ARTICLE_TAG.approved,
  [EntityStatus.InReview]: ARTICLE_TAG.waiting,
  [EntityStatus.Draft]: ARTICLE_TAG.info,
};

/** Text that is not published yet is a draft, whatever was approved before it. */
const getShownStatus = (article: KnowledgePage, hasDraft: boolean) => {
  const status = getArticleStatus(article);

  return hasDraft && status === EntityStatus.Approved
    ? EntityStatus.Draft
    : status;
};

/** The status of an article, which people pick here unless a workflow sets it. */
const ArticleStatus: FC<ArticleStatusProps> = ({
  article,
  hasDraft,
  acceptedCount,
  canEdit,
  onArticleChange,
}) => {
  const { t } = useTranslation();
  const [isSaving, setIsSaving] = useState(false);
  const isSetByPeople = useIsStatusSetByPeople(canEdit);
  const status = getShownStatus(article, hasDraft);
  const getLabel = (item: EntityStatus) => {
    const label = ARTICLE_STATUS_LABELS[item];

    return label ? t(label) : item;
  };

  const change = async (next: EntityStatus) => {
    setIsSaving(true);
    try {
      const { entityStatus, version } = await patchKnowledgePage(
        article.id,
        compare({ entityStatus: article.entityStatus }, { entityStatus: next })
      );
      onArticleChange(article.id, () => ({ entityStatus, version }));
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsSaving(false);
    }
  };

  const canPick = canEdit && isSetByPeople;

  return (
    <span
      className={`${TAG_CLASS_NAMES[status] ?? ARTICLE_TAG.failed} ${
        canPick ? ARTICLE_STATUS.pickable : ''
      }`}>
      {status === EntityStatus.Approved && <ArticleCheck size={13} />}
      <span aria-hidden={canPick}>
        {status === EntityStatus.Draft && acceptedCount > 0
          ? t('label.draft-with-accepted-count', { count: acceptedCount })
          : getLabel(status)}
      </span>
      {canPick && (
        <>
          <ArticleExpand size={12} />
          <select
            aria-label={t('label.status')}
            className={ARTICLE_STATUS.select}
            disabled={isSaving}
            value={status}
            onChange={(event) => change(event.target.value as EntityStatus)}>
            {ARTICLE_STATUSES.map((item) => (
              <option
                // What is not published yet has nothing to approve.
                disabled={hasDraft && item === EntityStatus.Approved}
                key={item}
                value={item}>
                {getLabel(item)}
              </option>
            ))}
          </select>
        </>
      )}
    </span>
  );
};

export default ArticleStatus;
