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
import { isEmpty, isEqual, omit } from 'lodash';
import QueryString from 'qs';
import { useMemo } from 'react';
import { useNavigate } from 'react-router-dom';
import {
  INITIAL_PAGING_VALUE,
  PAGING_URL_PARAMS,
} from '../../../../constants/constants';
import { EntityReference } from '../../../../generated/entity/type';
import useCustomLocation from '../../../../hooks/useCustomLocation/useCustomLocation';
import {
  DataQualityPageTabs,
  DataQualitySubTabs,
} from '../../../../pages/DataQuality/DataQualityPage.interface';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import observabilityRouterClassBase from '../../../../utils/ObservabilityRouterClassBase';
import { TestSuiteSearchParams } from '../../DataQuality.interface';

export interface UseTestSuiteFiltersProps {
  tab: DataQualityPageTabs;
}

/**
 * Owns the URL-driven FILTERS concern for the Test Suites tab: the parsed query
 * params, the derived owner (kept verbatim, including the hand-edited-JSON
 * guard) and the handlers that mutate the URL (search/owner) or navigate on a
 * sub-tab change. The active `tab` is injected so the sub-tab navigation can
 * resolve its target path. QueryString parse/stringify stays hand-rolled.
 */
export const useTestSuiteFilters = ({ tab }: UseTestSuiteFiltersProps) => {
  const navigate = useNavigate();
  const location = useCustomLocation();

  const params = useMemo(() => {
    const search = location.search;

    const parsed = QueryString.parse(
      search.startsWith('?') ? search.substring(1) : search
    );

    return parsed as TestSuiteSearchParams;
  }, [location.search]);
  // `params` carries usePaging's `currentPage`/`pageSize` keys too, since this
  // page parses its filters from the same query string the pager writes to.
  // Strip the paging keys so consumers can treat "any filter key set" as
  // "filters active" without a page change flipping the empty state — the
  // same pattern `useTestCaseList`/`useIncidentManagerListPage` already use.
  const filterParams = useMemo(
    () => omit(params, PAGING_URL_PARAMS) as Partial<TestSuiteSearchParams>,
    [params]
  );
  const { searchValue, owner } = params;
  const selectedOwner = useMemo(() => {
    if (!owner) {
      return undefined;
    }
    try {
      return JSON.parse(owner);
    } catch {
      // A malformed/hand-edited owner query param must not crash the render.
      return undefined;
    }
  }, [owner]);

  const ownerFilterValue = useMemo(() => {
    return selectedOwner
      ? {
          key: selectedOwner.fullyQualifiedName ?? selectedOwner.name,
          label: getEntityName(selectedOwner),
        }
      : undefined;
  }, [selectedOwner]);

  const handleSearchParam = (
    value: string,
    key: keyof TestSuiteSearchParams
  ) => {
    const nextValue = isEmpty(value) ? undefined : value;

    navigate({
      search: QueryString.stringify({
        // `params` is the whole query string, so it also carries usePaging's
        // `currentPage`. A changed value yields a different result set, and
        // keeping the old page would request an offset past its end. An
        // unchanged one (e.g. clearing an owner that isn't set) keeps the page.
        ...params,
        [key]: nextValue,
        ...(isEqual(params[key], nextValue)
          ? {}
          : { currentPage: INITIAL_PAGING_VALUE }),
      }),
    });
  };

  const handleOwnerSelect = (owners: EntityReference[] = []) => {
    handleSearchParam(
      owners?.length > 0 ? JSON.stringify(owners?.[0]) : '',
      'owner'
    );
  };

  const handleSubTabChange = (keys: Set<string | number>) => {
    const selected = [...keys][0] as DataQualitySubTabs;
    if (selected) {
      navigate(
        observabilityRouterClassBase.getDataQualityPagePath(tab, selected)
      );
    }
  };

  return {
    params,
    filterParams,
    searchValue,
    owner,
    selectedOwner,
    ownerFilterValue,
    handleSearchParam,
    handleOwnerSelect,
    handleSubTabChange,
  };
};
