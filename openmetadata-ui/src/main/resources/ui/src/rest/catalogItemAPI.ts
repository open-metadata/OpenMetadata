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

import { EntityReference } from '../generated/type/entityReference';
import { Include } from '../generated/type/include';
import { getEncodedFqn } from '../utils/StringUtils';
import APIClient from './axiosClient';

/** Reads one item, deleted or not, so an article can say what became of what it shows. */
export const getCatalogItem = async <Item>(
  path: string,
  id: string,
  fields: string
) => {
  const response = await APIClient.get<Item>(`/${path}/${id}`, {
    params: { fields, include: Include.All },
  });

  return response.data;
};

/** The id behind a full name, for a name someone typed. */
export const getCatalogItemId = async (path: string, fqn: string) => {
  const response = await APIClient.get<EntityReference>(
    `/${path}/name/${getEncodedFqn(fqn)}`
  );

  return response.data.id;
};
