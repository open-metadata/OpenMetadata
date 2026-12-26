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
  Badge,
  Box,
  Card,
  ClassificationTag,
  Owner,
} from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import { isEmpty } from 'lodash';
import { cloneElement, ReactElement, ReactNode } from 'react';
import { TFunction } from 'i18next';
import { useTranslation } from 'react-i18next';
import Certification from '../../../components/Certification/Certification.component';
import CertificationTag from '../../../components/common/CertificationTag/CertificationTag';
import DomainTags from '../../../components/common/DomainTags/DomainTags';
import DomainSelectableList from '../../../components/common/DomainSelectableList/DomainSelectableList.component';
import HeaderBreadcrumb from '../../../components/common/HeaderBreadcrumb/HeaderBreadcrumb.component';
import TierCard from '../../../components/common/TierCard/TierCard';
import { UserTeamSelectableList } from '../../../components/common/UserTeamSelectableList/UserTeamSelectableList.component';
import EntityHeaderProperties from '../../../components/DataAssets/EntityHeaderProperties/EntityHeaderProperties';
import { HeaderProperty } from '../../../components/DataAssets/EntityHeaderProperties/EntityHeaderProperties.types';
import { EntityPageTitle } from '../../../components/Entity/EntityPageTitle/EntityPageTitle';
import { AIRegistryEntityType } from '../../../constants/aiRegistry.constants';
import { ROUTES } from '../../../constants/constants';
import { HeaderPropertyId } from '../../../constants/EntityHeaderProperties.constants';
import { Operation } from '../../../generated/entity/policies/policy';
import { EntityReference } from '../../../generated/type/entityReference';
import { RegistryAsset } from '../../../rest/aiRegistryAPI';
import { formatDateTime } from '../../../utils/date-time/DateTimeUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import Fqn from '../../../utils/Fqn';
import {
  getCertificationTag,
  getTierTags,
} from '../../../utils/TablePureUtils';
import {
  updateCertificationTag,
  updateTierTag,
} from '../../../utils/TagsPureUtils';
import { useRegistryEditor } from './RegistryDetailEditor';
import {
  getRegistryPresentation,
  getRegistryStatusColor,
  REGISTRY_STAGE_COLORS,
  REGISTRY_STAGE_LABELS,
  REGISTRY_STATUS_LABELS,
} from './RegistryPresentation.constants';
import { getRegistryStatus } from './RegistryStatus.utils';

type Property = Omit<HeaderProperty, 'isEmpty' | 'isReadOnly'> & {
  value: unknown;
  readOnly?: boolean;
};

const toHeaderProperty = ({
  value,
  readOnly,
  ...property
}: Property): HeaderProperty => ({
  ...property,
  isEmpty: isEmpty(value) && typeof value !== 'number',
  isReadOnly: Boolean(readOnly),
});

const asReferences = (
  value: EntityReference | EntityReference[] | undefined
): EntityReference[] =>
  (Array.isArray(value) ? value : [value]).flatMap((ref) =>
    ref ? [{ ...ref, type: ref.type ?? 'domain' }] : []
  );

type Editor = ReturnType<typeof useRegistryEditor>;

interface PropertyContext {
  asset: RegistryAsset;
  t: TFunction;
  editor: Editor;
  save: (next: RegistryAsset) => Promise<void>;
}

const peopleEditor =
  (
    { asset, save }: PropertyContext,
    path: 'owners' | 'reviewers',
    label?: string
  ) =>
  (trigger: ReactElement) =>
    (
      <UserTeamSelectableList
        hasPermission
        label={label}
        multiple={{ user: true, team: path === 'owners' }}
        owner={asset[path]}
        previewSelected={path === 'reviewers'}
        triggerClassName="tw:flex"
        onUpdate={(refs) => save({ ...asset, [path]: refs ?? [] })}>
        {trigger}
      </UserTeamSelectableList>
    );

const ownerList = (owners?: EntityReference[]) => (
  <Owner
    avatarSize={24}
    isCompactView={false}
    maxVisibleOwners={3}
    owners={owners}
    showLabel={false}
  />
);

