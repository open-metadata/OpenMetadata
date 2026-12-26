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

import { useCallback, useMemo } from 'react';
import { usePersonaCustomizeStore } from '../../../../hooks/platform/usePersonaCustomizeStore';
import { useSettingsHash } from '../../../../hooks/useSettingsHash';
import personaClassBase from '../../../../utils/PersonaClassBase';
import type { PersonaAppView } from '../../../discovery/personal-space/Profile/tabs/personas/Personas.types';
import {
  hashToPersonaAppView,
  PERSONA_APP_HOME_PAGE,
  viewToSubPath,
} from '../../../discovery/personal-space/Profile/tabs/personas/Personas.utils';
import { useAllAppModules } from '../../ai-shell/sharedAppModules';
import { APP_MODE_SIDEBAR_VISIBLE_ITEM_COUNT } from '../../ai-shell/Sidebar/appModeSidebar.constants';
import {
  buildMainNavItems,
  buildSubNavs,
} from '../../ai-shell/Sidebar/navConfig';
import {
  applySidebarCustomization,
  applySubNavVisibility,
  getHiddenSubNavItemIds,
  getPinnableSubNavItems,
  withPinnedSubNavItems,
} from '../../ai-shell/Sidebar/sidebarCustomization';
import { getSidebarNavigation } from './personaCustomizeApp.utils';

/**
 * Where the visual customize mode is, and the sidebar the draft gives members.
 * The page and mode live in the settings hash, so Back and reload keep them.
 */
export const usePersonaAppNav = () => {
  const { state, setHash } = useSettingsHash();
  const modules = useAllAppModules();
  const draftDocument = usePersonaCustomizeStore(
    (store) => store.draftDocument
  );
  const navigation = getSidebarNavigation(draftDocument);

  const view = useMemo(
    () => hashToPersonaAppView(state.tab, state.subPath),
    [state.tab, state.subPath]
  );

  const { moduleItems, subNavs, pinnableItems } = useMemo(() => {
    const configs = buildSubNavs(modules);

    return {
      moduleItems: buildMainNavItems(modules),
      subNavs: configs,
      pinnableItems: getPinnableSubNavItems(configs),
    };
  }, [modules]);

  const nodes = useMemo(
    () =>
      applySubNavVisibility(
        applySidebarCustomization(
          withPinnedSubNavItems(moduleItems, subNavs, navigation),
          navigation,
          APP_MODE_SIDEBAR_VISIBLE_ITEM_COUNT
        ),
        subNavs,
        getHiddenSubNavItemIds(navigation)
      ),
    [moduleItems, subNavs, navigation]
  );

  const items = useMemo(
    () => [...moduleItems, ...pinnableItems],
    [moduleItems, pinnableItems]
  );
  const pages = personaClassBase.getPreviewPages();
  const activeItem = items.find(
    ({ key }) => key === (view?.page ?? PERSONA_APP_HOME_PAGE)
  );
  const activePage = pages.find(({ path }) => path === activeItem?.action.path);

  // Only details pages the open listing leads to; the rest of a hand-edited
  // URL falls through to the listing.
  const detailsType =
    view?.pageType &&
    activePage?.kind === 'listing' &&
    activePage.pageTypes?.includes(view.pageType)
      ? view.pageType
      : undefined;

  /** Opens another page, or the same one in the other mode. */
  const goTo = useCallback(
    (changes: Partial<Pick<PersonaAppView, 'mode' | 'page' | 'pageType'>>) => {
      if (view) {
        setHash(
          'personas',
          viewToSubPath({
            ...view,
            ...(changes.page ? { pageType: undefined } : {}),
            ...changes,
          }),
          undefined,
          { push: !changes.mode }
        );
      }
    },
    [view, setHash]
  );

  return {
    view,
    nodes,
    items,
    moduleItems,
    pinnableItems,
    subNavs,
    navigation,
    pages,
    activeItem,
    activePage,
    detailsType,
    goTo,
    setHash,
  };
};
