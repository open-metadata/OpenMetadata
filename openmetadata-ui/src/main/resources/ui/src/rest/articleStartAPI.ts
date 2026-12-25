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

import { ArticleDraft } from '../generated/api/data/articleDraft';
import { DescribeArticle } from '../generated/api/data/describeArticle';
import { ImportedArticle } from '../generated/api/data/importedArticle';
import APIClient from './axiosClient';

const BASE_URL = '/articleStarts';

/** Asks an agent for a first draft; it draws on what the person may see in the catalog. */
export const draftArticle = async (data: DescribeArticle) => {
  const response = await APIClient.post<ArticleDraft>(
    `${BASE_URL}/agentDraft`,
    data
  );

  return response.data;
};

export const readWordDocument = async (file: File) => {
  const form = new FormData();
  form.append('file', file);
  const response = await APIClient.post<ImportedArticle>(
    `${BASE_URL}/wordDocument`,
    form,
    { headers: { 'Content-Type': 'multipart/form-data' } }
  );

  return response.data;
};
