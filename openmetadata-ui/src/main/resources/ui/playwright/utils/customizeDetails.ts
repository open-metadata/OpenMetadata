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
import { Page } from '@playwright/test';
import {
  ECustomizedDataAssets,
  ECustomizedGovernance,
} from '../constant/customizeDetail';
import { DataProduct } from '../support/domain/DataProduct';
import { Domain } from '../support/domain/Domain';
import { ApiCollectionClass } from '../support/entity/ApiCollectionClass';
import { ApiEndpointClass } from '../support/entity/ApiEndpointClass';
import { ContainerClass } from '../support/entity/ContainerClass';
import { DashboardClass } from '../support/entity/DashboardClass';
import { DashboardDataModelClass } from '../support/entity/DashboardDataModelClass';
import { DatabaseClass } from '../support/entity/DatabaseClass';
import { DatabaseSchemaClass } from '../support/entity/DatabaseSchemaClass';
import { MlModelClass } from '../support/entity/MlModelClass';
import { PipelineClass } from '../support/entity/PipelineClass';
import { SearchIndexClass } from '../support/entity/SearchIndexClass';
import { StoredProcedureClass } from '../support/entity/StoredProcedureClass';
import { TableClass } from '../support/entity/TableClass';
import { TopicClass } from '../support/entity/TopicClass';
import { Glossary } from '../support/glossary/Glossary';
import { GlossaryTerm } from '../support/glossary/GlossaryTerm';
import { clickUntilVisible } from './waitHelpers';

export const getCustomizeDetailsEntity = (
  type: ECustomizedDataAssets | ECustomizedGovernance
) => {
  switch (type) {
    case ECustomizedDataAssets.TABLE:
      return new TableClass();
    case ECustomizedDataAssets.TOPIC:
      return new TopicClass();
    case ECustomizedDataAssets.DASHBOARD:
      return new DashboardClass();
    case ECustomizedDataAssets.ML_MODEL:
      return new MlModelClass();
    case ECustomizedDataAssets.PIPELINE:
      return new PipelineClass();
    case ECustomizedDataAssets.DASHBOARD_DATA_MODEL:
      return new DashboardDataModelClass();
    case ECustomizedDataAssets.API_COLLECTION:
      return new ApiCollectionClass();
    case ECustomizedDataAssets.SEARCH_INDEX:
      return new SearchIndexClass();
    case ECustomizedDataAssets.CONTAINER:
      return new ContainerClass();
    case ECustomizedDataAssets.DATABASE:
      return new DatabaseClass();
    case ECustomizedDataAssets.DATABASE_SCHEMA:
      return new DatabaseSchemaClass();
    case ECustomizedDataAssets.STORED_PROCEDURE:
      return new StoredProcedureClass();
    case ECustomizedDataAssets.API_ENDPOINT:
      return new ApiEndpointClass();
    case ECustomizedGovernance.DOMAIN:
      return new Domain();
    case ECustomizedGovernance.DATA_PRODUCT:
      return new DataProduct();
    case ECustomizedGovernance.GLOSSARY:
      return new Glossary();
    case ECustomizedGovernance.GLOSSARY_TERM:
      return new GlossaryTerm();
    default:
      throw new Error(`Invalid entity type: ${type}`);
  }
};

export const openPlaceholderWidgetPicker = async (page: Page) => {
  await page.getByRole('dialog').waitFor({ state: 'hidden' });

  // The new tab's grid is still re-laying out, so pointerdown can focus the
  // button while pointerup lands elsewhere and no click fires. Opening the
  // modal is idempotent, so retry until it shows.
  await clickUntilVisible(
    page
      .getByTestId('ExtraWidget.EmptyWidgetPlaceholder')
      .getByTestId('add-widget-button'),
    page.getByTestId('widget-info-tabs')
  );
};
