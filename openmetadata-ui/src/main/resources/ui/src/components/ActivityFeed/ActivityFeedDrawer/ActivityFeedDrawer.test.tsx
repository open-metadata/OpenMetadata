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
import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import ActivityFeedDrawer from './ActivityFeedDrawer';

const mockHideDrawer = jest.fn();
const mockProvider = jest.fn();

jest.mock('../ActivityFeedProvider/ActivityFeedProvider', () => ({
  useActivityFeedProvider: () => mockProvider(),
}));

jest.mock('../ActivityFeedPanel/TaskPanelHeader', () =>
  jest.fn(({ onCancel }) => (
    <button data-testid="task-panel-header" onClick={onCancel}>
      header
    </button>
  ))
);

jest.mock('../../Entity/Task/TaskTab/TaskTabNew.component', () => ({
  TaskTabNew: jest.fn(() => <div data-testid="task-tab" />),
}));

const task = { id: 'task-1', about: { type: 'table' } };

describe('ActivityFeedDrawer', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockProvider.mockReturnValue({
      hideDrawer: mockHideDrawer,
      selectedTask: task,
    });
  });

  it('renders nothing for a conversation or activity, which open in ConversationDrawer', () => {
    mockProvider.mockReturnValue({
      hideDrawer: mockHideDrawer,
      selectedThread: { id: 'thread-1' },
      selectedActivity: { id: 'activity-1' },
    });

    render(<ActivityFeedDrawer open />, { wrapper: MemoryRouter });

    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('renders the task header and body in the drawer panel', async () => {
    render(<ActivityFeedDrawer open />, { wrapper: MemoryRouter });

    const dialog = screen.getByRole('dialog');

    expect(screen.getByTestId('activity-feed-drawer')).toContainElement(dialog);
    expect(screen.getByTestId('task-panel-header')).toBeInTheDocument();
    expect(dialog.querySelector('#feed-panel')).toContainElement(
      await screen.findByTestId('task-tab')
    );
  });

  it('opens a task about no known entity as a table task', async () => {
    const { TaskTabNew } = jest.requireMock(
      '../../Entity/Task/TaskTab/TaskTabNew.component'
    );
    mockProvider.mockReturnValue({
      hideDrawer: mockHideDrawer,
      selectedTask: { id: 'task-1', about: {} },
    });

    render(<ActivityFeedDrawer open />, { wrapper: MemoryRouter });

    await screen.findByTestId('task-tab');

    expect(TaskTabNew).toHaveBeenCalledWith(
      expect.objectContaining({ entityType: 'table' }),
      expect.anything()
    );
  });

  it('hides the drawer on Escape', () => {
    render(<ActivityFeedDrawer open />, { wrapper: MemoryRouter });

    fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Escape' });

    expect(mockHideDrawer).toHaveBeenCalled();
  });

  it('hides the drawer from the header close action', () => {
    render(<ActivityFeedDrawer open />, { wrapper: MemoryRouter });

    fireEvent.click(screen.getByTestId('task-panel-header'));

    expect(mockHideDrawer).toHaveBeenCalled();
  });
});
