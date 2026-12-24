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
import { PAGE_SIZE_MEDIUM } from '../../../constants/constants';
import { EntityType } from '../../../enums/entity.enum';
import { SearchIndex } from '../../../enums/search.enum';
import { Domain } from '../../../generated/entity/domains/domain';
import { SearchPicker, useSearchPicker } from '../../../hooks/useSearchPicker';
import { searchDomains } from '../../../rest/domainAPI';
import { searchQuery } from '../../../rest/searchAPI';
import { formatTeamsResponse } from '../../../utils/APIUtils';
import { getRandomColor } from '../../../utils/ColorUtils';
import { getEntityReferenceListFromEntities } from '../../../utils/EntityReferenceUtils';
import { getTermQuery } from '../../../utils/SearchPureUtils';
import { EntityReferenceOption } from '../AddGlossary/AddGlossary.interface';
import { toEntityReferenceOption } from '../AddGlossary/AddGlossary.utils';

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

export type SearchEntityReferencePicker = SearchPicker<EntityReferenceOption>;

// `isFetching` stays optional so pickers built outside `useSearchPicker` still fit.
export type EntityReferencePicker = Pick<
  SearchEntityReferencePicker,
  'options' | 'onFocus' | 'onSearchChange'
> &
  Partial<Pick<SearchEntityReferencePicker, 'isFetching'>>;

export interface PickerFieldProps {
  entityLabel: string;
  isLoading: boolean;
  onFocus: () => void;
  onSearchChange: (searchText: string) => void;
  options: EntityReferenceOption[];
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

// The search nests a hit under its parent when both match (`getHierarchy`),
// so subdomains arrive as `children` rather than as top-level hits.
const flattenDomainHierarchy = (domains: Domain[]): Domain[] =>
  domains.flatMap((domain) => [
    domain,
    ...flattenDomainHierarchy((domain.children ?? []) as unknown as Domain[]),
  ]);

const fetchDomainOptions = async (
  searchText: string
): Promise<EntityReferenceOption[]> => {
  const domains: Domain[] = await searchDomains(searchText, 1);

  return flattenDomainHierarchy(domains).map((domain) =>
    toEntityReferenceOption({
      id: domain.id,
      type: EntityType.DOMAIN,
      name: domain.name,
      displayName: domain.displayName,
      fullyQualifiedName: domain.fullyQualifiedName,
    })
  );
};

/** The `getField` props that wire a picker to an async select; `entityLabel` is a plural noun. */
export const getPickerFieldProps = (
  { options, onFocus, onSearchChange, isFetching }: EntityReferencePicker,
  entityLabel: string
): PickerFieldProps => ({
  entityLabel,
  isLoading: isFetching ?? false,
  onFocus,
  onSearchChange,
  options,
});

/** Users and teams, for an owners or reviewers picker. */
export const useUserTeamOptions = (scope?: string) =>
  useSearchPicker('user-team-options', fetchUserTeamOptions, { scope });

/** Users only, for an experts picker. */
export const useUserOptions = () =>
  useSearchPicker('user-options', fetchUserOptions);

export const useDomainOptions = () =>
  useSearchPicker('domain-options', fetchDomainOptions);
