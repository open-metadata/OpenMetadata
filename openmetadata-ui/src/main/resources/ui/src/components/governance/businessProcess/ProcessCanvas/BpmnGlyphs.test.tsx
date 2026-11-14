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
import { ShapeInfo } from './bpmn.types';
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
      'Approve the purchase order'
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
      'translate(19,60) rotate(-90)'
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
    ).toContain('--tw-background-color-primary');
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

describe('ShapeGlyph look', () => {
  const ring = (kind: string) =>
    inSvg(
      <ShapeGlyph
        info={shapeInfo({ kind: kind as 'startEvent' })}
        shape={diShape({ bounds: { x: 0, y: 0, width: 36, height: 36 } })}
      />
    ).querySelector('circle');

  it('draws start and end events with their own stroke colour and width', () => {
    expect(ring('startEvent')?.getAttribute('stroke')).toContain(
      '--tw-color-utility-success-600'
    );
    expect(ring('startEvent')?.getAttribute('stroke-width')).toBe('2');
    expect(ring('endEvent')?.getAttribute('stroke')).toContain(
      '--tw-color-utility-error-600'
    );
    expect(ring('endEvent')?.getAttribute('stroke-width')).toBe('3.5');
    expect(ring('endEvent')?.getAttribute('r')).toBe('18');
  });

  it('outlines a selected shape 6px out, and a connect target solid in green', () => {
    const outline = (props: {
      isSelected?: boolean;
      isConnectTarget?: boolean;
    }) =>
      inSvg(
        <ShapeGlyph
          info={shapeInfo({ kind: 'task' })}
          shape={diShape({ bounds: { x: 0, y: 0, width: 100, height: 80 } })}
          {...props}
        />
      ).querySelector('[data-marker="selection"]');

    expect(outline({})).toBeNull();
    expect(outline({ isSelected: true })?.getAttribute('x')).toBe('-6');
    expect(outline({ isSelected: true })?.getAttribute('width')).toBe('112');
    expect(
      outline({ isSelected: true })?.getAttribute('stroke-dasharray')
    ).toBe('4 3');
    expect(
      outline({ isConnectTarget: true })?.getAttribute('stroke-dasharray')
    ).toBeNull();
    expect(
      outline({ isConnectTarget: true })?.getAttribute('stroke')
    ).toContain('--tw-color-utility-success-500');
  });

  it('puts the asset count in a pill at the bottom right of an activity', () => {
    const c = inSvg(
      <ShapeGlyph
        info={shapeInfo({ kind: 'task' })}
        linkCount={3}
        shape={diShape({ bounds: { x: 0, y: 0, width: 132, height: 76 } })}
      />
    );
    const pill = c.querySelector('[data-testid="bpmn-link-badge"] rect');

    expect([pill?.getAttribute('x'), pill?.getAttribute('y')]).toEqual([
      '96',
      '54',
    ]);
    expect(
      c.querySelector('[data-testid="bpmn-link-badge"]')?.textContent
    ).toBe('3');
  });

  it('counts the linked assets of an activity only, as the prototype does, and never of a data store', () => {
    const badgeOf = (kind: ShapeInfo['kind']) =>
      inSvg(
        <ShapeGlyph
          info={shapeInfo({ kind })}
          linkCount={2}
          shape={diShape({ bounds: { x: 0, y: 0, width: 50, height: 50 } })}
        />
      ).querySelector('[data-testid="bpmn-link-badge"]')?.textContent;

    expect([badgeOf('task'), badgeOf('dataStoreReference')]).toEqual([
      '2',
      undefined,
    ]);
  });

  it('places a gateway name above and left of the diamond', () => {
    const c = inSvg(
      <ShapeGlyph
        info={shapeInfo({ kind: 'exclusiveGateway', name: 'Paid?' })}
        shape={diShape({ bounds: { x: 0, y: 0, width: 50, height: 50 } })}
      />
    );
    const tspan = c.querySelector('tspan');

    expect(c.querySelector('text')?.getAttribute('text-anchor')).toBe('end');
    expect([tspan?.getAttribute('x'), tspan?.getAttribute('y')]).toEqual([
      '17',
      '-6',
    ]);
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
    ).toContain('--tw-background-color-primary');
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
    ).toContain('--tw-color-utility-gray-600');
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

  it('puts the label above the middle of a horizontal segment', () => {
    const c = inSvg(
      <EdgeGlyph
        info={edgeInfo({ kind: 'sequenceFlow', name: 'yes' })}
        points={line}
      />
    );
    const text = c.querySelector('text');

    expect(text?.getAttribute('text-anchor')).toBe('middle');
    expect(c.querySelector('tspan')?.getAttribute('x')).toBe('50');
    expect(c.querySelector('tspan')?.getAttribute('y')).toBe('-7');
  });

  it('puts the label beside the first segment out of a gateway, and beside a vertical one', () => {
    const bend = [
      { x: 0, y: 0 },
      { x: 0, y: 60 },
      { x: 100, y: 60 },
    ];
    const label = (isFromGateway: boolean) =>
      inSvg(
        <EdgeGlyph
          info={edgeInfo({ kind: 'sequenceFlow', name: 'no' })}
          isFromGateway={isFromGateway}
          points={bend}
        />
      ).querySelector('tspan');

    expect(label(true)?.getAttribute('x')).toBe('8');
    expect(label(true)?.getAttribute('y')).toBe('34');
    expect(label(false)?.getAttribute('x')).toBe('50');
    expect(label(false)?.getAttribute('y')).toBe('53');
  });

  it('draws the arrow 7 stroke widths long: 10.5px on a 1.5px flow and 14px on a selected 2px one', () => {
    const arrowLength = (isSelected: boolean) => {
      const points = inSvg(
        <EdgeGlyph
          info={edgeInfo({ kind: 'sequenceFlow' })}
          isSelected={isSelected}
          points={line}
        />
      )
        .querySelector('[data-marker="arrow-end"] polygon')
        ?.getAttribute('points')
        ?.split(' ')
        .map((p) => Number(p.split(',')[0]));

      return Math.max(...(points ?? [])) - Math.min(...(points ?? []));
    };

    expect(arrowLength(false)).toBeCloseTo(10.5);
    expect(arrowLength(true)).toBeCloseTo(14);
  });

  it('lets a click on an HTML label reach the shape under it', () => {
    const canvas = inSvg(
      <GlyphTextContext.Provider value="html">
        <EdgeGlyph
          info={edgeInfo({ kind: 'sequenceFlow', name: 'Yes' })}
          points={line}
        />
      </GlyphTextContext.Provider>
    );

    expect(canvas.querySelector('foreignObject div')?.textContent).toBe('Yes');
    expect(
      (canvas.querySelector('foreignObject div') as HTMLElement).style
        .pointerEvents
    ).toBe('none');
  });

  it('draws a selected flow in brand blue at 2px and an unselected one in gray at 1.5px', () => {
    const edge = (isSelected: boolean) =>
      inSvg(
        <EdgeGlyph
          info={edgeInfo({ kind: 'sequenceFlow' })}
          isSelected={isSelected}
          points={line}
        />
      );
    const line_ = (c: HTMLElement) =>
      c.querySelector('[data-testid="bpmn-edge-line"]');

    expect(line_(edge(true))?.getAttribute('stroke-width')).toBe('2');
    expect(edge(true).querySelector('g')?.getAttribute('color')).toContain(
      '--tw-color-utility-brand-600'
    );
    expect(line_(edge(false))?.getAttribute('stroke-width')).toBe('1.5');
    expect(edge(false).querySelector('g')?.getAttribute('color')).toContain(
      '--tw-color-utility-gray-500'
    );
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
    expect(lines[0].getAttribute('y')).toBe('53');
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
