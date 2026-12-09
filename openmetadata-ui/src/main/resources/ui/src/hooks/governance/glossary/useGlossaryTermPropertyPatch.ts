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

import { useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { Operation } from 'fast-json-patch';
import { isEqual } from 'lodash';
import { useCallback, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ClientErrors } from '../../../enums/Axios.enum';
import { TabSpecificField } from '../../../enums/entity.enum';
import { Glossary } from '../../../generated/entity/data/glossary';
import {
  getGlossariesById,
  getGlossaryTermsById,
  patchGlossaries,
  patchGlossaryTerm,
} from '../../../rest/glossaryAPI';
import { PROPERTY_PATCH_MAX_RETRIES } from '../../../utils/governance/glossary/GlossaryTermProperties.constants';
import {
  GlossaryPropertyOwnerType,
  GlossaryTermWithProperties,
} from '../../../utils/governance/glossary/GlossaryTermProperties.types';
import { patchGuardsDefinitions } from '../../../utils/governance/glossary/GlossaryTermProperties.utils';
import { showErrorToast } from '../../../utils/ToastUtils';

const FRESH_COPY_FIELDS = [
  TabSpecificField.PROPERTY_DEFINITIONS,
  TabSpecificField.PROPERTY_VALUES,
].join(',');

export type PropertyPatchBuilder = (
  term: GlossaryTermWithProperties
) => Operation[];

const isMovedDefinitionError = (
  error: unknown,
  patch: Operation[],
  attempt: number
): boolean =>
  (error as AxiosError).response?.status === ClientErrors.BAD_REQUEST &&
  patchGuardsDefinitions(patch) &&
  attempt < PROPERTY_PATCH_MAX_RETRIES;

const fetchFreshCopy = (
  ownerType: GlossaryPropertyOwnerType,
  id: string
): Promise<GlossaryTermWithProperties> =>
  ownerType === 'glossary'
    ? getGlossariesById(id, {
        fields: TabSpecificField.PROPERTY_DEFINITIONS,
      }).then((glossary) => ({ ...glossary }))
    : getGlossaryTermsById(id, { fields: FRESH_COPY_FIELDS });

/**
 * Patches the property definitions and values of a glossary or term. A definition is addressed
 * by index and guarded by a `test` on its name, so when the list moved since the page read it
 * the server answers 400; the patch is then rebuilt from a fresh copy, a bounded number of times.
 */
export const useGlossaryTermPropertyPatch = (
  term: GlossaryTermWithProperties,
  ownerType: GlossaryPropertyOwnerType = 'glossaryTerm',
  /** The glossary page keeps its glossary in a store, so its owner refreshes it from here. */
  onGlossarySaved?: (saved: Pick<Glossary, 'propertyDefinitions'>) => void
) => {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const [isSaving, setIsSaving] = useState(false);

  const submit = useCallback(
    async (patch: Operation[]) => {
      if (ownerType === 'glossary') {
        await patchGlossaries(term.id, patch);
        // The patch response leaves out fields the request did not name.
        const saved = await getGlossariesById(term.id, {
          fields: TabSpecificField.PROPERTY_DEFINITIONS,
        });
        onGlossarySaved?.({ propertyDefinitions: saved.propertyDefinitions });
        await queryClient.invalidateQueries({ queryKey: ['glossary'] });
      } else {
        await patchGlossaryTerm(term.id, patch);
      }
      // Every term below the owner has the definitions, so every cached term is stale.
      await queryClient.invalidateQueries({ queryKey: ['glossaryTerm'] });
    },
    [term.id, ownerType, queryClient, onGlossarySaved]
  );

  const applyPatch = useCallback(
    async (buildPatch: PropertyPatchBuilder): Promise<boolean> => {
      setIsSaving(true);
      let current = term;
      try {
        for (let attempt = 0; ; attempt++) {
          const patch = buildPatch(current);
          if (patch.length === 0) {
            // After a refresh an empty rebuild means the property was deleted meanwhile, so the
            // edit has nowhere to land; closing as saved would lose it silently.
            if (attempt > 0) {
              showErrorToast(
                t('message.glossary-term-property-no-longer-exists')
              );
            }

            return attempt === 0;
          }
          try {
            await submit(patch);

            return true;
          } catch (error) {
            const isStale = isMovedDefinitionError(error, patch, attempt);
            if (!isStale) {
              throw error;
            }
            const fresh = await fetchFreshCopy(ownerType, term.id);
            // The same list means the 400 was a real validation failure, not a moved index.
            if (
              isEqual(fresh.propertyDefinitions, current.propertyDefinitions)
            ) {
              throw error;
            }
            // The server omits an empty list, so a missing field must not keep the stale one.
            current = {
              ...current,
              propertyDefinitions: fresh.propertyDefinitions,
              propertyValues: fresh.propertyValues,
            };
          }
        }
      } catch (error) {
        showErrorToast(error as AxiosError);

        return false;
      } finally {
        setIsSaving(false);
      }
    },
    [term, ownerType, submit, t]
  );

  return { applyPatch, isSaving };
};
