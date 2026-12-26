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

import { PageType } from '../../../../../../generated/system/ui/page';

/** The sub-views rendered inside the Personas settings panel. */
export type PersonaView =
  | { type: 'landing' }
  | { type: 'add' }
  | { type: 'detail'; fqn: string; name: string }
  | { type: 'customize'; fqn: string; name: string; category: string }
  | {
      type: 'app';
      fqn: string;
      name: string;
      mode: PersonaAppMode;
      /** Sidebar item whose page is open, e.g. `home` or `marketplace.domains`. */
      page: string;
      /** Set while the details page of this type is open from `page`. */
      pageType?: PageType;
    };

export type PersonaAppView = Extract<PersonaView, { type: 'app' }>;

/** The visual customize mode either edits the layout or shows it as a member sees it. */
export type PersonaAppMode = 'edit' | 'preview';

/** Lists on the landing view, selected via the `?type=` hash param. */
export type PersonaListType = 'custom' | 'prebuilt';

/** Detail-page tabs, selected via the `?tab=` hash param. */
export type PersonaDetailTab = 'customize-ui' | 'users';
