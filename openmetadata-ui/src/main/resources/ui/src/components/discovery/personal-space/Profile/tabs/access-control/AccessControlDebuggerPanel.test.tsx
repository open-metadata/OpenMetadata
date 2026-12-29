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

import { act, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';

jest.mock('../../../../../../rest/permissionAPI', () => ({
  getPermissionDebugInfo: jest.fn().mockResolvedValue({
    data: {
      user: { name: 'john_doe' },
      directRoles: [],
      teamPermissions: [],
      inheritedPermissions: [{ permissionType: 'ADMIN', policies: [] }],
    },
  }),
  evaluatePermission: jest.fn(),
}));

jest.mock('../../../../../../rest/searchAPI', () => ({
  searchQuery: jest.fn().mockResolvedValue({
    hits: {
      hits: [
        {
          _source: { name: 'john_doe', displayName: 'John Doe' },
        },
      ],
    },
  }),
}));

jest.mock('../../../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

jest.mock('../../../../../common/Loader/Loader', () => () => (
  <div data-testid="loader" />
));

import AccessControlDebuggerPanel from './AccessControlDebuggerPanel';

const renderComponent = async () => {
  await act(async () => {
    render(
      <MemoryRouter>
        <AccessControlDebuggerPanel />
      </MemoryRouter>
    );
  });
};

describe('AccessControlDebuggerPanel', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('renders user search section', async () => {
    await renderComponent();

    expect(screen.getByTestId('admin-permission-debugger')).toBeInTheDocument();
  });

  it('prompts for a user before evaluation', async () => {
    await renderComponent();

    const placeholders = screen.getAllByText(
      /select.*user.*first|select-user-first/i
    );

    expect(placeholders.length).toBeGreaterThanOrEqual(1);
  });

  it('lists users before typing and shows the selected admin bypass by keyboard', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    await renderComponent();

    await user.tab();

    expect(
      await screen.findByRole('option', { name: 'John Doe (john_doe)' })
    ).toBeVisible();

    await user.keyboard('{ArrowDown}{Enter}');

    expect(
      await screen.findByText('message.admins-skip-every-policy')
    ).toBeVisible();
    expect(screen.getByText('label.allowed')).toBeVisible();
  });

  it('shows the localized admin reason after evaluating a permission', async () => {
    const { evaluatePermission } = jest.requireMock(
      '../../../../../../rest/permissionAPI'
    );
    evaluatePermission.mockResolvedValueOnce({
      data: {
        user: { name: 'john_doe' },
        allowed: true,
        operation: 'ViewBasic',
        resource: 'table',
        finalDecision: 'ALLOWED',
        summary: {
          totalPoliciesEvaluated: 0,
          totalRulesEvaluated: 0,
          matchingRules: 0,
          allowRules: 0,
          denyRules: 0,
          evaluationTimeMs: 1,
          reasonsForDecision: ['Admins skip every policy'],
        },
        evaluationSteps: [],
      },
    });
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    await renderComponent();
    await user.click(screen.getByRole('combobox'));
    await user.click(
      await screen.findByRole('option', { name: 'John Doe (john_doe)' })
    );
    await user.click(screen.getByRole('button', { name: /label.resource/ }));
    await user.click(await screen.findByRole('option', { name: 'table' }));
    await user.click(screen.getByRole('button', { name: /label.operation/ }));
    await user.click(await screen.findByRole('option', { name: 'ViewBasic' }));
    await user.click(screen.getByTestId('evaluate-permission-button'));

    const result = within(await screen.findByTestId('evaluation-result'));

    expect(result.getByText(/message.admins-skip-every-policy/)).toBeVisible();
    expect(result.getByText('label.allowed')).toHaveClass(
      'tw:text-success-primary'
    );
    expect(
      result.queryByText(/label.evaluation-step-plural/)
    ).not.toBeInTheDocument();
  });

  it('colors the API’s lowercase rule effects in a mixed policy', async () => {
    const { getPermissionDebugInfo } = jest.requireMock(
      '../../../../../../rest/permissionAPI'
    );
    getPermissionDebugInfo.mockResolvedValueOnce({
      data: {
        directRoles: [
          {
            role: { id: 'consumer', name: 'Consumer' },
            policies: [
              {
                policy: { id: 'mixed', name: 'Mixed policy' },
                effect: 'MIXED',
                rules: [
                  {
                    name: 'Read tables',
                    effect: 'allow',
                    operations: ['ViewAll'],
                    resources: ['table'],
                  },
                  {
                    name: 'Block deletes',
                    effect: 'deny',
                    operations: ['Delete'],
                    resources: ['dashboard'],
                  },
                ],
              },
            ],
          },
        ],
      },
    });
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    await renderComponent();
    await user.type(screen.getByRole('combobox'), 'jo');
    await user.click(
      await screen.findByRole('option', { name: 'John Doe (john_doe)' })
    );
    await user.click(
      await screen.findByRole('button', { name: /Mixed policy/ })
    );

    expect(screen.getByText('Read tables')).toHaveClass(
      'tw:text-success-primary'
    );
    expect(screen.getByText('Block deletes')).toHaveClass(
      'tw:text-error-primary'
    );

    for (const text of ['allow', 'ViewAll', 'table']) {
      expect(
        screen.getByText(text, { selector: 'span' }).parentElement
      ).toHaveClass('tw:text-utility-success-700');
    }
    for (const text of ['deny', 'Delete', 'dashboard']) {
      expect(
        screen.getByText(text, { selector: 'span' }).parentElement
      ).toHaveClass('tw:text-utility-error-700');
    }
  });

  it('shows loading instead of the previous users from the keystroke until the search answers', async () => {
    const { searchQuery } = jest.requireMock(
      '../../../../../../rest/searchAPI'
    );
    await renderComponent();
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    await act(async () => {
      await user.type(screen.getByRole('combobox'), 'jo');
      jest.advanceTimersByTime(300);
    });

    expect(
      await screen.findByRole('option', { name: 'John Doe (john_doe)' })
    ).toBeInTheDocument();

    let answerSearch: () => void = () => undefined;
    searchQuery.mockReturnValueOnce(
      new Promise((resolve) => {
        answerSearch = () =>
          resolve({
            hits: {
              hits: [{ _source: { name: 'jane', displayName: 'Jane Roe' } }],
            },
          });
      })
    );
    await act(async () => {
      await user.keyboard('h');
    });

    expect(screen.getByRole('status')).toBeInTheDocument();
    expect(
      screen.queryByRole('option', { name: 'John Doe (john_doe)' })
    ).not.toBeInTheDocument();

    await act(async () => {
      jest.advanceTimersByTime(300);
    });
    await act(async () => answerSearch());

    expect(
      await screen.findByRole('option', { name: 'Jane Roe (jane)' })
    ).toBeInTheDocument();
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });

  it('renders the search and evaluation cards', async () => {
    await renderComponent();

    // Both sections should be present (user search + permission evaluation)
    const container = screen.getByTestId('admin-permission-debugger');

    expect(container).toBeInTheDocument();
    // The component renders at least the user search card and the evaluation card
    expect(container.children.length).toBeGreaterThanOrEqual(2);
  });
});
