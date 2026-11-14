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
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import ProcessMetaForm from './ProcessMetaForm';

const mockSearchDomains = jest.fn();
const mockSearchQuery = jest.fn();

jest.mock('../../../../rest/domainAPI', () => ({
  searchDomains: (...args: unknown[]) => mockSearchDomains(...args),
}));
jest.mock('../../../../rest/searchAPI', () => ({
  searchQuery: (...args: unknown[]) => mockSearchQuery(...args),
}));

const FLAGS = { canEditAll: true, canEditDomains: true, canEditOwners: true };
const NO_HITS = { hits: { hits: [], total: { value: 0 } } };

const renderForm = (
  businessProcess = { name: 'P', id: '1' } as BusinessProcess,
  flags = FLAGS
) => {
  const onUpdate = jest.fn().mockResolvedValue(undefined);
  render(
    <QueryClientProvider client={new QueryClient()}>
      <ProcessMetaForm
        businessProcess={businessProcess}
        counts={{ steps: 4, lanes: 2, dataAssets: 7 }}
        flags={flags}
        onUpdate={onUpdate}
      />
    </QueryClientProvider>
  );

  return onUpdate;
};

const openCombobox = async (testId: string) => {
  const user = userEvent.setup({ delay: null });
  await user.click(within(screen.getByTestId(testId)).getByRole('combobox'));

  return { user, options: await screen.findAllByRole('option') };
};

const openSelect = async (testId: string) => {
  const user = userEvent.setup({ delay: null });
  await user.click(within(screen.getByTestId(testId)).getByRole('button'));

  return { user, options: await screen.findAllByRole('option') };
};

beforeEach(() => {
  mockSearchDomains.mockResolvedValue([
    { id: 'd-1', name: 'Sales', displayName: 'Sales' },
  ]);
  mockSearchQuery.mockResolvedValue(NO_HITS);
});

describe('ProcessMetaForm', () => {
  it('labels the process categories through the translations, not their enum values', async () => {
    renderForm();
    const { options } = await openSelect('process-category');

    expect(options.map((option) => option.textContent)).toEqual([
      'label.none',
      'label.process-category-core',
      'label.process-category-management',
      'label.process-category-supporting',
    ]);
  });

  it('offers the domains of the catalog and stores the one chosen as a reference', async () => {
    const onUpdate = renderForm();
    const { user, options } = await openCombobox('process-domain');

    expect(options.map((option) => option.textContent)).toEqual([
      'label.no-domain',
      'Sales',
    ]);

    await user.click(options[1]);

    expect(onUpdate).toHaveBeenCalledWith({
      domains: [expect.objectContaining({ id: 'd-1', type: 'domain' })],
    });
  });

  it('lists users and teams for the owner and stores the one chosen', async () => {
    mockSearchQuery.mockImplementation(({ searchIndex }) =>
      Promise.resolve({
        hits: {
          hits:
            searchIndex === 'user'
              ? [{ _source: { id: 'u-1', name: 'ana', entityType: 'user' } }]
              : [
                  {
                    _source: { id: 'g-1', name: 'Revenue', entityType: 'team' },
                  },
                ],
          total: { value: 1 },
        },
      })
    );
    const onUpdate = renderForm();
    const { user, options } = await openCombobox('process-owners');

    expect(options.map((option) => option.textContent)).toEqual([
      'label.unassigned',
      'ana',
      'Revenue',
    ]);

    await user.click(options[1]);

    expect(onUpdate).toHaveBeenCalledWith({
      owners: [expect.objectContaining({ id: 'u-1', type: 'user' })],
    });
  });

  it('clears the owner when the unassigned choice is picked', async () => {
    const onUpdate = renderForm({
      name: 'P',
      id: '1',
      owners: [{ id: 'u-1', name: 'ana', type: 'user' }],
    } as BusinessProcess);
    const { user, options } = await openCombobox('process-owners');

    await user.click(options[0]);

    expect(onUpdate).toHaveBeenCalledWith({ owners: [] });
  });

  it('shows the three counts of the process as cards', () => {
    renderForm();

    expect(
      ['steps', 'lanes', 'data-assets'].map(
        (key) => screen.getByTestId(`process-count-${key}`).textContent
      )
    ).toEqual([
      '4label.step-plural',
      '2label.lane-plural',
      '7label.bpmn-data-assets',
    ]);
  });

  it.each([
    [false, [true, true, true]],
    [true, [false, false, false]],
  ])(
    'with canEditAll %s draws the display name, id and description disabled: %j',
    (canEditAll, disabled) => {
      renderForm(undefined, { ...FLAGS, canEditAll });

      expect(
        [
          'label.bpmn-display-name',
          'label.process-id',
          'label.description',
        ].map((name) =>
          screen
            .getByRole('textbox', { name: (text) => text.startsWith(name) })
            .hasAttribute('disabled')
        )
      ).toEqual(disabled);
    }
  );

  it('leaves the domain and owner pickers disabled without permission', () => {
    renderForm(undefined, {
      canEditAll: true,
      canEditDomains: false,
      canEditOwners: false,
    });

    expect(
      within(screen.getByTestId('process-domain')).getByRole('combobox')
    ).toBeDisabled();
    expect(
      within(screen.getByTestId('process-owners')).getByRole('combobox')
    ).toBeDisabled();
  });
});
