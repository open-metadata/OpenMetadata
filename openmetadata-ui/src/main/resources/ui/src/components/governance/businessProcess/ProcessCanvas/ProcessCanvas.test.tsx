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
import { ReactNode } from 'react';
import { Connection, Edge, Node } from 'reactflow';
import ProcessCanvas, { ProcessCanvasEdit } from './ProcessCanvas';
import { COLLABORATION_XML } from './ProcessCanvas.mock';

interface CapturedProps {
  nodes: Node[];
  edges: Edge[];
  onNodeClick: (e: unknown, n: Node) => void;
  onEdgeClick: (e: unknown, e2: Edge) => void;
  onPaneClick: () => void;
  onConnect: (c: Connection) => void;
  onNodeDoubleClick: (e: unknown, n: Node) => void;
  onNodeDragStop: (e: unknown, n: Node, all: Node[]) => void;
  onNodesChange?: unknown;
  nodesDraggable: boolean;
  nodeTypes: Record<string, unknown>;
  children: ReactNode;
}

// The real <ReactFlow> cannot measure itself in jsdom, so a recorder captures
// the props the canvas builds; the real node and edge renderers are exercised
// through the glyph tests.
let mockProps: CapturedProps;

jest.mock('reactflow', () => {
  const actual = jest.requireActual('reactflow');

  return {
    ...actual,
    __esModule: true,
    default: (props: CapturedProps) => {
      mockProps = props;

      return <>{props.children}</>;
    },
  };
});

jest.mock(
  '../../../WorkflowDefinitions/WorkflowBuilder/CustomControls',
  () => ({
    CustomControls: () => <div data-testid="workflow-controls" />,
  })
);

describe('ProcessCanvas', () => {
  it('hands reactflow parents before children and the link and selection state', () => {
    render(
      <ProcessCanvas
        linkedElementIds={['taskA']}
        selectedElementId="sub"
        xml={COLLABORATION_XML}
      />
    );

    const ids = mockProps.nodes.map((n) => n.id);

    expect(ids).toEqual([
      'poolA',
      'poolB',
      'laneBottom',
      'laneTop',
      'taskB',
      'sub',
      'startA',
      'taskA',
      'innerStart',
      'innerTask',
    ]);
    expect(mockProps.nodes.find((n) => n.id === 'innerTask')).toMatchObject({
      parentNode: 'sub',
      position: { x: 80, y: 50 },
    });
    expect(mockProps.nodes.filter((n) => n.selected).map((n) => n.id)).toEqual([
      'sub',
    ]);
    expect(
      mockProps.nodes.filter((n) => n.data.isLinked).map((n) => n.id)
    ).toEqual(['taskA']);
    expect(mockProps.edges.map((e) => e.id)).toEqual([
      'f1',
      'f2',
      'innerFlow',
      'mf1',
    ]);
  });

  it('keeps the node and edge type maps stable across renders', () => {
    const { rerender } = render(<ProcessCanvas xml={COLLABORATION_XML} />);
    const first = mockProps.nodeTypes;
    rerender(
      <ProcessCanvas selectedElementId="taskA" xml={COLLABORATION_XML} />
    );

    expect(mockProps.nodeTypes).toBe(first);
  });

  it('reports the clicked element and clears the selection on a background click', () => {
    const onSelectElement = jest.fn();
    render(
      <ProcessCanvas
        xml={COLLABORATION_XML}
        onSelectElement={onSelectElement}
      />
    );

    act(() => {
      mockProps.onNodeClick({}, { id: 'taskA' } as Node);
      mockProps.onEdgeClick({}, { id: 'f1' } as Edge);
      mockProps.onPaneClick();
    });

    expect(onSelectElement.mock.calls).toEqual([
      ['taskA'],
      ['f1'],
      [undefined],
    ]);
  });

  it('shows the parse error instead of a canvas for malformed XML', () => {
    render(<ProcessCanvas xml="<a><b></a>" />);

    expect(screen.getByTestId('process-canvas-error')).toBeInTheDocument();
    expect(screen.queryByTestId('process-canvas')).toBeNull();
  });

  it('renders the reused workflow controls inside the clipping host', () => {
    render(<ProcessCanvas xml={COLLABORATION_XML} />);

    expect(screen.getByTestId('process-canvas')).toContainElement(
      screen.getByTestId('workflow-controls')
    );
  });
});

