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
import { FC, UIEvent } from 'react';
import { useTranslation } from 'react-i18next';
import { CATALOG_PICKER } from '../../../discovery/context-center/ArticlePage/ArticlePage.styles';
import { CATALOG_KIND_WORDS } from './catalogItem.constants';
import { CatalogKind, CatalogOption } from './catalogItem.types';
import CatalogOptionRow from './CatalogOptionRow';
import { useCatalogPicker } from './useCatalogPicker';

interface CatalogOptionListProps {
  id: string;
  kind: CatalogKind;
  chosenId?: string;
  picker: ReturnType<typeof useCatalogPicker>;
  onPick: (option: CatalogOption) => void;
}

/** How near the end of the list, in pixels, the next page is loaded. */
const LOAD_AHEAD = 150;

const useGroups = (
  kind: CatalogKind,
  { query, used, others, total }: ReturnType<typeof useCatalogPicker>
) => {
  const { t } = useTranslation();
  let othersName = t('label.suggested');
  if (query) {
    othersName = t('label.count-result', {
      count: total,
      formattedCount: total.toLocaleString(),
    });
  } else if (used.length > 0) {
    othersName = t(CATALOG_KIND_WORDS[kind].all);
  }

  return [
    { name: t('label.used-in-this-article'), options: used, first: 0 },
    { name: othersName, options: others, first: used.length },
  ].filter(({ options }) => options.length > 0);
};

/** Says why there is nothing to choose, once that is known. */
const ListNote: FC<{ picker: ReturnType<typeof useCatalogPicker> }> = ({
  picker: { error, isCurrent, isLoading, query },
}) => {
  const { t } = useTranslation();
  let note = t('message.nothing-in-catalog-matches', { query });
  if (error) {
    note = t('message.catalog-search-failed');
  } else if (isLoading || !isCurrent) {
    note = t('label.loading');
  } else if (!query) {
    note = t('message.nothing-to-choose-from');
  }

  return <output className={CATALOG_PICKER.note}>{note}</output>;
};

const CatalogOptionList: FC<CatalogOptionListProps> = ({
  id,
  kind,
  chosenId,
  picker,
  onPick,
}) => {
  const { t } = useTranslation();
  const groups = useGroups(kind, picker);

  const loadNearEnd = ({ currentTarget }: UIEvent<HTMLElement>) => {
    const { scrollHeight, scrollTop, clientHeight } = currentTarget;
    if (scrollHeight - scrollTop - clientHeight < LOAD_AHEAD) {
      picker.loadMore();
    }
  };

  return (
    <>
      {/* eslint-disable-next-line jsx-a11y/prefer-tag-over-role -- a select cannot hold these rows */}
      <Box
        aria-label={t(CATALOG_KIND_WORDS[kind].search)}
        className={CATALOG_PICKER.list}
        direction="col"
        id={id}
        role="listbox"
        tabIndex={-1}
        onScroll={loadNearEnd}>
        {groups.map(({ name, options, first }) => (
          // eslint-disable-next-line jsx-a11y/prefer-tag-over-role -- a part of the listbox above
          <Box aria-label={name} direction="col" key={name} role="group">
            <div aria-hidden="true" className={CATALOG_PICKER.group}>
              {name}
            </div>
            {options.map((option, index) => (
              <CatalogOptionRow
                id={`${id}-${option.id}`}
                isActive={first + index === picker.activeIndex}
                isChosen={option.id === chosenId}
                key={option.id}
                option={option}
                query={picker.query}
                onHover={() => picker.setActive(first + index)}
                onPick={() => onPick(option)}
              />
            ))}
          </Box>
        ))}
      </Box>
      {groups.length === 0 && <ListNote picker={picker} />}
    </>
  );
};

export default CatalogOptionList;
