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

import { createContext, CSSProperties, ReactElement, useContext } from 'react';
import {
  Bounds,
  DiShape,
  EdgeInfo,
  EVENT_KINDS,
  GATEWAY_KINDS,
  Point,
  ShapeInfo,
  SUB_PROCESS_KINDS,
  TaskKind,
  TASK_KINDS,
} from './bpmn.types';
import { isOpenActivity } from './bpmnFlow.utils';
import {
  ACCENT,
  ARROW_SIZE,
  BAND,
  DASH_DOTTED,
  DASH_EVENT_SUB_PROCESS,
  DASH_GROUP,
  DASH_MESSAGE,
  DASH_NON_INTERRUPTING,
  DASH_SELECTION,
  DEFAULT_LABEL_WIDTH,
  FONT_FAMILY,
  FONT_SIZE,
  INK,
  LABEL_HALO,
  LINE_HEIGHT,
  PAPER,
  POOL_BAND,
  SELECTION_GAP,
  THICK,
  THIN,
} from './BpmnGlyphs.constants';
import {
  arrowPoints,
  Direction,
  directionAway,
  polylineMidpoint,
  roundedPathOf,
  wrapText,
} from './BpmnGlyphs.utils';
import {
  ActivityMarker,
  ActivityMarkerKind,
  EventMarker,
  TaskTypeIcon,
} from './BpmnMarkers';

const includes = (kinds: readonly string[], kind: string) =>
  kinds.includes(kind);

interface TextBlockProps {
  lines: readonly string[];
  x: number;
  y: number;
  anchor?: 'start' | 'middle' | 'end';
  transform?: string;
  /** paints a paper-colored outline under the text so a line behind it does not cut through */
  hasHalo?: boolean;
}

/**
 * How names are drawn. A standalone drawing (the SVG export) keeps SVG text. The canvas draws HTML inside a
 * foreignObject: Chrome lays out every SVG text element again whenever an ancestor's transform changes, and
 * the canvas pans and zooms by transform, so SVG names cost a layout of all of them on every frame. A
 * rotated name (a pool or lane band) stays SVG text, because WebKit ignores a transform on a foreignObject.
 */
export const GlyphTextContext = createContext<'svg' | 'html'>('svg');

const HTML_ALIGN = {
  start: { textAlign: 'left', translate: '0' },
  middle: { textAlign: 'center', translate: '-50%' },
  end: { textAlign: 'right', translate: '-100%' },
} as const;

/** The same lines as SVG text would draw, with the middle of the first line at the same height. */
const HtmlTextBlock = ({
  lines,
  x,
  y,
  anchor = 'middle',
  hasHalo = false,
}: TextBlockProps) => {
  const style: CSSProperties = {
    color: INK,
    fontFamily: FONT_FAMILY,
    fontSize: FONT_SIZE,
    lineHeight: `${LINE_HEIGHT}px`,
    textAlign: HTML_ALIGN[anchor].textAlign,
    translate: HTML_ALIGN[anchor].translate,
    whiteSpace: 'pre',
    width: 'max-content',
    ...(hasHalo && {
      paintOrder: 'stroke',
      WebkitTextStroke: `${LABEL_HALO * 2}px ${PAPER}`,
    }),
  };

  return (
    <foreignObject
      height={1}
      overflow="visible"
      width={1}
      x={x}
      y={y - FONT_SIZE * 0.35 - LINE_HEIGHT / 2}>
      <div style={style}>{lines.join('\n')}</div>
    </foreignObject>
  );
};

const SvgTextBlock = ({
  lines,
  x,
  y,
  anchor = 'middle',
  transform,
  hasHalo = false,
}: TextBlockProps) => (
  <text
    fill={INK}
    fontFamily={FONT_FAMILY}
    fontSize={FONT_SIZE}
    paintOrder={hasHalo ? 'stroke' : undefined}
    stroke={hasHalo ? PAPER : undefined}
    strokeLinejoin={hasHalo ? 'round' : undefined}
    strokeWidth={hasHalo ? LABEL_HALO * 2 : undefined}
    textAnchor={anchor}
    transform={transform}>
    {[...lines.entries()].map(([row, line]) => (
      <tspan
        dy={row === 0 ? 0 : LINE_HEIGHT}
        key={row}
        x={x}
        y={row === 0 ? y : undefined}>
        {line}
      </tspan>
    ))}
  </text>
);

