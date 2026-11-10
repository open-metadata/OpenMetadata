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
import { ShapeGlyph } from './BpmnGlyphs';
import { paletteGlyph } from './ProcessPalette.utils';

const PAD = 4;

/** A palette entry drawn as a small BPMN glyph. */
const PaletteIcon = ({ kind, size = 32 }: { kind: AddKind; size?: number }) => {
  const { info, shape } = paletteGlyph(kind);
  const { width, height } = shape.bounds;

  return (
    <svg
      aria-hidden
      className="tw:shrink-0"
      height={size}
      viewBox={`${-PAD} ${-PAD} ${width + PAD * 2} ${height + PAD * 2}`}
      width={size}>
      <ShapeGlyph info={info} shape={shape} />
    </svg>
  );
};

export default PaletteIcon;
