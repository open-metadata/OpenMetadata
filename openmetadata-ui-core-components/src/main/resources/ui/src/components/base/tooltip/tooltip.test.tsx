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

import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import { Tabs } from '../../application/tabs/tabs';
import { Button } from '../buttons/button';
import { Tooltip } from './tooltip';

// Establish pointer modality so react-aria treats hover as a valid trigger.
// Without a prior mousemove the modality is null and hover events are ignored.
const setupPointerModality = () => fireEvent.mouseMove(document);

// A minimal focusable React component used to test the triggerClassName
// "force wrap" behaviour on component children (not just HTML elements).
const IconStub = ({ className }: { className?: string }) => (
  <svg className={className} data-testid="icon" viewBox="0 0 24 24" />
);

describe('Tooltip — child wrapping', () => {
  it('auto-wraps a non-focusable span in a button so the tooltip can anchor', () => {
    render(
      <Tooltip isOpen title="tip">
        <span>trigger</span>
      </Tooltip>
    );

    expect(screen.getByText('trigger').closest('button')).not.toBeNull();
  });

  it('auto-wraps a div', () => {
    render(
      <Tooltip isOpen title="tip">
        <div>trigger</div>
      </Tooltip>
    );

    expect(screen.getByText('trigger').closest('button')).not.toBeNull();
  });

  it('uses a native button child as the trigger without nesting it in another button', async () => {
    const onClick = vi.fn();
    const ref = { current: null as HTMLButtonElement | null };
    render(
      <Tooltip isOpen title="tip">
        <button ref={ref} onClick={onClick}>
          trigger
        </button>
      </Tooltip>
    );

    const trigger = screen.getByRole('button', { name: 'trigger' });

    expect(trigger.parentElement?.closest('button')).toBeNull();
    expect(ref.current).toBe(trigger);

    await userEvent.click(trigger);

    expect(onClick).toHaveBeenCalledTimes(1);
  });

  it('shows the tooltip when a native button child gets keyboard focus', async () => {
    const user = userEvent.setup();
    render(
      <Tooltip title="Tooltip text">
        <button>trigger</button>
      </Tooltip>
    );

    await user.tab();

    expect(screen.getByRole('button', { name: 'trigger' })).toHaveFocus();
    await waitFor(() => {
      expect(screen.getByText('Tooltip text')).toBeInTheDocument();
    });
  });

  it('does NOT wrap a native anchor', () => {
    render(
      <Tooltip isOpen title="tip">
        <a href="#">trigger</a>
      </Tooltip>
    );

    expect(
      screen.getByRole('link', { name: 'trigger' }).closest('button')
    ).toBeNull();
  });

  it('wraps a React component child when triggerClassName is provided', () => {
    render(
      <Tooltip isOpen title="tip" triggerClassName="custom-cls">
        <IconStub />
      </Tooltip>
    );

    // IconStub is a React component (not a non-focusable string element), so
    // it would normally pass through. triggerClassName forces wrapping.
    const wrapper = screen.getByTestId('icon').closest('button');

    expect(wrapper).not.toBeNull();
    expect(wrapper).toHaveClass('custom-cls');
  });

  it('fires onTriggerPress on the generated wrapper', async () => {
    const user = userEvent.setup();
    const onPress = vi.fn();

    render(
      <Tooltip title="tip" onTriggerPress={onPress}>
        <span>trigger</span>
      </Tooltip>
    );

    await user.click(screen.getByText('trigger'));

    expect(onPress).toHaveBeenCalledTimes(1);
  });

  it('passes triggerIsDisabled to the wrapper button', () => {
    render(
      <Tooltip isOpen triggerIsDisabled title="tip" triggerClassName="">
        <span>trigger</span>
      </Tooltip>
    );

    expect(screen.getByText('trigger').closest('button')).toBeDisabled();
  });
});

