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
import {
  IconComponent,
  MainNavItem,
  MORE_NAV_KEY,
  MORE_NAV_LABEL_KEY,
  SubNavConfig,
} from '../../components/platform/ai-shell/Sidebar/navConfig';
import { getSubNavItemId } from '../../components/platform/ai-shell/Sidebar/sidebarCustomization';
import { NavigationItem } from '../../generated/system/ui/uiCustomization';
import i18n from '../../utils/i18next/LocalUtil';

/**
 * Editor tree node for the app-mode sidebar. A flat model: top-level items,
 * plus the single "More" node that may hold leaf children. `isLeaf` mirrors
 * the old rc-tree flag — kept so the "More" node stays a valid drop target
 * even when it has emptied out.
 */
export interface SidebarTreeNode {
  key: string;
  title: string;
  isLeaf?: boolean;
  navIcon?: IconComponent;
  /** When true the visibility toggle is disabled (item cannot be hidden). */
  disablePersonaHide?: boolean;
  children?: SidebarTreeNode[];
}

const itemsByKey = (items: MainNavItem[]): Map<string, MainNavItem> =>
  new Map(items.map((item) => [item.key, item]));

const labelKeyForKey = (map: Map<string, MainNavItem>, key: string): string =>
  key === MORE_NAV_KEY ? MORE_NAV_LABEL_KEY : map.get(key)?.labelKey ?? key;

// Titles are pre-translated: antd copies a string `title` into the DOM
// `title` attribute (node tooltip / drag ghost) regardless of `titleRender`,
// so a raw key here would surface as "label.home" on hover.
const toItemNode = (
  map: Map<string, MainNavItem>,
  key: string
): SidebarTreeNode => ({
  key,
  title: i18n.t(labelKeyForKey(map, key)) as string,
  navIcon: map.get(key)?.icon,
  disablePersonaHide: map.get(key)?.disablePersonaHide,
});

// The "More" node is a first-class, hideable, draggable node that owns the
// overflow items as `children`. It's always present in the editor (a persona
// hides it via its Switch rather than deleting it), so admins can always nest
// items back under it.
//
// `isLeaf: false` is required: rc-tree treats an empty `children` array as a
// leaf, and a leaf accepts no drop-inside. Without this, once every child is
// dragged out, More collapses into an un-nestable leaf and items can never be
// put back under it.
const toMoreNode = (
  map: Map<string, MainNavItem>,
  childKeys: string[]
): SidebarTreeNode => ({
  key: MORE_NAV_KEY,
  title: i18n.t(MORE_NAV_LABEL_KEY) as string,
  isLeaf: false,
  children: childKeys.map((key) => toItemNode(map, key)),
});

const collectStoredKeys = (items: NavigationItem[]): Set<string> => {
  const keys = new Set<string>();
  items.forEach((item) => {
    keys.add(item.id);
    item.children?.forEach((child) => keys.add(child.id));
  });

  return keys;
};

const buildDefaultTree = (
  items: MainNavItem[],
  visibleCount: number
): SidebarTreeNode[] => {
  const map = itemsByKey(items);
  const visible = items.slice(0, visibleCount);
  const overflow = items.slice(visibleCount);

  return [
    ...visible.map((item) => toItemNode(map, item.key)),
    toMoreNode(
      map,
      overflow.map((item) => item.key)
    ),
  ];
};

/**
 * Editor tree for the app-mode sidebar. Reflects the persisted structure:
 * top-level items in stored order, and a single "More" node holding the
 * overflow items as children. Items added to the product after the
 * customization was saved are appended at the top level (re-enable via their
 * Switch); stored ids that no longer exist are dropped. A "More" node is
 * always guaranteed so the overflow group can never become unreachable.
 */
export const getSidebarTreeData = (
  items: MainNavItem[],
  customization: NavigationItem[] | null | undefined,
  visibleCount: number
): SidebarTreeNode[] => {
  if (!customization?.length) {
    return buildDefaultTree(items, visibleCount);
  }

  const map = itemsByKey(items);
  const storedKeys = collectStoredKeys(customization);
  let hasMoreNode = false;

  const nodes = customization.reduce<SidebarTreeNode[]>((acc, navItem) => {
    if (navItem.id === MORE_NAV_KEY) {
      hasMoreNode = true;
      const childKeys = (navItem.children ?? [])
        .map((child) => child.id)
        .filter((id) => map.has(id));
      acc.push(toMoreNode(map, childKeys));
    } else if (map.has(navItem.id)) {
      acc.push(toItemNode(map, navItem.id));
    }

    return acc;
  }, []);

  // Nav items missing from the stored list (added to the product after the
  // customization was saved) are appended and start hidden (see
  // getSidebarHiddenKeys) so an admin can position/re-enable them.
  const missing = items
    .filter((item) => !storedKeys.has(item.key))
    .map((item) => toItemNode(map, item.key));

  const result = [...nodes, ...missing];

  return hasMoreNode ? result : [...result, toMoreNode(map, [])];
};

