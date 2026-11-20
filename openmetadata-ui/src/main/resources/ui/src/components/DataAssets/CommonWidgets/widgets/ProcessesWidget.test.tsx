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
import { screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { DetailPageWidgetKeys } from '../../../../enums/CustomizeDetailPage.enum';
import { EntityType } from '../../../../enums/entity.enum';
import { getBusinessProcessesLinkedTo } from '../../../../rest/businessProcessAPI';
import { renderWithQueryClient } from '../../../../test/unit/test-utils';
import { useGenericContext } from '../../../Customization/GenericProvider/GenericContext';
import { ProcessesWidget } from './ProcessesWidget';

jest.mock('../../../Customization/GenericProvider/GenericContext');
jest.mock('../../../../rest/businessProcessAPI', () => ({
  getBusinessProcessesLinkedTo: jest.fn(),
}));

const renderWidget = () =>
  renderWithQueryClient(
    <MemoryRouter>
      <ProcessesWidget
        showTaskHandler
        entityType={EntityType.TABLE}
        widgetConfig={{
          i: DetailPageWidgetKeys.PROCESSES,
          x: 0,
          y: 0,
          w: 1,
          h: 1,
        }}
      />
    </MemoryRouter>
  );

describe('ProcessesWidget', () => {
  beforeEach(() => {
    (useGenericContext as jest.Mock).mockReturnValue({ data: { id: 't-1' } });
  });

  it('lists each process with its steps and their access, and links to the process', async () => {
    (getBusinessProcessesLinkedTo as jest.Mock).mockResolvedValue({
      total: 1,
      data: [
        {
          businessProcess: {
            id: 'pm-1',
            type: 'businessProcess',
            name: 'orders-flow',
            fullyQualifiedName: 'orders-flow',
          },
          elementIds: ['Task_1', 'Task_2'],
          stepCount: 3,
          steps: [
            { id: 'Task_1', name: 'Load orders', access: 'reads' },
            { id: 'Task_2', access: 'writes' },
          ],
        },
      ],
    });

    renderWidget();

    const usage = await screen.findByTestId('process-usage-pm-1');

    expect(getBusinessProcessesLinkedTo).toHaveBeenCalledWith('table', 't-1');
    expect(usage).toHaveTextContent('orders-flow');
    expect(usage).toHaveTextContent('Load orders · label.reads');
    expect(usage).toHaveTextContent('Task_2 · label.writes');
    expect(usage).toHaveTextContent('label.plus-count-more');
    expect(screen.getByRole('link', { name: 'orders-flow' })).toHaveAttribute(
      'href',
      '/businessProcess/orders-flow?step=Task_1'
    );
  });

  it('shows a badge for each access of one element without a duplicate key', async () => {
    const consoleError = jest
      .spyOn(console, 'error')
      .mockImplementation(() => undefined);
    (getBusinessProcessesLinkedTo as jest.Mock).mockResolvedValue({
      total: 1,
      data: [
        {
          businessProcess: {
            id: 'pm-1',
            type: 'businessProcess',
            name: 'orders-flow',
            fullyQualifiedName: 'orders-flow',
          },
          elementIds: ['Task_1'],
          stepCount: 2,
          steps: [
            { id: 'Task_1', name: 'Check order', access: 'reads' },
            { id: 'Task_1', name: 'Check order', access: 'writes' },
          ],
        },
      ],
    });

    renderWidget();

    const usage = await screen.findByTestId('process-usage-pm-1');

    expect(usage).toHaveTextContent('Check order · label.reads');
    expect(usage).toHaveTextContent('Check order · label.writes');
    expect(
      consoleError.mock.calls.filter(([message]) =>
        String(message).includes('same key')
      )
    ).toEqual([]);

    consoleError.mockRestore();
  });

  it('says so when no process links to the asset', async () => {
    (getBusinessProcessesLinkedTo as jest.Mock).mockResolvedValue({
      total: 0,
      data: [],
    });

    renderWidget();

    await waitFor(() =>
      expect(screen.getByTestId('processes-widget')).toHaveTextContent(
        'message.business-process-widget-empty'
      )
    );

    expect(screen.getByTestId('processes-widget')).toHaveTextContent(
      'label.used-in-business-processes'
    );
  });
});
