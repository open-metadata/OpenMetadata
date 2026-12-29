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
  Button,
  ButtonUtility,
  Card,
  ClassificationTag,
  DataProductTag,
  GlossaryTag,
} from '@openmetadata/ui-core-components';
import { Edit01 } from '@openmetadata/ui-core-components/icons';
import { ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import ClassificationTagPicker from '../../../components/common/ClassificationTagPicker/ClassificationTagPicker';
import { CustomPropertyTable } from '../../../components/common/CustomPropertyTable/CustomPropertyTable';
import GlossaryTermPicker from '../../../components/common/GlossaryTermPicker/GlossaryTermPicker';
import { AIRegistryEntityType } from '../../../constants/aiRegistry.constants';
import { TagLabel, TagSource } from '../../../generated/type/tagLabel';
import { RegistryAsset } from '../../../rest/aiRegistryAPI';
import { getEntityName } from '../../../utils/EntityNameUtils';
import entityRightPanelClassBase from '../../../utils/EntityRightPanelClassBase';
import {
  getAIRegistryDetailPath,
  getDataProductDetailsPath,
} from '../../../utils/RouterUtils';
import { isCertificationTag, isTierTag } from '../../../utils/TablePureUtils';
import { getTagName, getTagRedirectLink } from '../../../utils/TagsPureUtils';
import { useRegistryEditor } from './RegistryDetailEditor';

function getTags(asset: RegistryAsset) {
  return asset.tags ?? [];
}

function classificationTags(tags: TagLabel[]) {
  return tags.filter(
    (tag) =>
      tag.source !== TagSource.Glossary &&
      !isTierTag(tag.tagFQN) &&
      !isCertificationTag(tag.tagFQN)
  );
}

function registryDataProducts(asset: RegistryAsset) {
  return 'dataProducts' in asset ? asset.dataProducts : undefined;
}

export function RegistryProperties({
  asset,
  type,
}: {
  asset: RegistryAsset;
  type: AIRegistryEntityType;
}) {
  const { historical, permissions, update } = useRegistryEditor();

  return (
    <CustomPropertyTable
      entityDetails={asset}
      entityType={type}
      hasEditAccess={!historical && permissions.canEditCustomFields}
      hasPermission={permissions.canViewCustomFields}
      isVersionView={historical}
      onEntityUpdate={update}
    />
  );
}

function PropertySummary({
  asset,
  type,
  fqn,
}: {
  asset: RegistryAsset;
  type: AIRegistryEntityType;
  fqn: string;
}) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const properties = Object.entries(asset.extension ?? {}).slice(0, 4);

  return (
    <Card className="tw:shadow-xs" size="sm">
      <Card.Header
        className="tw:pt-3.5 tw:pb-0"
        extra={
          <Button
            color="link-color"
            size="sm"
            onPress={() =>
              navigate(`${getAIRegistryDetailPath(type, fqn)}/custom`)
            }>
            {t('label.view-all')}
          </Button>
        }
        hasDivider={false}
        title={
          <h2 className="tw:m-0 tw:text-sm tw:font-semibold">
            {t('label.custom-property-plural')}
          </h2>
        }
      />
      <Card.Content className="tw:pb-3.5">
        {properties.length ? (
          <dl className="tw:m-0">
            {properties.map(([name, value]) => (
              <div className="tw:py-1" key={name}>
                <dt className="tw:text-xs tw:text-tertiary">{name}</dt>
                <dd className="tw:m-0 tw:text-sm tw:break-words">
                  {typeof value === 'object'
                    ? JSON.stringify(value)
                    : String(value ?? '—')}
                </dd>
              </div>
            ))}
          </dl>
        ) : (
          t('label.none')
        )}
      </Card.Content>
    </Card>
  );
}

interface MetadataGroupProps {
  title: string;
  items?: ReactNode[];
  action?: ReactNode;
}

