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

import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { ReactNode } from 'react';
import { Connection, Edge, Node } from 'reactflow';
import ProcessCanvas from './ProcessCanvas';
import { COLLABORATION_XML, makeEdit } from './ProcessCanvas.mock';

interface CapturedProps {
  nodes: Node[];
  edges: Edge[];
  onNodeClick: (e: unknown, n: Node) => void;
  onEdgeClick: (e: unknown, e2: Edge) => void;
  onPaneClick: () => void;
  onConnect: (c: Connection) => void;
  onNodeDoubleClick: (e: unknown, n: Node) => void;
  onNodeMouseEnter: (e: unknown, n: Node) => void;
  onEdgeDoubleClick: (e: unknown, e2: Edge) => void;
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

const EMPTY_XML = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" id="defs">
  <bpmn:process id="P"/>
  <bpmndi:BPMNDiagram id="d"><bpmndi:BPMNPlane id="pl" bpmnElement="P"/></bpmndi:BPMNDiagram>
</bpmn:definitions>`;

describe('ProcessCanvas', () => {
  it('hands reactflow parents before children and the link and selection state', () => {
    render(
      <ProcessCanvas
        linkCounts={{ taskA: 2 }}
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
      mockProps.nodes
        .filter((n) => n.data.linkCount > 0)
        .map((n) => [n.id, n.data.linkCount])
    ).toEqual([['taskA', 2]]);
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

  it('words a document that is not BPMN through the translations', () => {
    render(<ProcessCanvas xml='<definitions xmlns="urn:other"/>' />);

    expect(screen.getByTestId('process-canvas-error')).toHaveTextContent(
      'message.bpmn-root-not-definitions'
    );
  });

  it('tells a viewer the diagram is empty without pointing at a palette they do not have', () => {
    render(<ProcessCanvas xml={EMPTY_XML} />);

    expect(screen.getByTestId('process-canvas-empty')).toHaveTextContent(
      'label.empty-diagram'
    );
    expect(screen.getByTestId('process-canvas-empty')).not.toHaveTextContent(
      'message.bpmn-empty-diagram'
    );
  });

  it('offers an editor the way to fill an empty diagram', () => {
    render(<ProcessCanvas edit={makeEdit()} xml={EMPTY_XML} />);

    expect(screen.getByTestId('process-canvas-empty')).toHaveTextContent(
      'message.bpmn-empty-diagram'
    );
  });

  it('offers zoom and fit controls but no undo to a viewer', () => {
    render(<ProcessCanvas xml={COLLABORATION_XML} />);

    expect(screen.getByTestId('canvas-zoom-level')).toBeInTheDocument();
    expect(screen.getByTestId('canvas-fit')).toBeInTheDocument();
    expect(screen.queryByTestId('canvas-undo')).toBeNull();
  });
});

// The mocked <ReactFlow> renders no nodes, so a stand-in for one lives inside the canvas host.
const nodeOnCanvas = (id: string) => {
  const host = screen.getByTestId('process-canvas').firstElementChild;
  const node = document.createElement('div');
  node.className = 'react-flow__node';
  node.dataset.id = id;
  node.tabIndex = 0;
  host?.append(node);

  return node;
};

const focusedNode = (id: string) => {
  const node = nodeOnCanvas(id);
  node.focus();

  return node;
};

const pressOnFocused = (key: string) =>
  fireEvent.keyDown(document.activeElement ?? document.body, { key });

describe('ProcessCanvas edit mode', () => {
  it('stays a plain viewer without the edit prop', () => {
    render(<ProcessCanvas xml={COLLABORATION_XML} />);

    expect(mockProps.nodesDraggable).toBe(false);
    expect(mockProps.onNodesChange).toBeUndefined();
    expect(mockProps.nodes.every((n) => !n.draggable)).toBe(true);
    expect(screen.queryByTestId('process-palette')).toBeNull();
  });

  it('makes every node draggable and offers the palette and undo', () => {
    render(<ProcessCanvas edit={makeEdit()} xml={COLLABORATION_XML} />);

    expect(mockProps.nodesDraggable).toBe(true);

    const containers = ['poolA', 'poolB', 'laneTop', 'laneBottom'];

    expect(
      mockProps.nodes
        .filter((n) => !containers.includes(n.id))
        .every((n) => n.draggable && n.data.isEditable)
    ).toBe(true);
    expect(
      mockProps.nodes
        .filter((n) => containers.includes(n.id))
        .every((n) => !n.draggable && n.data.isEditable)
    ).toBe(true);
    expect(screen.getByTestId('process-palette')).toBeInTheDocument();
    expect(screen.getByTestId('canvas-undo')).toBeEnabled();
    expect(screen.getByTestId('canvas-redo')).toBeDisabled();
  });

  it('names the palette search by the words it shows and keeps browser history out of it', () => {
    render(<ProcessCanvas edit={makeEdit()} xml={COLLABORATION_XML} />);
    const search = screen.getByRole('textbox', {
      name: 'label.search-elements',
    });

    expect(search).toHaveAttribute('placeholder', 'label.search-elements');
    expect(search).toHaveAttribute('autocomplete', 'off');
  });

  it('draws every canvas control with its own glyph', () => {
    render(<ProcessCanvas edit={makeEdit()} xml={COLLABORATION_XML} />);
    const glyphs = Array.from(
      screen.getByTestId('process-canvas-controls').querySelectorAll('svg'),
      (svg) => svg.innerHTML
    );

    expect(glyphs).toHaveLength(7);
    expect(new Set(glyphs).size).toBe(7);
  });

  it('runs undo and redo from the keyboard and ignores them while typing', () => {
    const edit = { ...makeEdit(), canRedo: true };
    render(
      <>
        <input aria-label="outside" data-testid="outside" />
        <ProcessCanvas edit={edit} xml={COLLABORATION_XML} />
      </>
    );

    fireEvent.keyDown(document.body, { key: 'z', metaKey: true });
    fireEvent.keyDown(document.body, {
      key: 'z',
      metaKey: true,
      shiftKey: true,
    });
    fireEvent.keyDown(document.body, { key: 'y', ctrlKey: true });
    fireEvent.keyDown(screen.getByTestId('outside'), {
      key: 'z',
      metaKey: true,
    });

    expect(edit.onUndo).toHaveBeenCalledTimes(1);
    expect(edit.onRedo).toHaveBeenCalledTimes(2);
  });

  it('deletes and nudges the selected element from the keyboard', () => {
    const edit = makeEdit();
    render(
      <ProcessCanvas
        edit={edit}
        selectedElementId="taskA"
        xml={COLLABORATION_XML}
      />
    );

    const node = focusedNode('taskA');
    fireEvent.keyDown(node, { key: 'ArrowRight' });
    fireEvent.keyDown(node, { key: 'ArrowUp', shiftKey: true });
    fireEvent.keyDown(node, { key: 'Delete' });

    expect((edit.onNudge as jest.Mock).mock.calls).toEqual([
      ['taskA', 10, 0],
      ['taskA', 0, -50],
    ]);
    expect(edit.onDelete).toHaveBeenCalledWith('taskA');
  });

  it('ignores Delete and Backspace when focus is not in the canvas', () => {
    const edit = makeEdit();
    render(
      <>
        <button data-testid="outside">outside</button>
        <ProcessCanvas
          edit={edit}
          selectedElementId="taskA"
          xml={COLLABORATION_XML}
        />
      </>
    );

    fireEvent.keyDown(document.body, { key: 'Backspace' });
    fireEvent.keyDown(screen.getByTestId('outside'), { key: 'Delete' });
    fireEvent.keyDown(screen.getByTestId('process-context-pad'), {
      key: 'Delete',
    });

    expect(edit.onDelete).not.toHaveBeenCalled();
  });

  it('leaves the arrow keys, Enter and Space alone when focus is outside the canvas', () => {
    const edit = makeEdit();
    render(
      <>
        <button data-testid="panel">panel</button>
        <ProcessCanvas
          edit={edit}
          selectedElementId="taskA"
          xml={COLLABORATION_XML}
        />
      </>
    );
    nodeOnCanvas('taskA');

    screen.getByTestId('panel').focus();
    ['ArrowDown', 'Enter', ' '].forEach(pressOnFocused);
    screen.getByTestId('panel').blur();

    expect(document.activeElement).toBe(document.body);

    ['ArrowDown', 'Enter', ' '].forEach(pressOnFocused);

    expect(edit.onNudge).not.toHaveBeenCalled();
    expect(screen.queryByTestId('process-rename')).toBeNull();
  });

  it('connects from the keyboard: Connect on the pad, then Enter on the target node', () => {
    const edit = makeEdit();
    render(
      <ProcessCanvas
        edit={edit}
        selectedElementId="taskA"
        xml={COLLABORATION_XML}
      />
    );

    fireEvent.click(screen.getByTestId('pad-connect'));
    fireEvent.keyDown(focusedNode('taskB'), { key: 'Enter' });

    expect(edit.onConnect).toHaveBeenCalledWith('taskA', 'taskB');

    fireEvent.keyDown(focusedNode('taskB'), { key: 'Enter' });

    expect(edit.onConnect).toHaveBeenCalledTimes(1);
  });

  it('marks a hovered node as the connect target only once a connection is being drawn', () => {
    render(
      <ProcessCanvas
        edit={makeEdit()}
        selectedElementId="taskA"
        xml={COLLABORATION_XML}
      />
    );
    const taskB = () => mockProps.nodes.find((n) => n.id === 'taskB');
    const hover = () =>
      act(() => mockProps.onNodeMouseEnter({}, taskB() as Node));

    hover();
    fireEvent.click(screen.getByTestId('pad-connect'));

    expect(taskB()?.data.isConnectTarget).toBeUndefined();

    hover();

    expect(taskB()?.data.isConnectTarget).toBe(true);
  });

  it('cancels a keyboard connect with Escape', () => {
    const edit = makeEdit();
    render(
      <ProcessCanvas
        edit={edit}
        selectedElementId="taskA"
        xml={COLLABORATION_XML}
      />
    );

    fireEvent.click(screen.getByTestId('pad-connect'));
    fireEvent.keyDown(focusedNode('taskB'), { key: 'Escape' });
    fireEvent.keyDown(focusedNode('taskB'), { key: 'Enter' });

    expect(edit.onConnect).not.toHaveBeenCalled();
  });

  it('offers the context pad for the selection and appends through it', () => {
    const edit = makeEdit();
    render(
      <ProcessCanvas
        edit={edit}
        selectedElementId="taskA"
        xml={COLLABORATION_XML}
      />
    );

    fireEvent.click(screen.getByTestId('pad-append-endEvent'));
    fireEvent.click(screen.getByTestId('pad-delete'));

    expect(edit.onAppend).toHaveBeenCalledWith('taskA', 'endEvent');
    expect(edit.onDelete).toHaveBeenCalledWith('taskA');
  });

  it("draws the pad's user task inside a task body and its task and gateway at stroke 1.6, as the prototype's pad does", () => {
    render(
      <ProcessCanvas
        edit={makeEdit()}
        selectedElementId="taskA"
        xml={COLLABORATION_XML}
      />
    );
    const pathOf = (kind: string) =>
      screen.getByTestId(`pad-append-${kind}`).querySelector('path');

    expect(pathOf('userTask')?.getAttribute('d')).toBe(
      'M4 6h16a2.5 2.5 0 0 1 2.5 2.5v7A2.5 2.5 0 0 1 20 18H4a2.5 2.5 0 0 1-2.5-2.5v-7A2.5 2.5 0 0 1 4 6zM12 11.2a1.7 1.7 0 1 0 0-3.4 1.7 1.7 0 0 0 0 3.4zM9 15.5c.4-1.5 1.5-2.4 3-2.4s2.6.9 3 2.4'
    );
    expect(
      ['task', 'userTask', 'exclusiveGateway', 'endEvent'].map((kind) =>
        pathOf(kind)?.getAttribute('stroke-width')
      )
    ).toEqual(['1.6', '1.5', '1.6', '3']);
  });

  it('announces the selection and names each element by type and name', () => {
    render(<ProcessCanvas selectedElementId="taskA" xml={COLLABORATION_XML} />);

    expect(
      screen.getByTestId('process-selection-announcement')
    ).toHaveAttribute('aria-live', 'polite');
    expect(mockProps.nodes.find((n) => n.id === 'taskA')?.ariaLabel).toContain(
      'Review'
    );
  });

  it('has no pad, palette or editing keys in view mode', () => {
    const onSelect = jest.fn();
    render(
      <ProcessCanvas
        selectedElementId="taskA"
        xml={COLLABORATION_XML}
        onSelectElement={onSelect}
      />
    );

    fireEvent.keyDown(document.body, { key: 'Delete' });
    fireEvent.keyDown(document.body, { key: 'ArrowRight' });

    expect(screen.queryByTestId('process-context-pad')).toBeNull();
    expect(screen.queryByTestId('process-connect-handle')).toBeNull();
    expect(screen.queryByTestId('process-palette')).toBeNull();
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

  it('moves nothing on a click of an off-grid shape and snaps a real drag of it', () => {
    const edit = makeEdit();
    render(
      <ProcessCanvas
        edit={edit}
        xml={COLLABORATION_XML.replace(
          '<dc:Bounds x="140" y="20" width="100" height="80"/>',
          '<dc:Bounds x="142" y="23" width="100" height="80"/>'
        )}
      />
    );
    const task = mockProps.nodes.find((n) => n.id === 'taskA') as Node;

    act(() =>
      mockProps.onNodeDragStop({}, task, [
        { ...task, positionAbsolute: { x: 142, y: 23 } },
      ])
    );

    expect(edit.onMove).not.toHaveBeenCalled();

    act(() =>
      mockProps.onNodeDragStop({}, task, [
        { ...task, positionAbsolute: { x: 187, y: 64 } },
      ])
    );

    expect(edit.onMove).toHaveBeenCalledWith([
      { id: 'taskA', bounds: { x: 190, y: 60, width: 100, height: 80 } },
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

  describe('focus after a keyboard Delete', () => {
    const deleteFocused = (ids: string[], deleted: string) => {
      const edit = makeEdit();
      const onSelectElement = jest.fn();
      const canvas = (selectedElementId: string | undefined, xml: string) => (
        <ProcessCanvas
          edit={edit}
          selectedElementId={selectedElementId}
          xml={xml}
          onSelectElement={onSelectElement}
        />
      );
      const { rerender } = render(canvas(deleted, COLLABORATION_XML));
      const nodes = Object.fromEntries(ids.map((id) => [id, nodeOnCanvas(id)]));
      nodes[deleted].focus();
      // React Flow unmounts the node once the model loses it
      (edit.onDelete as jest.Mock).mockImplementation(() => {
        nodes[deleted].remove();
        rerender(
          canvas(
            undefined,
            COLLABORATION_XML.replace(
              '</semantic:definitions>',
              '<!-- deleted --></semantic:definitions>'
            )
          )
        );
      });
      pressOnFocused('Delete');

      return {
        edit,
        nodes,
        select: (id: string) => rerender(canvas(id, COLLABORATION_XML)),
        onSelectElement,
      };
    };

    it('moves focus to the next element, and the arrow keys act on it once it is selected', async () => {
      const { edit, nodes, select, onSelectElement } = deleteFocused(
        ['taskA', 'innerTask', 'taskB'],
        'innerTask'
      );

      await waitFor(() => expect(document.activeElement).toBe(nodes.taskB));

      pressOnFocused('ArrowDown');

      expect(edit.onNudge).not.toHaveBeenCalled();

      pressOnFocused('Enter');

      expect(onSelectElement).toHaveBeenCalledWith('taskB');

      select('taskB');
      pressOnFocused('ArrowDown');

      expect(edit.onNudge).toHaveBeenCalledTimes(1);
      expect(edit.onNudge).toHaveBeenCalledWith('taskB', 0, 10);
    });

    it('moves focus to the previous element when the deleted one was last', async () => {
      const { nodes } = deleteFocused(['taskA', 'innerTask', 'taskB'], 'taskB');

      await waitFor(() => expect(document.activeElement).toBe(nodes.innerTask));
    });

    it('falls back to a canvas control when no element is left', async () => {
      deleteFocused(['taskA'], 'taskA');

      await waitFor(() =>
        expect(document.activeElement).toBe(screen.getByTestId('canvas-undo'))
      );
    });
  });

  it('ignores canvas shortcuts typed in the rename field and logs no React Aria warning', () => {
    const errors = jest.spyOn(console, 'error').mockImplementation(() => {});
    const edit = makeEdit();
    render(
      <ProcessCanvas
        edit={edit}
        selectedElementId="taskA"
        xml={COLLABORATION_XML}
      />
    );
    focusedNode('taskA');
    pressOnFocused('Enter');
    const input = screen.getByTestId('process-rename-input');

    ['Delete', 'Backspace', 'ArrowLeft', 'ArrowDown'].forEach((key) =>
      fireEvent.keyDown(input, { key })
    );

    expect(screen.getByTestId('process-rename')).toBeInTheDocument();
    expect(edit.onDelete).not.toHaveBeenCalled();
    expect(edit.onNudge).not.toHaveBeenCalled();
    expect(errors.mock.calls.flat().join(' ')).not.toContain('stopPropagation');

    errors.mockRestore();
  });

  it.each([
    ['Enter', 'Enter'],
    ['Escape', 'Escape'],
  ])(
    'returns focus to the renamed node when %s closes the rename, so its keys keep working',
    (_, key) => {
      const edit = makeEdit();
      render(
        <ProcessCanvas
          edit={edit}
          selectedElementId="taskA"
          xml={COLLABORATION_XML}
        />
      );
      const node = focusedNode('taskA');
      pressOnFocused('Enter');

      expect(document.activeElement).toBe(
        screen.getByTestId('process-rename-input')
      );

      pressOnFocused(key);

      expect(screen.queryByTestId('process-rename')).toBeNull();
      expect(document.activeElement).toBe(node);

      pressOnFocused('ArrowDown');
      pressOnFocused('Delete');

      expect(edit.onNudge).toHaveBeenCalledWith('taskA', 0, 10);
      expect(edit.onDelete).toHaveBeenCalledWith('taskA');
    }
  );

  it('returns focus to a renamed node whose id holds a quote', () => {
    const id = 'Q3"close';
    const xml = COLLABORATION_XML.replaceAll(
      '"taskA"',
      '"Q3&quot;close"'
    ).replaceAll('>taskA<', '>Q3"close<');
    const edit = makeEdit();
    render(<ProcessCanvas edit={edit} selectedElementId={id} xml={xml} />);
    const node = focusedNode(id);
    pressOnFocused('Enter');

    expect(screen.getByTestId('process-rename-input')).toHaveValue('Review');

    pressOnFocused('Enter');

    expect(screen.queryByTestId('process-rename')).toBeNull();
    expect(document.activeElement).toBe(node);
  });

  it('returns focus to a renamed flow', () => {
    const edit = makeEdit();
    render(<ProcessCanvas edit={edit} xml={COLLABORATION_XML} />);
    const host = screen.getByTestId('process-canvas').firstElementChild;
    const flow = document.createElementNS('http://www.w3.org/2000/svg', 'g');
    flow.setAttribute('class', 'react-flow__edge');
    flow.setAttribute('data-testid', 'rf__edge-mf1');
    flow.setAttribute('tabindex', '0');
    host?.append(flow);
    act(() => mockProps.onEdgeDoubleClick({}, { id: 'mf1' } as Edge));

    pressOnFocused('Enter');

    expect(document.activeElement).toBe(flow);
  });

  it('leaves focus where the user moved it when a rename closes on blur', () => {
    const edit = makeEdit();
    render(
      <>
        <input aria-label="panel" data-testid="panel" />
        <ProcessCanvas edit={edit} xml={COLLABORATION_XML} />
      </>
    );
    nodeOnCanvas('taskA');
    act(() => mockProps.onNodeDoubleClick({}, { id: 'taskA' } as Node));
    fireEvent.change(screen.getByTestId('process-rename-input'), {
      target: { value: 'Approve' },
    });

    act(() => screen.getByTestId('panel').focus());

    expect(edit.onRename).toHaveBeenCalledWith('taskA', 'Approve');
    expect(screen.queryByTestId('process-rename')).toBeNull();
    expect(document.activeElement).toBe(screen.getByTestId('panel'));
  });

  it('does not rename in view mode', () => {
    render(<ProcessCanvas xml={COLLABORATION_XML} />);

    act(() => mockProps.onNodeDoubleClick({}, { id: 'taskA' } as Node));

    expect(screen.queryByTestId('process-rename')).toBeNull();
  });
});
