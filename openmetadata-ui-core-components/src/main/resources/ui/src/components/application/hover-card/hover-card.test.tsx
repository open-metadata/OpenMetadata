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
import { RouterProvider } from 'react-aria-components';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { Badge } from '../../base/badges/badges';
import { HOVER_CARD_CLOSE_DELAY, HoverCard } from './hover-card';

const card = (props: Partial<Parameters<typeof HoverCard>[0]> = {}) => (
  <HoverCard content={<a href="/profile">Profile</a>} {...props}>
    <a href="/user">Jane</a>
  </HoverCard>
);

const renderCard = (props?: Parameters<typeof card>[0]) => render(card(props));

const advance = (ms: number) => act(() => vi.advanceTimersByTime(ms));

describe('HoverCard', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    // Establish pointer modality so react-aria accepts hover events.
    fireEvent.mouseMove(document);
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('opens after openDelay on hover and stays open while the pointer is in the card', () => {
    renderCard();
    const trigger = screen.getByText('Jane').parentElement as HTMLElement;

    fireEvent.mouseEnter(trigger, { pointerType: 'mouse' });
    advance(299);

    expect(screen.queryByText('Profile')).toBeNull();

    advance(1);

    expect(screen.getByText('Profile')).toBeInTheDocument();

    fireEvent.mouseLeave(trigger, { pointerType: 'mouse' });
    fireEvent.mouseEnter(
      screen.getByText('Profile').parentElement as HTMLElement,
      {
        pointerType: 'mouse',
      }
    );
    advance(500);

    expect(screen.getByText('Profile')).toBeInTheDocument();
  });

  it('closes after closeDelay when the pointer leaves', () => {
    renderCard({ openDelay: 0, closeDelay: 200 });
    const trigger = screen.getByText('Jane').parentElement as HTMLElement;

    fireEvent.mouseEnter(trigger, { pointerType: 'mouse' });
    advance(0);
    fireEvent.mouseLeave(trigger, { pointerType: 'mouse' });
    advance(199);

    expect(screen.getByText('Profile')).toBeInTheDocument();

    advance(1);

    expect(screen.queryByText('Profile')).toBeNull();
  });

  it('opens on keyboard focus and closes on Escape', () => {
    renderCard({ openDelay: 0 });

    fireEvent.keyDown(document.body, { key: 'Tab' });
    act(() => screen.getByText('Jane').focus());
    advance(0);

    expect(screen.getByText('Profile')).toBeInTheDocument();

    fireEvent.keyDown(document, { key: 'Escape' });

    expect(screen.queryByText('Profile')).toBeNull();
  });

  it('stays open while keyboard focus moves from the trigger into the card', () => {
    renderCard({ openDelay: 0, closeDelay: 200 });

    fireEvent.keyDown(document.body, { key: 'Tab' });
    act(() => screen.getByText('Jane').focus());
    advance(0);

    act(() => screen.getByText('Profile').focus());
    advance(500);

    expect(screen.getByText('Profile')).toBeInTheDocument();

    act(() => screen.getByText('Profile').blur());
    advance(500);

    expect(screen.queryByText('Profile')).toBeNull();
  });

  describe('keyboard path through the card', () => {
    // The card renders in a portal at the end of the page, so Tab from the
    // trigger would skip it; the card puts itself next in the Tab order.
    const renderInPage = (
      content = (
        <>
          <a href="/team">Team</a>
          <a href="/profile">Profile</a>
        </>
      ),
      isTabbableContent = true
    ) =>
      render(
        <>
          <button type="button">Before</button>
          <HoverCard
            content={content}
            isTabbableContent={isTabbableContent}
            openDelay={0}>
            <a href="/user">Jane</a>
          </HoverCard>
          <button type="button">After</button>
        </>
      );

    const focusTrigger = () => {
      fireEvent.keyDown(document.body, { key: 'Tab' });
      act(() => screen.getByText('Jane').focus());
      advance(0);
    };

    it('moves Tab from the trigger to the first link in the card', () => {
      renderInPage();
      focusTrigger();

      fireEvent.keyDown(screen.getByText('Jane'), { key: 'Tab' });

      expect(screen.getByText('Team')).toHaveFocus();
    });

    it('moves Tab from the last link to what follows the trigger, and the card closes', () => {
      renderInPage();
      focusTrigger();
      fireEvent.keyDown(screen.getByText('Jane'), { key: 'Tab' });
      act(() => screen.getByText('Profile').focus());

      fireEvent.keyDown(screen.getByText('Profile'), { key: 'Tab' });

      expect(screen.getByText('After')).toHaveFocus();

      advance(HOVER_CARD_CLOSE_DELAY);

      expect(screen.queryByText('Profile')).toBeNull();
    });

    it('moves Shift+Tab from the first link back to the trigger', () => {
      renderInPage();
      focusTrigger();
      fireEvent.keyDown(screen.getByText('Jane'), { key: 'Tab' });

      fireEvent.keyDown(screen.getByText('Team'), {
        key: 'Tab',
        shiftKey: true,
      });

      expect(screen.getByText('Jane')).toHaveFocus();
    });

    it('keeps the Tab it takes from a grid around the trigger', () => {
      const onGridKeyDown = vi.fn();
      render(
        <div onKeyDown={onGridKeyDown}>
          <HoverCard
            isTabbableContent
            content={<a href="/team">Team</a>}
            openDelay={0}>
            <a href="/user">Jane</a>
          </HoverCard>
        </div>
      );
      focusTrigger();

      fireEvent.keyDown(screen.getByText('Jane'), { key: 'Tab' });

      expect(screen.getByText('Team')).toHaveFocus();
      expect(onGridKeyDown).not.toHaveBeenCalled();
    });

    it('skips a control taken out of the Tab order', () => {
      renderInPage(
        <>
          <a href="/skipped" tabIndex={-1}>
            Skipped
          </a>
          <a href="/team">Team</a>
        </>
      );
      focusTrigger();

      fireEvent.keyDown(screen.getByText('Jane'), { key: 'Tab' });

      expect(screen.getByText('Team')).toHaveFocus();
    });

    it('leaves Tab to the browser unless the card opts in', () => {
      renderInPage(undefined, false);
      focusTrigger();

      const tab = fireEvent.keyDown(screen.getByText('Jane'), { key: 'Tab' });

      expect(tab).toBe(true);
      expect(screen.getByText('Jane')).toHaveFocus();
    });

    it('leaves Tab alone when the card has nothing to focus', () => {
      renderInPage(<span>Static</span>);
      focusTrigger();

      const tab = fireEvent.keyDown(screen.getByText('Jane'), { key: 'Tab' });

      expect(tab).toBe(true);
      expect(screen.getByText('Jane')).toHaveFocus();
    });

    it('returns focus to the trigger when Escape closes the card from inside', () => {
      renderInPage();
      focusTrigger();
      fireEvent.keyDown(screen.getByText('Jane'), { key: 'Tab' });

      fireEvent.keyDown(screen.getByText('Team'), { key: 'Escape' });

      expect(screen.queryByText('Team')).toBeNull();
      expect(screen.getByText('Jane')).toHaveFocus();
    });
  });

  it('closes when a link in the card is pressed, though the trigger stays', () => {
    // A react-aria link, as every link the app puts in a card is: it stops its
    // click from bubbling, and client-side routing keeps the trigger mounted.
    const navigate = vi.fn();
    render(
      <RouterProvider navigate={navigate}>
        <HoverCard
          content={<Badge href="/tag/PII.Sensitive">PII.Sensitive</Badge>}
          openDelay={0}>
          <a href="/user">Jane</a>
        </HoverCard>
      </RouterProvider>
    );
    const trigger = screen.getByText('Jane').parentElement as HTMLElement;
    fireEvent.mouseEnter(trigger, { pointerType: 'mouse' });
    advance(0);

    fireEvent.click(screen.getByText('PII.Sensitive'));
    advance(0);

    expect(navigate).toHaveBeenCalledWith('/tag/PII.Sensitive', undefined);
    expect(screen.getByText('Jane')).toBeInTheDocument();
    expect(screen.queryByText('PII.Sensitive')).toBeNull();
  });

  it('opens from an external hover and closes after pointer and focus leave', () => {
    const onCloseComplete = vi.fn();
    const { rerender } = renderCard({
      isExternalTriggerHovered: true,
      onCloseComplete,
    });

    advance(299);
    expect(screen.queryByText('Profile')).toBeNull();

    advance(1);
    const link = screen.getByText('Profile');
    rerender(card({ isExternalTriggerHovered: false, onCloseComplete }));
    advance(100);
    fireEvent.mouseEnter(link.parentElement as HTMLElement, {
      pointerType: 'mouse',
    });
    act(() => link.focus());
    fireEvent.mouseLeave(link.parentElement as HTMLElement, {
      pointerType: 'mouse',
    });
    advance(500);

    expect(link).toHaveFocus();
    expect(onCloseComplete).not.toHaveBeenCalled();

    act(() => link.blur());
    advance(200);

    expect(screen.queryByText('Profile')).toBeNull();
    expect(onCloseComplete).toHaveBeenCalledTimes(1);
  });

  it('keeps an externally triggered card open past closeDelay while only the pointer is in it', () => {
    const onCloseComplete = vi.fn();
    const { rerender } = renderCard({
      isExternalTriggerHovered: true,
      onCloseComplete,
    });
    advance(300);
    const surface = screen.getByText('Profile').parentElement as HTMLElement;

    rerender(card({ isExternalTriggerHovered: false, onCloseComplete }));
    fireEvent.mouseEnter(surface, { pointerType: 'mouse' });
    advance(HOVER_CARD_CLOSE_DELAY + 1);

    expect(screen.getByText('Profile')).toBeInTheDocument();
    expect(onCloseComplete).not.toHaveBeenCalled();

    fireEvent.mouseLeave(surface, { pointerType: 'mouse' });
    advance(HOVER_CARD_CLOSE_DELAY - 1);

    expect(screen.getByText('Profile')).toBeInTheDocument();

    advance(1);

    expect(screen.queryByText('Profile')).toBeNull();
    expect(onCloseComplete).toHaveBeenCalledTimes(1);
  });

  it('cancels a pending external hover when the trigger is left', () => {
    const onCloseComplete = vi.fn();
    const { rerender } = renderCard({
      isExternalTriggerHovered: true,
      onCloseComplete,
    });
    advance(100);
    rerender(card({ isExternalTriggerHovered: false, onCloseComplete }));
    advance(500);

    expect(screen.queryByText('Profile')).toBeNull();
    expect(onCloseComplete).toHaveBeenCalledTimes(1);
  });

  it('dismisses a pending or open external hover on Escape until re-entry', () => {
    const { rerender } = renderCard({ isExternalTriggerHovered: true });
    advance(100);
    fireEvent.keyDown(document, { key: 'Escape' });
    advance(500);

    expect(screen.queryByText('Profile')).toBeNull();

    rerender(card({ isExternalTriggerHovered: false }));
    rerender(card({ isExternalTriggerHovered: true }));
    advance(300);

    expect(screen.getByText('Profile')).toBeInTheDocument();

    fireEvent.keyDown(document, { key: 'Escape' });
    advance(500);

    expect(screen.queryByText('Profile')).toBeNull();
  });

  it('cancels an external hover timer on unmount', () => {
    const onCloseComplete = vi.fn();
    const { rerender, unmount } = renderCard({
      isExternalTriggerHovered: true,
      onCloseComplete,
    });
    rerender(card({ isExternalTriggerHovered: false, onCloseComplete }));
    unmount();
    advance(500);

    expect(onCloseComplete).not.toHaveBeenCalled();
  });

  it('never opens when disabled', () => {
    renderCard({ isDisabled: true, openDelay: 0 });

    fireEvent.mouseEnter(
      screen.getByText('Jane').parentElement as HTMLElement,
      {
        pointerType: 'mouse',
      }
    );
    advance(1000);

    expect(screen.queryByText('Profile')).toBeNull();
  });

  it('renders an arrow toward the trigger only when arrow is set', () => {
    const open = (arrow: boolean) => {
      const { unmount } = renderCard({ openDelay: 0, arrow });
      fireEvent.mouseEnter(
        screen.getByText('Jane').parentElement as HTMLElement,
        { pointerType: 'mouse' }
      );
      advance(0);
      const hasArrow = !!document.querySelector('[data-placement] svg');
      unmount();

      return hasArrow;
    };

    expect(open(false)).toBe(false);
    expect(open(true)).toBe(true);
  });

  it('draws its own surface by default and drops it when unstyled', () => {
    const surfaceOf = (unstyled?: boolean) => {
      const { unmount } = renderCard({ openDelay: 0, unstyled });
      fireEvent.mouseEnter(
        screen.getByText('Jane').parentElement as HTMLElement,
        { pointerType: 'mouse' }
      );
      advance(0);
      const className = (
        screen.getByText('Profile').parentElement as HTMLElement
      ).className;
      unmount();

      return className;
    };

    expect(surfaceOf()).toContain('tw:bg-floating');
    expect(surfaceOf()).toContain('tw:p-4');

    const unstyled = surfaceOf(true);

    expect(unstyled).not.toMatch(
      /bg-floating|tw:p-4|outline|shadow-raised|rounded-xl/
    );
  });

  it('places the card offset px away from the trigger', () => {
    const openLeft = (offset?: number) => {
      const { unmount } = renderCard({
        openDelay: 0,
        placement: 'right',
        offset,
      });
      fireEvent.mouseEnter(
        screen.getByText('Jane').parentElement as HTMLElement,
        { pointerType: 'mouse' }
      );
      advance(0);
      const left = (
        screen.getByText('Profile').closest('[data-placement]') as HTMLElement
      ).style.left;
      unmount();

      return left;
    };

    expect(openLeft()).toBe('8px');
    expect(openLeft(28)).toBe('28px');
  });
});
