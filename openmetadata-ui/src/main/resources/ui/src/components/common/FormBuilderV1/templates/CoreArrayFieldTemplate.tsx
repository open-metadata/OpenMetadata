/*
 *  Copyright 2025 Collate.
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

import { ButtonUtility, Typography } from '@openmetadata/ui-core-components';
import { Plus, Trash01 } from '@openmetadata/ui-core-components/icons';
import {
  ADDITIONAL_PROPERTY_FLAG,
  ArrayFieldItemTemplateProps,
  ArrayFieldTemplateProps,
  getTemplate,
  getUiOptions,
} from '@rjsf/utils';
import { isObject } from 'lodash';
import { Fragment, FunctionComponent, MouseEvent } from 'react';
import { useTranslation } from 'react-i18next';
import {
  getArrayItemSchema,
  hasObjectItems,
} from './CoreArrayFieldTemplate.utils';

// A list of objects, such as a connection's mapping rules: a titled section with
// a divider above it, like the connection form's other full-width groups, and
// one bordered card per item (drawn by CoreArrayFieldItemTemplate).
const CoreObjectArrayFieldTemplate: FunctionComponent<
  ArrayFieldTemplateProps
> = ({ title, canAdd, onAddClick, items, fieldPathId, schema, registry }) => {
  const { t } = useTranslation();
  const itemSchema = getArrayItemSchema(schema, registry);
  const description = schema.description ?? itemSchema?.description;
  const titleId = `${fieldPathId.$id}__title`;

  return (
    <section
      aria-labelledby={titleId}
      className="tw:flex tw:w-full tw:min-w-0 tw:flex-col tw:gap-3 tw:border-t tw:border-secondary tw:pt-4 tw:in-[.connection-advanced-full-row]:border-t-0 tw:in-[.connection-advanced-full-row]:pt-0"
      data-testid={`array-field-${fieldPathId.$id}`}>
      <div className="tw:flex tw:items-start tw:justify-between tw:gap-4">
        <div className="tw:flex tw:min-w-0 tw:flex-col tw:gap-0.5">
          <Typography
            as="span"
            className="tw:text-primary"
            id={titleId}
            size="text-sm"
            weight="semibold">
            {title}
          </Typography>
          {description && (
            <Typography as="span" className="tw:text-tertiary" size="text-xs">
              {description}
            </Typography>
          )}
        </div>
        {canAdd && (
          <ButtonUtility
            color="primary"
            data-testid={`add-item-${title}`}
            icon={Plus}
            id={`${fieldPathId.$id}`}
            size="lg"
            tooltip={t('label.add-entity', { entity: title })}
            onClick={onAddClick}
          />
        )}
      </div>
      {items.length === 0 && (
        <Typography
          as="span"
          className="tw:leading-5 tw:text-tertiary"
          size="text-xs">
          {t('label.no-entity-added', { entity: title })}
        </Typography>
      )}
      {items}
    </section>
  );
};

export const CoreArrayFieldTemplate: FunctionComponent<
  ArrayFieldTemplateProps
> = (props) => {
  const { title, canAdd, onAddClick, items, fieldPathId, schema, registry } =
    props;
  const { t } = useTranslation();
  if (hasObjectItems(schema, registry)) {
    return <CoreObjectArrayFieldTemplate {...props} />;
  }
  // A map entry's key is already shown beside its value.
  const isMapEntry = ADDITIONAL_PROPERTY_FLAG in schema;

  return (
    <Fragment>
      <div className="tw:flex tw:items-center tw:justify-between tw:bg-utility-gray-blue-50">
        {!isMapEntry && (
          <Typography
            as="label"
            className="tw:text-primary"
            size="text-sm"
            weight="medium">
            {title}
          </Typography>
        )}
        {canAdd && (
          <ButtonUtility
            color="primary"
            data-testid={`add-item-${title}`}
            icon={Plus}
            id={`${fieldPathId.$id}`}
            tooltip={t('label.add-entity', { entity: title })}
            onClick={onAddClick}
          />
        )}
      </div>
      {items}
    </Fragment>
  );
};

// RJSF 6 renders each array item through this template and hands the array
// template the results. Under CoreArrayFieldTemplate, `schema` (the item's own
// schema) picks the numbered card for an object item and the plain row for any
// other; a form or field that brings its own array template gets the bare item,
// as it drew its items itself before RJSF 6. The active array template is
// resolved like RJSF does, so a field's `ui:ArrayFieldTemplate` counts.
export const CoreArrayFieldItemTemplate: FunctionComponent<
  ArrayFieldItemTemplateProps
> = ({ children, buttonsProps, index, schema, registry, parentUiSchema }) => {
  const { t } = useTranslation();
  const { hasRemove, onRemoveItem } = buttonsProps;

  const arrayTemplate =
    registry &&
    getTemplate(
      'ArrayFieldTemplate',
      registry,
      getUiOptions(parentUiSchema, registry.globalUiOptions)
    );

  if (arrayTemplate !== CoreArrayFieldTemplate) {
    return <>{children}</>;
  }

  if (schema.type === 'object' || isObject(schema.properties)) {
    const itemTitle = schema.title
      ? t('label.entity-number', { entity: schema.title, number: index + 1 })
      : t('label.item-number', { number: index + 1 });

    return (
      <div
        className="tw:flex tw:flex-col tw:gap-3 tw:rounded-xl tw:border tw:border-secondary tw:p-4"
        data-testid={`array-item-${index}`}>
        <div className="tw:flex tw:items-center tw:justify-between tw:gap-4">
          <Typography
            as="span"
            className="tw:text-secondary"
            size="text-sm"
            weight="medium">
            {itemTitle}
          </Typography>
          {hasRemove && (
            <ButtonUtility
              data-testid={`remove-item-${index}`}
              icon={Trash01}
              size="sm"
              tooltip={t('label.remove-entity', { entity: itemTitle })}
              onClick={(event: MouseEvent<HTMLButtonElement>) =>
                onRemoveItem(event)
              }
            />
          )}
        </div>
        {children}
      </div>
    );
  }

  return (
    <div
      className={`tw:flex tw:w-full tw:items-center${
        index > 0 ? ' tw:mt-2' : ''
      }`}>
      <div className="tw:flex-1">{children}</div>
      {hasRemove && (
        <ButtonUtility
          className="tw:ml-2"
          icon={Trash01}
          size="sm"
          tooltip={t('label.remove')}
          onClick={(event: MouseEvent<HTMLButtonElement>) =>
            onRemoveItem(event)
          }
        />
      )}
    </div>
  );
};
