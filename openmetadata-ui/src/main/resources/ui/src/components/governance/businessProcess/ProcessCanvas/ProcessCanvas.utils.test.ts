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
import { TFunction } from 'i18next';
import { ShapeInfo } from './bpmn.types';
import { parseBpmnXml } from './bpmnParse.utils';
import { COLLABORATION_XML } from './ProcessCanvas.mock';
import {
  accessibleName,
  defaultElementName,
  fitViewport,
  renameAnchor,
  snapTo,
  toScreen,
} from './ProcessCanvas.utils';

const t = ((key: string) => key) as unknown as TFunction;

const shape = (over: Partial<ShapeInfo>): ShapeInfo => ({
  id: 'x',
  kind: 'task',
  laneIds: [],
  isCollection: false,
  isParallelEventGateway: false,
  ...over,
});

describe('accessibleName', () => {
  it('joins the type and the name', () => {
    expect(
      accessibleName(shape({ kind: 'userTask', name: 'Validate' }), t)
    ).toBe('label.user-task: Validate');
  });

  it('gives only the type to an unnamed element', () => {
    expect(accessibleName(shape({ kind: 'exclusiveGateway' }), t)).toBe(
      'label.exclusive-gateway'
    );
  });

  it('names a timer or message catch event by its definition', () => {
    expect(
      accessibleName(
        shape({
          kind: 'intermediateCatchEvent',
          event: {
            definition: 'timer',
            isInterrupting: true,
            isParallelMultiple: false,
          },
        }),
        t
      )
    ).toBe('label.timer-event');
  });

  it('falls back to the spaced kind for one it does not know', () => {
    expect(accessibleName(shape({ kind: 'callActivity' }), t)).toBe(
      'Call Activity'
    );
  });
});

describe('snapTo and toScreen', () => {
  it('snaps to the 10 px grid only when on, else rounds', () => {
    expect(snapTo(14, true)).toBe(10);
    expect(snapTo(15, true)).toBe(20);
    expect(snapTo(14.6, false)).toBe(15);
  });

  it('applies the viewport offset and zoom', () => {
    expect(toScreen({ x: 10, y: 20 }, [5, -5, 2])).toEqual({ x: 25, y: 35 });
  });
});

describe('renameAnchor', () => {
  const parsed = parseBpmnXml(COLLABORATION_XML);
  const { model, diagrams } = parsed.ok
    ? { model: parsed.model, diagrams: parsed.model.diagrams }
    : (() => {
        throw new Error('fixture does not parse');
      })();
  const diagram = diagrams[0];

  it('centres the field in an activity and hangs it below an event', () => {
    const task = diagram.shapes.find((s) => s.elementId === 'taskA');
    const start = diagram.shapes.find((s) => s.elementId === 'startA');

    expect(renameAnchor(model, diagram, 'taskA')).toMatchObject({
      placement: 'center',
      anchor: {
        x: (task?.bounds.x ?? 0) + (task?.bounds.width ?? 0) / 2,
        y: (task?.bounds.y ?? 0) + (task?.bounds.height ?? 0) / 2,
      },
    });
    expect(renameAnchor(model, diagram, 'startA')).toMatchObject({
      placement: 'below',
      anchor: {
        x: (start?.bounds.x ?? 0) + (start?.bounds.width ?? 0) / 2,
        y: (start?.bounds.y ?? 0) + (start?.bounds.height ?? 0),
      },
    });
  });

  it('puts the field in the header band of a lane and on the midpoint of a flow', () => {
    expect(renameAnchor(model, diagram, 'laneTop')?.placement).toBe('lane');
    expect(renameAnchor(model, diagram, 'f1')?.placement).toBe('edge');
  });

  it('has nowhere to put a field for an unknown element', () => {
    expect(renameAnchor(model, diagram, 'nope')).toBeUndefined();
  });
});

describe('defaultElementName', () => {
  it('names activities, lanes, pools and data by their type', () => {
    expect(defaultElementName('userTask', t)).toBe('label.user-task');
    expect(defaultElementName('participant', t)).toBe('label.pool');
    expect(defaultElementName('dataStoreReference', t)).toBe(
      'label.data-store'
    );
  });

  it('leaves events and gateways unnamed', () => {
    expect(defaultElementName('endEvent', t)).toBeUndefined();
    expect(defaultElementName('exclusiveGateway', t)).toBeUndefined();
  });
});

describe('fitViewport', () => {
  const size = { width: 1000, height: 640 };

  it('centres an empty diagram at 100%', () => {
    expect(fitViewport([], size)).toEqual({ x: 500, y: 320, zoom: 1 });
  });

  it('caps the zoom at 125% and centres the margin box above a 40px strip', () => {
    const box = { x: 100, y: 100, width: 100, height: 60 };
    const { x, y, zoom } = fitViewport([box], size);

    expect(zoom).toBe(1.25);
    // the margin box is 210 x 106 in diagram units: 90 left, 20 right, 20 top, 26 below
    expect(x).toBeCloseTo((1000 - 210 * 1.25) / 2 - 10 * 1.25);
    expect(y).toBeCloseTo((600 - 106 * 1.25) / 2 - 80 * 1.25);
  });

  it('shrinks a wide diagram to fit the width less 96px, but not below 30%', () => {
    const wide = { x: 0, y: 0, width: 2000, height: 100 };
    const huge = { x: 0, y: 0, width: 30000, height: 100 };

    expect(fitViewport([wide], size).zoom).toBeCloseTo(904 / 2110);
    expect(fitViewport([huge], size).zoom).toBe(0.3);
  });
});
