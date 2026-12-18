/*
 *  Copyright 2025 Collate.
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
import { describe, expect, it } from 'vitest';
import {
  Accordion,
  AccordionHeader,
  AccordionItem,
  AccordionPanel,
} from './accordion';

describe('AccordionPanel', () => {
  it('keeps validation fields mounted while collapsed', () => {
    render(
      <Accordion>
        <AccordionItem id="advanced">
          <AccordionHeader>Advanced</AccordionHeader>
          <AccordionPanel>
            <input aria-label="Token validity" defaultValue="3600" />
          </AccordionPanel>
        </AccordionItem>
      </Accordion>
    );

    expect(screen.getByLabelText('Token validity')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Advanced' }));
    fireEvent.change(screen.getByLabelText('Token validity'), {
      target: { value: '7200' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Advanced' }));
    fireEvent.click(screen.getByRole('button', { name: 'Advanced' }));
    expect(screen.getByLabelText('Token validity')).toHaveValue('7200');
  });
});

describe('AccordionItem variant', () => {
  it.each([
    ['default', 'tw:bg-surface'],
    ['muted', 'tw:bg-primary_alt'],
  ] as const)('paints the %s item with %s', (variant, bg) => {
    render(
      <Accordion>
        <AccordionItem data-testid="item" id="item" variant={variant}>
          <AccordionHeader>Item</AccordionHeader>
        </AccordionItem>
      </Accordion>
    );

    expect(screen.getByTestId('item')).toHaveClass(bg);
  });
});

describe('AccordionHeader actions', () => {
  it('renders actions beside the trigger, not inside it', () => {
    let toggled = 0;
    let added = 0;
    render(
      <Accordion onExpandedChange={() => toggled++}>
        <AccordionItem id="ports">
          <AccordionHeader
            actions={<button onClick={() => added++}>Add port</button>}>
            Ports
          </AccordionHeader>
        </AccordionItem>
      </Accordion>
    );

    const trigger = screen.getByRole('button', { name: 'Ports' });
    const action = screen.getByRole('button', { name: 'Add port' });

    expect(trigger).not.toContainElement(action);

    fireEvent.click(action);

    expect(added).toBe(1);
    expect(toggled).toBe(0);
  });
  it('keeps the trigger mounted and focused when actions appear or disappear', () => {
    const renderHeader = (withActions: boolean) => (
      <Accordion>
        <AccordionItem id="ports">
          <AccordionHeader actions={withActions && <button>Add port</button>}>
            Ports
          </AccordionHeader>
        </AccordionItem>
      </Accordion>
    );
    const { rerender } = render(renderHeader(true));
    const trigger = screen.getByRole('button', { name: 'Ports' });
    act(() => trigger.focus());

    rerender(renderHeader(false));

    expect(screen.getByRole('button', { name: 'Ports' })).toBe(trigger);
    expect(trigger).toHaveFocus();

    rerender(renderHeader(true));

    expect(screen.getByRole('button', { name: 'Ports' })).toBe(trigger);
    expect(trigger).toHaveFocus();
  });
});
