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

import { AddKind } from './bpmnEdit.constants';
import { paletteGlyph } from './ProcessPalette.utils';

/** An element kind drawn as the prototype's stroke icon in a 24 box. */
const PaletteIcon = ({ kind, size = 22 }: { kind: AddKind; size?: number }) => {
  const { d, strokeWidth, strokeClass, transform } = paletteGlyph(kind);

  return (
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
};

export default PaletteIcon;