const collectHiddenIds = (items: NavigationItem[]): string[] =>
  items.flatMap((item) => [
    ...(item.isHidden ? [item.id] : []),
    ...collectHiddenIds(item.children ?? []),
  ]);

/**
 * Hidden keys for the editor's visibility switches: explicitly hidden stored
 * entries (at any depth, including the "More" node) plus base nav items
 * missing from a non-empty stored list.
 */
export const getSidebarHiddenKeys = (
  items: MainNavItem[],
  customization: NavigationItem[] | null | undefined,
  { unlistedHidden = true }: { unlistedHidden?: boolean } = {}
): string[] => {
  if (!customization?.length) {
    return [];
  }

  const storedKeys = collectStoredKeys(customization);
  // The live sidebar shows unlisted items, so an editor that must match it
  // (the visual customize mode) passes `unlistedHidden: false`.
  const missing = unlistedHidden
    ? items.filter((item) => !storedKeys.has(item.key)).map((item) => item.key)
    : [];

  return [...collectHiddenIds(customization), ...missing];
};

const subNavItemsFor = (
  item: MainNavItem | undefined,
  subNavs: Record<string, SubNavConfig>
) => {
  const config = item?.subNav ? subNavs[item.subNav] : undefined;

  return (config?.sections ?? [])
    .flatMap((section) => section.items)
    .map((subItem) => ({
      id: getSubNavItemId(config?.key ?? '', subItem.key),
      labelKey: subItem.labelKey,
      icon: subItem.icon,
    }));
};

/**
 * Visibility-only editor rows for each module's sub-nav items, keyed by module.
 * They are not part of the draggable tree: sub-items keep the order their
 * module defines. Built once per item list, not per rendered row. A sub-item
 * pinned in the tree has its own row there, whose switch covers both places;
 * a second row would repeat its key.
 */
export const getSidebarSubNavRows = (
  items: MainNavItem[],
  subNavs: Record<string, SubNavConfig>,
  treeData: SidebarTreeNode[] = []
): Map<string, SidebarTreeNode[]> => {
  const placedKeys = new Set(
    treeData
      .flatMap((node) => [node, ...(node.children ?? [])])
      .map(({ key }) => key)
  );

  return new Map(
    items.map((item) => [
      item.key,
      subNavItemsFor(item, subNavs)
        .filter((subItem) => !placedKeys.has(subItem.id))
        .map((subItem) => ({
          key: subItem.id,
          title: i18n.t(subItem.labelKey) as string,
          navIcon: subItem.icon,
        })),
    ])
  );
};

/**
 * Modules with a hidden sub-item, which the editor opens expanded so the hide
 * is visible without hunting for it.
 */
export const getModulesWithHiddenSubItems = (
  subNavRows: Map<string, SidebarTreeNode[]>,
  hiddenKeys: string[]
): string[] =>
  [...subNavRows].flatMap(([moduleKey, rows]) =>
    rows.some((row) => hiddenKeys.includes(row.key)) ? [moduleKey] : []
  );

/**
 * Serializes the editor tree back to the persisted NavigationItem list,
 * recursing into the "More" node's children. A module with a sub-nav stores
 * its sub-items as `children` so a persona can hide them one by one.
 * Persists the i18n key (not the localized text) as `title` so the document
 * stays locale-independent.
 */
export const getSidebarNavigationItems = (
  items: MainNavItem[],
  treeData: SidebarTreeNode[],
  hiddenKeys: string[],
  subNavs: Record<string, SubNavConfig>
): NavigationItem[] => {
  const map = itemsByKey(items);

  const serialize = (nodes: SidebarTreeNode[]): NavigationItem[] =>
    nodes.map((node) => {
      const key = node.key as string;
      const navItem: NavigationItem = {
        id: key,
        pageId: key,
        title: labelKeyForKey(map, key),
        isHidden: hiddenKeys.includes(key),
      };

      const subNavItems = subNavItemsFor(map.get(key), subNavs);

      if (node.children) {
        navItem.children = serialize(node.children);
      } else if (subNavItems.length) {
        navItem.children = subNavItems.map((subItem) => ({
          id: subItem.id,
          pageId: subItem.id,
          title: subItem.labelKey,
          isHidden: hiddenKeys.includes(subItem.id),
        }));
      }

      return navItem;
    });

  return serialize(treeData);
};

/**
 * Structural invariant for the editor tree: exactly the "More" node may hold
 * children, its children must be leaves, and "More" itself may not be nested.
 * A drag that would break this is rejected.
 */
export const isValidSidebarTree = (nodes: SidebarTreeNode[]): boolean =>
  nodes.every((node) => {
    if (node.key === MORE_NAV_KEY) {
      return (node.children ?? []).every(
        (child) => child.key !== MORE_NAV_KEY && isEmpty(child.children)
      );
    }

    return isEmpty(node.children);
  });

