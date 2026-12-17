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

import { isEmpty } from 'lodash';
import { useCallback, useMemo, useState } from 'react';
import { TABLE_COLUMNS_KEYS } from '../constants/TableKeys.constants';
import { FilterValue } from '../interface/table.interface';
import { getTagFilterParams } from '../utils/ChildFieldFilterUtils';

export const useTagFilterState = () => {
  const [tagFilterState, setTagFilterState] = useState<
    Record<string, FilterValue | null>
  >({});

  const handleTableChange = useCallback(
    (_pagination: unknown, filters: Record<string, FilterValue | null>) => {
      setTagFilterState(filters);
    },
    []
  );

  const tagFilterParams = useMemo(
    () =>
      getTagFilterParams({
        tags: tagFilterState[TABLE_COLUMNS_KEYS.TAGS] ?? [],
        glossaryTerms: tagFilterState[TABLE_COLUMNS_KEYS.GLOSSARY] ?? [],
      }),
    [tagFilterState]
  );

  return {
    tagFilterState,
    tagFilterParams,
    hasTagFilter: !isEmpty(tagFilterParams),
    handleTableChange,
  };
};
