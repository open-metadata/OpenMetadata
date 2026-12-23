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
  Button,
  ButtonUtility,
  Card,
} from '@openmetadata/ui-core-components';
import { CpuChip01, Edit01 } from '@openmetadata/ui-core-components/icons';
import { startCase } from 'lodash';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { EntityType } from '../../../enums/entity.enum';
import { EntityReference } from '../../../generated/type/entityReference';
import { getEntityLinkFromType } from '../../../utils/EntityLinkUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getSafeHttpUrl } from '../../../utils/StringUtils';
import { RegistryBlock, RegistryValue } from './RegistryDetail.types';

import { useRegistryEditor } from './RegistryDetailEditor';

const skillBadgeClass = 'tw:px-2 tw:py-0 tw:text-[13px] tw:leading-5';

function getReferencePath(entity: EntityReference) {
  const type = Object.values(EntityType).find(
    (candidate) => candidate === entity.type
  );

  return type && entity.fullyQualifiedName
    ? getEntityLinkFromType(entity.fullyQualifiedName, type) || undefined
    : undefined;
}

export function RegistryReference({
  entity,
  rowLabel,
}: {
  entity: EntityReference;
  rowLabel?: string;
}) {
  const href = getReferencePath(entity);
  const name = getEntityName(entity) || entity.fullyQualifiedName || entity.id;
  if (rowLabel === 'label.data-referenced') {
    return (
      <Badge className={skillBadgeClass} href={href} size="sm" type="color">
        <span className="tw:min-w-0 tw:truncate">
          {entity.fullyQualifiedName || name}
        </span>
      </Badge>
    );
  }
  if (rowLabel === 'label.loaded-by') {
    return (
      <Badge
        className="tw:gap-1.5 tw:px-2.5 tw:py-0.5 tw:text-[13px] tw:shadow-none"
        href={href}
        size="sm"
        type="modern">
        {entity.type === 'aiApplication' && (
          <CpuChip01
            aria-hidden
            className="tw:size-3 tw:shrink-0 tw:text-fg-warning-primary"
          />
        )}
        <span
          className={
            href
              ? 'tw:min-w-0 tw:truncate tw:text-brand-secondary'
              : 'tw:min-w-0 tw:truncate'
          }>
          {name}
        </span>
      </Badge>
    );
  }

  return href ? (
    <Link className="tw:text-brand-secondary tw:hover:underline" to={href}>
      {name}
    </Link>
  ) : (
    <span>{name}</span>
  );
}

function ValueList({
  value,
  rowLabel,
  skillDefinition,
}: {
  value: string[] | EntityReference[];
  rowLabel?: string;
  skillDefinition: boolean;
}) {
  const { t } = useTranslation();

  return value.length ? (
    <Box gap={skillDefinition ? 2 : 1} rowGap={1} wrap="wrap">
      {value.map((item) =>
        typeof item === 'string' ? (
          <Badge
            className={skillDefinition ? skillBadgeClass : undefined}
            key={item}
            size="sm"
            type={skillDefinition ? 'color' : 'modern'}>
            {item}
          </Badge>
        ) : (
          <RegistryReference entity={item} key={item.id} rowLabel={rowLabel} />
        )
      )}
    </Box>
  ) : (
    <span className="tw:text-tertiary">{t('label.none')}</span>
  );
}

function ScalarValue({
  value,
  provenanceField,
}: {
  value: string | number | undefined;
  provenanceField?: string;
}) {
  const { t } = useTranslation();
  const content = value === '' || value == null ? '—' : value;
  if (
    provenanceField === 'label.source' ||
    provenanceField === 'label.source-revision'
  ) {
    const text =
      provenanceField === 'label.source' && value === 'Managed'
        ? t('label.ai-registry')
        : content;

    return (
      <code className="tw:font-mono tw:text-xs tw:wrap-anywhere">{text}</code>
    );
  }
  if (
    typeof value === 'string' &&
    /^https?:\/\//i.test(value) &&
    getSafeHttpUrl(value)
  ) {
    return (
      <a href={value} rel="noreferrer" target="_blank">
        {content}
      </a>
    );
  }

  return <>{content}</>;
}

function Value({
  value,
  rowLabel,
  skillDefinition = false,
}: {
  value: RegistryValue;
  rowLabel?: string;
  skillDefinition?: boolean;
}) {
  const { t } = useTranslation();
  if (Array.isArray(value)) {
    return (
      <ValueList
        rowLabel={rowLabel}
        skillDefinition={skillDefinition}
        value={value}
      />
    );
  }
  if (typeof value === 'object' && value !== null) {
    const unit = t(value.fileCount === 1 ? 'label.file' : 'label.file-plural');

    return (
      <>
        {value.fileCount} {unit}
        {value.entryFile &&
          ` · ${t('label.skill-entry-file', { file: value.entryFile })}`}
      </>
    );
  }

  return (
    <ScalarValue
      provenanceField={skillDefinition ? rowLabel : undefined}
      value={value}
    />
  );
}

