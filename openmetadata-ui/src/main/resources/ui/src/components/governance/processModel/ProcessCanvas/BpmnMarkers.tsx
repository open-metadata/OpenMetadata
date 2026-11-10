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
import { PAPER, THIN } from './BpmnGlyphs.constants';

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

const GEAR_TEETH = Array.from({ length: 8 }, (_, i) => i * 45);

/** Task type pictograms in a 16 unit box. */
export const TaskTypeIcon = ({ kind }: { kind: TaskKind }) => {
  const line = { fill: 'none', stroke: 'currentColor', strokeWidth: 1.2 };
  const icons: Record<TaskKind, ReactElement | null> = {
    task: null,
    userTask: (
      <>
        <circle cx="8" cy="4.5" r="3" {...line} fill={PAPER} />
        <path
          d="M2,15.5 V12 Q2,8.5 8,8.5 Q14,8.5 14,12 V15.5 Z"
          {...line}
          fill={PAPER}
        />
      </>
    ),
    serviceTask: (
      <g transform="translate(8,8)">
        {GEAR_TEETH.map((angle) => (
          <rect
            fill="currentColor"
            height="3"
            key={angle}
            transform={`rotate(${angle})`}
            width="3"
            x="-1.5"
            y="-7.5"
          />
        ))}
        <circle fill={PAPER} r="5" stroke="currentColor" strokeWidth={1.2} />
        <circle fill="none" r="1.8" stroke="currentColor" strokeWidth={1.2} />
      </g>
    ),
    scriptTask: (
      <>
        <path
          d="M4,1.5 H14.5 V12.5 Q14.5,15 12,15 H2.5 Q4.5,15 4.5,12.5 V1.5 Z"
          {...line}
          fill={PAPER}
        />
        <path d="M7,5 H12 M7,8 H12 M7,11 H11" {...line} />
      </>
    ),
    sendTask: (
      <>
        <rect
          height="10"
          width="15"
          x="0.5"
          y="3"
          {...line}
          fill="currentColor"
        />
        <path
          d="M0.5,3 L8,9.5 L15.5,3"
          fill="none"
          stroke={PAPER}
          strokeWidth={1.2}
        />
      </>
    ),
    receiveTask: (
      <>
        <rect height="10" width="15" x="0.5" y="3" {...line} fill={PAPER} />
        <path d="M0.5,3 L8,9.5 L15.5,3" {...line} />
      </>
    ),
    manualTask: (
      <path
        d="M2,9 V6.5 Q2,5.5 3,5.5 Q4,5.5 4,6.5 V3.5 Q4,2.5 5.2,2.5 Q6.4,2.5 6.4,3.5 V3 Q6.4,2 7.6,2 Q8.8,2 8.8,3 V3.8 Q8.8,3 10,3 Q11.2,3 11.2,4 V10.5 Q11.2,14.5 7.2,14.5 Q3.5,14.5 2.6,11 Z"
        {...line}
        fill={PAPER}
      />
    ),
    businessRuleTask: (
      <>
        <rect height="12" width="15" x="0.5" y="2" {...line} fill={PAPER} />
        <rect
          height="4"
          width="15"
          x="0.5"
          y="2"
          {...line}
          fill="currentColor"
        />
        <path d="M0.5,10 H15.5 M6,6 V14" {...line} />
      </>
    ),
  };

  return icons[kind] ? <g data-icon={kind}>{icons[kind]}</g> : null;
};

export type ActivityMarkerKind =
  | 'collapsed'
  | 'adHoc'
  | 'compensation'
  | `loop-${Exclude<LoopKind, 'none'>}`;

const line = { fill: 'none', stroke: 'currentColor', strokeWidth: THIN };

/** Bottom-center activity markers in a 14 unit box. */
export const ActivityMarker = ({ kind }: { kind: ActivityMarkerKind }) => {
  const icons: Record<ActivityMarkerKind, ReactElement> = {
    collapsed: (
      <>
        <rect height="14" width="14" {...line} fill={PAPER} />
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

  return <g data-marker={kind}>{icons[kind]}</g>;
};
