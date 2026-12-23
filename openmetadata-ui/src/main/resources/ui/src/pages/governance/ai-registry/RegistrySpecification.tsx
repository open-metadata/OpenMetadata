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
  Table,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  ArrowUpRight,
  Edit01,
  Plus,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { startCase } from 'lodash';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { REGISTRY_TYPE_STYLES } from '../../../components/governance/ai-registry/RegistryAssetForm.constants';
import { EntityType } from '../../../enums/entity.enum';
import { EntityReference } from '../../../generated/type/entityReference';
import { getEntityLinkFromType } from '../../../utils/EntityLinkUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getSafeHttpUrl } from '../../../utils/StringUtils';
import { RegistryBlock, RegistryValue } from './RegistryDetail.types';
import { useRegistryEditor } from './RegistryDetailEditor';
import {
  REGISTRY_FIELD_FALLBACK_STYLE,
  REGISTRY_FIELD_STYLES,
} from './RegistryPresentation.constants';

const VISIBLE_VALUES = 3;
const EMPTY = '—';

function getReferencePath(entity: EntityReference) {
  const type = Object.values(EntityType).find(
    (candidate) => candidate === entity.type
  );

  return type && entity.fullyQualifiedName
    ? getEntityLinkFromType(entity.fullyQualifiedName, type) || undefined
    : undefined;
}

const referenceName = (entity: EntityReference) =>
  getEntityName(entity) || entity.fullyQualifiedName || entity.id;

export function RegistryReference({
  entity,
  className = 'tw:text-brand-secondary tw:hover:underline',
}: {
  entity: EntityReference;
  className?: string;
}) {
  const href = getReferencePath(entity);
  const name = referenceName(entity);

  return href ? (
    <Link className={className} to={href}>
      {name}
    </Link>
  ) : (
    <>{name}</>
  );
}

const isEmpty = (value: RegistryValue) =>
  value == null || value === '' || (Array.isArray(value) && !value.length);

const asUrl = (value: RegistryValue) =>
  typeof value === 'string' &&
  /^https?:\/\//i.test(value) &&
  getSafeHttpUrl(value)
    ? value
    : undefined;

const translate = (t: (key: string) => string, key: string) =>
  key.startsWith('label.') ? t(key) : startCase(key);

function Heading({ title, count }: { title: string; count?: number }) {
  return (
    <>
      <Typography
        as="h2"
        className="not-prose tw:m-0"
        size="text-sm"
        weight="semibold">
        {title}
      </Typography>
      {Boolean(count) && (
        <Badge color="gray" size="sm">
          {count}
        </Badge>
      )}
    </>
  );
}

function Pencil({ label, onClick }: { label: string; onClick: () => void }) {
  const { t } = useTranslation();

  return (
    <ButtonUtility
      icon={Edit01}
      size="xs"
      tooltip={t('label.edit-entity', { entity: label })}
      onClick={onClick}
    />
  );
}

function AddButton({
  label,
  onClick,
}: {
  label?: string;
  onClick: () => void;
}) {
  const { t } = useTranslation();

  return (
    <Button
      aria-label={label && t('label.add-entity', { entity: label })}
      color="link-color"
      iconLeading={Plus}
      size="sm"
      onPress={onClick}>
      {t('label.add')}
    </Button>
  );
}

function ValueList({ value }: { value: string[] | EntityReference[] }) {
  const { t } = useTranslation();
  const [showAll, setShowAll] = useState(false);
  const shown = showAll ? value : value.slice(0, VISIBLE_VALUES);
  const hidden = value.length - shown.length;
  const more = hidden > 0 && (
    <button
      className="tw:cursor-pointer tw:border-0 tw:bg-transparent tw:p-0 tw:text-sm tw:font-medium tw:text-tertiary tw:hover:text-brand-secondary"
      type="button"
      onClick={() => setShowAll(true)}>
      {t('label.kg-more-count', { count: hidden })}
    </button>
  );

  return (
    <Box className="tw:mt-1" gap={1} wrap="wrap">
      {typeof value[0] === 'string'
        ? (shown as string[]).map((item) => (
            <Badge key={item} size="sm" type="modern">
              {item}
            </Badge>
          ))
        : (shown as EntityReference[]).map((item) => (
            <Badge key={item.id} size="sm" type="modern">
              <RegistryReference
                className="tw:max-w-full tw:truncate tw:text-current tw:hover:text-brand-secondary"
                entity={item}
              />
            </Badge>
          ))}
      {more}
    </Box>
  );
}

