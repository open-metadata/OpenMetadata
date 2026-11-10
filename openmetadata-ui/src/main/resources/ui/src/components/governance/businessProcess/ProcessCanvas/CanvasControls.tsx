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

import { Button, ButtonUtility } from '@openmetadata/ui-core-components';
import {
  Grid01,
  Maximize01,
  Minus,
  WorkflowRedo,
  WorkflowUndo,
  ZoomIn,
  ZoomOut,
} from '@openmetadata/ui-core-components/icons';
import { useTranslation } from 'react-i18next';
import { Panel, useReactFlow, useStore } from 'reactflow';
import { MAX_FIT_ZOOM, Routing } from './bpmnEdit.constants';

export interface CanvasControlsProps {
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
}

const zoomSelector = (state: { transform: [number, number, number] }) =>
  state.transform[2];

const CanvasControls = ({ edit }: CanvasControlsProps) => {
  const { t } = useTranslation();
  const { zoomIn, zoomOut, zoomTo, fitView } = useReactFlow();
  const zoom = useStore(zoomSelector);

  return (
    <Panel
      className="tw:flex tw:items-center tw:gap-1 tw:rounded-lg tw:border tw:border-secondary tw:bg-primary tw:p-1 tw:shadow-lg"
      data-testid="process-canvas-controls"
      position="bottom-left">
      {edit && (
        <>
          <ButtonUtility
            aria-label={t('label.undo')}
            data-testid="canvas-undo"
            icon={WorkflowUndo}
            isDisabled={!edit.canUndo}
            tooltip={t('label.undo')}
            onPress={edit.onUndo}
          />
          <ButtonUtility
            aria-label={t('label.redo')}
            data-testid="canvas-redo"
            icon={WorkflowRedo}
            isDisabled={!edit.canRedo}
            tooltip={t('label.redo')}
            onPress={edit.onRedo}
          />
        </>
      )}
      <ButtonUtility
        aria-label={t('label.zoom-out')}
        data-testid="canvas-zoom-out"
        icon={ZoomOut}
        tooltip={t('label.zoom-out')}
        onPress={() => zoomOut()}
      />
      <Button
        aria-label={t('label.reset-zoom')}
        color="tertiary"
        data-testid="canvas-zoom-level"
        size="sm"
        onPress={() => zoomTo(1)}>
        {`${Math.round(zoom * 100)}%`}
      </Button>
      <ButtonUtility
        aria-label={t('label.zoom-in')}
        data-testid="canvas-zoom-in"
        icon={ZoomIn}
        tooltip={t('label.zoom-in')}
        onPress={() => zoomIn()}
      />
      <ButtonUtility
        aria-label={t('label.fit-to-screen')}
        data-testid="canvas-fit"
        icon={Maximize01}
        tooltip={t('label.fit-to-screen')}
        onPress={() => fitView({ padding: 0.1, maxZoom: MAX_FIT_ZOOM })}
      />
      {edit && (
        <>
          <ButtonUtility
            aria-label={t('label.snap-to-grid')}
            data-testid="canvas-snap"
            icon={Grid01}
            isSelected={edit.isSnapOn}
            tooltip={t('label.snap-to-grid')}
            onPress={() => edit.onSnapChange(!edit.isSnapOn)}
          />
          <ButtonUtility
            aria-label={t('label.straight-connectors')}
            data-testid="canvas-straight"
            icon={Minus}
            isSelected={edit.routing === 'straight'}
            tooltip={t('label.straight-connectors')}
            onPress={() =>
              edit.onRoutingChange(
                edit.routing === 'straight' ? 'orthogonal' : 'straight'
              )
            }
          />
        </>
      )}
    </Panel>
  );
};

export default CanvasControls;
