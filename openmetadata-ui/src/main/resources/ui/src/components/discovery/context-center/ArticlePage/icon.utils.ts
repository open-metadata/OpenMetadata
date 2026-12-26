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

const SVG = 'http://www.w3.org/2000/svg';

/** An icon for the parts of the text the editor draws itself, outside React. */
export const createIcon = (
  path: string,
  size: number,
  strokeWidth = 1.7
): SVGSVGElement => {
  const icon = document.createElementNS(SVG, 'svg');
  Object.entries({
    'aria-hidden': 'true',
    width: String(size),
    height: String(size),
    viewBox: '0 0 24 24',
    fill: 'none',
    stroke: 'currentColor',
    'stroke-width': String(strokeWidth),
    'stroke-linecap': 'round',
    'stroke-linejoin': 'round',
  }).forEach(([name, value]) => icon.setAttribute(name, value));
  const line = document.createElementNS(SVG, 'path');
  line.setAttribute('d', path);
  icon.append(line);

  return icon;
};