/** Drop position relative to the target, from the core Tree's onItemMove. */
export type SidebarDropPosition = 'before' | 'after' | 'on';

// Detach `sourceKey` from the tree (top level or the "More" node's children),
// returning the detached node and the remaining tree. Returns node `undefined`
// when the key is absent.
const detachNode = (
  nodes: SidebarTreeNode[],
  sourceKey: string
): { node?: SidebarTreeNode; rest: SidebarTreeNode[] } => {
  let detached: SidebarTreeNode | undefined;

  const rest = nodes.reduce<SidebarTreeNode[]>((acc, node) => {
    if (node.key === sourceKey) {
      detached = node;

      return acc;
    }

    if (node.children?.length) {
      const prunedChildren = node.children.filter((child) => {
        if (child.key === sourceKey) {
          detached = child;

          return false;
        }

        return true;
      });
      acc.push({ ...node, children: prunedChildren });
    } else {
      acc.push(node);
    }

    return acc;
  }, []);

  return { node: detached, rest };
};

// Insert `node` relative to `targetKey` (top level or inside the "More" node).
// `on` nests into the target; `before`/`after` place it beside the target.
const insertNode = (
  nodes: SidebarTreeNode[],
  node: SidebarTreeNode,
  targetKey: string,
  position: SidebarDropPosition
): SidebarTreeNode[] => {
  if (position === 'on') {
    return nodes.map((current) =>
      current.key === targetKey
        ? { ...current, children: [node, ...(current.children ?? [])] }
        : current
    );
  }

  const topIndex = nodes.findIndex((current) => current.key === targetKey);
  if (topIndex !== -1) {
    const next = [...nodes];
    next.splice(position === 'before' ? topIndex : topIndex + 1, 0, node);

    return next;
  }

  // Target is nested under the "More" node — insert beside it there.
  return nodes.map((current) => {
    const childIndex = (current.children ?? []).findIndex(
      (child) => child.key === targetKey
    );
    if (childIndex === -1) {
      return current;
    }
    const children = [...(current.children ?? [])];
    children.splice(
      position === 'before' ? childIndex : childIndex + 1,
      0,
      node
    );

    return { ...current, children };
  });
};

/**
 * Move `sourceKey` beside/into `targetKey` and return the new tree. Reverts to
 * the original tree when the move is a no-op or would violate
 * {@link isValidSidebarTree} (e.g. nesting under anything but "More").
 */
export const moveSidebarNode = (
  nodes: SidebarTreeNode[],
  sourceKey: string,
  targetKey: string,
  position: SidebarDropPosition
): SidebarTreeNode[] => {
  if (sourceKey === targetKey) {
    return nodes;
  }

  // Only the "More" node accepts a nested ("on") drop. Nesting onto any other
  // target — a top-level leaf, or a leaf already inside "More" — is invalid;
  // reject up front so the source is never detached-and-lost (insertNode's
  // "on" branch searches only the top level and would otherwise drop it).
  if (position === 'on' && targetKey !== MORE_NAV_KEY) {
    return nodes;
  }

  // Sub-nav rows are not tree nodes; a drop beside one has no place to land
  // and would otherwise detach the source and lose it.
  const treeKeys = nodes.flatMap((node) => [
    node.key,
    ...(node.children ?? []).map((child) => child.key),
  ]);
  if (!treeKeys.includes(targetKey)) {
    return nodes;
  }

  const { node, rest } = detachNode(nodes, sourceKey);
  if (!node) {
    return nodes;
  }

  const next = insertNode(rest, node, targetKey, position);

  return isValidSidebarTree(next) ? next : nodes;
};

/**
 * Move `sourceKey` to the end of the top level (used when a node is dropped on
 * the tree's empty root). Reverts if the result is structurally invalid.
 */
export const moveSidebarNodeToRoot = (
  nodes: SidebarTreeNode[],
  sourceKey: string
): SidebarTreeNode[] => {
  const { node, rest } = detachNode(nodes, sourceKey);
  if (!node) {
    return nodes;
  }

  const next = [...rest, node];

  return isValidSidebarTree(next) ? next : nodes;
};

/** Removes `key` from the tree, at the top level or under the "More" node. */
export const removeSidebarNode = (
  nodes: SidebarTreeNode[],
  key: string
): SidebarTreeNode[] => detachNode(nodes, key).rest;

/** Adds `item` at the end of the top level, just ahead of the "More" node. */
export const appendSidebarNode = (
  nodes: SidebarTreeNode[],
  item: MainNavItem
): SidebarTreeNode[] => {
  const node = toItemNode(itemsByKey([item]), item.key);
  const moreIndex = nodes.findIndex((current) => current.key === MORE_NAV_KEY);

  return moreIndex === -1
    ? [...nodes, node]
    : [...nodes.slice(0, moreIndex), node, ...nodes.slice(moreIndex)];
};