function RecordCell({
  value,
  onSelect,
}: {
  value: RegistryValue;
  onSelect?: (id: string) => void;
}) {
  return typeof value === 'string' && onSelect ? (
    <Button color="link-color" size="sm" onPress={() => onSelect(value)}>
      {value}
    </Button>
  ) : (
    <Value value={value} />
  );
}

function SpecificationLabel({ name, field }: { name: string; field?: string }) {
  const { t } = useTranslation();
  const { editField } = useRegistryEditor();
  const edit = field && editField(field);
  const label = name.startsWith('label.') ? t(name) : startCase(name);

  return (
    <Box align="center" gap={1}>
      {label}
      {edit && (
        <ButtonUtility
          icon={Edit01}
          size="xs"
          tooltip={t('label.edit-entity', { entity: label })}
          onClick={edit}
        />
      )}
    </Box>
  );
}

function SpecificationRows({
  rows,
  rowEditors,
  skillDefinition,
}: {
  rows: NonNullable<RegistryBlock['rows']>;
  rowEditors: RegistryBlock['rowEditors'];
  skillDefinition: boolean;
}) {
  const columns = skillDefinition
    ? 'tw:grid-cols-[min(25%,12rem)_minmax(0,1fr)] tw:leading-[19px]'
    : 'tw:grid-cols-[minmax(0,26%)_minmax(0,1fr)]';

  return (
    <dl className="tw:m-0">
      {rows.map(([key, value]) => (
        <div
          className={`tw:grid tw:gap-2 tw:border-b tw:border-secondary tw:py-2 tw:text-sm ${columns}`}
          key={key}>
          <dt className="tw:m-0 tw:text-tertiary">
            <SpecificationLabel field={rowEditors?.[key]} name={key} />
          </dt>
          <dd className="tw:m-0 tw:font-medium tw:break-words">
            <Value
              rowLabel={key}
              skillDefinition={skillDefinition}
              value={value}
            />
          </dd>
        </div>
      ))}
    </dl>
  );
}

function SpecificationHeader({ block }: { block: RegistryBlock }) {
  const { t } = useTranslation();
  const title = block.title.startsWith('label.') ? t(block.title) : block.title;
  const { editField } = useRegistryEditor();
  const edit = editField(block.editField ?? '');

  return (
    <Card.Header
      className="tw:px-5 tw:pt-4 tw:pb-0"
      extra={
        block.annotation && (
          <span className="tw:text-xs tw:text-tertiary">
            {t(block.annotation)}
          </span>
        )
      }
      hasDivider={false}
      subtitle={
        block.subtitle && (
          <span className="tw:text-[13px]">{t(block.subtitle)}</span>
        )
      }
      title={
        <Box align="center" gap={1}>
          <h2 className="tw:m-0 tw:text-sm tw:font-semibold">{title}</h2>
          {edit && (
            <ButtonUtility
              icon={Edit01}
              size="xs"
              tooltip={t('label.edit-entity', { entity: title })}
              onClick={edit}
            />
          )}
        </Box>
      }
    />
  );
}

export function RegistrySpecification({
  block,
  onSelectRecord,
}: {
  block: RegistryBlock;
  onSelectRecord?: (id: string) => void;
}) {
  const { t } = useTranslation();
  const skillDefinition = block.title === 'label.skill-definition';
  const empty = ![
    block.content,
    block.rows?.length,
    block.records?.length,
  ].some(Boolean);

  return (
    <Card className="tw:min-w-0 tw:shadow-xs" size="sm">
      <SpecificationHeader block={block} />
      <Card.Content className="tw:px-5 tw:pt-3 tw:pb-4">
        {block.rows && (
          <SpecificationRows
            rowEditors={block.rowEditors}
            rows={block.rows}
            skillDefinition={skillDefinition}
          />
        )}
        {block.content && (
          <pre className="tw:m-0 tw:rounded-lg tw:border tw:border-secondary tw:bg-secondary tw:p-3 tw:font-mono tw:text-xs tw:whitespace-pre-wrap tw:break-words">
            {block.content}
          </pre>
        )}
        {block.columns && !!block.records?.length && (
          <div className="tw:overflow-x-auto">
            <table className="tw:w-full tw:border-collapse tw:text-left tw:text-sm">
              <thead>
                <tr>
                  {block.columns.map((label) => (
                    <th
                      className="tw:border-b tw:border-secondary tw:px-2 tw:py-2 tw:font-medium tw:text-tertiary"
                      key={label}
                      scope="col">
                      {t(label)}
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {block.records.map((row) => (
                  <tr
                    className="tw:border-b tw:border-secondary"
                    key={JSON.stringify(row)}>
                    {row.map((value, col) => (
                      <td
                        className="tw:px-2 tw:py-2 tw:align-top"
                        key={block.columns?.[col]}>
                        <RecordCell
                          value={value}
                          onSelect={col === 0 ? onSelectRecord : undefined}
                        />
                      </td>
                    ))}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
        {empty && (
          <span className="tw:text-sm tw:text-tertiary">
            {t('label.no-data')}
          </span>
        )}
      </Card.Content>
    </Card>
  );
}
