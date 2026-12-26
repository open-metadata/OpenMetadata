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

import { cloneDeep, isEmpty, omit, sortBy } from 'lodash';
import {
  DEFAULT_PAGE_VIEW_MODE,
  ViewModePage,
  VIEW_MODE_PAGE,
} from '../../../../constants/platform/personaAppLayout.constants';
import { EntityType } from '../../../../enums/entity.enum';
import { Document } from '../../../../generated/entity/docStore/document';
import { Persona } from '../../../../generated/entity/teams/persona';
import { PageType } from '../../../../generated/system/ui/page';
import { NavigationItem } from '../../../../generated/system/ui/uiCustomization';
import {
  PageViewMode,
  PersonaPreferences,
} from '../../../../generated/type/personaPreferences';
import {
  getPersonaPage,
  getPersonaPreferences,
  updatePersonaAppLayout,
  updatePersonaDocumentPage,
} from '../../../../utils/CustomizePage/PersonaPage.utils';
import { APP_MODE_SIDEBAR_CUSTOMIZATION_KEY } from '../../ai-shell/Sidebar/appModeSidebar.constants';
import { MainNavItem } from '../../ai-shell/Sidebar/navConfig';
import { PersonaPreviewPage } from './PersonaCustomizeApp.types';

/** The document a persona gets the first time its layout is saved. */
export const getEmptyPersonaDocument = (
  persona: Pick<Persona, 'name' | 'fullyQualifiedName'>
): Document => {
  const fqn = persona.fullyQualifiedName ?? persona.name;

  return {
    name: `${persona.name}-${fqn}`,
    fullyQualifiedName: `${EntityType.PERSONA}.${fqn}`,
    entityType: EntityType.PAGE,
    data: { pages: [], navigation: null },
  } as Document;
};

export const getSidebarNavigation = (
  document?: Document
): NavigationItem[] | null =>
  (document?.data?.[APP_MODE_SIDEBAR_CUSTOMIZATION_KEY] ?? null) as
    | NavigationItem[]
    | null;

/** Writes the sidebar, or goes back to the app's default one with `null`. */
export const withSidebarNavigation = (
  document: Document,
  navigation: NavigationItem[] | null
): Document => ({
  ...document,
  data: navigation
    ? {
        ...document.data,
        [APP_MODE_SIDEBAR_CUSTOMIZATION_KEY]: navigation,
      }
    : omit(document.data, APP_MODE_SIDEBAR_CUSTOMIZATION_KEY),
});

const getPreferences = (document: Document) =>
  (document.data?.personaPreferences ?? []) as PersonaPreferences[];

/**
 * Sets the view a listing page opens in for members: the same setting as View
 * Mode in the App Layout editor, whose other values are kept.
 */
export const withPageViewMode = (
  document: Document,
  persona: Pick<Persona, 'id' | 'name'>,
  page: ViewModePage,
  view: PageViewMode
): Document => {
  const { appMode, defaultLandingPage, defaultViewModes } =
    getPersonaPreferences(document, persona.id) ?? {};
  const others = omit(defaultViewModes, page);
  const viewModes =
    view === DEFAULT_PAGE_VIEW_MODE ? others : { ...others, [page]: view };

  return {
    ...document,
    data: {
      ...document.data,
      personaPreferences: updatePersonaAppLayout(
        getPreferences(document),
        persona,
        {
          appMode,
          defaultLandingPage,
          defaultViewModes: isEmpty(viewModes) ? undefined : viewModes,
        }
      ),
    },
  };
};

const withoutListingViews = (preferences: PersonaPreferences[]) =>
  preferences.map((entry) =>
    entry.defaultViewModes
      ? {
          ...entry,
          defaultViewModes: omit(entry.defaultViewModes, [
            VIEW_MODE_PAGE.Domains,
            VIEW_MODE_PAGE.DataProducts,
          ]),
        }
      : entry
  );

/**
 * The draft with one page, or everything this mode edits, back to how it
 * shipped. A persona without a shipped copy goes back to the app defaults, as
 * Reset in the settings editors does. Other persona settings are kept.
 */
export const restoreDefaults = (
  draft: Document,
  shipped: Document | undefined,
  pageType?: PageType
): Document => {
  if (pageType) {
    return updatePersonaDocumentPage(
      draft,
      pageType,
      cloneDeep(getPersonaPage(shipped, pageType))
    );
  }

  return withSidebarNavigation(
    {
      ...draft,
      data: {
        ...draft.data,
        pages: cloneDeep(shipped?.data?.pages ?? []),
        ...(draft.data?.personaPreferences
          ? { personaPreferences: withoutListingViews(getPreferences(draft)) }
          : {}),
      },
    },
    cloneDeep(getSidebarNavigation(shipped))
  );
};

const matchesPath = (path: string, pathname: string) =>
  path === '/'
    ? pathname === path
    : pathname === path || pathname.startsWith(`${path}/`);

/** The sidebar item and details page a link inside a previewed page leads to. */
export const resolvePreviewTarget = (
  pathname: string,
  pages: PersonaPreviewPage[],
  items: MainNavItem[]
): { page: string; pageType?: PageType } | undefined => {
  const target = sortBy(
    pages.filter(({ path }) => matchesPath(path, pathname)),
    ({ path }) => -path.length
  )[0];
  const item = items.find(({ action }) => action.path === target?.path);

  if (!item) {
    return undefined;
  }

  return {
    page: item.key,
    ...(target.kind === 'listing' &&
    target.pageTypes?.length &&
    pathname !== target.path
      ? { pageType: target.pageTypes[0] }
      : {}),
  };
};