describe('ProcessCanvas edit mode', () => {
  const makeEdit = (): ProcessCanvasEdit => ({
    canRedo: false,
    canUndo: true,
    onAdd: jest.fn(),
    onConnect: jest.fn(),
    onMove: jest.fn(),
    onRedo: jest.fn(),
    onRename: jest.fn(),
    onUndo: jest.fn(),
  });

  it('stays a plain viewer without the edit prop', () => {
    render(<ProcessCanvas xml={COLLABORATION_XML} />);

    expect(mockProps.nodesDraggable).toBe(false);
    expect(mockProps.onNodesChange).toBeUndefined();
    expect(mockProps.nodes.every((n) => !n.draggable)).toBe(true);
    expect(screen.queryByTestId('process-palette')).toBeNull();
  });

  it('makes every node draggable and offers the palette', () => {
    render(<ProcessCanvas edit={makeEdit()} xml={COLLABORATION_XML} />);

    expect(mockProps.nodesDraggable).toBe(true);
    expect(mockProps.nodes.every((n) => n.draggable && n.data.isEditable)).toBe(
      true
    );
    expect(screen.getByTestId('process-palette')).toBeInTheDocument();
  });

  it('reports a connection between two nodes and ignores an incomplete one', () => {
    const edit = makeEdit();
    render(<ProcessCanvas edit={edit} xml={COLLABORATION_XML} />);

    act(() => {
      mockProps.onConnect({ source: 'startA', target: 'taskA' } as Connection);
      mockProps.onConnect({ source: 'startA', target: null } as Connection);
    });

    expect(edit.onConnect).toHaveBeenCalledTimes(1);
    expect(edit.onConnect).toHaveBeenCalledWith('startA', 'taskA');
  });

  it('reports the absolute bounds of a dragged child and nothing for a drag that went nowhere', () => {
    const edit = makeEdit();
    render(<ProcessCanvas edit={edit} xml={COLLABORATION_XML} />);
    const inner = mockProps.nodes.find((n) => n.id === 'innerTask') as Node;

    act(() => {
      mockProps.onNodeDragStop({}, inner, [
        {
          ...inner,
          position: { x: 90, y: 60 },
          positionAbsolute: { x: 230, y: 190 },
        },
      ]);
      mockProps.onNodeDragStop({}, inner, [
        { ...inner, positionAbsolute: { x: 220, y: 180 } },
      ]);
    });

    expect(edit.onMove).toHaveBeenCalledTimes(1);
    expect(edit.onMove).toHaveBeenCalledWith([
      { id: 'innerTask', bounds: { x: 230, y: 190, width: 100, height: 80 } },
    ]);
  });

  it('adds a palette element at the view center inside the container under it', () => {
    const edit = makeEdit();
    render(<ProcessCanvas edit={edit} xml={COLLABORATION_XML} />);

    fireEvent.click(screen.getByTestId('palette-task'));

    expect(edit.onAdd).toHaveBeenCalledWith('task', { x: 0, y: 0 }, 'poolA');
  });

  it('adds a lane to the selected pool', () => {
    const edit = makeEdit();
    render(
      <ProcessCanvas
        edit={edit}
        selectedElementId="poolB"
        xml={COLLABORATION_XML}
      />
    );

    fireEvent.click(screen.getByTestId('palette-lane'));

    expect(edit.onAdd).toHaveBeenCalledWith('lane', { x: 0, y: 0 }, 'poolB');
  });

  it('renames an element on double click from its current name', () => {
    const edit = makeEdit();
    render(<ProcessCanvas edit={edit} xml={COLLABORATION_XML} />);

    act(() => mockProps.onNodeDoubleClick({}, { id: 'taskA' } as Node));
    const input = screen.getByTestId('process-rename-input');

    expect(input).toHaveValue('Review');

    fireEvent.change(input, { target: { value: ' Approve ' } });
    fireEvent.keyDown(input, { key: 'Enter' });

    expect(edit.onRename).toHaveBeenCalledWith('taskA', 'Approve');
    expect(screen.queryByTestId('process-rename')).toBeNull();
  });

  it('does not rename in view mode', () => {
    render(<ProcessCanvas xml={COLLABORATION_XML} />);

    act(() => mockProps.onNodeDoubleClick({}, { id: 'taskA' } as Node));

    expect(screen.queryByTestId('process-rename')).toBeNull();
  });
});
