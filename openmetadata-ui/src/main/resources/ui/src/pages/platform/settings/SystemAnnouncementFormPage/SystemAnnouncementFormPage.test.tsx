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
import { act, fireEvent, render, screen } from '@testing-library/react';
import { ReactNode } from 'react';
import { ROUTES } from '../../../../constants/constants';
import { usePersonalSpaceStore } from '../../../../hooks/usePersonalSpaceStore';
import SystemAnnouncementFormPage from './SystemAnnouncementFormPage';

const mockNavigate = jest.fn();
let mockParams: { id?: string } = {};
// Whether the blocker was armed on each render, in order.
const mockBlockerArmed: boolean[] = [];

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

jest.mock('react-router-dom', () => ({
  useNavigate: () => mockNavigate,
  useParams: () => mockParams,
}));

jest.mock('../../../../hooks/useAppMode', () => ({
  useIsAiMode: () => false,
}));

jest.mock('../../../../components/common/DocumentTitle/DocumentTitle', () => ({
  __esModule: true,
  default: ({ title }: { title: string }) => (
    <span data-testid="document-title">{title}</span>
  ),
}));

jest.mock(
  '../../../../components/common/HeaderBreadcrumb/HeaderBreadcrumb.component',
  () => ({ __esModule: true, default: () => null })
);

jest.mock('../../../../utils/platform/systemAnnouncements.utils', () => ({
  getSystemAnnouncementBreadcrumbs: () => [],
}));

jest.mock(
  '../../../../components/common/NavigationBlocker/NavigationBlocker',
  () => ({
    NavigationBlocker: ({
      children,
      enabled,
      leaveTo,
    }: {
      children: ReactNode;
      enabled: boolean;
      leaveTo?: string;
    }) => {
      mockBlockerArmed.push(enabled);

      return (
        <div data-enabled={String(enabled)} data-testid="blocker">
          {leaveTo}
          {children}
        </div>
      );
    },
  })
);

const dirtyTheForm = () =>
  act(() => usePersonalSpaceStore.getState().setExitGuard(() => true));

jest.mock(
  '../../../../components/platform/settings/announcements/SystemAnnouncementFormLoader/SystemAnnouncementFormLoader',
  () => ({
    __esModule: true,
    default: ({
      id,
      mode,
      onCancel,
      onSaved,
    }: {
      id?: string;
      mode: string;
      onCancel: () => void;
      onSaved: () => void;
    }) => (
      <div data-testid="loader">
        {`${mode}:${id ?? ''}`}
        <button onClick={onCancel}>cancel</button>
        <button onClick={onSaved}>saved</button>
      </div>
    ),
  })
);

describe('SystemAnnouncementFormPage', () => {
  beforeEach(() => {
    mockNavigate.mockReset();
    mockParams = {};
    mockBlockerArmed.length = 0;
    usePersonalSpaceStore.getState().setExitGuard(null);
  });

  it.each([
    ['create', 'label.add-entity'],
    ['duplicate', 'label.add-entity'],
    ['edit', 'label.edit-entity'],
  ] as const)('titles the %s page', (mode, title) => {
    mockParams = { id: 'a1' };

    render(<SystemAnnouncementFormPage mode={mode} />);

    expect(screen.getByTestId('document-title')).toHaveTextContent(title);
    expect(screen.getByTestId('loader')).toHaveTextContent(`${mode}:a1`);
  });

  it('blocks leaving only while the form has unsaved changes', () => {
    render(<SystemAnnouncementFormPage mode="create" />);
    const blocker = screen.getByTestId('blocker');

    expect(blocker).toHaveAttribute('data-enabled', 'false');

    dirtyTheForm();

    expect(blocker).toHaveAttribute('data-enabled', 'true');
    expect(blocker).toHaveTextContent(ROUTES.SETTINGS_ANNOUNCEMENTS);

    act(() => usePersonalSpaceStore.getState().setExitGuard(null));

    expect(blocker).toHaveAttribute('data-enabled', 'false');
  });

  it.each(['cancel', 'saved'])(
    'disarms the blocker before %s returns to the list',
    (button) => {
      // What the blocker looked like when the page navigated.
      let armedAtNavigate: boolean | undefined;
      mockNavigate.mockImplementation(() => {
        armedAtNavigate = mockBlockerArmed.at(-1);
      });
      render(<SystemAnnouncementFormPage mode="create" />);
      dirtyTheForm();

      fireEvent.click(screen.getByText(button));

      expect(mockNavigate).toHaveBeenCalledTimes(1);
      expect(mockNavigate).toHaveBeenCalledWith(ROUTES.SETTINGS_ANNOUNCEMENTS);
      expect(armedAtNavigate).toBe(false);
    }
  );
});
