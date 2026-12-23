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
import { NavigationItem } from '../../../../generated/system/ui/uiCustomization';
import {
  MainNavItem,
  MORE_NAV_KEY,
  MORE_NAV_LABEL_KEY,
  SubNavConfig,
} from './navConfig';

/**
 * A rendered top-level nav node: either a regular nav item, or the "More"
 * group whose `children` render behind the overflow popover. Order in the
 * array is the on-screen order — the More group sits wherever the persona
 * placed it (not forced to the end).
 */
export type MainNavNode =
  | { type: 'item'; item: MainNavItem }
  | { type: 'more'; children: MainNavItem[] };

/**
 * Canonical persisted shape for an untouched sidebar: the first
 * `visibleCount` items visible at the top level, the rest nested under a
 * visible `more` node. Used to seed the customize page and as the reset
 * target. `items` is the live module-derived nav list (already sorted by
 * `navOrder` and install-gated).
 */
export const getDefaultSidebarNavigation = (
  items: MainNavItem[],
  visibleCount: number
): NavigationItem[] => {
  const visible = items.slice(0, visibleCount);
  const overflow = items.slice(visibleCount);

  const toNavItem = (item: MainNavItem): NavigationItem => ({
    id: item.key,
    pageId: item.key,
    title: item.labelKey,
    isHidden: false,
  });

  return [
    ...visible.map(toNavItem),
    {
      id: MORE_NAV_KEY,
      pageId: MORE_NAV_KEY,
      title: MORE_NAV_LABEL_KEY,
      isHidden: false,
      children: overflow.map(toNavItem),
    },
  ];
};

const buildDefaultNodes = (
  items: MainNavItem[],
  visibleCount: number
): MainNavNode[] => {
  const visible = items.slice(0, visibleCount);
  const overflow = items.slice(visibleCount);

  return [
    ...visible.map((item): MainNavNode => ({ type: 'item', item })),
    { type: 'more', children: overflow },
  ];
};

const resolveChildren = (
  navChildren: NavigationItem[] | undefined,
  itemsByKey: Map<string, MainNavItem>
): MainNavItem[] =>
  (navChildren ?? [])
    .map((child) => ({ child, item: itemsByKey.get(child.id) }))
    .filter(
      (pair): pair is { child: NavigationItem; item: MainNavItem } =>
        pair.item !== undefined
    )
    .filter(({ child }) => !child.isHidden)
    .map(({ item }) => item);

/**
 * Every id referenced by a stored customization — top-level entries and the
 * "More" node's children alike. Used to tell a genuinely NEW module (never
 * customized → append it so it isn't lost) apart from one the persona
 * deliberately hid (in the stored list, `isHidden` → must stay hidden, not
 * reappear appended).
 */
const collectStoredKeys = (customization: NavigationItem[]): Set<string> => {
  const keys = new Set<string>();
  customization.forEach((navItem) => {
    keys.add(navItem.id);
    navItem.children?.forEach((child) => keys.add(child.id));
  });

  return keys;
};

/**
 * Applies a persona's stored customization (order + visibility + the
 * top-level/More split) to the live nav items, producing the ordered render
 * nodes.
 *
 * - Empty/absent customization → default split (top `visibleCount` visible,
 *   rest under More).
 * - A hidden top-level item is dropped; a hidden `more` node drops the whole
 *   overflow group; a hidden child is dropped.
 * - Stored ids that no longer exist in `items` (e.g. a module the current
 *   build/install no longer provides) are dropped.
 * - Items present in `items` but absent from the stored list (e.g. a newly
 *   added module) are appended at the top level so they never silently
 *   disappear from a persona that was customized before they existed.
 */
