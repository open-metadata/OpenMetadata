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
import { ReactNode } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { Persona } from '../../../../../../generated/entity/teams/persona';
import { EntityReference } from '../../../../../../generated/entity/type';
import { searchQueryPost } from '../../../../../../rest/searchAPI';
import { renderWithQueryClient } from '../../../../../../test/unit/test-utils';
import PrebuiltPersonaUsers from './PrebuiltPersonaUsers';

jest.mock('../../../../../../rest/searchAPI', () => ({
  searchQueryPost: jest.fn(),
}));

jest.mock('./PersonaUserCells', () => ({
  PersonaUserNameCell: ({ user }: { user: { name: string } }) => (
    <span>{user.name}</span>
  ),
  PersonaUserRefListCell: () => <span />,
}));

jest.mock(
  '../../../../../common/UserTeamSelectableList/UserTeamSelectableList.component',
  () => ({
    UserTeamSelectableList: ({
      children,
      owner,
      popoverProps,
      teamsHint,
      onUpdate,
    }: {
      children: ReactNode;
      owner: EntityReference[];
      popoverProps: { open: boolean; onOpenChange: (open: boolean) => void };
      teamsHint: ReactNode;
      onUpdate: (members: EntityReference[]) => Promise<void>;
    }) => (
      <div data-open={String(popoverProps.open)} data-testid="member-picker">
        {children}
        {teamsHint}
        <button
          data-testid="open-picker"
          onClick={() => popoverProps.onOpenChange(true)}>
          open
        </button>
        <button
          data-testid="pick-bob"
          onClick={() =>
            void onUpdate([...owner, { id: 'u9', name: 'bob', type: 'user' }])
          }>
          pick
        </button>
      </div>
    ),
  })
);

const ALICE = { id: 'u1', name: 'alice', type: 'user' };
const SALES = { id: 't1', name: 'sales', type: 'team' };

const PERSONA = {
  id: 'p1',
  name: 'MarketplaceConsumer',
  users: [ALICE],
  teams: [SALES],
} as Persona;

const MEMBERS = [
  { id: 'u1', name: 'alice', email: 'alice@example.com', teams: [SALES] },
  { id: 'u2', name: 'carol', email: 'carol@example.com', teams: [SALES] },
];

const mockSearch = (members: unknown[], total = members.length) =>
  (searchQueryPost as jest.Mock).mockResolvedValue({
    hits: {
      hits: members.map((_source) => ({ _source })),
      total: { value: total },
    },
  });

const mockOnMembersChange = jest.fn();

const renderUsers = ({ canEdit = true, persona = PERSONA } = {}) =>
  renderWithQueryClient(
    <MemoryRouter>
      <PrebuiltPersonaUsers
        canEdit={canEdit}
        persona={persona}
        onMembersChange={mockOnMembersChange}
      />
    </MemoryRouter>
  );

describe('PrebuiltPersonaUsers', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockSearch(MEMBERS);
    mockOnMembersChange.mockResolvedValue(true);
  });

  it('shows how each person got the persona', async () => {
    renderUsers();

    expect(await screen.findByTestId('added-via-alice')).toHaveTextContent(
      'label.directlabel.team-with-name'
    );
    expect(screen.getByTestId('added-via-carol')).toHaveTextContent(
      /^label\.team-with-name$/
    );
    expect(screen.getByTestId('persona-member-count')).toHaveTextContent('2');
    expect(
      screen.getByText('message.persona-team-assignment-hint')
    ).toBeInTheDocument();
  });

  it('removes only the direct assignment of someone added both ways', async () => {
    renderUsers();
    fireEvent.click(await screen.findByTestId('remove-user-alice'));

    expect(
      await screen.findByText(
        'message.are-you-sure-you-want-to-remove-child-from-parent'
      )
    ).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('remove-persona-user-popover-confirm'));

    await waitFor(() =>
      expect(mockOnMembersChange).toHaveBeenCalledWith([SALES])
    );
  });

  it('warns that removing a team member removes the whole team', async () => {
    renderUsers();
    fireEvent.click(await screen.findByTestId('remove-user-carol'));

    expect(
      await screen.findByText('message.remove-persona-from-team-confirmation')
    ).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('remove-persona-user-popover-confirm'));

    await waitFor(() =>
      expect(mockOnMembersChange).toHaveBeenCalledWith([ALICE])
    );
  });

  it('adds picked people to the current ones', async () => {
    renderUsers();
    fireEvent.click(screen.getByTestId('pick-bob'));

    await waitFor(() =>
      expect(mockOnMembersChange).toHaveBeenCalledWith([
        ALICE,
        SALES,
        expect.objectContaining({ id: 'u9' }),
      ])
    );
  });

  it.each([
    [false, 'stays open with the selection'],
    [true, 'closes'],
  ])('when saving resolves %s, the picker %s', async (isSaved) => {
    mockOnMembersChange.mockResolvedValue(isSaved);
    renderUsers();
    fireEvent.click(screen.getByTestId('open-picker'));
    fireEvent.click(screen.getByTestId('pick-bob'));
    await act(async () => undefined);

    expect(screen.getByTestId('member-picker')).toHaveAttribute(
      'data-open',
      String(!isSaved)
    );
  });

  it('says that the default persona reaches more people than are listed', async () => {
    renderUsers({ persona: { ...PERSONA, default: true } });

    expect(
      await screen.findByText('message.default-persona-reach-hint')
    ).toBeInTheDocument();
  });

  it('does not claim that nobody has an unassigned default persona', () => {
    renderUsers({
      persona: { ...PERSONA, default: true, users: [], teams: undefined },
    });

    expect(screen.queryByText('message.no-one-has-persona')).toBeNull();
    expect(
      screen.getByText('message.default-persona-reach-hint')
    ).toBeInTheDocument();
  });

  it('is read-only without edit permission', async () => {
    renderUsers({ canEdit: false });

    expect(await screen.findByTestId('remove-user-alice')).toBeDisabled();
    expect(screen.queryByTestId('member-picker')).not.toBeInTheDocument();
  });

  it('invites to add people when nobody has the persona', () => {
    renderUsers({ persona: { ...PERSONA, users: [], teams: undefined } });

    expect(screen.getByText('message.no-one-has-persona')).toBeInTheDocument();
    expect(searchQueryPost).not.toHaveBeenCalled();
    expect(screen.getByTestId('member-picker')).toHaveAttribute(
      'data-open',
      'false'
    );
  });

  it('pages through more people than fit on one page', async () => {
    mockSearch(MEMBERS, 40);
    renderUsers();
    await screen.findByTestId('added-via-alice');

    fireEvent.click(screen.getByRole('button', { name: /next/i }));

    await waitFor(() =>
      expect(searchQueryPost).toHaveBeenLastCalledWith(
        expect.objectContaining({ pageNumber: 2 })
      )
    );
  });

  it('does not blame a search when the assigned team has no one in it', async () => {
    mockSearch([]);
    renderUsers({ persona: { ...PERSONA, users: [] } });

    expect(
      await screen.findByText('message.no-data-available')
    ).toBeInTheDocument();
  });

  it('offers a retry when the people cannot be loaded', async () => {
    (searchQueryPost as jest.Mock).mockRejectedValue(new Error('down'));
    renderUsers();

    expect(
      await screen.findByText('message.something-went-wrong')
    ).toBeInTheDocument();
  });
});
