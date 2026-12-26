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

import { useTranslation } from 'react-i18next';
import { ExploreQuickFilterField } from '../../../../interface/quickFilter.interface';
import { useNarrowingFields } from '../EmptyList/useNarrowingFields';
import { WayOut } from '../EmptyList/useWaysOut';
import { DocumentsListFilters, getDocumentsSearch } from './useDocumentsList';

interface DocumentsWaysOutInput extends DocumentsListFilters {
  /** Name of the folder the list is narrowed to. */
  folder?: string;
  onLeaveFolder: () => void;
  onQuickFiltersChange: (quickFilters: ExploreQuickFilterField[]) => void;
  onSearchChange: (text: string) => void;
}

/** What narrows the Documents list, each with the search the list would do without it. */
export const useDocumentsWaysOut = ({
  folder,
  folderId,
  quickFilters,
  searchText,
  onLeaveFolder,
  onQuickFiltersChange,
  onSearchChange,
}: DocumentsWaysOutInput) => {
  const { t } = useTranslation();
  const now = { folderId, quickFilters, searchText };
  const fields = useNarrowingFields(quickFilters);
  const isSearchOrFilter = fields.length > 0 || Boolean(searchText);

  const candidates: WayOut[] = [
    ...fields.map(({ id, label, without }) => ({
      id,
      label,
      request: getDocumentsSearch({ ...now, quickFilters: without }),
      remove: () => onQuickFiltersChange(without),
    })),
    folder && isSearchOrFilter
      ? {
          id: 'folder',
          label: `${t('label.folder-lowercase')}: ${folder}`,
          request: getDocumentsSearch({ ...now, folderId: undefined }),
          remove: onLeaveFolder,
        }
      : [],
    searchText && fields.length > 0
      ? {
          id: 'search',
          label: `${t('label.search-lowercase')}: “${searchText}”`,
          request: getDocumentsSearch({ ...now, searchText: '' }),
          remove: () => onSearchChange(''),
        }
      : [],
  ].flat();

  return {
    candidates,
    folderRequest:
      folder && isSearchOrFilter
        ? getDocumentsSearch({ folderId, quickFilters: [], searchText: '' })
        : undefined,
  };
};
