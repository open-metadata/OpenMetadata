/*
 *  Copyright 2022 Collate.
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

import { ObjectFieldTemplatePropertyType } from '@rjsf/utils';
import { cloneDeep, isEmpty, isPlainObject, isString } from 'lodash';
import { Children, isValidElement, ReactNode } from 'react';

export function escapeBackwardSlashChar<T>(formData: T): T {
  for (const key in formData) {
    if (typeof formData[key as keyof T] === 'object') {
      escapeBackwardSlashChar(formData[key as keyof T]);
    } else {
      const data = formData[key as keyof T];
      if (isString(data)) {
        formData[key as keyof T] = data.replace(
          /\\n/g,
          '\n'
        ) as unknown as T[keyof T];
      }
    }
  }

  return formData;
}

function formatConnectionFields<T>(formData: T, field: string): T {
  if (formData && formData[field as keyof T]) {
    // Since connection options support value of type string or object
    // try to parse the string value as object
    const options = formData[field as keyof T];

    for (const key in options) {
      const value = options[key];
      try {
        formData[field as keyof T][key] = JSON.parse(
          value as unknown as string
        );
      } catch (_) {
        // ignore exception
      }
    }
  }

  return formData;
}

// Drops map rows the user added but never filled in, recognised by RJSF's default key and
// value. For string-valued maps RJSF seeds a new row with 'New Value'; for maps whose value
// schema is a type-less anyOf (e.g. the ownerConfig maps in the Metadata pipeline form) RJSF
// coerces the new row's type to object, so it defaults to {} (or [] for array-valued maps).
// The empty-structure check must run before recursing, otherwise an empty object/array has no
// keys to visit and the row would survive the cleanup as schema-invalid data.
export function formatAdditionalProperties<T>(formData: T): T {
  for (const key in formData) {
    const data = formData[key as keyof T];
    if (typeof data === 'object' && data !== null) {
      const isEmptyStructure = Array.isArray(data)
        ? data.length === 0
        : Object.keys(data).length === 0;
      if (key.startsWith('newKey') && isEmptyStructure) {
        delete formData[key];

        continue;
      }
      formatAdditionalProperties(data);
    } else if (
      key.startsWith('newKey') &&
      data === ('New Value' as unknown as T[keyof T])
    ) {
      delete formData[key];
    }
  }

  return formData;
}

export function formatFormDataForSubmit<T>(formData: T): T {
  formData = cloneDeep(formData);
  formData = escapeBackwardSlashChar(formData);
  formData = formatAdditionalProperties(formData);
  formData = formatConnectionFields(formData, 'connectionArguments');

  return formData;
}

function formatConnectionFieldsForRender<T extends object>(
  formData: T,
  field: string
): T {
  if (formData && formData[field as keyof T]) {
    // Since connection options support value of type string or object
    // convert object into string
    const options = formData[field as keyof T];

    for (const key in options) {
      const value = options[key];
      if (typeof value === 'object') {
        formData[field as keyof T][key] = JSON.stringify(
          value
        ) as unknown as T[keyof T][Extract<keyof T[keyof T], string>];
      }
    }
  }

  return formData;
}

export function formatFormDataForRender<T extends object>(formData: T): T {
  formData = cloneDeep(formData);
  formData = formatConnectionFieldsForRender(formData, 'connectionArguments');

  return formData;
}

/**
 * Puts back, as `undefined`, each field the user cleared that RJSF 6 left out of
 * the submitted data. RJSF 5 kept a cleared field as an `undefined` key, and
 * callers that spread the stored entity under the submitted data rely on that
 * key to replace the stored value. Without it a cleared secret keeps its stored
 * value. `state` is the form data the form last reported on change.
 *
 * Fields are restored through nested objects, not inside arrays: an array is
 * submitted whole and replaces the stored one, so a field cleared in one of its
 * items is already absent from what is saved.
 */
export const restoreClearedFields = <T>(submitted: T, state: unknown): T => {
  if (!isPlainObject(state)) {
    return submitted;
  }
  const result: Record<string, unknown> = isPlainObject(submitted)
    ? { ...(submitted as Record<string, unknown>) }
    : {};

  const restoreField = (key: string, value: unknown) => {
    if (value === undefined && !(key in result)) {
      result[key] = undefined;
    } else if (isPlainObject(value) && isPlainObject(result[key])) {
      result[key] = restoreClearedFields(result[key], value);
    } else if (isPlainObject(value) && result[key] === undefined) {
      // RJSF also drops an object that the clear left empty.
      const restored = restoreClearedFields({}, value);
      if (!isEmpty(restored)) {
        result[key] = restored;
      }
    }
  };

  Object.entries(state as object).forEach(([key, value]) =>
    restoreField(key, value)
  );

  return result as T;
};

const declaresTypeValue = (option: unknown): boolean => {
  const type = (option as { properties?: { type?: Record<string, unknown> } })
    ?.properties?.type;

  return (
    type?.const !== undefined ||
    (Array.isArray(type?.enum) && type.enum.length === 1)
  );
};

/**
 * Marks `type` as the discriminator of each `oneOf` whose options name
 * themselves by a single `type` value, as connection options do
 * (`"type": { "enum": ["Mysql"] }`). RJSF 6 otherwise picks an option by which
 * relaxed option the data validates against, and a loose option such as the
 * Superset API connection can win over the one the user picked. `omitExtraData`
 * then strips the picked option's fields. Ajv ignores the keyword
 * (`discriminator: false`), so validation does not change.
 */
export const withTypeDiscriminators = <T>(schema: T): T => {
  if (Array.isArray(schema)) {
    return schema.map(withTypeDiscriminators) as T;
  }
  if (!isPlainObject(schema)) {
    return schema;
  }
  const result = Object.fromEntries(
    Object.entries(schema as Record<string, unknown>).map(([key, value]) => [
      key,
      withTypeDiscriminators(value),
    ])
  );
  const options = result.oneOf;
  const isTypeDiscriminated =
    Array.isArray(options) &&
    options.filter(declaresTypeValue).length > 1 &&
    result.discriminator === undefined;

  return (
    isTypeDiscriminated
      ? { ...result, discriminator: { propertyName: 'type' } }
      : result
  ) as T;
};

export const hasHiddenClassName = (className?: unknown): boolean =>
  typeof className === 'string' &&
  /(^|\s)(tw:hidden|hidden)(\s|$)/.test(className);

export const hasHiddenContent = (node: ReactNode): boolean => {
  if (!isValidElement(node)) {
    return false;
  }

  const props = node.props as {
    children?: ReactNode;
    className?: unknown;
    hidden?: boolean;
    style?: {
      display?: string;
      visibility?: string;
    };
  };

  if (
    props.hidden ||
    hasHiddenClassName(props.className) ||
    props.style?.display === 'none' ||
    props.style?.visibility === 'hidden'
  ) {
    return true;
  }

  const children = Children.toArray(props.children);

  return children.length > 0 && children.every(hasHiddenContent);
};

export const isVisibleProperty = (
  property: ObjectFieldTemplatePropertyType
): boolean => !property.hidden && !hasHiddenContent(property.content);

export const hasVisibleProperties = (
  properties: ObjectFieldTemplatePropertyType[]
): boolean => properties.some(isVisibleProperty);
