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

import { ReactElement } from 'react';
import { EventDefinitionKind, LoopKind, TaskKind } from './bpmn.types';
import { GLYPH_WIDTH, GRAY_600, PAPER, THIN } from './BpmnGlyphs.constants';

const PENTAGON = 'M0,-9 L8.6,-2.8 L5.3,7.3 H-5.3 L-8.6,-2.8 Z';
const PLUS = 'M-2.5,-9 H2.5 V-2.5 H9 V2.5 H2.5 V9 H-2.5 V2.5 H-9 V-2.5 H-2.5 Z';
const CROSS =
  'M-8,-5 L-5,-8 L0,-3 L5,-8 L8,-5 L3,0 L8,5 L5,8 L0,3 L-5,8 L-8,5 L-3,0 Z';
const TICKS = Array.from({ length: 12 }, (_, i) => {
  const a = (i * Math.PI) / 6;
  const [c, s] = [Math.cos(a), Math.sin(a)];

  return `M${(c * 8).toFixed(2)},${(s * 8).toFixed(2)} L${(c * 10).toFixed(
    2
  )},${(s * 10).toFixed(2)}`;
}).join(' ');

interface EventMarkerProps {
  definition: EventDefinitionKind;
  isParallelMultiple: boolean;
  /** throwing events draw the marker solid, catching events as an outline */
  isThrow: boolean;
  radius: number;
}

const solidOrOutline = (isThrow: boolean) => ({
  fill: isThrow ? 'currentColor' : 'none',
  stroke: 'currentColor',
  strokeWidth: THIN,
  strokeLinejoin: 'round' as const,
});

/** The pictogram of an event definition, centered on the event. Drawn in a 36 unit frame. */
export const EventMarker = ({
  definition,
  isParallelMultiple,
  isThrow,
  radius,
}: EventMarkerProps) => {
  const paint = solidOrOutline(isThrow);
  const inverse = isThrow ? PAPER : 'currentColor';
  const icons: Record<EventDefinitionKind, ReactElement | null> = {
    none: null,
    message: (
      <>
        <rect height="13" width="18" x="-9" y="-6.5" {...paint} />
        <path
          d="M-9,-6.5 L0,1 L9,-6.5"
          fill="none"
          stroke={inverse}
          strokeWidth={THIN}
        />
      </>
    ),
    timer: (
      <>
        <circle fill={PAPER} r="10" stroke="currentColor" strokeWidth={THIN} />
        <path d={TICKS} fill="none" stroke="currentColor" />
        <path
          d="M0,-7 V0 L5,3"
          fill="none"
          stroke="currentColor"
          strokeWidth={THIN}
        />
      </>
    ),
    error: (
      <path
        d="M8.8,-8.5 L4.4,8.2 L-1.4,-1.5 L-8.4,8.7 L-4.4,-8.6 L1.6,1.5 Z"
        {...paint}
      />
    ),
    escalation: <path d="M0,-10 L8,9 L0,3 L-8,9 Z" {...paint} />,
    compensate: <path d="M-9.5,0 L-1,-7 V7 Z M-0.5,0 L9,-7 V7 Z" {...paint} />,
    conditional: (
      <>
        <rect
          fill="none"
          height="18"
          stroke="currentColor"
          strokeWidth={THIN}
          width="14"
          x="-7"
          y="-9"
        />
        <path
          d="M-4,-5 H4 M-4,-1.5 H4 M-4,2 H4 M-4,5.5 H4"
          stroke="currentColor"
        />
      </>
    ),
    link: <path d="M-9,-4 H1 V-8 L9,0 L1,8 V4 H-9 Z" {...paint} />,
    signal: <path d="M0,-9 L9,7 H-9 Z" {...paint} />,
    terminate: <circle fill="currentColor" r="9" stroke="currentColor" />,
    cancel: (
      <path d={CROSS} {...paint} fill={isThrow ? 'currentColor' : 'none'} />
    ),
    multiple: <path d={PENTAGON} {...paint} />,
  };
  const key = isParallelMultiple ? null : definition;

  return (
    <g
      data-marker={isParallelMultiple ? 'parallelMultiple' : definition}
      data-throw={isThrow}
      transform={`scale(${radius / 18})`}>
      {key === null ? <path d={PLUS} {...paint} /> : icons[key]}
    </g>
  );
};