export const applySidebarCustomization = (
  items: MainNavItem[],
  customization: NavigationItem[] | null | undefined,
  visibleCount: number
): MainNavNode[] => {
  if (!customization || isEmpty(customization)) {
    return buildDefaultNodes(items, visibleCount);
  }

  const itemsByKey = new Map(items.map((item) => [item.key, item]));

  const nodes = customization.reduce<MainNavNode[]>((acc, navItem) => {
    if (navItem.id === MORE_NAV_KEY) {
      if (!navItem.isHidden) {
        acc.push({
          type: 'more',
          children: resolveChildren(navItem.children, itemsByKey),
        });
      }

      return acc;
    }

    const item = itemsByKey.get(navItem.id);
    if (item && !navItem.isHidden) {
      acc.push({ type: 'item', item });
    }

    return acc;
  }, []);

  // Append only modules the stored list never mentioned (added to the product
  // after this persona was customized). Items the persona explicitly hid are
  // in `storedKeys`, so they stay hidden instead of reappearing here.
  const storedKeys = collectStoredKeys(customization);
  const appended = items
    .filter((item) => !storedKeys.has(item.key))
    .map((item): MainNavNode => ({ type: 'item', item }));

  return [...nodes, ...appended];
};

/**
 * Stored id of a sub-nav item. Sub-item keys are only unique within their
 * sub-nav (several modules have a `glossary` or `overview` entry), so the id
 * carries the sub-nav key too.
 * ADR:2026-12-09-persona-sub-menu-hides-are-stored-as-module-children
 */
export const getSubNavItemId = (subNavKey: string, itemKey: string): string =>
  `${subNavKey}.${itemKey}`;

/**
 * Ids of the sub-nav items a persona hid. They are stored as `children` of
 * their module's top-level entry, which may itself sit under "More".
 */
export const getHiddenSubNavItemIds = (
  customization: NavigationItem[] | null | undefined
): Set<string> => {
  const hidden = new Set<string>();
  const visit = (navItems: NavigationItem[], isSubNav: boolean) =>
    navItems.forEach((navItem) => {
      if (isSubNav && navItem.isHidden) {
        hidden.add(navItem.id);
      }
      visit(navItem.children ?? [], navItem.id !== MORE_NAV_KEY);
    });
  visit(customization ?? [], false);

  return hidden;
};

/**
 * Drops the sub-nav items a persona hid, and any section left without items so
 * no header shows over an empty list.
 */
export const filterSubNavConfig = (
  config: SubNavConfig,
  hiddenIds: Set<string>
): SubNavConfig => ({
  ...config,
  sections: config.sections
    .map((section) => ({
      ...section,
      items: section.items.filter(
        (item) => !hiddenIds.has(getSubNavItemId(config.key, item.key))
      ),
    }))
    .filter((section) => section.items.length > 0),
});

const pathsOf = (config: SubNavConfig) =>
  config.sections.flatMap((section) =>
    section.items.flatMap((subItem) => (subItem.path ? [subItem.path] : []))
  );

const withVisibleSubNav = (
  item: MainNavItem,
  subNavs: Record<string, SubNavConfig>,
  hiddenIds: Set<string>
): MainNavItem[] => {
  const subNav = item.subNav ? subNavs[item.subNav] : undefined;
  if (!subNav) {
    return [item];
  }

  const allPaths = pathsOf(subNav);
  const visiblePaths = pathsOf(filterSubNavConfig(subNav, hiddenIds));
  if (allPaths.length && !visiblePaths.length) {
    return [];
  }

  const defaultPath = item.action.path;
  const isDefaultHidden =
    allPaths.includes(defaultPath) && !visiblePaths.includes(defaultPath);

  return [
    isDefaultHidden
      ? { ...item, action: { kind: 'navigate', path: visiblePaths[0] } }
      : item,
  ];
};

/**
 * Applies the persona's sub-menu hides to the main nav: a module whose every
 * sub-item is hidden is dropped, and a module whose default sub-item
 * (Governance → Glossary) is hidden opens its first visible one instead, so the
 * main nav never lands on a page the sub-menu no longer lists
 * (ADR:2026-12-09-persona-sub-menu-hides-are-stored-as-module-children).
 */
export const applySubNavVisibility = (
  nodes: MainNavNode[],
  subNavs: Record<string, SubNavConfig>,
  hiddenIds: Set<string>
): MainNavNode[] =>
  nodes.flatMap((node): MainNavNode[] =>
    node.type === 'item'
      ? withVisibleSubNav(node.item, subNavs, hiddenIds).map((item) => ({
          type: 'item',
          item,
        }))
      : [
          {
            ...node,
            children: node.children.flatMap((item) =>
              withVisibleSubNav(item, subNavs, hiddenIds)
            ),
          },
        ]
  );

