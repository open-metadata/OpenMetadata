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
  ArticleLock,
  ArticlePage as ArticlePageIcon,
} from '@openmetadata/ui-core-components/icons';
import { useQueries } from '@tanstack/react-query';
import { AxiosError, HttpStatusCode } from 'axios';
import { FC, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { getKnowledgePageByFqn } from '../../../../rest/knowledgeCenterAPI';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getEncodedFqn } from '../../../../utils/StringUtils';
import { ARTICLE_END, ARTICLE_STYLES } from './ArticlePage.styles';
import { getLinkedArticles } from './linkedArticles.utils';

const isRefused = (error: unknown) =>
  (error as AxiosError | null)?.response?.status === HttpStatusCode.Forbidden;

interface LinkedArticlesProps {
  /** The full name of the article the text belongs to. */
  articleName: string;
  text: string;
}

/** The articles the text links to. One the reader may not open is listed without its name. */
const LinkedArticles: FC<LinkedArticlesProps> = ({ articleName, text }) => {
  const { t } = useTranslation();
  const names = useMemo(
    () => getLinkedArticles(text, articleName),
    [articleName, text]
  );
  const linked = useQueries({
    queries: names.map((name) => ({
      queryKey: ['article-link', name],
      queryFn: () => getKnowledgePageByFqn(getEncodedFqn(name)),
      retry: false,
    })),
  })
    .map(({ data, error }, index) => ({ name: names[index], data, error }))
    .filter(({ data, error }) => data || isRefused(error));

  if (linked.length === 0) {
    return null;
  }

  return (
    <section
      aria-label={t('label.linked-article-plural')}
      className={ARTICLE_END.section}>
      <p className={`${ARTICLE_STYLES.meta} tw:mb-2`}>
        {t('label.linked-article-plural')}
      </p>
      <div className="tw:flex tw:flex-wrap tw:items-center tw:gap-2">
        {linked.map(({ name, data }) =>
          data ? (
            <Link
              className={ARTICLE_END.link}
              key={name}
              to={contextCenterClassBase.getArticlePath(
                data.fullyQualifiedName
              )}>
              <ArticlePageIcon size={14} />
              {getEntityName(data) || t('label.untitled')}
            </Link>
          ) : (
            <span className={ARTICLE_END.locked} key={name}>
              <ArticleLock size={14} />
              {t('label.article-in-another-domain')}
            </span>
          )
        )}
      </div>
    </section>
  );
};

export default LinkedArticles;
