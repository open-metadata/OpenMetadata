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

import { noop } from 'lodash';
import {
  PropsWithChildren,
  useCallback,
  useContext,
  useMemo,
  useRef,
} from 'react';
import { RouterProvider } from 'react-aria-components';
import {
  parsePath,
  To,
  UNSAFE_NavigationContext as NavigationContext,
} from 'react-router-dom';
import { useRouterHref } from '../../../../hooks/useRouterHref';
import { resolvePreviewTarget } from './personaCustomizeApp.utils';
import { usePersonaAppNav } from './usePersonaAppNav';

/**
 * Keeps links inside previewed pages in the mode: one to a page the mode has
 * opens that page, any other does nothing. The widgets are the real ones, so
 * following their links would leave with unsaved changes.
 */
const PreviewNavigation = ({ children }: PropsWithChildren) => {
  const context = useContext(NavigationContext);
  const { pages, items, goTo } = usePersonaAppNav();

  const open = (to: To) => {
    const { pathname = '' } = typeof to === 'string' ? parsePath(to) : to;
    const basename = context.basename.replace(/\/$/, '');
    const target = resolvePreviewTarget(
      pathname.startsWith(basename)
        ? pathname.slice(basename.length)
        : pathname,
      pages,
      items
    );
    if (target) {
      goTo(target);
    }
  };
  const openRef = useRef(open);
  openRef.current = open;
  const openLatest = useCallback((to: To) => openRef.current(to), []);

  const value = useMemo(
    () => ({
      ...context,
      navigator: {
        ...context.navigator,
        push: openLatest,
        // Pages replace the URL for their own filters and tabs, not to leave.
        replace: noop,
        go: noop,
      },
    }),
    [context, openLatest]
  );

  return (
    <NavigationContext.Provider value={value}>
      <RouterProvider navigate={openLatest} useHref={useRouterHref}>
        {children}
      </RouterProvider>
    </NavigationContext.Provider>
  );
};

export default PreviewNavigation;
