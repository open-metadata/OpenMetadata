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
  Box,
  Input,
  TextArea,
  Toggle,
  Typography,
} from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { BpmnModel, EdgeInfo, ShapeInfo } from '../ProcessCanvas/bpmn.types';
import { PropertyChange } from '../ProcessCanvas/bpmnProperties.utils';
import { ElementDetails } from '../ProcessCanvas/bpmnRead.utils';
import { accessibleName } from '../ProcessCanvas/ProcessCanvas.utils';

interface FlowFieldsProps {
  canEdit: boolean;
  details: ElementDetails;
  element: EdgeInfo;
  model: BpmnModel;
  onEdit: (change: PropertyChange) => void;
}

const FlowFields = ({
  canEdit,
  details,
  element,
  model,
  onEdit,
}: FlowFieldsProps) => {
  const { t } = useTranslation();
  const { id, sourceId, targetId } = element;
  const source = sourceId ? model.shapes.get(sourceId) : undefined;
  const target = targetId ? model.shapes.get(targetId) : undefined;
  const isFromGateway = Boolean(source?.kind.endsWith('Gateway'));
  const canBeDefault =
    source?.kind === 'exclusiveGateway' || source?.kind === 'inclusiveGateway';
  const nameOf = (shape?: ShapeInfo, fallback?: string) =>
    shape
      ? shape.name || accessibleName({ ...shape, name: undefined }, t)
      : fallback ?? '';

  return (
    <Box direction="col" gap={3}>
      <Typography
        color="secondary"
        data-testid="process-flow-ends"
        size="text-sm">
        {nameOf(source, sourceId)} → {nameOf(target, targetId)}
      </Typography>
      <Input
        inputDataTestId="process-flow-label"
        isReadOnly={!canEdit}
        label={t('label.label')}
        value={details.name}
        onChange={(value) => onEdit({ type: 'name', id, value })}
      />
      {isFromGateway && (
        <TextArea
          data-testid="process-flow-condition"
          isReadOnly={!canEdit}
          label={t('label.condition-expression')}
          rows={2}
          value={details.condition}
          onChange={(value) => onEdit({ type: 'condition', flowId: id, value })}
        />
      )}
      {canBeDefault && sourceId && (
        <Toggle
          data-testid="process-flow-default"
          hint={t('message.bpmn-default-flow-hint')}
          isDisabled={!canEdit}
          isSelected={element.isDefault}
          label={t('label.default-flow')}
          onChange={(isSelected) =>
            onEdit({
              type: 'defaultFlow',
              gatewayId: sourceId,
              flowId: isSelected ? id : undefined,
            })
          }
        />
      )}
    </Box>
  );
};

export default FlowFields;
