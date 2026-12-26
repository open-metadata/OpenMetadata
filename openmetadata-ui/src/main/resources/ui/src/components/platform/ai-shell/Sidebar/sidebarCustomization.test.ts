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
import { NavigationItem } from '../../../../generated/system/ui/uiCustomization';
import {
  IconComponent,
  MainNavItem,
  MORE_NAV_KEY,
  SubNavConfig,
} from './navConfig';
import {
  applySidebarCustomization,
  applySubNavVisibility,
  filterSubNavConfig,
  getDefaultSidebarNavigation,
  getHiddenSubNavItemIds,
  getPinnableSubNavItems,
  isSubNavReplacedByPins,
  MainNavNode,
  resolveActiveNavKey,
  withPinnedSubNavItems,
} from './sidebarCustomization';

const Icon = (() => null) as unknown as IconComponent;

const makeItems = (keys: string[]): MainNavItem[] =>
  keys.map((key) => ({
    key,
    icon: Icon,
    labelKey: `label.${key}`,
    action: { kind: 'navigate', path: `/${key}` },
  }));

const KEYS = ['a', 'b', 'c', 'd', 'e', 'f', 'g', 'h', 'i', 'j', 'k', 'l'];
const items = makeItems(KEYS);
const VISIBLE = 10;

const itemKeys = (nodes: MainNavNode[]): string[] =>
  nodes.flatMap((node) => (node.type === 'item' ? [node.item.key] : ['more']));

const moreChildren = (nodes: MainNavNode[]): string[] => {
  const more = nodes.find((n) => n.type === 'more');

  return more && more.type === 'more' ? more.children.map((c) => c.key) : [];
};

describe('getDefaultSidebarNavigation', () => {
  it('puts the first `visibleCount` items at top level and the rest under More', () => {
    const nav = getDefaultSidebarNavigation(items, VISIBLE);

    // 10 top-level items + a More node
    expect(nav).toHaveLength(VISIBLE + 1);
    expect(nav[VISIBLE].id).toBe(MORE_NAV_KEY);
    expect(nav[VISIBLE].children?.map((c) => c.id)).toEqual(['k', 'l']);
    expect(nav.every((n) => n.isHidden === false)).toBe(true);
  });
});

describe('applySidebarCustomization', () => {
  it('returns the default split when customization is empty/absent', () => {
    const nodes = applySidebarCustomization(items, null, VISIBLE);

    expect(itemKeys(nodes)).toEqual([
      'a',
      'b',
      'c',
      'd',
      'e',
      'f',
      'g',
      'h',
      'i',
      'j',
      'more',
    ]);
    expect(moreChildren(nodes)).toEqual(['k', 'l']);
  });

  it('applies stored order, visibility and the More split', () => {
    const customization: NavigationItem[] = [
      { id: 'c', pageId: 'c', title: 'label.c', isHidden: false },
      { id: 'a', pageId: 'a', title: 'label.a', isHidden: true },
      {
        id: MORE_NAV_KEY,
        pageId: MORE_NAV_KEY,
        title: 'label.more',
        isHidden: false,
        children: [
          { id: 'b', pageId: 'b', title: 'label.b', isHidden: false },
          { id: 'd', pageId: 'd', title: 'label.d', isHidden: true },
        ],
      },
    ];

    const nodes = applySidebarCustomization(items, customization, VISIBLE);

    // 'a' is hidden (dropped); 'c' visible; More holds only the visible child 'b'
    // ('d' hidden → dropped). Remaining items not in the stored list are
    // appended at the top level in their original order.
    expect(itemKeys(nodes).slice(0, 2)).toEqual(['c', 'more']);
    expect(moreChildren(nodes)).toEqual(['b']);
  });

  it('drops stored ids that no longer exist and appends newly-added items', () => {
    const customization: NavigationItem[] = [
      { id: 'gone', pageId: 'gone', title: 'x', isHidden: false },
      { id: 'a', pageId: 'a', title: 'label.a', isHidden: false },
    ];

    const nodes = applySidebarCustomization(items, customization, VISIBLE);

    // 'gone' is not a real item → dropped. 'a' kept. Every other real item is
    // appended so nothing silently disappears.
    const keys = itemKeys(nodes).filter((k) => k !== 'more');

    expect(keys).toContain('a');
    expect(keys).not.toContain('gone');
    expect(keys).toEqual(expect.arrayContaining(KEYS));
  });

  it('drops the whole overflow group when the More node is hidden', () => {
    const customization: NavigationItem[] = [
      { id: 'a', pageId: 'a', title: 'label.a', isHidden: false },
      {
        id: MORE_NAV_KEY,
        pageId: MORE_NAV_KEY,
        title: 'label.more',
        isHidden: true,
        children: [{ id: 'b', pageId: 'b', title: 'label.b', isHidden: false }],
      },
    ];

    const nodes = applySidebarCustomization(items, customization, VISIBLE);

    expect(nodes.some((n) => n.type === 'more')).toBe(false);
  });
});

