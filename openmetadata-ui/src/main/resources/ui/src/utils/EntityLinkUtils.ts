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

import { AI_REGISTRY_ASSETS } from '../constants/aiRegistry.constants';
import { EntityTabs, EntityType } from '../enums/entity.enum';
import { ServiceCategory } from '../enums/service.enum';
import {
  AlertType,
  type EventSubscription,
} from '../generated/events/eventSubscription';
import type { SearchSourceAlias } from '../interface/search.interface';
import contextCenterClassBase from './ContextCenterClassBase';
import { getKnowledgePagePath } from './KnowledgePagePureUtils';
import { getOwnHandler } from './RecordUtils';
import {
  getApplicationDetailsPath,
  getBotsPath,
  getClassificationTagPath,
  getDataProductDetailsPath,
  getDomainDetailsPath,
  getEntityDetailsPath,
  getGlossaryTermDetailsPath,
  getKpiPath,
  getNotificationAlertDetailsPath,
  getObservabilityAlertDetailsPath,
  getPersonaDetailsPath,
  getPolicyWithFqnPath,
  getRoleWithFqnPath,
  getServiceDetailsPath,
  getTagsDetailsPath,
  getTeamsWithFqnPath,
  getTestCaseDetailPagePath,
} from './RouterUtils';
import { getSettingsLink } from './SettingsModalLinkUtils';

const DIRECT_DETAILS_PATH_ENTITY_TYPES: ReadonlySet<EntityType> = new Set([
  ...AI_REGISTRY_ASSETS.map(({ entityType }) => entityType),
  EntityType.TABLE,
  EntityType.TOPIC,
  EntityType.DASHBOARD,
  EntityType.CHART,
  EntityType.PIPELINE,
  EntityType.MLMODEL,
  EntityType.CONTAINER,
  EntityType.DATABASE,
  EntityType.DATABASE_SCHEMA,
  EntityType.DASHBOARD_DATA_MODEL,
  EntityType.STORED_PROCEDURE,
  EntityType.SEARCH_INDEX,
  EntityType.API_COLLECTION,
  EntityType.API_ENDPOINT,
  EntityType.DIRECTORY,
  EntityType.FILE,
  EntityType.SPREADSHEET,
  EntityType.WORKSHEET,
  EntityType.METRIC,
]);

const SERVICE_CATEGORY_BY_ENTITY_TYPE: Partial<
  Record<EntityType, ServiceCategory>
> = {
  [EntityType.DATABASE_SERVICE]: ServiceCategory.DATABASE_SERVICES,
  [EntityType.MESSAGING_SERVICE]: ServiceCategory.MESSAGING_SERVICES,
  [EntityType.DASHBOARD_SERVICE]: ServiceCategory.DASHBOARD_SERVICES,
  [EntityType.PIPELINE_SERVICE]: ServiceCategory.PIPELINE_SERVICES,
  [EntityType.MLMODEL_SERVICE]: ServiceCategory.ML_MODEL_SERVICES,
  [EntityType.STORAGE_SERVICE]: ServiceCategory.STORAGE_SERVICES,
  [EntityType.SEARCH_SERVICE]: ServiceCategory.SEARCH_SERVICES,
  [EntityType.METADATA_SERVICE]: ServiceCategory.METADATA_SERVICES,
  [EntityType.API_SERVICE]: ServiceCategory.API_SERVICES,
  [EntityType.DRIVE_SERVICE]: ServiceCategory.DRIVE_SERVICES,
};

const getEventSubscriptionLink = (
  fullyQualifiedName: string,
  entity?: SearchSourceAlias
) =>
  (entity as EventSubscription)?.alertType === AlertType.Observability
    ? getObservabilityAlertDetailsPath(fullyQualifiedName)
    : getSettingsLink(getNotificationAlertDetailsPath(fullyQualifiedName));

const SIMPLE_ENTITY_LINK_BUILDERS: Partial<
  Record<EntityType, (fullyQualifiedName: string) => string>
> = {
  [EntityType.DATA_PRODUCT]: getDataProductDetailsPath,
  [EntityType.GLOSSARY]: getGlossaryTermDetailsPath,
  [EntityType.GLOSSARY_TERM]: getGlossaryTermDetailsPath,
  [EntityType.TAG]: getClassificationTagPath,
  [EntityType.CLASSIFICATION]: getTagsDetailsPath,
  [EntityType.BOT]: (fqn) => getSettingsLink(getBotsPath(fqn)),
  [EntityType.TEAM]: (fqn) => getSettingsLink(getTeamsWithFqnPath(fqn)),
  [EntityType.APPLICATION]: (fqn) =>
    getSettingsLink(getApplicationDetailsPath(fqn)),
  [EntityType.TEST_CASE]: getTestCaseDetailPagePath,
  [EntityType.TEST_SUITE]: (fullyQualifiedName: string) =>
    getEntityDetailsPath(
      EntityType.TABLE,
      fullyQualifiedName,
      EntityTabs.PROFILER
    ),
  [EntityType.DOMAIN]: getDomainDetailsPath,
  [EntityType.ROLE]: (fqn) => getSettingsLink(getRoleWithFqnPath(fqn)),
  [EntityType.POLICY]: (fqn) => getSettingsLink(getPolicyWithFqnPath(fqn)),
  [EntityType.PERSONA]: (fqn) => getSettingsLink(getPersonaDetailsPath(fqn)),
  [EntityType.KPI]: getKpiPath,
  [EntityType.KNOWLEDGE_PAGE]: getKnowledgePagePath,
};

export const getEntityLinkFromType = (
  fullyQualifiedName: string,
  entityType: EntityType,
  entity?: SearchSourceAlias
) => {
  if (DIRECT_DETAILS_PATH_ENTITY_TYPES.has(entityType)) {
    return getEntityDetailsPath(entityType, fullyQualifiedName);
  }

  const serviceCategory = SERVICE_CATEGORY_BY_ENTITY_TYPE[entityType];
  if (serviceCategory) {
    return getServiceDetailsPath(fullyQualifiedName, serviceCategory);
  }

  if (entityType === EntityType.EVENT_SUBSCRIPTION) {
    return getEventSubscriptionLink(fullyQualifiedName, entity);
  }

  if (entityType === EntityType.CONTEXT_FILE) {
    return entity?.id
      ? contextCenterClassBase.getDocumentPath(entity.id)
      : contextCenterClassBase.getDocumentsListPath();
  }

  const simpleBuilder = getOwnHandler(SIMPLE_ENTITY_LINK_BUILDERS, entityType);

  return simpleBuilder ? simpleBuilder(fullyQualifiedName) : '';
};
