/*
 *  Copyright 2025 Collate.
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
import { APIRequestContext } from '@playwright/test';
import { setTagDisabledByFqn } from './tag';

export { setTagDisabled, setTagDisabledByFqn } from './tag';

const SYSTEM_CERTIFICATION_TAGS = [
  'Certification.Gold',
  'Certification.Silver',
  'Certification.Bronze',
];

export const setAllSystemCertificationTagsDisabled = async (
  apiContext: APIRequestContext,
  disabled: boolean
) => {
  for (const tagFqn of SYSTEM_CERTIFICATION_TAGS) {
    await setTagDisabledByFqn(apiContext, tagFqn, disabled);
  }
};
