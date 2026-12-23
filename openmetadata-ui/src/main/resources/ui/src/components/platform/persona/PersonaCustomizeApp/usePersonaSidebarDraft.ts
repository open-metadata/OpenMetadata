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

import { isEqual, partition, sortBy } from 'lodash';
import { useMemo } from 'react';
import { NavigationItem } from '../../../../generated/system/ui/uiCustomization';
import { usePersonaCustomizeStore } from '../../../../hooks/platform/usePersonaCustomizeStore';
import {
  appendSidebarNode,
  getSidebarHiddenKeys,
  getSidebarNavigationItems,
  getSidebarTreeData,
  moveSidebarNode,
  moveSidebarNodeToRoot,
  removeSidebarNode,
  SidebarDropPosition,
  SidebarTreeNode,
} from '../../../../pages/CustomizeAppModeSidebarPage/CustomizeAppModeSidebarPage.utils';
import { APP_MODE_SIDEBAR_VISIBLE_ITEM_COUNT } from '../../ai-shell/Sidebar/appModeSidebar.constants';
import { withPinnedSubNavItems } from '../../ai-shell/Sidebar/sidebarCustomization';
import {
  getSidebarNavigation,
  withSidebarNavigation,
} from './personaCustomizeApp.utils';
import { usePersonaAppNav } from './usePersonaAppNav';

// Members never see where a hidden item sits, so its place is not a change.
const toComparableNavigation = (navigation: NavigationItem[]) => {
  const [hidden, shown] = partition(navigation, 'isHidden');

  return { shown, hidden: sortBy(hidden, 'id') };
};

/** The draft sidebar as an editable tree. It keeps no state of its own. */
export const usePersonaSidebarDraft = () => {
  const { items, moduleItems, pinnableItems, subNavs, navigation } =
    usePersonaAppNav();
  const savedDocument = usePersonaCustomizeStore(
    (store) => store.savedDocument
  );
  const updateDraft = usePersonaCustomizeStore((store) => store.updateDraft);

  const toEditor = (stored: NavigationItem[] | null) => {
    const placedItems = withPinnedSubNavItems(moduleItems, subNavs, stored);

    return {
      tree: getSidebarTreeData(
        placedItems,
        stored,
        APP_MODE_SIDEBAR_VISIBLE_ITEM_COUNT
      ),
      hiddenKeys: getSidebarHiddenKeys(placedItems, stored, {
        unlistedHidden: false,
      }),
    };
  };
  const { tree, hiddenKeys } = useMemo(
    () => toEditor(navigation),
    // eslint-disable-next-line react-hooks/exhaustive-deps -- toEditor only closes over these
    [navigation, moduleItems, subNavs]
  );

  const commit = (nextTree: SidebarTreeNode[], nextHidden: string[]) => {
    const saved = getSidebarNavigation(savedDocument);
    const savedEditor = toEditor(saved);
    const next = getSidebarNavigationItems(
      items,
      nextTree,
      nextHidden,
      subNavs
    );
    // Saving writes a fuller list than some documents hold, so a sidebar put
    // back as it was must also restore the stored value to count as unchanged.
    const isAsSaved = isEqual(
      toComparableNavigation(next),
      toComparableNavigation(
        getSidebarNavigationItems(
          items,
          savedEditor.tree,
          savedEditor.hiddenKeys,
          subNavs
        )
      )
    );
    updateDraft((draft) =>
      withSidebarNavigation(draft, isAsSaved ? saved : next)
    );
  };

  const isHidden = ({ key }: SidebarTreeNode) => hiddenKeys.includes(key);
  const visibleTree = tree
    .filter((node) => !isHidden(node))
    .map((node) =>
      node.children
        ? {
            ...node,
            children: node.children.filter((child) => !isHidden(child)),
          }
        : node
    )
    // An empty "More" group is not drawn for members either.
    .filter((node) => !node.children || node.children.length > 0);
  const shownKeys = new Set(
    visibleTree.flatMap((node) =>
      node.children ? node.children.map(({ key }) => key) : [node.key]
    )
  );

  const setShown = (key: string, isShown: boolean) => {
    const item = items.find((candidate) => candidate.key === key);
    if (!item) {
      return;
    }
    const isPin = pinnableItems.some((candidate) => candidate.key === key);
    const treeWithoutItem = removeSidebarNode(tree, key);
    if (isShown) {
      commit(
        appendSidebarNode(treeWithoutItem, item),
        hiddenKeys.filter((hiddenKey) => hiddenKey !== key)
      );
    } else if (isPin) {
      commit(treeWithoutItem, hiddenKeys);
    } else {
      commit(tree, [...hiddenKeys, key]);
    }
  };

  return {
    visibleTree,
    shownKeys,
    moduleItems,
    pinnableItems,
    setShown,
    move: (source: string, target: string, position: SidebarDropPosition) =>
      commit(moveSidebarNode(tree, source, target, position), hiddenKeys),
    moveToEnd: (source: string) =>
      commit(moveSidebarNodeToRoot(tree, source), hiddenKeys),
  };
};
