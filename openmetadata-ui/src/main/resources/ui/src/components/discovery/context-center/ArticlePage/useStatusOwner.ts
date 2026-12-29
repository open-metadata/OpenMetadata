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
import { EntityType } from '../../../../enums/entity.enum';
import { getEntityLifecycleStages } from '../../../../rest/metadataTypeAPI';

const TYPE = EntityType.KNOWLEDGE_PAGE;

/**
 * Whether people set the status of articles themselves. An active workflow for articles sets it
 * instead, and the server then refuses anyone else.
 */
export const useIsStatusSetByPeople = (isAsked: boolean): boolean => {
  const { data } = useQuery({
    queryKey: ['entityLifecycleStages', TYPE],
    queryFn: () => getEntityLifecycleStages([TYPE]),
    enabled: isAsked,
  });
  const lifecycle = data?.entityTypes.find(
    ({ entityType }) => entityType === TYPE
  );

  return lifecycle?.stageWorkflows.length === 0;
};
