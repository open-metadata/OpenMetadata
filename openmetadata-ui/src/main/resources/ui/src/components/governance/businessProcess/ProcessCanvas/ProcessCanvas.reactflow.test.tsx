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
import { fireEvent, render, screen } from '@testing-library/react';
import ProcessCanvas from './ProcessCanvas';
import { COLLABORATION_XML, makeEdit } from './ProcessCanvas.mock';

// The real React Flow, which ProcessCanvas.test.tsx replaces with a recorder. jsdom measures nothing, so
// the view is never fitted and stays at zoom 1, and a pointer moved n pixels drags n diagram units.
const pointerAt = (x: number, y: number) => ({
  button: 0,
  clientX: x,
  clientY: y,
  view: window,
});

/** React Flow drags and resizes through d3-drag, which follows a pressed pointer on the window. */
const drag = (
  target: Element | null,
  by: { x: number; y: number },
  whileDragging?: () => void
) => {
  fireEvent.mouseDown(target as Element, pointerAt(100, 100));
  fireEvent.mouseMove(window, pointerAt(100 + by.x, 100 + by.y));
  whileDragging?.();
  fireEvent.mouseUp(window, pointerAt(100 + by.x, 100 + by.y));
};

const shapeNode = (id: string) => screen.getByTestId(`rf__node-${id}`);

describe('ProcessCanvas on the real React Flow', () => {
  it('draws every shape again after an edit changes the diagram', () => {
    const { rerender } = render(
      <ProcessCanvas edit={makeEdit()} xml={COLLABORATION_XML} />
    );
    rerender(
      <ProcessCanvas
        edit={makeEdit()}
        xml={COLLABORATION_XML.replace('name="Review"', 'name="Approve"')}
      />
    );

    expect(
      screen.getAllByTestId(/^rf__node-/).map((node) => node.style.visibility)
    ).toEqual(Array(10).fill('visible'));
  });

  it('selects a shape the user starts to drag', () => {
    const onSelectElement = jest.fn();
    render(
      <ProcessCanvas
        edit={makeEdit()}
        selectedElementId="taskB"
        xml={COLLABORATION_XML}
        onSelectElement={onSelectElement}
      />
    );

    drag(shapeNode('taskA'), { x: 30, y: 0 });

    expect(onSelectElement.mock.calls).toEqual([['taskA']]);
  });

  it('keeps the canvas keys on a lane once its resize handle is released', () => {
    const edit = makeEdit();
    render(
      <ProcessCanvas
        edit={edit}
        selectedElementId="laneTop"
        xml={COLLABORATION_XML}
      />
    );

    // focus starts on the page, where a browser leaves it after a press outside every node
    drag(
      screen
        .getByTestId('bpmn-resize-laneTop')
        .querySelector('.react-flow__resize-control'),
      { x: 30, y: 20 }
    );
    fireEvent.keyDown(document.activeElement ?? document.body, {
      key: 'Delete',
    });

    expect(edit.onMove).toHaveBeenCalledWith([
      { id: 'laneTop', bounds: { x: 30, y: 0, width: 500, height: 120 } },
    ]);
    expect(document.activeElement).toBe(shapeNode('laneTop'));
    expect(edit.onDelete).toHaveBeenCalledWith('laneTop');
  });

  it('previews a resize from the top-left corner where the release stores it, with Snap on', () => {
    const edit = makeEdit();
    render(
      <ProcessCanvas
        edit={edit}
        selectedElementId="innerTask"
        xml={COLLABORATION_XML}
      />
    );
    let preview = '';

    drag(
      shapeNode('innerTask').querySelector(
        '.react-flow__resize-control.handle.top.left'
      ),
      { x: -17, y: -13 },
      () => {
        preview = shapeNode('innerTask').style.transform;
      }
    );

    expect(preview).toBe('translate(203px,167px)');
    expect(edit.onMove).toHaveBeenCalledWith([
      { id: 'innerTask', bounds: { x: 203, y: 167, width: 117, height: 93 } },
    ]);
  });
});
