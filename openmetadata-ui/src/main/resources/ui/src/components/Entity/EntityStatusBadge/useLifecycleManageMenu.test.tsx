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

  it('offers one Change Status entry when the lifecycle allows a move', () => {
    render(
      <Harness
        requests={requests({
          stages: [EntityStatus.Deprecated, EntityStatus.Archived],
        })}
        status={EntityStatus.Approved}
      />
    );

    expect(screen.getAllByRole('button')).toHaveLength(1);
    expect(screen.getByTestId('change-status-button')).toHaveTextContent(
      'Change Status'
    );
  });

  it('offers nothing when the lifecycle allows no move and none is pending', () => {
    render(<Harness requests={requests()} status={EntityStatus.Approved} />);

    expect(screen.queryAllByRole('button')).toHaveLength(0);
  });

  it('opens the dialog with the current status and requests the picked one', async () => {
    const request = jest.fn().mockResolvedValue(true);
    render(
      <Harness
        requests={requests({
          stages: [EntityStatus.Deprecated, EntityStatus.Archived],
          request,
        })}
        status={EntityStatus.InReview}
      />
    );

    await user.click(screen.getByTestId('change-status-button'));

    expect(closeMenu).toHaveBeenCalled();
    expect(
      screen.getByTestId('status-request-current-stage')
    ).toHaveTextContent(EntityStatus.InReview);
    expect(screen.getByTestId('status-request-stage')).toHaveTextContent(
      EntityStatus.Deprecated
    );
    expect(screen.getByTestId('status-request-submit')).toBeDisabled();
    expect(screen.getByTestId('status-request-title')).toHaveTextContent(
      'Request to deprecate this asset'
    );
    expect(screen.getByTestId('status-request-subtitle')).toHaveTextContent(
      'It stays In Review until an approver accepts your request.'
    );

    await user.type(
      screen.getByRole('textbox', { name: /Reason/ }),
      'Replaced by v2'
    );
    await user.click(screen.getByTestId('status-request-submit'));

    expect(request).toHaveBeenCalledWith(
      EntityStatus.Deprecated,
      'Replaced by v2'
    );
  });

  it('requests the status picked from the new status pill', async () => {
    const request = jest.fn().mockResolvedValue(true);
    render(
      <Harness
        requests={requests({
          stages: [EntityStatus.Deprecated, EntityStatus.Archived],
          request,
        })}
        status={EntityStatus.Approved}
      />
    );

    await user.click(screen.getByTestId('change-status-button'));
    await user.click(screen.getByTestId('status-request-stage'));
    await user.click(
      await screen.findByTestId('status-request-stage-archived')
    );

    expect(screen.getByTestId('status-request-stage')).toHaveTextContent(
      EntityStatus.Archived
    );
    expect(screen.getByTestId('status-request-title')).toHaveTextContent(
      'Request to archive this asset'
    );

    await user.type(
      screen.getByRole('textbox', { name: /Reason/ }),
      'No longer used'
    );
    await user.click(screen.getByTestId('status-request-submit'));

    expect(request).toHaveBeenCalledWith(
      EntityStatus.Archived,
      'No longer used'
    );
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
