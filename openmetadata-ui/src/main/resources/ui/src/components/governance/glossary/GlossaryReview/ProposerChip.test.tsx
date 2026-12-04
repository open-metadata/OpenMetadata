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
import ProposerChip from './ProposerChip';

describe('ProposerChip', () => {
  it("shows a person's initials beside their name", () => {
    render(<ProposerChip name="Karthick Sharan" source="person" />);

    const chip = screen.getByTestId('proposer-person');

    expect(chip).toHaveTextContent('KS');
    expect(chip).toHaveTextContent('Karthick Sharan');
  });

  it("shows the agent icon and the agent's own name", () => {
    render(<ProposerChip name="Glossary Agent" source="ai" />);

    const chip = screen.getByTestId('proposer-agent');

    expect(chip).toHaveTextContent('Glossary Agent');
    expect(chip.querySelector('svg')).toBeInTheDocument();
  });

  it('names an agent generically when it recorded no name', () => {
    render(<ProposerChip source="ai" />);

    expect(screen.getByTestId('proposer-agent')).toHaveTextContent(
      'label.ai-agent'
    );
  });
});
