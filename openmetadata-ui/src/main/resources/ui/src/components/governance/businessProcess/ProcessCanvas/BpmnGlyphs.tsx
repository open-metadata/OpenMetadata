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
  EventDefinitionKind,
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
  ARROW_SIZE,
  BACKDROP,
  BADGE_TEXT,
  BRAND_200,
  BRAND_50,
  BRAND_500,
  BRAND_600,
  CALL_WIDTH,
  DASH_DOTTED,
  DASH_EVENT_SUB_PROCESS,
  DASH_GROUP,
  DASH_MESSAGE,
  DASH_NON_INTERRUPTING,
  DASH_SELECTION,
  EDGE_TEXT,
  EDGE_TEXT_SELECTED,
  END_WIDTH,
  ERROR_50,
  ERROR_600,
  FLOW_ARROW_PER_STROKE,
  FONT_FAMILY,
  GLYPH_WIDTH,
  GRAY_300,
  GRAY_400,
  GRAY_50,
  GRAY_500,
  GRAY_600,
  GRAY_700,
  HALO_WIDTH,
  INK,
  LABEL_TEXT,
  LANE_SELECTION_GAP,
  LANE_TEXT,
  NAME_TEXT,
  NOTE_TEXT,
  PAPER,
  POOL_BAND,
  SELECTION_GAP,
  START_WIDTH,
  SUCCESS_50,
  SUCCESS_500,
  SUCCESS_600,
  TextStyle,
  THIN,
  WARNING_50,
  WARNING_600,
} from './BpmnGlyphs.constants';
import {
  arrowPoints,
  defaultSlash,
  Direction,
  directionAway,
  edgeLabelSpot,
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
  text: TextStyle;
  anchor?: 'start' | 'middle' | 'end';
  transform?: string;
  /** paints a backdrop-colored outline under the text so a line behind it does not cut through */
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

const textStyle = ({ color, size, weight, lineHeight }: TextStyle) => ({
  color,
  fontFamily: FONT_FAMILY,
  fontSize: size,
  fontWeight: weight,
  lineHeight: `${lineHeight}px`,
});

/** The same lines as SVG text would draw, with the middle of the first line at the same height. */
const HtmlTextBlock = ({
  lines,
  x,
  y,
  text,
  anchor = 'middle',
  hasHalo = false,
}: TextBlockProps) => {
  const style: CSSProperties = {
    ...textStyle(text),
    textAlign: HTML_ALIGN[anchor].textAlign,
    translate: HTML_ALIGN[anchor].translate,
    pointerEvents: 'none',
    whiteSpace: 'pre',
    width: 'max-content',
    ...(hasHalo && {
      paintOrder: 'stroke',
      WebkitTextStroke: `${HALO_WIDTH}px ${BACKDROP}`,
    }),
  };

  return (
    <foreignObject
      height={1}
      overflow="visible"
      width={1}
      x={x}
      y={y - text.size * 0.35 - text.lineHeight / 2}>
      <div style={style}>{lines.join('\n')}</div>
    </foreignObject>
  );
};

const SvgTextBlock = ({
  lines,
  x,
  y,
  text,
  anchor = 'middle',
  transform,
  hasHalo = false,
}: TextBlockProps) => (
  <text
    fill={text.color}
    fontFamily={FONT_FAMILY}
    fontSize={text.size}
    fontWeight={text.weight}
    paintOrder={hasHalo ? 'stroke' : undefined}
    pointerEvents="none"
    stroke={hasHalo ? BACKDROP : undefined}
    strokeLinejoin={hasHalo ? 'round' : undefined}
    strokeWidth={hasHalo ? HALO_WIDTH : undefined}
    textAnchor={anchor}
    transform={transform}>
    {[...lines.entries()].map(([row, line]) => (
      <tspan
        dy={row === 0 ? 0 : text.lineHeight}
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

const centeredLines = (
  lines: readonly string[],
  centerY: number,
  { lineHeight, size }: TextStyle
) => centerY - ((lines.length - 1) * lineHeight) / 2 + size * 0.35;

const stroked = (stroke = GRAY_700, width = THIN, fill = PAPER) => ({
  fill,
  stroke,
  strokeWidth: width,
});

interface EventLook {
  stroke: string;
  fill: string;
  width: number;
}

const eventLook = (kind: string): EventLook => {
  if (kind === 'startEvent') {
    return { stroke: SUCCESS_600, fill: SUCCESS_50, width: START_WIDTH };
  }

  return kind === 'endEvent'
    ? { stroke: ERROR_600, fill: ERROR_50, width: END_WIDTH }
    : { stroke: GRAY_700, fill: PAPER, width: THIN };
};

/** The prototype's drawings of a catching timer and message, in a 36 unit frame. */
const CATCH_GLYPHS: Partial<Record<EventDefinitionKind, string>> = {
  timer: 'M18 9.5a8.5 8.5 0 1 1 0 17 8.5 8.5 0 0 1 0-17zM18 12.5V18l3.5 2',
  message: 'M11.5 13h13v10h-13zM11.5 13l6.5 5.2 6.5-5.2',
};

const INNER_RING_GAP = 3.5;

interface EventMarkProps {
  catchGlyph?: string;
  definition: EventDefinitionKind;
  isParallelMultiple: boolean;
  isThrow: boolean;
  look: EventLook;
  w: number;
  h: number;
}

const EventMark = ({
  catchGlyph,
  definition,
  isParallelMultiple,
  isThrow,
  look,
  w,
  h,
}: EventMarkProps) => {
  if (catchGlyph) {
    return (
      <path
        d={catchGlyph}
        data-marker={definition}
        fill="none"
        stroke={look.stroke}
        strokeLinecap="round"
        strokeLinejoin="round"
        strokeWidth={GLYPH_WIDTH}
        transform={`scale(${Math.min(w, h) / 36})`}
      />
    );
  }

  return definition === 'none' ? null : (
    <g color={look.stroke} transform={`translate(${w / 2},${h / 2})`}>
      <EventMarker
        definition={definition}
        isParallelMultiple={isParallelMultiple}
        isThrow={isThrow}
        radius={Math.min(w, h) / 2}
      />
    </g>
  );
};

const EventBody = ({ info, w, h }: BodyProps) => {
  const event = info.event;
  const r = Math.min(w, h) / 2;
  const isThrow =
    info.kind === 'endEvent' || info.kind === 'intermediateThrowEvent';
  const look = eventLook(info.kind);
  const dash =
    event?.isInterrupting === false ? DASH_NON_INTERRUPTING : undefined;
  const isDouble =
    info.kind.startsWith('intermediate') || info.kind === 'boundaryEvent';
  const catchGlyph =
    event && !isThrow && !event.isParallelMultiple
      ? CATCH_GLYPHS[event.definition]
      : undefined;

  return (
    <g data-event-kind={info.kind}>
      <circle
        cx={w / 2}
        cy={h / 2}
        r={r}
        strokeDasharray={dash}
        {...stroked(look.stroke, look.width, look.fill)}
      />
      {isDouble && (
        <circle
          cx={w / 2}
          cy={h / 2}
          r={r - INNER_RING_GAP}
          strokeDasharray={dash}
          {...stroked(look.stroke, THIN, 'none')}
        />
      )}
      {event && (
        <EventMark
          catchGlyph={catchGlyph}
          definition={event.definition}
          h={h}
          isParallelMultiple={event.isParallelMultiple}
          isThrow={isThrow}
          look={look}
          w={w}
        />
      )}
    </g>
  );
};

const GatewayBody = ({ info, shape, w, h }: BodyProps) => {
  const line = { fill: 'none', stroke: 'currentColor' };
  const circle = 'M25 14.5a10.5 10.5 0 1 1 0 21 10.5 10.5 0 0 1 0-21z';
  const marks: Record<string, ReactElement | null> = {
    exclusiveGateway: shape.isMarkerVisible ? (
      <path d="M18.5 18.5l13 13M31.5 18.5l-13 13" {...line} strokeWidth={3} />
    ) : null,
    inclusiveGateway: (
      <path
        d="M25 16a9 9 0 1 1 0 18 9 9 0 0 1 0-18z"
        {...line}
        strokeWidth={2.5}
      />
    ),
    parallelGateway: <path d="M25 14v22M14 25h22" {...line} strokeWidth={3} />,
    complexGateway: (
      <path
        d="M25 14v22M14 25h22M17.5 17.5l15 15M32.5 17.5l-15 15"
        {...line}
        strokeWidth={2.5}
      />
    ),
    eventBasedGateway: (
      <path
        d={
          info.isParallelEventGateway
            ? `${circle}M25 19.5v11M19.5 25h11`
            : `${circle}M25 19.5l5 3.6-1.9 5.9h-6.2l-1.9-5.9z`
        }
        {...line}
        strokeWidth={THIN}
      />
    ),
  };

  return (
    <g data-gateway-kind={info.kind}>
      <path
        d={`M${w / 2},0 L${w},${h / 2} L${w / 2},${h} L0,${h / 2} Z`}
        strokeLinejoin="round"
        {...stroked(WARNING_600, THIN, WARNING_50)}
      />
      <g color={WARNING_600} transform={`scale(${Math.min(w, h) / 50})`}>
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
  const isOpen = isOpenActivity(info, shape);
  // a standalone drawing has no stylesheet to give the class its shadow
  const isCanvas = useContext(GlyphTextContext) === 'html';
  const hasShadow = !isOpen && isCanvas;
  const markers = activityMarkers(info, shape);
  const MARKER = 14;
  const GAP = 4;
  const startX =
    w / 2 - (markers.length * MARKER + (markers.length - 1) * GAP) / 2;

  return (
    <g data-activity-kind={info.kind}>
      <rect
        className={hasShadow ? 'tw:drop-shadow-xs' : undefined}
        height={h}
        rx="10"
        strokeDasharray={isEventSubProcess ? DASH_EVENT_SUB_PROCESS : undefined}
        strokeLinecap={isEventSubProcess ? 'round' : undefined}
        width={w}
        {...stroked(GRAY_700, isCall ? CALL_WIDTH : THIN)}
        fill={isOpen ? 'none' : PAPER}
      />
      {info.kind === 'transaction' && (
        <rect
          fill="none"
          height={h - 6}
          rx="7"
          stroke={GRAY_700}
          strokeWidth={THIN}
          width={w - 6}
          x="3"
          y="3"
        />
      )}
      {includes(TASK_KINDS, info.kind) && (
        <g transform="translate(9,9)">
          <TaskTypeIcon kind={info.kind as TaskKind} />
        </g>
      )}
      {markers.map((kind, i) => (
        <g
          key={kind}
          transform={`translate(${startX + i * (MARKER + GAP)},${
            h - MARKER - 6
          })`}>
          <ActivityMarker kind={kind} />
        </g>
      ))}
    </g>
  );
};

const DataBody = ({ info, w, h }: BodyProps) => {
  if (info.kind === 'dataStore' || info.kind === 'dataStoreReference') {
    return (
      <g data-data-kind={info.kind}>
        <path
          d={`M0 8C0 -2.7 ${w} -2.7 ${w} 8V${h - 8}C${w} ${h + 2.7} 0 ${
            h + 2.7
          } 0 ${h - 8}Z M0 8C0 18.7 ${w} 18.7 ${w} 8`}
          strokeLinejoin="round"
          {...stroked()}
        />
      </g>
    );
  }

  return (
    <g color={GRAY_600} data-data-kind={info.kind}>
      <path
        d={`M0 0H${w - 10}L${w} 10V${h}H0Z M${w - 10} 0V10H${w}`}
        strokeLinejoin="round"
        {...stroked()}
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
  const lines = wrapText(name, span - 10, LANE_TEXT.size);
  const bandCenter = POOL_BAND / 2;
  const edge = { stroke: GRAY_300, strokeWidth: 1 };

  return (
    <g data-container-kind={info.kind} data-horizontal={horizontal}>
      <rect fill={PAPER} fillOpacity={0.75} height={h} width={w} {...edge} />
      <rect
        fill={GRAY_50}
        height={horizontal ? h : POOL_BAND}
        width={horizontal ? POOL_BAND : w}
        {...edge}
      />
      {name &&
        (horizontal ? (
          <TextBlock
            anchor="middle"
            lines={lines}
            text={LANE_TEXT}
            transform={`translate(${bandCenter + 4},${h / 2}) rotate(-90)`}
            x={0}
            y={centeredLines(lines, 0, LANE_TEXT) - LANE_TEXT.size * 0.35}
          />
        ) : (
          <TextBlock
            lines={lines}
            text={LANE_TEXT}
            x={w / 2}
            y={centeredLines(lines, bandCenter, LANE_TEXT)}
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
        stroke={GRAY_400}
        strokeDasharray={DASH_GROUP}
        strokeWidth={THIN}
        width={w}
      />
    );
  }

  return (
    <path
      d={`M14 0H0V${h}H14`}
      data-artifact-kind="textAnnotation"
      fill="none"
      stroke={GRAY_400}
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

interface BoxLabelProps {
  name: string;
  w: number;
  h: number;
  text: TextStyle;
  padding: string;
  align: 'center' | 'flex-start';
}

/**
 * A name set in the middle of the shape's box. In the standalone SVG it is wrapped by hand, since a
 * foreignObject is not portable.
 */
const BoxLabel = ({ name, w, h, text, padding, align }: BoxLabelProps) => {
  const isStart = align === 'flex-start';
  if (useContext(GlyphTextContext) === 'html') {
    return (
      <foreignObject
        height={h}
        overflow="visible"
        pointerEvents="none"
        width={w}
        x={0}
        y={0}>
        <div
          style={{
            ...textStyle(text),
            alignItems: align,
            boxSizing: 'border-box',
            display: 'flex',
            flexDirection: 'column',
            height: '100%',
            justifyContent: 'center',
            overflow: 'hidden',
            padding,
            textAlign: isStart ? 'left' : 'center',
            whiteSpace: 'pre-line',
            width: '100%',
            wordBreak: 'break-word',
          }}>
          {name}
        </div>
      </foreignObject>
    );
  }
  const inset = isStart ? 12 : w / 2;
  const lines = wrapText(name, isStart ? w - 20 : w - 28, text.size);

  return (
    <SvgTextBlock
      anchor={isStart ? 'start' : 'middle'}
      lines={lines}
      text={text}
      x={inset}
      y={centeredLines(lines, h / 2, text)}
    />
  );
};

const InsideLabel = ({
  info,
  shape,
  name,
  w,
  h,
}: BodyProps & { name: string }) => {
  if (!isOpenActivity(info, shape)) {
    return (
      <BoxLabel
        align="center"
        h={h}
        name={name}
        padding={
          includes(SUB_PROCESS_KINDS, info.kind) ? '10px 14px 26px' : '8px 14px'
        }
        text={NAME_TEXT}
        w={w}
      />
    );
  }
  const lines = wrapText(name, w - 16, NAME_TEXT.size);
  if (!shape.label) {
    return (
      <TextBlock
        lines={lines}
        text={NAME_TEXT}
        x={w / 2}
        y={NAME_TEXT.size + 6}
      />
    );
  }
  const box = relative(shape.label, shape);

  return (
    <TextBlock
      anchor="start"
      lines={lines}
      text={NAME_TEXT}
      x={box.x}
      y={box.y + NAME_TEXT.size}
    />
  );
};

const OutsideLabel = ({ info, name, w, h }: BodyProps & { name: string }) => {
  const isGateway = includes(GATEWAY_KINDS, info.kind);

  return (
    <TextBlock
      hasHalo
      anchor={isGateway ? 'end' : 'middle'}
      lines={name.split('\n')}
      text={LABEL_TEXT}
      x={isGateway ? w / 2 - 8 : w / 2}
      y={isGateway ? -6 : h + 17}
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
    return (
      <BoxLabel
        align="flex-start"
        h={h}
        name={name}
        padding="4px 8px 4px 12px"
        text={NOTE_TEXT}
        w={w}
      />
    );
  }

  return isInsideLabelKind(info.kind) ? (
    <InsideLabel {...props} name={name} />
  ) : (
    <OutsideLabel {...props} name={name} />
  );
};

/** The count of linked assets: a pill at the bottom right of an activity, centred on the corner of any other shape. */
export const LinkBadge = ({ x, y, count }: Point & { count: number }) => (
  <g data-testid="bpmn-link-badge" pointerEvents="none">
    <rect
      fill={BRAND_50}
      height="16"
      rx="8"
      stroke={BRAND_200}
      strokeWidth={1}
      width="30"
      x={x}
      y={y}
    />
    <path
      d={`M${x + 6} ${y + 5}c0-1.6 8-1.6 8 0v6c0 1.6-8 1.6-8 0zM${x + 6} ${
        y + 5
      }c0 1.6 8 1.6 8 0`}
      fill="none"
      stroke={BRAND_600}
      strokeWidth={1.2}
    />
    <TextBlock
      anchor="start"
      lines={[String(count)]}
      text={BADGE_TEXT}
      x={x + 17}
      y={y + 11.5}
    />
  </g>
);

interface ShapeGlyphProps {
  info: ShapeInfo;
  shape: DiShape;
  /** how many catalog assets the element links to; a badge shows it when above zero */
  linkCount?: number;
  isSelected?: boolean;
  /** the pointer is over this shape while a connection is being drawn */
  isConnectTarget?: boolean;
}

const SelectionOutline = ({
  w,
  h,
  isContainer,
  isConnectTarget,
}: {
  w: number;
  h: number;
  isContainer: boolean;
  isConnectTarget: boolean;
}) => {
  const gap = isContainer ? LANE_SELECTION_GAP : SELECTION_GAP;

  return (
    <rect
      data-marker="selection"
      fill="none"
      height={h + gap * 2}
      pointerEvents="none"
      rx={isContainer ? 4 : 8}
      stroke={isConnectTarget ? SUCCESS_500 : BRAND_500}
      strokeDasharray={isConnectTarget ? undefined : DASH_SELECTION}
      strokeWidth={THIN}
      width={w + gap * 2}
      x={-gap}
      y={-gap}
    />
  );
};

/** One BPMN shape drawn from the local origin; the caller places it. */
export const ShapeGlyph = ({
  info,
  shape,
  linkCount = 0,
  isSelected = false,
  isConnectTarget = false,
}: ShapeGlyphProps) => {
  const { width: w, height: h } = shape.bounds;
  const body = { info, shape, w, h };
  const isActivity = isInsideLabelKind(info.kind);

  return (
    <g color={INK} data-element-id={info.id} data-kind={info.kind}>
      <ShapeBody {...body} />
      <ShapeLabel {...body} />
      {linkCount > 0 && (
        <LinkBadge
          count={linkCount}
          x={isActivity ? w - 36 : w - 15}
          y={isActivity ? h - 22 : h - 8}
        />
      )}
      {(isSelected || isConnectTarget) && (
        <SelectionOutline
          h={h}
          isConnectTarget={isConnectTarget}
          isContainer={info.kind === 'lane' || info.kind === 'participant'}
          w={w}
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

/** The prototype's marker: 7 stroke widths of triangle, its tip a tenth of that beyond the end of the line. */
const flowArrow = (
  tip: Point,
  dir: Direction,
  strokeWidth: number
): Point[] => {
  const size = FLOW_ARROW_PER_STROKE * strokeWidth;
  const end = {
    x: tip.x + dir.dx * size * 0.1,
    y: tip.y + dir.dy * size * 0.1,
  };
  const base = {
    x: end.x - dir.dx * size,
    y: end.y - dir.dy * size,
  };
  const half = size / 2;

  return [
    { x: base.x - dir.dy * half, y: base.y + dir.dx * half },
    end,
    { x: base.x + dir.dy * half, y: base.y - dir.dx * half },
  ];
};

const ArrowHeadGlyph = ({
  head,
  points,
  isSelected,
}: {
  head: ArrowHead;
  points: readonly Point[];
  isSelected: boolean;
}) => {
  if (head === 'none') {
    return null;
  }
  if (head === 'filled') {
    return (
      <polygon
        fill={isSelected ? BRAND_600 : GRAY_600}
        points={toPoints(points)}
      />
    );
  }
  const common = {
    stroke: 'currentColor',
    strokeLinejoin: 'round' as const,
    strokeWidth: THIN,
  };

  return head === 'open' ? (
    <polyline fill="none" points={toPoints(points)} {...common} />
  ) : (
    <polygon fill={PAPER} points={toPoints(points)} {...common} />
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
  points,
  dir,
}: {
  info: EdgeInfo;
  points: readonly Point[];
  dir: Direction;
}) => {
  const first = points[0];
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
        <path
          d={defaultSlash(points)}
          data-marker="default"
          fill="none"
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
  points,
  isFromGateway,
  isSelected,
}: {
  name: string;
  points: readonly Point[];
  isFromGateway: boolean;
  isSelected: boolean;
}) => {
  const spot = edgeLabelSpot(points, isFromGateway);

  return (
    <TextBlock
      hasHalo
      anchor={spot.anchor}
      lines={name.split('\n')}
      text={isSelected ? EDGE_TEXT_SELECTED : EDGE_TEXT}
      x={spot.x}
      y={spot.y}
    />
  );
};

interface EdgeGlyphProps {
  info: EdgeInfo;
  points: readonly Point[];
  isSelected?: boolean;
  /** the flow leaves a gateway, which keeps its label by the first segment */
  isFromGateway?: boolean;
}

/** One BPMN edge drawn in diagram coordinates. */
export const EdgeGlyph = ({
  info,
  points,
  isSelected = false,
  isFromGateway = false,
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
  const towardEnd = { dx: -endDir.dx, dy: -endDir.dy };
  const strokeWidth = isSelected ? 2 : THIN;
  const headPoints =
    head === 'filled'
      ? flowArrow(last, towardEnd, strokeWidth)
      : arrowPoints(last, towardEnd, ARROW_SIZE);

  return (
    <g
      color={isSelected ? BRAND_600 : GRAY_500}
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
        strokeWidth={strokeWidth}
      />
      <EdgeStartMarks dir={startDir} info={info} points={points} />
      <g data-marker="arrow-end">
        <ArrowHeadGlyph
          head={head}
          isSelected={isSelected}
          points={headPoints}
        />
      </g>
      {info.kind === 'association' && info.direction === 'both' && (
        <g data-marker="arrow-start">
          <ArrowHeadGlyph
            head="open"
            isSelected={isSelected}
            points={arrowPoints(
              first,
              { dx: -startDir.dx, dy: -startDir.dy },
              ARROW_SIZE
            )}
          />
        </g>
      )}
      {info.name && (
        <EdgeLabel
          isFromGateway={isFromGateway}
          isSelected={isSelected}
          name={info.name}
          points={points}
        />
      )}
    </g>
  );
};
