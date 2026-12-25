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
import { useQuery } from '@tanstack/react-query';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { getPageTreeLevel } from '../../../../rest/knowledgeCenterAPI';
import { CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';

/** The articles right under this one that the reader may open; unset until they are known. */
export const useSubArticles = ({ fullyQualifiedName }: KnowledgePage) =>
  useQuery({
    queryKey: [
      ...CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY,
      'under',
      fullyQualifiedName,
    ],
    queryFn: () => getPageTreeLevel({ parent: fullyQualifiedName }),
  }).data?.data;