function FieldValue({ name, value }: { name: string; value: RegistryValue }) {
  const { t } = useTranslation();
  if (Array.isArray(value)) {
    return <ValueList value={value} />;
  }
  if (typeof value === 'object' && value !== null) {
    const unit = t(value.fileCount === 1 ? 'label.file' : 'label.file-plural');

    return (
      <span className="tw:truncate">
        {value.fileCount} {unit}
        {value.entryFile && ` · ${value.entryFile}`}
      </span>
    );
  }
  // A skill source joins the repository and a path, so it is not always a page that opens.
  const url = name === 'label.source' ? undefined : asUrl(value);
  if (url) {
    return (
      <a
        className="tw:group/link tw:flex tw:min-w-0 tw:items-center tw:gap-1.5 tw:text-primary tw:no-underline tw:hover:text-brand-secondary"
        href={url}
        rel="noopener noreferrer"
        target="_blank">
        <span className="tw:truncate">{url.replace(/^https?:\/\//, '')}</span>
        <ArrowUpRight
          aria-hidden
          className="tw:size-3.5 tw:shrink-0 tw:opacity-0 tw:transition-opacity tw:group-hover/link:opacity-100"
        />
      </a>
    );
  }
  const text =
    name === 'label.source' && value === 'Managed'
      ? t('label.ai-registry')
      : String(value);

  return <span className="tw:truncate">{text}</span>;
}

function EmptyValue({ label, edit }: { label: string; edit?: () => void }) {
  return edit ? (
    <AddButton label={label} onClick={edit} />
  ) : (
    <Typography color="secondary" size="text-sm" weight="regular">
      {EMPTY}
    </Typography>
  );
}

function FieldItem({
  name,
  value,
  field,
  metric,
}: {
  name: string;
  value: RegistryValue;
  field?: string;
  metric: boolean;
}) {
  const { t } = useTranslation();
  const { editField } = useRegistryEditor();
  const edit = field ? editField(field) : undefined;
  const label = translate(t, name);
  const { icon: Icon, className } =
    REGISTRY_FIELD_STYLES[name] ?? REGISTRY_FIELD_FALLBACK_STYLE;
  const empty = isEmpty(value);

  return (
    <Box
      className="tw:relative tw:min-h-11.5 tw:min-w-0 tw:pl-12"
      direction="col">
      <span
        aria-hidden
        className={`tw:absolute tw:top-1.25 tw:left-0 tw:flex tw:size-9 tw:items-center tw:justify-center tw:rounded-lg ${className}`}>
        <Icon className="tw:size-4.5" />
      </span>
      <dt className="tw:flex tw:min-h-5 tw:items-center tw:gap-1 tw:text-xs tw:text-tertiary">
        {label}
        {edit && !empty && <Pencil label={label} onClick={edit} />}
      </dt>
      <dd
        className={classNames(
          'tw:m-0 tw:flex tw:min-h-7 tw:min-w-0 tw:items-center tw:text-primary',
          metric
            ? 'tw:text-lg tw:font-semibold tw:tabular-nums'
            : 'tw:text-sm tw:font-medium'
        )}>
        {empty ? (
          <EmptyValue edit={edit} label={label} />
        ) : (
          <FieldValue name={name} value={value} />
        )}
      </dd>
    </Box>
  );
}

export function FieldGrid({ block }: { block: RegistryBlock }) {
  const metric = block.layout === 'metrics';

  return (
    <dl
      className={classNames(
        'tw:m-0 tw:grid tw:gap-x-6 tw:gap-y-5',
        metric
          ? 'tw:grid-cols-[repeat(auto-fit,minmax(min(160px,100%),1fr))]'
          : 'tw:grid-cols-[repeat(auto-fill,minmax(min(100%,max(220px,calc((100%-48px)/3))),1fr))]'
      )}>
      {block.rows?.map(([name, value]) => (
        <FieldItem
          field={block.rowEditors?.[name]}
          key={name}
          metric={metric}
          name={name}
          value={value}
        />
      ))}
    </dl>
  );
}

function Value({ value }: { value: RegistryValue }) {
  const { t } = useTranslation();
  if (Array.isArray(value)) {
    return value.length ? (
      <Box gap={1} rowGap={1} wrap="wrap">
        {value.map((item) =>
          typeof item === 'string' ? (
            <Badge key={item} size="sm" type="modern">
              {item}
            </Badge>
          ) : (
            <RegistryReference entity={item} key={item.id} />
          )
        )}
      </Box>
    ) : (
      <Typography color="secondary" size="text-sm">
        {t('label.none')}
      </Typography>
    );
  }
  if (typeof value === 'object' && value !== null) {
    return <FieldValue name="" value={value} />;
  }
  const url = asUrl(value);
  if (url) {
    return (
      <a href={url} rel="noreferrer" target="_blank">
        {url}
      </a>
    );
  }

  return <>{value === '' || value == null ? EMPTY : value}</>;
}

function SpecificationRows({
  rows,
  rowEditors,
}: {
  rows: NonNullable<RegistryBlock['rows']>;
  rowEditors: RegistryBlock['rowEditors'];
}) {
  const { t } = useTranslation();
  const { editField } = useRegistryEditor();

  return (
    <dl className="tw:m-0">
      {rows.map(([key, value]) => {
        const field = rowEditors?.[key];
        const edit = field && editField(field);
        const label = translate(t, key);

        return (
          <Box
            className="tw:border-b tw:border-secondary tw:py-2 tw:text-sm"
            gap={2}
            key={key}>
            <dt className="tw:m-0 tw:min-w-0 tw:basis-1/4 tw:shrink-0 tw:text-tertiary">
              <Box align="center" gap={1}>
                {label}
                {edit && <Pencil label={label} onClick={edit} />}
              </Box>
            </dt>
            <dd className="tw:m-0 tw:min-w-0 tw:flex-1 tw:font-medium tw:break-words">
              <Value value={value} />
            </dd>
          </Box>
        );
      })}
    </dl>
  );
}

export function ReferenceCell({ entity }: { entity: EntityReference }) {
  const style =
    REGISTRY_TYPE_STYLES[entity.type as keyof typeof REGISTRY_TYPE_STYLES];
  const Icon = style?.icon;

  return (
    <Box align="center" className="tw:min-w-0 tw:font-semibold" gap={3}>
      {Icon && (
        <span className="tw:flex tw:size-9 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-lg tw:border tw:border-secondary tw:text-utility-purple-700">
          <Icon className="tw:size-5" />
        </span>
      )}
      <span className="tw:min-w-0 tw:truncate">
        <RegistryReference
          className="tw:text-primary tw:hover:text-brand-secondary"
          entity={entity}
        />
      </span>
    </Box>
  );
}

function RecordCell({
  value,
  onSelect,
}: {
  value: RegistryValue;
  onSelect?: (id: string) => void;
}) {
  if (typeof value === 'string' && onSelect) {
    return (
      <Button color="link-color" size="sm" onPress={() => onSelect(value)}>
        {value}
      </Button>
    );
  }
  if (
    Array.isArray(value) &&
    value.length === 1 &&
    typeof value[0] !== 'string'
  ) {
    return <ReferenceCell entity={value[0]} />;
  }

  return <Value value={value} />;
}

function RecordTable({
  block,
  onSelectRecord,
}: {
  block: RegistryBlock;
  onSelectRecord?: (id: string) => void;
}) {
  const { t } = useTranslation();
  const columns = block.columns ?? [];

  return (
    <Box className="tw:-mx-4 tw:-mb-2" direction="col">
      <Table
        aria-label={t(block.title)}
        highlightRowOnHover={Boolean(onSelectRecord)}
        size="compact">
        <Table.Header>
          {columns.map((label, col) => (
            <Table.Head
              id={label}
              isRowHeader={col === 0}
              key={label}
              label={t(label)}
            />
          ))}
        </Table.Header>
        <Table.Body>
          {block.records?.map((row) => (
            <Table.Row id={JSON.stringify(row)} key={JSON.stringify(row)}>
              {row.map((value, col) => (
                <Table.Cell key={columns[col]}>
                  <RecordCell
                    value={value}
                    onSelect={col === 0 ? onSelectRecord : undefined}
                  />
                </Table.Cell>
              ))}
            </Table.Row>
          ))}
        </Table.Body>
      </Table>
    </Box>
  );
}

function CodeBlock({ content }: { content: string }) {
  let offset = 0;

  return (
    <Card color="secondary" size="sm">
      <Card.Content>
        <pre className="tw:m-0 tw:font-mono tw:text-sm tw:break-words tw:whitespace-pre-wrap tw:text-secondary">
          {/* Template {{variables}} are highlighted. */}
          {content.split(/(\{\{[^}]+\}\})/).map((part) => {
            const key = offset;
            offset += part.length;

            return part.startsWith('{{') ? (
              <Typography
                color="brand"
                key={key}
                size="text-sm"
                weight="medium">
                {part}
              </Typography>
            ) : (
              part
            );
          })}
        </pre>
      </Card.Content>
    </Card>
  );
}

function headerCount(block: RegistryBlock) {
  if (block.showTotal) {
    return block.rows?.reduce(
      (sum, [, value]) => sum + (Array.isArray(value) ? value.length : 0),
      0
    );
  }
  const records = block.records?.length ?? 0;

  return block.title === 'label.model-plural' && records > 1
    ? records
    : undefined;
}

function SpecificationHeader({ block }: { block: RegistryBlock }) {
  const { t } = useTranslation();
  const title = block.title.startsWith('label.') ? t(block.title) : block.title;
  const { editField } = useRegistryEditor();
  const edit = editField(block.editField ?? '');
  const total = headerCount(block);

  return (
    <Card.Header
      extra={
        block.annotation && (
          <Typography color="secondary" size="text-xs">
            {t(block.annotation)}
          </Typography>
        )
      }
      hasDivider={false}
      subtitle={
        block.subtitle && (
          <Typography color="secondary" size="text-sm">
            {t(block.subtitle)}
          </Typography>
        )
      }
      title={
        <Box align="center" gap={2}>
          <Heading count={total} title={title} />
          {edit && block.content && <Pencil label={title} onClick={edit} />}
        </Box>
      }
    />
  );
}

function BlockRows({ block }: { block: RegistryBlock }) {
  return block.layout ? (
    <FieldGrid block={block} />
  ) : (
    <SpecificationRows rowEditors={block.rowEditors} rows={block.rows ?? []} />
  );
}

function EmptyBlock({ block }: { block: RegistryBlock }) {
  const { t } = useTranslation();
  const { editField } = useRegistryEditor();
  const edit = editField(block.editField ?? '');

  return edit ? (
    <AddButton label={translate(t, block.title)} onClick={edit} />
  ) : (
    <Typography color="secondary" size="text-sm">
      {block.columns ? EMPTY : t('label.no-data')}
    </Typography>
  );
}

function SpecificationBody({
  block,
  onSelectRecord,
}: {
  block: RegistryBlock;
  onSelectRecord?: (id: string) => void;
}) {
  const hasTable = Boolean(block.columns && block.records?.length);
  if (!block.rows?.length && !block.content && !hasTable) {
    return <EmptyBlock block={block} />;
  }

  return (
    <>
      {Boolean(block.rows?.length) && <BlockRows block={block} />}
      {block.content && <CodeBlock content={block.content} />}
      {hasTable && (
        <RecordTable block={block} onSelectRecord={onSelectRecord} />
      )}
    </>
  );
}

export function RegistrySpecification({
  block,
  onSelectRecord,
}: {
  block: RegistryBlock;
  onSelectRecord?: (id: string) => void;
}) {
  return (
    <Card className="tw:min-w-0" size="sm">
      <SpecificationHeader block={block} />
      <Card.Content>
        <SpecificationBody block={block} onSelectRecord={onSelectRecord} />
      </Card.Content>
    </Card>
  );
}
