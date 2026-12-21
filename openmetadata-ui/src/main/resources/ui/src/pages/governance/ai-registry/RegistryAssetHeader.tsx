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
  ButtonUtility,
  Card,
  ClassificationTag,
  DomainTag,
  Owner,
} from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import HeaderBreadcrumb from '../../../components/common/HeaderBreadcrumb/HeaderBreadcrumb.component';
import { AIRegistryEntityType } from '../../../constants/aiRegistry.constants';
import { ROUTES } from '../../../constants/constants';
import { RegistryAsset } from '../../../rest/aiRegistryAPI';
import { formatDateTime } from '../../../utils/date-time/DateTimeUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getDomainPath } from '../../../utils/RouterUtils';
import {
  getCertificationTag,
  getTierTags,
} from '../../../utils/TablePureUtils';
import {
  getRegistryPresentation,
  getRegistryStatusColor,
  REGISTRY_STATUS_LABELS,
} from './RegistryPresentation.constants';
import { getRegistryStatus } from './RegistryStatus.utils';

import { ReactNode } from 'react';

import { Edit01 } from '@openmetadata/ui-core-components/icons';
import { useState } from 'react';
import Certification from '../../../components/Certification/Certification.component';
import CertificationTag from '../../../components/common/CertificationTag/CertificationTag';
import CopyButton from '../../../components/common/CopyButton/CopyButton';
import TierCard from '../../../components/common/TierCard/TierCard';
import { Operation } from '../../../generated/entity/policies/policy';
import Fqn from '../../../utils/Fqn';
import {
  updateCertificationTag,
  updateTierTag,
} from '../../../utils/TagsPureUtils';
import { useRegistryEditor } from './RegistryDetailEditor';

function useEditPencil() {
  const { t } = useTranslation();

  return (label: string, action?: () => void) => (
    <ButtonUtility
      icon={Edit01}
      size="xs"
      tooltip={t('label.edit-entity', { entity: t(label) })}
      onClick={action}
    />
  );
}

function useTierField(asset: RegistryAsset) {
  const { historical, permissions, update } = useRegistryEditor();
  const pencil = useEditPencil();
  const [tierOpen, setTierOpen] = useState(false);
  const tags = asset.tags ?? [];
  const tier = getTierTags(tags);
  const tierField = {
    label: 'label.tier',
    action: !historical && permissions.canEditTier && (
      <TierCard
        currentTier={tier?.tagFQN}
        open={tierOpen}
        updateTier={async (tag) => {
          try {
            await update({ ...asset, tags: updateTierTag(tags, tag) });
          } catch {
            /* The editor reports the failed PATCH. */
          } finally {
            setTierOpen(false);
          }
        }}
        onOpenChange={setTierOpen}>
        {pencil('label.tier')}
      </TierCard>
    ),
    value: tier && (
      <ClassificationTag
        label={tier.displayName || tier.tagFQN.split('.').pop() || tier.tagFQN}
        size="sm"
      />
    ),
  };

  return tierField;
}

