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
import {
  IconComponent,
  MainNavItem,
  MORE_NAV_KEY,
  SubNavConfig,
} from '../../components/platform/ai-shell/Sidebar/navConfig';
import { NavigationItem } from '../../generated/system/ui/uiCustomization';
import {
  appendSidebarNode,
  getModulesWithHiddenSubItems,
  getSidebarHiddenKeys,
  getSidebarNavigationItems,
  getSidebarSubNavRows,
  getSidebarTreeData,
  isValidSidebarTree,
  moveSidebarNode,
  moveSidebarNodeToRoot,
  removeSidebarNode,
  SidebarTreeNode,
} from './CustomizeAppModeSidebarPage.utils';

jest.mock('../../utils/i18next/LocalUtil', () => ({
  __esModule: true,
  default: { t: (key: string) => key },
}));

const Icon = (() => null) as unknown as IconComponent;

const makeItems = (keys: string[]): MainNavItem[] =>
  keys.map((key) => ({
    key,
    icon: Icon,
    labelKey: `label.${key}`,
    action: { kind: 'navigate', path: `/${key}` },
  }));

const KEYS = ['a', 'b', 'c'];
const items = makeItems(KEYS);
const VISIBLE = 2;

const SUB_NAVS: Record<string, SubNavConfig> = {
  'b-nav': {
    key: 'b-nav',
    titleKey: 'label.b',
    rootPath: '/b',
    sections: [
      {
        items: [
          { key: 'x', labelKey: 'label.x', path: '/b/x' },
          { key: 'y', labelKey: 'label.y', path: '/b/y' },
        ],
      },
    ],
  },
};
const itemsWithSubNav = items.map((item) =>
  item.key === 'b' ? { ...item, subNav: 'b-nav' } : item
);

describe('getSidebarTreeData', () => {
  it('builds the default tree (visible items + a More node) with no customization', () => {
    const tree = getSidebarTreeData(items, null, VISIBLE);

    expect(tree.map((n) => n.key)).toEqual(['a', 'b', MORE_NAV_KEY]);

    const more = tree.find((n) => n.key === MORE_NAV_KEY);

    expect(more?.children?.map((c) => c.key)).toEqual(['c']);
    // More is never a leaf, so items can always be dropped back into it.
    expect(more?.isLeaf).toBe(false);
  });

  it('reflects stored order + the More group, and appends newly-added items', () => {
    const customization: NavigationItem[] = [
      { id: 'b', pageId: 'b', title: 'label.b', isHidden: false },
      {
        id: MORE_NAV_KEY,
        pageId: MORE_NAV_KEY,
        title: 'label.more',
        isHidden: false,
        children: [{ id: 'a', pageId: 'a', title: 'label.a', isHidden: false }],
      },
    ];

    const tree = getSidebarTreeData(items, customization, VISIBLE);

    expect(tree.map((n) => n.key)).toEqual(['b', MORE_NAV_KEY, 'c']);

    const more = tree.find((n) => n.key === MORE_NAV_KEY);

    expect(more?.children?.map((c) => c.key)).toEqual(['a']);
  });

  it('always guarantees a More node even when the stored list omits it', () => {
    const customization: NavigationItem[] = [
      { id: 'a', pageId: 'a', title: 'label.a', isHidden: false },
    ];

    const tree = getSidebarTreeData(items, customization, VISIBLE);

    expect(tree.some((n) => n.key === MORE_NAV_KEY)).toBe(true);
  });
});

describe('getSidebarHiddenKeys', () => {
  it('is empty when there is no customization', () => {
    expect(getSidebarHiddenKeys(items, null)).toEqual([]);
  });

  it('collects explicitly-hidden stored ids plus items missing from a non-empty list', () => {
    const customization: NavigationItem[] = [
      { id: 'a', pageId: 'a', title: 'label.a', isHidden: true },
      // 'b' and 'c' are missing entirely → treated as hidden
    ];

    expect(getSidebarHiddenKeys(items, customization).sort()).toEqual([
      'a',
      'b',
      'c',
    ]);
  });
});

describe('getSidebarNavigationItems', () => {
  it('serializes the tree back to NavigationItem[], keeping the i18n key as title', () => {
    const tree: SidebarTreeNode[] = [
      { key: 'a', title: 'A' },
      {
        key: MORE_NAV_KEY,
        title: 'More',
        isLeaf: false,
        children: [{ key: 'b', title: 'B' }],
      },
    ];

    const nav = getSidebarNavigationItems(items, tree, ['b'], {});

    expect(nav).toEqual([
      { id: 'a', pageId: 'a', title: 'label.a', isHidden: false },
      {
        id: MORE_NAV_KEY,
        pageId: MORE_NAV_KEY,
        title: 'label.more',
        isHidden: false,
        children: [{ id: 'b', pageId: 'b', title: 'label.b', isHidden: true }],
      },
    ]);
  });
});

