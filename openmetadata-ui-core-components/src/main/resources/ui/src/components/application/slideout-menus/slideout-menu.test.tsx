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

import { fireEvent, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import { SlideoutMenu } from './slideout-menu';

describe('SlideoutMenu', () => {
  it('labels the dialog from its header and respects custom close controls', () => {
    render(
      <SlideoutMenu isOpen aria-labelledby="slideout-title">
        <SlideoutMenu.Header id="slideout-title" showCloseButton={false}>
          Reindex failures
        </SlideoutMenu.Header>
        <SlideoutMenu.Content>Details</SlideoutMenu.Content>
      </SlideoutMenu>
    );

    expect(
      screen.getByRole('dialog', { name: 'Reindex failures' })
    ).toBeInTheDocument();
    expect(
      screen.queryByRole('button', { name: /close/i })
    ).not.toBeInTheDocument();
  });

  it('puts the given test id on the built-in close control', () => {
    render(
      <SlideoutMenu isOpen aria-label="Activity feed">
        <SlideoutMenu.Header closeButtonTestId="closeDrawer">
          Activity feed
        </SlideoutMenu.Header>
      </SlideoutMenu>
    );

    expect(screen.getByTestId('closeDrawer')).toHaveAccessibleName(/close/i);
  });

  describe('guide variants', () => {
    const renderGuide = (
      props: Partial<Parameters<typeof SlideoutMenu>[0]> = {}
    ) => {
      const onClose = vi.fn();
      render(
        <SlideoutMenu
          isOpen
          aria-labelledby="title"
          variant="floating"
          {...props}>
          <SlideoutMenu.Header closeButtonTestId="close" onClose={onClose}>
            <h2 id="title">Add test case</h2>
          </SlideoutMenu.Header>
          <SlideoutMenu.Content data-testid="body">
            <p>Body</p>
          </SlideoutMenu.Content>
          <SlideoutMenu.Footer data-testid="footer">
            <button type="button">Create</button>
          </SlideoutMenu.Footer>
        </SlideoutMenu>
      );

      return { onClose };
    };

    const scrollBody = (scrollTop: number) => {
      const body = screen.getByTestId('body');
      Object.defineProperty(body, 'scrollHeight', {
        value: 1000,
        configurable: true,
      });
      Object.defineProperty(body, 'clientHeight', {
        value: 400,
        configurable: true,
      });
      Object.defineProperty(body, 'scrollTop', {
        value: scrollTop,
        configurable: true,
      });
      fireEvent.scroll(body);
    };

    it('marks the variant and caps the width at 560 by default', () => {
      renderGuide();
      const dialog = screen.getByRole('dialog', { name: 'Add test case' });

      expect(dialog).toHaveAttribute('data-variant', 'floating');
      expect(
        (dialog.parentElement as HTMLElement).style.getPropertyValue(
          '--slideout-width'
        )
      ).toBe('560px');
    });

    it('applies a caller width to the guide cap', () => {
      renderGuide({ variant: 'attached', width: '80vw' });

      expect(
        (
          screen.getByRole('dialog').parentElement as HTMLElement
        ).style.getPropertyValue('--slideout-width')
      ).toBe('80vw');
    });

    it('renders the close control inline and calls onClose', async () => {
      const { onClose } = renderGuide();

      await userEvent.click(screen.getByTestId('close'));

      expect(onClose).toHaveBeenCalledTimes(1);
      expect(screen.getByTestId('close')).not.toHaveClass('tw:absolute');
      // The panel sets no text colour, so the header must, or the title
      // inherits the page's colour (dark text on the dark drawer).
      expect(screen.getByRole('banner')).toHaveClass('tw:text-primary');
    });

    it('shadows the header once the body scrolls, and the footer while content is below', () => {
      renderGuide();
      const header = screen.getByRole('banner');
      const footer = screen.getByTestId('footer');

      scrollBody(0);

      expect(header).toHaveAttribute('data-scrolled', 'false');
      expect(footer).toHaveAttribute('data-scrolled', 'true');
      expect(header).not.toHaveClass('tw:shadow-edge-top');
      expect(footer).toHaveClass('tw:shadow-edge-bottom');

      scrollBody(600);

      expect(header).toHaveAttribute('data-scrolled', 'true');
      expect(footer).toHaveAttribute('data-scrolled', 'false');
      expect(header).toHaveClass('tw:shadow-edge-top');
      expect(footer).not.toHaveClass('tw:shadow-edge-bottom');
    });

    it('leaves the default variant without edge state', () => {
      render(
        <SlideoutMenu isOpen aria-label="Activity feed">
          <SlideoutMenu.Header>Activity feed</SlideoutMenu.Header>
          <SlideoutMenu.Footer data-testid="footer" />
        </SlideoutMenu>
      );

      expect(screen.getByRole('dialog')).toHaveAttribute(
        'data-variant',
        'default'
      );
      expect(screen.getByTestId('footer')).not.toHaveAttribute('data-scrolled');
    });
  });
});
