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
  ArticleComment,
  ArticlePage as ArticleIcon,
  QuickLink as QuickLinkIcon,
} from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import {
  ARTICLE_ANCHOR_PROPS,
  QUICK_LINK_ANCHOR_PROPS,
} from '../../../../constants/KnowledgeCenter.constant';
import {
  KnowledgePage,
  PageType,
  QuickLink,
  RecentViewedKnowledgePage,
} from '../../../../interface/knowledge-center.interface';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import { getArticlesListHref } from '../../../../utils/ContextCenterMenuUtils';
import { getShortRelativeTime } from '../../../../utils/date-time/DateTimeUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getKnowledgePageName } from '../../../../utils/KnowledgePagePureUtils';
import { addToKnowledgeCenterRecentViewed } from '../../../../utils/KnowledgePageUtils';
import { getSafeHttpUrl } from '../../../../utils/StringUtils';
import { ArticlePlace } from './articlePlace.utils';
import { ARTICLES_LIST_STYLES } from './ArticlesList.styles';
import ArticleStatusTag from './ArticleStatusTag';
import QuickLinkEditButton from './QuickLinkEditButton';

const FolderCell: FC<{ place?: ArticlePlace }> = ({ place }) => {
  const { t } = useTranslation();
  const folder = place?.folders.at(-1);
  // Nothing is said about the folder until it is known.
  const noFolder = place ? t('label.no-folder') : '';

  return folder ? (
    <Link
      className={ARTICLES_LIST_STYLES.folder}
      data-testid="folder-name"
      to={getArticlesListHref(contextCenterClassBase.getArticlesListPath(), {
        parent: folder.fqn,
      })}>
      {place?.folders.map(({ name }) => name).join(' / ')}
    </Link>
  ) : (
    <span data-testid="folder-name">{noFolder}</span>
  );
};

/** A quick link leads out of the app, so opening it is remembered here. */
const NameLink: FC<{ article: KnowledgePage }> = ({ article }) => {
  const { t } = useTranslation();
  const isQuickLink = article.pageType === PageType.QUICK_LINK;
  const anchorProps = isQuickLink
    ? QUICK_LINK_ANCHOR_PROPS
    : ARTICLE_ANCHOR_PROPS;

  return (
    <Link
      className={ARTICLES_LIST_STYLES.name}
      data-testid="article-name"
      rel={anchorProps.rel}
      target={anchorProps.target}
      to={
        isQuickLink
          ? getSafeHttpUrl((article.page as QuickLink).url) ?? '#'
          : contextCenterClassBase.getArticlePath(article.fullyQualifiedName)
      }
      onClick={() =>
        isQuickLink &&
        addToKnowledgeCenterRecentViewed(article as RecentViewedKnowledgePage)
      }>
      {getKnowledgePageName(article, t)}
    </Link>
  );
};

interface ArticleTableRowProps {
  article: KnowledgePage;
  isSelected: boolean;
  /** The comments and suggestions that wait for a decision. */
  openReviewCount?: number;
  place?: ArticlePlace;
  onQuickLinkChanged: () => void;
  onToggle: (id: string) => void;
}

const ArticleTableRow: FC<ArticleTableRowProps> = ({
  article,
  isSelected,
  openReviewCount,
  place,
  onQuickLinkChanged,
  onToggle,
}) => {
  const { t } = useTranslation();
  const isQuickLink = article.pageType === PageType.QUICK_LINK;
  const Icon = isQuickLink ? QuickLinkIcon : ArticleIcon;
  const { cell } = ARTICLES_LIST_STYLES;

  return (
    <tr
      className={ARTICLES_LIST_STYLES.row}
      data-testid={`article-row-${article.id}`}>
      <td className={cell}>
        <input
          aria-label={t('label.select-entity', {
            entity: getKnowledgePageName(article, t),
          })}
          checked={isSelected}
          className={ARTICLES_LIST_STYLES.check}
          data-testid="article-checkbox"
          type="checkbox"
          onChange={() => onToggle(article.id)}
        />
      </td>
      <th className={cell} scope="row">
        <span className={ARTICLES_LIST_STYLES.nameCell}>
          <Icon className={ARTICLES_LIST_STYLES.icon} size={17} />
          <NameLink article={article} />
          {place?.parentName && (
            <span className={ARTICLES_LIST_STYLES.parent}>
              {t('label.in-entity', { entity: place.parentName })}
            </span>
          )}
          {openReviewCount ? (
            <span
              className={ARTICLES_LIST_STYLES.openCount}
              data-testid="open-review-count">
              <ArticleComment size={14} />
              <span aria-hidden>{openReviewCount}</span>
              <span className="tw:sr-only">
                {t('label.comments-with-count', { count: openReviewCount })}
              </span>
            </span>
          ) : null}
          {isQuickLink && (
            <QuickLinkEditButton
              quickLink={article}
              onSaved={onQuickLinkChanged}
            />
          )}
        </span>
      </th>
      <td className={cell}>
        <FolderCell place={place} />
      </td>
      <td className={cell}>
        {article.owners?.map((owner) => getEntityName(owner)).join(', ')}
      </td>
      <td className={cell}>
        {!isQuickLink && <ArticleStatusTag article={article} />}
      </td>
      <td className={cell}>{getShortRelativeTime(article.updatedAt)}</td>
    </tr>
  );
};

export default ArticleTableRow;
