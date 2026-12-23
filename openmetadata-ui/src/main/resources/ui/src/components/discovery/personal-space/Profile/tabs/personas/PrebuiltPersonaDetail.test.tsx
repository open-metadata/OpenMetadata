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
import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { ReactNode, useState } from 'react';
import {
  Persona,
  ProviderType,
} from '../../../../../../generated/entity/teams/persona';
import { EntityReference } from '../../../../../../generated/entity/type';
import { usePersonaCustomizeStore } from '../../../../../../hooks/platform/usePersonaCustomizeStore';
import { getDocumentByFQN } from '../../../../../../rest/DocStoreAPI';
import {
  renderWithQueryClient,
  runQueryNotificationsSynchronously,
} from '../../../../../../test/unit/test-utils';
import {
  showErrorToast,
  showSuccessToast,
} from '../../../../../../utils/ToastUtils';
import { APP_MODE_SIDEBAR_CUSTOMIZATION_CHANGED_EVENT } from '../../../../../platform/ai-shell/Sidebar/appModeSidebar.constants';
import {
  duplicatePersona,
  resetToShippedLayout,
  saveTeamAssignments,
} from './prebuiltPersona.api';
import PrebuiltPersonaDetail from './PrebuiltPersonaDetail';

jest.mock('../../../../../../rest/DocStoreAPI', () => ({
  ...jest.requireActual('../../../../../../rest/DocStoreAPI'),
  getDocumentByFQN: jest.fn(),
}));

jest.mock('./prebuiltPersona.api', () => ({
  duplicatePersona: jest.fn(),
  resetToShippedLayout: jest.fn(),
  saveTeamAssignments: jest.fn(),
}));

