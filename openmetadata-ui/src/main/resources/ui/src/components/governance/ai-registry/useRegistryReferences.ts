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
import { useCallback, useEffect, useRef, useState } from 'react';
import type { UseFormReturn } from 'react-hook-form';
import { REGISTRY_ENTITY_TYPES } from '../../../constants/aiRegistryPermissions.constants';
import { useEntityRules } from '../../../hooks/useEntityRules';
import {
  RegistryAsset,
  RegistryAssetType,
  searchRegistryReferences,
} from '../../../rest/aiRegistryAPI';
import type { DerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { showErrorToast } from '../../../utils/ToastUtils';
import type {
  RegistryField,
  RegistryOption,
  RegistryValues,
} from './RegistryAssetForm.types';
import {
  brokenAssignmentRule,
  keepsDataProducts,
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
  const [loading, setLoading] = useState(false);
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
      setLoading(false);

      return;
    }
    const controller = new AbortController();
    setLoading(true);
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
      } finally {
        if (!controller.signal.aborted) {
          setLoading(false);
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
    loading,
    needsDomain,
    options: needsDomain ? [] : options,
    setQuery,
  };
};

/** Data products are offered from the chosen domain, so leaving that domain needs a new choice. */
export const useDomainScopedDataProducts = (
  form: UseFormReturn<RegistryValues>,
  type: RegistryAssetType,
  domainFqns: string[],
  permissions: DerivedPermissionFlags,
  asset?: RegistryAsset
) => {
  const { requireDomainForDataProduct } = useEntityRules(
    REGISTRY_ENTITY_TYPES[type]
  ).entityRules;
  const clears =
    requireDomainForDataProduct && (!asset || permissions.canEditAll);
  const domainKey = JSON.stringify(domainFqns);
  const previousKey = useRef(domainKey);

  useEffect(() => {
    const moved = previousKey.current !== domainKey;
    const before: string[] = JSON.parse(previousKey.current);
    previousKey.current = domainKey;
    if (moved && clears && !keepsDataProducts(before, JSON.parse(domainKey))) {
      form.setValue('dataProducts', [], { shouldValidate: true });
    }
  }, [clears, domainKey, form]);
};
