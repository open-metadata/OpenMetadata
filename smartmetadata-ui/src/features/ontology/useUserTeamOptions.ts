/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

/**
 * Official useUserTeamOptions (components/Glossary/hooks/useEntityReferenceOptions.tsx):
 * one focus-gated, debounced search of official USER (`isBot=false`) and TEAM
 * (`teamType=Group`) indexes in parallel, via the official search client already
 * in the product tree (`searchAssets` on GET /v1/search/query) and official
 * `getTermQuery`. A slow older search never overwrites newer results. Independent
 * hook instances keep independent search text. Vue / ant-design-vue idioms are
 * used; official request shape and option mapping are preserved.
 *
 * Empty search text is sent through `searchAssets`, whose established empty-query
 * convention is `*` (official rawSearchQuery sends an empty `q` for the same
 * match-all case).
 */
import { onScopeDispose, reactive, ref, watch } from 'vue';
import { searchAssets } from '@/api/search';
import { getTermQuery } from '@/api/serviceSearch';
import type { EntityRef, SearchHit, SearchPage } from '@/types/api';
import { getRandomColor } from '@/components/shared/profilePictureUtils';
import { PAGE_SIZE_MEDIUM } from '@/utils/pagination';
import { getEntityName } from './ontologyPublication';

const SEARCH_DEBOUNCE_MS = 250;

export const USER_TEAM_SEARCH_INDEX = {
  user: 'user',
  team: 'team',
} as const;

export interface EntityReferenceOption {
  id: string;
  label: string;
  supportingText?: string;
  value: EntityRef;
  /** Official picker Avatar `src` from search-hit `_source.profile.images.image`. */
  avatarSrc?: string;
  /** Official getRandomColor initials / colors for a user option. */
  initials?: string;
  avatarColor?: string;
  avatarBackgroundColor?: string;
}

export interface SearchEntityReferencePicker {
  options: EntityReferenceOption[];
  onFocus: () => void;
  onSearchChange: (searchText: string) => void;
  isFetching: boolean;
  isPlaceholderData: boolean;
  error: Error | null;
  refetch: () => Promise<unknown>;
}

const NO_OPTIONS: EntityReferenceOption[] = [];

const USER_FILTER = JSON.stringify(getTermQuery({ isBot: 'false' }));
const TEAM_FILTER = JSON.stringify(
  getTermQuery({}, 'must', undefined, { matchTerms: { teamType: 'Group' } }),
);

const toOption = (hit: SearchHit, type: 'user' | 'team'): EntityReferenceOption | undefined => {
  const id = hit.id;
  if (!id) {
    return undefined;
  }
  const value: EntityRef = {
    id,
    name: hit.name,
    displayName: hit.displayName,
    fullyQualifiedName: hit.fullyQualifiedName || undefined,
    type,
  };
  const option: EntityReferenceOption = {
    id,
    label: getEntityName(value),
    supportingText: value.fullyQualifiedName || type,
    value,
  };
  // Official useEntityReferenceOptions: users get Avatar src from
  // `_source.profile.images.image` plus getRandomColor initials;
  // teams get the Teams placeholder icon (no profile image).
  if (type === 'user') {
    const { color, backgroundColor, character } = getRandomColor(
      hit.displayName ?? hit.name ?? '',
    );
    option.avatarSrc = hit.profile?.images?.image;
    option.initials = character;
    option.avatarColor = color;
    option.avatarBackgroundColor = backgroundColor;
  }
  return option;
};

const mapHits = (page: SearchPage, type: 'user' | 'team'): EntityReferenceOption[] =>
  page.hits.flatMap((hit) => {
    const option = toOption(hit, type);
    return option ? [option] : [];
  });