/**
 * Sub-nav items a persona can pin to the top level of the sidebar, as nav
 * items keyed by their stored sub-nav id. Intent-only items have no page to
 * open, and permission-gated ones would need a check the main nav does not
 * run, so neither is offered.
 * ADR:2026-12-23-personas-pin-sub-menu-items-to-the-top-level
 */
export const getPinnableSubNavItems = (
  subNavs: Record<string, SubNavConfig>
): MainNavItem[] =>
  Object.values(subNavs).flatMap((config) =>
    config.sections
      .flatMap((section) => section.items)
      .flatMap((subItem): MainNavItem[] =>
        subItem.path && subItem.icon && !subItem.requiredPermission
          ? [
              {
                key: getSubNavItemId(config.key, subItem.key),
                icon: subItem.icon,
                activeIcon: subItem.activeIcon,
                labelKey: subItem.labelKey,
                action: { kind: 'navigate', path: subItem.path },
                activePaths: [subItem.path, ...(subItem.activePaths ?? [])],
              },
            ]
          : []
      )
  );

/**
 * Ids a customization places in the nav itself: top-level entries and the
 * "More" node's children. A module's own children are its sub-menu hides,
 * not placements, so they are skipped.
 */
const collectPlacedIds = (
  customization: NavigationItem[] | null | undefined
): Set<string> =>
  new Set(
    (customization ?? []).flatMap((navItem) =>
      navItem.id === MORE_NAV_KEY
        ? (navItem.children ?? []).map((child) => child.id)
        : [navItem.id]
    )
  );

/**
 * `items` plus the sub-nav items the persona pinned. Pinned items are only
 * ever looked up from the stored list, never appended like a new module, so
 * unpinning is removing the entry.
 */
export const withPinnedSubNavItems = (
  items: MainNavItem[],
  subNavs: Record<string, SubNavConfig>,
  customization: NavigationItem[] | null | undefined
): MainNavItem[] => {
  const placedIds = collectPlacedIds(customization);
  const pinned = getPinnableSubNavItems(subNavs).filter((item) =>
    placedIds.has(item.key)
  );

  return pinned.length ? [...items, ...pinned] : items;
};

const matchesPath = (path: string, pathname: string) =>
  pathname === path || pathname.startsWith(`${path}/`);

const longestMatch = (paths: string[], pathname: string): number =>
  Math.max(
    -1,
    ...paths
      .filter((path) => matchesPath(path, pathname))
      .map((path) => path.length)
  );

/**
 * The visible nav item to mark active. A pinned sub-nav item matching the
 * path wins (most specific path first); then the module that owns the route,
 * when the persona shows it; otherwise a visible item whose own path matches,
 * so Home stays active on a persona's landing page even when the module that
 * owns that page is hidden.
 */
export const resolveActiveNavKey = (
  nodes: MainNavNode[],
  moduleKey: string | undefined,
  pathname: string
): string | undefined => {
  const visible = nodes.flatMap((node) =>
    node.type === 'item' ? [node.item] : node.children
  );

  const pinned = visible
    .map((item) => ({
      item,
      length: longestMatch(item.activePaths ?? [], pathname),
    }))
    .filter(({ length }) => length > -1)
    .sort((a, b) => b.length - a.length)[0];

  if (pinned) {
    return pinned.item.key;
  }

  if (visible.some((item) => item.key === moduleKey)) {
    return moduleKey;
  }

  return (
    visible.find((item) => matchesPath(item.action.path, pathname))?.key ??
    moduleKey
  );
};

/**
 * True when the persona hid a module but pinned some of its sub-nav items: the
 * pins are that persona's way into the section, so its sub-panel stays closed
 * instead of reopening the menu the persona flattened away.
 */
export const isSubNavReplacedByPins = (
  nodes: MainNavNode[],
  moduleId: string,
  subNav: SubNavConfig
): boolean => {
  const visibleKeys = new Set(
    nodes.flatMap((node) =>
      node.type === 'item'
        ? [node.item.key]
        : node.children.map((item) => item.key)
    )
  );
  const pinPrefix = getSubNavItemId(subNav.key, '');

  return (
    !visibleKeys.has(moduleId) &&
    [...visibleKeys].some((key) => key.startsWith(pinPrefix))
  );
};
