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
import { ArticleExpand } from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { formatNumberWithComma } from '../../../../utils/NumberUtils';
import { ARTICLE_BUTTON } from '../ArticlePage/ArticlePage.styles';
import { ARTICLES_PAGE_SIZES } from './ArticlesList.constants';
import { ARTICLES_LIST_STYLES } from './ArticlesList.styles';
import { getPagerItems } from './articlesPager.utils';
import { ArticlesListState } from './useArticlesList';

interface ArticlesPagerProps {
  list: Pick<
    ArticlesListState,
    | 'page'
    | 'pageSize'
    | 'total'
    | 'totalPages'
    | 'onPageChange'
    | 'onPageSizeChange'
  >;
}

const ArticlesPager: FC<ArticlesPagerProps> = ({ list }) => {
  const { t } = useTranslation();
  const { page, pageSize, total, totalPages } = list;
  const goTo = (next: number) => void list.onPageChange(next);

  return (
    <nav
      aria-label={t('label.page-plural')}
      className={ARTICLES_LIST_STYLES.pager}
      data-testid="articles-pager">
      <span className={ARTICLES_LIST_STYLES.range}>
        {t('label.range-of-total', {
          from: formatNumberWithComma((page - 1) * pageSize + 1),
          to: formatNumberWithComma(Math.min(page * pageSize, total)),
          total: formatNumberWithComma(total),
        })}
      </span>
      <span className={ARTICLES_LIST_STYLES.pageSize}>
        <select
          aria-label={t('label.rows-per-page')}
          className={ARTICLES_LIST_STYLES.pageSizeSelect}
          value={pageSize}
          onChange={(event) =>
            list.onPageSizeChange(Number(event.target.value))
          }>
          {ARTICLES_PAGE_SIZES.map((size) => (
            <option key={size} value={size}>
              {t('label.number-per-page', { number: size })}
            </option>
          ))}
        </select>
        <ArticleExpand
          className={ARTICLES_LIST_STYLES.pageSizeIcon}
          size={12}
        />
      </span>
      <span className="tw:flex-1" />
      <button
        className={ARTICLE_BUTTON.quietSmall}
        disabled={page <= 1}
        type="button"
        onClick={() => goTo(page - 1)}>
        {t('label.previous')}
      </button>
      {getPagerItems(page, totalPages).map((item) =>
        'page' in item ? (
          <button
            aria-current={item.page === page ? 'page' : undefined}
            aria-label={t('label.page-number', { number: item.page })}
            className={
              item.page === page
                ? ARTICLES_LIST_STYLES.pageNumberOn
                : ARTICLES_LIST_STYLES.pageNumber
            }
            key={item.page}
            type="button"
            onClick={() => goTo(item.page)}>
            {formatNumberWithComma(item.page)}
          </button>
        ) : (
          <span
            aria-hidden
            className={`tw:opacity-55 ${ARTICLES_LIST_STYLES.pageNumber}`}
            key={`gap-${item.gapBefore}`}>
            …
          </span>
        )
      )}
      <button
        className={ARTICLE_BUTTON.quietSmall}
        disabled={page >= totalPages}
        type="button"
        onClick={() => goTo(page + 1)}>
        {t('label.next')}
      </button>
    </nav>
  );
};

export default ArticlesPager;
