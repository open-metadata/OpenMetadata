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

import { Point } from './bpmn.types';
import { CHAR_WIDTH, CORNER_RADIUS } from './BpmnGlyphs.constants';

export const wrapText = (text: string, maxWidth: number): string[] => {
  const perLine = Math.max(4, Math.floor(maxWidth / CHAR_WIDTH));
  const lines: string[] = [];
  text.split('\n').forEach((paragraph) => {
    let current = '';
    paragraph
      .split(/\s+/)
      .filter(Boolean)
      .forEach((word) => {
        const next = current ? `${current} ${word}` : word;
        if (next.length > perLine && current) {
          lines.push(current);
          current = word;
        } else {
          current = next;
        }
      });
    lines.push(current);
  });

  return lines;
};

export const pathOf = (points: readonly Point[]): string =>
  points.map((p, i) => `${i === 0 ? 'M' : 'L'}${p.x},${p.y}`).join(' ');

const round = (n: number) => Math.round(n * 100) / 100;

/** The polyline with each bend smoothed by a quadratic curve that starts and ends `radius` away from it. */
export const roundedPathOf = (
  points: readonly Point[],
  radius = CORNER_RADIUS
): string => {
  const rest = points.slice(1).map((c, i) => {
    const prev = points[i];
    const next = points[i + 2];
    if (!next) {
      return `L${c.x},${c.y}`;
    }
    const before = Math.hypot(c.x - prev.x, c.y - prev.y);
    const after = Math.hypot(next.x - c.x, next.y - c.y);
    const r = Math.min(radius, before / 2, after / 2);
    const enter = {
      x: c.x - ((c.x - prev.x) / (before || 1)) * r,
      y: c.y - ((c.y - prev.y) / (before || 1)) * r,
    };
    const leave = {
      x: c.x + ((next.x - c.x) / (after || 1)) * r,
      y: c.y + ((next.y - c.y) / (after || 1)) * r,
    };

    return `L${round(enter.x)},${round(enter.y)} Q${c.x},${c.y} ${round(
      leave.x
    )},${round(leave.y)}`;
  });

  return [`M${points[0].x},${points[0].y}`, ...rest].join(' ');
};

export interface Direction {
  readonly dx: number;
  readonly dy: number;
}

/** Unit direction from `from` to the first later point that differs from it. */
export const directionAway = (
  from: Point,
  later: readonly Point[]
): Direction => {
  const to = later.find((p) => p.x !== from.x || p.y !== from.y);
  if (!to) {
    return { dx: 1, dy: 0 };
  }
  const length = Math.hypot(to.x - from.x, to.y - from.y);

  return { dx: (to.x - from.x) / length, dy: (to.y - from.y) / length };
};

export const arrowPoints = (
  tip: Point,
  dir: Direction,
  size: number
): [Point, Point, Point] => {
  const baseX = tip.x - dir.dx * size;
  const baseY = tip.y - dir.dy * size;
  const half = size * 0.4;

  return [
    { x: baseX - dir.dy * half, y: baseY + dir.dx * half },
    tip,
    { x: baseX + dir.dy * half, y: baseY - dir.dx * half },
  ];
};

export const polylineMidpoint = (points: readonly Point[]): Point => {
  const lengths = points
    .slice(1)
    .map((p, i) => Math.hypot(p.x - points[i].x, p.y - points[i].y));
  let remaining = lengths.reduce((a, b) => a + b, 0) / 2;
  for (let i = 0; i < lengths.length; i++) {
    if (remaining <= lengths[i] || i === lengths.length - 1) {
      const t = lengths[i] === 0 ? 0 : remaining / lengths[i];

      return {
        x: points[i].x + (points[i + 1].x - points[i].x) * t,
        y: points[i].y + (points[i + 1].y - points[i].y) * t,
      };
    }
    remaining -= lengths[i];
  }

  return points[0];
};
