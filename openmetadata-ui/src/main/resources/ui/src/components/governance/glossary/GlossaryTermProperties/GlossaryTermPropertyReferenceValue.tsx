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
import { Autocomplete } from '@openmetadata/ui-core-components';
import { debounce } from 'lodash';
import { Key, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  GlossaryPropertyReferenceOption,
  searchGlossaryPropertyReferences,
} from '../../../../rest/glossaryAPI';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { GlossaryTermPropertyValueFieldProps } from '../../../../utils/governance/glossary/GlossaryTermProperties.types';
import { toPropertyValues } from '../../../../utils/governance/glossary/GlossaryTermProperties.utils';

const SEARCH_DEBOUNCE_MS = 250;

const GlossaryTermPropertyReferenceValue = ({
  property,
  value,
  label,
  isRequired,
  references = [],
  error,
  errorMessage,
  testId,
  onChange,
}: GlossaryTermPropertyValueFieldProps) => {
  const { t } = useTranslation();
  const [options, setOptions] = useState<GlossaryPropertyReferenceOption[]>([]);
  // A selection must keep its label after the search results move on.
  const [labels, setLabels] = useState<Record<string, string>>(() =>
    Object.fromEntries(
      references.map((reference) => [reference.id, getEntityName(reference)])
    )
  );
  const [isSearching, setIsSearching] = useState(false);
  // Bumped on focus and on every keystroke, so only the newest search may set options or end loading.
  const requestId = useRef(0);
  const ids = useMemo(
    () => toPropertyValues(property, value),
    [property, value]
  );
  const entityTypes = property.entityTypes;
  const isMulti = Boolean(property.multiValued);

  const fetchOptions = useCallback(
    async (searchText = '') => {
      const currentRequestId = requestId.current;
      try {
        const found = await searchGlossaryPropertyReferences(
          entityTypes ?? [],
          searchText
        );
        if (currentRequestId === requestId.current) {
          setOptions(found);
        }
      } catch {
        if (currentRequestId === requestId.current) {
          setOptions([]);
        }
      } finally {
        if (currentRequestId === requestId.current) {
          setIsSearching(false);
        }
      }
    },
    [entityTypes]
  );
  const debouncedSearch = useMemo(
    () =>
      debounce((text: string) => void fetchOptions(text), SEARCH_DEBOUNCE_MS),
    [fetchOptions]
  );

  useEffect(
    () => () => {
      requestId.current++;
      debouncedSearch.cancel();
    },
    [debouncedSearch]
  );

  const startSearch = () => {
    requestId.current++;
    setIsSearching(true);
  };

  const handleFocus = () => {
    startSearch();
    void fetchOptions();
  };

  const handleSearchChange = (text: string) => {
    startSearch();
    debouncedSearch(text);
  };

  const selectedItems = useMemo(
    () => ids.map((id) => ({ id, label: labels[id] ?? id })),
    [ids, labels]
  );
  const items = useMemo(
    () => options.map(({ id, label: name }) => ({ id, label: name })),
    [options]
  );

  const handleInsert = (key: Key) => {
    const id = String(key);
    const option = options.find((candidate) => candidate.id === id);
    if (option) {
      setLabels((previous) => ({ ...previous, [id]: option.label }));
    }
    onChange(isMulti ? [...ids, id].join(', ') : id);
  };

  return (
    <Autocomplete
      data-testid={testId}
      entityLabel={t('label.entity-plural')}
      filterOption={() => true}
      hint={errorMessage}
      isInvalid={Boolean(error)}
      isLoading={isSearching}
      isRequired={isRequired}
      items={items}
      label={label}
      multiple={isMulti}
      placeholder={t('label.search-for-type', { type: t('label.entity') })}
      selectedItems={selectedItems}
      onFocus={handleFocus}
      onItemCleared={(key: Key) =>
        onChange(ids.filter((id) => id !== String(key)).join(', '))
      }
      onItemInserted={handleInsert}
      onSearchChange={handleSearchChange}>
      {(item) => (
        <Autocomplete.Item
          id={item.id}
          label={item.label}
          supportingText={
            options.find((option) => option.id === item.id)?.supportingText
          }
        />
      )}
    </Autocomplete>
  );
};

export default GlossaryTermPropertyReferenceValue;
