/*
 *  Copyright 2024 Collate.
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
import { APIRequestContext } from '@playwright/test';
import { deleteFixtureEntity, settleAll } from './apiResponse';

export const deleteKpiRequest = async (
  apiRequest: APIRequestContext,
  kpiIds: string[]
) => {
  await settleAll(
    kpiIds.map((id) =>
      deleteFixtureEntity(
        apiRequest,
        `/api/v1/kpi/${id}?hardDelete=true&recursive=false`
      )
    )
  );
};
