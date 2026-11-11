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
  NativeSelect,
  TextArea,
} from '@openmetadata/ui-core-components';
import { TFunction } from 'i18next';
import { useTranslation } from 'react-i18next';
import { BpmnModel, ShapeInfo } from '../ProcessCanvas/bpmn.types';
import {
  ACTIVITY_KINDS,
  AddKind,
  IMPLEMENTATION_TYPES,
  OM_PROPERTIES,
  PALETTE_GROUPS,
} from '../ProcessCanvas/bpmnEdit.constants';
import {
  addKindOf,
  familyOf,
  PropertyChange,
} from '../ProcessCanvas/bpmnProperties.utils';
import { ElementDetails } from '../ProcessCanvas/bpmnRead.utils';
import { shapeLabel } from './ProcessElementPanel.utils';

interface ElementFieldsProps {
  canEdit: boolean;
  details: ElementDetails;
  element: ShapeInfo;
  model: BpmnModel;
  onEdit: (change: PropertyChange) => void;
}

const KIND_LABELS = new Map<AddKind, string>(
  PALETTE_GROUPS.flatMap((group) => group.items).map(({ kind, label }) => [
    kind,
    label,
  ])
);
const GATEWAYS_WITH_DEFAULT = ['exclusiveGateway', 'inclusiveGateway'];

const propertyOf = (details: ElementDetails, name: string) =>
  details.properties[name] ?? '';

/**
 * The known implementations, then the stored value when it is none of them, so it never reads as another
 * option; with nothing stored a disabled prompt is shown, so no option is already chosen.
 */
const implementationOptions = (stored: string, t: TFunction) => {
  const options = IMPLEMENTATION_TYPES.map((type) => ({
    label: t(`label.implementation-${type}`),
    value: type as string,
  }));

  if (!stored) {
    return [
      {
        label: t('label.select-field', { field: t('label.implementation') }),
        value: '',
        disabled: true,
      },
      ...options,
    ];
  }

  return options.some(({ value }) => value === stored)
    ? options
    : [...options, { label: stored, value: stored }];
};

const CommonFields = ({
  canEdit,
  details,
  element,
  onEdit,
}: Omit<ElementFieldsProps, 'model'>) => {
  const { t } = useTranslation();
  const { id } = element;
  const family = familyOf(element);

  return (
    <>
      <Input
        inputDataTestId="process-element-name-input"
        isReadOnly={!canEdit}
        label={t('label.name')}
        value={details.name}
        onChange={(value) => onEdit({ type: 'name', id, value })}
      />
      {family.length > 0 && (
        <NativeSelect
          data-testid="process-element-type"
          disabled={!canEdit}
          label={t('label.element-type')}
          options={family.map((option) => ({
            label: t(KIND_LABELS.get(option) ?? ''),
            value: option,
          }))}
          value={addKindOf(element)}
          onChange={(event) =>
            onEdit({ type: 'kind', id, kind: event.target.value as AddKind })
          }
        />
      )}
      <TextArea
        data-testid="process-element-documentation-input"
        isReadOnly={!canEdit}
        label={t('label.documentation')}
        rows={3}
        value={details.documentation}
        onChange={(value) => onEdit({ type: 'documentation', id, value })}
      />
    </>
  );
};

const ActivityFields = ({
  canEdit,
  details,
  element,
  onEdit,
}: Omit<ElementFieldsProps, 'model'>) => {
  const { t } = useTranslation();
  const { id } = element;
  const edit = (name: string) => (value: string) =>
    onEdit({ type: 'property', id, name, value });
  const storedImplementation = propertyOf(
    details,
    OM_PROPERTIES.implementationType
  );

  return (
    <>
      <Input
        inputDataTestId="process-element-performer"
        isReadOnly={!canEdit}
        label={t('label.performer')}
        placeholder={t('message.bpmn-performer-hint')}
        value={propertyOf(details, OM_PROPERTIES.performer)}
        onChange={edit(OM_PROPERTIES.performer)}
      />
      <Input
        inputDataTestId="process-element-target-time"
        isReadOnly={!canEdit}
        label={t('label.target-time')}
        placeholder="PT4H"
        value={propertyOf(details, OM_PROPERTIES.targetTime)}
        onChange={edit(OM_PROPERTIES.targetTime)}
      />
      {element.kind === 'serviceTask' && (
        <>
          <NativeSelect
            data-testid="process-element-implementation-type"
            disabled={!canEdit}
            label={t('label.implementation')}
            options={implementationOptions(storedImplementation, t)}
            value={storedImplementation}
            onChange={(event) =>
              edit(OM_PROPERTIES.implementationType)(event.target.value)
            }
          />
          <Input
            aria-label={t('label.implementation')}
            inputDataTestId="process-element-implementation"
            isReadOnly={!canEdit}
            value={propertyOf(details, OM_PROPERTIES.implementation)}
            onChange={edit(OM_PROPERTIES.implementation)}
          />
        </>
      )}
      {element.kind === 'businessRuleTask' && (
        <Input
          inputDataTestId="process-element-decision-ref"
          isReadOnly={!canEdit}
          label={t('label.decision-reference')}
          value={propertyOf(details, OM_PROPERTIES.decisionRef)}
          onChange={edit(OM_PROPERTIES.decisionRef)}
        />
      )}
    </>
  );
};

