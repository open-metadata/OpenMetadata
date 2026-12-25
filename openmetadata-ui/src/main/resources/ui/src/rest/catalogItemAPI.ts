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

import { GlossaryTerm } from '../generated/entity/data/glossaryTerm';
import { Metric } from '../generated/entity/data/metric';
import { Table } from '../generated/entity/data/table';
import { EntityReference } from '../generated/type/entityReference';
import { Include } from '../generated/type/include';
import { getEncodedFqn } from '../utils/StringUtils';
import APIClient from './axiosClient';

/** Reads one item, deleted or not, so an article can say what became of what it shows. */
const getById = async <Item>(path: string, id: string, fields?: string) => {
  const response = await APIClient.get<Item>(`/${path}/${id}`, {
    params: { fields, include: Include.All },
  });

  return response.data;
};

export const getCatalogTable = (id: string) =>
  getById<Table>('tables', id, 'owners,tags,testSuite');

export const getCatalogMetric = (id: string) =>
  getById<Metric>('metrics', id, 'owners,tags');

export const getCatalogTerm = (id: string) =>
  getById<GlossaryTerm>('glossaryTerms', id);

const PATHS = { table: 'tables', metric: 'metrics', term: 'glossaryTerms' };

/** The id behind a full name, for a name someone typed. */
export const getCatalogItemId = async (
  type: keyof typeof PATHS,
  fqn: string
) => {
  const response = await APIClient.get<EntityReference>(
    `/${PATHS[type]}/name/${getEncodedFqn(fqn)}`
  );

  return response.data.id;
};