function getPeopleProperties(context: PropertyContext): Property[] {
  const { asset, t, save, editor } = context;
  const canEdit = (path: string) => Boolean(editor.editField(path));

  return [
    {
      id: HeaderPropertyId.Domains,
      label: t('label.domain-plural'),
      value: asset.domains,
      content: <DomainTags domains={asset.domains} maxVisible={1} />,
      renderEditor: canEdit('domains')
        ? (trigger) => (
            <DomainSelectableList
              hasPermission
              multiple
              selectedDomain={asset.domains}
              onUpdate={(domains) =>
                save({ ...asset, domains: asReferences(domains) })
              }>
              {trigger}
            </DomainSelectableList>
          )
        : undefined,
    },
    {
      id: HeaderPropertyId.Owners,
      label: t('label.owner-plural'),
      value: asset.owners,
      content: ownerList(asset.owners),
      renderEditor: canEdit('owners')
        ? peopleEditor(context, 'owners')
        : undefined,
    },
    {
      id: HeaderPropertyId.Reviewers,
      label: t('label.reviewer-plural'),
      value: asset.reviewers,
      content: ownerList(asset.reviewers),
      renderEditor: canEdit('reviewers')
        ? peopleEditor(context, 'reviewers', t('label.reviewer-plural'))
        : undefined,
    },
  ];
}

function getTierProperty({
  asset,
  t,
  save,
  editor,
}: PropertyContext): Property {
  const tags = asset.tags ?? [];
  const tier = getTierTags(tags);

  return {
    id: HeaderPropertyId.Tier,
    label: t('label.tier'),
    value: tier,
    content: tier && (
      <ClassificationTag
        label={tier.displayName || tier.tagFQN.split('.').pop() || tier.tagFQN}
        size="sm"
      />
    ),
    renderEditor:
      !editor.historical && editor.permissions.canEditTier
        ? (trigger) => (
            <TierCard
              currentTier={tier?.tagFQN}
              updateTier={(tag) =>
                save({ ...asset, tags: updateTierTag(tags, tag) })
              }>
              {trigger}
            </TierCard>
          )
        : undefined,
  };
}

function getCertificationProperty({
  asset,
  t,
  save,
  editor,
}: PropertyContext): Property {
  const cert = 'certification' in asset ? asset.certification : undefined;
  const certTag = cert?.tagLabel ?? getCertificationTag(asset.tags ?? []);

  return {
    id: HeaderPropertyId.Certification,
    label: t('label.certification'),
    value: cert ?? certTag,
    content: cert ? (
      <CertificationTag
        showName
        certification={{
          ...cert,
          tagLabel: {
            ...cert.tagLabel,
            name: cert.tagLabel.name ?? Fqn.split(cert.tagLabel.tagFQN).at(-1),
          },
        }}
      />
    ) : (
      certTag?.displayName
    ),
    renderEditor:
      !editor.historical && editor.permissions.can(Operation.EditCertification)
        ? (trigger) => (
            <Certification
              permission
              currentCertificate={certTag?.tagFQN}
              onCertificationUpdate={(tag) =>
                save({ ...asset, certification: updateCertificationTag(tag) })
              }>
              {trigger}
            </Certification>
          )
        : undefined,
  };
}

function getStageProperty({ asset, t, editor }: PropertyContext): Property {
  const stage =
    'developmentStage' in asset ? asset.developmentStage : undefined;
  const edit = editor.editField('developmentStage');

  return {
    id: HeaderPropertyId.Stage,
    label: t('label.stage'),
    value: stage,
    content: stage && (
      <Badge
        color={REGISTRY_STAGE_COLORS[stage] ?? 'gray'}
        size="sm"
        type="color">
        {t(REGISTRY_STAGE_LABELS[stage] ?? stage)}
      </Badge>
    ),
    // The stage has no inline picker: its pencil opens the asset form.
    renderEditor: edit
      ? (trigger) => {
          const button = trigger as ReactElement<{ onPress?: () => void }>;

          return cloneElement(button, {
            onPress: () => {
              button.props.onPress?.();
              edit();
            },
          });
        }
      : undefined,
  };
}