const leaf = (key: string): SidebarTreeNode => ({ key, title: key });

const more = (children: SidebarTreeNode[]): SidebarTreeNode => ({
  key: MORE_NAV_KEY,
  title: 'More',
  isLeaf: false,
  children,
});

describe('sub-nav items', () => {
  it('lists a module sub-nav items as rows keyed by sub-nav and item key', () => {
    const rows = getSidebarSubNavRows(itemsWithSubNav, SUB_NAVS);

    expect(rows.get('b')?.map((n) => n.key)).toEqual(['b-nav.x', 'b-nav.y']);
    expect(rows.get('a')).toEqual([]);
  });

  it('leaves out a sub-item that has its own row in the tree', () => {
    const pinned = [{ key: 'b-nav.x', title: 'X' }];
    const underMore = [{ key: MORE_NAV_KEY, title: 'More', children: pinned }];

    [pinned, underMore].forEach((tree) =>
      expect(
        getSidebarSubNavRows(itemsWithSubNav, SUB_NAVS, tree)
          .get('b')
          ?.map(({ key }) => key)
      ).toEqual(['b-nav.y'])
    );
  });

  it('names the modules that have a hidden sub-item', () => {
    const rows = getSidebarSubNavRows(itemsWithSubNav, SUB_NAVS);

    expect(getModulesWithHiddenSubItems(rows, ['b-nav.y'])).toEqual(['b']);
    expect(getModulesWithHiddenSubItems(rows, ['a'])).toEqual([]);
  });

  it('stores sub-items as children of their module, also when the module sits under More', () => {
    const tree: SidebarTreeNode[] = [
      { key: 'a', title: 'A' },
      {
        key: MORE_NAV_KEY,
        title: 'More',
        isLeaf: false,
        children: [{ key: 'b', title: 'B' }],
      },
    ];

    const nav = getSidebarNavigationItems(
      itemsWithSubNav,
      tree,
      ['b-nav.y'],
      SUB_NAVS
    );

    expect(nav[0].children).toBeUndefined();
    expect(nav[1].children?.[0]).toEqual({
      id: 'b',
      pageId: 'b',
      title: 'label.b',
      isHidden: false,
      children: [
        { id: 'b-nav.x', pageId: 'b-nav.x', title: 'label.x', isHidden: false },
        { id: 'b-nav.y', pageId: 'b-nav.y', title: 'label.y', isHidden: true },
      ],
    });
  });

  it('reads stored sub-item hides back into the hidden keys', () => {
    const stored: NavigationItem[] = [
      {
        id: 'b',
        pageId: 'b',
        title: 'label.b',
        isHidden: false,
        children: [
          {
            id: 'b-nav.y',
            pageId: 'b-nav.y',
            title: 'label.y',
            isHidden: true,
          },
        ],
      },
      { id: 'a', pageId: 'a', title: 'label.a', isHidden: false },
      { id: 'c', pageId: 'c', title: 'label.c', isHidden: false },
    ];

    expect(getSidebarHiddenKeys(itemsWithSubNav, stored)).toEqual(['b-nav.y']);
  });
});

describe('isValidSidebarTree', () => {
  it('accepts top-level leaves and a More node holding leaf children', () => {
    expect(
      isValidSidebarTree([
        leaf('a'),
        { key: MORE_NAV_KEY, title: 'More', children: [leaf('b')] },
      ])
    ).toBe(true);
  });

  it('rejects a non-More node with children', () => {
    expect(
      isValidSidebarTree([{ key: 'a', title: 'A', children: [leaf('b')] }])
    ).toBe(false);
  });

  it('rejects a More node nested inside More', () => {
    expect(
      isValidSidebarTree([
        {
          key: MORE_NAV_KEY,
          title: 'More',
          children: [{ key: MORE_NAV_KEY, title: 'More' }],
        },
      ])
    ).toBe(false);
  });
});

