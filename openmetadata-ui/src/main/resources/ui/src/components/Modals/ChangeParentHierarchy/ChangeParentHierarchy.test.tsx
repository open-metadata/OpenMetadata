/*
 *  Copyright 2024 Collate.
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
import { act } from 'react';
import { PageType } from '../../../generated/system/ui/page';
import { mockedGlossaryTerms } from '../../../mocks/Glossary.mock';
import {
  checkGlossaryTermMove,
  getGlossaryTermsById,
  moveGlossaryTerm,
} from '../../../rest/glossaryAPI';
import { showInfoToast } from '../../../utils/ToastUtils';
import ChangeParent, {
  MOVE_POLL_INTERVAL_MS,
  MOVE_POLL_MAX_ATTEMPTS,
} from './ChangeParentHierarchy.component';

const mockOnCancel = jest.fn();

const mockProps = {
  selectedData: {
    ...mockedGlossaryTerms[0],
    children: mockedGlossaryTerms[0].children?.map((child) => ({
      id: child.id,
      name: child.name,
      displayName: child.displayName,
      description: child.description,
      fullyQualifiedName: child.fullyQualifiedName,
      type: PageType.GlossaryTerm, // Required field for EntityReference
      deleted: (child as { deleted?: boolean }).deleted || false,
    })),
  },
  onCancel: mockOnCancel,
};

const mockSocket = {
  on: jest.fn(),
  off: jest.fn(),
};

const mockNavigate = jest.fn();

jest.mock('react-router-dom', () => ({
  useNavigate: jest.fn().mockImplementation(() => mockNavigate),
}));

jest.mock('../../../context/WebSocketProvider/WebSocketProvider', () => ({
  useWebSocketConnector: jest.fn(() => ({ socket: mockSocket })),
}));

jest.mock('../../../rest/glossaryAPI', () => ({
  checkGlossaryTermMove: jest
    .fn()
    .mockResolvedValue({ problems: [], total: 0 }),
  getGlossaryTermsById: jest.fn().mockResolvedValue({
    fullyQualifiedName: 'Glossary.term',
    glossary: { id: 'glossary-id', type: 'glossary' },
  }),
  moveGlossaryTerm: jest.fn().mockImplementation(() =>
    Promise.resolve({
      jobId: 'test-job-id',
      message: 'Move operation started',
    })
  ),
}));

// Picking a parent hands the modal a term of the same glossary.
jest.mock('../../common/GlossaryTermPicker/GlossaryTermPicker', () =>
  jest.fn().mockImplementation(({ onChange, ...props }) => (
    <button
      data-testid={props['data-testid']}
      onClick={() =>
        onChange(
          [],
          [
            {
              tagFQN: 'Glossary.Parent',
              entity: {
                id: 'parent-id',
                fullyQualifiedName: 'Glossary.Parent',
                glossary: { id: 'glossary-id', type: 'glossary' },
              },
            },
          ]
        )
      }>
      pick-parent
    </button>
  ))
);

jest.mock('../../../utils/RouterUtils', () => ({
  getGlossaryPath: jest.fn((fqn: string) => `/glossary/${fqn}`),
}));

jest.mock('../../../utils/EntityNameUtils', () => ({
  getEntityName: jest.fn().mockImplementation((obj) => obj.name),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showInfoToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

describe('Test ChangeParentHierarchy modal component', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (checkGlossaryTermMove as jest.Mock).mockResolvedValue({
      problems: [],
      total: 0,
    });
  });

  it('should enable save once the server allows the move', async () => {
    await act(async () => {
      render(<ChangeParent {...mockProps} />);
    });
    await act(async () => {
      fireEvent.click(screen.getByTestId('change-parent-select'));
    });

    expect(checkGlossaryTermMove).toHaveBeenCalledWith(
      mockProps.selectedData.id,
      { id: 'parent-id', type: 'glossaryTerm' }
    );
    expect(screen.getByTestId('save-button')).toBeEnabled();
  });

  it('should list the problems and keep save disabled when the server refuses the move', async () => {
    (checkGlossaryTermMove as jest.Mock).mockResolvedValue({
      problems: [
        { term: 'Glossary.Term', property: 'owner', kind: 'nameClash' },
      ],
      total: 1,
    });
    await act(async () => {
      render(<ChangeParent {...mockProps} />);
    });
    await act(async () => {
      fireEvent.click(screen.getByTestId('change-parent-select'));
    });

    expect(screen.getByTestId('glossary-term-move-problems')).toHaveTextContent(
      'message.glossary-term-move-name-clash'
    );
    expect(screen.getByTestId('save-button')).toBeDisabled();
  });

  it('should keep save enabled when the check itself fails on the server', async () => {
    (checkGlossaryTermMove as jest.Mock).mockRejectedValue({
      response: { status: 500, data: { message: 'boom' } },
    });
    await act(async () => {
      render(<ChangeParent {...mockProps} />);
    });
    await act(async () => {
      fireEvent.click(screen.getByTestId('change-parent-select'));
    });

    expect(
      screen.getByTestId('glossary-term-move-check-error')
    ).toHaveTextContent('boom');
    expect(screen.getByTestId('save-button')).toBeEnabled();
  });

  it('should render the parent picker', async () => {
    await act(async () => {
      render(<ChangeParent {...mockProps} />);
    });

    // The picker loads glossaries and their terms itself.
    expect(screen.getByTestId('change-parent-select')).toBeInTheDocument();
  });

  it('should trigger onCancel button', async () => {
    await act(async () => {
      render(<ChangeParent {...mockProps} />);
    });

    const cancelButton = await screen.findByText('label.cancel');

    expect(cancelButton).toBeInTheDocument();

    fireEvent.click(cancelButton);

    expect(mockOnCancel).toHaveBeenCalled();
  });

  it('should keep save disabled until a parent is selected', async () => {
    await act(async () => {
      render(<ChangeParent {...mockProps} />);
    });

    const submitButton = await screen.findByTestId('save-button');

    expect(submitButton).toHaveTextContent('label.save');
    // No parent picked yet, so there is nothing to move.
    expect(submitButton).toBeDisabled();
  });

  it('should set up websocket listener when move job is created', async () => {
    await act(async () => {
      render(<ChangeParent {...mockProps} />);
    });

    // Component should set up websocket listeners
    expect(mockSocket.on).toHaveBeenCalledWith(
      'moveGlossaryTermChannel',
      expect.any(Function)
    );
  });

  it('should ignore a move completion for a job it did not start', async () => {
    await act(async () => {
      render(<ChangeParent {...mockProps} />);
    });

    const [, onMoveUpdate] = mockSocket.on.mock.calls.find(
      ([channel]) => channel === 'moveGlossaryTermChannel'
    ) as [string, (message: string) => void];

    // The server addresses this channel to the user, so a move finished in any
    // other session of theirs lands here too. Honouring it would navigate this
    // dialog away to a term the user never asked for.
    await act(async () => {
      onMoveUpdate(
        JSON.stringify({
          jobId: 'a-job-this-modal-never-started',
          status: 'COMPLETED',
          message: 'Move completed',
          fullyQualifiedName: 'someone.elses.term',
        })
      );
    });

    expect(mockNavigate).not.toHaveBeenCalled();
    expect(mockOnCancel).not.toHaveBeenCalled();
  });

  it('should close without waiting for a job when the move is held for approval', async () => {
    // An approval workflow holds the move: the server opens a change request and starts no job.
    (moveGlossaryTerm as jest.Mock).mockResolvedValueOnce({
      message: 'Pending approval: change request cr-id',
      entityName: 'term',
    });
    await act(async () => {
      render(<ChangeParent {...mockProps} />);
    });

    await act(async () => {
      fireEvent.click(screen.getByTestId('change-parent-select'));
    });
    await act(async () => {
      fireEvent.click(screen.getByTestId('save-button'));
    });

    expect(moveGlossaryTerm).toHaveBeenCalledWith(
      mockProps.selectedData.id,
      expect.objectContaining({ id: 'parent-id', type: 'glossaryTerm' })
    );
    expect(mockOnCancel).toHaveBeenCalled();
    expect(mockNavigate).not.toHaveBeenCalled();
  });

  it('should wait for the move job when the move is not held', async () => {
    await act(async () => {
      render(<ChangeParent {...mockProps} />);
    });

    await act(async () => {
      fireEvent.click(screen.getByTestId('change-parent-select'));
    });
    await act(async () => {
      fireEvent.click(screen.getByTestId('save-button'));
    });

    expect(moveGlossaryTerm).toHaveBeenCalled();
    // The job runs on the server; the modal stays until its websocket update arrives.
    expect(mockOnCancel).not.toHaveBeenCalled();
    expect(mockNavigate).not.toHaveBeenCalled();
  });

  describe('when the websocket completion event never arrives', () => {
    const submitMove = async () => {
      await act(async () => {
        render(<ChangeParent {...mockProps} />);
      });
      await act(async () => {
        fireEvent.click(screen.getByTestId('change-parent-select'));
      });
      await act(async () => {
        fireEvent.click(screen.getByTestId('save-button'));
      });
    };

    const advancePolls = async (polls: number) => {
      for (let i = 0; i < polls; i++) {
        await act(async () => {
          await jest.advanceTimersByTimeAsync(MOVE_POLL_INTERVAL_MS);
        });
      }
    };

    beforeEach(() => {
      jest.useFakeTimers();
    });

    afterEach(() => {
      jest.useRealTimers();
    });

    it('should finish the move once the term shows up under the new parent', async () => {
      (getGlossaryTermsById as jest.Mock)
        .mockResolvedValueOnce({
          fullyQualifiedName: 'Glossary.term',
          glossary: { id: 'glossary-id', type: 'glossary' },
        })
        .mockResolvedValueOnce({
          fullyQualifiedName: 'Glossary.Parent.term',
          parent: { id: 'parent-id', type: 'glossaryTerm' },
          glossary: { id: 'glossary-id', type: 'glossary' },
        });

      await submitMove();
      await advancePolls(1);

      expect(mockNavigate).not.toHaveBeenCalled();

      await advancePolls(1);

      expect(mockNavigate).toHaveBeenCalledWith(
        '/glossary/Glossary.Parent.term'
      );
    });

    it('should close with a refresh hint when the move outcome cannot be confirmed', async () => {
      await submitMove();

      expect(screen.getByTestId('save-button')).toHaveAttribute(
        'data-loading',
        'true'
      );

      await advancePolls(MOVE_POLL_MAX_ATTEMPTS);

      expect(getGlossaryTermsById).toHaveBeenCalledTimes(
        MOVE_POLL_MAX_ATTEMPTS
      );
      // The move may still be running, so the modal must not offer a second Save.
      expect(showInfoToast).toHaveBeenCalledWith(
        'message.please-refresh-the-page'
      );
      expect(mockOnCancel).toHaveBeenCalled();
      expect(mockNavigate).not.toHaveBeenCalled();
    });

    it('should ignore a poll that resolves after the move was settled and resubmitted', async () => {
      let resolveStalePoll: (term: unknown) => void = jest.fn();
      (getGlossaryTermsById as jest.Mock).mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveStalePoll = resolve;
          })
      );
      await submitMove();
      await advancePolls(1);

      const [, onMoveUpdate] = mockSocket.on.mock.calls.find(
        ([channel]) => channel === 'moveGlossaryTermChannel'
      ) as [string, (message: string) => void];
      await act(async () => {
        onMoveUpdate(
          JSON.stringify({
            jobId: 'test-job-id',
            status: 'FAILED',
            message: '',
            error: 'move failed',
          })
        );
      });
      (moveGlossaryTerm as jest.Mock).mockResolvedValueOnce({
        jobId: 'second-job-id',
        message: 'Move operation started',
      });
      await act(async () => {
        fireEvent.click(screen.getByTestId('save-button'));
      });

      // The first run's fetch lands after the resubmit; it must not settle the second move.
      await act(async () => {
        resolveStalePoll({
          fullyQualifiedName: 'Glossary.Parent.term',
          parent: { id: 'parent-id', type: 'glossaryTerm' },
          glossary: { id: 'glossary-id', type: 'glossary' },
        });
      });

      expect(mockNavigate).not.toHaveBeenCalled();
      expect(moveGlossaryTerm).toHaveBeenCalledTimes(2);
    });

    it('should stop polling once the websocket event arrives', async () => {
      await submitMove();

      const [, onMoveUpdate] = mockSocket.on.mock.calls.find(
        ([channel]) => channel === 'moveGlossaryTermChannel'
      ) as [string, (message: string) => void];
      await act(async () => {
        onMoveUpdate(
          JSON.stringify({
            jobId: 'test-job-id',
            status: 'COMPLETED',
            message: 'Move completed',
            fullyQualifiedName: 'Glossary.Parent.term',
          })
        );
      });
      await advancePolls(MOVE_POLL_MAX_ATTEMPTS);

      expect(getGlossaryTermsById).not.toHaveBeenCalled();
      expect(mockNavigate).toHaveBeenCalledTimes(1);
    });
  });
});
