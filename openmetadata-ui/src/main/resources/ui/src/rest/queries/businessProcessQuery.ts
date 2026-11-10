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
import { TabSpecificField } from '../../enums/entity.enum';
import { getBusinessProcessByFqn } from '../businessProcessAPI';

export const BUSINESS_PROCESS_DEFAULT_FIELDS = [
  TabSpecificField.OWNERS,
  TabSpecificField.FOLLOWERS,
  TabSpecificField.TAGS,
  TabSpecificField.DOMAINS,
  TabSpecificField.DATA_PRODUCTS,
  TabSpecificField.VOTES,
  'document',
  'publicationStatus',
  'draft',
].join(',');

export const BUSINESS_PROCESS_QUERY_ROOT = 'businessProcess';

export const businessProcessQueryKey = (fqn: string) =>
  [BUSINESS_PROCESS_QUERY_ROOT, fqn, BUSINESS_PROCESS_DEFAULT_FIELDS] as const;

export const businessProcessQueryFn = (fqn: string) => () =>
  getBusinessProcessByFqn(fqn, { fields: BUSINESS_PROCESS_DEFAULT_FIELDS });