const TASK_GLYPHS: Record<TaskKind, string | null> = {
  task: null,
  userTask:
    'M8 7.5a2.75 2.75 0 1 0 0-5.5 2.75 2.75 0 0 0 0 5.5zM2.5 14.5c.5-2.7 2.7-4.3 5.5-4.3s5 1.6 5.5 4.3',
  serviceTask:
    'M8 5.5a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5zM8 1.5v2M8 12.5v2M1.5 8h2M12.5 8h2M3.4 3.4l1.4 1.4M11.2 11.2l1.4 1.4M3.4 12.6l1.4-1.4M11.2 4.8l1.4-1.4',
  scriptTask: 'M4.5 1.5h7l2 2v11h-9zM6.5 5.5h5M6.5 8.5h5M6.5 11.5h3',
  businessRuleTask: 'M1.5 2.5h13v11h-13zM1.5 6h13M5.5 6v7.5',
  manualTask:
    'M4.5 8V4a1 1 0 0 1 2 0v3.5M6.5 7V2.8a1 1 0 0 1 2 0V7M8.5 7V3.5a1 1 0 0 1 2 0V8M10.5 8V5.5a1 1 0 0 1 2 0V10c0 2.6-1.9 4.5-4.5 4.5S3.5 12.6 3.5 10V8.5a1 1 0 0 1 1-1',
  sendTask: 'M1.5 4h13v9h-13zM1.5 4L8 9l6.5-5',
  receiveTask: 'M1.5 4h13v9h-13zM1.5 4L8 9l6.5-5M1.5 13l5-4.3M14.5 13l-5-4.3',
};

/** Task type pictograms in a 16 unit box. */
export const TaskTypeIcon = ({ kind }: { kind: TaskKind }) => {
  const d = TASK_GLYPHS[kind];

  return d ? (
    <g data-icon={kind}>
      <path
        d={d}
        fill="none"
        stroke={GRAY_600}
        strokeLinecap="round"
        strokeLinejoin="round"
        strokeWidth={GLYPH_WIDTH}
      />
    </g>
  ) : null;
};

export type ActivityMarkerKind =
  | 'collapsed'
  | 'adHoc'
  | 'compensation'
  | `loop-${Exclude<LoopKind, 'none'>}`;

const line = {
  fill: 'none',
  stroke: 'currentColor',
  strokeLinecap: 'round' as const,
  strokeLinejoin: 'round' as const,
  strokeWidth: GLYPH_WIDTH,
};

/** Bottom-center activity markers in a 14 unit box. */
export const ActivityMarker = ({ kind }: { kind: ActivityMarkerKind }) => {
  const icons: Record<ActivityMarkerKind, ReactElement> = {
    collapsed: (
      <>
        <rect height="14" width="14" {...line} />
        <path d="M7,3 V11 M3,7 H11" {...line} />
      </>
    ),
    adHoc: <path d="M0,8 Q3.5,1 7,7 T14,6" {...line} />,
    compensation: (
      <path d="M0,7 L7,2 V12 Z M7,7 L14,2 V12 Z" {...line} fill={PAPER} />
    ),
    'loop-standard': (
      <>
        <path d="M10.5,11 A5,5 0 1 1 12,6" {...line} />
        <path
          d="M13.5,3 L12,7.5 L8.5,5 Z"
          fill="currentColor"
          stroke="currentColor"
        />
      </>
    ),
    'loop-parallel': (
      <path
        d="M2.5,1 V13 M7,1 V13 M11.5,1 V13"
        fill="none"
        stroke="currentColor"
        strokeWidth={2.2}
      />
    ),
    'loop-sequential': (
      <path
        d="M1,2.5 H13 M1,7 H13 M1,11.5 H13"
        fill="none"
        stroke="currentColor"
        strokeWidth={2.2}
      />
    ),
  };

  return (
    <g color={GRAY_600} data-marker={kind}>
      {icons[kind]}
    </g>
  );
};
