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

import { Point, ShapeMove } from './bpmn.types';
import { AddKind, Routing } from './bpmnEdit.constants';

export interface ProcessCanvasProps {
  xml: string;
  /** which diagram of a multi-diagram file to show, defaults to the first */
  diagramIndex?: number;
  /** how many assets each element links to, drawn as a count badge on the element */
  linkCounts?: Readonly<Record<string, number>>;
  /** the health of the data each element links, drawn as a ring around it and named chips under it */
  linkedData?: ReadonlyMap<string, LinkedDataMark>;
  /** shows the switch that turns `linkedData` on and off in the canvas controls */
  linkedDataToggle?: { isOn: boolean; onToggle: () => void };
  selectedElementId?: string;
  /** called with the element id, or undefined when the background is clicked */
  onSelectElement?: (elementId: string | undefined) => void;
  /** turns on the edit mode; every change is reported here and applied to `xml` by the owner */
  edit?: ProcessCanvasEdit;
}

export type DataHealth = 'pass' | 'warn' | 'fail';

export interface LinkedDataMark {
  /** the worst health among the element's assets */
  health: DataHealth;
  assets: readonly { id: string; name: string; health: DataHealth }[];
}

export interface ProcessCanvasEdit {
  canRedo: boolean;
  canUndo: boolean;
  routing: Routing;
  onAdd: (kind: AddKind, at: Point, containerId?: string) => void;
  onAppend: (sourceId: string, kind: AddKind) => void;
  onConnect: (sourceId: string, targetId: string) => void;
  onDelete: (id: string) => void;
  onMove: (moves: ShapeMove[]) => void;
  onNudge: (id: string, dx: number, dy: number) => void;
  onRedo: () => void;
  onRename: (id: string, name: string) => void;
  onRoutingChange: (routing: Routing) => void;
  onUndo: () => void;
}

export interface Connecting {
  from: string;
  /** where the pointer is, in client pixels */
  pointer?: Point;
}

export interface Renaming {
  id: string;
  name: string;
}
