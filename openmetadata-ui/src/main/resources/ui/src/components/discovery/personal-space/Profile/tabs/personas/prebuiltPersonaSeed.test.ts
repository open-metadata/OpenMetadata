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

import { readFileSync } from 'fs';
import { join } from 'path';
import { sharedAppModules } from '../../../../../platform/ai-shell/sharedAppModules';
import { APP_MODE_SIDEBAR_VISIBLE_ITEM_COUNT } from '../../../../../platform/ai-shell/Sidebar/appModeSidebar.constants';
import {
  buildMainNavItems,
  buildSubNavs,
} from '../../../../../platform/ai-shell/Sidebar/navConfig';
import {
  applySidebarCustomization,
  withPinnedSubNavItems,
} from '../../../../../platform/ai-shell/Sidebar/sidebarCustomization';
import { getSidebarNavigation } from '../../../../../platform/persona/PersonaCustomizeApp/personaCustomizeApp.utils';

const DOCS_DIR = join(
  process.cwd(),
  '../../../../../openmetadata-service/src/main/resources/json/data/document/docs'
);

describe('Marketplace consumer layout', () => {
  // A module the shipped layout does not list is visible by default, so a new
  // AI module has to be added to the seed as hidden (or shown on purpose).
  it('shows Home, Domains and Data products, and no other module', () => {
    const layout = JSON.parse(
      readFileSync(join(DOCS_DIR, 'personaMarketplaceConsumer.json'), 'utf8')
    );
    const navigation = getSidebarNavigation(layout);
    const nodes = applySidebarCustomization(
      withPinnedSubNavItems(
        buildMainNavItems(sharedAppModules),
        buildSubNavs(sharedAppModules),
        navigation
      ),
      navigation,
      APP_MODE_SIDEBAR_VISIBLE_ITEM_COUNT
    );

    expect(
      nodes.flatMap((node) =>
        node.type === 'item'
          ? [node.item.key]
          : node.children.map(({ key }) => key)
      )
    ).toEqual(['home', 'marketplace.domains', 'marketplace.data-products']);
  });
});
