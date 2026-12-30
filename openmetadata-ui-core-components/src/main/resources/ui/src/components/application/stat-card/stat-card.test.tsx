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
import { describe, expect, it } from 'vitest';
import { Activity } from '../../../icons';
import { StatCard, statCardTrendDirection } from './stat-card';

describe('StatCard', () => {
  it('renders label, value and description', () => {
    render(
      <StatCard
        data-testid="credits"
        description="vs. previous period"
        label="Credits used"
        value="1,204"
      />
    );

    const card = screen.getByTestId('credits');

    expect(card).toHaveTextContent('Credits used');
    expect(card).toHaveTextContent('1,204');
    expect(card).toHaveTextContent('vs. previous period');
  });

  it('omits icon, trend and description when not provided', () => {
    const { container } = render(<StatCard label="Runs" value={42} />);

    expect(container.querySelector('svg')).not.toBeInTheDocument();
    expect(screen.getByText('42')).toBeInTheDocument();
  });

  it('tone colours the value; neutral stays primary', () => {
    const { rerender } = render(
      <StatCard label="Failures" tone="error" value={3} />
    );

    expect(screen.getByText('3')).toHaveClass('tw:text-utility-error-600');

    rerender(<StatCard label="Failures" value={3} />);

    expect(screen.getByText('3')).toHaveClass('tw:text-primary');
  });

  it('renders the icon tile and the trend pill', () => {
    const { container } = render(
      <StatCard
        icon={Activity}
        label="Credits"
        trend={{ direction: 'up', label: '+12%' }}
        value="1,204"
      />
    );

    expect(container.querySelector('svg')).toBeInTheDocument();
    expect(screen.getByText('+12%')).toBeInTheDocument();
  });

  it('renders children after the description', () => {
    render(
      <StatCard description="of 100" label="Context readiness" value="64">
        <span>readiness bar</span>
      </StatCard>
    );

    const description = screen.getByText('of 100');
    const child = screen.getByText('readiness bar');

    expect(
      description.compareDocumentPosition(child) &
        Node.DOCUMENT_POSITION_FOLLOWING
    ).toBeTruthy();
  });

  it.each([
    [5, 'up'],
    [-5, 'down'],
    [0, 'flat'],
    [null, 'flat'],
    [undefined, 'flat'],
  ] as const)('statCardTrendDirection(%s) is %s', (delta, direction) => {
    expect(statCardTrendDirection(delta)).toBe(direction);
  });
});
