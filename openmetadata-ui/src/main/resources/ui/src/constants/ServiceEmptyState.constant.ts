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

import {
  ApiService,
  DashboardService,
  DatabaseService,
  DriveService,
  MessagingService,
  MetadataService,
  MlModelService,
  Pipeline,
  SearchService,
  SecurityService,
  StorageService,
} from '@openmetadata/ui-core-components/icons';
import { ComponentProps, ComponentType } from 'react';
import { ServiceCategory } from '../enums/service.enum';

export interface ServiceEmptyStateConfig {
  icon: ComponentType<ComponentProps<'svg'>>;
  titleKey: string;
  descriptionKey: string;
}

/**
 * Brand color for the placeholder icons, matching the design.
 *
 * Applied by the consumer when it renders the icon element
 * (`<Icon className={SERVICE_EMPTY_STATE_ICON_CLASS} />`) rather than stored per-config: a bare
 * component reference — which is what this `.ts` module holds, so it stays free of JSX — has
 * nowhere to carry a className, and `EmptyPlaceholder` merges the class off the rendered element.
 */
export const SERVICE_EMPTY_STATE_ICON_CLASS = 'tw:text-fg-brand-primary';

/**
 * First-run placeholder shown on a service listing that has no services yet — one entry per
 * category so an empty list explains what that category is for instead of reading as a dead end.
 *
 * The icons are also the per-category icons of the connections rail (`ConnectionsSecondaryNav`),
 * so a category shows the same icon in the rail and in its empty state.
 */
export const SERVICE_EMPTY_STATE: Record<
  ServiceCategory,
  ServiceEmptyStateConfig
> = {
  [ServiceCategory.API_SERVICES]: {
    icon: ApiService,
    titleKey: 'message.empty-api-services-title',
    descriptionKey: 'message.empty-api-services-description',
  },
  [ServiceCategory.DASHBOARD_SERVICES]: {
    icon: DashboardService,
    titleKey: 'message.empty-dashboard-services-title',
    descriptionKey: 'message.empty-dashboard-services-description',
  },
  [ServiceCategory.DATABASE_SERVICES]: {
    icon: DatabaseService,
    titleKey: 'message.empty-database-services-title',
    descriptionKey: 'message.empty-database-services-description',
  },
  [ServiceCategory.DRIVE_SERVICES]: {
    icon: DriveService,
    titleKey: 'message.empty-drive-services-title',
    descriptionKey: 'message.empty-drive-services-description',
  },
  [ServiceCategory.MESSAGING_SERVICES]: {
    icon: MessagingService,
    titleKey: 'message.empty-messaging-services-title',
    descriptionKey: 'message.empty-messaging-services-description',
  },
  [ServiceCategory.METADATA_SERVICES]: {
    icon: MetadataService,
    titleKey: 'message.empty-metadata-services-title',
    descriptionKey: 'message.empty-metadata-services-description',
  },
  [ServiceCategory.ML_MODEL_SERVICES]: {
    icon: MlModelService,
    titleKey: 'message.empty-ml-model-services-title',
    descriptionKey: 'message.empty-ml-model-services-description',
  },
  [ServiceCategory.PIPELINE_SERVICES]: {
    icon: Pipeline,
    titleKey: 'message.empty-pipeline-services-title',
    descriptionKey: 'message.empty-pipeline-services-description',
  },
  [ServiceCategory.SEARCH_SERVICES]: {
    icon: SearchService,
    titleKey: 'message.empty-search-services-title',
    descriptionKey: 'message.empty-search-services-description',
  },
  [ServiceCategory.SECURITY_SERVICES]: {
    icon: SecurityService,
    titleKey: 'message.empty-security-services-title',
    descriptionKey: 'message.empty-security-services-description',
  },
  [ServiceCategory.STORAGE_SERVICES]: {
    icon: StorageService,
    titleKey: 'message.empty-storage-services-title',
    descriptionKey: 'message.empty-storage-services-description',
  },
};

export const getServiceEmptyStateConfig = (
  serviceCategory: string
): ServiceEmptyStateConfig =>
  SERVICE_EMPTY_STATE[serviceCategory as ServiceCategory] ??
  SERVICE_EMPTY_STATE[ServiceCategory.DATABASE_SERVICES];
