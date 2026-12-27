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
import { ArticleClose } from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { formatNumberWithComma } from '../../../../utils/NumberUtils';
import { ARTICLES_LIST_STYLES } from './ArticlesList.styles';
import { ActiveArticlesFilter } from './useArticlesFilters';

interface ActiveArticlesFiltersProps {
  filters: ActiveArticlesFilter[];
  /** How many articles are left, once something narrows the list. */
  resultCount?: number;
}

/** What the list is narrowed to; each part can be taken away. */
const ActiveArticlesFilters: FC<ActiveArticlesFiltersProps> = ({
  filters,
  resultCount,
}) => {
  const { t } = useTranslation();

  return (
    <div
      className={ARTICLES_LIST_STYLES.activeRow}
      data-testid="active-filters">
      <output className={ARTICLES_LIST_STYLES.count}>
        {resultCount === undefined
          ? ''
          : t('label.count-result', {
              count: resultCount,
              formattedCount: formatNumberWithComma(resultCount),
            })}
      </output>
      {filters.map(({ id, label, onRemove }) => (
        <button
          aria-label={`${t('label.remove-filter')}: ${label}`}
          className={ARTICLES_LIST_STYLES.pill}
          key={id}
          type="button"
          onClick={onRemove}>
          {label}
          <ArticleClose size={13} />
        </button>
      ))}
    </div>
  );
};

export default ActiveArticlesFilters;
