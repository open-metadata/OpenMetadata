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
  ArticleAdd,
  ArticlePage as ArticlePageIcon,
} from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { usePermissionProvider } from '../../../../context/PermissionProvider/PermissionProvider';
import { EntityType } from '../../../../enums/entity.enum';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { useCreateArticle } from '../../../../hooks/useCreateArticle';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getDerivedPermissionFlags } from '../../../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../../../utils/PermissionsUtils';
import {
  ARTICLE_BUTTON,
  ARTICLE_END,
  ARTICLE_STYLES,
} from './ArticlePage.styles';
import { useSubArticles } from './useSubArticles';

interface SubArticlesProps {
  article: KnowledgePage;
  /** Whether to offer the first sub-article while there is none. */
  isOfferedEmpty: boolean;
}

/** The articles under this one that the reader may open, and a way to add one. */
const SubArticles: FC<SubArticlesProps> = ({ article, isOfferedEmpty }) => {
  const { t } = useTranslation();
  const { permissions } = usePermissionProvider();
  const { createArticle, isCreating } = useCreateArticle();
  const subArticles = useSubArticles(article) ?? [];

  const { canCreate } = getDerivedPermissionFlags(
    permissions?.[ResourceEntity.KNOWLEDGE_PAGE] ?? DEFAULT_ENTITY_PERMISSION
  );
  const canAdd = !article.deleted && canCreate;

  if (subArticles.length === 0 && !(canAdd && isOfferedEmpty)) {
    return null;
  }

  const addSubArticle = () =>
    void createArticle({
      parent: { id: article.id, type: EntityType.KNOWLEDGE_PAGE },
    });

  return (
    <section
      aria-label={t('label.sub-article-plural')}
      className={ARTICLE_END.section}>
      <p className={`${ARTICLE_STYLES.meta} tw:mb-2`}>
        {t('label.sub-article-plural')}
      </p>
      <div className="tw:flex tw:flex-wrap tw:items-center tw:gap-2">
        {subArticles.map((page) => (
          <Link
            className={ARTICLE_END.link}
            key={page.id}
            to={contextCenterClassBase.getArticlePath(page.fullyQualifiedName)}>
            <ArticlePageIcon size={14} />
            {getEntityName(page) || t('label.untitled')}
          </Link>
        ))}
        {canAdd && (
          <button
            className={ARTICLE_BUTTON.quietSmall}
            disabled={isCreating}
            type="button"
            onClick={addSubArticle}>
            <ArticleAdd size={14} />
            {t('label.add-sub-article')}
          </button>
        )}
      </div>
    </section>
  );
};

export default SubArticles;
