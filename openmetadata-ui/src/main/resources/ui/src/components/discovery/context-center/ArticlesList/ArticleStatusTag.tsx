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
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityStatus } from '../../../../generated/entity/data/page';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { ARTICLE_TAG } from '../ArticlePage/ArticlePage.styles';
import { ARTICLE_STATUS_LABELS } from './ArticlesList.constants';
import { getArticleStatus } from './articleStatus.utils';

const TAG_CLASS_NAMES: Partial<Record<EntityStatus, string>> = {
  [EntityStatus.Approved]: ARTICLE_TAG.approved,
  [EntityStatus.InReview]: ARTICLE_TAG.waiting,
  [EntityStatus.Draft]: ARTICLE_TAG.info,
};

const ArticleStatusTag: FC<{ article: KnowledgePage }> = ({ article }) => {
  const { t } = useTranslation();
  const status = getArticleStatus(article);
  const label = ARTICLE_STATUS_LABELS[status];

  return (
    <span
      className={TAG_CLASS_NAMES[status] ?? ARTICLE_TAG.failed}
      data-testid="article-status">
      {label ? t(label) : status}
    </span>
  );
};

export default ArticleStatusTag;
