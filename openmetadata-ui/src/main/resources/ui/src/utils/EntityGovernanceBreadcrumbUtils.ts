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

import { startCase } from 'lodash';
import type { TitleLink } from '../components/common/TitleBreadcrumb/TitleBreadcrumb.interface';
import type { SourceType } from '../components/SearchedData/SearchedData.interface';
import { ROUTES } from '../constants/constants';
import {
  GlobalSettingOptions,
  GlobalSettingsMenuCategory,
} from '../constants/GlobalSettings.constants';
import { EntityType } from '../enums/entity.enum';
import type { Kpi } from '../generated/dataInsight/kpi/kpi';
import type { GlossaryTerm } from '../generated/entity/data/glossaryTerm';
import type { DataProduct } from '../generated/entity/domains/dataProduct';
import type { Team } from '../generated/entity/teams/team';
import {
  AlertType,
  type EventSubscription,
} from '../generated/events/eventSubscription';
import type { TestCase, TestSuite } from '../generated/tests/testCase';
import { DataInsightTabs } from '../interface/data-insight.interface';
import type { SearchSourceAlias } from '../interface/search.interface';
import { DataQualityPageTabs } from '../pages/DataQuality/DataQualityPage.interface';
import { getDataInsightPathWithFqn } from './DataInsightPureUtils';
import { getEntityLinkFromType } from './EntityLinkUtils';
import { getEntityName } from './EntityNameUtils';
import Fqn from './Fqn';
import i18n from './i18next/LocalUtil';
import {
  getApplicationDetailsPath,
  getBotsPagePath,
  getBotsPath,
  getClassificationTagPath,
  getDataQualityPagePath,
  getDomainPath,
  getGlossaryPath,
  getKpiPath,
  getPersonaDetailsPath,
  getPolicyWithFqnPath,
  getRoleWithFqnPath,
  getSettingPath,
  getTagsDetailsPath,
  getTeamsWithFqnPath,
} from './RouterUtils';
import { getSettingsLink } from './SettingsModalLinkUtils';

export const getBreadcrumbForGlossaryOrTerm = (entity: GlossaryTerm) => {
  const glossary = entity.glossary;
  if (!glossary) {
    return [];
  }
  const fqnList = entity.fullyQualifiedName
    ? Fqn.split(entity.fullyQualifiedName)
    : [];
  const tree = fqnList.slice(1, fqnList.length);

  return [
    {
      name: glossary.fullyQualifiedName,
      url: getGlossaryPath(glossary.fullyQualifiedName),
      iconType: EntityType.GLOSSARY,
    },
    ...tree.map((fqn, index, source) => ({
      name: fqn,
      url: getGlossaryPath(
        `${glossary.fullyQualifiedName}.${source.slice(0, index + 1).join('.')}`
      ),
      iconType: EntityType.GLOSSARY,
    })),
  ];
};

export const getBreadcrumbForTestCase = (entity: TestCase): TitleLink[] => [
  {
    name: i18n.t('label.data-quality'),
    url: `${ROUTES.DATA_QUALITY}/${DataQualityPageTabs.TEST_CASES}`,
  },
  {
    name: entity.name,
    url: getEntityLinkFromType(
      entity.fullyQualifiedName ?? '',
      (entity as SourceType)?.entityType as EntityType
    ),
    options: {
      state: {
        breadcrumbData: [
          {
            name: i18n.t('label.data-quality'),
            url: `${ROUTES.DATA_QUALITY}/${DataQualityPageTabs.TEST_CASES}`,
          },
        ],
      },
    },
    iconType: EntityType.TEST_CASE,
  },
];

export const getBreadcrumbForTestSuite = (entity: TestSuite) => {
  const { t } = i18n;

  return entity.basic
    ? [
        {
          name: getEntityName(entity.basicEntityReference),
          url: getEntityLinkFromType(
            entity.basicEntityReference?.fullyQualifiedName ?? '',
            EntityType.TABLE
          ),
          iconType: EntityType.TABLE,
        },
        {
          name: t('label.test-suite'),
          url: '',
        },
      ]
    : [
        {
          name: t('label.test-suite-plural'),
          url: getDataQualityPagePath(DataQualityPageTabs.TEST_SUITES),
        },
        {
          name: getEntityName(entity),
          url: '',
        },
      ];
};

export const getBreadCrumbForKpi = (entity: Kpi) => [
  {
    name: i18n.t('label.kpi-uppercase'),
    url: getDataInsightPathWithFqn(DataInsightTabs.KPIS),
  },
  {
    name: getEntityName(entity),
    url: getKpiPath(entity.name),
    iconType: EntityType.KPI,
  },
];

export const getBreadcrumbForDomain = () => [
  {
    name: i18n.t('label.domain-plural'),
    url: getDomainPath(),
    iconType: EntityType.DOMAIN,
  },
];

export const getBreadcrumbForDataProduct = (entity: DataProduct) => {
  if (!entity.domains?.length) {
    return [];
  }

  return [
    {
      name: getEntityName(entity.domains[0]),
      url: getDomainPath(entity.domains[0].fullyQualifiedName),
      iconType: EntityType.DOMAIN,
    },
  ];
};

