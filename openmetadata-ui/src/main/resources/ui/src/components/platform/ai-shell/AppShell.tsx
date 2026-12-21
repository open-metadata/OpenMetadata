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
  MobileNavigationHeader,
  PageLayout,
  useBreakpoint,
} from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import React, { PropsWithChildren, useEffect } from 'react';
import { useLocation } from 'react-router-dom';
import { useAnalytics } from 'use-analytics';
import { useAppConfigurations } from '../../../hooks/useAppConfigurations';
import { useSettingsHash } from '../../../hooks/useSettingsHash';
import { useSettingsModalHost } from '../../../hooks/useSettingsModalHost';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import { isFullscreenPersonaHash } from '../../discovery/personal-space/Profile/tabs/personas/Personas.utils';
import { useAppModeBanners, useAppModeOverlays } from './appModeExtensions';
import './AssistantLayout/assistant-layout.less';
import GlobalSearchModal from './GlobalSearch/GlobalSearchModal';
import Sidebar from './Sidebar/Sidebar';

// Core personal-space chrome is OSS-owned, while proprietary overlays continue
// to arrive through the app-mode extension registry below.
const PersonalSpaceModal = withSuspenseFallback(
  React.lazy(
    () =>
      import(
        '../../discovery/personal-space/PersonalSpaceModal/PersonalSpaceModal'
      )
  )
);

const PersonaFullscreenPortal = withSuspenseFallback(
  React.lazy(
    () =>
      import(
        '../../discovery/personal-space/PersonaFullscreenPortal/PersonaFullscreenPortal'
      )
  )
);

const AiModeIntroVideo = withSuspenseFallback(
  React.lazy(() => import('./AiModeIntroVideo/AiModeIntroVideo'))
);

/**
 * Outer chrome for app mode — sidebar, banners, routed content, and overlays.
 * Mounted exactly once by `AppModeRoutes` so individual modules only own their
 * page layout.
 */
export const AppShell = ({ children }: PropsWithChildren) => {
  const banners = useAppModeBanners();
  const overlays = useAppModeOverlays();
  const { pathname, search, hash, key } = useLocation();
  const hasDesktopSidebar = useBreakpoint('md');
  const analytics = useAnalytics();
  const { state: settingsHash } = useSettingsHash();
  useSettingsModalHost();
  // Hidden, not unmounted: the routed page keeps its state for when the
  // persona fullscreen view closes and the personal-space modal reopens on it.
  const isPersonaFullscreen = isFullscreenPersonaHash(
    settingsHash.tab,
    settingsHash.subPath
  );

  // App-mode routes render outside `AppContainer`, so the shell also loads the
  // app configuration (lineage settings, limits) that `AppContainer` loads.
  useAppConfigurations();

  // App-mode routes render outside `AppContainer`, so the shell owns the page
  // tracking that authenticated OpenMetadata routes normally receive there.
  useEffect(() => {
    if (pathname !== '/') {
      analytics?.page();
    }
  }, [pathname, search, hash, analytics]);

  return (
    <>
      <PageLayout
        className={classNames('assistant-layout tw:p-0!', {
          'tw:hidden!': isPersonaFullscreen,
        })}
        data-testid="app-shell">
        {hasDesktopSidebar ? (
          <PageLayout.LeftPanel
            bordered={false}
            className="tw:p-0!"
            data-testid="app-shell-sidebar"
            width="auto">
            <Sidebar />
          </PageLayout.LeftPanel>
        ) : (
          <div className="tw:[grid-area:header]">
            <MobileNavigationHeader key={key}>
              <Sidebar />
            </MobileNavigationHeader>
          </div>
        )}

        {/* Routed pages own the main landmark. A neutral grid cell here avoids
            nesting a second main around every PageLayout.Content. */}
        <div
          className="assistant-content tw:m-1.5 tw:rounded-2xl tw:md:ml-0"
          data-testid="app-shell-content">
          {banners.map(({ key, component: Banner }) => (
            <Banner key={key} />
          ))}
          {children}
        </div>
      </PageLayout>
      {overlays.map(({ key, component: Overlay }) => (
        <Overlay key={key} />
      ))}
      <GlobalSearchModal />
      <AiModeIntroVideo />
      <PersonalSpaceModal />
      <PersonaFullscreenPortal />
    </>
  );
};

export default AppShell;
