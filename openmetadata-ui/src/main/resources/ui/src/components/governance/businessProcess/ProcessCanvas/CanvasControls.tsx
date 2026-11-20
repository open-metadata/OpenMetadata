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
import {
  Database01,
  Grid01,
  Maximize02,
  Minus,
  Plus,
  SlashDivider,
  WorkflowRedo,
  WorkflowUndo,
} from '@openmetadata/ui-core-components/icons';
import { ComponentType, ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { Panel, useReactFlow, useStore } from 'reactflow';
import { Routing } from './bpmnEdit.constants';
import { ShortcutAction, withShortcut } from './ProcessCanvas.shortcuts';

export interface CanvasControlsProps {
  /** brings the whole diagram into view */
  onFit: () => void;
  /** the editing controls; absent for a viewer */
  edit?: {
    canRedo: boolean;
    canUndo: boolean;
    isSnapOn: boolean;
    routing: Routing;
    onRedo: () => void;
    onSnapChange: (isOn: boolean) => void;
    onRoutingChange: (routing: Routing) => void;
    onUndo: () => void;
  };
  /** the switch for the linked data marks; absent where they are always on or never shown */
  linkedData?: { isOn: boolean; onToggle: () => void };
}

const zoomSelector = (state: { transform: [number, number, number] }) =>
  state.transform[2];

const BAR_BUTTON = [
  'tw:flex tw:h-8 tw:cursor-pointer tw:items-center tw:justify-center tw:rounded-md tw:text-tertiary',
  'tw:outline-focus-ring tw:hover:bg-secondary tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2',
  'tw:disabled:cursor-default tw:disabled:opacity-40 tw:disabled:hover:bg-transparent',
].join(' ');

interface BarButtonProps {
  label: string;
  tooltip?: string;
  testId: string;
  onPress: () => void;
  icon?: ComponentType<{ className?: string }>;
  isDisabled?: boolean;
  isSelected?: boolean;
  children?: ReactNode;
}

const BarButton = ({
  label,
  tooltip = label,
  testId,
  onPress,
  icon: Icon,
  isDisabled,
  isSelected,
  children,
}: BarButtonProps) => (
  // Out of the tab order: the button is the one stop, and wrapping it in the
  // default focusable trigger would nest a button in a button.
  <Tooltip
    excludeTriggerFromTabOrder
    title={tooltip}
    triggerClassName="tw:flex">
    <button
      aria-label={label}
      aria-pressed={isSelected}
      className={`${BAR_BUTTON} ${Icon ? 'tw:w-8' : 'tw:min-w-13 tw:px-2'} ${
        isSelected ? 'tw:bg-secondary tw:text-primary' : ''
      }`}
      data-testid={testId}
      disabled={isDisabled}
      type="button"
      onClick={onPress}>
      {Icon ? <Icon className="tw:size-4.5" /> : children}
    </button>
  </Tooltip>
);

const Separator = () => (
  <div aria-hidden className="tw:mx-1 tw:h-5 tw:w-px tw:bg-border-secondary" />
);

const CanvasControls = ({ edit, linkedData, onFit }: CanvasControlsProps) => {
  const { t } = useTranslation();
  const shortcut = (label: string, action: ShortcutAction) =>
    withShortcut(t, label, action);
  const { zoomIn, zoomOut, zoomTo } = useReactFlow();
  const zoom = useStore(zoomSelector);

  return (
    <Panel
      className="tw:flex tw:items-center tw:gap-0.5 tw:rounded-[10px] tw:border tw:border-secondary tw:bg-primary tw:p-1 tw:shadow-md"
      data-testid="process-canvas-controls"
      position="bottom-left"
      style={{ margin: 16 }}>
      {edit && (
        <>
          <BarButton
            icon={WorkflowUndo}
            isDisabled={!edit.canUndo}
            label={t('label.undo')}
            testId="canvas-undo"
            tooltip={shortcut(t('label.undo'), 'undo')}
            onPress={edit.onUndo}
          />
          <BarButton
            icon={WorkflowRedo}
            isDisabled={!edit.canRedo}
            label={t('label.redo')}
            testId="canvas-redo"
            tooltip={shortcut(t('label.redo'), 'redo')}
            onPress={edit.onRedo}
          />
          <Separator />
        </>
      )}
      <BarButton
        icon={Minus}
        label={t('label.zoom-out-sentence')}
        testId="canvas-zoom-out"
        onPress={() => zoomOut()}
      />
      <BarButton
        label={t('label.reset-zoom')}
        testId="canvas-zoom-level"
        tooltip={t('label.reset-to-100-percent')}
        onPress={() => zoomTo(1)}>
        <span className="tw:text-[13px]/5 tw:font-semibold tw:text-secondary tw:tabular-nums">{`${Math.round(
          zoom * 100
        )}%`}</span>
      </BarButton>
      <BarButton
        icon={Plus}
        label={t('label.zoom-in-sentence')}
        testId="canvas-zoom-in"
        onPress={() => zoomIn()}
      />
      <BarButton
        icon={Maximize02}
        label={t('label.fit-to-screen')}
        testId="canvas-fit"
        onPress={onFit}
      />
      {edit && (
        <>
          <BarButton
            icon={Grid01}
            isSelected={edit.isSnapOn}
            label={t('label.snap-to-grid')}
            testId="canvas-snap"
            onPress={() => edit.onSnapChange(!edit.isSnapOn)}
          />
          <BarButton
            icon={SlashDivider}
            isSelected={edit.routing === 'straight'}
            label={t('label.straight-connectors')}
            testId="canvas-straight"
            onPress={() =>
              edit.onRoutingChange(
                edit.routing === 'straight' ? 'orthogonal' : 'straight'
              )
            }
          />
        </>
      )}
      {linkedData && (
        <>
          <Separator />
          <Tooltip
            excludeTriggerFromTabOrder
            title={t('message.bpmn-show-linked-data')}
            triggerClassName="tw:flex">
            <button
              aria-pressed={linkedData.isOn}
              className={`${BAR_BUTTON} tw:gap-1.5 tw:px-2.5 tw:text-[13px] tw:font-semibold ${
                linkedData.isOn
                  ? 'tw:bg-utility-brand-50 tw:text-brand-secondary'
                  : ''
              }`}
              data-testid="canvas-linked-data"
              type="button"
              onClick={linkedData.onToggle}>
              <Database01 aria-hidden className="tw:size-4" />
              {t('label.data')}
            </button>
          </Tooltip>
        </>
      )}
    </Panel>
  );
};

export default CanvasControls;
