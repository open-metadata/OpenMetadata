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
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { Table } from '../../../icons';
import { ContextCard } from './context-card';
import { ContextHoverCard } from './context-hover-card';

const advance = (ms: number) => act(() => vi.advanceTimersByTime(ms));

const renderHoverCard = () =>
  render(
    <ContextHoverCard
      card={
        <>
          <ContextCard.Header icon={Table} title="dim_address_clean" />
          <ContextCard.Description text="Cleaned address dimension." />
        </>
      }
      family="governance">
      <a href="/table/dim_address_clean">dim_address_clean link</a>
    </ContextHoverCard>
  );

describe('ContextHoverCard', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    fireEvent.mouseMove(document);
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('opens the context card after the hover delay, on its own surface', () => {
    renderHoverCard();
    const trigger = screen.getByText('dim_address_clean link')
      .parentElement as HTMLElement;

    fireEvent.mouseEnter(trigger, { pointerType: 'mouse' });
    advance(299);

    expect(screen.queryByTestId('context-card')).toBeNull();

    advance(1);
    const card = screen.getByTestId('context-card');

    expect(card).toHaveAttribute('data-family', 'governance');
    expect(card.className).toContain('var(--tw-color-utility-blue-light-50)');
    expect(card.parentElement?.className).not.toMatch(
      /bg-floating|tw:p-4|outline/
    );
  });

  it('opens on keyboard focus and closes on Escape', () => {
    renderHoverCard();

    fireEvent.keyDown(document.body, { key: 'Tab' });
    act(() => screen.getByText('dim_address_clean link').focus());
    advance(300);

    expect(screen.getByTestId('context-card')).toBeInTheDocument();

    fireEvent.keyDown(document, { key: 'Escape' });

    expect(screen.queryByTestId('context-card')).toBeNull();
  });
});
