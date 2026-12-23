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

import { ShoppingBag01 } from '@openmetadata/ui-core-components/icons';

/** The app a prebuilt persona is made for, shown on its card. Keyed by persona name. */
export const PREBUILT_PERSONA_APPS: Record<
  string,
  { icon: SvgComponent; labelKey: string }
> = {
  MarketplaceConsumer: {
    icon: ShoppingBag01,
    labelKey: 'label.data-marketplace',
  },
};

/** DocStore prefix of the untouched copy of a prebuilt persona's shipped layout. */
export const PREBUILT_LAYOUT_FQN_PREFIX = 'personaDefault';

/** Prebuilt personas ship with the product, so they always fit in one request. */
export const PREBUILT_PERSONAS_LIMIT = 100;

export const PERSONA_MEMBERS_PAGE_SIZE = 15;

export const PREBUILT_PERSONA_FIELDS = 'users,teams,contextDefinition';
