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
import { ExploreQuickFilterField } from './ExplorePage.interface';

/**
 * Splits filters into those shown on the bar and those listed under
 * "More filters". A filter past the cap still sits on the bar while it has a
 * value or is the one just opened from the menu.
 */
export const splitOverflowFields = (
  fields: ExploreQuickFilterField[],
  maxVisible: number | undefined,
  openKey: string | null
): {
  primaryFields: ExploreQuickFilterField[];
  addedFields: ExploreQuickFilterField[];
  menuFields: ExploreQuickFilterField[];
} => {
  const cap = maxVisible ?? fields.length;
  const overflow = fields.slice(cap);
  const isOnBar = (field: ExploreQuickFilterField) =>
    !isEmpty(field.value) || field.key === openKey;

  return {
    primaryFields: fields.slice(0, cap),
    addedFields: overflow.filter(isOnBar),
    menuFields: overflow.filter((field) => !isOnBar(field)),
  };
};
