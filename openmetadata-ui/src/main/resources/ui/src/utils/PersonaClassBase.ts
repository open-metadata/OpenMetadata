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
  AssetsOwned,
  Building01,
  Building02,
  GridView,
  Home02,
  Menu03,
  Stars01,
} from '@openmetadata/ui-core-components/icons';
import { map, startCase } from 'lodash';
import type { PersonaPreviewPage } from '../components/platform/persona/PersonaCustomizeApp/PersonaCustomizeApp.types';
import {
  ENTITY_ICON_MAPPER,
  getEntitySettingIcon,
} from '../constants/Assets.constants';
import { PERSONA_PREVIEW_PAGES } from '../constants/platform/personaPreviewPages.constants';
import { EntityType } from '../enums/entity.enum';
import { PageType } from '../generated/system/ui/uiCustomization';
import { SettingMenuItem } from './GlobalSettingsUtils';
import i18n from './i18next/LocalUtil';

export type CustomizeIconKeys =
  | PageType
  | 'govern'
  | 'dataAssets'
  | 'navigation'
  | 'askCollateSidebar'
  | 'app-layout';

const PAGE_ENTITY_TYPES: Record<PageType, string> = {
  [PageType.APICollection]: EntityType.API_COLLECTION,
  [PageType.APIEndpoint]: EntityType.API_ENDPOINT,
  [PageType.Chart]: EntityType.CHART,
  [PageType.Classification]: EntityType.CLASSIFICATION,
  [PageType.Container]: EntityType.CONTAINER,
  [PageType.Dashboard]: EntityType.DASHBOARD,
  [PageType.DashboardDataModel]: EntityType.DASHBOARD_DATA_MODEL,
  [PageType.DataMarketplace]: 'marketplace',
  [PageType.DataProduct]: EntityType.DATA_PRODUCT,
  [PageType.Database]: EntityType.DATABASE,
  [PageType.DatabaseSchema]: EntityType.DATABASE_SCHEMA,
  [PageType.Directory]: EntityType.DIRECTORY,
  [PageType.Domain]: EntityType.DOMAIN,
  [PageType.File]: EntityType.FILE,
  [PageType.Glossary]: EntityType.GLOSSARY,
  [PageType.GlossaryTerm]: EntityType.GLOSSARY_TERM,
  [PageType.LandingPage]: 'default',
  [PageType.Metric]: EntityType.METRIC,
  [PageType.MlModel]: EntityType.MLMODEL,
  [PageType.Pipeline]: EntityType.PIPELINE,
  [PageType.SearchIndex]: EntityType.SEARCH_INDEX,
  [PageType.Spreadsheet]: EntityType.SPREADSHEET,
  [PageType.StoredProcedure]: EntityType.STORED_PROCEDURE,
  [PageType.Table]: EntityType.TABLE,
  [PageType.Tag]: EntityType.TAG,
  [PageType.Topic]: EntityType.TOPIC,
  [PageType.Worksheet]: EntityType.WORKSHEET,
};

// Same glyphs as the settings modal's persona customize grid (personaCategoryIcons.ts).
const ENTITY_ICONS: Record<CustomizeIconKeys, SvgComponent> = {
  ...(Object.fromEntries(
    Object.entries(PAGE_ENTITY_TYPES).map(([pageType, entityType]) => [
      pageType,
      ENTITY_ICON_MAPPER[entityType].icon,
    ])
  ) as Record<PageType, SvgComponent>),
  [PageType.LandingPage]: Home02,
  [PageType.DataMarketplace]: Building02,
  ['govern']: Building01,
  ['dataAssets']: AssetsOwned,
  ['navigation']: Menu03,
  ['askCollateSidebar']: Stars01,
  ['app-layout']: GridView,
};

class PersonaClassBase {
  public getEntityIcons(): Record<CustomizeIconKeys, SvgComponent> {
    return ENTITY_ICONS;
  }

  public getCustomizePageCategories(): SettingMenuItem[] {
    const entityIcons = this.getEntityIcons();

    return [
      {
        key: 'navigation',
        label: i18n.t('label.navigation'),
        isBeta: false,
        description: 'Customize left sidebar ',
        icon: entityIcons['navigation'],
      },
      {
        key: 'app-layout',
        label: i18n.t('label.app-layout'),
        isBeta: false,
        description: i18n.t('message.persona-app-layout-description'),
        icon: entityIcons['app-layout'],
      },
      {
        key: 'askCollateSidebar',
        label: i18n.t('label.app-mode-sidebar'),
        isBeta: false,
        description: i18n.t('message.customize-app-mode-sidebar-description'),
        icon: entityIcons['askCollateSidebar'],
      },
      {
        key: PageType.LandingPage,
        label: i18n.t('label.home-page'),
        description:
          'Customize the My data page with widget of your preference',
        icon: entityIcons[PageType.LandingPage],
      },
      {
        key: PageType.DataMarketplace,
        label: i18n.t('label.data-marketplace'),
        description: i18n.t('message.entity-customize-description', {
          entity: i18n.t('label.data-marketplace'),
        }),
        icon: entityIcons[PageType.DataMarketplace],
      },
      {
        key: 'governance',
        label: i18n.t('label.governance'),
        isBeta: false,
        description:
          'Customize the Govern pages with widget of your preference',
        icon: entityIcons['govern'],
      },
      {
        key: 'data-assets',
        label: i18n.t('label.data-asset-plural'),
        isBeta: false,
        description:
          'Customize the entity detail page with widget of your preference',
        icon: entityIcons['dataAssets'],
      },
    ];
  }

  public getCustomizePageOptions(category: string): SettingMenuItem[] {
    const list = map(PageType);

    switch (category) {
      case 'governance':
        return list.reduce((acc, item) => {
          if (
            [
              PageType.Glossary,
              PageType.GlossaryTerm,
              PageType.Domain,
              PageType.DataProduct,
            ].includes(item)
          ) {
            acc.push(this.generateSettingItems(item));
          }

          return acc;
        }, [] as SettingMenuItem[]);
      case 'data-assets':
        return list.reduce((acc, item) => {
          if (
            ![
              PageType.Glossary,
              PageType.GlossaryTerm,
              PageType.Domain,
              PageType.DataProduct,
              PageType.LandingPage,
              PageType.Tag,
              PageType.Classification,
              PageType.DataMarketplace,
            ].includes(item)
          ) {
            acc.push(this.generateSettingItems(item));
          }

          return acc;
        }, [] as SettingMenuItem[]);
      default:
        return [];
    }
  }

  /** Pages the visual customize mode shows in place of the real ones. */
  public getPreviewPages(): PersonaPreviewPage[] {
    return PERSONA_PREVIEW_PAGES;
  }

  protected generateSettingItems(pageType: PageType): SettingMenuItem {
    const entityLabel = startCase(pageType);

    return {
      key: pageType,
      label: entityLabel,
      description: i18n.t('message.entity-customize-description', {
        entity: entityLabel,
      }),
      ...getEntitySettingIcon(PAGE_ENTITY_TYPES[pageType]),
      icon: this.getEntityIcons()[pageType],
    };
  }
}

const personaClassBase = new PersonaClassBase();

export default personaClassBase;
export { PersonaClassBase };
