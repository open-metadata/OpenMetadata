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
import { ArticleExitFullPage } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { FC, Fragment } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { ARTICLE_BUTTON, ARTICLE_STYLES } from './ArticlePage.styles';
import { ArticleCrumb } from './ArticlePage.types';

interface ArticlePlaceProps {
  name: string;
  crumbs: ArticleCrumb[];
  isMaximized: boolean;
  onExit: () => void;
}

/** Where the open article is: its breadcrumb, or its name and the way out of the full page. */
const ArticlePlace: FC<ArticlePlaceProps> = ({
  name,
  crumbs,
  isMaximized,
  onExit,
}) => {
  const { t } = useTranslation();

  return isMaximized ? (
    <>
      <button
        aria-keyshortcuts="Escape"
        className={ARTICLE_BUTTON.quiet}
        type="button"
        onClick={onExit}>
        <ArticleExitFullPage size={16} />
        {t('label.exit')}
      </button>
      <span className="tw:min-w-0 tw:truncate tw:font-medium tw:text-article-text-secondary">
        {name}
      </span>
    </>
  ) : (
    <nav
      aria-label={t('label.breadcrumb')}
      className="tw:flex tw:min-w-0 tw:items-center tw:gap-2">
      {crumbs.map((crumb, index) => (
        <Fragment key={crumb.key}>
          {index > 0 && (
            <span aria-hidden="true" className={ARTICLE_STYLES.meta}>
              /
            </span>
          )}
          <Link
            className={classNames(
              ARTICLE_STYLES.crumb,
              crumb.isParentArticle &&
                'tw:max-w-[170px] tw:min-w-16 tw:truncate'
            )}
            to={crumb.href}>
            {crumb.label}
          </Link>
        </Fragment>
      ))}
    </nav>
  );
};

export default ArticlePlace;
