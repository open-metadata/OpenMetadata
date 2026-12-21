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
  ButtonUtility,
  TreeSelect,
  TreeSelectDataFetcher,
  TreeSelectNode,
} from '@openmetadata/ui-core-components';
import { Edit01, Plus } from '@openmetadata/ui-core-components/icons';
import axios, { AxiosError } from 'axios';
import { isEmpty } from 'lodash';
import { useCallback } from 'react';
import { useTranslation } from 'react-i18next';
import { PAGE_SIZE } from '../../../constants/constants';
import { searchQuery } from '../../../rest/searchAPI';
import { escapeESReservedCharacters } from '../../../utils/StringUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import { ContextLinkPickerProps } from './ContextLinkPicker.interface';

/** Links Context Center items (articles, documents) to the asset whose page shows them. */
const ContextLinkPicker = <T,>({
  entityLabel,
  searchIndex,
  value,
  toNode,
  onChange,
  dataTestId,
  triggerDataTestId,
  popoverClassName,
}: ContextLinkPickerProps<T>) => {
  const { t } = useTranslation();

  const fetchOptions: TreeSelectDataFetcher<T> = useCallback(
    async ({ searchTerm, after }) => {
      // The search API pages by number, so the cursor is the next page number.
      const pageNumber = Number(after ?? 1);
      try {
        const response = await searchQuery({
          query: searchTerm
            ? `*${escapeESReservedCharacters(searchTerm)}*`
            : '*',
          pageNumber,
          pageSize: PAGE_SIZE,
          searchIndex,
        });
        const total = response.hits.total.value;
        const hits = response.hits.hits;
        const hasMore = (pageNumber - 1) * PAGE_SIZE + hits.length < total;

        return {
          nodes: hits.map(({ _source }) => toNode(_source as unknown as T)),
          hasMore,
          total,
          nextCursor: hasMore ? String(pageNumber + 1) : undefined,
        };
      } catch (error) {
        if (axios.isCancel(error)) {
          throw error;
        }
        showErrorToast(error as AxiosError);

        return { nodes: [] };
      }
    },
    [searchIndex, toNode]
  );

  const handleChange = (
    selected: TreeSelectNode<T>[] | TreeSelectNode<T> | null
  ) =>
    onChange(new Set(selected ? [selected].flat().map((node) => node.id) : []));

  const [editIcon, editTooltipKey] = isEmpty(value)
    ? [Plus, 'label.add-entity']
    : [Edit01, 'label.edit-entity'];

  return (
    <TreeSelect<T>
      multiple
      searchable
      commitMode="staged"
      data-testid={dataTestId}
      fetchData={fetchOptions}
      // The server already filtered; local re-filtering would hide matches.
      filterNode={() => true}
      noDataMessage={t('label.no-entity-available', { entity: entityLabel })}
      popoverClassName={popoverClassName}
      renderTrigger={({ toggle }) => (
        <ButtonUtility
          data-testid={triggerDataTestId}
          icon={editIcon}
          tooltip={t(editTooltipKey, { entity: entityLabel })}
          onClick={toggle}
        />
      )}
      searchPlaceholder={t('label.search-entity', { entity: entityLabel })}
      showExpandIcon={false}
      value={value}
      onChange={handleChange}
    />
  );
};

export default ContextLinkPicker;
