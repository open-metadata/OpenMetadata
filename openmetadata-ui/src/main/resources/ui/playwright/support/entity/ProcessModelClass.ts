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
import { APIRequestContext, Page } from '@playwright/test';
import { createOrFetch, deleteFixtureEntity } from '../../utils/apiResponse';
import { uuid } from '../../utils/common';
import { visitEntityPageByFqn } from '../../utils/entity';
import { EntityTypeEndpoint, ResponseDataType } from './Entity.interface';
import { EntityClass } from './EntityClass';

export class ProcessModelClass extends EntityClass {
  entity: { name: string; displayName: string; description: string };

  entityResponseData: ResponseDataType = {} as ResponseDataType;

  constructor() {
    super(EntityTypeEndpoint.PROCESS_MODEL);

    const name = `playwright-process-${uuid()}`;
    this.entity = {
      name,
      displayName: name,
      description: `Order handling ${name}`,
    };
    this.type = 'ProcessModel';
  }

  async create(apiContext: APIRequestContext) {
    this.entityResponseData = await createOrFetch(apiContext, {
      label: 'ProcessModelClass.create',
      createPath: '/api/v1/processModels',
      fqnSegments: [this.entity.name],
      data: this.entity,
    });

    return { entity: this.entityResponseData };
  }

  get() {
    return { entity: this.entityResponseData };
  }

  async visitEntityPage(page: Page) {
    await visitEntityPageByFqn({
      page,
      endpoint: this.endpoint,
      fqn: this.entityResponseData?.fullyQualifiedName ?? this.entity.name,
    });
  }

  async delete(apiContext: APIRequestContext) {
    const entityResponse = await deleteFixtureEntity(
      apiContext,
      `/api/v1/processModels/${this.entityResponseData?.['id']}?hardDelete=true`
    );

    return { entity: entityResponse.body };
  }
}
