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
import { MemoryRouter } from 'react-router-dom';
import { MemoryDerivation } from '../../../../../generated/entity/context/memoryDerivation';
import { Task } from '../../../../../generated/entity/tasks/task';
import { useTermDerivations } from '../../../../../hooks/governance/glossary/useGlossaryProposals';
import TaskAgentEvidence from './TaskAgentEvidence';

jest.mock(
  '../../../../../hooks/governance/glossary/useGlossaryProposals',
  () => ({ useTermDerivations: jest.fn() })
);

const mockUseTermDerivations = useTermDerivations as jest.Mock;

const derivation: MemoryDerivation = {
  entity: { id: 'term-id', type: 'glossaryTerm' },
  memory: { id: 'memory-id', type: 'contextMemory', name: 'churn' },
  evidence: {
    agent: 'Glossary Agent',
    confidence: 0.87,
    reasons: ['Defines a recurring customer metric'],
  },
};

const approval = (overrides: Partial<Task> = {}) =>
  ({
    id: 'task-id',
    about: { id: 'term-id', type: 'glossaryTerm' },
    payload: { proposal: { provider: 'automation', agent: 'Glossary Agent' } },
    ...overrides,
  } as unknown as Task);

const renderEvidence = (task: Task) =>
  render(<TaskAgentEvidence task={task} />, { wrapper: MemoryRouter });

describe('TaskAgentEvidence', () => {
  beforeEach(() => mockUseTermDerivations.mockReturnValue([derivation]));

  it("shows the agent's confidence and reasons on an agent's glossary approval", () => {
    renderEvidence(approval());

    expect(mockUseTermDerivations).toHaveBeenCalledWith(['term-id']);
    expect(screen.getByText('87%')).toBeInTheDocument();
    expect(
      screen.getByText('Defines a recurring customer metric')
    ).toBeInTheDocument();
  });

  it("asks for no evidence on a person's approval", () => {
    renderEvidence(approval({ payload: { proposal: { provider: 'user' } } }));

    expect(mockUseTermDerivations).toHaveBeenCalledWith([]);
    expect(screen.queryByTestId('proposal-evidence')).not.toBeInTheDocument();
  });

  it('asks for no evidence on a task about another entity type', () => {
    renderEvidence(approval({ about: { id: 'table-id', type: 'table' } }));

    expect(mockUseTermDerivations).toHaveBeenCalledWith([]);
    expect(screen.queryByTestId('proposal-evidence')).not.toBeInTheDocument();
  });

  it('shows nothing when the agent recorded no evidence for the term', () => {
    mockUseTermDerivations.mockReturnValue([]);
    renderEvidence(approval());

    expect(screen.queryByTestId('proposal-evidence')).not.toBeInTheDocument();
  });
});
