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
import { TFunction } from 'i18next';
import { DOCUMENT_QUICK_FILTER_FIELDS } from '../../../constants/ContextCenter.constants';
import { BulkOperationResult } from '../../../generated/type/bulkOperationResult';
import { ExploreQuickFilterField } from '../../../interface/quickFilter.interface';

export const getSuccessfulIds = (result: BulkOperationResult): Set<string> =>
  new Set(
    (result.successRequest ?? [])
      .map((response) => response.request)
      .filter((request): request is string => typeof request === 'string')
  );

export const getDefaultQuickFilters = (): ExploreQuickFilterField[] =>
  DOCUMENT_QUICK_FILTER_FIELDS.map((field) => ({
    ...field,
    singleSelect: false,
  }));

export const getBulkDeleteLabels = (count: number, t: TFunction) => {
  const entityLabel = (
    count === 1 ? t('label.document') : t('label.document-plural')
  ).toLowerCase();

  return {
    entityTitle: `${count} ${entityLabel}`,
    message: t('message.soft-delete-message-for-n-entities', {
      count,
      entity: entityLabel,
    }),
  };
};
