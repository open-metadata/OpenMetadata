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

const optionNamed = (options: HTMLElement[], name: string) => {
  const found = options.find((option) => option.textContent === name);
  if (!found) {
    throw new Error(`no option ${name}`);
  }

  return found;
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

  it('shows an editor the display name, id and description as inputs', () => {
    renderForm({
      name: 'Order',
      id: '1',
      displayName: 'Order to cash',
      description: 'Sells things',
    } as BusinessProcess);

    expect(
      screen
        .getAllByRole('textbox')
        .map((box) => (box as HTMLInputElement).value)
    ).toEqual(['Order to cash', 'Order', 'Sells things']);
  });

  it('keeps browser history out of the display name and id', () => {
    renderForm({
      name: 'Order',
      id: '1',
      displayName: 'Order to cash',
    } as BusinessProcess);
    const [displayName, id] = screen.getAllByRole('textbox');

    expect(
      [displayName, id].map((box) => box.getAttribute('autocomplete'))
    ).toEqual(['off', 'off']);
  });

  it('shows a viewer the display name, id and description as plain text, with no textbox', () => {
    renderForm(
      {
        name: 'Order',
        id: '1',
        displayName: 'Order to cash',
        description: 'Sells things',
      } as BusinessProcess,
      { ...FLAGS, canEditAll: false }
    );

    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    expect(screen.getByTestId('process-display-name')).toHaveTextContent(
      'Order to cash'
    );
    expect(screen.getByTestId('process-name')).toHaveTextContent('Order');
    expect(screen.getByTestId('process-description')).toHaveTextContent(
      'Sells things'
    );
  });

  it('shows the domain, type and owner as plain text without permission', () => {
    renderForm(
      {
        name: 'P',
        id: '1',
        processCategory: 'Core',
        domains: [{ id: 'd-1', name: 'Sales', type: 'domain' }],
        owners: [{ id: 'u-1', name: 'ana', type: 'user' }],
      } as BusinessProcess,
      { canEditAll: false, canEditDomains: false, canEditOwners: false }
    );

    expect(screen.queryByRole('combobox')).not.toBeInTheDocument();
    expect(screen.getByTestId('process-domain')).toHaveTextContent('Sales');
    expect(screen.getByTestId('process-category')).toHaveTextContent(
      'label.process-category-core'
    );
    expect(screen.getByTestId('process-owners')).toHaveTextContent('ana');
  });

  describe('with two owners', () => {
    const TWO_OWNERS = {
      name: 'P',
      id: '1',
      owners: [
        { id: 'u-1', name: 'ana', type: 'user' },
        { id: 'u-2', name: 'bo', type: 'user' },
      ],
    } as BusinessProcess;

    it('names the other owner in the hint', () => {
      renderForm(TWO_OWNERS);

      expect(screen.getByText('message.bpmn-other-owners')).toBeInTheDocument();
    });

    it('replaces only the primary owner when another is chosen', async () => {
      mockSearchQuery.mockImplementation(({ searchIndex }) =>
        Promise.resolve({
          hits: {
            hits:
              searchIndex === 'user'
                ? [{ _source: { id: 'u-3', name: 'cy', entityType: 'user' } }]
                : [],
            total: { value: 1 },
          },
        })
      );
      const onUpdate = renderForm(TWO_OWNERS);
      const { user, options } = await openCombobox('process-owners');

      await user.click(optionNamed(options, 'cy'));

      expect(onUpdate).toHaveBeenCalledWith({
        owners: [
          expect.objectContaining({ id: 'u-3' }),
          expect.objectContaining({ id: 'u-2' }),
        ],
      });
    });

    it('keeps the other owner once when the primary is made unassigned', async () => {
      const onUpdate = renderForm(TWO_OWNERS);
      const { user, options } = await openCombobox('process-owners');

      await user.click(options[0]);

      expect(onUpdate).toHaveBeenCalledWith({
        owners: [expect.objectContaining({ id: 'u-2' })],
      });
    });

    it('does not repeat the other owner when it is chosen as the primary', async () => {
      mockSearchQuery.mockImplementation(({ searchIndex }) =>
        Promise.resolve({
          hits: {
            hits:
              searchIndex === 'user'
                ? [{ _source: { id: 'u-2', name: 'bo', entityType: 'user' } }]
                : [],
            total: { value: 1 },
          },
        })
      );
      const onUpdate = renderForm(TWO_OWNERS);
      const { user, options } = await openCombobox('process-owners');

      await user.click(optionNamed(options, 'bo'));

      expect(onUpdate).toHaveBeenCalledWith({
        owners: [expect.objectContaining({ id: 'u-2' })],
      });
    });
  });
});
