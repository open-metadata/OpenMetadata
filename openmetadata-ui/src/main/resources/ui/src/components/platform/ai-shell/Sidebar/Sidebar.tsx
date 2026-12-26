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

import classNames from 'classnames';
import { useCallback, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { useLocation, useNavigate } from 'react-router-dom';
import { usePermissionProvider } from '../../../../context/PermissionProvider/PermissionProvider';
import { Intent, SubNavConfig, SubNavItem } from '../AppModule.types';
import { useAllAppModules } from '../sharedAppModules';
import { useActiveModuleStore } from '../state/useActiveModule';
import { emitIntent } from '../useIntent';
import ContextCenterSubNavSections from './ContextCenterSubNavSections';
import MainPanel from './MainPanel';
import {
  buildMainNavItems,
  buildSubNavs,
  resolveActiveSubNavKey,
  resolveSubNavHref,
} from './navConfig';
import Rail, { RailItem } from './Rail';
import './sidebar.less';
import {
  applySubNavVisibility,
  filterSubNavConfig,
  isSubNavReplacedByPins,
} from './sidebarCustomization';
import SubPanel from './SubPanel';
import SubRail from './SubRail';
import { useContextCenterBadges } from './useContextCenterBadges';
import { useCustomizedMainNav } from './useCustomizedMainNav';
import { useMainCollapse, useSubCollapse } from './useSidebarState';

// Sub-nav config key for the Context Center module — its sub-panel carries
// the dynamic Quick Actions / Recently Viewed / Bookmarks sections below the
// static nav items.
const CONTEXT_CENTER_SUBNAV_KEY = 'context-center';

const Sidebar = () => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { pathname, search, state } = useLocation();
  const modules = useAllAppModules();

  const mainNavItems = useMemo(() => buildMainNavItems(modules), [modules]);

  // Apply the selected persona's sidebar customization (order + visibility +
  // top-level/More split) to the module-derived nav items.
  const subNavs = useMemo(() => buildSubNavs(modules), [modules]);
  const { nodes: customizedNodes, hiddenSubNavIds } = useCustomizedMainNav(
    mainNavItems,
    subNavs
  );
  const mainNavNodes = useMemo(
    () => applySubNavVisibility(customizedNodes, subNavs, hiddenSubNavIds),
    [customizedNodes, subNavs, hiddenSubNavIds]
  );

  // Derive the sub-nav from the STICKY active module (kept in sync with the URL
  // by `useSyncActiveModule`), not the raw pathname: module-less shared pages
  // (e.g. `/table/<fqn>`) retain the last module so the sub-nav stays open
  // mid-flow instead of collapsing.
  const activeModuleId = useActiveModuleStore((s) => s.activeModule);

  const activeSubNav: SubNavConfig | null = useMemo(() => {
    const activeModule = activeModuleId
      ? modules.find((m) => m.id === activeModuleId)
      : undefined;

    return activeModule?.subNav &&
      !isSubNavReplacedByPins(
        mainNavNodes,
        activeModule.id,
        activeModule.subNav
      )
      ? filterSubNavConfig(activeModule.subNav, hiddenSubNavIds)
      : null;
  }, [activeModuleId, modules, hiddenSubNavIds, mainNavNodes]);

  const inSubMode = activeSubNav !== null;

  // Main nav collapse. Top level: the user's collapse is saved. Inside a
  // sub-context: always the icon rail; an expand there is transient, re-railing
  // when the active sub-context (`activeModuleId`) changes or on reload.
  const [collapsed, toggleCollapsed, setCollapsed] = useMainCollapse(
    inSubMode,
    activeModuleId
  );

  // Submenu: always opens expanded; a collapse is transient. See `useSubCollapse`.
  const [subCollapsed, setSubCollapsed, toggleSubCollapsed] =
    useSubCollapse(activeModuleId);

  const isContextCenter = activeSubNav?.key === CONTEXT_CENTER_SUBNAV_KEY;

  // Live sub-nav counts for the Context Center items (Articles / Documents /
  // Memories / Archive). Gated on the active sub-nav so other routes don't pay
  // for the count queries. Consumed by `SubPanel` via its `badges` prop, keyed
  // by sub-nav item key.
  const contextCenterBadges = useContextCenterBadges(isContextCenter);

  const { permissions } = usePermissionProvider();

  const handleUploadFile = useCallback(() => emitIntent(Intent.UploadFile), []);
  const handleCreateArticle = useCallback(
    () => emitIntent(Intent.CreateArticle),
    []
  );
  const handleAddQuickLink = useCallback(
    () => emitIntent(Intent.AddQuickLink),
    []
  );

  // Context Center's sub-panel appends dynamic Quick Actions / Recently
  // Viewed / Bookmarks sections beneath its static nav items.
  const dynamicSections = isContextCenter ? (
    <ContextCenterSubNavSections
      enabled={isContextCenter}
      onAddQuickLink={handleAddQuickLink}
      onCreateArticle={handleCreateArticle}
      onUploadFile={handleUploadFile}
    />
  ) : undefined;

  // Expanding one full panel rails the other (`handleToggle*` below) so at most
  // one of MainPanel / SubPanel is open at a time.
  const showRail = collapsed;
  const showSubPanel = inSubMode && !subCollapsed;
  const showSubRail = inSubMode && subCollapsed;

  const handleToggleMain = useCallback(() => {
    if (collapsed) {
      // Expanding main → collapse sub so only one panel is open.
      setSubCollapsed(true);
    }
    toggleCollapsed();
  }, [collapsed, toggleCollapsed, setSubCollapsed]);

  const handleToggleSub = useCallback(() => {
    if (subCollapsed) {
      // Expanding sub → collapse main so only one panel is open.
      setCollapsed(true);
    }
    toggleSubCollapsed();
  }, [subCollapsed, toggleSubCollapsed, setCollapsed]);

  const handleSubRailItemClick = useCallback(
    (item: SubNavItem) => {
      if (item.intent) {
        emitIntent(item.intent);

        return;
      }
      if (item.path) {
        navigate(item.path);
      }
    },
    [navigate]
  );

  const subRailItems: RailItem[] = useMemo(() => {
    if (!activeSubNav) {
      return [];
    }
    const activeKey = resolveActiveSubNavKey(
      activeSubNav.sections,
      pathname,
      state,
      search
    );

    return activeSubNav.sections
      .flatMap((section) => section.items)
      .flatMap((item) => {
        const icon = item.railIcon ?? item.icon;
        // Intent-only items with no rail-specific icon would fall back to the
        // full-size icon (e.g. two identical "+" glyphs) with no label to tell
        // them apart in the collapsed rail, so they stay in the expanded
        // SubPanel's Quick Actions. An item that defines its own railIcon is
        // exempt — a pathless rail item is a supported contract (SubRail
        // renders it as a button and handleSubRailItemClick emits its intent).
        if (!item.path && !item.railIcon) {
          return [];
        }
        if (!icon) {
          return [];
        }

        const { requiredPermission: required } = item;
        if (
          required &&
          !permissions?.[required.resource]?.[required.operation]
        ) {
          return [];
        }

        const railItem: RailItem = {
          key: item.key,
          icon,
          activeIcon: item.railActiveIcon ?? item.activeIcon,
          label: t(item.railLabelKey ?? item.labelKey),
          href:
            item.path &&
            resolveSubNavHref(activeSubNav, item.path, pathname, search),
          onClick: () => handleSubRailItemClick(item),
          isActive: activeKey === item.key,
        };

        return [railItem];
      });
  }, [
    activeSubNav,
    pathname,
    search,
    state,
    handleSubRailItemClick,
    permissions,
    t,
  ]);

  return (
    <div
      className={classNames(
        'ask-sidebar tw:max-md:min-w-0! tw:max-md:max-w-[calc(100%_-_var(--tw-spacing)*3)]!',
        {
          'ask-sidebar--collapsed': collapsed,
          'ask-sidebar--sub': inSubMode,
          'ask-sidebar--sub-collapsed': subCollapsed,
        }
      )}
      data-testid="ask-sidebar">
      <MainPanel nodes={mainNavNodes} onCollapse={handleToggleMain} />
      {showRail ? (
        <Rail nodes={mainNavNodes} onToggle={handleToggleMain} />
      ) : null}
      {showSubPanel && activeSubNav ? (
        <SubPanel
          badges={contextCenterBadges}
          config={activeSubNav}
          dynamicSections={dynamicSections}
          onCollapse={handleToggleSub}
        />
      ) : null}
      {showSubRail ? (
        <SubRail items={subRailItems} onExpand={handleToggleSub} />
      ) : null}
    </div>
  );
};

export default Sidebar;
