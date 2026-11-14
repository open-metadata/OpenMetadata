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

import { BpmnModel } from './bpmn.types';
import { drawableEdges, paintOrder } from './bpmnFlow.utils';
import { EdgeGlyph, ShapeGlyph } from './BpmnGlyphs';

const MARGIN = 20;

interface BpmnSvgProps {
  model: BpmnModel;
  /** which diagram of a multi-diagram file to draw, defaults to the first */
  diagramIndex?: number;
  linkCounts?: Readonly<Record<string, number>>;
  selectedElementId?: string;
  title?: string;
}

/** The whole diagram as one static SVG. */
const BpmnSvg = ({
  model,
  diagramIndex = 0,
  linkCounts,
  selectedElementId,
  title,
}: BpmnSvgProps) => {
  const diagram = model.diagrams[diagramIndex];
  if (!diagram) {
    return null;
  }
  const { x, y, width, height } = diagram.bounds;
  const w = width + 2 * MARGIN;
  const h = height + 2 * MARGIN;

  return (
    <svg
      data-testid="bpmn-svg"
      height={h}
      role="img"
      viewBox={`${x - MARGIN} ${y - MARGIN} ${w} ${h}`}
      width={w}
      xmlns="http://www.w3.org/2000/svg">
      {title && <title>{title}</title>}
      {paintOrder(model, diagram).map(({ info, shape }) => (
        <g
          key={info.id}
          transform={`translate(${shape.bounds.x},${shape.bounds.y})`}>
          <ShapeGlyph
            info={info}
            isSelected={info.id === selectedElementId}
            linkCount={linkCounts?.[info.id]}
            shape={shape}
          />
        </g>
      ))}
      {drawableEdges(model, diagram).map(({ info, di, isFromGateway }) => (
        <EdgeGlyph
          info={info}
          isFromGateway={isFromGateway}
          isSelected={info.id === selectedElementId}
          key={info.id}
          points={di.points}
        />
      ))}
    </svg>
  );
};

export default BpmnSvg;