const navItem = (
  id: string,
  isHidden = false,
  children?: NavigationItem[]
): NavigationItem => ({ id, pageId: id, title: id, isHidden, children });

describe('getHiddenSubNavItemIds', () => {
  it('collects hidden sub-items of top-level modules and of modules under More', () => {
    const hidden = getHiddenSubNavItemIds([
      navItem('govern', false, [
        navItem('govern.glossary'),
        navItem('govern.workflows', true),
      ]),
      navItem(MORE_NAV_KEY, false, [
        navItem('a', true),
        navItem('obs', false, [navItem('obs.alerts', true)]),
      ]),
    ]);

    // A hidden module under More is a module hide, not a sub-item hide.
    expect([...hidden]).toEqual(['govern.workflows', 'obs.alerts']);
  });

  it('is empty without a customization', () => {
    expect(getHiddenSubNavItemIds(null).size).toBe(0);
  });
});

describe('filterSubNavConfig', () => {
  const config: SubNavConfig = {
    key: 'govern',
    titleKey: 'label.governance',
    rootPath: '/glossary',
    sections: [
      {
        items: [
          { key: 'glossary', labelKey: 'label.glossary', path: '/glossary' },
          { key: 'tags', labelKey: 'label.tags', path: '/tags' },
          {
            key: 'workflows',
            labelKey: 'label.workflow-plural',
            path: '/workflows',
          },
        ],
      },
    ],
  };
  const keysOf = (filtered: SubNavConfig) =>
    filtered.sections.flatMap((section) => section.items.map((i) => i.key));

  it('keeps every item when the persona hid none', () => {
    expect(keysOf(filterSubNavConfig(config, new Set()))).toEqual([
      'glossary',
      'tags',
      'workflows',
    ]);
  });

  it('drops a section the persona emptied', () => {
    const sectioned: SubNavConfig = {
      ...config,
      sections: [
        { headerKey: 'label.glossary', items: [config.sections[0].items[0]] },
        { headerKey: 'label.tags', items: [config.sections[0].items[1]] },
      ],
    };

    expect(
      filterSubNavConfig(sectioned, new Set(['govern.glossary'])).sections.map(
        (section) => section.headerKey
      )
    ).toEqual(['label.tags']);
  });

  it('drops items the persona hid', () => {
    expect(
      keysOf(filterSubNavConfig(config, new Set(['govern.tags'])))
    ).toEqual(['glossary', 'workflows']);
  });
});

describe('applySubNavVisibility', () => {
  const govern: MainNavItem = {
    key: 'govern',
    icon: Icon,
    labelKey: 'label.governance',
    action: { kind: 'navigate', path: '/glossary' },
    subNav: 'govern',
  };
  const subNavs: Record<string, SubNavConfig> = {
    govern: {
      key: 'govern',
      titleKey: 'label.governance',
      rootPath: '/glossary',
      sections: [
        {
          items: [
            { key: 'glossary', labelKey: 'label.glossary', path: '/glossary' },
            { key: 'tags', labelKey: 'label.tags', path: '/tags' },
          ],
        },
      ],
    },
  };
  const entryPaths = (nodes: MainNavNode[]) =>
    nodes.flatMap((node) =>
      node.type === 'item'
        ? [node.item.action.path]
        : node.children.map((child) => child.action.path)
    );

  it('opens the first visible sub-item when the default one is hidden', () => {
    const nodes: MainNavNode[] = [
      { type: 'item', item: govern },
      { type: 'more', children: [govern] },
    ];

    expect(
      entryPaths(
        applySubNavVisibility(nodes, subNavs, new Set(['govern.glossary']))
      )
    ).toEqual(['/tags', '/tags']);
  });

  it('keeps the default entry when it is visible', () => {
    const nodes: MainNavNode[] = [{ type: 'item', item: govern }];

    expect(
      entryPaths(applySubNavVisibility(nodes, subNavs, new Set()))
    ).toEqual(['/glossary']);
  });

  it('drops a module whose every sub-item is hidden, at the top level and under More', () => {
    const nodes: MainNavNode[] = [
      { type: 'item', item: govern },
      { type: 'more', children: [govern] },
    ];

    expect(
      applySubNavVisibility(
        nodes,
        subNavs,
        new Set(['govern.glossary', 'govern.tags'])
      )
    ).toEqual([{ type: 'more', children: [] }]);
  });
});