export const getBreadcrumbForEventSubscription = (
  entity: EventSubscription,
  entityFqn: string,
  entitySourceType: SearchSourceAlias
) => [
  {
    name: startCase(EntityType.ALERT),
    url:
      entity.alertType === AlertType.Observability
        ? ROUTES.OBSERVABILITY_ALERTS
        : getSettingsLink(ROUTES.NOTIFICATION_ALERT_LIST),
  },
  {
    name: entity.name,
    url: getEntityLinkFromType(
      entityFqn,
      (entitySourceType as SourceType).entityType as EntityType,
      entitySourceType
    ),
    iconType: (entitySourceType as SourceType).entityType as EntityType,
  },
];

export const getBreadcrumbForBot = (entityName: string, fqn: string) => [
  {
    name: startCase(EntityType.BOT),
    url: getSettingsLink(getBotsPagePath()),
  },
  {
    name: entityName,
    url: getSettingsLink(getBotsPath(fqn)),
    iconType: EntityType.BOT,
  },
];

export const getBreadcrumbForTeam = (entity: Team) => [
  {
    name: getEntityName(entity.parents?.[0]),
    url: getSettingsLink(
      getTeamsWithFqnPath(entity.parents?.[0]?.fullyQualifiedName ?? '')
    ),
    iconType: EntityType.TEAM,
  },
  {
    name: getEntityName(entity),
    url: getSettingsLink(getTeamsWithFqnPath(entity.fullyQualifiedName ?? '')),
    iconType: EntityType.TEAM,
  },
];

export const getBreadcrumbForApplication = (
  entityName: string,
  fqn: string
) => [
  {
    name: i18n.t('label.application-plural'),
    url: getSettingsLink(
      getSettingPath(GlobalSettingsMenuCategory.APPLICATIONS)
    ),
  },
  {
    name: entityName,
    url: getSettingsLink(getApplicationDetailsPath(fqn)),
    iconType: EntityType.APPLICATION,
  },
];

export const getBreadcrumbForPersona = (entityName: string, fqn: string) => [
  {
    name: i18n.t('label.persona-plural'),
    url: getSettingsLink(
      getSettingPath(
        GlobalSettingsMenuCategory.MEMBERS,
        GlobalSettingOptions.PERSONA
      )
    ),
  },
  {
    name: entityName,
    url: getSettingsLink(getPersonaDetailsPath(fqn)),
    iconType: EntityType.PERSONA,
  },
];

export const getBreadcrumbForRole = (entityName: string, fqn: string) => [
  {
    name: i18n.t('label.role-plural'),
    url: getSettingsLink(
      getSettingPath(
        GlobalSettingsMenuCategory.ACCESS,
        GlobalSettingOptions.ROLES
      )
    ),
  },
  {
    name: entityName,
    url: getSettingsLink(getRoleWithFqnPath(fqn)),
    iconType: EntityType.ROLE,
  },
];

export const getBreadcrumbForPolicy = (entityName: string, fqn: string) => [
  {
    name: i18n.t('label.policy-plural'),
    url: getSettingsLink(
      getSettingPath(
        GlobalSettingsMenuCategory.ACCESS,
        GlobalSettingOptions.POLICIES
      )
    ),
  },
  {
    name: entityName,
    url: getSettingsLink(getPolicyWithFqnPath(fqn)),
    iconType: EntityType.POLICY,
  },
];

export const getBreadcrumbForTag = (
  classificationName: string,
  classificationFqn: string,
  entityName: string,
  entityFqn: string
) => [
  {
    name: classificationName,
    url: getTagsDetailsPath(classificationFqn),
    iconType: EntityType.CLASSIFICATION,
  },
  {
    name: entityName,
    url: getClassificationTagPath(entityFqn),
    iconType: EntityType.TAG,
  },
];

export const getBreadcrumbForClassification = (entityName: string) => [
  {
    name: entityName,
    url: '',
    iconType: EntityType.CLASSIFICATION,
  },
];

export const getBreadcrumbForMetric = (
  entityName: string,
  includeCurrent = false
) => {
  const items: TitleLink[] = [
    {
      name: i18n.t('label.metric-plural'),
      url: ROUTES.METRICS,
    },
  ];

  if (includeCurrent) {
    items.push({
      name: entityName,
      url: '',
      iconType: EntityType.METRIC,
    });
  }

  return items;
};

export const getBreadcrumbForBusinessProcess = (
  entityName: string,
  includeCurrent = false
): TitleLink[] => [
  {
    name: i18n.t('label.business-process-plural'),
    url: ROUTES.BUSINESS_PROCESSES,
  },
  ...(includeCurrent
    ? [{ name: entityName, url: '', iconType: EntityType.BUSINESS_PROCESS }]
    : []),
];

export const getBreadcrumbForKnowledgePage = (
  entityName: string,
  includeCurrent: boolean
) => [
  {
    name: i18n.t('label.context-center'),
    url: ROUTES.CONTEXT_CENTER_ARTICLES,
  },
  {
    name: entityName,
    url: '',
    activeTitle: Boolean(includeCurrent),
    iconType: EntityType.KNOWLEDGE_PAGE,
  },
];
