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

import { Document } from '../../../../generated/entity/docStore/document';
import { PageType } from '../../../../generated/system/ui/page';
import { NavigationItem } from '../../../../generated/system/ui/uiCustomization';
import {
  AppMode,
  PageViewMode,
} from '../../../../generated/type/personaPreferences';
import { MainNavItem } from '../../ai-shell/Sidebar/navConfig';
import { PersonaPreviewPage } from './PersonaCustomizeApp.types';
import {
  getEmptyPersonaDocument,
  getSidebarNavigation,
  resolvePreviewTarget,
  restoreDefaults,
  withPageViewMode,
  withSidebarNavigation,
} from './personaCustomizeApp.utils';

const navigation = [{ id: 'home', pageId: 'home' }] as NavigationItem[];
const page = (pageType: PageType, name: string) => ({ pageType, name });
const documentOf = (data: object) => ({ id: 'doc', data } as Document);

describe('personaCustomizeApp.utils', () => {
  it('starts a persona that has no layout with an empty document', () => {
    expect(getEmptyPersonaDocument({ name: 'steward' })).toEqual({
      name: 'steward-steward',
      fullyQualifiedName: 'persona.steward',
      entityType: 'Page',
      data: { pages: [], navigation: null },
    });
  });

  it('writes the sidebar and removes it again with null', () => {
    const customized = withSidebarNavigation(
      documentOf({ pages: [] }),
      navigation
    );

    expect(getSidebarNavigation(customized)).toEqual(navigation);
    expect(withSidebarNavigation(customized, null).data).toEqual({ pages: [] });
    expect(getSidebarNavigation(undefined)).toBeNull();
  });

  it('sets one page view and keeps the other App Layout settings', () => {
    const entry = {
      personaId: 'p1',
      personaName: 'steward',
      appMode: AppMode.AI,
      defaultViewModes: { subDomains: PageViewMode.Card },
    };
    const updated = withPageViewMode(
      documentOf({ personaPreferences: [entry] }),
      { id: 'p1', name: 'steward' },
      'domains',
      PageViewMode.Tree
    );

    expect(updated.data.personaPreferences).toEqual([
      {
        ...entry,
        defaultViewModes: {
          subDomains: PageViewMode.Card,
          domains: PageViewMode.Tree,
        },
      },
    ]);
    expect(restoreDefaults(updated, undefined).data.personaPreferences).toEqual(
      [entry]
    );
  });

  describe('restoreDefaults', () => {
    const draft = withSidebarNavigation(
      documentOf({
        pages: [
          page(PageType.Domain, 'edited'),
          page(PageType.LandingPage, 'edited'),
        ],
        personaPreferences: ['kept'],
      }),
      navigation
    );
    const shipped = documentOf({
      pages: [page(PageType.LandingPage, 'shipped')],
    });

    it('restores one page and leaves everything else edited', () => {
      const restored = restoreDefaults(draft, shipped, PageType.LandingPage);

      expect(restored.data.pages).toEqual([
        page(PageType.Domain, 'edited'),
        page(PageType.LandingPage, 'shipped'),
      ]);
      expect(getSidebarNavigation(restored)).toEqual(navigation);
    });

    it('removes a page that did not ship customized', () => {
      expect(
        restoreDefaults(draft, shipped, PageType.Domain).data.pages
      ).toEqual([page(PageType.LandingPage, 'edited')]);
    });

    it('restores all pages and the sidebar, keeping other settings', () => {
      expect(restoreDefaults(draft, shipped).data).toEqual({
        pages: shipped.data.pages,
        personaPreferences: ['kept'],
      });
    });

    it('goes back to the app defaults without a shipped copy', () => {
      expect(restoreDefaults(draft, undefined).data).toEqual({
        pages: [],
        personaPreferences: ['kept'],
      });
    });
  });

  describe('resolvePreviewTarget', () => {
    const pages: PersonaPreviewPage[] = [
      { kind: 'home', path: '/' },
      {
        kind: 'layout',
        path: '/data-marketplace',
        pageType: PageType.DataMarketplace,
      },
      {
        kind: 'listing',
        path: '/data-marketplace/domains',
        titleKey: 'label.domain-plural',
        pageTypes: [PageType.Domain],
      },
      { kind: 'listing', path: '/metrics', titleKey: 'label.metric-plural' },
    ];
    const items = [
      { key: 'home', action: { path: '/' } },
      { key: 'marketplace', action: { path: '/data-marketplace' } },
      {
        key: 'marketplace.domains',
        action: { path: '/data-marketplace/domains' },
      },
    ] as MainNavItem[];
    const resolve = (pathname: string) =>
      resolvePreviewTarget(pathname, pages, items);

    it('opens the listing of a page, picking the most specific route', () => {
      expect(resolve('/data-marketplace/domains')).toEqual({
        page: 'marketplace.domains',
      });
      expect(resolve('/data-marketplace')).toEqual({ page: 'marketplace' });
    });

    it('opens the details page for a link to an entity', () => {
      expect(resolve('/data-marketplace/domains/Finance')).toEqual({
        page: 'marketplace.domains',
        pageType: PageType.Domain,
      });
    });

    it('leads nowhere for a page outside the mode or its sidebar', () => {
      expect(resolve('/settings')).toBeUndefined();
      expect(resolve('/metrics')).toBeUndefined();
    });
  });
});
