import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ComboBox } from './combobox';
import { SelectItem } from './select-item';

const TRIGGER = { left: 200, top: 100, width: 300, height: 40 };
const POPOVER_WIDTH = 500;

const rect = (left: number, top: number, width: number, height: number) =>
  ({
    left,
    top,
    width,
    height,
    right: left + width,
    bottom: top + height,
    x: left,
    y: top,
    toJSON: () => ({}),
  } as DOMRect);

describe('ComboBox popoverPlacement', () => {
  beforeEach(() => {
    vi.spyOn(document.documentElement, 'clientWidth', 'get').mockReturnValue(
      1024
    );
    vi.spyOn(document.documentElement, 'clientHeight', 'get').mockReturnValue(
      768
    );
    // jsdom has no layout: give the input group and the popover real sizes so
    // react-aria computes where the popover goes.
    const isPopover = (el: Element) =>
      el.getAttribute?.('data-trigger') === 'ComboBox';
    vi.spyOn(HTMLElement.prototype, 'offsetWidth', 'get').mockImplementation(
      function (this: HTMLElement) {
        return isPopover(this) ? POPOVER_WIDTH : 0;
      }
    );
    vi.spyOn(HTMLElement.prototype, 'offsetHeight', 'get').mockImplementation(
      function (this: HTMLElement) {
        return isPopover(this) ? 200 : 0;
      }
    );
    vi.spyOn(Element.prototype, 'getBoundingClientRect').mockImplementation(
      function (this: Element) {
        if (
          this.getAttribute?.('role') === 'group' &&
          this.querySelector('input[role="combobox"]')
        ) {
          return rect(TRIGGER.left, TRIGGER.top, TRIGGER.width, TRIGGER.height);
        }
        if (isPopover(this)) {
          return rect(0, 0, POPOVER_WIDTH, 200);
        }

        return rect(0, 0, 1024, 768);
      }
    );
  });

  afterEach(() => vi.restoreAllMocks());

  const renderOpen = async (placement?: 'bottom start') => {
    render(
      <ComboBox
        aria-label="Assets"
        items={[{ id: 'a', label: 'Alpha' }]}
        popoverPlacement={placement}>
        {(item) => <SelectItem id={item.id}>{item.label}</SelectItem>}
      </ComboBox>
    );
    await userEvent.click(screen.getByRole('combobox'));
    const popover = screen
      .getByRole('listbox')
      .closest('[data-trigger="ComboBox"]') as HTMLElement;

    return parseFloat(popover.style.left);
  };

  it('centres a wider popover under the input by default', async () => {
    const left = await renderOpen();

    expect(left).toBe(TRIGGER.left + TRIGGER.width / 2 - POPOVER_WIDTH / 2);
  });

  it('keeps the input leading edge with bottom start', async () => {
    const left = await renderOpen('bottom start');

    expect(left).toBe(TRIGGER.left);
  });
});
