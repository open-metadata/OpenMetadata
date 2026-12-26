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

import { useMemo } from 'react';
import { useLocation } from 'react-router-dom';
import { useAllAppModules } from '../sharedAppModules';
import { matchModuleByPathname } from '../state/useActiveModule';
import { MainNavNode, resolveActiveNavKey } from './sidebarCustomization';

/**
 * Returns the key of the nav item whose route namespace contains the current
 * pathname. A module's id and its nav-item key are the same string, so
 * `matchModuleByPathname` (which checks both `prefix` and `additionalPrefixes`)
 * doubles as the active-key lookup. Given the rendered nodes, it also
 * resolves pinned sub-nav items and a hidden owning module
 * (see `resolveActiveNavKey`).
 */
export const useActiveNavKey = (nodes?: MainNavNode[]): string | undefined => {
  const { pathname } = useLocation();
  const modules = useAllAppModules();

  return useMemo(() => {
    const moduleKey = matchModuleByPathname(pathname, modules) ?? undefined;

    return nodes ? resolveActiveNavKey(nodes, moduleKey, pathname) : moduleKey;
  }, [nodes, pathname, modules]);
};