describe('Tooltip — show/hide behaviour', () => {
  it('shows the tooltip on hover over an auto-wrapped span child', async () => {
    const user = userEvent.setup();
    setupPointerModality();

    render(
      <Tooltip title="Tooltip text">
        <span>trigger</span>
      </Tooltip>
    );

    expect(screen.queryByText('Tooltip text')).not.toBeInTheDocument();

    await user.hover(screen.getByText('trigger'));

    await waitFor(() => {
      expect(screen.getByText('Tooltip text')).toBeInTheDocument();
    });
  });

  it('shows the tooltip on keyboard focus of an auto-wrapped span child', async () => {
    const user = userEvent.setup();

    render(
      <Tooltip title="Tooltip text">
        <span>trigger</span>
      </Tooltip>
    );

    await user.tab();

    await waitFor(() => {
      expect(screen.getByText('Tooltip text')).toBeInTheDocument();
    });
  });

  it('shows the tooltip on hover over a native button child', async () => {
    const user = userEvent.setup();
    setupPointerModality();

    render(
      <Tooltip title="Tooltip text">
        <button>trigger</button>
      </Tooltip>
    );

    expect(screen.queryByText('Tooltip text')).not.toBeInTheDocument();

    await user.hover(screen.getByRole('button', { name: 'trigger' }));

    await waitFor(() => {
      expect(screen.getByText('Tooltip text')).toBeInTheDocument();
    });
  });

  it('renders immediately when isOpen is true', () => {
    render(
      <Tooltip isOpen title="Always visible">
        <button>trigger</button>
      </Tooltip>
    );

    expect(screen.getByText('Always visible')).toBeInTheDocument();
  });

  // Pointer events are blocked only while a tooltip enters (see tooltip.tsx);
  // a settled tooltip must take the pointer so links and "view more" buttons
  // in it stay hoverable and clickable.
  it('keeps a settled tooltip interactive', async () => {
    const onPress = vi.fn();
    render(
      <Tooltip isOpen title={<Button onPress={onPress}>View more</Button>}>
        <button>trigger</button>
      </Tooltip>
    );

    expect(screen.getByRole('tooltip')).not.toHaveClass(
      'tw:pointer-events-none'
    );

    await userEvent.click(screen.getByRole('button', { name: 'View more' }));

    expect(onPress).toHaveBeenCalled();
  });

  it('does not show tooltip on interaction when trigger is disabled', async () => {
    const user = userEvent.setup();
    setupPointerModality();

    render(
      <Tooltip triggerIsDisabled title="Hidden">
        <span>trigger</span>
      </Tooltip>
    );

    const wrapper = screen.getByText('trigger').closest('button');
    expect(wrapper).toBeDisabled();

    expect(screen.queryByText('Hidden')).not.toBeInTheDocument();

    // Try to hover over the disabled trigger — tooltip should not appear
    await user.hover(wrapper!);

    // Give the tooltip time to appear (if it were going to)
    await new Promise((resolve) => setTimeout(resolve, 400));

    expect(screen.queryByText('Hidden')).not.toBeInTheDocument();
  });
});

