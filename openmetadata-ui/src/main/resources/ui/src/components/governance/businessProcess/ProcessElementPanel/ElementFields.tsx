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
  Divider,
  Select,
  SelectItemType,
  Typography,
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
import {
  InputField,
  SelectField,
  TextAreaField,
} from '../ProcessPropertiesPanel/PanelFields';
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
const SYSTEM_PERFORMER_KINDS = ['serviceTask', 'scriptTask'];
const NO_FLOW = '';

const propertyOf = (details: ElementDetails, name: string) =>
  details.properties[name] ?? '';

const IMPLEMENTATION_VALUE_LABELS: Record<string, string> = {
  expression: 'label.expression',
  external: 'label.topic',
};
const DEFAULT_IMPLEMENTATION_VALUE_LABEL = 'label.class-name';

/**
 * The known implementations, then the stored value when it is none of them, so it never reads as another
 * option; with nothing stored no option is chosen and the select shows its prompt.
 */
const implementationItems = (
  stored: string,
  t: TFunction
): SelectItemType[] => {
  const items = IMPLEMENTATION_TYPES.map((type) => ({
    id: type as string,
    label: t(`label.implementation-${type}`),
  }));

  return !stored || items.some(({ id }) => id === stored)
    ? items
    : [...items, { id: stored, label: stored }];
};

const outgoingFlows = (model: BpmnModel, id: string) =>
  [...model.edges.values()].filter(
    (edge) => edge.kind === 'sequenceFlow' && edge.sourceId === id
  );

const CONFIGURED_KINDS: ReadonlySet<string> = new Set([
  'serviceTask',
  'businessRuleTask',
  'scriptTask',
]);

const isConfiguredCatchEvent = ({ kind, event }: ShapeInfo) =>
  kind === 'intermediateCatchEvent' &&
  (event?.definition === 'timer' || event?.definition === 'message');

const hasDefaultFlowChoice = (element: ShapeInfo, model: BpmnModel) =>
  GATEWAYS_WITH_DEFAULT.includes(element.kind) &&
  outgoingFlows(model, element.id).length > 1;

/** What the Configuration section holds for an element, which decides whether it shows at all. */
const hasConfiguration = (element: ShapeInfo, model: BpmnModel) =>
  CONFIGURED_KINDS.has(element.kind) ||
  isConfiguredCatchEvent(element) ||
  hasDefaultFlowChoice(element, model);

/** Name and, for an element that has a family, its type. */
export const IdentityFields = ({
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
      <InputField
        canEdit={canEdit}
        inputDataTestId="process-element-name-input"
        label={t('label.name')}
        placeholder={t('label.unnamed')}
        value={details.name}
        onChange={(value) => onEdit({ type: 'name', id, value })}
      />
      {family.length > 0 && (
        <SelectField
          canEdit={canEdit}
          data-testid="process-element-type"
          items={family.map((option) => ({
            id: option as string,
            label: t(KIND_LABELS.get(option) ?? ''),
          }))}
          label={t('label.element-type')}
          selectedKey={addKindOf(element) ?? null}
          onSelectionChange={(key) =>
            onEdit({ type: 'kind', id, kind: key as AddKind })
          }>
          {(item) => (
            <Select.Item id={item.id} key={item.id}>
              {item.label}
            </Select.Item>
          )}
        </SelectField>
      )}
    </>
  );
};

/** An activity's performer and target time, side by side. */
export const ActivityFields = ({
  canEdit,
  details,
  element,
  onEdit,
}: Omit<ElementFieldsProps, 'model'>) => {
  const { t } = useTranslation();
  const edit = (name: string) => (value: string) =>
    onEdit({ type: 'property', id: element.id, name, value });

  return ACTIVITY_KINDS.has(element.kind) ? (
    <div className="tw:grid tw:grid-cols-[minmax(0,1.4fr)_minmax(0,1fr)] tw:gap-3">
      <InputField
        canEdit={canEdit}
        inputDataTestId="process-element-performer"
        label={t('label.performer')}
        placeholder={t(
          SYSTEM_PERFORMER_KINDS.includes(element.kind)
            ? 'message.bpmn-performer-hint-system'
            : 'message.bpmn-performer-hint'
        )}
        value={propertyOf(details, OM_PROPERTIES.performer)}
        onChange={edit(OM_PROPERTIES.performer)}
      />
      <InputField
        canEdit={canEdit}
        inputClassName="tw:font-mono"
        inputDataTestId="process-element-target-time"
        label={t('label.target-time')}
        placeholder="PT4H"
        value={propertyOf(details, OM_PROPERTIES.targetTime)}
        onChange={edit(OM_PROPERTIES.targetTime)}
      />
    </div>
  ) : null;
};

