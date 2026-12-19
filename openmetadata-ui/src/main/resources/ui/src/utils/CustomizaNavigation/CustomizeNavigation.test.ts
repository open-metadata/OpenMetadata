/*
 *  Copyright 2024 Collate.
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

import { LeftSidebarItemExample } from '../../components/Settings/Applications/plugins/AppPlugin';
import { NavigationItem } from '../../generated/system/ui/uiCustomization';
import leftSidebarClassBase from '../LeftSidebarClassBase';
import { getNavigationItems } from '../SettingsNavigationPageUtils';
import {
  filterHiddenNavigationItems,
  getHiddenKeysFromNavigationItems,
  getSidebarItemsWithPlugins,
  getTreeDataForNavigationItems,
  mergePluginSidebarItems,
} from './CustomizeNavigation';

jest.mock('../LeftSidebarClassBase', () => ({
  getSidebarItems: jest.fn().mockReturnValue([
    {
      key: 'home',
      title: 'Home',
      icon: 'home-icon',
      children: [
        {
          key: 'dashboard',
          title: 'Dashboard',
          icon: 'dashboard-icon',
        },
      ],
    },
    {
      key: 'explore',
      title: 'Explore',
      icon: 'explore-icon',
    },
  ]),
}));

describe('CustomizeNavigation Utils', () => {
  const mockNavigationItems: NavigationItem[] = [
    {
      id: 'home',
      title: 'Home',
      isHidden: false,
      pageId: 'home',
      children: [
        {
          id: 'dashboard',
          title: 'Dashboard',
          isHidden: true,
          pageId: 'dashboard',
        },
      ],
    },
    {
      id: 'explore',
      title: 'Explore',
      isHidden: false,
      pageId: 'explore',
    },
  ];

  describe('getTreeDataForNavigationItems', () => {
    it('should return tree data with icons from sidebar items when navigation items are provided', () => {
      const result = getTreeDataForNavigationItems(mockNavigationItems);

      expect(result).toHaveLength(2);
      expect(result[0]).toEqual({
        key: 'home',
        title: 'Home',
        icon: 'home-icon',
        children: [
          {
            key: 'dashboard',
            title: 'Dashboard',
            icon: 'dashboard-icon',
          },
        ],
      });
      expect(result[1]).toEqual({
        key: 'explore',
        title: 'Explore',
        icon: 'explore-icon',
      });
    });

    it('should return sidebar items when navigation items are not provided', () => {
      const result = getTreeDataForNavigationItems(null);

      expect(result).toHaveLength(2);
      expect(result[0]).toMatchObject({
        key: 'home',
        title: 'Home',
        icon: 'home-icon',
      });
      expect(result[1]).toMatchObject({
        key: 'explore',
        title: 'Explore',
        icon: 'explore-icon',
      });
    });

    it('should mark items as hidden when not found in navigation map', () => {
      const limitedNavItems: NavigationItem[] = [
        {
          id: 'home',
          title: 'Home',
          isHidden: false,
          pageId: 'home',
        },
      ];

      const result = getTreeDataForNavigationItems(limitedNavItems);

      expect((result[0] as { isHidden?: boolean }).isHidden).toBeUndefined();
      expect((result[1] as { isHidden?: boolean }).isHidden).toBe(true);
      expect(result[1].key).toBe('explore');
    });

    it('should handle parent items that are hidden', () => {
      const hiddenParentItems: NavigationItem[] = [
        {
          id: 'home',
          title: 'Home Custom',
          isHidden: true,
          pageId: 'home',
          children: [
            {
              id: 'dashboard',
              title: 'Dashboard Custom',
              isHidden: false,
              pageId: 'dashboard',
            },
          ],
        },
      ];

      const result = getTreeDataForNavigationItems(hiddenParentItems);

      expect(result[0].title).toBe('Home Custom');
      expect(result[0].children?.[0].title).toBe('Dashboard Custom');
    });

    it('should use fallback values for children not in navigation map', () => {
      const navItemsWithoutChild: NavigationItem[] = [
        {
          id: 'home',
          title: 'Home',
          isHidden: false,
          pageId: 'home',
        },
      ];

      const result = getTreeDataForNavigationItems(navItemsWithoutChild);

      expect(result[0].children?.[0].title).toBe('Dashboard');
      expect(result[0].children?.[0].key).toBe('dashboard');
    });

    it('should handle plugins with navigation items', () => {
      const mockPlugins = [
        {
          name: 'test-plugin',
          isInstalled: true,
          getSidebarActions: jest.fn().mockReturnValue([
            {
              key: 'plugin-item',
              title: 'Plugin Item',
              icon: 'plugin-icon',
              dataTestId: 'plugin-item',
            },
          ]),
        },
      ];

      const result = getTreeDataForNavigationItems(
        mockNavigationItems,
        mockPlugins
      );

      expect(result).toHaveLength(3);
      expect(result[2].key).toBe('plugin-item');
      expect((result[2] as { isHidden?: boolean }).isHidden).toBe(true);
    });

    it('should preserve the saved order of top-level items', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        { key: 'home', title: 'Home', icon: 'home-icon' },
        { key: 'explore', title: 'Explore', icon: 'explore-icon' },
        { key: 'lineage', title: 'Lineage', icon: 'lineage-icon' },
      ]);

      const savedNav: NavigationItem[] = [
        { id: 'lineage', title: 'Lineage', isHidden: false, pageId: 'lineage' },
        { id: 'home', title: 'Home', isHidden: false, pageId: 'home' },
        { id: 'explore', title: 'Explore', isHidden: false, pageId: 'explore' },
      ];

      const result = getTreeDataForNavigationItems(savedNav);

      expect(result.map((item) => item.key)).toEqual([
        'lineage',
        'home',
        'explore',
      ]);
    });

    it('should preserve the saved order of children within a group', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        {
          key: 'home',
          title: 'Home',
          icon: 'home-icon',
          children: [
            { key: 'a', title: 'A', icon: 'a-icon' },
            { key: 'b', title: 'B', icon: 'b-icon' },
            { key: 'c', title: 'C', icon: 'c-icon' },
          ],
        },
      ]);

      const savedNav: NavigationItem[] = [
        {
          id: 'home',
          title: 'Home',
          isHidden: false,
          pageId: 'home',
          children: [
            { id: 'c', title: 'C', isHidden: false, pageId: 'c' },
            { id: 'a', title: 'A', isHidden: false, pageId: 'a' },
            { id: 'b', title: 'B', isHidden: false, pageId: 'b' },
          ],
        },
      ];

      const result = getTreeDataForNavigationItems(savedNav);

      expect(result[0].children?.map((child) => child.key)).toEqual([
        'c',
        'a',
        'b',
      ]);
    });

    it('should keep a child moved to another group under its new parent', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        {
          key: 'observability',
          title: 'Observability',
          icon: 'observability-icon',
          children: [
            { key: 'data-quality', title: 'Data Quality', icon: 'dq-icon' },
            {
              key: 'incident-manager',
              title: 'Incident Manager',
              icon: 'im-icon',
            },
          ],
        },
        {
          key: 'governance',
          title: 'Govern',
          icon: 'govern-icon',
          children: [
            { key: 'glossary', title: 'Glossary', icon: 'glossary-icon' },
          ],
        },
      ]);

      const savedNav: NavigationItem[] = [
        {
          id: 'observability',
          title: 'Observability',
          isHidden: false,
          pageId: 'observability',
          children: [
            {
              id: 'data-quality',
              title: 'Data Quality',
              isHidden: false,
              pageId: 'data-quality',
            },
          ],
        },
        {
          id: 'governance',
          title: 'Govern',
          isHidden: false,
          pageId: 'governance',
          children: [
            {
              id: 'glossary',
              title: 'Glossary',
              isHidden: false,
              pageId: 'glossary',
            },
            {
              id: 'incident-manager',
              title: 'Incident Manager',
              isHidden: false,
              pageId: 'incident-manager',
            },
          ],
        },
      ];

      const result = getTreeDataForNavigationItems(savedNav);

      expect(result[0].key).toBe('observability');
      expect(result[0].children?.map((child) => child.key)).toEqual([
        'data-quality',
      ]);
      expect(result[1].key).toBe('governance');
      expect(result[1].children?.map((child) => child.key)).toEqual([
        'glossary',
        'incident-manager',
      ]);
    });

    it('should append new default children after the saved children', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        {
          key: 'home',
          title: 'Home',
          icon: 'home-icon',
          children: [
            {
              key: 'new-feature',
              title: 'New Feature',
              icon: 'new-feature-icon',
            },
            { key: 'dashboard', title: 'Dashboard', icon: 'dashboard-icon' },
          ],
        },
      ]);

      const savedNav: NavigationItem[] = [
        {
          id: 'home',
          title: 'Home',
          isHidden: false,
          pageId: 'home',
          children: [
            {
              id: 'dashboard',
              title: 'Dashboard',
              isHidden: false,
              pageId: 'dashboard',
            },
          ],
        },
      ];

      const result = getTreeDataForNavigationItems(savedNav);

      expect(result[0].children?.map((child) => child.key)).toEqual([
        'dashboard',
        'new-feature',
      ]);
    });

    it('should not duplicate a saved child under a new default top-level group', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        { key: 'home', title: 'Home', icon: 'home-icon', children: [] },
        {
          key: 'new-group',
          title: 'New Group',
          icon: 'new-group-icon',
          children: [
            { key: 'shared-child', title: 'Shared Child', icon: 'shared-icon' },
            {
              key: 'brand-new-child',
              title: 'Brand New Child',
              icon: 'brand-new-icon',
            },
          ],
        },
      ]);

      // Shared Child was already moved under Home before New Group was added
      const savedNav: NavigationItem[] = [
        {
          id: 'home',
          title: 'Home',
          isHidden: false,
          pageId: 'home',
          children: [
            {
              id: 'shared-child',
              title: 'Shared Child',
              isHidden: false,
              pageId: 'shared-child',
            },
          ],
        },
      ];

      const result = getTreeDataForNavigationItems(savedNav);
      const homeNode = result.find((node) => node.key === 'home');
      const newGroupNode = result.find((node) => node.key === 'new-group');

      expect(homeNode?.children?.map((child) => child.key)).toEqual([
        'shared-child',
      ]);
      expect(newGroupNode?.children?.map((child) => child.key)).toEqual([
        'brand-new-child',
      ]);
    });

    // Regression tests for nested (3rd-level) navigation round-trip.
    // The reload path used to model only 2 levels, so saved grandchildren
    // were dropped on reload and later persisted as hidden — silently
    // corrupting the persona navigation document.
    const nodeKeys = (
      nodes: ReturnType<typeof getTreeDataForNavigationItems>
    ): string[] =>
      nodes.flatMap((node) => [
        String(node.key),
        ...(node.children ? nodeKeys(node.children) : []),
      ]);

    it('preserves saved grandchildren (3rd level) on reload', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        {
          key: 'a',
          title: 'A',
          icon: 'a-icon',
          children: [
            { key: 'x', title: 'X', icon: 'x-icon' },
            { key: 'y', title: 'Y', icon: 'y-icon' },
          ],
        },
        {
          key: 'b',
          title: 'B',
          icon: 'b-icon',
          children: [
            { key: 'b1', title: 'B1', icon: 'b1-icon' },
            { key: 'b2', title: 'B2', icon: 'b2-icon' },
          ],
        },
      ]);

      // Group `a` (with children x, y) was dropped "on" group `b`,
      // producing a 3-level tree persisted as b -> [a -> [x, y], b1, b2].
      const savedNav: NavigationItem[] = [
        {
          id: 'b',
          title: 'B',
          isHidden: false,
          pageId: 'b',
          children: [
            {
              id: 'a',
              title: 'A',
              isHidden: false,
              pageId: 'a',
              children: [
                { id: 'x', title: 'X', isHidden: false, pageId: 'x' },
                { id: 'y', title: 'Y', isHidden: false, pageId: 'y' },
              ],
            },
            { id: 'b1', title: 'B1', isHidden: false, pageId: 'b1' },
            { id: 'b2', title: 'B2', isHidden: false, pageId: 'b2' },
          ],
        },
      ];

      const result = getTreeDataForNavigationItems(savedNav);
      const bNode = result.find((node) => node.key === 'b');
      const aNode = bNode?.children?.find((child) => child.key === 'a');

      // Grandchildren `x` and `y` must still exist under `a` after reload.
      expect(aNode?.children?.map((child) => child.key)).toEqual(['x', 'y']);
      // They must exist somewhere in the rebuilt tree (not silently dropped).
      expect(nodeKeys(result)).toEqual(['b', 'a', 'x', 'y', 'b1', 'b2']);
      // `a` must not be re-added as a hidden top-level default.
      expect(result).toHaveLength(1);
      expect(result[0].key).toBe('b');
    });

    it('preserves a leaf moved under a submenu item (3rd level)', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        {
          key: 'g',
          title: 'G',
          icon: 'g-icon',
          children: [{ key: 'g1', title: 'G1', icon: 'g1-icon' }],
        },
        { key: 'c', title: 'C', icon: 'c-icon' },
      ]);

      // Leaf `c` was dropped "on" the submenu item `g1`,
      // producing g -> [g1 -> [c]]; it must stay nested, not revert to top.
      const savedNav: NavigationItem[] = [
        {
          id: 'g',
          title: 'G',
          isHidden: false,
          pageId: 'g',
          children: [
            {
              id: 'g1',
              title: 'G1',
              isHidden: false,
              pageId: 'g1',
              children: [{ id: 'c', title: 'C', isHidden: false, pageId: 'c' }],
            },
          ],
        },
      ];

      const result = getTreeDataForNavigationItems(savedNav);
      const gNode = result.find((node) => node.key === 'g');
      const g1Node = gNode?.children?.find((child) => child.key === 'g1');

      expect(g1Node?.children?.map((child) => child.key)).toEqual(['c']);
      // `c` must not reappear as a hidden top-level default.
      expect(result.some((node) => node.key === 'c')).toBe(false);
      expect(
        (result.find((node) => node.key === 'c') as { isHidden?: boolean })
          ?.isHidden
      ).toBeUndefined();
    });

    it('preserves 4-level nesting on reload', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        {
          key: 'root',
          title: 'Root',
          icon: 'root-icon',
          children: [{ key: 'mid', title: 'Mid', icon: 'mid-icon' }],
        },
        {
          key: 'leaf',
          title: 'Leaf',
          icon: 'leaf-icon',
          children: [{ key: 'sub', title: 'Sub', icon: 'sub-icon' }],
        },
      ]);

      const savedNav: NavigationItem[] = [
        {
          id: 'root',
          title: 'Root',
          isHidden: false,
          pageId: 'root',
          children: [
            {
              id: 'mid',
              title: 'Mid',
              isHidden: false,
              pageId: 'mid',
              children: [
                {
                  id: 'leaf',
                  title: 'Leaf',
                  isHidden: false,
                  pageId: 'leaf',
                  children: [
                    { id: 'sub', title: 'Sub', isHidden: false, pageId: 'sub' },
                  ],
                },
              ],
            },
          ],
        },
      ];

      const result = getTreeDataForNavigationItems(savedNav);
      const root = result.find((node) => node.key === 'root');
      const mid = root?.children?.find((child) => child.key === 'mid');
      const leaf = mid?.children?.find((child) => child.key === 'leaf');

      expect(leaf?.children?.map((child) => child.key)).toEqual(['sub']);
      expect(nodeKeys(result)).toEqual(['root', 'mid', 'leaf', 'sub']);
    });

    it('round-trips a 3-level tree through save and reload without loss', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        {
          key: 'home',
          title: 'Home',
          icon: 'home-icon',
          children: [
            { key: 'dashboard', title: 'Dashboard', icon: 'dashboard-icon' },
            { key: 'explore', title: 'Explore', icon: 'explore-icon' },
          ],
        },
        { key: 'glossary', title: 'Glossary', icon: 'glossary-icon' },
      ]);

      // explore was nested under dashboard: home -> [dashboard -> [explore]].
      // This is the 3-level shape that used to be silently flattened on reload.
      const savedNav: NavigationItem[] = [
        {
          id: 'home',
          title: 'Home',
          isHidden: false,
          pageId: 'home',
          children: [
            {
              id: 'dashboard',
              title: 'Dashboard',
              isHidden: false,
              pageId: 'dashboard',
              children: [
                {
                  id: 'explore',
                  title: 'Explore',
                  isHidden: false,
                  pageId: 'explore',
                  children: [],
                },
              ],
            },
          ],
        },
        {
          id: 'glossary',
          title: 'Glossary',
          isHidden: false,
          pageId: 'glossary',
          children: [],
        },
      ];

      // Reload from the saved document.
      const reloaded = getTreeDataForNavigationItems(savedNav);

      // The grandchild must survive the reload.
      expect(nodeKeys(reloaded)).toEqual([
        'home',
        'dashboard',
        'explore',
        'glossary',
      ]);

      // Re-saving the reloaded tree must keep the grandchild under its new
      // parent (the core data-loss guarantee: no flattening, no orphan).
      const reSaved = getNavigationItems(
        reloaded,
        getHiddenKeysFromNavigationItems(savedNav)
      );
      const findItem = (
        items: NavigationItem[],
        id: string
      ): NavigationItem | undefined =>
        items.find((item) => item.id === id) ??
        items.map((item) => findItem(item.children ?? [], id)).find(Boolean);

      const dashboardReSaved = findItem(reSaved, 'dashboard');

      expect(dashboardReSaved?.children?.map((child) => child.id)).toEqual([
        'explore',
      ]);
      // `explore` must not be orphaned back to the top level, nor hidden.
      expect(reSaved.map((item) => item.id)).toEqual(['home', 'glossary']);
      expect(findItem(reSaved, 'explore')?.isHidden).toBe(false);
    });
  });

  describe('getHiddenKeysFromNavigationItems', () => {
    it('should return array of hidden item keys', () => {
      const result = getHiddenKeysFromNavigationItems(mockNavigationItems);

      expect(result).toEqual(['dashboard']);
      expect(result).toHaveLength(1);
    });

    it('should return empty array when no navigation items are provided', () => {
      const result = getHiddenKeysFromNavigationItems(null);

      expect(result).toEqual([]);
    });

    it('should return empty array when no items are hidden', () => {
      const items = [
        {
          id: 'home',
          title: 'Home',
          isHidden: false,
          pageId: 'home',
          children: [
            {
              id: 'dashboard',
              title: 'Dashboard',
              isHidden: false,
              pageId: 'dashboard',
            },
          ],
        },
        {
          id: 'explore',
          title: 'Explore',
          isHidden: false,
          pageId: 'explore',
        },
      ];
      const result = getHiddenKeysFromNavigationItems(items);

      expect(result).toEqual([]);
    });

    it('should return keys for items not in navigation map', () => {
      const limitedNavItems: NavigationItem[] = [
        {
          id: 'home',
          title: 'Home',
          isHidden: false,
          pageId: 'home',
        },
      ];

      const result = getHiddenKeysFromNavigationItems(limitedNavItems);

      expect(result).toContain('explore');
    });

    it('should return keys for parent items that are hidden', () => {
      const hiddenParentItems: NavigationItem[] = [
        {
          id: 'home',
          title: 'Home',
          isHidden: true,
          pageId: 'home',
          children: [
            {
              id: 'dashboard',
              title: 'Dashboard',
              isHidden: false,
              pageId: 'dashboard',
            },
          ],
        },
        {
          id: 'explore',
          title: 'Explore',
          isHidden: false,
          pageId: 'explore',
        },
      ];

      const result = getHiddenKeysFromNavigationItems(hiddenParentItems);

      expect(result).toContain('home');
    });

    it('should handle multiple hidden children', () => {
      const multipleHiddenChildren: NavigationItem[] = [
        {
          id: 'home',
          title: 'Home',
          isHidden: false,
          pageId: 'home',
          children: [
            {
              id: 'dashboard',
              title: 'Dashboard',
              isHidden: true,
              pageId: 'dashboard',
            },
          ],
        },
        {
          id: 'explore',
          title: 'Explore',
          isHidden: true,
          pageId: 'explore',
        },
      ];

      const result = getHiddenKeysFromNavigationItems(multipleHiddenChildren);

      expect(result).toContain('dashboard');
      expect(result).toContain('explore');
    });

    it('should handle plugins with hidden items', () => {
      const mockPlugins = [
        {
          name: 'test-plugin',
          isInstalled: true,
          getSidebarActions: jest.fn().mockReturnValue([
            {
              key: 'plugin-item',
              title: 'Plugin Item',
              icon: 'plugin-icon',
              dataTestId: 'plugin-item',
            },
          ]),
        },
      ];

      const result = getHiddenKeysFromNavigationItems(
        mockNavigationItems,
        mockPlugins
      );

      expect(result).toContain('dashboard');
      expect(result).toContain('plugin-item');
    });

    it('new child should be in hidden keys when absent from saved nav', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        {
          key: 'home',
          title: 'Home',
          icon: 'home-icon',
          children: [
            { key: 'dashboard', title: 'Dashboard', icon: 'dashboard-icon' },
            {
              key: 'new-feature',
              title: 'New Feature',
              icon: 'new-feature-icon',
            },
          ],
        },
        { key: 'explore', title: 'Explore', icon: 'explore-icon' },
      ]);

      const savedNav: NavigationItem[] = [
        {
          id: 'home',
          title: 'Home',
          isHidden: false,
          pageId: 'home',
          children: [
            {
              id: 'dashboard',
              title: 'Dashboard',
              isHidden: false,
              pageId: 'dashboard',
            },
          ],
        },
        { id: 'explore', title: 'Explore', isHidden: false, pageId: 'explore' },
      ];

      const result = getHiddenKeysFromNavigationItems(savedNav);

      expect(result).toContain('new-feature');
    });

    it('new top-level item should be in hidden keys when absent from saved nav', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        {
          key: 'home',
          title: 'Home',
          icon: 'home-icon',
          children: [
            { key: 'dashboard', title: 'Dashboard', icon: 'dashboard-icon' },
          ],
        },
        { key: 'explore', title: 'Explore', icon: 'explore-icon' },
        {
          key: 'ontology-explorer',
          title: 'Ontology Explorer',
          icon: 'ontology-icon',
        },
      ]);

      const savedNav: NavigationItem[] = [
        {
          id: 'home',
          title: 'Home',
          isHidden: false,
          pageId: 'home',
          children: [
            {
              id: 'dashboard',
              title: 'Dashboard',
              isHidden: false,
              pageId: 'dashboard',
            },
          ],
        },
        { id: 'explore', title: 'Explore', isHidden: false, pageId: 'explore' },
      ];

      const result = getHiddenKeysFromNavigationItems(savedNav);

      expect(result).toContain('ontology-explorer');
    });

    it('child item should be in hidden keys when explicitly hidden in saved nav', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        {
          key: 'home',
          title: 'Home',
          icon: 'home-icon',
          children: [
            { key: 'dashboard', title: 'Dashboard', icon: 'dashboard-icon' },
            {
              key: 'new-feature',
              title: 'New Feature',
              icon: 'new-feature-icon',
            },
          ],
        },
        { key: 'explore', title: 'Explore', icon: 'explore-icon' },
      ]);

      const savedNav: NavigationItem[] = [
        {
          id: 'home',
          title: 'Home',
          isHidden: false,
          pageId: 'home',
          children: [
            {
              id: 'dashboard',
              title: 'Dashboard',
              isHidden: false,
              pageId: 'dashboard',
            },
            {
              id: 'new-feature',
              title: 'New Feature',
              isHidden: true,
              pageId: 'new-feature',
            },
          ],
        },
        { id: 'explore', title: 'Explore', isHidden: false, pageId: 'explore' },
      ];

      const result = getHiddenKeysFromNavigationItems(savedNav);

      expect(result).toContain('new-feature');
    });

    it('should not mark a moved child as hidden when it is visible under its new parent', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        {
          key: 'observability',
          title: 'Observability',
          icon: 'observability-icon',
          children: [
            { key: 'data-quality', title: 'Data Quality', icon: 'dq-icon' },
            {
              key: 'incident-manager',
              title: 'Incident Manager',
              icon: 'im-icon',
            },
          ],
        },
        {
          key: 'governance',
          title: 'Govern',
          icon: 'govern-icon',
          children: [
            { key: 'glossary', title: 'Glossary', icon: 'glossary-icon' },
          ],
        },
      ]);

      const savedNav: NavigationItem[] = [
        {
          id: 'observability',
          title: 'Observability',
          isHidden: false,
          pageId: 'observability',
          children: [
            {
              id: 'data-quality',
              title: 'Data Quality',
              isHidden: false,
              pageId: 'data-quality',
            },
          ],
        },
        {
          id: 'governance',
          title: 'Govern',
          isHidden: false,
          pageId: 'governance',
          children: [
            {
              id: 'glossary',
              title: 'Glossary',
              isHidden: false,
              pageId: 'glossary',
            },
            {
              id: 'incident-manager',
              title: 'Incident Manager',
              isHidden: false,
              pageId: 'incident-manager',
            },
          ],
        },
      ];

      const result = getHiddenKeysFromNavigationItems(savedNav);

      expect(result).not.toContain('incident-manager');
    });

    it('should not mark saved grandchildren as hidden', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        {
          key: 'a',
          title: 'A',
          icon: 'a-icon',
          children: [
            { key: 'x', title: 'X', icon: 'x-icon' },
            { key: 'y', title: 'Y', icon: 'y-icon' },
          ],
        },
        {
          key: 'b',
          title: 'B',
          icon: 'b-icon',
          children: [
            { key: 'b1', title: 'B1', icon: 'b1-icon' },
            { key: 'b2', title: 'B2', icon: 'b2-icon' },
          ],
        },
      ]);

      // b -> [a -> [x, y], b1, b2]; x and y are 3rd-level (grandchildren).
      const savedNav: NavigationItem[] = [
        {
          id: 'b',
          title: 'B',
          isHidden: false,
          pageId: 'b',
          children: [
            {
              id: 'a',
              title: 'A',
              isHidden: false,
              pageId: 'a',
              children: [
                { id: 'x', title: 'X', isHidden: false, pageId: 'x' },
                { id: 'y', title: 'Y', isHidden: false, pageId: 'y' },
              ],
            },
            { id: 'b1', title: 'B1', isHidden: false, pageId: 'b1' },
            { id: 'b2', title: 'B2', isHidden: false, pageId: 'b2' },
          ],
        },
      ];

      const result = getHiddenKeysFromNavigationItems(savedNav);

      expect(result).not.toContain('x');
      expect(result).not.toContain('y');
      expect(result).not.toContain('a');
    });

    it('should not mark a leaf moved under a submenu item as hidden', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        {
          key: 'g',
          title: 'G',
          icon: 'g-icon',
          children: [{ key: 'g1', title: 'G1', icon: 'g1-icon' }],
        },
        { key: 'c', title: 'C', icon: 'c-icon' },
      ]);

      // g -> [g1 -> [c]]; `c` is now a grandchild, not a hidden top-level item.
      const savedNav: NavigationItem[] = [
        {
          id: 'g',
          title: 'G',
          isHidden: false,
          pageId: 'g',
          children: [
            {
              id: 'g1',
              title: 'G1',
              isHidden: false,
              pageId: 'g1',
              children: [{ id: 'c', title: 'C', isHidden: false, pageId: 'c' }],
            },
          ],
        },
      ];

      const result = getHiddenKeysFromNavigationItems(savedNav);

      expect(result).not.toContain('c');
    });

    it('should report a grandchild as hidden when explicitly hidden in the saved nav', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        {
          key: 'g',
          title: 'G',
          icon: 'g-icon',
          children: [{ key: 'g1', title: 'G1', icon: 'g1-icon' }],
        },
        { key: 'c', title: 'C', icon: 'c-icon' },
      ]);

      const savedNav: NavigationItem[] = [
        {
          id: 'g',
          title: 'G',
          isHidden: false,
          pageId: 'g',
          children: [
            {
              id: 'g1',
              title: 'G1',
              isHidden: false,
              pageId: 'g1',
              children: [{ id: 'c', title: 'C', isHidden: true, pageId: 'c' }],
            },
          ],
        },
      ];

      const result = getHiddenKeysFromNavigationItems(savedNav);

      expect(result).toContain('c');
    });
  });

  describe('filterHiddenNavigationItems', () => {
    it('should filter out hidden items and their children', () => {
      const result = filterHiddenNavigationItems(mockNavigationItems);

      expect(result).toEqual([
        {
          key: 'home',
          title: 'Home',
          icon: 'home-icon',
        },
        {
          key: 'explore',
          title: 'Explore',
          icon: 'explore-icon',
        },
      ]);
    });

    it('should return original sidebar items when no navigation items provided', () => {
      const result = filterHiddenNavigationItems(null);

      expect(result).toEqual(leftSidebarClassBase.getSidebarItems());
    });

    it('should return null for items not found in sidebar map', () => {
      const items = [
        {
          id: 'non-existent',
          title: 'Non Existent',
          isHidden: false,
          pageId: 'non-existent',
        },
      ];
      const result = filterHiddenNavigationItems(items);

      expect(result).toEqual([]);
    });

    it('should merge plugin items when plugins are provided', () => {
      const mockPlugins = [
        {
          name: 'test-plugin',
          isInstalled: true,
          getSidebarActions: jest.fn().mockReturnValue([
            {
              key: 'plugin-item',
              title: 'Plugin Item',
              icon: 'plugin-icon',
              dataTestId: 'plugin-item',
              index: 1,
            },
          ]),
        },
      ];

      const result = filterHiddenNavigationItems(null, mockPlugins);

      expect(result).toHaveLength(3);
      expect(result[0].key).toBe('home');
      expect(result[1].key).toBe('plugin-item');
      expect(result[2].key).toBe('explore');
    });

    it('should merge plugin items with filtered navigation items', () => {
      const mockPlugins = [
        {
          name: 'test-plugin',
          isInstalled: true,
          getSidebarActions: jest.fn().mockReturnValue([
            {
              key: 'plugin-item',
              title: 'Plugin Item',
              icon: 'plugin-icon',
              dataTestId: 'plugin-item',
            },
          ]),
        },
      ];

      const result = filterHiddenNavigationItems(
        mockNavigationItems,
        mockPlugins
      );

      expect(result).toHaveLength(3);
      expect(result[0].key).toBe('home');
      expect(result[1].key).toBe('explore');
      expect(result[2].key).toBe('plugin-item');
    });

    it('new child should be disabled when it is absent from the saved persona nav', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        {
          key: 'home',
          title: 'Home',
          icon: 'home-icon',
          children: [
            { key: 'dashboard', title: 'Dashboard', icon: 'dashboard-icon' },
            {
              key: 'new-feature',
              title: 'New Feature',
              icon: 'new-feature-icon',
            },
          ],
        },
        { key: 'explore', title: 'Explore', icon: 'explore-icon' },
      ]);

      const savedNav: NavigationItem[] = [
        {
          id: 'home',
          title: 'Home',
          isHidden: false,
          pageId: 'home',
          children: [
            {
              id: 'dashboard',
              title: 'Dashboard',
              isHidden: false,
              pageId: 'dashboard',
            },
          ],
        },
        { id: 'explore', title: 'Explore', isHidden: false, pageId: 'explore' },
      ];

      const result = filterHiddenNavigationItems(savedNav);
      const homeItem = result.find((item) => item.key === 'home');

      expect(
        homeItem?.children?.some((c) => c.key === 'new-feature')
      ).toBeFalsy();
    });

    it('new top-level item should be disabled when it is absent from the saved persona nav', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        {
          key: 'home',
          title: 'Home',
          icon: 'home-icon',
          children: [
            { key: 'dashboard', title: 'Dashboard', icon: 'dashboard-icon' },
          ],
        },
        { key: 'explore', title: 'Explore', icon: 'explore-icon' },
        {
          key: 'ontology-explorer',
          title: 'Ontology Explorer',
          icon: 'ontology-icon',
        },
      ]);

      const savedNav: NavigationItem[] = [
        {
          id: 'home',
          title: 'Home',
          isHidden: false,
          pageId: 'home',
          children: [
            {
              id: 'dashboard',
              title: 'Dashboard',
              isHidden: false,
              pageId: 'dashboard',
            },
          ],
        },
        { id: 'explore', title: 'Explore', isHidden: false, pageId: 'explore' },
      ];

      const result = filterHiddenNavigationItems(savedNav);

      expect(result.some((item) => item.key === 'ontology-explorer')).toBe(
        false
      );
    });

    it('top-level item should be disabled when explicitly hidden in the saved persona nav', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        { key: 'home', title: 'Home', icon: 'home-icon', children: [] },
        { key: 'explore', title: 'Explore', icon: 'explore-icon' },
        {
          key: 'ontology-explorer',
          title: 'Ontology Explorer',
          icon: 'ontology-icon',
        },
      ]);

      const savedNav: NavigationItem[] = [
        { id: 'home', title: 'Home', isHidden: false, pageId: 'home' },
        { id: 'explore', title: 'Explore', isHidden: false, pageId: 'explore' },
        {
          id: 'ontology-explorer',
          title: 'Ontology Explorer',
          isHidden: true,
          pageId: 'ontology-explorer',
        },
      ];

      const result = filterHiddenNavigationItems(savedNav);

      expect(result.some((item) => item.key === 'ontology-explorer')).toBe(
        false
      );
    });

    it('child item should be disabled when explicitly hidden in the saved persona nav', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        {
          key: 'home',
          title: 'Home',
          icon: 'home-icon',
          children: [
            { key: 'dashboard', title: 'Dashboard', icon: 'dashboard-icon' },
            {
              key: 'new-feature',
              title: 'New Feature',
              icon: 'new-feature-icon',
            },
          ],
        },
        { key: 'explore', title: 'Explore', icon: 'explore-icon' },
      ]);

      const savedNav: NavigationItem[] = [
        {
          id: 'home',
          title: 'Home',
          isHidden: false,
          pageId: 'home',
          children: [
            {
              id: 'dashboard',
              title: 'Dashboard',
              isHidden: false,
              pageId: 'dashboard',
            },
            {
              id: 'new-feature',
              title: 'New Feature',
              isHidden: true,
              pageId: 'new-feature',
            },
          ],
        },
        { id: 'explore', title: 'Explore', isHidden: false, pageId: 'explore' },
      ];

      const result = filterHiddenNavigationItems(savedNav);
      const homeItem = result.find((item) => item.key === 'home');

      expect(
        homeItem?.children?.some((c) => c.key === 'new-feature')
      ).toBeFalsy();
    });

    it('should preserve a nested (3rd-level) child through the sidebar filter', () => {
      (leftSidebarClassBase.getSidebarItems as jest.Mock).mockReturnValueOnce([
        {
          key: 'home',
          title: 'Home',
          icon: 'home-icon',
          children: [
            { key: 'dashboard', title: 'Dashboard', icon: 'dashboard-icon' },
            { key: 'explore', title: 'Explore', icon: 'explore-icon' },
          ],
        },
        { key: 'glossary', title: 'Glossary', icon: 'glossary-icon' },
      ]);

      // explore was nested under dashboard: home -> [dashboard -> [explore]].
      const savedNav: NavigationItem[] = [
        {
          id: 'home',
          title: 'Home',
          isHidden: false,
          pageId: 'home',
          children: [
            {
              id: 'dashboard',
              title: 'Dashboard',
              isHidden: false,
              pageId: 'dashboard',
              children: [
                {
                  id: 'explore',
                  title: 'Explore',
                  isHidden: false,
                  pageId: 'explore',
                },
              ],
            },
          ],
        },
        {
          id: 'glossary',
          title: 'Glossary',
          isHidden: false,
          pageId: 'glossary',
        },
      ];

      const result = filterHiddenNavigationItems(savedNav);
      const homeItem = result.find((item) => item.key === 'home');
      const dashboardItem = homeItem?.children?.find(
        (child) => child.key === 'dashboard'
      );

      // The grandchild must survive the filter under its new parent rather
      // than being dropped or duplicated at the top level.
      expect(dashboardItem?.children?.some((c) => c.key === 'explore')).toBe(
        true
      );
      expect(result.some((item) => item.key === 'explore')).toBe(false);
    });
  });

  describe('mergePluginSidebarItems', () => {
    const HomeIcon = () => null;
    const ExploreIcon = () => null;
    const PluginIcon = () => null;
    const Plugin1Icon = () => null;
    const Plugin2Icon = () => null;
    const Plugin3Icon = () => null;
    const mockBaseItems = [
      {
        key: 'home',
        title: 'Home',
        icon: HomeIcon,
        dataTestId: 'home',
      },
      {
        key: 'explore',
        title: 'Explore',
        icon: ExploreIcon,
        dataTestId: 'explore',
      },
    ];

    it('should return base items when plugin items are empty', () => {
      const result = mergePluginSidebarItems(mockBaseItems, []);

      expect(result).toEqual(mockBaseItems);
    });

    it('should append plugin items without index at the end', () => {
      const pluginItems = [
        {
          key: 'plugin1',
          title: 'Plugin 1',
          icon: PluginIcon,
          dataTestId: 'plugin1',
        },
      ];

      const result = mergePluginSidebarItems(mockBaseItems, pluginItems);

      expect(result).toHaveLength(3);
      expect(result[2].key).toBe('plugin1');
    });

    it('should insert plugin items at specified index', () => {
      const pluginItems = [
        {
          key: 'plugin1',
          title: 'Plugin 1',
          icon: PluginIcon,
          dataTestId: 'plugin1',
          index: 1,
        },
      ];

      const result = mergePluginSidebarItems(mockBaseItems, pluginItems);

      expect(result).toHaveLength(3);
      expect(result[0].key).toBe('home');
      expect(result[1].key).toBe('plugin1');
      expect(result[2].key).toBe('explore');
    });

    it('should insert plugin items at index 0', () => {
      const pluginItems = [
        {
          key: 'plugin1',
          title: 'Plugin 1',
          icon: PluginIcon,
          dataTestId: 'plugin1',
          index: 0,
        },
      ];

      const result = mergePluginSidebarItems(mockBaseItems, pluginItems);

      expect(result).toHaveLength(3);
      expect(result[0].key).toBe('plugin1');
      expect(result[1].key).toBe('home');
      expect(result[2].key).toBe('explore');
    });

    it('should handle multiple plugin items with different indices', () => {
      const pluginItems = [
        {
          key: 'plugin2',
          title: 'Plugin 2',
          icon: Plugin2Icon,
          dataTestId: 'plugin2',
          index: 2,
        },
        {
          key: 'plugin1',
          title: 'Plugin 1',
          icon: Plugin1Icon,
          dataTestId: 'plugin1',
          index: 0,
        },
        {
          key: 'plugin3',
          title: 'Plugin 3',
          icon: Plugin3Icon,
          dataTestId: 'plugin3',
        },
      ];

      const result = mergePluginSidebarItems(mockBaseItems, pluginItems);

      expect(result).toHaveLength(5);
      expect(result[0].key).toBe('plugin1');
      expect(result[1].key).toBe('home');
      expect(result[2].key).toBe('plugin2');
      expect(result[3].key).toBe('explore');
      expect(result[4].key).toBe('plugin3');
    });

    it('should handle index greater than array length', () => {
      const pluginItems = [
        {
          key: 'plugin1',
          title: 'Plugin 1',
          icon: PluginIcon,
          dataTestId: 'plugin1',
          index: 999,
        },
      ];

      const result = mergePluginSidebarItems(mockBaseItems, pluginItems);

      expect(result).toHaveLength(3);
      expect(result[2].key).toBe('plugin1');
    });

    it('should exclude plugin items that are marked as hidden in navigationItems', () => {
      const pluginItems = [
        {
          key: 'plugin1',
          title: 'Plugin 1',
          icon: PluginIcon,
          dataTestId: 'plugin1',
          index: 1,
        },
      ];

      const navItems: NavigationItem[] = [
        {
          id: 'plugin1',
          title: 'Plugin 1',
          isHidden: true,
          pageId: 'plugin1',
        },
      ];

      const result = mergePluginSidebarItems(
        mockBaseItems,
        pluginItems,
        navItems
      );

      expect(result).toHaveLength(2);
      expect(result.some((item) => item.key === 'plugin1')).toBe(false);
    });

    it('should include plugin items that are marked as not hidden in navigationItems', () => {
      const pluginItems = [
        {
          key: 'plugin1',
          title: 'Plugin 1',
          icon: PluginIcon,
          dataTestId: 'plugin1',
          index: 1,
        },
      ];

      const navItems: NavigationItem[] = [
        {
          id: 'plugin1',
          title: 'Plugin 1',
          isHidden: false,
          pageId: 'plugin1',
        },
      ];

      const result = mergePluginSidebarItems(
        mockBaseItems,
        pluginItems,
        navItems
      );

      expect(result).toHaveLength(3);
      expect(result[1].key).toBe('plugin1');
    });

    it('should include plugin items when navigationItems is not provided', () => {
      const pluginItems = [
        {
          key: 'plugin1',
          title: 'Plugin 1',
          icon: PluginIcon,
          dataTestId: 'plugin1',
          index: 1,
        },
      ];

      const result = mergePluginSidebarItems(mockBaseItems, pluginItems);

      expect(result).toHaveLength(3);
      expect(result[1].key).toBe('plugin1');
    });

    it('should include plugin items when they do not exist in navigationItems', () => {
      const pluginItems = [
        {
          key: 'plugin1',
          title: 'Plugin 1',
          icon: PluginIcon,
          dataTestId: 'plugin1',
          index: 1,
        },
      ];

      const navItems: NavigationItem[] = [
        {
          id: 'other-item',
          title: 'Other Item',
          isHidden: false,
          pageId: 'other-item',
        },
      ];

      const result = mergePluginSidebarItems(
        mockBaseItems,
        pluginItems,
        navItems
      );

      expect(result).toHaveLength(3);
      expect(result[1].key).toBe('plugin1');
    });

    it('should handle multiple plugin items with mixed visibility states', () => {
      const pluginItems = [
        {
          key: 'plugin1',
          title: 'Plugin 1',
          icon: Plugin1Icon,
          dataTestId: 'plugin1',
          index: 0,
        },
        {
          key: 'plugin2',
          title: 'Plugin 2',
          icon: Plugin2Icon,
          dataTestId: 'plugin2',
          index: 1,
        },
        {
          key: 'plugin3',
          title: 'Plugin 3',
          icon: Plugin3Icon,
          dataTestId: 'plugin3',
          index: 2,
        },
      ];

      const navItems: NavigationItem[] = [
        {
          id: 'plugin1',
          title: 'Plugin 1',
          isHidden: false,
          pageId: 'plugin1',
        },
        {
          id: 'plugin2',
          title: 'Plugin 2',
          isHidden: true,
          pageId: 'plugin2',
        },
        {
          id: 'plugin3',
          title: 'Plugin 3',
          isHidden: false,
          pageId: 'plugin3',
        },
      ];

      const result = mergePluginSidebarItems(
        mockBaseItems,
        pluginItems as unknown as LeftSidebarItemExample[],
        navItems
      );

      expect(result).toHaveLength(4);
      expect(result[0].key).toBe('plugin1');
      expect(result[1].key).toBe('home');
      expect(result[2].key).toBe('plugin3');
      expect(result[3].key).toBe('explore');
      expect(result.some((item) => item.key === 'plugin2')).toBe(false);
    });
  });

  describe('getSidebarItemsWithPlugins', () => {
    it('should return base items when no plugins provided', () => {
      const result = getSidebarItemsWithPlugins();

      expect(result).toEqual(leftSidebarClassBase.getSidebarItems());
    });

    it('should return base items when plugins array is empty', () => {
      const result = getSidebarItemsWithPlugins([]);

      expect(result).toEqual(leftSidebarClassBase.getSidebarItems());
    });

    it('should merge plugin items with base sidebar items', () => {
      const mockPlugins = [
        {
          name: 'test-plugin',
          isInstalled: true,
          getSidebarActions: jest.fn().mockReturnValue([
            {
              key: 'plugin-item',
              title: 'Plugin Item',
              icon: 'plugin-icon',
              dataTestId: 'plugin-item',
              index: 1,
            },
          ]),
        },
      ];

      const result = getSidebarItemsWithPlugins(mockPlugins);

      expect(result).toHaveLength(3);
      expect(result[0].key).toBe('home');
      expect(result[1].key).toBe('plugin-item');
      expect(result[2].key).toBe('explore');
    });

    it('should handle multiple plugins', () => {
      const mockPlugins = [
        {
          name: 'plugin-1',
          isInstalled: true,
          getSidebarActions: jest.fn().mockReturnValue([
            {
              key: 'plugin-1-item',
              title: 'Plugin 1 Item',
              icon: 'plugin-1-icon',
              dataTestId: 'plugin-1-item',
              index: 0,
            },
          ]),
        },
        {
          name: 'plugin-2',
          isInstalled: true,
          getSidebarActions: jest.fn().mockReturnValue([
            {
              key: 'plugin-2-item',
              title: 'Plugin 2 Item',
              icon: 'plugin-2-icon',
              dataTestId: 'plugin-2-item',
            },
          ]),
        },
      ];

      const result = getSidebarItemsWithPlugins(mockPlugins);

      expect(result).toHaveLength(4);
      expect(result[0].key).toBe('plugin-1-item');
      expect(result[1].key).toBe('home');
      expect(result[2].key).toBe('explore');
      expect(result[3].key).toBe('plugin-2-item');
    });
  });
});
