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
import { act, fireEvent, render, screen } from '@testing-library/react';
import { EntityType } from '../../enums/entity.enum';
import {
  TaskRequestDrawerProps,
  TaskRequestKind,
  TaskRequestMode,
  TaskRequestTarget,
} from './TaskRequestDrawer.interface';
import { useTaskRequestDrawer } from './useTaskRequestDrawer';

const mockMount = jest.fn();

jest.mock('./TaskRequestDrawer', () => {
  const { useEffect } = jest.requireActual('react');

  return ({ target, open, onClose }: TaskRequestDrawerProps) => {
    useEffect(() => mockMount(target.entityFqn), [target.entityFqn]);

    return (
      <div data-open={String(open)} data-testid="drawer">
        {target.entityFqn}
        <button data-testid="close" onClick={onClose} />
      </div>
    );
  };
});

const target = (entityFqn: string): TaskRequestTarget => ({
  kind: TaskRequestKind.Description,
  mode: TaskRequestMode.Request,
  entityType: EntityType.TABLE,
  entityFqn,
});

const Opener = () => {
  const { openTaskRequest, taskRequestDrawer } = useTaskRequestDrawer();

  return (
    <>
      <button
        data-testid="open-a"
        onClick={() => openTaskRequest(target('a'))}
      />
      <button
        data-testid="open-b"
        onClick={() => openTaskRequest(target('b'))}
      />
      {taskRequestDrawer}
    </>
  );
};

describe('useTaskRequestDrawer', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('renders nothing until a task request is opened', () => {
    render(<Opener />);

    expect(screen.queryByTestId('drawer')).not.toBeInTheDocument();
  });

  it('opens the drawer for the target and keeps it mounted closed after close', async () => {
    render(<Opener />);

    await act(async () => {
      fireEvent.click(screen.getByTestId('open-a'));
    });

    const drawer = await screen.findByTestId('drawer');

    expect(drawer).toHaveTextContent('a');
    expect(drawer).toHaveAttribute('data-open', 'true');

    await act(async () => {
      fireEvent.click(screen.getByTestId('close'));
    });

    expect(screen.getByTestId('drawer')).toHaveAttribute('data-open', 'false');
  });

  it('remounts the drawer for every open', async () => {
    render(<Opener />);

    await act(async () => {
      fireEvent.click(screen.getByTestId('open-a'));
    });
    await screen.findByTestId('drawer');
    await act(async () => {
      fireEvent.click(screen.getByTestId('close'));
    });
    await act(async () => {
      fireEvent.click(screen.getByTestId('open-b'));
    });

    expect(screen.getByTestId('drawer')).toHaveTextContent('b');
    expect(mockMount.mock.calls).toEqual([['a'], ['b']]);
  });
});