const TextBlock = (props: TextBlockProps) =>
  useContext(GlyphTextContext) === 'html' && !props.transform ? (
    <HtmlTextBlock {...props} />
  ) : (
    <SvgTextBlock {...props} />
  );

const centeredLines = (lines: readonly string[], centerY: number) =>
  centerY - ((lines.length - 1) * LINE_HEIGHT) / 2 + FONT_SIZE * 0.35;

const stroked = (width = THIN) => ({
  fill: PAPER,
  stroke: 'currentColor',
  strokeWidth: width,
});

const EventBody = ({ info, w, h }: BodyProps) => {
  const event = info.event;
  const r = Math.min(w, h) / 2;
  const isThrow =
    info.kind === 'endEvent' || info.kind === 'intermediateThrowEvent';
  const ringWidth = info.kind === 'endEvent' ? THICK : THIN;
  const dash =
    event?.isInterrupting === false ? DASH_NON_INTERRUPTING : undefined;
  const isDouble =
    info.kind.startsWith('intermediate') || info.kind === 'boundaryEvent';

  return (
    <g data-event-kind={info.kind}>
      <circle
        cx={w / 2}
        cy={h / 2}
        r={info.kind === 'endEvent' ? r - 1.5 : r}
        strokeDasharray={dash}
        {...stroked(ringWidth)}
      />
      {isDouble && (
        <circle
          cx={w / 2}
          cy={h / 2}
          r={r - 3}
          strokeDasharray={dash}
          {...stroked()}
        />
      )}
      {event && event.definition !== 'none' && (
        <g transform={`translate(${w / 2},${h / 2})`}>
          <EventMarker
            definition={event.definition}
            isParallelMultiple={event.isParallelMultiple}
            isThrow={isThrow}
            radius={r}
          />
        </g>
      )}
    </g>
  );
};

const GatewayBody = ({ info, shape, w, h }: BodyProps) => {
  const s = Math.min(w, h) / 50;
  const line = { fill: 'none', stroke: 'currentColor' };
  const parallelPlus = (
    <path d="M-12,0 H12 M0,-12 V12" {...line} strokeWidth={THICK} />
  );
  const marks: Record<string, ReactElement | null> = {
    exclusiveGateway: shape.isMarkerVisible ? (
      <path d="M-9,-9 L9,9 M9,-9 L-9,9" {...line} strokeWidth={THICK} />
    ) : null,
    inclusiveGateway: <circle r="12" {...line} strokeWidth={THICK - 1} />,
    parallelGateway: parallelPlus,
    complexGateway: (
      <path
        d="M-12,0 H12 M0,-12 V12 M-8.5,-8.5 L8.5,8.5 M8.5,-8.5 L-8.5,8.5"
        {...line}
        strokeWidth={THICK - 1}
      />
    ),
    eventBasedGateway: (
      <>
        <circle r="14" {...line} strokeWidth={THIN} />
        <circle r="11" {...line} strokeWidth={THIN} />
        {info.isParallelEventGateway ? (
          <path
            d="M-2.5,-8 H2.5 V-2.5 H8 V2.5 H2.5 V8 H-2.5 V2.5 H-8 V-2.5 H-2.5 Z"
            {...line}
            strokeWidth={THIN}
          />
        ) : (
          <path
            d="M0,-7 L6.7,-2.2 L4.1,5.7 H-4.1 L-6.7,-2.2 Z"
            {...line}
            strokeWidth={THIN}
          />
        )}
      </>
    ),
  };

  return (
    <g data-gateway-kind={info.kind}>
      <path
        d={`M${w / 2},0 L${w},${h / 2} L${w / 2},${h} L0,${h / 2} Z`}
        {...stroked()}
      />
      <g transform={`translate(${w / 2},${h / 2}) scale(${s})`}>
        {marks[info.kind]}
      </g>
    </g>
  );
};

