/*
 *  Copyright 2022 Collate.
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

import { FilterSelect } from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { debounce, isEmpty, isEqual, uniqWith } from 'lodash';
import type { Bucket } from 'Models';
import Qs from 'qs';
import { FC, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { NULL_OPTION_KEY } from '../../constants/AdvancedSearch.constants';
import { EntityFields } from '../../enums/AdvancedSearch.enum';
import { EntityType } from '../../enums/entity.enum';
import { SearchIndex } from '../../enums/search.enum';
import useCustomLocation from '../../hooks/useCustomLocation/useCustomLocation';
import { useSearchStore } from '../../hooks/useSearchStore';
import type { QueryFilterInterface } from '../../interface/queryFilter.interface';
import {
  getOptionsFromAggregationBucket,
  getQuickFilterLabelFormatter,
  getQuickFilterSourceFields,
} from '../../utils/AdvancedSearchPureUtils';
import { getServiceLogo } from '../../utils/EntityDisplayUtils';
import { EntityIconSize } from '../../utils/EntityIconUtils';
import { getEntityNameLabel } from '../../utils/EntityNameUtils';
import { isUnprocessedStatus } from '../../utils/EntityStatusUtils';
import {
  getCombinedQueryFilterObject,
  getQuickFilterWithDeletedFlag,
} from '../../utils/ExplorePage/ExplorePageUtils';
import {
  getAggregationOptions as getDefaultAggregationOptions,
  getAggregationOptionsWith,
  getCanonicalEntityType,
  getExploreQueryFilterMust,
} from '../../utils/ExploreUtils';
import { translateWithNestedKeys } from '../../utils/i18next/LocalUtil';
import searchClassBase from '../../utils/SearchClassBase';
import { showErrorToast } from '../../utils/ToastUtils';
import { SearchDropdownOption } from '../SearchDropdown/SearchDropdown.interface';
import { useAdvanceSearch } from './AdvanceSearchProvider/useAdvanceSearch';
import ExploreMoreFilters from './ExploreMoreFilters';
import { ExploreQuickFilterField } from './ExplorePage.interface';
import { UNCONTROLLED_OPEN } from './ExploreQuickFilters.constants';
import {
  ExploreQuickFiltersProps,
  FilterOpenState,
} from './ExploreQuickFilters.interface';
import {
  focusFilterTrigger,
  getFieldSelectOptions,
  splitOverflowFields,
  toFilterSelectOptions,
} from './ExploreQuickFilters.utils';

const ENTITY_TYPE_FILTER_KEYS: ReadonlySet<string> = new Set([
  EntityFields.ENTITY_TYPE,
  EntityFields.ENTITY_TYPE_KEYWORD,
]);

const formatEntityTypeLabel = (value: string): string =>
  getEntityNameLabel(getCanonicalEntityType(value));

// Human-readable entity-type labels are an Explore-page affordance. The
// Untitled-UI drawer dropdown (Add Assets) keys its options off the raw label,
// so keep raw entity-type values there to preserve its stable option ids.
const getOptionLabelFormatter = (
  key: string,
  skipEntityTypeLabel = false
): ((value: string) => string) | undefined => {
  if (ENTITY_TYPE_FILTER_KEYS.has(key)) {
    return skipEntityTypeLabel ? undefined : formatEntityTypeLabel;
  }

  return getQuickFilterLabelFormatter(key);
};

const addOptionIcons = (
  key: string,
  opts: SearchDropdownOption[]
): SearchDropdownOption[] => {
  if (ENTITY_TYPE_FILTER_KEYS.has(key)) {
    return opts.map((opt) => ({
      ...opt,
      icon:
        searchClassBase.getEntityIconWithBg(
          getCanonicalEntityType(opt.key),
          EntityIconSize.Size14
        ) ?? undefined,
    }));
  }

  if (key === EntityFields.SERVICE_TYPE) {
    return opts.map((opt) => ({
      ...opt,
      icon:
        getServiceLogo(opt.key, 'tw:size-3.5 tw:object-contain') ?? undefined,
    }));
  }

  if (key === EntityFields.DOMAINS) {
    const domainIcon =
      searchClassBase.getEntityIconWithBg(
        EntityType.DOMAIN,
        EntityIconSize.Size14
      ) ?? undefined;

    return opts.map((opt) => ({ ...opt, icon: domainIcon }));
  }

  return opts;
};

const ExploreQuickFilters: FC<ExploreQuickFiltersProps> = ({
  fields,
  index,
  aggregations,
  independent = false,
  onFieldValueSelect,
  fieldsWithNullValues = [],
  defaultQueryFilter,
  optionPageSize,
  postAggregation,
  additionalActions,
  immediateApply = false,
  helperText,
  untitledDropdown = false,
  bordered = false,
  searchText: searchTextOverride,
  ignoreHostSearchState = false,
  singleLine = false,
  maxVisibleFields,
  moreFilterItems = [],
  renderTrigger,
}) => {
  const location = useCustomLocation();
  const [options, setOptions] = useState<SearchDropdownOption[]>();
  const [isOptionsLoading, setIsOptionsLoading] = useState<boolean>(false);
  // The overflow filter just opened from "More filters"; it sits on the bar
  // while open and goes back to the menu if closed without a value.
  const [openOverflowKey, setOpenOverflowKey] = useState<string | null>(null);
  const barRef = useRef<HTMLDivElement>(null);

  // Runs one frame later, after the menu's focus restore, so the opened
  // filter's trigger keeps focus like a filter opened from the bar.
  useEffect(() => {
    if (!openOverflowKey) {
      return;
    }
    const frame = requestAnimationFrame(() =>
      focusFilterTrigger(barRef.current, openOverflowKey)
    );

    return () => cancelAnimationFrame(frame);
  }, [openOverflowKey]);
  const { t } = useTranslation();

  // Every dropdown writes into this one `options` state, so only the newest
  // fetch may write — otherwise a late response repaints the dropdown that
  // opened after it with the previous field's values.
  const optionsRequestIdRef = useRef(0);
  const startOptionsRequest = () => ++optionsRequestIdRef.current;
  const isLatestOptionsRequest = (requestId: number) =>
    requestId === optionsRequestIdRef.current;
  const { queryFilter } = useAdvanceSearch();
  const { isNLPActive: isPageNLPActive } = useSearchStore();
  const isNLPActive = !ignoreHostSearchState && isPageNLPActive;
  const getStaticOptions = useCallback(
    (key: string) => fields.find((item) => item.key === key)?.options,
    [fields]
  );

  const { showDeleted, searchText } = useMemo(() => {
    const parsed = Qs.parse(
      location.search.startsWith('?')
        ? location.search.substring(1)
        : location.search
    );

    return {
      showDeleted: !ignoreHostSearchState && parsed.showDeleted === 'true',
      searchText: searchTextOverride ?? (parsed.search as string) ?? '',
    };
  }, [location.search, searchTextOverride, ignoreHostSearchState]);

  const hasSelectedFieldValues = useMemo(
    () => fields.some((field) => !isEmpty(field.value)),
    [fields]
  );

  // Facet options exclude the facet's own field (but keep every other
  // constraint): unselecting Column must reveal the other asset types still
  // available in the current browse location, and selecting values must not
  // shrink the list to just the selection.
  const getFacetQueryFilter = useCallback(
    (key: string) => {
      const isEntityTypeKey = ENTITY_TYPE_FILTER_KEYS.has(key);
      const otherFieldsMust = getExploreQueryFilterMust(
        fields.filter(
          (field) =>
            !isEmpty(field.value) &&
            field.key !== key &&
            !(isEntityTypeKey && ENTITY_TYPE_FILTER_KEYS.has(field.key))
        )
      );
      const otherFieldsFilter = isEmpty(otherFieldsMust)
        ? ''
        : JSON.stringify({ query: { bool: { must: otherFieldsMust } } });

      return getCombinedQueryFilterObject(
        getQuickFilterWithDeletedFlag(
          otherFieldsFilter,
          showDeleted
        ) as QueryFilterInterface,
        queryFilter as unknown as QueryFilterInterface,
        defaultQueryFilter as unknown as QueryFilterInterface
      );
    },
    [fields, showDeleted, queryFilter, defaultQueryFilter]
  );

  // Initial (no search text) options per facet, keyed by everything that can
  // change the facet's result — reopening a filter is instant, as it was when
  // these came from the page aggregations, instead of re-running a top_hits
  // aggregation per open. A context change (another selected value, deleted
  // toggle, index, browse path) changes the key, so stale entries are simply
  // never read again; the cap keeps abandoned contexts from accumulating.
  // Hosts that fetch options elsewhere (the lineage graph) pass postAggregation.
  const getAggregationOptions = useMemo(
    () =>
      postAggregation
        ? getAggregationOptionsWith(postAggregation)
        : getDefaultAggregationOptions,
    [postAggregation]
  );
  const initialOptionsCacheRef = useRef(
    new Map<string, SearchDropdownOption[]>()
  );
  const INITIAL_OPTIONS_CACHE_MAX = 50;
  // The key cannot see what a host's postAggregation scopes to (the lineage
  // graph's root, depth and time window), so a new poster drops the cache.
  useEffect(() => {
    initialOptionsCacheRef.current.clear();
  }, [postAggregation]);
  const getInitialOptionsCacheKey = (key: string) =>
    [
      key,
      String(index),
      String(showDeleted),
      // NLP mode routes the aggregation to a different endpoint entirely, so
      // options fetched in one mode must not answer opens in the other.
      String(isNLPActive),
      searchText ?? '',
      JSON.stringify(getFacetQueryFilter(key) ?? {}),
    ].join('::');

  const buildBucketOptions = (
    buckets: Bucket[],
    key: string,
    sourceFields?: string
  ) =>
    addOptionIcons(
      key,
      uniqWith(
        getOptionsFromAggregationBucket(
          buckets,
          getOptionLabelFormatter(key, untitledDropdown),
          sourceFields
        ),
        isEqual
      )
    );

  // Staged selections outlive the shared options list: a search after staging
  // repaints `options`, so at Apply time the staged key's option object (label,
  // count) may be gone from both the field value and the current list. Remember
  // every option published for a field so the commit keeps its label.
  const seenOptionsRef = useRef(new Map<string, SearchDropdownOption>());
  const SEEN_OPTIONS_CACHE_MAX = 500;
  const publishOptions = (key: string, opts: SearchDropdownOption[]) => {
    const seen = seenOptionsRef.current;
    opts.forEach((option) => {
      // Delete-then-set keeps insertion order as recency order, so eviction
      // below drops the oldest entries first instead of wiping the map — a
      // staged key's entry is recent (published when the user picked it) and
      // survives far longer than under a full clear.
      const seenKey = `${key}::${option.key}`;
      seen.delete(seenKey);
      seen.set(seenKey, option);
    });
    while (seen.size > SEEN_OPTIONS_CACHE_MAX) {
      seen.delete(seen.keys().next().value as string);
    }
    setOptions(opts);
  };

  /** Initial options for one facet, answered from the per-context cache when
   *  this exact facet context has been fetched before. */
  const getCachedInitialOptions = async (
    key: string,
    searchIndexToUse: SearchIndex | SearchIndex[],
    searchKeyToUse: string,
    sourceFields?: string
  ): Promise<SearchDropdownOption[]> => {
    const cacheKey = getInitialOptionsCacheKey(key);
    const cached = initialOptionsCacheRef.current.get(cacheKey);
    if (cached) {
      return cached;
    }

    const res = await getAggregationOptions(
      searchIndexToUse,
      searchKeyToUse,
      '',
      JSON.stringify(getFacetQueryFilter(key)),
      independent,
      showDeleted,
      optionPageSize,
      isNLPActive,
      searchText,
      sourceFields
    );
    const options = buildBucketOptions(
      res.data.aggregations[`sterms#${searchKeyToUse}`]?.buckets ?? [],
      key,
      sourceFields
    );
    // Never cache an empty list: several flows assign a tag or tier and open
    // the filter before the search index has caught up, so an empty response
    // is often just eventual consistency. Caching it would pin the facet
    // empty for the rest of the page; refetching an empty facet is cheap.
    if (options.length > 0) {
      if (initialOptionsCacheRef.current.size >= INITIAL_OPTIONS_CACHE_MAX) {
        initialOptionsCacheRef.current.clear();
      }
      initialOptionsCacheRef.current.set(cacheKey, options);
    }

    return options;
  };

  const fetchDefaultOptions = async (
    index: SearchIndex | SearchIndex[],
    key: string,
    requestId: number,
    fieldSearchIndex?: SearchIndex,
    fieldSearchKey?: string,
    sourceFields?: string
  ) => {
    const staticOptions = getStaticOptions(key);
    if (staticOptions) {
      publishOptions(key, addOptionIcons(key, staticOptions));

      return;
    }

    // Use field-specific searchIndex if provided, otherwise use the default index
    const searchIndexToUse = fieldSearchIndex ?? index;
    // Use field-specific searchKey if provided, otherwise use the key
    const searchKeyToUse = fieldSearchKey ?? key;

    // The page aggregations already reflect the browse-path scope (performFetch
    // combines browseQueryFilter), so they are reusable whenever no dropdown
    // field has a value to exclude from its own facet — even when only the
    // browse filter is active. A per-facet fetch is only needed once a field
    // value must be excluded from its own aggregation.
    const canUsePageAggregations = !hasSelectedFieldValues && !sourceFields;
    const pageBuckets = canUsePageAggregations
      ? aggregations?.[key]?.buckets
      : undefined;
    if (pageBuckets) {
      if (isLatestOptionsRequest(requestId)) {
        publishOptions(key, buildBucketOptions(pageBuckets, key, sourceFields));
      }

      return;
    }

    const options = await getCachedInitialOptions(
      key,
      searchIndexToUse,
      searchKeyToUse,
      sourceFields
    );
    if (isLatestOptionsRequest(requestId)) {
      publishOptions(key, options);
    }
  };

  const getInitialOptions = async (
    key: string,
    fieldSearchIndex?: SearchIndex,
    fieldSearchKey?: string,
    sourceFields?: string
  ) => {
    const requestId = startOptionsRequest();
    const staticOptions = getStaticOptions(key);
    if (staticOptions) {
      publishOptions(key, addOptionIcons(key, staticOptions));
      // Owns the newest request, so no in-flight fetch will clear the loader.
      setIsOptionsLoading(false);

      return;
    }

    setIsOptionsLoading(true);
    setOptions([]);
    try {
      await fetchDefaultOptions(
        index,
        key,
        requestId,
        fieldSearchIndex,
        fieldSearchKey,
        sourceFields
      );
    } catch (error) {
      if (isLatestOptionsRequest(requestId)) {
        showErrorToast(error as AxiosError);
      }
    } finally {
      if (isLatestOptionsRequest(requestId)) {
        setIsOptionsLoading(false);
      }
    }
  };

  const getFilterOptions = async (
    value: string,
    key: string,
    fieldSearchIndex?: SearchIndex,
    fieldSearchKey?: string,
    sourceFields?: string
  ) => {
    const requestId = startOptionsRequest();
    const staticOptions = getStaticOptions(key);
    if (staticOptions) {
      const filteredOptions = value
        ? staticOptions.filter((option) =>
            option.label.toLowerCase().includes(value.toLowerCase())
          )
        : staticOptions;
      publishOptions(key, addOptionIcons(key, filteredOptions));
      // Owns the newest request, so no in-flight fetch will clear the loader.
      setIsOptionsLoading(false);

      return;
    }

    setIsOptionsLoading(true);
    setOptions([]);
    try {
      if (!value) {
        getInitialOptions(key, fieldSearchIndex, fieldSearchKey, sourceFields);

        return;
      }

      const searchIndexToUse = fieldSearchIndex ?? index;
      const searchKeyToUse = fieldSearchKey ?? key;

      const res = await getAggregationOptions(
        searchIndexToUse,
        searchKeyToUse,
        value,
        JSON.stringify(getFacetQueryFilter(key)),
        independent,
        showDeleted,
        undefined,
        isNLPActive,
        searchText,
        sourceFields
      );

      const buckets =
        res.data.aggregations[`sterms#${searchKeyToUse}`]?.buckets ?? [];

      if (!isLatestOptionsRequest(requestId)) {
        return;
      }

      publishOptions(key, buildBucketOptions(buckets, key, sourceFields));
    } catch (error) {
      if (isLatestOptionsRequest(requestId)) {
        showErrorToast(error as AxiosError);
      }
    } finally {
      if (isLatestOptionsRequest(requestId)) {
        setIsOptionsLoading(false);
      }
    }
  };

  // The Status filter only earns its place once some entity has left
  // Unprocessed; until then it could only ever select everything.
  const hasStatusField = fields.some(
    (field) => field.key === EntityFields.ENTITY_STATUS
  );
  const [hasReviewedStatus, setHasReviewedStatus] = useState(false);
  // Stringified so a caller rebuilding an equal filter each render does not
  // refetch.
  const statusFacetQuery = JSON.stringify(
    getCombinedQueryFilterObject(
      undefined,
      undefined,
      defaultQueryFilter as unknown as QueryFilterInterface
    )
  );
  useEffect(() => {
    if (!hasStatusField) {
      return;
    }
    let isCurrent = true;
    getAggregationOptions(
      index,
      EntityFields.ENTITY_STATUS,
      '',
      statusFacetQuery,
      independent,
      showDeleted
    )
      .then((res) => {
        const buckets: Bucket[] =
          res.data.aggregations[`sterms#${EntityFields.ENTITY_STATUS}`]
            ?.buckets ?? [];
        isCurrent &&
          setHasReviewedStatus(
            buckets.some((bucket) => !isUnprocessedStatus(bucket.key))
          );
      })
      // Fail open: a filter the user cannot use beats one that vanished.
      .catch(() => isCurrent && setHasReviewedStatus(true));

    return () => {
      isCurrent = false;
    };
  }, [
    hasStatusField,
    index,
    statusFacetQuery,
    independent,
    showDeleted,
    getAggregationOptions,
  ]);

  const visibleFields = useMemo(
    () =>
      fields.filter(
        (field) =>
          field.key !== EntityFields.ENTITY_STATUS ||
          hasReviewedStatus ||
          !isEmpty(field.value)
      ),
    [fields, hasReviewedStatus]
  );

  // The legacy dropdowns debounced their own search input; FilterSelect
  // reports every keystroke, so debounce here before hitting aggregations.
  const getFilterOptionsRef = useRef(getFilterOptions);
  getFilterOptionsRef.current = getFilterOptions;
  // Covers the debounce, so the open filter shows loading from the keystroke
  // instead of offering the previous search's options.
  const [isSearchPending, setIsSearchPending] = useState(false);
  const isFilterLoading = isOptionsLoading || isSearchPending;
  const debouncedSearch = useMemo(
    () =>
      debounce(
        (
          value: string,
          key: string,
          fieldSearchIndex?: SearchIndex,
          fieldSearchKey?: string,
          sourceFields?: string
        ) => {
          setIsSearchPending(false);
          getFilterOptionsRef.current(
            value,
            key,
            fieldSearchIndex,
            fieldSearchKey,
            sourceFields
          );
        },
        500
      ),
    []
  );

  // A keystroke still pending when its dropdown closes would start a *newer*
  // request than the next dropdown's initial fetch and outrun the request-id
  // guard, repainting the shared options with the wrong field's values.
  useEffect(() => () => debouncedSearch.cancel(), [debouncedSearch]);

  // Every filter without its own options reads the shared list, so map it
  // once per update instead of once per rendered filter.
  const sharedSelectOptions = useMemo(
    () => toFilterSelectOptions(options ?? []),
    [options]
  );

  const renderFilter = (
    field: ExploreQuickFilterField,
    openState: FilterOpenState
  ) => {
    const hasNullOption = fieldsWithNullValues.includes(
      field.key as EntityFields
    );
    const dropdownOptions = field.options ?? options ?? [];
    const label = translateWithNestedKeys(field.label, field.labelKeyOptions);
    const selectedOptions = field.value ?? [];
    const nullOption = hasNullOption
      ? {
          value: NULL_OPTION_KEY,
          label: t('label.no-entity', { entity: label }),
        }
      : undefined;

    const handleChange = (values: string[]) => {
      // Keep the option objects (labels, counts) for the values that stay
      // selected; a staged value whose option was repainted away by a
      // later search falls back to the seen-options record, and only a
      // value never published at all keeps its key as label.
      const knownOptions = new Map(
        [...selectedOptions, ...dropdownOptions].map((option) => [
          option.key,
          option,
        ])
      );
      onFieldValueSelect({
        ...field,
        value: values.map((value) => {
          if (value === NULL_OPTION_KEY && nullOption) {
            return { key: NULL_OPTION_KEY, label: nullOption.label };
          }

          return (
            knownOptions.get(value) ??
            seenOptionsRef.current.get(`${field.key}::${value}`) ?? {
              key: value,
              label: value,
            }
          );
        }),
      });
    };

    return (
      <FilterSelect
        bordered={bordered}
        className={singleLine ? 'tw:shrink-0' : undefined}
        commitMode={immediateApply ? 'immediate' : 'staged'}
        data-testid={`search-dropdown-${field.key}`}
        // Keep the legacy empty-state copy: specs and users know this
        // surface as "No data available.", not the library default.
        emptyState={t('message.no-data-available')}
        helperText={helperText}
        hideCounts={field.hideCounts ?? false}
        isLoading={isFilterLoading}
        key={field.key}
        {...openState.controlProps}
        label={label}
        nullOption={nullOption}
        options={getFieldSelectOptions(field.options, sharedSelectOptions)}
        resolveMissingLabel={(value) =>
          selectedOptions.find((option) => option.key === value)?.label ?? value
        }
        searchable={!(field.hideSearchBar ?? false)}
        selectedValues={selectedOptions.map((option) => option.key)}
        selectionMode={field.singleSelect ? 'single' : 'multiple'}
        trigger={renderTrigger?.(label, selectedOptions)}
        triggerVariant="button"
        onChange={handleChange}
        onOpenChange={(open) => {
          openState.onOpenChange(open);
          if (open) {
            getInitialOptions(
              field.key,
              field.searchIndex,
              field.searchKey,
              getQuickFilterSourceFields(field)
            );
          } else {
            // Drop any keystroke still pending so it can't fetch into the
            // next opened field's shared options state.
            debouncedSearch.cancel();
            setIsSearchPending(false);
          }
        }}
        onSearch={(value) => {
          setIsSearchPending(true);
          debouncedSearch(
            value,
            field.key,
            field.searchIndex,
            field.searchKey,
            getQuickFilterSourceFields(field)
          );
        }}
      />
    );
  };

  const { primaryFields, addedFields, menuFields } = splitOverflowFields(
    visibleFields,
    maxVisibleFields,
    openOverflowKey
  );

  const openFromMenu = (field: ExploreQuickFilterField) => {
    setOpenOverflowKey(field.key);
    getInitialOptions(
      field.key,
      field.searchIndex,
      field.searchKey,
      getQuickFilterSourceFields(field)
    );
  };

  const menuItems = [
    ...menuFields.map((field) => ({
      key: field.key,
      label: translateWithNestedKeys(field.label, field.labelKeyOptions),
      onSelect: () => openFromMenu(field),
    })),
    ...moreFilterItems,
  ];

  return (
    <div
      className={classNames(
        renderTrigger
          ? 'tw:contents'
          : 'explore-quick-filters-container tw:flex tw:items-center tw:gap-2 tw:mt-1',
        singleLine ? 'tw:flex-nowrap' : 'tw:flex-wrap'
      )}
      data-testid="explore-quick-filters"
      ref={barRef}>
      {primaryFields.map((field) => renderFilter(field, UNCONTROLLED_OPEN))}
      <ExploreMoreFilters items={menuItems} />
      {addedFields.map((field) =>
        renderFilter(field, {
          controlProps: { isOpen: field.key === openOverflowKey },
          onOpenChange: (open) => setOpenOverflowKey(open ? field.key : null),
        })
      )}
      {additionalActions}
    </div>
  );
};

export default ExploreQuickFilters;
