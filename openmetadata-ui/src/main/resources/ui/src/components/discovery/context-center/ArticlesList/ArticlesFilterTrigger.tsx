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
import { ARTICLES_LIST_STYLES } from './ArticlesList.styles';

interface ArticlesFilterTriggerProps {
  label: string;
  /** What is picked in the filter; one shows by name, more show as a number. */
  selected: { label: string }[];
}

/** The button that opens a filter of the Articles list. */
const ArticlesFilterTrigger: FC<ArticlesFilterTriggerProps> = ({
  label,
  selected,
}) => {
  const text =
    selected.length === 1 ? selected[0].label : `${label} (${selected.length})`;

  return (
    <button
      aria-haspopup="menu"
      aria-label={selected.length > 0 ? `${label}: ${text}` : undefined}
      className={ARTICLES_LIST_STYLES.filter}
      data-testid={`search-dropdown-${label}`}
      type="button">
      <span className="tw:max-w-40 tw:truncate">
        {selected.length > 0 ? text : label}
      </span>
      <ArticleExpand className={ARTICLES_LIST_STYLES.filterIcon} size={12} />
    </button>
  );
};

export default ArticlesFilterTrigger;
