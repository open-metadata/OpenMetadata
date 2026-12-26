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
  Autocomplete,
  Box,
  SelectItemType,
} from '@openmetadata/ui-core-components';
import { isEmpty } from 'lodash';
import { Key, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { DATA_CONTRACT_STATUS_OPTIONS } from '../../../../../../constants/Alerts.constants';
import { EntityType } from '../../../../../../enums/entity.enum';
import { SearchIndex } from '../../../../../../enums/search.enum';
import { StatusType } from '../../../../../../generated/entity/data/pipeline';
import { PipelineState } from '../../../../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { TestCaseStatus } from '../../../../../../generated/tests/testCase';
import { EventType } from '../../../../../../generated/type/changeEvent';
import {
  getDataContractSuggestions,
  getDomainOptions,
  getEntityByIdOptions,
  getFqnSearchIndexes,
  getOptionsByFqns,
  getOwnerOptions,
  getTableSuggestions,
  getTestSuiteSuggestions,
  getUserBotOptions,
  getUserOptions,
  searchEntity,
} from '../../../../../../utils/Alerts/AlertsUtil';
import { t } from '../../../../../../utils/i18next/LocalUtil';

// ─── Core-UI autocomplete components ────────────────────────────────────────

interface AlertAsyncAutocompleteProps {
  api: (search: string) => Promise<{ value: string; label: string }[]>;
  resolveLabels?: (
    values: string[]
  ) => Promise<{ value: string; label: string }[]>;
  value: string[];
  onChange: (val: string[]) => void;
  placeholder: string;
  'data-testid': string;
  isDisabled?: boolean;
}

const ASYNC_ITEM_CAP = 500;

function AlertAsyncAutocomplete({
  api,
  resolveLabels,
  value,
  onChange,
  placeholder,
  'data-testid': dataTestId,
  isDisabled,
}: Readonly<AlertAsyncAutocompleteProps>) {
  const [asyncItemMap, setAsyncItemMap] = useState<Map<string, SelectItemType>>(
    () => new Map()
  );
  const [resultIds, setResultIds] = useState<string[]>([]);
  const [isSearching, setIsSearching] = useState(false);
  const latestSearch = useRef(0);
  const resultItems = useMemo(
    () =>
      resultIds
        .map((id) => asyncItemMap.get(id))
        .filter((item): item is SelectItemType => Boolean(item)),
    [asyncItemMap, resultIds]
  );
  const didSeedRef = useRef(false);

  const selectedItems = useMemo(
    () => value.map((id) => asyncItemMap.get(id) ?? { id, label: id }),
    [value, asyncItemMap]
  );

  const loadItems = useCallback(
    async (
      request: Promise<{ value: string; label: string }[]>
    ): Promise<SelectItemType[]> => {
      try {
        const results = await request;
        const fetched = results.map((item) => ({
          id: String(item.value),
          label: String(
            typeof item.label === 'string' ? item.label : item.value
          ),
        }));
        if (fetched.length === 0) {
          return fetched;
        }
        setAsyncItemMap((prev) => {
          const next = new Map(prev);
          fetched.forEach((item) => {
            next.delete(item.id);
            next.set(item.id, item);
          });
          while (next.size > ASYNC_ITEM_CAP) {
            const oldest = next.keys().next().value;
            if (oldest === undefined) {
              break;
            }
            next.delete(oldest);
          }

          return next;
        });

        return fetched;
      } catch {
        // Error handled by the API function
        return [];
      }
    },
    []
  );

  const loadAsync = useCallback(
    async (search: string) => {
      const request = ++latestSearch.current;
      setIsSearching(true);
      const fetched = await loadItems(api(search));
      if (request === latestSearch.current) {
        setResultIds(fetched.map((item) => item.id));
        setIsSearching(false);
      }
    },
    [api, loadItems]
  );

  useEffect(() => {
    if (!didSeedRef.current) {
      didSeedRef.current = true;
      loadAsync('');
    }
  }, [loadAsync]);

  // Saved values can arrive after mount and lie outside the first page, so resolve any
  // selected value still shown by its raw FQN. Tracking only the current selection keeps
  // this bounded and stops a value the search cannot find from being looked up again.
  const resolveAttemptsRef = useRef(new Set<string>());

  useEffect(() => {
    if (!resolveLabels) {
      return;
    }
    const attempted = new Set(
      value.filter((id) => resolveAttemptsRef.current.has(id))
    );
    const unresolved = value.filter(
      (id) => !attempted.has(id) && !asyncItemMap.has(id)
    );
    unresolved.forEach((id) => attempted.add(id));
    resolveAttemptsRef.current = attempted;
    if (!isEmpty(unresolved)) {
      loadItems(resolveLabels(unresolved));
    }
  }, [asyncItemMap, loadItems, resolveLabels, value]);

  const handleItemInserted = useCallback(
    (key: Key) => onChange([...value, String(key)]),
    [value, onChange]
  );

  const handleItemCleared = useCallback(
    (key: Key) => onChange(value.filter((v) => v !== String(key))),
    [value, onChange]
  );

  return (
    <Box className="tw:contents" data-testid={dataTestId}>
      <Autocomplete
        filterOption={() => true}
        isDisabled={isDisabled}
        isLoading={isSearching}
        items={resultItems}
        placeholder={placeholder}
        selectedItems={selectedItems}
        onItemCleared={handleItemCleared}
        onItemInserted={handleItemInserted}
        onSearchChange={loadAsync}>
        {(item) => (
          <Autocomplete.Item id={item.id} key={item.id}>
            {item.label}
          </Autocomplete.Item>
        )}
      </Autocomplete>
    </Box>
  );
}

interface AlertStaticAutocompleteProps {
  items: SelectItemType[];
  value: string[];
  onChange: (val: string[]) => void;
  placeholder: string;
  'data-testid': string;
  isDisabled?: boolean;
}

function AlertStaticAutocomplete({
  items,
  value,
  onChange,
  placeholder,
  'data-testid': dataTestId,
  isDisabled,
}: Readonly<AlertStaticAutocompleteProps>) {
  const selectedItems = useMemo(
    () =>
      value.map(
        (id) => items.find((item) => item.id === id) ?? { id, label: id }
      ),
    [value, items]
  );

  const handleItemInserted = useCallback(
    (key: Key) => onChange([...value, String(key)]),
    [value, onChange]
  );

  const handleItemCleared = useCallback(
    (key: Key) => onChange(value.filter((v) => v !== String(key))),
    [value, onChange]
  );

  return (
    <Box className="tw:contents" data-testid={dataTestId}>
      <Autocomplete
        isDisabled={isDisabled}
        items={items}
        placeholder={placeholder}
        selectedItems={selectedItems}
        onItemCleared={handleItemCleared}
        onItemInserted={handleItemInserted}>
        {(item) => (
          <Autocomplete.Item id={item.id} key={item.id}>
            {item.label}
          </Autocomplete.Item>
        )}
      </Autocomplete>
    </Box>
  );
}

// ─── Helpers ────────────────────────────────────────────────────────────────

const enumToSelectItems = (enumObj: Record<string, string>): SelectItemType[] =>
  Object.values(enumObj).map((v) => ({ id: v, label: v }));

const valuesToSelectItems = (values: string[]): SelectItemType[] =>
  values.map((v) => ({ id: v, label: v }));

// ─── Public API ─────────────────────────────────────────────────────────────

export const getControlledArgumentFieldCoreUI = (
  argument: string,
  value: string[],
  onChange: (val: string[]) => void,
  selectedTrigger: string,
  containerEntities: string[] = [],
  supportedEventTypes: EventType[] = [],
  isDisabled = false
): JSX.Element => {
  const getEntityByFQN = async (searchText: string) => {
    if (selectedTrigger === EntityType.DATA_CONTRACT) {
      return getDataContractSuggestions(searchText);
    }

    return searchEntity({
      searchText,
      searchIndex: getFqnSearchIndexes(selectedTrigger, containerEntities),
      showDisplayNameAsLabel: false,
      wildcardEntityTypes: containerEntities,
    });
  };

  const translatedContractStatusOptions = DATA_CONTRACT_STATUS_OPTIONS.map(
    (option) => ({ id: String(option.value), label: t(option.label) })
  );

  const asyncField = (
    api: (search: string) => Promise<{ value: string; label: string }[]>,
    testId: string,
    placeholder: string,
    searchIndex?: SearchIndex | SearchIndex[]
  ) => (
    <AlertAsyncAutocomplete
      api={api}
      data-testid={testId}
      isDisabled={isDisabled}
      placeholder={placeholder}
      resolveLabels={
        searchIndex ? (fqns) => getOptionsByFqns(fqns, searchIndex) : undefined
      }
      value={value}
      onChange={onChange}
    />
  );

  const staticField = (
    items: SelectItemType[],
    testId: string,
    placeholder: string
  ) => (
    <AlertStaticAutocomplete
      data-testid={testId}
      isDisabled={isDisabled}
      items={items}
      placeholder={placeholder}
      value={value}
      onChange={onChange}
    />
  );

  const fieldRenderers: Record<string, () => JSX.Element> = {
    fqnList: () =>
      asyncField(
        getEntityByFQN,
        'fqn-list-select',
        t('label.search-by-type', { type: t('label.fqn-uppercase') })
      ),
    domainList: () =>
      asyncField(
        getDomainOptions,
        'domain-select',
        t('label.search-by-type', { type: t('label.domain-lowercase') }),
        SearchIndex.DOMAIN
      ),
    tableNameList: () =>
      asyncField(
        getTableSuggestions,
        'table-name-select',
        t('label.search-by-type', { type: t('label.table-lowercase') })
      ),
    entityNameList: () =>
      asyncField(
        getTableSuggestions,
        'entity-name-select',
        t('label.search-by-type', { type: t('label.entity-lowercase') })
      ),
    ownerNameList: () =>
      asyncField(
        getOwnerOptions,
        'owner-name-select',
        t('label.search-by-type', {
          type: t('label.owner-lowercase-plural'),
        }),
        [SearchIndex.TEAM, SearchIndex.USER]
      ),
    updateByUserList: () =>
      asyncField(
        getUserBotOptions,
        'updater-name-select',
        t('label.search-by-type', { type: t('label.user') }),
        SearchIndex.USER
      ),
    userList: () =>
      asyncField(
        getUserOptions,
        'user-name-select',
        t('label.search-by-type', { type: t('label.user') }),
        SearchIndex.USER
      ),
    eventTypeList: () =>
      staticField(
        isEmpty(supportedEventTypes)
          ? enumToSelectItems(EventType)
          : valuesToSelectItems(supportedEventTypes),
        'event-type-select',
        t('label.search-by-type', { type: t('label.event-type-lowercase') })
      ),
    pipelineStateList: () =>
      staticField(
        enumToSelectItems(StatusType),
        'pipeline-status-select',
        t('label.select-field', { field: t('label.pipeline-state') })
      ),
    ingestionPipelineStateList: () =>
      staticField(
        enumToSelectItems(PipelineState),
        'pipeline-status-select',
        t('label.select-field', { field: t('label.pipeline-state') })
      ),
    testStatusList: () =>
      staticField(
        enumToSelectItems(TestCaseStatus),
        'test-status-select',
        t('label.select-field', { field: t('label.test-suite-status') })
      ),
    testResultList: () =>
      staticField(
        enumToSelectItems(TestCaseStatus),
        'test-result-select',
        t('label.select-field', { field: t('label.test-case-result') })
      ),
    contractStatusList: () =>
      staticField(
        translatedContractStatusOptions,
        'contract-status-select',
        t('label.select-field', { field: t('label.data-contract-status') })
      ),
    testSuiteList: () =>
      asyncField(
        getTestSuiteSuggestions,
        'test-suite-select',
        t('label.search-by-type', { type: t('label.test-suite') })
      ),
    entityIdList: () =>
      asyncField(
        (search: string) => getEntityByIdOptions(search, selectedTrigger),
        'entity-id-select',
        t('label.search-by-type', { type: t('label.entity') })
      ),
  };

  return fieldRenderers[argument]?.() ?? <></>;
};
