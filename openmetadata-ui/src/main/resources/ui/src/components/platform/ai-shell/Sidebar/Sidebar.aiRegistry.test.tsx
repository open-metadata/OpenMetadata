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

import { fireEvent, render, screen } from '@testing-library/react';
import { act } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { aiRegistryModule } from '../../../governance/ai-registry/aiRegistry.module';
import { useActiveModuleStore } from '../state/useActiveModule';
import Sidebar from './Sidebar';

jest.mock('../sharedAppModules', () => ({
  useAllAppModules: () => [aiRegistryModule],
}));

jest.mock('./useCustomizedMainNav', () => ({
  useCustomizedMainNav: () => ({ nodes: [], hiddenSubNavIds: new Set() }),
}));

jest.mock('./useContextCenterBadges', () => ({
  useContextCenterBadges: () => undefined,
}));

jest.mock('../../../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: () => ({ permissions: {} }),
}));

// The main panels pull the extension registry and user card; they have their
// own tests. SubPanel and SubRail render for real.
jest.mock('./MainPanel', () => ({
  __esModule: true,
  default: () => <div data-testid="ask-main-panel" />,
}));

jest.mock('./Rail', () => ({
  __esModule: true,
  default: () => <div data-testid="ask-rail" />,
}));

const renderAt = (url: string) =>
  render(
    <MemoryRouter initialEntries={[url]}>
      <Sidebar />
    </MemoryRouter>
  );

const isActive = (testId: string, modifier: string) =>
  screen.getByTestId(testId).classList.contains(modifier);

describe('Sidebar in the AI Registry', () => {
  beforeEach(() => {
    localStorage.clear();
    act(() => useActiveModuleStore.setState({ activeModule: 'ai-registry' }));
  });

  afterEach(() => {
    act(() => useActiveModuleStore.setState({ activeModule: null }));
  });

  it('opens the registry sub-nav beside the railed main nav', () => {
    renderAt('/ai-registry');

    expect(screen.getByTestId('ask-rail')).toBeInTheDocument();
    expect(screen.getByTestId('ask-sub-panel-title')).toHaveTextContent(
      'label.ai-registry'
    );
    expect(screen.getByTestId('ask-sub-panel-item-all')).toHaveAttribute(
      'href',
      '/ai-registry'
    );
    expect(
      isActive('ask-sub-panel-item-all', 'ask-sub-panel__item--active')
    ).toBe(true);
  });

  it('follows the type filter in the panel and in the collapsed rail', () => {
    renderAt('/ai-registry?type=agent&view=cards');

    expect(screen.getByTestId('ask-sub-panel-item-agent')).toHaveAttribute(
      'href',
      '/ai-registry?type=agent&view=cards'
    );
    expect(
      isActive('ask-sub-panel-item-agent', 'ask-sub-panel__item--active')
    ).toBe(true);
    expect(
      isActive('ask-sub-panel-item-all', 'ask-sub-panel__item--active')
    ).toBe(false);

    fireEvent.click(screen.getByTestId('ask-sub-panel-collapse-btn'));

    expect(screen.queryByTestId('ask-sub-panel')).not.toBeInTheDocument();
    expect(
      isActive('ask-sub-rail-item-agent', 'ask-sub-rail__item--active')
    ).toBe(true);

    expect(screen.getByTestId('ask-sub-rail-item-all')).toHaveAttribute(
      'href',
      '/ai-registry?view=cards'
    );

    fireEvent.click(screen.getByTestId('ask-sub-rail-expand-btn'));

    expect(screen.getByTestId('ask-sub-panel')).toBeInTheDocument();
  });

  it('moves the active item when a type link is followed', () => {
    renderAt('/ai-registry?view=cards&q=gpt&status=Draft&page=3');

    fireEvent.click(screen.getByTestId('ask-sub-panel-item-mcpServer'));

    expect(screen.getByTestId('ask-sub-panel-item-mcpServer')).toHaveAttribute(
      'href',
      '/ai-registry?view=cards&q=gpt&status=Draft&type=mcpServer'
    );
    expect(screen.getByTestId('ask-sub-panel-item-all')).toHaveAttribute(
      'href',
      '/ai-registry?view=cards&q=gpt&status=Draft'
    );

    expect(
      isActive('ask-sub-panel-item-mcpServer', 'ask-sub-panel__item--active')
    ).toBe(true);
    expect(
      isActive('ask-sub-panel-item-all', 'ask-sub-panel__item--active')
    ).toBe(false);
  });
});
