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

import { Toggle } from '@openmetadata/ui-core-components';
import { ArrowRight } from '@openmetadata/ui-core-components/icons';
import { useTranslation } from 'react-i18next';
import { BpmnModel, EdgeInfo } from '../ProcessCanvas/bpmn.types';
import { PropertyChange } from '../ProcessCanvas/bpmnProperties.utils';
import { ElementDetails } from '../ProcessCanvas/bpmnRead.utils';
import {
  InputField,
  ReadOnlyValue,
  TextAreaField,
} from '../ProcessPropertiesPanel/PanelFields';
import { shapeLabel } from './ProcessElementPanel.utils';

interface FlowFieldsProps {
  canEdit: boolean;
  details: ElementDetails;
  element: EdgeInfo;
  model: BpmnModel;
  onEdit: (change: PropertyChange) => void;
}

interface DefaultFlowToggleProps
  extends Pick<FlowFieldsProps, 'canEdit' | 'onEdit'> {
  flowId: string;
  gatewayId: string;
  isDefault?: boolean;
}

const DefaultFlowToggle = ({
  canEdit,
  flowId,
  gatewayId,
  isDefault,
  onEdit,
}: DefaultFlowToggleProps) => {
  const { t } = useTranslation();

  return canEdit ? (
    <Toggle
      data-testid="process-flow-default"
      hint={t('label.taken-when-no-condition-matches')}
      isSelected={isDefault}
      label={t('label.default-flow')}
      onChange={(isSelected) =>
        onEdit({
          type: 'defaultFlow',
          gatewayId,
          flowId: isSelected ? flowId : undefined,
        })
      }
    />
  ) : (
    <ReadOnlyValue
      hint={t('label.taken-when-no-condition-matches')}
      label={t('label.default-flow')}
      testId="process-flow-default"
      value={t(isDefault ? 'label.yes' : 'label.no')}
    />
  );
};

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

  return (
    <>
      <div
        className="tw:flex tw:items-center tw:gap-2 tw:rounded-lg tw:bg-secondary tw:px-3 tw:py-2.5 tw:text-[13px] tw:leading-[normal] tw:text-secondary"
        data-testid="process-flow-ends">
        <span className="tw:truncate tw:font-medium">
          {shapeLabel(source, sourceId, t)}
        </span>
        <ArrowRight
          aria-hidden
          className="tw:size-4 tw:shrink-0 tw:text-fg-quaternary"
        />
        <span className="tw:truncate tw:font-medium">
          {shapeLabel(target, targetId, t)}
        </span>
      </div>
      <InputField
        canEdit={canEdit}
        inputDataTestId="process-flow-label"
        label={t('label.label')}
        placeholder={t('message.bpmn-flow-label-hint')}
        value={details.name}
        onChange={(value) => onEdit({ type: 'name', id, value })}
      />
      {isFromGateway && (
        <TextAreaField
          canEdit={canEdit}
          data-testid="process-flow-condition"
          label={t('label.condition-expression')}
          placeholder="${approved == true}"
          rows={2}
          size="xs"
          textAreaClassName="tw:font-mono"
          value={details.condition}
          onChange={(value) => onEdit({ type: 'condition', flowId: id, value })}
        />
      )}
      {canBeDefault && sourceId && (
        <DefaultFlowToggle
          canEdit={canEdit}
          flowId={id}
          gatewayId={sourceId}
          isDefault={element.isDefault}
          onEdit={onEdit}
        />
      )}
    </>
  );
};

export default FlowFields;
