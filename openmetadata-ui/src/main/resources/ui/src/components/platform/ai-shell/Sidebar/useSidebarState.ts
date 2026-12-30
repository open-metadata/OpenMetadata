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

import { useCallback, useRef, useState } from 'react';
import { SIDEBAR_COLLAPSED_STORAGE_KEY } from './appModeSidebar.constants';
import {
  persistSidebarPreference,
  readMainCollapsedPreference,
} from './sidebarPreference.utils';

/*
 * Dual-navigation rule (product decision, open-metadata/openmetadata-collate#9360):
 *
 *   "Expand where I am (whether it's the main nav or the sub nav).
 *    Collapse where I came from."
 *
 * Example: Main Nav -> Context Center -> Articles. While the user works in
 * Context Center:
 *  - the main nav is collapsed to its icon rail, with Context Center's icon
 *    highlighted: it tells them where they came from;
 *  - the Context Center sub nav is expanded: it is where they are working.
 *
 * The user's preference is saved at browser level (localStorage, per device)
 * only for the top-level main nav. Toggles inside a module are transient and
 * reset on a module switch or reload. Only one full panel is open at a time.
 * Record: ADR:2026-10-09-theme-and-sidebar-preferences-are-per-device (v3).
 */

/**
 * Main-nav collapse state, following the dual-navigation rule above.
 *
 *  - Top level (no sub-nav): the user's collapse/expand is saved, so it
 *    survives module switches and reloads.
 *  - Inside a sub-context: the main nav ALWAYS starts as the icon rail; the
 *    saved top-level state does NOT keep it expanded. An expand there is
 *    transient — never saved — and re-rails when the active sub-context changes
 *    or on reload.
 *
 * @param inSubMode whether the active module renders a sub-nav
 * @param contextKey identifies the active sub-context; a change re-rails the
 *   main nav
 */
export const useMainCollapse = (
  inSubMode: boolean,
  contextKey: string | null
): readonly [boolean, () => void, (value: boolean) => void] => {
  const inSubModeRef = useRef(inSubMode);
  inSubModeRef.current = inSubMode;

  // Saved state, meaningful only at the top level.
  const [topLevelCollapsed, setTopLevelCollapsed] = useState<boolean>(
    readMainCollapsedPreference
  );

  // Transient main-nav expand *inside* a sub-context — never persisted.
  const [subExpanded, setSubExpanded] = useState(false);

  // Re-rail the main nav (drop any transient expand) whenever the sub-context
  // changes, synchronously during render so it lands in the same commit the new
  // context does. The "previous context" marker MUST be state, not a ref: a ref
  // mutation persists across a discarded/interrupted render while the paired
  // `setSubExpanded(false)` is dropped, which would skip the reset and leave the
  // main nav un-railed with the sub-panel open (both expanded → main hidden).
  // This is React's documented "adjust state when a prop changes" pattern.
  const [prevContext, setPrevContext] = useState({ inSubMode, contextKey });
  if (
    prevContext.inSubMode !== inSubMode ||
    prevContext.contextKey !== contextKey
  ) {
    setPrevContext({ inSubMode, contextKey });
    setSubExpanded(false);
  }

  // Derived, not transition-reset: a sub-context always rails the main nav
  // (unless the user transiently expanded it), the top level follows the
  // saved state. Deriving it means entering a sub-context rails the main nav on
  // the very first render — no race with async module sync, and no frame
  // showing both full panels.
  const collapsed = inSubMode ? !subExpanded : topLevelCollapsed;

  const toggle = useCallback(() => {
    if (inSubModeRef.current) {
      setSubExpanded((prev) => !prev);
    } else {
      setTopLevelCollapsed((prev) => {
        const next = !prev;
        persistSidebarPreference(SIDEBAR_COLLAPSED_STORAGE_KEY, next);

        return next;
      });
    }
  }, []);

  // Only the submenu's expand calls this (inside a sub-context, to keep one
  // full panel open), so it never touches the saved top-level state.
  const set = useCallback((value: boolean) => setSubExpanded(!value), []);

  return [collapsed, toggle, set] as const;
};

/**
 * Submenu collapse. The submenu always opens expanded on entering a
 * sub-context — it is where the user is working. A collapse is transient:
 * never persisted, and dropped when the active sub-context changes or on
 * reload.
 *
 * @param contextKey identifies the active sub-context; a change re-expands the
 *   submenu
 */
export const useSubCollapse = (
  contextKey: string | null
): readonly [boolean, (value: boolean) => void, () => void] => {
  const [subCollapsed, setSubCollapsed] = useState(false);

  // Reset during render, like `useMainCollapse`'s context reset, so a new
  // sub-context never paints one frame in the previous submenu state.
  const [prevContext, setPrevContext] = useState(contextKey);
  if (prevContext !== contextKey) {
    setPrevContext(contextKey);
    setSubCollapsed(false);
  }

  const toggle = useCallback(() => setSubCollapsed((prev) => !prev), []);

  return [subCollapsed, setSubCollapsed, toggle] as const;
};