const activityMarkers = (
  info: ShapeInfo,
  shape: DiShape
): ActivityMarkerKind[] => {
  const activity = info.activity;
  const markers: ActivityMarkerKind[] = [];
  const collapsed = includes(SUB_PROCESS_KINDS, info.kind)
    ? !shape.isExpanded
    : info.kind === 'callActivity' && !shape.isExpanded;
  if (collapsed) {
    markers.push('collapsed');
  }
  if (activity && activity.loop !== 'none') {
    markers.push(`loop-${activity.loop}`);
  }
  if (activity?.isForCompensation) {
    markers.push('compensation');
  }
  if (info.kind === 'adHocSubProcess') {
    markers.push('adHoc');
  }

  return markers;
};

const ActivityBody = ({ info, shape, w, h }: BodyProps) => {
  const isCall = info.kind === 'callActivity';
  const isEventSubProcess = info.activity?.triggeredByEvent === true;
  const markers = activityMarkers(info, shape);
  const MARKER = 14;
  const GAP = 4;
  const startX =
    w / 2 - (markers.length * MARKER + (markers.length - 1) * GAP) / 2;

  return (
    <g data-activity-kind={info.kind}>
      <rect
        height={h}
        rx="10"
        strokeDasharray={isEventSubProcess ? DASH_EVENT_SUB_PROCESS : undefined}
        strokeLinecap={isEventSubProcess ? 'round' : undefined}
        width={w}
        {...stroked(isCall ? THICK : THIN)}
        fill={isOpenActivity(info, shape) ? 'none' : PAPER}
      />
      {info.kind === 'transaction' && (
        <rect
          fill="none"
          height={h - 6}
          rx="7"
          stroke="currentColor"
          strokeWidth={THIN}
          width={w - 6}
          x="3"
          y="3"
        />
      )}
      {includes(TASK_KINDS, info.kind) && (
        <g transform="translate(5,5)">
          <TaskTypeIcon kind={info.kind as TaskKind} />
        </g>
      )}
      {markers.map((kind, i) => (
        <g
          key={kind}
          transform={`translate(${startX + i * (MARKER + GAP)},${
            h - MARKER - 4
          })`}>
          <ActivityMarker kind={kind} />
        </g>
      ))}
    </g>
  );
};

const DataBody = ({ info, w, h }: BodyProps) => {
  if (info.kind === 'dataStore' || info.kind === 'dataStoreReference') {
    const ry = Math.min(8, h / 5);

    return (
      <g data-data-kind={info.kind}>
        <path
          d={`M0,${ry} A${w / 2},${ry} 0 0 1 ${w},${ry} V${h - ry} A${
            w / 2
          },${ry} 0 0 1 0,${h - ry} Z`}
          {...stroked()}
        />
        <path
          d={`M0,${ry} A${w / 2},${ry} 0 0 0 ${w},${ry} M0,${ry + 6} A${
            w / 2
          },${ry} 0 0 0 ${w},${ry + 6}`}
          fill="none"
          stroke="currentColor"
          strokeWidth={THIN}
        />
      </g>
    );
  }
  const fold = Math.min(10, w / 3);

  return (
    <g data-data-kind={info.kind}>
      <path d={`M0,0 H${w - fold} L${w},${fold} V${h} H0 Z`} {...stroked()} />
      <path
        d={`M${w - fold},0 V${fold} H${w}`}
        fill="none"
        stroke="currentColor"
        strokeWidth={THIN}
      />
      {(info.kind === 'dataInput' || info.kind === 'dataOutput') && (
        <path
          d="M3,6 H9 V3 L14,8.5 L9,14 V11 H3 Z"
          data-direction={info.kind}
          fill={info.kind === 'dataOutput' ? 'currentColor' : PAPER}
          stroke="currentColor"
          strokeWidth={1.2}
        />
      )}
      {info.isCollection && (
        <path
          d={`M${w / 2 - 5},${h - 11} V${h - 3} M${w / 2},${h - 11} V${
            h - 3
          } M${w / 2 + 5},${h - 11} V${h - 3}`}
          data-marker="collection"
          fill="none"
          stroke="currentColor"
          strokeWidth={2.2}
        />
      )}
    </g>
  );
};

