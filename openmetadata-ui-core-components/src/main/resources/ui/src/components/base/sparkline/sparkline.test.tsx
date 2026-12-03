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
import { defaultColors } from '@/colors';
import { Sparkline } from './sparkline';

describe('Sparkline', () => {
  it('renders one labelled image with a line and an area fill', () => {
    const { container } = render(
      <Sparkline ariaLabel="Credits used, last 7 days" data={[1, 3, 2]} />
    );

    const image = screen.getByRole('img', {
      name: 'Credits used, last 7 days',
    });

    expect(image.tagName).toBe('svg');
    expect(container.querySelector('polyline')).toHaveAttribute(
      'stroke',
      defaultColors.brand[600]
    );
    expect(container.querySelector('polygon')).toBeInTheDocument();
  });

  it('spans the full coordinate width from first to last point', () => {
    const { container } = render(
      <Sparkline ariaLabel="trend" data={[0, 10]} height={40} width={100} />
    );

    const points = container
      .querySelector('polyline')
      ?.getAttribute('points')
      ?.split(' ');

    // First point at x=0 on the bottom pad, last at x=width on the top pad.
    expect(points).toEqual(['0,36', '100,4']);
  });

  it('keeps a flat series inside the box instead of dividing by zero', () => {
    const { container } = render(
      <Sparkline ariaLabel="flat" data={[5, 5, 5]} height={40} width={100} />
    );

    const ys = Array.from(
      container
        .querySelector('polyline')
        ?.getAttribute('points')
        ?.matchAll(/,(\d+(?:\.\d+)?)/g) ?? [],
      (match) => Number(match[1])
    );

    ys.forEach((y) => {
      expect(y).toBeGreaterThanOrEqual(0);
      expect(y).toBeLessThanOrEqual(40);
    });
  });

  it('tone picks the series colour; an explicit color wins over it', () => {
    const { container, rerender } = render(
      <Sparkline ariaLabel="errors" data={[1, 2]} tone="error" />
    );

    expect(container.querySelector('polyline')).toHaveAttribute(
      'stroke',
      defaultColors.error[500]
    );

    rerender(
      <Sparkline
        ariaLabel="errors"
        color="#123456"
        data={[1, 2]}
        tone="error"
      />
    );

    expect(container.querySelector('polyline')).toHaveAttribute(
      'stroke',
      '#123456'
    );
  });

  it('draws a one-point series as a flat line across the full width', () => {
    const { container } = render(
      <Sparkline ariaLabel="first day" data={[7]} height={40} width={100} />
    );

    // A flat series sits on the baseline (range falls back to 1).
    expect(container.querySelector('polyline')?.getAttribute('points')).toEqual(
      '0,36 100,36'
    );
  });

  it('keeps the stroke width in screen pixels under responsive stretch', () => {
    const { container } = render(
      <Sparkline ariaLabel="trend" data={[1, 2]} width="100%" />
    );

    expect(container.querySelector('polyline')).toHaveAttribute(
      'vector-effect',
      'non-scaling-stroke'
    );
  });

  it('renders an empty labelled box for an empty series', () => {
    render(<Sparkline ariaLabel="no data" data={[]} />);

    const box = screen.getByRole('img', { name: 'no data' });

    expect(box.tagName).toBe('DIV');
    expect(box.querySelector('svg')).not.toBeInTheDocument();
  });

  it('gives each instance its own gradient id', () => {
    const { container } = render(
      <>
        <Sparkline ariaLabel="a" data={[1, 2]} />
        <Sparkline ariaLabel="b" data={[2, 1]} />
      </>
    );

    const ids = Array.from(
      container.querySelectorAll('linearGradient'),
      (gradient) => gradient.id
    );

    expect(new Set(ids).size).toBe(2);
  });
});