// A disabled control fires no pointer or focus events, so react-aria never
// opened the tooltip on it — exactly backwards for the usual case, where the
// tooltip is what explains why the control is disabled.
describe('Tooltip — disabled trigger', () => {
  it('opens on hover over a disabled button', async () => {
    const user = userEvent.setup();

    render(
      <Tooltip title="Needs a data asset first">
        <Button isDisabled data-testid="disabled-btn">
          Add
        </Button>
      </Tooltip>
    );

    fireEvent.mouseMove(document);

    // The disabled child is made inert, so the hover lands on the wrapper —
    // which is what happens in a browser too.
    const wrapper = screen.getByTestId('disabled-btn')
      .parentElement as HTMLElement;
    await user.hover(wrapper);

    await waitFor(() =>
      expect(screen.getByText('Needs a data asset first')).toBeInTheDocument()
    );
  });

  it('wraps a disabled child in a focusable span, not a nested button', () => {
    render(
      <Tooltip title="t">
        <Button isDisabled data-testid="d">
          Add
        </Button>
      </Tooltip>
    );

    const wrapper = screen.getByTestId('d').parentElement as HTMLElement;

    // Nesting a button inside a button is invalid HTML and breaks clicks.
    expect(wrapper.tagName).toBe('SPAN');
    expect(wrapper).toHaveAttribute('tabindex', '0');
    expect(screen.getByTestId('d').closest('button')).toBe(
      screen.getByTestId('d')
    );
  });

  // react-aria's `<Focusable>` runs a development-only focusability check that
  // calls getComputedStyle; inside the Tabs collection the trigger is rendered
  // into a window-less document, so that check threw and crashed the page.
  it('renders a disabled child in the Tabs actions slot', () => {
    render(
      <Tabs>
        <Tabs.List
          actions={
            <Tooltip title="No tasks">
              <Button isDisabled data-testid="tasks">
                Tasks
              </Button>
            </Tooltip>
          }
          aria-label="Sections"
          type="underline"
          variant="card">
          <Tabs.Item id="one">One</Tabs.Item>
        </Tabs.List>
        <Tabs.Panel id="one">Panel</Tabs.Panel>
      </Tabs>
    );

    expect(screen.getByTestId('tasks').parentElement).toHaveAttribute(
      'tabindex',
      '0'
    );
  });

  // `excludeTriggerFromTabOrder` has to survive the disabled path too. Note
  // the wrapper gets *no* tabIndex rather than -1: a -1 element is still
  // programmatically focusable, so antd's FocusTrap.restoreFocus() can land on
  // it — the very problem the non-disabled span branch exists to avoid.
  it('honours excludeTriggerFromTabOrder on a disabled child', () => {
    render(
      <Tooltip excludeTriggerFromTabOrder title="t">
        <Button isDisabled data-testid="x">
          Add
        </Button>
      </Tooltip>
    );

    const wrapper = screen.getByTestId('x').parentElement as HTMLElement;

    expect(wrapper.tagName).toBe('SPAN');
    expect(wrapper).not.toHaveAttribute('tabindex');
  });

  it('opens on hover when the trigger is excluded from the tab order', async () => {
    const user = userEvent.setup();
    setupPointerModality();

    render(
      <Tooltip excludeTriggerFromTabOrder title="Tooltip text">
        <div>
          trigger <button type="button">inner</button>
        </div>
      </Tooltip>
    );

    const wrapper = screen.getByText(/trigger/).parentElement as HTMLElement;

    expect(wrapper.tagName).toBe('SPAN');
    expect(wrapper).not.toHaveAttribute('tabindex');

    await user.hover(screen.getByText(/trigger/));

    await waitFor(() => {
      expect(screen.getByText('Tooltip text')).toBeInTheDocument();
    });
  });

  it('opens on hover over a disabled child excluded from the tab order', async () => {
    const user = userEvent.setup();
    setupPointerModality();

    render(
      <Tooltip excludeTriggerFromTabOrder title="Why disabled">
        <Button isDisabled data-testid="d">
          Add
        </Button>
      </Tooltip>
    );

    await user.hover(screen.getByTestId('d').parentElement as HTMLElement);

    await waitFor(() => {
      expect(screen.getByText('Why disabled')).toBeInTheDocument();
    });
  });

  it('leaves an enabled button unwrapped by a span', () => {
    render(
      <Tooltip title="t">
        <Button data-testid="e">Add</Button>
      </Tooltip>
    );

    expect(screen.getByTestId('e').parentElement?.tagName).not.toBe('SPAN');
  });
});

describe('Tooltip — variant', () => {
  it('draws the light variant on the floating surface with primary text', () => {
    render(
      <Tooltip isOpen description="Details" title="Light title" variant="light">
        <span>trigger</span>
      </Tooltip>
    );

    expect(screen.getByText('Light title').parentElement).toHaveClass(
      'tw:bg-floating'
    );
    expect(screen.getByText('Light title')).toHaveClass('tw:text-primary');
    expect(screen.getByText('Details')).toHaveClass('tw:text-tertiary');
  });

  it('keeps the dark tooltip by default', () => {
    render(
      <Tooltip isOpen title="Dark title">
        <span>trigger</span>
      </Tooltip>
    );

    expect(screen.getByText('Dark title').parentElement).toHaveClass(
      'tw:bg-primary-solid'
    );
    expect(screen.getByText('Dark title')).toHaveClass('tw:text-white');
  });
});