jest.mock('../../../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

const ALICE = { id: 'u1', type: 'user' };
const SALES = { id: 't1', type: 'team' };

jest.mock(
  './PrebuiltPersonaUsers',
  () =>
    ({
      canEdit,
      onMembersChange,
    }: {
      canEdit: boolean;
      onMembersChange: (members: EntityReference[]) => Promise<boolean>;
    }) =>
      (
        <button
          data-can-edit={String(canEdit)}
          data-testid="save-members"
          onClick={() => void onMembersChange([ALICE, SALES])}>
          users
        </button>
      )
);

const PERSONA = {
  id: 'p1',
  name: 'MarketplaceConsumer',
  displayName: 'Marketplace consumer',
  fullyQualifiedName: 'MarketplaceConsumer',
  provider: ProviderType.System,
  default: false,
} as Persona;

const mockOnNavigate = jest.fn();
const mockOnPatch = jest.fn();
const mockOnRefresh = jest.fn();
const mockOnToggleDefault = jest.fn();

const Host = ({ canEdit, persona }: { canEdit: boolean; persona: Persona }) => {
  const [actions, setActions] = useState<ReactNode>(null);
  const [suffix, setSuffix] = useState<ReactNode>(null);

  return (
    <>
      <header>
        {suffix}
        {actions}
      </header>
      <PrebuiltPersonaDetail
        canEdit={canEdit}
        persona={persona}
        onNavigate={mockOnNavigate}
        onPatch={mockOnPatch}
        onRefresh={mockOnRefresh}
        onSetHeaderActions={setActions}
        onSetHeaderTitleSuffix={setSuffix}
        onToggleDefault={mockOnToggleDefault}
      />
    </>
  );
};

const renderDetail = ({ canEdit = true, persona = PERSONA } = {}) =>
  renderWithQueryClient(<Host canEdit={canEdit} persona={persona} />);

const openMenu = async () => {
  fireEvent.click(screen.getByTestId('persona-actions'));

  return screen.findByRole('menu');
};

const mockLayouts = (current: string) =>
  (getDocumentByFQN as jest.Mock).mockImplementation(async (fqn: string) => ({
    data: {
      pages: [
        {
          pageType: 'LandingPage',
          layout: [fqn.startsWith('personaDefault.') ? 'shipped' : current],
        },
      ],
    },
  }));

runQueryNotificationsSynchronously();

describe('PrebuiltPersonaDetail', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockLayouts('edited');
    mockOnPatch.mockResolvedValue(true);
    mockOnRefresh.mockResolvedValue(undefined);
  });

  it('opens the visual mode on Home, to preview or to customize', () => {
    renderDetail();

    expect(screen.getByTestId('prebuilt-badge')).toBeInTheDocument();
    expect(screen.queryByTestId('default-badge')).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('preview-as-member'));

    expect(mockOnNavigate).toHaveBeenLastCalledWith(
      expect.objectContaining({ type: 'app', mode: 'preview', page: 'home' })
    );

    fireEvent.click(screen.getByTestId('customize-template'));

    expect(mockOnNavigate).toHaveBeenLastCalledWith(
      expect.objectContaining({ type: 'app', mode: 'edit', page: 'home' })
    );
  });

  it('only previews without edit permission', () => {
    renderDetail({ canEdit: false, persona: { ...PERSONA, default: true } });

    expect(screen.getByTestId('default-badge')).toBeInTheDocument();
    expect(screen.getByTestId('preview-as-member')).toBeEnabled();
    expect(screen.getByTestId('customize-template')).toBeDisabled();
    expect(screen.queryByTestId('persona-actions')).not.toBeInTheDocument();
    expect(screen.getByTestId('save-members')).toHaveAttribute(
      'data-can-edit',
      'false'
    );
  });

  it('sets the persona as default', async () => {
    renderDetail();
    await openMenu();
    fireEvent.click(screen.getByTestId('toggle-default-persona'));

    expect(mockOnToggleDefault).toHaveBeenCalledTimes(1);
  });

  it('opens the copy after duplicating', async () => {
    (duplicatePersona as jest.Mock).mockResolvedValue({
      name: 'copy',
      displayName: 'Copy',
    });
    renderDetail();
    await openMenu();
    fireEvent.click(screen.getByTestId('duplicate-persona'));

    await waitFor(() =>
      expect(mockOnNavigate).toHaveBeenCalledWith({
        type: 'detail',
        fqn: 'copy',
        name: 'Copy',
      })
    );

    expect(showSuccessToast).toHaveBeenCalled();
  });

  it('stays on the persona when duplicating fails', async () => {
    (duplicatePersona as jest.Mock).mockRejectedValue(new Error('exists'));
    renderDetail();
    await openMenu();
    fireEvent.click(screen.getByTestId('duplicate-persona'));

    await waitFor(() => expect(showErrorToast).toHaveBeenCalled());

    expect(mockOnNavigate).not.toHaveBeenCalled();
  });

  it('resets after a confirmation and drops unsaved edits', async () => {
    (resetToShippedLayout as jest.Mock).mockResolvedValue({
      data: { pages: ['shipped'] },
    });
    usePersonaCustomizeStore
      .getState()
      .start(PERSONA, { data: {} } as never, true);
    const onSidebarChanged = jest.fn();
    window.addEventListener(
      APP_MODE_SIDEBAR_CUSTOMIZATION_CHANGED_EVENT,
      onSidebarChanged,
      { once: true }
    );
    renderDetail();
    await act(async () => undefined);
    await openMenu();
    fireEvent.click(screen.getByTestId('reset-persona'));

    const confirm = await screen.findByRole('button', { name: 'label.reset' });

    expect(resetToShippedLayout).not.toHaveBeenCalled();

    fireEvent.click(confirm);

    await waitFor(() =>
      expect(resetToShippedLayout).toHaveBeenCalledWith('MarketplaceConsumer')
    );
    await waitFor(() =>
      expect(
        screen.queryByRole('button', { name: 'label.reset' })
      ).not.toBeInTheDocument()
    );

    expect(usePersonaCustomizeStore.getState().draftDocument).toBeUndefined();
    expect(onSidebarChanged).toHaveBeenCalled();
  });

  it('has nothing to reset while the layout is the shipped one', async () => {
    mockLayouts('shipped');
    renderDetail();
    await act(async () => undefined);
    await openMenu();

    expect(screen.getByTestId('reset-persona')).toHaveAttribute(
      'aria-disabled',
      'true'
    );
  });

  it('saves users on the persona and teams on each team', async () => {
    renderDetail();
    fireEvent.click(screen.getByTestId('save-members'));

    await waitFor(() => expect(mockOnRefresh).toHaveBeenCalledTimes(1));

    expect(mockOnPatch).toHaveBeenCalledWith({ users: [ALICE] });
    expect(saveTeamAssignments).toHaveBeenCalledWith(PERSONA, [SALES]);
  });

  it('leaves the teams alone when saving the users failed', async () => {
    mockOnPatch.mockResolvedValue(false);
    renderDetail();
    fireEvent.click(screen.getByTestId('save-members'));

    await waitFor(() => expect(mockOnPatch).toHaveBeenCalled());

    expect(saveTeamAssignments).not.toHaveBeenCalled();
  });

  it('reloads the persona when only some teams were saved', async () => {
    (saveTeamAssignments as jest.Mock).mockRejectedValueOnce(new Error('403'));
    renderDetail();
    fireEvent.click(screen.getByTestId('save-members'));

    await waitFor(() => expect(mockOnRefresh).toHaveBeenCalledTimes(1));

    expect(showErrorToast).toHaveBeenCalled();
  });
});
