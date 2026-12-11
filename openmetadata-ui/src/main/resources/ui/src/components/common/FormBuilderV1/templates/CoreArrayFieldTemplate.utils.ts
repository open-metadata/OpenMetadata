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

import { Registry, RJSFSchema } from '@rjsf/utils';
import { isArray, isObject } from 'lodash';

/** The schema of an array's items once any $ref is resolved, or undefined for a tuple or no items. */
export const getArrayItemSchema = (
  schema: RJSFSchema,
  registry: Registry
): RJSFSchema | undefined => {
  if (!isObject(schema.items) || isArray(schema.items)) {
    return undefined;
  }

  const items = schema.items as RJSFSchema;

  return items.$ref ? registry.schemaUtils.retrieveSchema(items) : items;
};

/** Whether each item of the array is an object, such as one mapping rule, rather than a value. */
export const hasObjectItems = (
  schema: RJSFSchema,
  registry: Registry
): boolean => {
  const items = getArrayItemSchema(schema, registry);

  return Boolean(
    items && (items.type === 'object' || isObject(items.properties))
  );
};