const ContainerBody = ({ info, shape, w, h }: BodyProps) => {
  const name = info.name ?? '';
  const horizontal = shape.isHorizontal;
  const span = horizontal ? h : w;
  const lines = wrapText(name, span - 10);
  const labelCenter = POOL_BAND / 2;
  const bandPath = horizontal
    ? `M${POOL_BAND},0 V${h}`
    : `M0,${POOL_BAND} H${w}`;

  return (
    <g data-container-kind={info.kind} data-horizontal={horizontal}>
      <rect height={h} width={w} {...stroked()} fill="none" />
      <rect
        fill={info.kind === 'participant' ? BAND : 'none'}
        height={horizontal ? h : POOL_BAND}
        stroke="none"
        width={horizontal ? POOL_BAND : w}
      />
      <path d={bandPath} fill="none" stroke="currentColor" strokeWidth={THIN} />
      {name &&
        (horizontal ? (
          <TextBlock
            anchor="middle"
            lines={lines}
            transform={`translate(${labelCenter},${h / 2}) rotate(-90)`}
            x={0}
            y={centeredLines(lines, 0)}
          />
        ) : (
          <TextBlock
            lines={lines}
            x={w / 2}
            y={centeredLines(lines, labelCenter)}
          />
        ))}
    </g>
  );
};

const ArtifactBody = ({ info, w, h }: BodyProps) => {
  if (info.kind === 'group') {
    return (
      <rect
        data-artifact-kind="group"
        fill="none"
        height={h}
        rx="8"
        stroke="currentColor"
        strokeDasharray={DASH_GROUP}
        strokeWidth={THIN}
        width={w}
      />
    );
  }
  const bracket = Math.min(12, w / 3);

  return (
    <path
      d={`M${bracket},0 H0 V${h} H${bracket}`}
      data-artifact-kind="textAnnotation"
      fill="none"
      stroke="currentColor"
      strokeWidth={THIN}
    />
  );
};

interface BodyProps {
  info: ShapeInfo;
  shape: DiShape;
  w: number;
  h: number;
}

const ShapeBody = (props: BodyProps) => {
  const { kind } = props.info;
  if (includes(EVENT_KINDS, kind)) {
    return <EventBody {...props} />;
  }
  if (includes(GATEWAY_KINDS, kind)) {
    return <GatewayBody {...props} />;
  }
  if (kind === 'participant' || kind === 'lane') {
    return <ContainerBody {...props} />;
  }
  if (kind === 'textAnnotation' || kind === 'group') {
    return <ArtifactBody {...props} />;
  }
  if (kind.startsWith('data')) {
    return <DataBody {...props} />;
  }

  return <ActivityBody {...props} />;
};

const relative = (label: Bounds, shape: DiShape): Bounds => ({
  ...label,
  x: label.x - shape.bounds.x,
  y: label.y - shape.bounds.y,
});

const InsideLabel = ({
  info,
  shape,
  name,
  w,
  h,
}: BodyProps & { name: string }) => {
  const lines = wrapText(name, w - 16);
  if (!isOpenActivity(info, shape)) {
    return (
      <TextBlock lines={lines} x={w / 2} y={centeredLines(lines, h / 2)} />
    );
  }
  if (!shape.label) {
    return <TextBlock lines={lines} x={w / 2} y={FONT_SIZE + 6} />;
  }
  const box = relative(shape.label, shape);

  return (
    <TextBlock anchor="start" lines={lines} x={box.x} y={box.y + FONT_SIZE} />
  );
};

