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
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { EntityStatus } from '../../../generated/entity/data/glossaryTerm';
import { LifecycleRequests } from '../../../hooks/useLifecycleRequests';
import { useEnUsTranslations } from '../../../test/unit/enUsTranslation';
import { useLifecycleManageMenu } from './useLifecycleManageMenu';

const closeMenu = jest.fn();
const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });

// Renders each item as a button, as the manage menu would, plus the modals it opens.
const Harness = ({
  status,
  requests,
}: {
  status: EntityStatus;
  requests: LifecycleRequests;
}) => {
  const { items, modals } = useLifecycleManageMenu(status, requests, closeMenu);

  return (
    <>
      {items.map((item) => (
        <button
          key={item.key}
          onClick={() =>
            item.onClick?.({
              key: item.key,
              keyPath: [item.key],
              domEvent: {
                stopPropagation: jest.fn(),
                preventDefault: jest.fn(),
              },
            })
          }>
          {item.label}
        </button>
      ))}
      {modals}
    </>
  );
};

const requests = (overrides: Partial<LifecycleRequests> = {}) => ({
  stages: [],
  request: jest.fn().mockResolvedValue(true),
  ...overrides,
});

describe('useLifecycleManageMenu', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    useEnUsTranslations();
  });

  it('offers only the stages the lifecycle allows', () => {
    render(
      <Harness
        requests={requests({ stages: [EntityStatus.Deprecated] })}
        status={EntityStatus.Approved}
      />
    );

    expect(screen.getByTestId('request-deprecated-button')).toHaveTextContent(
      'Deprecate'
    );
    expect(screen.getByTestId('request-deprecated-button')).toHaveTextContent(
      'Mark it as no longer recommended. You can restore it later.'
    );
    expect(screen.queryByTestId('request-archived-button')).toBeNull();
  });

  it('offers nothing when the lifecycle allows no move and none is pending', () => {
    render(<Harness requests={requests()} status={EntityStatus.Approved} />);

    expect(screen.queryAllByRole('button')).toHaveLength(0);
  });

  it('reads a move out of an exit as a restore', () => {
    render(
      <Harness
        requests={requests({ stages: [EntityStatus.InReview] })}
        status={EntityStatus.Deprecated}
      />
    );

    expect(screen.getByTestId('request-in-review-button')).toHaveTextContent(
      'Restore to In Review'
    );
  });

  it('opens the request dialog for the picked stage and closes the menu', async () => {
    render(
      <Harness
        requests={requests({
          stages: [EntityStatus.Deprecated, EntityStatus.Archived],
        })}
        status={EntityStatus.Approved}
      />
    );

    await user.click(screen.getByTestId('request-archived-button'));

    expect(closeMenu).toHaveBeenCalled();
    expect(screen.getByTestId('status-request-modal')).toBeInTheDocument();
  });

  it('offers withdrawing only to whoever may withdraw the pending request', async () => {
    const withdraw = jest.fn().mockResolvedValue(undefined);
    const pending = { stage: EntityStatus.Deprecated, taskId: 'task-1' };
    const { rerender } = render(
      <Harness
        requests={requests({ pending })}
        status={EntityStatus.Approved}
      />
    );

    expect(screen.queryByTestId('withdraw-lifecycle-request')).toBeNull();

    rerender(
      <Harness
        requests={requests({ pending, withdraw })}
        status={EntityStatus.Approved}
      />
    );
    await user.click(screen.getByTestId('withdraw-lifecycle-request'));
    await user.click(await screen.findByTestId('save-button'));

    expect(withdraw).toHaveBeenCalled();
  });
});
