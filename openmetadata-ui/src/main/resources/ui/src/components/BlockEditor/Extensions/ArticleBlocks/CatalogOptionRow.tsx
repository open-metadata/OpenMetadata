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

import { Box } from '@openmetadata/ui-core-components';
import {
  ArticleCheck,
  ArticleEnter,
} from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { CATALOG_PICKER } from '../../../discovery/context-center/ArticlePage/ArticlePage.styles';
import { splitHighlight } from '../../../platform/ai-shell/GlobalSearch/GlobalSearch.utils';
import { CatalogOption } from './catalogItem.types';
import CatalogItemIcon from './CatalogItemIcon';

interface CatalogOptionRowProps {
  id: string;
  option: CatalogOption;
  query: string;
  /** The one Enter picks. */
  isActive: boolean;
  /** The one the block shows now. */
  isChosen: boolean;
  onHover: () => void;
  onPick: () => void;
}

const CatalogOptionRow: FC<CatalogOptionRowProps> = ({
  id,
  option,
  query,
  isActive,
  isChosen,
  onHover,
  onPick,
}) => (
  // eslint-disable-next-line jsx-a11y/prefer-tag-over-role -- a row of a listbox that is not a select
  <Box
    aria-selected={isActive}
    className={isActive ? CATALOG_PICKER.rowOn : CATALOG_PICKER.row}
    id={id}
    role="option"
    tabIndex={-1}
    onClick={onPick}
    onMouseMove={onHover}>
    <span className={CATALOG_PICKER.rowIcon}>
      <CatalogItemIcon size={16} type={option.entityType} />
    </span>
    <span className="tw:min-w-0 tw:flex-1">
      <span className={CATALOG_PICKER.rowName}>
        <span className="tw:min-w-0 tw:truncate">
          {splitHighlight(option.name, query).map(({ text, isMatch, offset }) =>
            isMatch ? (
              <span className={CATALOG_PICKER.match} key={offset}>
                {text}
              </span>
            ) : (
              text
            )
          )}
        </span>
        {option.chips.map((chip) => (
          <span className={CATALOG_PICKER.chip} key={chip}>
            {chip}
          </span>
        ))}
      </span>
      <span className={CATALOG_PICKER.detail}>{option.detail}</span>
    </span>
    {isChosen && (
      <ArticleCheck
        aria-hidden="true"
        className="tw:flex-none tw:text-article-brand"
        size={16}
      />
    )}
    {option.value && (
      <span className={CATALOG_PICKER.value}>{option.value}</span>
    )}
    {isActive && (
      <span aria-hidden="true" className={CATALOG_PICKER.key}>
        <ArticleEnter size={13} />
      </span>
    )}
  </Box>
);

export default CatalogOptionRow;
