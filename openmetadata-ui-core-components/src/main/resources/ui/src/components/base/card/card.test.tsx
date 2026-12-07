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
import { Card } from './card';

describe('Card theme roles', () => {
  it('uses shared surface and subtle-border roles', () => {
    render(
      <Card data-testid="card">
        <Card.Content>Content</Card.Content>
        <Card.Footer data-testid="footer">Footer</Card.Footer>
      </Card>
    );

    expect(screen.getByTestId('card')).toHaveClass(
      'tw:bg-surface',
      'tw:border-subtle'
    );
    expect(screen.getByTestId('footer')).toHaveClass('tw:border-subtle');
  });

  it.each(['elevated', 'outlined'] as const)(
    'uses the shared surface for the %s variant',
    (variant) => {
      render(
        <Card data-testid="card" variant={variant}>
          Content
        </Card>
      );

      expect(screen.getByTestId('card')).toHaveClass('tw:bg-surface');
    }
  );

  it('muted variant matches the Explore card and lifts on hover when clickable', () => {
    render(
      <Card isClickable data-testid="card" variant="muted">
        Content
      </Card>
    );

    expect(screen.getByTestId('card')).toHaveClass(
      'tw:border-secondary',
      'tw:bg-primary_alt',
      'tw:hover:shadow-lg',
      'tw:motion-safe:hover:-translate-y-0.5'
    );
  });

  it('tile variant sits below the surface in dark and lightens on hover when clickable', () => {
    render(
      <Card isClickable data-testid="card" variant="tile">
        Content
      </Card>
    );

    expect(screen.getByTestId('card')).toHaveClass(
      'tw:border-secondary',
      'tw:bg-primary_alt',
      'tw:shadow-xs',
      'tw:hover:bg-primary_hover'
    );
  });

  it('paints the secondary colour on a ghost card', () => {
    render(
      <Card color="secondary" data-testid="card" variant="ghost">
        Content
      </Card>
    );

    expect(screen.getByTestId('card')).toHaveClass('tw:bg-secondary');
  });
});

describe('Card.Header divider', () => {
  it('rules off the header by default', () => {
    render(
      <Card>
        <Card.Header data-testid="header" title="Title" />
      </Card>
    );

    expect(screen.getByTestId('header')).toHaveClass('tw:border-b');
  });

  it('drops the rule when hasDivider is false', () => {
    render(
      <Card>
        <Card.Header data-testid="header" hasDivider={false} title="Title" />
      </Card>
    );

    expect(screen.getByTestId('header')).not.toHaveClass('tw:border-b');
  });

  it.each([
    ['tile', 'tw:border-1', 'tw:after:outline-1'],
    ['outlined', 'tw:border-2', undefined],
    ['ghost', undefined, 'tw:after:outline-2'],
  ] as const)(
    'gives a selected %s card a 2px brand edge without changing its border width',
    (variant, border, afterOutline) => {
      render(
        <Card isSelected data-testid="card" variant={variant}>
          Content
        </Card>
      );

      const card = screen.getByTestId('card');

      expect(card).toHaveClass('tw:border-brand', 'tw:after:outline-brand');
      if (border) {
        expect(card).toHaveClass(border);
      }
      if (afterOutline) {
        expect(card).toHaveClass(afterOutline);
      } else {
        expect(card.className).not.toMatch(/tw:after:outline-\d/);
      }
      // The root's outline stays the focus ring.
      expect(card).not.toHaveClass('tw:outline-2');
    }
  );
});