describe('pinned sub-nav items', () => {
  const marketplace: SubNavConfig = {
    key: 'marketplace',
    titleKey: 'label.data-marketplace',
    rootPath: '/data-marketplace',
    sections: [
      {
        items: [
          {
            key: 'domains',
            labelKey: 'label.domain-plural',
            path: '/domain',
            icon: Icon,
          },
          {
            key: 'data-products',
            labelKey: 'label.data-product-plural',
            path: '/dataProduct',
            icon: Icon,
          },
          { key: 'no-icon', labelKey: 'label.x', path: '/x' },
          {
            key: 'admin-only',
            labelKey: 'label.y',
            path: '/y',
            icon: Icon,
            requiredPermission: { resource: 'all', operation: 'All' },
          },
        ],
      },
    ],
  } as SubNavConfig;
  const subNavs = { marketplace };
  const base = makeItems(['home', 'marketplace']);

  const stored = (ids: string[], hidden: string[] = []): NavigationItem[] =>
    ids.map((id) => ({
      id,
      pageId: id,
      title: id,
      isHidden: hidden.includes(id),
    }));

  it('only offers items with a path and icon that need no permission', () => {
    expect(getPinnableSubNavItems(subNavs).map((item) => item.key)).toEqual([
      'marketplace.domains',
      'marketplace.data-products',
    ]);
  });

  it('adds only the pinned items the persona placed, never auto-appending the rest', () => {
    const navItems = withPinnedSubNavItems(
      base,
      subNavs,
      stored(['home', 'marketplace.domains', 'marketplace'])
    );

    expect(navItems.map((item) => item.key)).toEqual([
      'home',
      'marketplace',
      'marketplace.domains',
    ]);
    expect(withPinnedSubNavItems(base, subNavs, null)).toBe(base);
  });

  it('renders pins at the top level and drops unknown ids', () => {
    const customization = stored([
      'home',
      'marketplace.domains',
      'marketplace.data-access-requests',
      'marketplace',
    ]);
    const nodes = applySidebarCustomization(
      withPinnedSubNavItems(base, subNavs, customization),
      customization,
      VISIBLE
    );

    expect(itemKeys(nodes)).toEqual([
      'home',
      'marketplace.domains',
      'marketplace',
    ]);
  });

  it('marks the most specific pinned item active, then the module, then a matching item', () => {
    const customization = stored(
      ['home', 'marketplace.domains', 'marketplace'],
      ['marketplace']
    );
    const nodes = applySidebarCustomization(
      withPinnedSubNavItems(base, subNavs, customization),
      customization,
      VISIBLE
    );

    expect(resolveActiveNavKey(nodes, 'marketplace', '/domain/finance')).toBe(
      'marketplace.domains'
    );
    expect(resolveActiveNavKey(nodes, 'home', '/my-data')).toBe('home');
    expect(resolveActiveNavKey(nodes, 'marketplace', '/home')).toBe('home');
    expect(resolveActiveNavKey(nodes, 'marketplace', '/elsewhere')).toBe(
      'marketplace'
    );
  });

  it('keeps the sub-panel closed only when the module is hidden and replaced by pins', () => {
    const pinnedOnly = stored(
      ['home', 'marketplace.domains', 'marketplace'],
      ['marketplace']
    );
    const build = (customization: NavigationItem[]) =>
      applySidebarCustomization(
        withPinnedSubNavItems(base, subNavs, customization),
        customization,
        VISIBLE
      );

    expect(
      isSubNavReplacedByPins(build(pinnedOnly), 'marketplace', marketplace)
    ).toBe(true);
    expect(
      isSubNavReplacedByPins(
        build(stored(['home', 'marketplace.domains', 'marketplace'])),
        'marketplace',
        marketplace
      )
    ).toBe(false);
    expect(
      isSubNavReplacedByPins(
        build(stored(['home', 'marketplace'], ['marketplace'])),
        'marketplace',
        marketplace
      )
    ).toBe(false);
  });
});
