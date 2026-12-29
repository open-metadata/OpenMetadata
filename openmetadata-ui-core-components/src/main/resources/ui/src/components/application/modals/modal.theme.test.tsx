import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { Dialog, Modal, ModalOverlay } from './modal';

// The backdrop is the dialog's nearest full-viewport ancestor.
const findBackdrop = () => {
  let el: HTMLElement | null = screen.getByRole('dialog');
  while (el && !el.classList.contains('tw:inset-0')) {
    el = el.parentElement;
  }

  return el;
};

describe('Modal theme roles', () => {
  it('renders the dialog panel on the overlay surface with overlay elevation', () => {
    render(
      <Modal isOpen>
        <Dialog title="Settings">
          <Dialog.Content>Body</Dialog.Content>
          <Dialog.Footer>Footer</Dialog.Footer>
        </Dialog>
      </Modal>
    );

    const panel = screen
      .getByRole('dialog')
      .querySelector('.tw\\:bg-overlay-surface');

    expect(panel).not.toBeNull();
    expect(panel).toHaveClass('tw:bg-overlay-surface', 'tw:shadow-overlay');
    // The page background would leave the modal flush with the scrim behind it.
    expect(panel).not.toHaveClass('tw:bg-primary');
  });

  it('dims the page with the shared 50% backdrop in both themes (ADR:2026-12-22-every-backdrop-is-bg-overlay-at-50-percent)', () => {
    render(
      <ModalOverlay isOpen>
        <Modal>
          <Dialog title="Settings">
            <Dialog.Content>Body</Dialog.Content>
          </Dialog>
        </Modal>
      </ModalOverlay>
    );

    const backdrop = findBackdrop();

    expect(backdrop).toHaveClass('tw:bg-overlay/50');
    expect(backdrop?.className.match(/bg-overlay\/\d+/g)).toEqual([
      'bg-overlay/50',
    ]);
  });

  it('divides the footer with the subtle border role', () => {
    render(
      <Modal isOpen>
        <Dialog title="Settings">
          <Dialog.Content>Body</Dialog.Content>
          <Dialog.Footer>Footer</Dialog.Footer>
        </Dialog>
      </Modal>
    );

    const footer = screen
      .getByRole('dialog')
      .querySelector('.tw\\:border-t.tw\\:border-subtle');

    expect(footer).not.toBeNull();
    expect(footer).not.toHaveClass('tw:border-secondary');
  });
});