const OutsideLabel = ({ shape, name, w, h }: BodyProps & { name: string }) => {
  const box: Bounds = shape.label
    ? relative(shape.label, shape)
    : {
        x: w / 2 - DEFAULT_LABEL_WIDTH / 2,
        y: h + 3,
        width: DEFAULT_LABEL_WIDTH,
        height: 0,
      };

  return (
    <TextBlock
      lines={wrapText(name, box.width)}
      x={box.x + box.width / 2}
      y={box.y + FONT_SIZE}
    />
  );
};

const isInsideLabelKind = (kind: string) =>
  includes(TASK_KINDS, kind) ||
  kind === 'callActivity' ||
  includes(SUB_PROCESS_KINDS, kind);

const ShapeLabel = (props: BodyProps) => {
  const { info, w, h } = props;
  const name = info.state ? `${info.name ?? ''}\n[${info.state}]` : info.name;
  if (!name || includes(['participant', 'lane', 'group'], info.kind)) {
    return null;
  }
  if (info.kind === 'textAnnotation') {
    const lines = wrapText(name, w - 10);

    return (
      <TextBlock
        anchor="start"
        lines={lines}
        x={6}
        y={centeredLines(lines, h / 2)}
      />
    );
  }

  return isInsideLabelKind(info.kind) ? (
    <InsideLabel {...props} name={name} />
  ) : (
    <OutsideLabel {...props} name={name} />
  );
};

export const LinkBadge = ({ x, y, count }: Point & { count: number }) => (
  <g data-testid="bpmn-link-badge" transform={`translate(${x},${y})`}>
    <circle fill={ACCENT} r="8" />
    <text
      dominantBaseline="central"
      fill={PAPER}
      fontSize="10"
      fontWeight="600"
      textAnchor="middle">
      {count}
    </text>
  </g>
);

interface ShapeGlyphProps {
  info: ShapeInfo;
  shape: DiShape;
  /** how many catalog assets the element links to; a badge shows it when above zero */
  linkCount?: number;
  isSelected?: boolean;
}

/** One BPMN shape drawn from the local origin; the caller places it. */
export const ShapeGlyph = ({
  info,
  shape,
  linkCount = 0,
  isSelected = false,
}: ShapeGlyphProps) => {
  const { width: w, height: h } = shape.bounds;
  const body = { info, shape, w, h };

  return (
    <g
      color={isSelected ? ACCENT : INK}
      data-element-id={info.id}
      data-kind={info.kind}>
      <ShapeBody {...body} />
      <ShapeLabel {...body} />
      {linkCount > 0 && <LinkBadge count={linkCount} x={w - 4} y={h - 4} />}
      {isSelected && (
        <rect
          data-marker="selection"
          fill="none"
          height={h + SELECTION_GAP * 2}
          pointerEvents="none"
          stroke="currentColor"
          strokeDasharray={DASH_SELECTION}
          strokeWidth={1}
          width={w + SELECTION_GAP * 2}
          x={-SELECTION_GAP}
          y={-SELECTION_GAP}
        />
      )}
    </g>
  );
};

type ArrowHead = 'filled' | 'hollow' | 'open' | 'none';

interface EdgeStyle {
  dash?: string;
  head: ArrowHead;
}

const EDGE_STYLE: Record<EdgeInfo['kind'], EdgeStyle> = {
  sequenceFlow: { head: 'filled' },
  messageFlow: { dash: DASH_MESSAGE, head: 'hollow' },
  association: { dash: DASH_DOTTED, head: 'none' },
  dataInputAssociation: { dash: DASH_DOTTED, head: 'open' },
  dataOutputAssociation: { dash: DASH_DOTTED, head: 'open' },
};

const toPoints = (points: readonly Point[]) =>
  points.map((p) => `${p.x},${p.y}`).join(' ');

const ArrowHeadGlyph = ({
  head,
  points,
}: {
  head: ArrowHead;
  points: readonly Point[];
}) => {
  if (head === 'none') {
    return null;
  }
  const common = {
    stroke: 'currentColor',
    strokeLinejoin: 'round' as const,
    strokeWidth: THIN,
  };

  return head === 'open' ? (
    <polyline fill="none" points={toPoints(points)} {...common} />
  ) : (
    <polygon
      fill={head === 'filled' ? 'currentColor' : PAPER}
      points={toPoints(points)}
      {...common}
    />
  );
};

