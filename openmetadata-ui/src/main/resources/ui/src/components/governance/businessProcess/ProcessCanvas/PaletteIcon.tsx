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

import { PaletteGlyph } from './ProcessPalette.utils';

/** One of the prototype's stroke icons, drawn in a 24 box. */
const PaletteIcon = ({
  glyph: { d, strokeWidth, strokeClass, transform },
  size = 22,
}: {
  glyph: PaletteGlyph;
  size?: number;
}) => (
  <svg
    aria-hidden
    className="tw:shrink-0"
    height={size}
    viewBox="0 0 24 24"
    width={size}>
    <path
      className={`tw:fill-none ${strokeClass}`}
      d={d}
      strokeLinecap="round"
      strokeLinejoin="round"
      strokeWidth={strokeWidth}
      transform={transform}
    />
  </svg>
);

export default PaletteIcon;