describe('moveSidebarNode', () => {
  it('reorders two top-level items', () => {
    const tree = [leaf('a'), leaf('b'), more([])];
    const next = moveSidebarNode(tree, 'a', 'b', 'after');

    expect(next.map((n) => n.key)).toEqual(['b', 'a', MORE_NAV_KEY]);
  });

  it('nests a top-level item into the More node on an "on" drop', () => {
    const tree = [leaf('a'), leaf('b'), more([])];
    const next = moveSidebarNode(tree, 'a', MORE_NAV_KEY, 'on');

    expect(next.map((n) => n.key)).toEqual(['b', MORE_NAV_KEY]);
    expect(
      next.find((n) => n.key === MORE_NAV_KEY)?.children?.map((c) => c.key)
    ).toEqual(['a']);
  });

  it('moves an item out of More back to the top level', () => {
    const tree = [leaf('a'), more([leaf('b')])];
    const next = moveSidebarNode(tree, 'b', 'a', 'before');

    expect(next.map((n) => n.key)).toEqual(['b', 'a', MORE_NAV_KEY]);
    expect(next.find((n) => n.key === MORE_NAV_KEY)?.children).toEqual([]);
  });

  it('reverts a drop that would nest under a non-More node', () => {
    const tree = [leaf('a'), leaf('b'), more([])];

    expect(moveSidebarNode(tree, 'a', 'b', 'on')).toBe(tree);
  });

  it('reverts (without losing the item) an "on" drop onto a nested More child', () => {
    const tree = [leaf('a'), more([leaf('b')])];

    // Dropping 'a' "on" the nested leaf 'b' is invalid — the source must be
    // preserved, not silently detached.
    expect(moveSidebarNode(tree, 'a', 'b', 'on')).toBe(tree);
  });

  it('is a no-op when source and target are the same', () => {
    const tree = [leaf('a'), more([])];

    expect(moveSidebarNode(tree, 'a', 'a', 'before')).toBe(tree);
  });

  it('returns the original tree for an unknown source key', () => {
    const tree = [leaf('a'), more([])];

    expect(moveSidebarNode(tree, 'missing', 'a', 'before')).toBe(tree);
  });

  it('keeps the source when it is dropped beside a sub-nav row', () => {
    const tree = [leaf('a'), leaf('b'), more([])];

    expect(moveSidebarNode(tree, 'a', 'b-nav.x', 'after')).toBe(tree);
  });
});

describe('moveSidebarNodeToRoot', () => {
  it('appends a More child to the end of the top level', () => {
    const tree = [leaf('a'), more([leaf('b')])];
    const next = moveSidebarNodeToRoot(tree, 'b');

    expect(next.map((n) => n.key)).toEqual(['a', MORE_NAV_KEY, 'b']);
    expect(next.find((n) => n.key === MORE_NAV_KEY)?.children).toEqual([]);
  });

  it('returns the original tree for an unknown source key', () => {
    const tree = [leaf('a'), more([])];

    expect(moveSidebarNodeToRoot(tree, 'missing')).toBe(tree);
  });
});

describe('removeSidebarNode / appendSidebarNode', () => {
  const keysOf = (tree: SidebarTreeNode[]) => tree.map((node) => node.key);

  it('removes a top-level node and a node nested under More', () => {
    const tree = getSidebarTreeData(items, null, VISIBLE);

    expect(keysOf(removeSidebarNode(tree, 'a'))).toEqual(['b', MORE_NAV_KEY]);

    const more = removeSidebarNode(tree, 'c').find(
      (node) => node.key === MORE_NAV_KEY
    );

    expect(more?.children ?? []).toHaveLength(0);
  });

  it('appends a pinned item just ahead of More, or at the end without one', () => {
    const [pin] = makeItems(['b-nav.x']);
    const tree = getSidebarTreeData(items, null, VISIBLE);

    expect(keysOf(appendSidebarNode(tree, pin))).toEqual([
      'a',
      'b',
      'b-nav.x',
      MORE_NAV_KEY,
    ]);

    const withoutMore = tree.filter((node) => node.key !== MORE_NAV_KEY);

    expect(keysOf(appendSidebarNode(withoutMore, pin))).toEqual([
      'a',
      'b',
      'b-nav.x',
    ]);
  });
});

describe('getSidebarHiddenKeys unlisted items', () => {
  const customization: NavigationItem[] = [
    { id: 'a', pageId: 'a', title: 'label.a', isHidden: true },
  ];

  it('treats unlisted items as hidden by default and visible when asked', () => {
    expect(getSidebarHiddenKeys(items, customization)).toEqual(['a', 'b', 'c']);
    expect(
      getSidebarHiddenKeys(items, customization, { unlistedHidden: false })
    ).toEqual(['a']);
  });
});