const offset = (
  from: Point,
  dir: Direction,
  along: number,
  across = 0
): Point => ({
  x: from.x + dir.dx * along - dir.dy * across,
  y: from.y + dir.dy * along + dir.dx * across,
});

const EdgeStartMarks = ({
  info,
  first,
  dir,
}: {
  info: EdgeInfo;
  first: Point;
  dir: Direction;
}) => {
  const slash = [offset(first, dir, 9, -5), offset(first, dir, 15, 5)];
  const diamond = [
    first,
    offset(first, dir, 7, 4),
    offset(first, dir, 14),
    offset(first, dir, 7, -4),
  ];
  const start = offset(first, dir, 4);

  return (
    <>
      {info.kind === 'messageFlow' && (
        <circle
          cx={start.x}
          cy={start.y}
          data-marker="message-start"
          fill={PAPER}
          r="4"
          stroke="currentColor"
          strokeWidth={THIN}
        />
      )}
      {info.isDefault && (
        <polyline
          data-marker="default"
          fill="none"
          points={toPoints(slash)}
          stroke="currentColor"
          strokeWidth={THIN}
        />
      )}
      {info.isConditionalFromActivity && (
        <polygon
          data-marker="conditional"
          fill={PAPER}
          points={toPoints(diamond)}
          stroke="currentColor"
          strokeLinejoin="round"
          strokeWidth={THIN}
        />
      )}
    </>
  );
};

const EdgeLabel = ({
  name,
  label,
  points,
}: {
  name: string;
  label?: Bounds;
  points: readonly Point[];
}) => {
  const mid = polylineMidpoint(points);
  const lines = wrapText(name, label?.width ?? DEFAULT_LABEL_WIDTH);

  return label ? (
    <TextBlock
      hasHalo
      lines={lines}
      x={label.x + label.width / 2}
      y={label.y + FONT_SIZE}
    />
  ) : (
    <TextBlock hasHalo lines={lines} x={mid.x} y={mid.y - 6} />
  );
};

interface EdgeGlyphProps {
  info: EdgeInfo;
  points: readonly Point[];
  label?: Bounds;
  isSelected?: boolean;
}

/** One BPMN edge drawn in diagram coordinates. */
export const EdgeGlyph = ({
  info,
  points,
  label,
  isSelected = false,
}: EdgeGlyphProps) => {
  const first = points[0];
  const last = points[points.length - 1];
  const startDir = directionAway(first, points.slice(1));
  const endDir = directionAway(last, [...points].reverse().slice(1));
  const style = EDGE_STYLE[info.kind];
  const head: ArrowHead =
    info.kind === 'association' && info.direction !== 'none'
      ? 'open'
      : style.head;
  const isDotted = style.dash === DASH_DOTTED;

  return (
    <g
      color={isSelected ? ACCENT : INK}
      data-element-id={info.id}
      data-kind={info.kind}>
      <path
        d={roundedPathOf(points)}
        data-testid="bpmn-edge-line"
        fill="none"
        stroke="currentColor"
        strokeDasharray={style.dash}
        strokeLinecap={isDotted ? 'round' : undefined}
        strokeLinejoin="round"
        strokeWidth={THIN}
      />
      <EdgeStartMarks dir={startDir} first={first} info={info} />
      <g data-marker="arrow-end">
        <ArrowHeadGlyph
          head={head}
          points={arrowPoints(
            last,
            { dx: -endDir.dx, dy: -endDir.dy },
            ARROW_SIZE
          )}
        />
      </g>
      {info.kind === 'association' && info.direction === 'both' && (
        <g data-marker="arrow-start">
          <ArrowHeadGlyph
            head="open"
            points={arrowPoints(
              first,
              { dx: -startDir.dx, dy: -startDir.dy },
              ARROW_SIZE
            )}
          />
        </g>
      )}
      {info.name && (
        <EdgeLabel label={label} name={info.name} points={points} />
      )}
    </g>
  );
};