const ServiceFields = ({
  canEdit,
  details,
  element,
  onEdit,
}: Omit<ElementFieldsProps, 'model'>) => {
  const { t } = useTranslation();
  const edit = (name: string) => (value: string) =>
    onEdit({ type: 'property', id: element.id, name, value });
  const stored = propertyOf(details, OM_PROPERTIES.implementationType);

  return (
    <>
      <SelectField
        canEdit={canEdit}
        data-testid="process-element-implementation-type"
        items={implementationItems(stored, t)}
        label={t('label.implementation')}
        placeholder={t('label.select-field', {
          field: t('label.implementation'),
        })}
        selectedKey={stored || null}
        onSelectionChange={(key) =>
          edit(OM_PROPERTIES.implementationType)(String(key))
        }>
        {(item) => (
          <Select.Item id={item.id} key={item.id}>
            {item.label}
          </Select.Item>
        )}
      </SelectField>
      <InputField
        canEdit={canEdit}
        inputClassName="tw:font-mono"
        inputDataTestId="process-element-implementation"
        label={t(
          IMPLEMENTATION_VALUE_LABELS[stored] ??
            DEFAULT_IMPLEMENTATION_VALUE_LABEL
        )}
        value={propertyOf(details, OM_PROPERTIES.implementation)}
        onChange={edit(OM_PROPERTIES.implementation)}
      />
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
      <InputField
        canEdit={canEdit}
        inputDataTestId="process-element-script-format"
        label={t('label.script-format')}
        placeholder="javascript"
        value={details.scriptFormat}
        onChange={(format) => onEdit({ type: 'script', id, format })}
      />
      <TextAreaField
        canEdit={canEdit}
        data-testid="process-element-script"
        label={t('label.script')}
        rows={5}
        size="xs"
        textAreaClassName="tw:font-mono"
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
    <InputField
      canEdit={canEdit}
      hint={t('label.iso-8601')}
      inputClassName="tw:font-mono"
      inputDataTestId="process-element-timer"
      label={t('label.wait-duration')}
      placeholder="P3D"
      value={details.timerDuration}
      onChange={(value) => onEdit({ type: 'timer', id, value })}
    />
  ) : (
    <InputField
      canEdit={canEdit}
      inputClassName="tw:font-mono"
      inputDataTestId="process-element-message"
      label={t('label.message-reference')}
      placeholder="Message_ownerResponded"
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
  const outgoing = outgoingFlows(model, id);
  const flowLabel = (edgeName?: string, targetId?: string) =>
    `${edgeName || t('label.unlabeled')} → ${shapeLabel(
      targetId ? model.shapes.get(targetId) : undefined,
      targetId,
      t
    )}`;

  return outgoing.length < 2 ? null : (
    <SelectField
      canEdit={canEdit}
      data-testid="process-element-default-flow"
      hint={t('message.bpmn-default-flow-hint')}
      items={[
        { id: NO_FLOW, label: t('label.none') },
        ...outgoing.map((edge) => ({
          id: edge.id,
          label: flowLabel(edge.name, edge.targetId),
        })),
      ]}
      label={t('label.default-flow')}
      selectedKey={outgoing.find((edge) => edge.isDefault)?.id ?? NO_FLOW}
      onSelectionChange={(key) =>
        onEdit({
          type: 'defaultFlow',
          gatewayId: id,
          flowId: key ? String(key) : undefined,
        })
      }>
      {(item) => (
        <Select.Item id={item.id} key={item.id}>
          {item.label}
        </Select.Item>
      )}
    </SelectField>
  );
};

const DecisionFields = ({
  canEdit,
  details,
  element,
  onEdit,
}: Omit<ElementFieldsProps, 'model'>) => {
  const { t } = useTranslation();

  return (
    <InputField
      canEdit={canEdit}
      inputClassName="tw:font-mono"
      inputDataTestId="process-element-decision-ref"
      label={t('label.decision-reference')}
      placeholder="decision_tierAssignment"
      value={propertyOf(details, OM_PROPERTIES.decisionRef)}
      onChange={(value) =>
        onEdit({
          type: 'property',
          id: element.id,
          name: OM_PROPERTIES.decisionRef,
          value,
        })
      }
    />
  );
};

const KindFields = (props: ElementFieldsProps) => {
  const { kind } = props.element;

  return (
    <>
      {kind === 'serviceTask' && <ServiceFields {...props} />}
      {kind === 'businessRuleTask' && <DecisionFields {...props} />}
      {kind === 'scriptTask' && <ScriptFields {...props} />}
      {isConfiguredCatchEvent(props.element) && <EventFields {...props} />}
      {GATEWAYS_WITH_DEFAULT.includes(kind) && <DefaultFlowField {...props} />}
    </>
  );
};

/** The kind specific fields, under a "Configuration" heading, which an element with none leaves out. */
export const ConfigurationFields = (props: ElementFieldsProps) => {
  const { t } = useTranslation();

  return hasConfiguration(props.element, props.model) ? (
    <>
      <Divider />
      <Typography
        className="tw:leading-[normal]"
        size="text-sm"
        weight="semibold">
        {t('label.configuration')}
      </Typography>
      <KindFields {...props} />
    </>
  ) : null;
};

export const DocumentationField = ({
  canEdit,
  details,
  element,
  onEdit,
}: Omit<ElementFieldsProps, 'model'>) => {
  const { t } = useTranslation();

  return (
    <>
      <Divider />
      <TextAreaField
        canEdit={canEdit}
        data-testid="process-element-documentation-input"
        label={t('label.documentation')}
        placeholder={t('message.bpmn-documentation-hint')}
        rows={3}
        size="sm"
        value={details.documentation}
        onChange={(value) =>
          onEdit({ type: 'documentation', id: element.id, value })
        }
      />
    </>
  );
};