function useCertificationField(asset: RegistryAsset) {
  const { historical, permissions, update } = useRegistryEditor();
  const pencil = useEditPencil();
  const [certOpen, setCertOpen] = useState(false);
  const tags = asset.tags ?? [];
  const cert = 'certification' in asset ? asset.certification : undefined;
  const certTag = cert?.tagLabel ?? getCertificationTag(tags);

  return {
    label: 'label.certification',
    action: !historical && permissions.can(Operation.EditCertification) && (
      <Certification
        permission
        currentCertificate={certTag?.tagFQN}
        popoverProps={{ open: certOpen, onOpenChange: setCertOpen }}
        onCertificationUpdate={async (tag) => {
          try {
            await update({
              ...asset,
              certification: updateCertificationTag(tag),
            });
          } catch {
            /* The editor reports the failed PATCH. */
          }
        }}>
        {pencil('label.certification')}
      </Certification>
    ),
    value: cert ? (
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
  };
}

function useClassifications(asset: RegistryAsset, type: AIRegistryEntityType) {
  const tier = useTierField(asset);
  const certification = useCertificationField(asset);

  return type === 'promptTemplate' ? [tier] : [tier, certification];
}

function AssetMetadata({
  asset,
  typeLabel,
  type,
}: {
  asset: RegistryAsset;
  type: AIRegistryEntityType;
  typeLabel: string;
}) {
  const { t } = useTranslation();
  const { editField } = useRegistryEditor();
  const pencil = useEditPencil();
  const classifications = useClassifications(asset, type);
  const stage =
    'developmentStage' in asset ? asset.developmentStage : undefined;
  const created =
    asset.lifeCycle?.created?.timestamp ??
    ('createdAt' in asset ? asset.createdAt : undefined);
  const fieldEdit = (path: string, label: string) => {
    const edit = editField(path);

    return edit && pencil(label, edit);
  };
  const fields: Array<{
    label: string;
    action?: ReactNode;
    value?: ReactNode;
  }> = [
    {
      label: 'label.domain-plural',
      action: fieldEdit('domains', 'label.domain-plural'),
      value: asset.domains?.map((ref) => (
        <DomainTag
          href={
            ref.fullyQualifiedName
              ? getDomainPath(ref.fullyQualifiedName)
              : undefined
          }
          key={ref.id}
          label={getEntityName(ref)}
          size="sm"
        />
      )),
    },
    {
      label: 'label.owner-plural',
      action: fieldEdit('owners', 'label.owner-plural'),
      value: (
        <Owner
          isCompactView={false}
          owners={asset.owners}
          placeHolder={t('label.unassigned')}
          showLabel={false}
        />
      ),
    },
    {
      label: 'label.reviewer-plural',
      action: fieldEdit('reviewers', 'label.reviewer-plural'),
      value: asset.reviewers?.length ? (
        <Owner
          isCompactView={false}
          owners={asset.reviewers}
          showLabel={false}
        />
      ) : undefined,
    },
    ...classifications,
  ];
  if (type === 'aiApplication' || type === 'mcpServer') {
    fields.push({
      label: 'label.stage',
      action: fieldEdit('developmentStage', 'label.stage'),
      value: stage && (
        <Badge
          color={stage === 'Production' ? 'success' : 'gray'}
          size="sm"
          type="color">
          {stage}
        </Badge>
      ),
    });
  }
  fields.push(
    { label: 'label.type', value: typeLabel },
    {
      label: 'label.created-time',
      value: created == null ? undefined : formatDateTime(created),
    }
  );

  return (
    <dl className="tw:m-0 tw:flex tw:flex-wrap tw:gap-x-7 tw:gap-y-4">
      {fields.map(({ label, value, action }) => (
        <div className="tw:min-w-0" key={label}>
          <dt className="tw:mb-1.5 tw:flex tw:min-h-5 tw:items-center tw:gap-1 tw:text-sm tw:font-medium tw:text-tertiary">
            {t(label)}
            {action}
          </dt>
          <dd className="tw:m-0 tw:flex tw:min-h-6 tw:flex-wrap tw:items-center tw:gap-1 tw:text-sm tw:font-medium">
            {value && !(Array.isArray(value) && !value.length) ? value : '—'}
          </dd>
        </div>
      ))}
    </dl>
  );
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

  return (
    <Card className="tw:shadow-xs">
      <Card.Content className="tw:px-4 tw:py-4 tw:md:px-[22px] tw:md:py-5">
        <Box direction="col" gap={5}>
          <Box
            align="center"
            className="tw:min-w-0"
            gap={2}
            justify="between"
            wrap="wrap">
            <HeaderBreadcrumb
              noMargin
              className="tw:min-w-0 tw:max-w-full"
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
            />
            <Box align="center" gap={1}>
              {toolbar}
            </Box>
          </Box>
          <Box align="start" gap={3}>
            <span
              className={`tw:grid tw:size-12 tw:shrink-0 tw:place-items-center tw:rounded-xl tw:border tw:border-secondary ${className}`}>
              <Icon className="tw:size-6" />
            </span>
            <Box className="tw:min-w-0 tw:flex-1" direction="col" gap={1}>
              <Box align="center" gap={2} wrap="wrap">
                <h1 className="tw:m-0 tw:text-2xl tw:leading-tight tw:font-bold tw:break-words">
                  {name}
                </h1>
                <CopyButton
                  size="xs"
                  tooltip={t('label.copy-fqn')}
                  value={fqn}
                />
                {status && (
                  <Badge
                    color={getRegistryStatusColor(status)}
                    size="sm"
                    type="color">
                    {t(REGISTRY_STATUS_LABELS[status] ?? status)}
                  </Badge>
                )}
              </Box>
              <span className="tw:font-mono tw:text-sm tw:wrap-anywhere tw:text-tertiary">
                {fqn}
              </span>
            </Box>
            {actions}
          </Box>
          <AssetMetadata asset={asset} type={type} typeLabel={t(metadataKey)} />
        </Box>
      </Card.Content>
    </Card>
  );
}