function MetadataGroup({ title, items, action }: MetadataGroupProps) {
  const { t } = useTranslation();

  return (
    <Card className="tw:shadow-xs" size="sm">
      <Card.Header
        className="tw:pt-3.5 tw:pb-0"
        hasDivider={false}
        title={
          <Box align="center" gap={1}>
            <h2 className="tw:m-0 tw:text-sm tw:font-semibold">{t(title)}</h2>
            {action}
          </Box>
        }
      />
      <Card.Content className="tw:pt-2 tw:pb-3.5">
        <Box gap={1} wrap="wrap">
          {items?.length ? (
            items
          ) : (
            <span className="tw:text-sm tw:text-tertiary">
              {t('label.none')}
            </span>
          )}
        </Box>
      </Card.Content>
    </Card>
  );
}

export default function RegistryMetadata({
  asset,
  type,
  fqn,
}: {
  asset: RegistryAsset;
  type: AIRegistryEntityType;
  fqn: string;
}) {
  const { t } = useTranslation();

  const { historical, permissions, editField, update } = useRegistryEditor();
  const editProduct = editField('dataProducts');
  const dataProducts = registryDataProducts(asset);
  const tags = getTags(asset);
  const glossary = tags.filter((tag) => tag.source === TagSource.Glossary);
  const classifications = classificationTags(tags);
  const saveTags = async (original: TagLabel[], next: TagLabel[]) => {
    const replaced = new Set(original.map((tag) => tag.tagFQN));
    try {
      await update({
        ...asset,
        tags: [...tags.filter((tag) => !replaced.has(tag.tagFQN)), ...next],
      });
    } catch {
      /* The editor reports the failed PATCH. */
    }
  };
  const groups: Array<{
    title: string;
    items?: ReactNode[];
    action?: ReactNode;
  }> = [];
  const pencil = (title: string, onClick: () => void) => (
    <ButtonUtility
      icon={Edit01}
      size="xs"
      tooltip={t('label.edit-entity', { entity: t(title) })}
      onClick={onClick}
    />
  );
  if (type !== 'promptTemplate') {
    groups.push({
      title: 'label.data-product-plural',
      action: editProduct && pencil('label.data-product-plural', editProduct),
      items: dataProducts?.map((ref) => (
        <DataProductTag
          href={
            ref.fullyQualifiedName
              ? getDataProductDetailsPath(ref.fullyQualifiedName)
              : undefined
          }
          key={ref.id}
          label={getEntityName(ref)}
          size="sm"
        />
      )),
    });
  }
  groups.push(
    {
      title: 'label.tag-plural',
      action: !historical && permissions.canEditTags && (
        <ClassificationTagPicker
          commitMode="staged"
          renderTrigger={({ toggle }) => pencil('label.tag-plural', toggle)}
          value={classifications}
          onChange={(next) => void saveTags(classifications, next)}
        />
      ),
      items: classifications.map((tag) => (
        <ClassificationTag
          color={tag.style?.color}
          href={getTagRedirectLink(tag)}
          key={tag.tagFQN}
          label={getTagName(tag)}
          size="sm"
        />
      )),
    },
    {
      title: 'label.glossary-term',
      action: !historical && permissions.canEditGlossaryTerms && (
        <GlossaryTermPicker
          commitMode="staged"
          renderTrigger={({ toggle }) => pencil('label.glossary-term', toggle)}
          value={glossary}
          onChange={(next) => void saveTags(glossary, next)}
        />
      ),
      items: glossary.map((tag) => (
        <GlossaryTag
          href={getTagRedirectLink(tag)}
          key={tag.tagFQN}
          label={getTagName(tag)}
          size="sm"
        />
      )),
    }
  );
  const Articles = entityRightPanelClassBase.getKnowLedgeArticlesWidget();

  return (
    <aside aria-label={t('label.metadata')}>
      <Box direction="col" gap={3}>
        {groups.map(({ title, items, action }) => (
          <MetadataGroup
            action={action}
            items={items}
            key={title}
            title={title}
          />
        ))}
        {!historical && Articles && (
          <Articles
            deleted={asset.deleted}
            entityId={asset.id}
            entityPermissions={permissions.permissions}
            entityType={type}
            title={t('label.knowledge-article-plural')}
          />
        )}
        {permissions.canViewCustomFields && (
          <PropertySummary asset={asset} fqn={fqn} type={type} />
        )}
      </Box>
    </aside>
  );
}
