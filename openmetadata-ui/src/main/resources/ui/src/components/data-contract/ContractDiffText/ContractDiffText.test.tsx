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
import ContractDiffText from './ContractDiffText';

describe('ContractDiffText', () => {
  it('renders the value as is outside a comparison', () => {
    const { container } = render(<ContractDiffText value="NOT_NULL" />);

    expect(container).toHaveTextContent('NOT_NULL');
    expect(screen.queryByTestId('diff-added')).not.toBeInTheDocument();
    expect(screen.queryByTestId('diff-removed')).not.toBeInTheDocument();
  });

  it('renders an unchanged value without marks', () => {
    render(<ContractDiffText previousValue="08:00" value="08:00" />);

    expect(screen.getByText('08:00')).toBeInTheDocument();
    expect(screen.queryByTestId('diff-added')).not.toBeInTheDocument();
  });

  it('marks a whole value that was added or removed', () => {
    const { rerender } = render(
      <ContractDiffText status="added" value="country" />
    );

    expect(screen.getByTestId('diff-added')).toHaveTextContent('country');

    rerender(<ContractDiffText status="removed" value="country" />);

    expect(screen.getByTestId('diff-removed')).toHaveTextContent('country');
  });

  it('swaps whole tokens, keeping punctuation inside them', () => {
    const { container } = render(
      <ContractDiffText
        previousValue="scheduled for 09:00 each day"
        value="scheduled for 08:00 each day"
      />
    );

    expect(screen.getByTestId('diff-removed')).toHaveTextContent('09:00');
    expect(screen.getByTestId('diff-added')).toHaveTextContent('08:00');
    expect(container).toHaveTextContent('scheduled for 09:0008:00 each day');
  });

  it('marks an empty previous value as fully replaced', () => {
    render(<ContractDiffText previousValue="" value="NOT_NULL" />);

    expect(screen.getByTestId('diff-added')).toHaveTextContent('NOT_NULL');
    expect(screen.queryByTestId('diff-removed')).not.toBeInTheDocument();
  });
});
