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

import { act, render, screen } from '@testing-library/react';
import { Location, MemoryRouter, useLocation } from 'react-router-dom';
import { useAppConfigurations } from '../../../hooks/useAppConfigurations';
import { usePersonalSpaceStore } from '../../../hooks/usePersonalSpaceStore';
import { useSettingsHash } from '../../../hooks/useSettingsHash';
import { AppShell } from './AppShell';

const mockPage = jest.fn();

jest.mock('../../../hooks/useAppConfigurations', () => ({
  useAppConfigurations: jest.fn(),
}));

jest.mock('use-analytics', () => ({
  useAnalytics: () => ({ page: mockPage }),
}));

jest.mock('../../AppRouter/withSuspenseFallback', () => ({
  __esModule: true,
  default: () => () => <div data-testid="lazy-overlay" />,
}));

jest.mock('./Sidebar/Sidebar', () => () => <nav data-testid="sidebar" />);

jest.mock('./GlobalSearch/GlobalSearchModal', () => () => null);

jest.mock('./appModeExtensions', () => ({
  useAppModeBanners: () => [
    {
      key: 'banner',
      component: () => <div data-testid="banner" />,
    },
  ],
  useAppModeOverlays: () => [
    {
      key: 'overlay',
      component: () => <div data-testid="overlay" />,
    },
  ],
}));

describe('AppShell', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('composes app chrome while leaving the routed page as the only main landmark', () => {
    render(
      <MemoryRouter initialEntries={['/ai-studio?tab=agents#details']}>
        <AppShell>
          <main data-testid="route-content">Route content</main>
        </AppShell>
      </MemoryRouter>
    );

    const shell = screen.getByTestId('app-shell');
    const content = screen.getByTestId('app-shell-content');

    expect(shell).toHaveClass('assistant-layout');
    expect(
      screen.getByRole('button', { name: /navigation/i })
    ).toBeInTheDocument();
    expect(content).toHaveClass('assistant-content');
    expect(content).toContainElement(screen.getByTestId('banner'));
    expect(content).toContainElement(screen.getByTestId('route-content'));
    expect(screen.getAllByRole('main')).toHaveLength(1);
    expect(shell).not.toContainElement(screen.getByTestId('overlay'));

    screen
      .getAllByTestId('lazy-overlay')
      .forEach((overlay) => expect(shell).not.toContainElement(overlay));

    expect(shell).not.toHaveClass('tw:hidden!');
    expect(mockPage).toHaveBeenCalledTimes(1);
  });

  it('loads the app configuration, as AppContainer does for classic routes', () => {
    render(
      <MemoryRouter initialEntries={['/ai-studio']}>
        <AppShell>
          <main>Route content</main>
        </AppShell>
      </MemoryRouter>
    );

    expect(useAppConfigurations).toHaveBeenCalled();
  });

  it('hides, but keeps mounted, the shell while a persona fullscreen customize view is open', () => {
    window.history.replaceState(
      null,
      '',
      '/#personas/data-steward/customize/data-assets/Table'
    );

    render(
      <MemoryRouter initialEntries={['/my-data']}>
        <AppShell>
          <main data-testid="route-content">Route content</main>
        </AppShell>
      </MemoryRouter>
    );

    expect(screen.getByTestId('app-shell')).toHaveClass('tw:hidden!');
    expect(screen.getByTestId('route-content')).toBeInTheDocument();

    window.history.replaceState(null, '', '/');
  });

  it('gives the sidebar and content to the visual customize mode, keeping the page mounted', () => {
    window.history.replaceState(
      null,
      '',
      '/#personas/data-steward/app/edit/home'
    );

    render(
      <MemoryRouter initialEntries={['/my-data']}>
        <AppShell>
          <main data-testid="route-content">Route content</main>
        </AppShell>
      </MemoryRouter>
    );

    expect(screen.queryByTestId('sidebar')).not.toBeInTheDocument();
    expect(screen.getByTestId('app-shell')).not.toHaveClass('tw:hidden!');
    expect(screen.getByTestId('app-shell-content')).toHaveClass('tw:hidden!');
    expect(screen.getByTestId('route-content')).toBeInTheDocument();

    window.history.replaceState(null, '', '/');
  });

  it('never opens the settings modal while moving around the visual customize mode', () => {
    window.history.replaceState(null, '', '/');
    let settings = {} as ReturnType<typeof useSettingsHash>;
    const Probe = () => {
      settings = useSettingsHash();

      return null;
    };
    render(
      <MemoryRouter initialEntries={['/']}>
        <AppShell>
          <Probe />
        </AppShell>
      </MemoryRouter>
    );
    act(() => settings.clearHash());
    act(() => usePersonalSpaceStore.getState().close());
    const opened = jest.fn();
    const unsubscribe = usePersonalSpaceStore.subscribe(
      ({ activePanel }) => activePanel && opened(activePanel)
    );

    [
      'steward/app/edit/home',
      'steward/app/edit/marketplace.domains',
      'steward/app/preview/marketplace.domains',
      'steward/customize/homepage',
    ].forEach((subPath) => act(() => settings.setHash('personas', subPath)));

    expect(opened).not.toHaveBeenCalled();

    act(() => settings.setHash('personas', 'steward'));

    expect(opened).toHaveBeenCalledWith('profile');

    unsubscribe();
    act(() => usePersonalSpaceStore.getState().close());
  });

  // The personal-space modal is lazy (stubbed above, as before its chunk loads),
  // so the shell must count the settings pushes that closing pops.
  it('closes settings opened before the modal loads back to the page entry', () => {
    window.history.replaceState(null, '', '/explore');
    let location = {} as Location;
    let settings = {} as ReturnType<typeof useSettingsHash>;
    const Probe = () => {
      location = useLocation();
      settings = useSettingsHash();

      return null;
    };

    render(
      <MemoryRouter initialEntries={['/explore']}>
        <AppShell>
          <Probe />
        </AppShell>
      </MemoryRouter>
    );
    // Drop the hash an earlier test left in the module-level store.
    act(() => settings.clearHash());
    const pageKey = location.key;
    const pushView = (tab: string, subPath?: string) =>
      act(() => {
        window.history.replaceState(
          null,
          '',
          `/explore#${tab}${subPath ? `/${subPath}` : ''}`
        );
        settings.setHash(tab, subPath, undefined, { push: true });
      });

    pushView('preferences');
    pushView('personas');
    pushView('personas', 'add');

    expect(usePersonalSpaceStore.getState().activePanel).toBe('profile');

    act(() => usePersonalSpaceStore.getState().close());

    expect(location.key).toBe(pageKey);
    expect(location.hash).toBe('');

    window.history.replaceState(null, '', '/');
  });
});
