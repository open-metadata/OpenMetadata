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

import { ButtonUtility } from '@openmetadata/ui-core-components';
import { ArrowRight, Trash01 } from '@openmetadata/ui-core-components/icons';
import { PointerEvent as ReactPointerEvent } from 'react';
import { useTranslation } from 'react-i18next';
import { AddKind, APPEND_ACTIONS } from './bpmnEdit.constants';
import PaletteIcon from './PaletteIcon';

const HANDLE_GAP = 10;
const PAD_GAP = 44;
const ICON_SIZE = 18;

interface ContextPadProps {
  /** where the selected element's right edge and top are on the canvas, in pixels */
  right: number;
  top: number;
  height: number;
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
          className={`tw:absolute tw:z-10 tw:flex tw:size-5 tw:cursor-crosshair tw:items-center tw:justify-center tw:rounded-full
            tw:bg-brand-solid tw:text-white tw:outline-focus-ring tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2`}
          data-testid="process-connect-handle"
          style={{ left: right + HANDLE_GAP, top: top + height / 2 - 10 }}
          type="button"
          onPointerDown={onHandleDown}>
          <ArrowRight className="tw:size-3" />
        </button>
      )}
      <div
        aria-label={t('label.actions')}
        className="tw:absolute tw:z-10 tw:flex tw:gap-0.5 tw:rounded-lg tw:border tw:border-secondary tw:bg-primary tw:p-1 tw:shadow-lg"
        data-testid="process-context-pad"
        role="toolbar"
        style={{ left: right + PAD_GAP, top: top - 8 }}>
        {canConnect &&
          APPEND_ACTIONS.map(({ kind, label }) => (
            <ButtonUtility
              aria-label={t(label)}
              data-testid={`pad-append-${kind}`}
              icon={<PaletteIcon kind={kind} size={ICON_SIZE} />}
              key={kind}
              tooltip={t(label)}
              onPress={() => onAppend(kind)}
            />
          ))}
        {canConnect && (
          <ButtonUtility
            aria-label={t('label.connect')}
            data-testid="pad-connect"
            icon={ArrowRight}
            tooltip={t('label.connect')}
            onPress={onConnect}
          />
        )}
        <ButtonUtility
          aria-label={t('label.delete')}
          color="tertiary-destructive"
          data-testid="pad-delete"
          icon={Trash01}
          tooltip={t('label.delete')}
          onPress={onDelete}
        />
      </div>
    </>
  );
};

export default ContextPad;
