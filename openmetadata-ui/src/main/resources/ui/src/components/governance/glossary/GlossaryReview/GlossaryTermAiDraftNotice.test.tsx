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
import { MemoryRouter } from 'react-router-dom';
import { EntityType } from '../../../../enums/entity.enum';
import {
  EntityStatus,
  GlossaryTerm,
  ProviderType,
} from '../../../../generated/entity/data/glossaryTerm';
import { mockUserData } from '../../../../mocks/MyDataPage.mock';
import { Task } from '../../../../rest/tasksAPI';
import { GlossaryProposal } from '../../../../utils/GlossaryReview/GlossaryReview.types';
import GlossaryTermAiDraftNotice from './GlossaryTermAiDraftNotice';

const mockDecide = jest.fn();
const mockLoadedProposal: { current?: GlossaryProposal } = {};

jest.mock('../../../../hooks/governance/glossary/useGlossaryProposals', () => ({
  useDecideProposal: jest.fn(() => mockDecide),
  useGlossaryProposal: jest.fn(() => mockLoadedProposal.current),
}));

jest.mock('../../../../hooks/useApplicationStore', () => ({
  useApplicationStore: jest.fn(() => ({ currentUser: mockUserData })),
}));

jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

const derivation = {
  entity: { id: 'term-id', type: 'glossaryTerm' },
  memory: {
    id: 'memory-id',
    type: 'contextMemory',
    name: 'churn',
    displayName: 'Churn memory',
  },
  evidence: {
    agent: 'Glossary Agent',
    confidence: 0.92,
    reasons: ['Defines a recurring customer metric'],
  },
};

const aiDraft = {
  id: 'term-id',
  name: 'churn',
  displayName: 'Churn',
  description: 'Customers who cancel every subscription.',
  glossary: { id: 'glossary-id', type: EntityType.GLOSSARY },
  provider: ProviderType.Automation,
  entityStatus: EntityStatus.Draft,
  updatedAt: Date.now(),
} as GlossaryTerm;

const inReview = { ...aiDraft, entityStatus: EntityStatus.InReview };

const approvalRequest = {
  id: 'task-id',
  about: { fullyQualifiedName: 'Customers.churn', type: 'glossaryTerm' },
  assignees: [{ id: mockUserData.id, name: 'admin', type: 'user' }],
} as unknown as Task;

const renderNotice = (
  props: Partial<Parameters<typeof GlossaryTermAiDraftNotice>[0]> = {}
) =>
  render(<GlossaryTermAiDraftNotice term={aiDraft} {...props} />, {
    wrapper: MemoryRouter,
  });

describe('GlossaryTermAiDraftNotice', () => {
  beforeEach(() => {
    mockDecide.mockReset().mockResolvedValue(true);
    mockLoadedProposal.current = undefined;
  });

  it('shows a compact banner whose reasons open on demand, and approves through the request', async () => {
    const onDecided = jest.fn();
    mockLoadedProposal.current = {
      approvalTask: approvalRequest,
      derivation,
      source: 'ai',
      term: inReview,
    };
    renderNotice({ term: inReview, onDecided });

    expect(screen.getByTestId('ai-generated-term-card')).toBeInTheDocument();
    expect(screen.getByTestId('proposal-confidence')).toHaveTextContent(
      'label.percent-confidence'
    );
    expect(screen.queryByTestId('proposal-evidence')).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('toggle-proposal-evidence'));

    expect(
      screen.getByText('Defines a recurring customer metric')
    ).toBeInTheDocument();
    expect(screen.getByTestId('proposal-source-memory')).toHaveAttribute(
      'href',
      expect.stringContaining('memory=churn')
    );

    await act(async () => {
      fireEvent.click(screen.getByTestId('approve-proposal'));
    });

    expect(mockDecide).toHaveBeenCalledWith(
      mockLoadedProposal.current,
      EntityStatus.Approved,
      undefined
    );
    expect(onDecided).toHaveBeenCalled();
  });

  it('waits for the approval request before anyone decides an AI draft', () => {
    mockLoadedProposal.current = { source: 'ai', term: aiDraft };
    renderNotice();

    expect(screen.getByTestId('ai-generated-term-card')).toBeInTheDocument();
    expect(screen.queryByTestId('approve-proposal')).not.toBeInTheDocument();
    expect(
      screen.getByText('message.waiting-for-approval-request')
    ).toBeInTheDocument();
  });

  it('shows nothing until the proposal and its approval request load', () => {
    renderNotice();

    expect(
      screen.queryByTestId('ai-generated-term-card')
    ).not.toBeInTheDocument();
  });

  it('shows nothing once the term is approved, person-made or viewed as a version', () => {
    mockLoadedProposal.current = { source: 'ai', term: aiDraft };
    const { rerender } = renderNotice({
      term: { ...aiDraft, entityStatus: EntityStatus.Approved },
    });

    expect(
      screen.queryByTestId('ai-generated-term-card')
    ).not.toBeInTheDocument();

    rerender(
      <GlossaryTermAiDraftNotice
        term={{ ...aiDraft, provider: ProviderType.User }}
      />
    );

    expect(
      screen.queryByTestId('ai-generated-term-card')
    ).not.toBeInTheDocument();

    rerender(<GlossaryTermAiDraftNotice isVersionView term={aiDraft} />);

    expect(
      screen.queryByTestId('ai-generated-term-card')
    ).not.toBeInTheDocument();
  });
});
