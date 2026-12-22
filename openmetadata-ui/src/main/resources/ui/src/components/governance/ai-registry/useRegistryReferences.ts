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
import { AxiosError } from 'axios';
import { useCallback, useEffect, useState } from 'react';
import { REGISTRY_ENTITY_TYPES } from '../../../constants/aiRegistryPermissions.constants';
import { useEntityRules } from '../../../hooks/useEntityRules';
import {
  RegistryAssetType,
  searchRegistryReferences,
} from '../../../rest/aiRegistryAPI';
import { showErrorToast } from '../../../utils/ToastUtils';
import type { RegistryField, RegistryOption } from './RegistryAssetForm.types';
import {
  brokenAssignmentRule,
  referenceOption,
} from './RegistryAssetForm.utils';

/** Catalog lookups for a registry field, limited to what the assignment rules accept. */
export const useRegistryReferences = (
  field: RegistryField,
  type: RegistryAssetType,
  domainFqns: string[],
  disabled: boolean
) => {
  const [query, setQuery] = useState<string>();
  const [options, setOptions] = useState<RegistryOption[]>([]);
  const { indices } = field;
  const { entityRules } = useEntityRules(REGISTRY_ENTITY_TYPES[type]);
  const scopesToDomain =
    field.path === 'dataProducts' && entityRules.requireDomainForDataProduct;
  const needsDomain = scopesToDomain && domainFqns.length === 0;
  // One string, so a parent render with the same domains does not search again.
  const domainScope = scopesToDomain ? JSON.stringify(domainFqns) : undefined;
  const skipsSearch = disabled || needsDomain;

  useEffect(() => {
    if (!indices || query === undefined || skipsSearch) {
      return;
    }
    const controller = new AbortController();
    setOptions([]);
    const timer = window.setTimeout(async () => {
      try {
        const refs = await searchRegistryReferences(
          indices,
          query,
          controller.signal,
          domainScope ? JSON.parse(domainScope) : undefined
        );
        if (!controller.signal.aborted) {
          setOptions(refs.map(referenceOption));
        }
      } catch (error) {
        if (!controller.signal.aborted) {
          showErrorToast(error as AxiosError);
        }
      }
    }, 200);

    return () => {
      controller.abort();
      window.clearTimeout(timer);
    };
  }, [indices, query, skipsSearch, domainScope]);

  const brokenRule = useCallback(
    (value: unknown) =>
      brokenAssignmentRule(field, value, entityRules, domainFqns),
    [field, entityRules, domainFqns]
  );

  return {
    brokenRule,
    needsDomain,
    options: needsDomain ? [] : options,
    setQuery,
  };
};
