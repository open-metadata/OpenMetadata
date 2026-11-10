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

import { act, render, screen } from '@testing-library/react';
import { ReactNode } from 'react';
import { Edge, Node } from 'reactflow';
import ProcessCanvas from './ProcessCanvas';
import { COLLABORATION_XML } from './ProcessCanvas.mock';

interface CapturedProps {
  nodes: Node[];
  edges: Edge[];
  onNodeClick: (e: unknown, n: Node) => void;
  onEdgeClick: (e: unknown, e2: Edge) => void;
  onPaneClick: () => void;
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
