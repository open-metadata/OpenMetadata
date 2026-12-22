/*
 *  Copyright 2025 Collate.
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
import { MemoryRouter } from 'react-router-dom';
import { CustomizeEntityType } from '../../../constants/Customize.constants';
import { EntityTabs, EntityType } from '../../../enums/entity.enum';
import { Topic } from '../../../generated/entity/data/topic';
import { PageType } from '../../../generated/system/ui/page';
import { useChangeSummary } from '../../../hooks/useChangeSummary';
import { updateColumnByFQN } from '../../../rest/tableAPI';
import { updateWidgetHeightRecursively } from '../../../utils/CustomizePage/CustomizePageWidgetUtils';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
import ConversationDrawer from '../../activity-feed/ConversationDrawer/ConversationDrawer';
import ActivityThreadPanel from '../../ActivityFeed/ActivityThreadPanel/ActivityThreadPanel';
import { useGenericContext } from './GenericContext';
import { GenericProvider } from './GenericProvider';

jest.mock('../../../hooks/useCustomPages', () => ({
  useCustomPages: jest.fn().mockImplementation(() => ({
    customizedPage: {
      pageType: PageType.Table,
      tabs: [],
    },
  })),
}));

jest.mock('../../../hooks/useChangeSummary', () => ({
  useChangeSummary: jest.fn().mockImplementation(() => ({
    changeSummary: {},
  })),
}));

jest.mock('../../../hooks/useEntityRules', () => ({
  useEntityRules: jest.fn().mockImplementation(() => ({
    entityRules: {
      canAddMultipleUserOwners: true,
      canAddMultipleTeamOwner: true,
    },
  })),
}));

jest.mock('react-router-dom', () => {
  const actual = jest.requireActual('react-router-dom');

  return {
    ...actual,
    useParams: jest.fn().mockImplementation(() => ({ tab: EntityTabs.SCHEMA })),
  };
});

jest.mock('../../../utils/CustomizePage/CustomizePageWidgetUtils', () => ({
  getLayoutFromCustomizedPage: jest.fn().mockImplementation(() => []),
  updateWidgetHeightRecursively: jest.fn(),
}));

jest.mock('../../../rest/tableAPI', () => ({
  updateColumnByFQN: jest.fn(),
}));

jest.mock(
  '../../Database/ColumnDetailPanel/ColumnDetailPanel.component',
  () => ({
    ColumnDetailPanel: jest
      .fn()
      .mockImplementation(({ onColumnFieldUpdate }) => (
        <button
          onClick={() =>
            onColumnFieldUpdate('kafka.orders.order_id', {
              extension: { owner: 'payments' },
            })
          }>
          Save Field Property
        </button>
      )),
  })
);

jest.mock('../../activity-feed/ConversationDrawer/ConversationDrawer', () => ({
  __esModule: true,
  default: jest.fn().mockImplementation(() => <div>ConversationDrawer</div>),
}));

jest.mock('../../ActivityFeed/ActivityThreadPanel/ActivityThreadPanel', () => ({
  __esModule: true,
  default: jest.fn().mockImplementation(() => <div>ActivityThreadPanel</div>),
}));

let mockIsAiMode = false;

jest.mock('../../../hooks/useAppMode', () => ({
  useIsAiMode: () => mockIsAiMode,
}));

// Test component that uses the context
const TestComponent = () => {
  const context = useGenericContext();

  return (
    <div>
      <div data-testid="context-data">{JSON.stringify(context.data)}</div>
      <button onClick={() => context.onThreadLinkSelect('test-link')}>
        Open Thread
      </button>
      <button onClick={() => context.updateWidgetHeight('widget-id', 100)}>
        Update Widget Height
      </button>
      <button
        onClick={() =>
          context.onColumnFieldUpdate(
            'kafka.orders.order_id',
            { extension: { owner: 'inline' } },
            true
          )
        }>
        Save Inline Property
      </button>
    </div>
  );
};

describe('GenericProvider', () => {
  const mockData = {
    id: '123',
    name: 'Test Entity',
  };

  const defaultProps = {
    data: mockData,
    type: EntityType.TABLE as CustomizeEntityType,
    onUpdate: jest.fn(),
    permissions: DEFAULT_ENTITY_PERMISSION,
  };

  const orderIdField = {
    name: 'order_id',
    dataType: 'STRING',
    fullyQualifiedName: 'kafka.orders.order_id',
  };
  const topic = {
    id: 'topic-id',
    name: 'orders',
    fullyQualifiedName: 'kafka.orders',
    messageSchema: { schemaFields: [orderIdField] },
  } as Topic;

  beforeEach(() => {
    mockIsAiMode = false;
  });

  it('saves a topic schema field through the column API and syncs the topic locally', async () => {
    const onEntitySync = jest.fn();
    const onUpdate = jest.fn();
    (updateColumnByFQN as jest.Mock).mockResolvedValue({
      ...orderIdField,
      extension: { owner: 'payments' },
    });

    render(
      <MemoryRouter>
        <GenericProvider
          {...defaultProps}
          data={topic}
          type={EntityType.TOPIC as CustomizeEntityType}
          onEntitySync={onEntitySync}
          onUpdate={onUpdate}>
          <TestComponent />
        </GenericProvider>
      </MemoryRouter>
    );

    const saveButton = await screen.findByText('Save Field Property');
    await act(async () => {
      fireEvent.click(saveButton);
    });

    expect(updateColumnByFQN).toHaveBeenCalledWith(
      'kafka.orders.order_id',
      { extension: { owner: 'payments' } },
      EntityType.TOPIC
    );
    expect(onEntitySync).toHaveBeenCalledWith(
      expect.objectContaining({
        messageSchema: {
          schemaFields: [
            expect.objectContaining({ extension: { owner: 'payments' } }),
          ],
        },
      })
    );
    expect(onUpdate).not.toHaveBeenCalled();
  });

  it('gives page cells the same column-field save through the context', async () => {
    const onEntitySync = jest.fn();
    (updateColumnByFQN as jest.Mock).mockResolvedValue({
      ...orderIdField,
      extension: { owner: 'inline' },
    });

    render(
      <MemoryRouter>
        <GenericProvider
          {...defaultProps}
          data={topic}
          type={EntityType.TOPIC as CustomizeEntityType}
          onEntitySync={onEntitySync}>
          <TestComponent />
        </GenericProvider>
      </MemoryRouter>
    );

    await act(async () => {
      fireEvent.click(screen.getByText('Save Inline Property'));
    });

    expect(updateColumnByFQN).toHaveBeenCalledWith(
      'kafka.orders.order_id',
      { extension: { owner: 'inline' } },
      EntityType.TOPIC
    );
    expect(onEntitySync).toHaveBeenCalledWith(
      expect.objectContaining({
        messageSchema: {
          schemaFields: [
            expect.objectContaining({ extension: { owner: 'inline' } }),
          ],
        },
      })
    );
  });

  it('should render children and provide context values', () => {
    render(
      <MemoryRouter>
        <GenericProvider {...defaultProps}>
          <TestComponent />
        </GenericProvider>
      </MemoryRouter>
    );

    expect(screen.getByTestId('context-data')).toHaveTextContent(
      JSON.stringify(mockData)
    );
  });

  it.each([
    [false, 'ActivityThreadPanel', ActivityThreadPanel],
    [true, 'ConversationDrawer', ConversationDrawer],
  ])(
    'opens a thread link (AI mode: %s) in %s',
    async (isAiMode, name, drawer) => {
      mockIsAiMode = isAiMode;
      render(
        <MemoryRouter>
          <GenericProvider {...defaultProps}>
            <TestComponent />
          </GenericProvider>
        </MemoryRouter>
      );

      // Initially, thread panel should not be visible
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument();

      // Open thread panel
      fireEvent.click(screen.getByText('Open Thread'));

      expect(await screen.findByText(name)).toBeInTheDocument();
      expect(drawer).toHaveBeenCalledWith(
        expect.objectContaining({
          open: true,
          threadLink: 'test-link',
        }),
        {}
      );
      expect(
        screen.queryByText(
          isAiMode ? 'ActivityThreadPanel' : 'ConversationDrawer'
        )
      ).not.toBeInTheDocument();
    }
  );

  it('should update context values when props change', () => {
    const { rerender } = render(
      <MemoryRouter>
        <GenericProvider {...defaultProps}>
          <TestComponent />
        </GenericProvider>
      </MemoryRouter>
    );

    const updatedData = { ...mockData, name: 'Updated Name' };
    rerender(
      <MemoryRouter>
        <GenericProvider {...defaultProps} data={updatedData}>
          <TestComponent />
        </GenericProvider>
      </MemoryRouter>
    );

    expect(screen.getByTestId('context-data')).toHaveTextContent(
      JSON.stringify(updatedData)
    );
  });

  it('should request the change summary of the entity', () => {
    render(
      <MemoryRouter>
        <GenericProvider {...defaultProps}>
          <TestComponent />
        </GenericProvider>
      </MemoryRouter>
    );

    expect(useChangeSummary).toHaveBeenLastCalledWith(
      EntityType.TABLE,
      mockData.id,
      { limit: 1000 }
    );
  });

  it('should handle version view mode', () => {
    render(
      <MemoryRouter>
        <GenericProvider
          {...defaultProps}
          isVersionView
          currentVersionData={mockData}>
          <TestComponent />
        </GenericProvider>
      </MemoryRouter>
    );

    expect(screen.getByTestId('context-data')).toBeInTheDocument();
  });

  it('should handle update widget height', () => {
    const { rerender } = render(
      <MemoryRouter>
        <GenericProvider {...defaultProps}>
          <TestComponent />
        </GenericProvider>
      </MemoryRouter>
    );

    const updatedData = { ...mockData, name: 'Updated Name' };
    rerender(
      <MemoryRouter>
        <GenericProvider {...defaultProps} data={updatedData}>
          <TestComponent />
        </GenericProvider>
      </MemoryRouter>
    );

    fireEvent.click(screen.getByText('Update Widget Height'));

    expect(updateWidgetHeightRecursively).toHaveBeenCalledWith(
      'widget-id',
      100,
      []
    );

    expect(screen.getByTestId('context-data')).toHaveTextContent(
      JSON.stringify(updatedData)
    );
  });
});