function useHeaderProperties(
  asset: RegistryAsset,
  type: AIRegistryEntityType,
  typeLabel: string
): HeaderProperty[] {
  const { t } = useTranslation();
  const editor = useRegistryEditor();
  const save = async (next: RegistryAsset) => {
    try {
      await editor.update(next);
    } catch {
      /* The editor reports the failed PATCH. */
    }
  };
  const context = { asset, t, editor, save };
  const created =
    asset.lifeCycle?.created?.timestamp ??
    ('createdAt' in asset ? asset.createdAt : undefined);

  return [
    ...getPeopleProperties(context),
    getTierProperty(context),
    ...(type === 'promptTemplate' ? [] : [getCertificationProperty(context)]),
    ...(type === 'aiApplication' || type === 'mcpServer'
      ? [getStageProperty(context)]
      : []),
    {
      id: HeaderPropertyId.Type,
      label: t('label.type'),
      value: typeLabel,
      content: typeLabel,
      readOnly: true,
    },
    {
      id: HeaderPropertyId.CreatedTime,
      label: t('label.created-time'),
      value: created,
      content: created == null ? undefined : formatDateTime(created),
      readOnly: true,
    },
  ].map(toHeaderProperty);
}

export default function RegistryAssetHeader({
  asset,
  type,
  fqn,
  actions,
  toolbar,
}: {
  asset: RegistryAsset;
  type: AIRegistryEntityType;
  fqn: string;
  actions: ReactNode;
  toolbar: ReactNode;
}) {
  const { t } = useTranslation();
  const name = getEntityName(asset);
  const {
    icon: Icon,
    className,
    labelKey,
  } = getRegistryPresentation(
    type,
    'applicationType' in asset ? asset.applicationType : undefined
  );
  const metadataKey =
    {
      'label.ai-application': 'label.application',
      'label.ai-agent': 'label.agent',
    }[labelKey] ?? labelKey;
  const parents = Fqn.split(fqn).slice(0, -1);
  const service = 'service' in asset ? asset.service : undefined;
  const status = getRegistryStatus(asset);
  const properties = useHeaderProperties(asset, type, t(metadataKey));

  return (
    <Card>
      <Card.Content>
        <Box direction="col" gap={5}>
          <Box align="center" gap={4} justify="between" wrap="wrap">
            <Box className="tw:min-w-0 tw:flex-1">
              <HeaderBreadcrumb
                autoCollapse
                noMargin
                items={[
                  { label: t('label.ai-registry'), href: ROUTES.AI_REGISTRY },
                  ...parents.map((part, i) => ({
                    isDisabled: true,
                    label:
                      i === 0 && service
                        ? getEntityName(service)
                        : Fqn.unquoteName(part),
                  })),
                  { label: name },
                ]}
                showHome={false}
                size="xs"
              />
            </Box>
            <Box align="center" gap={1}>
              {toolbar}
            </Box>
          </Box>
          <Box align="center" gap={4} wrap="wrap">
            <EntityPageTitle
              badges={
                status && (
                  <Badge
                    color={getRegistryStatusColor(status)}
                    size="sm"
                    type="color">
                    {t(REGISTRY_STATUS_LABELS[status] ?? status)}
                  </Badge>
                )
              }
              deleted={asset.deleted}
              displayName={asset.displayName}
              icon={
                <span
                  className={classNames(
                    'tw:grid tw:size-10 tw:shrink-0 tw:place-items-center tw:rounded-lg tw:border tw:border-secondary',
                    className
                  )}>
                  <Icon aria-hidden className="tw:size-5" />
                </span>
              }
              name={asset.name}
            />
            <Box align="center" className="tw:shrink-0" gap={2}>
              {actions}
            </Box>
          </Box>
          <EntityHeaderProperties properties={properties} />
        </Box>
      </Card.Content>
    </Card>
  );
}
