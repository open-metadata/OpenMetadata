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
import { MemoryDerivation } from '../../../../generated/entity/context/memoryDerivation';
import ProposalStatusBadge from './ProposalStatusBadge';

const derivation = {
  entity: { id: 'term-1', type: 'glossaryTerm' },
  memory: { id: 'memory-1', type: 'contextMemory' },
  evidence: { agent: 'Glossary Agent', confidence: 0.87 },
} as MemoryDerivation;

describe('ProposalStatusBadge', () => {
  it("names the agent, then its confidence, for an agent's proposal", () => {
    render(<ProposalStatusBadge derivation={derivation} source="ai" />);

    const badge = screen.getByTestId('proposal-status-badge');

    expect(badge).toHaveTextContent(
      /label\.proposed-by-proposer.*Glossary Agent.*label\.percent-confidence/
    );
    expect(screen.getByTestId('proposer-agent')).toBeInTheDocument();
  });

  it('names an agent generically when it recorded no name', () => {
    render(<ProposalStatusBadge source="ai" />);

    expect(screen.getByTestId('proposer-agent')).toHaveTextContent(
      'label.ai-agent'
    );
  });

  it('names the proposer generically when no author is known', () => {
    render(<ProposalStatusBadge source="person" />);

    expect(screen.getByTestId('proposer-person')).toHaveTextContent(
      'label.unknown'
    );
  });

  it("shows no confidence for a person's proposal", () => {
    render(<ProposalStatusBadge author="Karthick Sharan" source="person" />);

    const badge = screen.getByTestId('proposal-status-badge');

    expect(badge).toHaveTextContent('Karthick Sharan');
    expect(badge).not.toHaveTextContent('label.percent-confidence');
  });
});
