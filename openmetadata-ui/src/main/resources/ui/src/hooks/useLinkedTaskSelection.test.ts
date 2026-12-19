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
import { act, renderHook, waitFor } from '@testing-library/react';
import { Task } from '../rest/tasksAPI';
import { useLinkedTaskSelection } from './useLinkedTaskSelection';

const mockGetTaskById = jest.fn();

jest.mock('../rest/tasksAPI', () => ({
  getTaskById: (...args: unknown[]) => mockGetTaskById(...args),
}));

const tasks = [{ id: 'first' }, { id: 'request' }] as Task[];

interface Props {
  linkedTaskId?: string;
  taskList: Task[];
  selectedTask?: Task;
  isLoading: boolean;
}

const renderSelection = (initialProps: Props) => {
  const onTaskClick = jest.fn();
  const view = renderHook(
    (props: Props) => useLinkedTaskSelection({ ...props, onTaskClick }),
    { initialProps }
  );

  return { ...view, onTaskClick };
};

describe('useLinkedTaskSelection', () => {
  it('selects nothing while the list loads, then the linked task on the loaded page', () => {
    const { onTaskClick, rerender } = renderSelection({
      linkedTaskId: 'request',
      taskList: [],
      isLoading: true,
    });

    expect(onTaskClick).not.toHaveBeenCalled();

    rerender({ linkedTaskId: 'request', taskList: tasks, isLoading: false });

    expect(mockGetTaskById).not.toHaveBeenCalled();
    expect(onTaskClick).toHaveBeenCalledTimes(1);
    expect(onTaskClick).toHaveBeenCalledWith(tasks[1]);
  });

  it('selects the first task when no task is linked', () => {
    const { onTaskClick } = renderSelection({
      taskList: tasks,
      isLoading: false,
    });

    expect(onTaskClick).toHaveBeenCalledWith(tasks[0]);
  });

  it('loads a linked task that is not on the page and reports it as shown', async () => {
    const offPage = { id: 'off-page' } as Task;
    mockGetTaskById.mockResolvedValueOnce({ data: offPage });
    const { onTaskClick, rerender, result } = renderSelection({
      linkedTaskId: 'off-page',
      taskList: tasks,
      isLoading: false,
    });

    await waitFor(() => expect(onTaskClick).toHaveBeenLastCalledWith(offPage));

    rerender({
      linkedTaskId: 'off-page',
      taskList: tasks,
      selectedTask: offPage,
      isLoading: false,
    });

    expect(result.current.isLinkedTaskShown()).toBe(true);

    rerender({
      linkedTaskId: 'off-page',
      taskList: tasks,
      selectedTask: tasks[0],
      isLoading: false,
    });

    expect(result.current.isLinkedTaskShown()).toBe(false);
  });

  it('drops a linked task that arrives after the user picked another', async () => {
    let resolveTask: (value: { data: Task }) => void = (_value) => undefined;
    const pending = new Promise<{ data: Task }>((resolve) => {
      resolveTask = resolve;
    });
    mockGetTaskById.mockReturnValueOnce(pending);
    const { onTaskClick, result } = renderSelection({
      linkedTaskId: 'off-page',
      taskList: tasks,
      isLoading: false,
    });

    act(() => result.current.pickTask(tasks[1]));
    await act(async () => {
      resolveTask({ data: { id: 'off-page' } as Task });
      await pending;
    });

    expect(onTaskClick).toHaveBeenLastCalledWith(tasks[1]);
    expect(onTaskClick).not.toHaveBeenCalledWith({ id: 'off-page' });
  });

  it('drops a linked task that arrives after the link moved to a listed task', async () => {
    let resolveTask: (value: { data: Task }) => void = (_value) => undefined;
    const pending = new Promise<{ data: Task }>((resolve) => {
      resolveTask = resolve;
    });
    mockGetTaskById.mockReturnValueOnce(pending);
    const { onTaskClick, rerender } = renderSelection({
      linkedTaskId: 'off-page',
      taskList: tasks,
      isLoading: false,
    });

    rerender({ linkedTaskId: 'request', taskList: tasks, isLoading: false });

    expect(onTaskClick).toHaveBeenLastCalledWith(tasks[1]);

    await act(async () => {
      resolveTask({ data: { id: 'off-page' } as Task });
      await pending;
    });

    expect(onTaskClick).toHaveBeenLastCalledWith(tasks[1]);
    expect(onTaskClick).not.toHaveBeenCalledWith({ id: 'off-page' });
  });
});
