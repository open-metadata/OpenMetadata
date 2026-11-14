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

import { Tooltip } from '@openmetadata/ui-core-components';
import { ArrowRight, Trash01 } from '@openmetadata/ui-core-components/icons';
import { PointerEvent as ReactPointerEvent, ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { AddKind, APPEND_ACTIONS } from './bpmnEdit.constants';

/** The pad sits 30px right of the shape; the connect handle's centre is 16px (at zoom 1) right of it. */
const HANDLE_OFFSET = 16;
const HANDLE_HIT = 24;
const PAD_GAP = 30;
const PAD_RAISE = 8;

interface PadGlyph {
  d: string;
  strokeWidth: number;
  colorClass: string;
}

const NEUTRAL = 'tw:text-utility-gray-700';

/** The notation drawn on each append button, in the 24 unit frame of the palette. */
const PAD_GLYPHS: Partial<Record<AddKind, PadGlyph>> = {
  task: {
    d: 'M4 6h16a2.5 2.5 0 0 1 2.5 2.5v7A2.5 2.5 0 0 1 20 18H4a2.5 2.5 0 0 1-2.5-2.5v-7A2.5 2.5 0 0 1 4 6z',
    strokeWidth: 1.6,
    colorClass: NEUTRAL,
  },
  userTask: {
    d: 'M4 6h16a2.5 2.5 0 0 1 2.5 2.5v7A2.5 2.5 0 0 1 20 18H4a2.5 2.5 0 0 1-2.5-2.5v-7A2.5 2.5 0 0 1 4 6zM12 11.2a1.7 1.7 0 1 0 0-3.4 1.7 1.7 0 0 0 0 3.4zM9 15.5c.4-1.5 1.5-2.4 3-2.4s2.6.9 3 2.4',
    strokeWidth: 1.5,
    colorClass: NEUTRAL,
  },
  exclusiveGateway: {
    d: 'M12 2.5L21.5 12 12 21.5 2.5 12zM9.6 9.6l4.8 4.8M14.4 9.6l-4.8 4.8',
    strokeWidth: 1.6,
    colorClass: 'tw:text-utility-warning-600',
  },
  endEvent: {
    d: 'M12 5a7 7 0 1 1 0 14 7 7 0 0 1 0-14z',
    strokeWidth: 3,
    colorClass: 'tw:text-utility-error-600',
  },
};

const PAD_BUTTON =
  'tw:flex tw:size-8 tw:cursor-pointer tw:items-center tw:justify-center tw:rounded-md tw:outline-focus-ring tw:hover:bg-secondary tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2';

interface PadButtonProps {
  label: string;
  tooltip?: string;
  testId: string;
  colorClass: string;
  onPress: () => void;
  children: ReactNode;
}

const PadButton = ({
  label,
  tooltip = label,
  testId,
  colorClass,
  onPress,
  children,
}: PadButtonProps) => (
  <Tooltip
    excludeTriggerFromTabOrder
    title={tooltip}
    triggerClassName="tw:flex">
    <button
      aria-label={label}
      className={`${PAD_BUTTON} ${colorClass}`}
      data-testid={testId}
      type="button"
      onClick={onPress}>
      {children}
    </button>
  </Tooltip>
);

interface ContextPadProps {
  /** where the selected element's right edge and top are on the canvas, in pixels */
  right: number;
  top: number;
  /** the shape's height on screen */
  height: number;
  /** the canvas zoom, which the handle's distance from the shape follows */
  zoom: number;
  /** false for an element that cannot start a flow, which leaves only Delete */
  canConnect: boolean;
  onAppend: (kind: AddKind) => void;
  onConnect: () => void;
  onDelete: () => void;
  /** a press on the drag handle, which starts a connection that ends where it is released */
  onHandleDown: (event: ReactPointerEvent<HTMLButtonElement>) => void;
}

/** The actions next to the selected element: append, connect (click or drag the handle) and delete. */
const ContextPad = ({
  right,
  top,
  height,
  zoom,
  canConnect,
  onAppend,
  onConnect,
  onDelete,
  onHandleDown,
}: ContextPadProps) => {
  const { t } = useTranslation();

  return (
    <>
      {canConnect && (
        <button
          aria-label={t('label.connect')}
          className="tw:group tw:absolute tw:z-10 tw:flex tw:cursor-crosshair tw:items-center tw:justify-center tw:outline-focus-ring tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2"
          data-testid="process-connect-handle"
          style={{
            height: HANDLE_HIT,
            left: right + HANDLE_OFFSET * zoom - HANDLE_HIT / 2,
            top: top + height / 2 - HANDLE_HIT / 2,
            width: HANDLE_HIT,
          }}
          type="button"
          onPointerDown={onHandleDown}>
          <span className="tw:flex tw:size-4 tw:items-center tw:justify-center tw:rounded-full tw:border-[1.5px] tw:border-solid tw:border-utility-brand-600 tw:bg-primary tw:text-utility-brand-600">
            <svg aria-hidden height="16" viewBox="0 0 16 16" width="16">
              <path
                d="M4.5 8h7M9 5.2l2.8 2.8L9 10.8"
                fill="none"
                stroke="currentColor"
                strokeLinecap="round"
                strokeLinejoin="round"
                strokeWidth="1.5"
              />
            </svg>
          </span>
        </button>
      )}
      <div
        aria-label={t('label.actions')}
        className="tw:absolute tw:z-10 tw:grid tw:grid-cols-[repeat(2,32px)] tw:gap-0.5 tw:rounded-[10px] tw:border tw:border-secondary tw:bg-primary tw:p-1 tw:shadow-lg"
        data-testid="process-context-pad"
        role="toolbar"
        style={{ left: right + PAD_GAP, top: top - PAD_RAISE }}>
        {canConnect &&
          APPEND_ACTIONS.map(({ kind, label }) => {
            const glyph = PAD_GLYPHS[kind];

            return (
              <PadButton
                colorClass={glyph?.colorClass ?? NEUTRAL}
                key={kind}
                label={t(label)}
                testId={`pad-append-${kind}`}
                onPress={() => onAppend(kind)}>
                {glyph && (
                  <svg aria-hidden height="20" viewBox="0 0 24 24" width="20">
                    <path
                      d={glyph.d}
                      fill="none"
                      stroke="currentColor"
                      strokeLinecap="round"
                      strokeLinejoin="round"
                      strokeWidth={glyph.strokeWidth}
                    />
                  </svg>
                )}
              </PadButton>
            );
          })}
        {canConnect && (
          <PadButton
            colorClass="tw:text-utility-gray-600"
            label={t('label.connect')}
            testId="pad-connect"
            tooltip={t('label.connect-to')}
            onPress={onConnect}>
            <ArrowRight className="tw:size-5" />
          </PadButton>
        )}
        <PadButton
          colorClass="tw:text-utility-error-600"
          label={t('label.delete')}
          testId="pad-delete"
          onPress={onDelete}>
          <Trash01 className="tw:size-5" />
        </PadButton>
      </div>
    </>
  );
};

export default ContextPad;
