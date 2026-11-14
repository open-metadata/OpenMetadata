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

/** Breaks `text` into lines of at most `maxWidth` pixels, estimating a character's width from the 11px base. */
export const wrapText = (
  text: string,
  maxWidth: number,
  fontSize = 11
): string[] => {
  const perLine = Math.max(
    4,
    Math.floor(maxWidth / ((CHAR_WIDTH * fontSize) / 11))
  );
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

/**
 * The edge's label spot: the middle of its longest segment, or beside it when that runs vertically.
 * A segment out of a gateway counts triple, so the label stays by the branch.
 */
export const edgeLabelSpot = (
  points: readonly Point[],
  isFromGateway: boolean
): { x: number; y: number; anchor: 'middle' | 'start' } => {
  let best = 0;
  let bestLength = -1;
  for (let i = 0; i < points.length - 1; i++) {
    const length = Math.hypot(
      points[i + 1].x - points[i].x,
      points[i + 1].y - points[i].y
    );
    const weighted =
      i === 0 && isFromGateway && length > 30 ? length * 3 : length;
    if (weighted > bestLength) {
      bestLength = weighted;
      best = i;
    }
  }
  const [a, b] = [points[best], points[best + 1] ?? points[best]];

  return Math.abs(b.y - a.y) < Math.abs(b.x - a.x)
    ? { x: (a.x + b.x) / 2, y: a.y - 7, anchor: 'middle' }
    : { x: a.x + 8, y: (a.y + b.y) / 2 + 4, anchor: 'start' };
};

/** The default-flow slash: 12px along the first segment, 6px long across it. */
export const defaultSlash = (points: readonly Point[]): string => {
  const [p0, p1] = [points[0], points[1] ?? points[0]];
  const length = Math.hypot(p1.x - p0.x, p1.y - p0.y) || 1;
  const [ux, uy] = [(p1.x - p0.x) / length, (p1.y - p0.y) / length];
  const [nx, ny] = [-uy, ux];
  const [cx, cy] = [p0.x + ux * 12, p0.y + uy * 12];

  return `M${cx - ux * 3 - nx * 5},${cy - uy * 3 - ny * 5} L${
    cx + ux * 3 + nx * 5
  },${cy + uy * 3 + ny * 5}`;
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
