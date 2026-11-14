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
import { act, fireEvent, render, screen } from '@testing-library/react';
import ProcessCanvas from './ProcessCanvas';
import {
  COLLABORATION_XML,
  FRACTIONAL_XML,
  makeEdit,
} from './ProcessCanvas.mock';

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

  it('shows no React Flow attribution on the canvas, as the prototype has none', () => {
    render(<ProcessCanvas edit={makeEdit()} xml={COLLABORATION_XML} />);

    expect(
      screen.queryByRole('link', { name: 'React Flow attribution' })
    ).toBeNull();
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

  describe('once a browser has measured the shapes', () => {
    const { ResizeObserver } = window;
    const measures: jest.SpyInstance[] = [];

    /** A browser measures a node once it is laid out, after React commits, by its drawing and in whole pixels. */
    const drawnSize = (side: 'width' | 'height') =>
      function (this: HTMLElement) {
        const drawing = this.matches('.react-flow__node')
          ? this.querySelector('svg')
          : null;

        return Math.round(Number(drawing?.getAttribute(side) ?? 0));
      };

    // The canvas then fits the view, here in a 2000 x 1500 pane at its 125 % ceiling, so 25 pixels are 20 units
    const layOut = async () => {
      await act(() => Promise.resolve());
      // React Flow is ready a millisecond after it mounts; the canvas fits the view then, on the next frame
      await act(async () => {
        jest.advanceTimersByTime(100);
      });
    };

    beforeEach(() => {
      window.ResizeObserver = jest
        .fn()
        .mockImplementation(
          (onResize: (entries: { target: Element }[]) => void) => ({
            // in a promise, since jsdom's queueMicrotask callbacks had not run by the time act returned
            observe: (target: Element) =>
              Promise.resolve().then(() => onResize([{ target }])),
            unobserve: jest.fn(),
            disconnect: jest.fn(),
          })
        );
      measures.push(
        jest
          .spyOn(HTMLElement.prototype, 'getBoundingClientRect')
          .mockReturnValue(new DOMRect(0, 0, 2000, 1500)),
        jest
          .spyOn(HTMLElement.prototype, 'offsetWidth', 'get')
          .mockImplementation(drawnSize('width')),
        jest
          .spyOn(HTMLElement.prototype, 'offsetHeight', 'get')
          .mockImplementation(drawnSize('height'))
      );
    });

    afterEach(() => {
      window.ResizeObserver = ResizeObserver;
      measures.splice(0).forEach((measure) => measure.mockRestore());
    });

    it('brings the view back to the fitted zoom when Fit is pressed after a zoom', async () => {
      render(<ProcessCanvas edit={makeEdit()} xml={COLLABORATION_XML} />);
      await layOut();
      const level = () => screen.getByTestId('canvas-zoom-level').textContent;
      const fitted = level();

      const press = async (testId: string) => {
        fireEvent.click(screen.getByTestId(testId));
        await act(async () => {
          jest.advanceTimersByTime(500);
        });
      };

      await press('canvas-zoom-level');

      expect(level()).toBe('100%');

      await press('canvas-fit');

      expect(level()).toBe(fitted);
    });

    it('moves a pool by its header and keeps the size the file stores', async () => {
      const edit = makeEdit();
      render(<ProcessCanvas edit={edit} xml={FRACTIONAL_XML} />);
      await layOut();
      const press = (target: Element | Window, type: string, x: number) =>
        fireEvent(
          target,
          new MouseEvent(type, { ...pointerAt(x, 100), bubbles: true })
        );

      press(screen.getByTestId('bpmn-header-pool'), 'pointerdown', 100);
      press(window, 'pointermove', 125);
      press(window, 'pointerup', 125);

      expect(jest.mocked(edit.onMove).mock.calls).toEqual([
        [
          [
            {
              id: 'pool',
              bounds: { x: 20, y: 0, width: 300.5, height: 200.25 },
            },
          ],
        ],
      ]);
    });

    it('stores a resize only when its handle moved, and only the edge it moved', async () => {
      const edit = makeEdit();
      const { rerender } = render(
        <ProcessCanvas
          edit={edit}
          selectedElementId="pool"
          xml={FRACTIONAL_XML}
        />
      );
      await layOut();
      const rightEdge = () =>
        shapeNode('task').querySelector(
          '.react-flow__resize-control.line.right'
        );

      drag(
        screen
          .getByTestId('bpmn-resize-pool')
          .querySelector('.react-flow__resize-control'),
        { x: 0, y: 0 }
      );
      rerender(
        <ProcessCanvas
          edit={edit}
          selectedElementId="task"
          xml={FRACTIONAL_XML}
        />
      );
      drag(rightEdge(), { x: 0, y: 0 });
      drag(rightEdge(), { x: 25, y: 0 });

      expect(jest.mocked(edit.onMove).mock.calls).toEqual([
        [
          [
            {
              id: 'task',
              bounds: { x: 100.5, y: 60.25, width: 120.4, height: 80.6 },
            },
          ],
        ],
      ]);
    });

    it('grows a pool from its corner handle by as much as it was dragged', async () => {
      const edit = makeEdit();
      render(
        <ProcessCanvas
          edit={edit}
          selectedElementId="pool"
          xml={FRACTIONAL_XML}
        />
      );
      await layOut();

      drag(
        screen
          .getByTestId('bpmn-resize-pool')
          .querySelector('.react-flow__resize-control'),
        { x: 25, y: 25 }
      );

      expect(jest.mocked(edit.onMove).mock.calls).toEqual([
        [
          [
            {
              id: 'pool',
              bounds: { x: 0, y: 0, width: 320.5, height: 220.25 },
            },
          ],
        ],
      ]);
    });

    it('keeps the right and bottom edges where the file has them through a resize from the top-left corner', async () => {
      const edit = makeEdit();
      render(
        <ProcessCanvas
          edit={edit}
          selectedElementId="task"
          xml={FRACTIONAL_XML}
        />
      );
      await layOut();

      drag(
        shapeNode('task').querySelector(
          '.react-flow__resize-control.handle.top.left'
        ),
        { x: -25, y: -25 }
      );

      expect(jest.mocked(edit.onMove).mock.calls).toEqual([
        [
          [
            {
              id: 'task',
              bounds: { x: 80.5, y: 40.25, width: 120.4, height: 100.6 },
            },
          ],
        ],
      ]);
    });
  });
});
