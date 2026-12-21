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
import { SlideoutMenu } from '@openmetadata/ui-core-components';
import { render, screen } from '@testing-library/react';
import { DrawerHeaderConfig, useDrawerHeader } from './useDrawerHeader';

const HeaderContent = (config: DrawerHeaderConfig) =>
  useDrawerHeader(config).drawerHeader;

// Inside the floating drawer, as useDrawer renders it.
const Header = (config: DrawerHeaderConfig) => (
  <SlideoutMenu isOpen aria-label="Drawer" variant="floating">
    <HeaderContent {...config} />
  </SlideoutMenu>
);

describe('useDrawerHeader', () => {
  it('lays out the guide header with the close button after the actions', () => {
    render(<Header actions={<button>action</button>} title="Title" />);

    const header = screen.getByRole('banner');
    const action = screen.getByText('action');
    const close = screen.getByRole('button', { name: /close/i });

    expect(header).toHaveClass('tw:flex', 'tw:min-h-18', 'tw:border-b');
    expect(header).toContainElement(action);
    expect(
      action.compareDocumentPosition(close) & Node.DOCUMENT_POSITION_FOLLOWING
    ).toBeTruthy();
  });

  it("lets a caller's className override the default spacing", () => {
    render(<Header className="tw:py-5!" title="Title" />);

    expect(screen.getByRole('banner')).toHaveClass('tw:flex', 'tw:py-5!');
  });

  it('renders the icon, then the title, then the subtitle', () => {
    const Icon = () => <svg data-testid="header-icon" />;
    render(<Header icon={Icon} subtitle="Subtitle" title="Title" />);

    const header = screen.getByRole('banner');
    const icon = screen.getByTestId('header-icon');
    const title = screen.getByTestId('form-heading');
    const subtitle = screen.getByText('Subtitle');

    expect(header).toContainElement(subtitle);
    expect(title).toHaveTextContent('Title');
    // The side drawer guide's header type, set by core.
    expect(title).toHaveClass('tw:text-sm', 'tw:font-semibold');
    expect(subtitle).toHaveClass('tw:text-xs');
    expect(
      icon.compareDocumentPosition(title) & Node.DOCUMENT_POSITION_FOLLOWING
    ).toBeTruthy();
    expect(
      title.compareDocumentPosition(subtitle) & Node.DOCUMENT_POSITION_FOLLOWING
    ).toBeTruthy();
  });

  it('renders only the title without a subtitle or icon', () => {
    render(<Header title="Title" />);

    const titleRow = screen
      .getByTestId('form-heading')
      .closest('.tw\\:flex-1') as HTMLElement;

    expect(titleRow).toHaveTextContent(/^Title$/);
    expect(titleRow.querySelector('svg')).toBeNull();
  });
});
