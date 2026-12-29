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

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import {
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import {
  Effect,
  Operation,
  Policy,
} from '../../../../../../generated/entity/policies/policy';
import { evaluateAccess } from '../../../../../../rest/permissionAPI';
import {
  patchPolicy,
  validateRuleCondition,
} from '../../../../../../rest/rolesAPIV1';
import { PermissionMatrix } from './PermissionMatrix';
import { PolicyRules } from './PolicyRules';
import { validateConditions } from './RuleCondition.utils';

jest.mock('../../../../../../rest/permissionAPI', () => ({
  evaluateAccess: jest.fn(),
}));
jest.mock('../../../../../../rest/rolesAPIV1', () => ({
  getPolicyResources: jest.fn().mockResolvedValue({
    data: [
      {
        name: 'databaseService',
        group: 'Services',
        operations: [
          'EditAll',
          'EditTags',
          'Trigger',
          'Deploy',
          'GenerateToken',
          'AuditLogs',
        ],
      },
      { name: 'table', operations: ['ViewAll', 'EditAll'] },
      { name: 'secret', internal: true },
    ],
  }),
  getPolicyFunctions: jest.fn().mockResolvedValue({
    data: [
      { name: 'isOwner', examples: ['isOwner()'] },
      { name: 'isReviewer' },
    ],
  }),
  patchPolicy: jest.fn(),
  validateRuleCondition: jest.fn(),
}));
jest.mock('../../../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

const policy: Policy = {
  name: 'Finance',
  version: 2,
  id: 'policy-id',
  teams: [{ id: 'team-id', name: 'Paris', type: 'team' }],
  rules: [
    {
      name: 'Read',
      effect: Effect.Allow,
      operations: [Operation.ViewAll],
      resources: ['table'],
    },
  ],
};
const mount = (editName: string, canEdit = true) => {
  const saved = jest.fn();
  render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter>
        <PolicyRules
          canEdit={canEdit}
          editName={editName}
          policy={policy}
          onCancel={jest.fn()}
          onEdit={jest.fn()}
          onSaved={saved}
        />
      </MemoryRouter>
    </QueryClientProvider>
  );

  return saved;
};

describe('inline policy editing', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (evaluateAccess as jest.Mock).mockReset();
  });

  it('does not open a missing or read-only rule for editing', () => {
    mount('Read', false);

    expect(screen.queryByTestId('rule-form')).not.toBeInTheDocument();
    expect(screen.queryByTestId('save-rule')).not.toBeInTheDocument();
  });

  it('does not reuse edits when navigating directly to another rule', async () => {
    const other = {
      ...policy,
      rules: [...policy.rules, { ...policy.rules[0], name: 'Second' }],
    };
    const client = new QueryClient();
    const form = (name: string) => (
      <QueryClientProvider client={client}>
        <MemoryRouter>
          <PolicyRules
            canEdit
            editName={name}
            policy={other}
            onCancel={jest.fn()}
            onEdit={jest.fn()}
            onSaved={jest.fn()}
          />
        </MemoryRouter>
      </QueryClientProvider>
    );
    const view = render(form('Read'));
    fireEvent.change(await screen.findByLabelText(/label.rule-name/), {
      target: { value: 'Unsaved' },
    });
    view.rerender(form('Second'));

    expect(screen.getByLabelText(/label.rule-name/)).toHaveValue('Second');
  });

  it('requires a deliberate action selection before granting access', async () => {
    mount('');
    fireEvent.change(await screen.findByLabelText(/label.rule-name/), {
      target: { value: 'Proposed' },
    });

    expect(screen.getByTestId('save-rule')).toBeDisabled();

    fireEvent.click(
      await screen.findByRole('checkbox', { name: 'label.view' })
    );

    expect(screen.getByTestId('save-rule')).toBeEnabled();
  });

  it('refuses a stale hash rather than editing the first rule', () => {
    mount('Deleted');

    expect(screen.queryByTestId('save-rule')).not.toBeInTheDocument();
    expect(screen.getByTestId('rule-Read')).toBeInTheDocument();
  });

  it('edits in place and retains the form when the API rejects the change', async () => {
    const saved = mount('Read');
    (patchPolicy as jest.Mock)
      .mockRejectedValueOnce(new Error('conflict'))
      .mockResolvedValueOnce(policy);
    fireEvent.change(screen.getByLabelText(/label.rule-name/), {
      target: { value: 'Renamed' },
    });
    fireEvent.click(screen.getByTestId('save-rule'));
    await waitFor(() =>
      expect(patchPolicy).toHaveBeenCalledWith(
        [{ op: 'replace', path: '/rules/0/name', value: 'Renamed' }],
        policy.id
      )
    );

    expect(saved).not.toHaveBeenCalled();
    expect(screen.getByDisplayValue('Renamed')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('save-rule'));
    await waitFor(() => expect(saved).toHaveBeenCalledWith(policy));
  });

  it('summarizes an unfinished split once while keeping both asset pickers editable', () => {
    mount('Read');
    fireEvent.click(screen.getByTestId('asset-scope-any'));
    fireEvent.click(screen.getByTestId('asset-scope-some'));
    fireEvent.click(screen.getByTestId('split-rule'));

    expect(screen.getByTestId('rule-line-0')).toBeInTheDocument();
    expect(screen.getByTestId('rule-line-1')).toBeInTheDocument();
    expect(
      within(screen.getByTestId('rule-Read')).getAllByText(
        /label.access-rule-sentence/
      )
    ).toHaveLength(1);
    expect(screen.getByTestId('save-rule')).toBeDisabled();
  });

  it('adds a service rule and agent companion without granting other types', async () => {
    mount('');
    (validateRuleCondition as jest.Mock).mockResolvedValue({ status: 204 });
    (patchPolicy as jest.Mock).mockResolvedValueOnce(policy);
    fireEvent.change(screen.getByLabelText(/label.rule-name/), {
      target: { value: 'Manage' },
    });
    fireEvent.click(screen.getByTestId('asset-scope-any'));
    fireEvent.click(screen.getByTestId('asset-scope-some'));
    fireEvent.click(
      await screen.findByRole('checkbox', { name: /label.service-plural/ })
    );
    fireEvent.click(screen.getByRole('checkbox', { name: 'label.edit' }));

    expect(
      screen.getByRole('checkbox', { name: 'label.access-agents' })
    ).toBeChecked();

    fireEvent.click(screen.getByTestId('save-rule'));
    await waitFor(() => expect(patchPolicy).toHaveBeenCalled());
    const additions = (patchPolicy as jest.Mock).mock.calls[0][0];

    expect(additions).toEqual([
      {
        op: 'add',
        path: '/rules/1',
        value: expect.objectContaining({
          name: 'Manage',
          resources: ['databaseService'],
          operations: ['EditAll'],
        }),
      },
      {
        op: 'add',
        path: '/rules/2',
        value: expect.objectContaining({
          resources: ['ingestionPipeline'],
          condition: "matchAnyServiceEntityType('databaseService')",
          operations: expect.arrayContaining([
            'EditAll',
            'Create',
            'Trigger',
            'Deploy',
            'Delete',
          ]),
        }),
      },
    ]);
  });

  it('reports rejected expressions without swallowing transport failures', async () => {
    const rules = [{ ...policy.rules[0], condition: 'invalid()' }];
    (validateRuleCondition as jest.Mock)
      .mockRejectedValueOnce({ isAxiosError: true, response: { status: 400 } })
      .mockRejectedValueOnce(new Error('offline'));

    await expect(validateConditions(rules)).resolves.toBe(false);
    await expect(validateConditions(rules)).rejects.toThrow('offline');
  });

  it('validates every newly typed expression before patching', async () => {
    mount('Read');
    (validateRuleCondition as jest.Mock).mockRejectedValueOnce(
      new Error('invalid')
    );
    fireEvent.click(await screen.findByTestId('start-isOwner'));
    fireEvent.click(screen.getByTestId('save-rule'));
    await waitFor(() => expect(validateRuleCondition).toHaveBeenCalled());

    expect(patchPolicy).not.toHaveBeenCalled();
  });

  it('keeps token generation and audit access out of the Run grant', async () => {
    mount('');
    fireEvent.click(screen.getByTestId('asset-scope-any'));
    fireEvent.change(screen.getByLabelText(/label.rule-name/), {
      target: { value: 'RunJobs' },
    });
    fireEvent.click(await screen.findByRole('checkbox', { name: 'label.run' }));
    (patchPolicy as jest.Mock).mockResolvedValueOnce(policy);
    fireEvent.click(screen.getByTestId('save-rule'));
    await waitFor(() =>
      expect(patchPolicy).toHaveBeenCalledWith(
        [
          expect.objectContaining({
            value: expect.objectContaining({
              operations: ['Trigger', 'Deploy'],
            }),
          }),
        ],
        policy.id
      )
    );
  });

  it('keeps edits local on Done and lets the admin reopen them before saving', async () => {
    mount('Read');
    const name = await screen.findByLabelText(/label.rule-name/);
    fireEvent.change(name, { target: { value: 'Local' } });
    fireEvent.click(screen.getByTestId('edit-rule-Read'));

    expect(screen.queryByTestId('rule-form')).not.toBeInTheDocument();
    expect(screen.getByTestId('save-rule')).toBeEnabled();
    expect(patchPolicy).not.toHaveBeenCalled();

    fireEvent.click(screen.getByTestId('edit-rule-Read'));

    expect(screen.getByDisplayValue('Local')).toBeInTheDocument();
  });

  it('limits an action to one field without retaining the broad grant', async () => {
    mount('');
    fireEvent.click(screen.getByTestId('asset-scope-any'));
    fireEvent.change(screen.getByLabelText(/label.rule-name/), {
      target: { value: 'Tags' },
    });
    fireEvent.click(
      await screen.findByRole('checkbox', { name: 'label.edit' })
    );
    fireEvent.click(screen.getByTestId('limit-edit'));

    expect(screen.getByTestId('save-rule')).toBeDisabled();

    fireEvent.click(screen.getByTestId('operation-EditTags'));
    (patchPolicy as jest.Mock).mockResolvedValueOnce(policy);
    fireEvent.click(screen.getByTestId('save-rule'));
    await waitFor(() =>
      expect(patchPolicy).toHaveBeenCalledWith(
        [
          expect.objectContaining({
            value: expect.objectContaining({ operations: ['EditTags'] }),
          }),
        ],
        policy.id
      )
    );
  });

  it('simulates a role assignment to a person only in the draft', async () => {
    mount('Read');
    (evaluateAccess as jest.Mock).mockResolvedValueOnce({
      data: { results: [] },
    });
    fireEvent.click(screen.getByTestId('policy-advanced'));
    fireEvent.change(screen.getByRole('combobox', { name: /label.type/ }), {
      target: { value: 'user' },
    });
    fireEvent.change(screen.getByLabelText(/label.user-plural/), {
      target: { value: 'Asha' },
    });
    fireEvent.click(
      screen.getByRole('checkbox', { name: /label.assign-entity/ })
    );
    fireEvent.click(screen.getByText('label.compare'));
    await waitFor(() => expect(evaluateAccess).toHaveBeenCalled());
    const { draft } = (evaluateAccess as jest.Mock).mock.calls[0][0];

    expect(draft.roles).toEqual([
      { name: 'Preview-Finance', policies: ['Finance'] },
    ]);
    expect(draft.assignments).toEqual([
      { role: 'Preview-Finance', to: { name: 'Asha', type: 'user' } },
    ]);
    expect(patchPolicy).not.toHaveBeenCalled();
  });

  it('compares an unsaved versioned policy and displays member losses, with no writes', async () => {
    mount('Read');
    (evaluateAccess as jest.Mock).mockResolvedValueOnce({
      data: {
        results: [
          {
            principal: { name: 'Paris', type: 'team' },
            check: {
              operation: 'ViewBasic',
              resource: 'table',
              assetFqn: 'db.orders',
            },
            saved: { decision: 'Allow' },
            withDraft: { decision: 'Deny' },
            membersChecked: 200,
            membersTotal: 320,
            members: [
              {
                principal: { name: 'Jia' },
                saved: { decision: 'Allow' },
                withDraft: { decision: 'Deny' },
              },
            ],
          },
        ],
      },
    });
    fireEvent.change(screen.getByLabelText(/label.rule-name/), {
      target: { value: 'Edited' },
    });
    fireEvent.click(screen.getByTestId('policy-advanced'));
    fireEvent.change(screen.getByLabelText(/label.entity-fqn/), {
      target: { value: 'db.orders' },
    });
    fireEvent.click(screen.getByText('label.compare'));

    expect(await screen.findByText(/Jia.*Allow/)).toHaveTextContent(
      'Allow → Deny'
    );
    expect(screen.getByText(/200\/320/)).toBeInTheDocument();
    expect(evaluateAccess).toHaveBeenCalledWith(
      expect.objectContaining({
        principals: [{ name: 'Paris', type: 'team' }],
        checks: [
          { assetFqn: 'db.orders', resource: 'table', operation: 'ViewBasic' },
        ],
        draft: {
          assignments: [],
          roles: [],
          policies: [
            {
              name: 'Finance',
              baseVersion: 2,
              rules: [{ ...policy.rules[0], name: 'Edited' }],
            },
          ],
        },
      }),
      expect.any(AbortSignal)
    );
    expect(patchPolicy).not.toHaveBeenCalled();
  });

  it('opens the partial table edit breakdown for a role and respects closing it', () => {
    const props = {
      rules: policy.rules,
      rows: [
        {
          resource: 'table',
          operation: 'EditTags',
          access: 'Allow',
          policy: 'Tag editors',
        },
        { resource: 'table', operation: 'EditOwners', access: 'NotAllow' },
      ],
    };
    const { rerender } = render(<PermissionMatrix rules={policy.rules} />);
    rerender(<PermissionMatrix {...props} />);

    expect(screen.getByTestId('cell-detail')).toHaveTextContent('Tag editors');

    fireEvent.click(screen.getByRole('button', { name: 'label.close' }));
    rerender(<PermissionMatrix {...props} />);

    expect(screen.queryByTestId('cell-detail')).toBeNull();
  });

  it('shows individual allow and deny evidence behind a partial matrix cell', () => {
    render(
      <PermissionMatrix
        rows={[
          {
            resource: 'table',
            operation: 'ViewBasic',
            access: 'Allow',
            policy: 'Catalog reader',
          },
          {
            resource: 'table',
            operation: 'ViewUsage',
            access: 'Deny',
            policy: 'Private usage',
          },
        ]}
      />
    );
    const button = screen.getByRole('button', {
      name: /label.current-of-total/,
    });
    fireEvent.click(button);

    expect(button).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByTestId('cell-detail')).toHaveTextContent(
      /label.allowed.*Catalog reader.*label.denied.*Private usage/
    );

    fireEvent.click(button);

    expect(screen.queryByTestId('cell-detail')).toBeNull();
  });

  it('shows roles and policies separately when the deciding policies differ', () => {
    const common = { operation: 'EditAll', access: 'Allow', policy: 'Owner' };
    const role = { ...common, resource: 'role' };
    const policy = { ...common, resource: 'policy' };
    const { rerender } = render(<PermissionMatrix rows={[role, policy]} />);

    expect(screen.getAllByRole('rowheader')).toHaveLength(1);

    rerender(
      <PermissionMatrix rows={[role, { ...policy, policy: 'Steward' }]} />
    );

    expect(screen.getAllByRole('rowheader')).toHaveLength(2);
  });
});
