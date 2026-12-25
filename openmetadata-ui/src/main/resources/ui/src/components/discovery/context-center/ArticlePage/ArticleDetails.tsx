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

import { FC, Fragment, ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityReference } from '../../../../generated/entity/type';
import { TagSource } from '../../../../generated/type/tagLabel';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import {
  getTagsWithoutTier,
  getTierTags,
} from '../../../../utils/TablePureUtils';
import { ARTICLE_STYLES, ARTICLE_TAG } from './ArticlePage.styles';
import { getDataAssets } from './ArticlePage.utils';

const joinNames = (references: EntityReference[] = []) =>
  references.map(getEntityName).join(', ');

const ArticleDetails: FC<{ article: KnowledgePage }> = ({ article }) => {
  const { t } = useTranslation();
  const tags = getTagsWithoutTier(article.tags ?? []);
  const classificationTags = tags.filter(
    ({ source }) => source !== TagSource.Glossary
  );
  const terms = tags.filter(({ source }) => source === TagSource.Glossary);
  const domains = joinNames(article.domains);

  const rows: Array<{ label: string; value: ReactNode }> = [
    { label: t('label.domain'), value: domains || t('label.no-domain') },
    {
      label: t('label.who-can-see-it'),
      value: domains
        ? t('label.only-name', { name: domains })
        : t('message.everyone-no-domain-set'),
    },
    { label: t('label.owner'), value: joinNames(article.owners) },
    { label: t('label.reviewer-plural'), value: joinNames(article.reviewers) },
    {
      label: t('label.tag-plural'),
      value: classificationTags.length > 0 && (
        <span className="tw:flex tw:flex-wrap tw:gap-1">
          {classificationTags.map((tag) => (
            <span className={ARTICLE_TAG.info} key={tag.tagFQN}>
              {getEntityName(tag)}
            </span>
          ))}
        </span>
      ),
    },
    {
      label: t('label.article-data-assets'),
      value: getDataAssets(article)
        .map((asset) => asset.fullyQualifiedName ?? getEntityName(asset))
        .join(', '),
    },
    {
      label: t('label.tier'),
      value: getEntityName(getTierTags(article.tags ?? [])),
    },
    {
      label: t('label.article-glossary-terms'),
      value: terms.map(getEntityName).join(', '),
    },
    {
      label: t('label.article-data-products'),
      value: joinNames(article.dataProducts),
    },
  ];

  return (
    <dl className={ARTICLE_STYLES.details} data-testid="article-details">
      {rows.map(({ label, value }) => (
        <Fragment key={label}>
          <dt className="tw:py-[5px] tw:font-normal tw:text-article-text-muted">
            {label}
          </dt>
          <dd
            className={
              value
                ? 'tw:m-0 tw:py-[5px] tw:wrap-anywhere'
                : 'tw:m-0 tw:py-[5px] tw:text-article-text-muted'
            }>
            {value || t('label.empty')}
          </dd>
        </Fragment>
      ))}
    </dl>
  );
};

export default ArticleDetails;