const ScriptFields = ({
  canEdit,
  details,
  element,
  onEdit,
}: Omit<ElementFieldsProps, 'model'>) => {
  const { t } = useTranslation();
  const { id } = element;

  return (
    <>
      <Input
        inputDataTestId="process-element-script-format"
        isReadOnly={!canEdit}
        label={t('label.script-format')}
        placeholder="javascript"
        value={details.scriptFormat}
        onChange={(format) => onEdit({ type: 'script', id, format })}
      />
      <TextArea
        data-testid="process-element-script"
        isReadOnly={!canEdit}
        label={t('label.script')}
        rows={4}
        value={details.script}
        onChange={(script) => onEdit({ type: 'script', id, script })}
      />
    </>
  );
};

const EventFields = ({
  canEdit,
  details,
  element,
  onEdit,
}: Omit<ElementFieldsProps, 'model'>) => {
  const { t } = useTranslation();
  const { id } = element;

  return element.event?.definition === 'timer' ? (
    <Input
      inputDataTestId="process-element-timer"
      isReadOnly={!canEdit}
      label={t('label.wait-duration')}
      placeholder="PT1H"
      value={details.timerDuration}
      onChange={(value) => onEdit({ type: 'timer', id, value })}
    />
  ) : (
    <Input
      inputDataTestId="process-element-message"
      isReadOnly={!canEdit}
      label={t('label.message-reference')}
      value={details.messageName}
      onChange={(value) => onEdit({ type: 'message', id, value })}
    />
  );
};

const DefaultFlowField = ({
  canEdit,
  element,
  model,
  onEdit,
}: Omit<ElementFieldsProps, 'details'>) => {
  const { t } = useTranslation();
  const { id } = element;
  const outgoing = [...model.edges.values()].filter(
    (edge) => edge.kind === 'sequenceFlow' && edge.sourceId === id
  );
  const flowLabel = (edgeName?: string, targetId?: string) =>
    `${edgeName || t('label.unlabeled')} → ${shapeLabel(
      targetId ? model.shapes.get(targetId) : undefined,
      targetId,
      t
    )}`;

  return outgoing.length < 2 ? null : (
    <NativeSelect
      data-testid="process-element-default-flow"
      disabled={!canEdit}
      hint={t('message.bpmn-default-flow-hint')}
      label={t('label.default-flow')}
      options={[
        { label: t('label.none'), value: '' },
        ...outgoing.map((edge) => ({
          label: flowLabel(edge.name, edge.targetId),
          value: edge.id,
        })),
      ]}
      value={outgoing.find((edge) => edge.isDefault)?.id ?? ''}
      onChange={(event) =>
        onEdit({
          type: 'defaultFlow',
          gatewayId: id,
          flowId: event.target.value || undefined,
        })
      }
    />
  );
};

const ElementFields = (props: ElementFieldsProps) => {
  const { kind, event } = props.element;
  const isCatchEvent =
    kind === 'intermediateCatchEvent' &&
    (event?.definition === 'timer' || event?.definition === 'message');

  return (
    <Box direction="col" gap={3}>
      <CommonFields {...props} />
      {ACTIVITY_KINDS.has(kind) && <ActivityFields {...props} />}
      {kind === 'scriptTask' && <ScriptFields {...props} />}
      {isCatchEvent && <EventFields {...props} />}
      {GATEWAYS_WITH_DEFAULT.includes(kind) && <DefaultFlowField {...props} />}
    </Box>
  );
};

export default ElementFields;
