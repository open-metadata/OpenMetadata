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
import { Avatar } from '@openmetadata/ui-core-components';
import { Teams } from '@openmetadata/ui-core-components/icons';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useCallback, useMemo, useState } from 'react';
import { PAGE_SIZE_MEDIUM } from '../../../constants/constants';
import { EntityType } from '../../../enums/entity.enum';
import { SearchIndex } from '../../../enums/search.enum';
import { Domain } from '../../../generated/entity/domains/domain';
import { useDebouncedValue } from '../../../hooks/common/useDebouncedValue';
import { searchDomains } from '../../../rest/domainAPI';
import { searchQuery } from '../../../rest/searchAPI';
import { formatTeamsResponse } from '../../../utils/APIUtils';
import { getRandomColor } from '../../../utils/ColorUtils';
import { getEntityReferenceListFromEntities } from '../../../utils/EntityReferenceUtils';
import { getTermQuery } from '../../../utils/SearchPureUtils';
import { EntityReferenceOption } from '../AddGlossary/AddGlossary.interface';
import { toEntityReferenceOption } from '../AddGlossary/AddGlossary.utils';

const SEARCH_DEBOUNCE_MS = 250;
const OPTIONS_STALE_TIME_MS = 30_000;
const NO_OPTIONS: EntityReferenceOption[] = [];

const fetchUserOptions = async (
  searchText: string
): Promise<EntityReferenceOption[]> => {
  const response = await searchQuery({
    pageNumber: 1,
    pageSize: PAGE_SIZE_MEDIUM,
    query: searchText,
    queryFilter: getTermQuery({ isBot: 'false' }),
    searchIndex: SearchIndex.USER,
    sortField: 'displayName.keyword',
    sortOrder: 'asc',
  });

  return response.hits.hits.map(({ _source: source }) => {
    const { color, backgroundColor, character } = getRandomColor(
      source.displayName ?? source.name ?? ''
    );

    return {
      ...toEntityReferenceOption({
        id: source.id,
        type: EntityType.USER,
        name: source.name,
        displayName: source.displayName,
        fullyQualifiedName: source.fullyQualifiedName,
      }),
      icon: (
        <Avatar
          initials={character}
          size="xs"
          src={source.profile?.images?.image ?? undefined}
          style={{ color, backgroundColor }}
        />
      ),
    };
  });
};

const fetchTeamOptions = async (
  searchText: string
): Promise<EntityReferenceOption[]> => {
  const response = await searchQuery({
    pageNumber: 1,
    pageSize: PAGE_SIZE_MEDIUM,
    query: searchText,
    queryFilter: getTermQuery({}, 'must', undefined, {
      matchTerms: { teamType: 'Group' },
    }),
    searchIndex: SearchIndex.TEAM,
    sortField: 'displayName.keyword',
    sortOrder: 'asc',
  });

  return getEntityReferenceListFromEntities(
    formatTeamsResponse(response.hits.hits),
    EntityType.TEAM
  ).map((reference) => ({
    ...toEntityReferenceOption(reference),
    icon: <Avatar placeholderIcon={Teams} size="xs" />,
  }));
};

export interface EntityReferencePicker {
  options: EntityReferenceOption[];
  onFocus: () => void;
  onSearchChange: (searchText: string) => void;
  /** Covers the search debounce too, so the field shows loading from the keystroke. */
  isFetching: boolean;
}

export interface PickerFieldProps {
  entityLabel: string;
  isLoading: boolean;
  onFocus: () => void;
  onSearchChange: (searchText: string) => void;
  options: EntityReferenceOption[];
}

export interface SearchEntityReferencePicker extends EntityReferencePicker {
  isPlaceholderData: boolean;
  error: Error | null;
  refetch: () => Promise<unknown>;
}

const fetchUserTeamOptions = async (
  searchText: string
): Promise<EntityReferenceOption[]> => {
  const [users, teams] = await Promise.all([
    fetchUserOptions(searchText),
    fetchTeamOptions(searchText),
  ]);

  return [...users, ...teams];
};

const fetchDomainOptions = async (
  searchText: string
): Promise<EntityReferenceOption[]> => {
  const domains: Domain[] = await searchDomains(searchText, 1);

  return domains.map((domain) =>
    toEntityReferenceOption({
      id: domain.id,
      type: EntityType.DOMAIN,
      name: domain.name,
      displayName: domain.displayName,
      fullyQualifiedName: domain.fullyQualifiedName,
    })
  );
};

/** One query per search text, so a slow older search can never overwrite newer results. */
const useSearchPicker = (
  queryKey: string,
  fetchOptions: (searchText: string) => Promise<EntityReferenceOption[]>,
  scope?: string
): SearchEntityReferencePicker => {
  const [isActive, setIsActive] = useState(false);
  const [searchText, setSearchText] = useState('');
  const debouncedSearchText = useDebouncedValue(searchText, SEARCH_DEBOUNCE_MS);

  const query = useQuery({
    queryKey: ['glossary-form', queryKey, debouncedSearchText, scope],
    queryFn: () => fetchOptions(debouncedSearchText),
    enabled: isActive,
    staleTime: OPTIONS_STALE_TIME_MS,
    // Keeps the last list on screen while the next search is in flight.
    placeholderData: keepPreviousData,
  });

  const options = query.data ?? NO_OPTIONS;
  const isFetching = query.isFetching || searchText !== debouncedSearchText;
  const { isPlaceholderData, error, refetch } = query;

  const onFocus = useCallback(() => setIsActive(true), []);

  // Stable identity, so field configs memoized on the picker stay memoized.
  return useMemo(
    () => ({
      options,
      onFocus,
      onSearchChange: setSearchText,
      isFetching,
      isPlaceholderData,
      error,
      refetch,
    }),
    [options, onFocus, isFetching, isPlaceholderData, error, refetch]
  );
};

/** Users and teams, for an owners or reviewers picker. */
/** The `getField` props that wire a picker to an async select; `entityLabel` is a plural noun. */
export const getPickerFieldProps = (
  { options, onFocus, onSearchChange, isFetching }: EntityReferencePicker,
  entityLabel: string
): PickerFieldProps => ({
  entityLabel,
  isLoading: isFetching,
  onFocus,
  onSearchChange,
  options,
});

export const useUserTeamOptions = (scope?: string) =>
  useSearchPicker('user-team-options', fetchUserTeamOptions, scope);

export const useDomainOptions = () =>
  useSearchPicker('domain-options', fetchDomainOptions);