const searchUserTeam = async (searchText: string): Promise<EntityReferenceOption[]> => {
  const query = searchText;
  const request = {
    sortField: 'displayName.keyword' as const,
    sortOrder: 'asc' as const,
    includeAggregations: false,
  };
  const [users, teams] = await Promise.all([
    searchAssets(query, 0, PAGE_SIZE_MEDIUM, {
      ...request,
      index: USER_TEAM_SEARCH_INDEX.user,
      query_filter: USER_FILTER,
    }),
    searchAssets(query, 0, PAGE_SIZE_MEDIUM, {
      ...request,
      index: USER_TEAM_SEARCH_INDEX.team,
      query_filter: TEAM_FILTER,
    }),
  ]);
  return [...mapHits(users, 'user'), ...mapHits(teams, 'team')];
};

/** Users and teams, for an owners or reviewers picker. Official useUserTeamOptions. */
export const useUserTeamOptions = (scope?: string): SearchEntityReferencePicker => {
  const isActive = ref(false);
  const searchText = ref('');
  const debouncedSearchText = ref('');
  const options = ref<EntityReferenceOption[]>(NO_OPTIONS);
  const inFlight = ref(false);
  const isPlaceholderData = ref(false);
  const error = ref<Error | null>(null);
  let debounceTimer: ReturnType<typeof setTimeout> | undefined;
  let generation = 0;
  void scope;

  const isFetching = ref(false);

  const syncFetching = () => {
    isFetching.value = inFlight.value || searchText.value !== debouncedSearchText.value;
  };

  const runSearch = async (text: string, mode: 'replace' | 'placeholder'): Promise<void> => {
    const requestId = ++generation;
    inFlight.value = true;
    if (mode === 'placeholder') {
      isPlaceholderData.value = true;
    }
    syncFetching();
    try {
      const next = await searchUserTeam(text);
      if (requestId !== generation) {
        return;
      }
      options.value = next;
      error.value = null;
      isPlaceholderData.value = false;
    } catch (caught) {
      if (requestId !== generation) {
        return;
      }
      error.value = caught instanceof Error ? caught : new Error(String(caught));
      isPlaceholderData.value = false;
    } finally {
      if (requestId === generation) {
        inFlight.value = false;
        syncFetching();
      }
    }
  };

  const refetch = async (): Promise<unknown> => {
    if (!isActive.value) {
      return undefined;
    }
    await runSearch(debouncedSearchText.value, options.value.length > 0 ? 'placeholder' : 'replace');
    return undefined;
  };

  const scheduleDebounce = (value: string) => {
    if (debounceTimer !== undefined) {
      clearTimeout(debounceTimer);
    }
    debounceTimer = setTimeout(() => {
      debounceTimer = undefined;
      debouncedSearchText.value = value;
      syncFetching();
    }, SEARCH_DEBOUNCE_MS);
  };

  watch([isActive, debouncedSearchText], ([active], previous) => {
    if (!active) {
      return;
    }
    const previousActive = previous?.[0];
    const previousText = previous?.[1];
    const isNewQuery = previousActive !== true || previousText !== debouncedSearchText.value;
    if (!isNewQuery && options.value !== NO_OPTIONS) {
      return;
    }
    const keepPrevious = options.value.length > 0 || options.value !== NO_OPTIONS;
    void runSearch(debouncedSearchText.value, keepPrevious && previousActive === true ? 'placeholder' : 'replace');
  });

  const onFocus = () => {
    isActive.value = true;
  };

  const onSearchChange = (value: string) => {
    searchText.value = value;
    scheduleDebounce(value);
    syncFetching();
  };

  onScopeDispose(() => {
    if (debounceTimer !== undefined) {
      clearTimeout(debounceTimer);
    }
    generation += 1;
  });

  return reactive({
    get options() {
      return options.value;
    },
    onFocus,
    onSearchChange,
    get isFetching() {
      return isFetching.value;
    },
    get isPlaceholderData() {
      return isPlaceholderData.value;
    },
    get error() {
      return error.value;
    },
    refetch,
  }) as SearchEntityReferencePicker;
};

export { SEARCH_DEBOUNCE_MS, USER_FILTER, TEAM_FILTER };
