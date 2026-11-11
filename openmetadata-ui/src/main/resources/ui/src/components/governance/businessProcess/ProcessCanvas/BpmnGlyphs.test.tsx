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

import { render } from '@testing-library/react';
import { EdgeGlyph, GlyphTextContext, ShapeGlyph } from './BpmnGlyphs';
import { parseBpmnXml } from './bpmnParse.utils';
import BpmnSvg from './BpmnSvg';
import {
  COLLABORATION_XML,
  diShape,
  edgeInfo,
  shapeInfo,
  SIMPLE_XML,
} from './ProcessCanvas.mock';

const inSvg = (node: JSX.Element) => {
  const { container } = render(<svg>{node}</svg>);

  return container;
};

const line = [
  { x: 0, y: 0 },
  { x: 100, y: 0 },
];

describe('ShapeGlyph', () => {
  it('draws the user icon on a user task and none on a plain task', () => {
    const user = inSvg(
      <ShapeGlyph
        info={shapeInfo({ kind: 'userTask', name: 'Review' })}
        shape={diShape()}
      />
    );
    const plain = inSvg(
      <ShapeGlyph info={shapeInfo({ kind: 'task' })} shape={diShape()} />
    );

    expect(user.querySelector('[data-icon="userTask"]')).not.toBeNull();
    expect(user.querySelector('text')?.textContent).toBe('Review');
    expect(plain.querySelector('[data-icon]')).toBeNull();
  });

  it('draws the name as HTML lines on the canvas and as SVG text elsewhere', () => {
    const glyph = (
      <ShapeGlyph
        info={shapeInfo({ kind: 'task', name: 'Approve the purchase order' })}
        shape={diShape()}
      />
    );
    const canvas = inSvg(
      <GlyphTextContext.Provider value="html">
        {glyph}
      </GlyphTextContext.Provider>
    );
    const drawing = inSvg(glyph);

    expect(canvas.querySelector('text')).toBeNull();
    expect(canvas.querySelector('foreignObject div')?.textContent).toBe(
      [...drawing.querySelectorAll('tspan')]
        .map((t) => t.textContent)
        .join('\n')
    );
    expect(drawing.querySelectorAll('tspan').length).toBeGreaterThan(1);
    expect(drawing.querySelector('foreignObject')).toBeNull();
  });

  it('keeps a rotated lane name as SVG text on the canvas, since WebKit does not rotate a foreignObject', () => {
    const canvas = inSvg(
      <GlyphTextContext.Provider value="html">
        <ShapeGlyph
          info={shapeInfo({ kind: 'lane', name: 'Sales' })}
          shape={diShape({ bounds: { x: 0, y: 0, width: 600, height: 120 } })}
        />
      </GlyphTextContext.Provider>
    );
    const name = canvas.querySelector('text');

    expect(canvas.querySelector('foreignObject')).toBeNull();
    expect(name?.textContent).toBe('Sales');
    expect(name?.getAttribute('transform')).toBe(
      'translate(15,60) rotate(-90)'
    );
  });

  it('shows the exclusive gateway X only when the marker is visible', () => {
    const info = shapeInfo({ kind: 'exclusiveGateway' });
    const bare = inSvg(<ShapeGlyph info={info} shape={diShape()} />);
    const marked = inSvg(
      <ShapeGlyph info={info} shape={diShape({ isMarkerVisible: true })} />
    );

    expect(bare.querySelectorAll('g[data-gateway-kind] g path')).toHaveLength(
      0
    );
    expect(marked.querySelectorAll('g[data-gateway-kind] g path')).toHaveLength(
      1
    );
  });

  it('draws a dashed ring for a non-interrupting boundary event', () => {
    const event = (isInterrupting: boolean) =>
      inSvg(
        <ShapeGlyph
          info={shapeInfo({
            kind: 'boundaryEvent',
            event: {
              definition: 'message',
              isInterrupting,
              isParallelMultiple: false,
            },
          })}
          shape={diShape({ bounds: { x: 0, y: 0, width: 36, height: 36 } })}
        />
      );
    const rings = (c: HTMLElement) =>
      [...c.querySelectorAll('circle[stroke-dasharray]')].map((r) =>
        r.getAttribute('stroke-dasharray')
      );

    expect(rings(event(false))).toEqual(['5 4', '5 4']);
    expect(rings(event(true))).toEqual([]);
  });

  it('draws throw markers solid and catch markers as outlines', () => {
    const marker = (kind: 'endEvent' | 'startEvent') =>
      inSvg(
        <ShapeGlyph
          info={shapeInfo({
            kind,
            event: {
              definition: 'signal',
              isInterrupting: true,
              isParallelMultiple: false,
            },
          })}
          shape={diShape({ bounds: { x: 0, y: 0, width: 36, height: 36 } })}
        />
      ).querySelector('[data-marker="signal"] path');

    expect(marker('endEvent')?.getAttribute('fill')).toBe('currentColor');
    expect(marker('startEvent')?.getAttribute('fill')).toBe('none');
  });

  it('adds the collapsed, loop and compensation markers of an activity', () => {
    const c = inSvg(
      <ShapeGlyph
        info={shapeInfo({
          kind: 'subProcess',
          activity: {
            loop: 'parallel',
            isForCompensation: true,
            triggeredByEvent: false,
          },
        })}
        shape={diShape({ isExpanded: false })}
      />
    );

    expect(
      [...c.querySelectorAll('[data-marker]')].map((m) =>
        m.getAttribute('data-marker')
      )
    ).toEqual(['collapsed', 'loop-parallel', 'compensation']);
  });

  it('draws a collection marker and the input arrow on a data input', () => {
    const c = inSvg(
      <ShapeGlyph
        info={shapeInfo({ kind: 'dataInput', isCollection: true })}
        shape={diShape({ bounds: { x: 0, y: 0, width: 36, height: 50 } })}
      />
    );

    expect(c.querySelector('[data-marker="collection"]')).not.toBeNull();
    expect(
      c.querySelector('[data-direction="dataInput"]')?.getAttribute('fill')
    ).toContain('--tw-background-color-surface');
  });

  it('uses only theme variables with named fallbacks for color', () => {
    const c = inSvg(
      <ShapeGlyph
        info={shapeInfo({ kind: 'participant', name: 'Pool' })}
        shape={diShape()}
      />
    );

    expect(c.innerHTML).not.toMatch(/#[0-9a-f]{3,8}\b|rgb\(/i);
    expect(c.querySelector('g')?.getAttribute('color')).toBe(
      'var(--tw-text-color-primary, black)'
    );
  });
});

describe('EdgeGlyph', () => {
  it('draws a message flow dashed with an open circle start and a hollow arrow', () => {
    const c = inSvg(
      <EdgeGlyph info={edgeInfo({ kind: 'messageFlow' })} points={line} />
    );

    expect(
      c
        .querySelector('[data-testid="bpmn-edge-line"]')
        ?.getAttribute('stroke-dasharray')
    ).toBe('8 5');
    expect(c.querySelector('[data-marker="message-start"]')).not.toBeNull();
    expect(
      c.querySelector('[data-marker="arrow-end"] polygon')?.getAttribute('fill')
    ).toContain('--tw-background-color-surface');
  });

  it('draws a sequence flow solid with a filled arrow, a slash when default, a diamond when conditional', () => {
    const plain = inSvg(
      <EdgeGlyph info={edgeInfo({ kind: 'sequenceFlow' })} points={line} />
    );
    const marked = inSvg(
      <EdgeGlyph
        info={edgeInfo({
          kind: 'sequenceFlow',
          isDefault: true,
          isConditionalFromActivity: true,
        })}
        points={line}
      />
    );

    expect(
      plain
        .querySelector('[data-testid="bpmn-edge-line"]')
        ?.getAttribute('stroke-dasharray')
    ).toBeNull();
    expect(
      plain
        .querySelector('[data-marker="arrow-end"] polygon')
        ?.getAttribute('fill')
    ).toBe('currentColor');
    expect(plain.querySelector('[data-marker="default"]')).toBeNull();
    expect(marked.querySelector('[data-marker="default"]')).not.toBeNull();
    expect(
      marked
        .querySelector('[data-marker="conditional"]')
        ?.getAttribute('points')
    ).toBe('0,0 7,4 14,0 7,-4');
  });

  it('draws data associations dotted with an open arrow and plain associations without one', () => {
    const data = inSvg(
      <EdgeGlyph
        info={edgeInfo({ kind: 'dataInputAssociation', direction: 'one' })}
        points={line}
      />
    );
    const plain = inSvg(
      <EdgeGlyph info={edgeInfo({ kind: 'association' })} points={line} />
    );

    expect(
      data
        .querySelector('[data-testid="bpmn-edge-line"]')
        ?.getAttribute('stroke-dasharray')
    ).toBe('0.5 4');
    expect(
      data.querySelector('[data-marker="arrow-end"] polyline')
    ).not.toBeNull();
    expect(
      plain.querySelector('[data-marker="arrow-end"]')?.childElementCount
    ).toBe(0);
  });

  it('places the label at the DI label bounds', () => {
    const c = inSvg(
      <EdgeGlyph
        info={edgeInfo({ kind: 'sequenceFlow', name: 'yes' })}
        label={{ x: 10, y: 20, width: 40, height: 14 }}
        points={line}
      />
    );
    const text = c.querySelector('text');

    expect(text?.getAttribute('text-anchor')).toBe('middle');
    expect(c.querySelector('tspan')?.getAttribute('x')).toBe('30');
    expect(c.querySelector('tspan')?.getAttribute('y')).toBe('31');
  });
});

describe('BpmnSvg', () => {
  it('draws the name of an event that has no DI label bounds below the event', () => {
    const result = parseBpmnXml(`<?xml version="1.0" encoding="UTF-8"?>
<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" id="d">
  <process id="P"><startEvent id="S" name="Order received"/></process>
  <bpmndi:BPMNDiagram id="D"><bpmndi:BPMNPlane id="PL" bpmnElement="P">
    <bpmndi:BPMNShape id="S_di" bpmnElement="S"><dc:Bounds x="100" y="100" width="36" height="36"/></bpmndi:BPMNShape>
  </bpmndi:BPMNPlane></bpmndi:BPMNDiagram>
</definitions>`);
    if (!result.ok) {
      throw new Error(result.error);
    }
    const { container } = render(<BpmnSvg model={result.model} />);
    const lines = Array.from(container.querySelectorAll('tspan'));

    expect(lines.map((line) => line.textContent)).toEqual(['Order received']);
    expect(lines[0].getAttribute('x')).toBe('18');
    expect(lines[0].getAttribute('y')).toBe('50');
  });

  it('sets the viewBox from the diagram bounds and a margin', () => {
    const result = parseBpmnXml(SIMPLE_XML);
    if (!result.ok) {
      throw new Error(result.error);
    }
    const { getByTestId, container } = render(<BpmnSvg model={result.model} />);

    expect(getByTestId('bpmn-svg').getAttribute('viewBox')).toBe(
      '-15 -20 335 196'
    );
    expect(
      container.querySelectorAll('[data-kind="sequenceFlow"]')
    ).toHaveLength(3);
  });

  it('paints containers largest first and draws nothing for an unknown diagram index', () => {
    const result = parseBpmnXml(COLLABORATION_XML);
    if (!result.ok) {
      throw new Error(result.error);
    }
    const { container, rerender } = render(<BpmnSvg model={result.model} />);
    const kinds = [...container.querySelectorAll('g[data-container-kind]')].map(
      (g) => g.getAttribute('data-container-kind')
    );
    rerender(<BpmnSvg diagramIndex={3} model={result.model} />);

    expect(kinds).toEqual(['participant', 'lane', 'participant', 'lane']);
    expect(container.querySelector('svg')).toBeNull();
  });
});
