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
import { isEqual } from 'lodash';
import { useEffect, useMemo, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { getLineageDropdownItems } from '../../../constants/AdvancedSearch.constants';
import useCustomLocation from '../../../hooks/useCustomLocation/useCustomLocation';
import { useLineageStore } from '../../../hooks/useLineageStore';
import type { ExploreQuickFilterField } from '../../Explore/ExplorePage.interface';

const LINEAGE_FILTERS_PARAM = 'filters';

type LinkedFilters = Record<string, { key: string; label: string }[]>;

const readFilters = (search: string): LinkedFilters => {
  try {
    const parsed: unknown = JSON.parse(
      new URLSearchParams(search).get(LINEAGE_FILTERS_PARAM) ?? '{}'
    );

    return parsed && typeof parsed === 'object'
      ? (parsed as LinkedFilters)
      : {};
  } catch {
    // A link that was cut off still opens, without its filters.
    return {};
  }
};

const toLinkedFilters = (filters: ExploreQuickFilterField[]): LinkedFilters =>
  Object.fromEntries(
    filters
      .filter(({ value }) => value && value.length > 0)
      .map(({ key, value }) => [
        key,
        (value ?? []).map((option) => ({
          key: option.key,
          label: option.label,
        })),
      ])
  );

const writeFilters = (search: string, filters: LinkedFilters) => {
  const params = new URLSearchParams(search);
  if (Object.keys(filters).length > 0) {
    params.set(LINEAGE_FILTERS_PARAM, JSON.stringify(filters));
  } else {
    params.delete(LINEAGE_FILTERS_PARAM);
  }

  return `?${params.toString()}`;
};

/**
 * Keeps the filter bar of the lineage tab in the link, so that a shared link and
 * a reload show the same filters in both of its views. Returns whether the
 * filters of the link are in place.
 */
export const useLineageFilterLink = () => {
  const { search } = useCustomLocation();
  const navigate = useNavigate();
  const selectedQuickFilters = useLineageStore((s) => s.selectedQuickFilters);
  const setSelectedQuickFilters = useLineageStore(
    (s) => s.setSelectedQuickFilters
  );
  const [isRestored, setIsRestored] = useState(false);
  // Only the link the tab was opened with is read. Later the filter bar leads.
  const openedWith = useRef(search);
  const chosen = useMemo(
    () => toLinkedFilters(selectedQuickFilters ?? []),
    [selectedQuickFilters]
  );

  useEffect(() => {
    const linked = readFilters(openedWith.current);
    if (Object.keys(linked).length > 0) {
      setSelectedQuickFilters(
        getLineageDropdownItems(true).map((item) => ({
          ...item,
          value: linked[item.key] ?? [],
        }))
      );
    }
    setIsRestored(true);
  }, [setSelectedQuickFilters]);

  useEffect(() => {
    if (isRestored && !isEqual(chosen, readFilters(search))) {
      void navigate(
        { search: writeFilters(search, chosen) },
        { replace: true }
      );
    }
  }, [chosen, isRestored, navigate, search]);

  return isRestored;
};
