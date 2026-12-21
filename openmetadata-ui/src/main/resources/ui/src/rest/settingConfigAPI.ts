/*
 *  Copyright 2023 Collate.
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

import { AxiosResponse } from 'axios';
import { Operation } from 'fast-json-patch';
import { APPLICATION_JSON_CONTENT_TYPE_HEADER } from '../constants/constants';
import { AppConfiguration } from '../generated/api/configuration/appConfiguration';
import { GlossarySettings } from '../generated/configuration/glossarySettings';
import { RelationCardinality } from '../generated/configuration/glossaryTermRelationSettings';
import { LineageSettings } from '../generated/configuration/lineageSettings';
import { LoginConfiguration } from '../generated/configuration/loginConfiguration';
import { SearchSettings } from '../generated/configuration/searchSettings';
import { UIThemePreference } from '../generated/configuration/uiThemePreference';
import { Settings, SettingType } from '../generated/settings/settings';
import { AdoptDeploymentConfigRequest } from '../generated/system/adoptDeploymentConfigRequest';
import {
  SettingSource,
  SettingsSourceResponse,
} from '../generated/system/settingsSourceResponse';
import { getCachedBootstrapRequest } from '../utils/BootstrapRequestCache';
import axiosClient from './axiosClient';

const JSON_PATCH_CONTENT_TYPE = 'application/json-patch+json';

export type RelationCategory = 'hierarchical' | 'associative' | 'equivalence';
export { RelationCardinality };

export interface GlossaryTermRelationType {
  name: string;
  displayName: string;
  description?: string;
  inverseRelation?: string;
  rdfPredicate?: string;
  cardinality?: RelationCardinality;
  sourceMax?: number | null;
  targetMax?: number | null;
  isSymmetric?: boolean;
  isTransitive?: boolean;
  isCrossGlossaryAllowed?: boolean;
  category: RelationCategory;
  isSystemDefined?: boolean;
  color?: string;
}

export interface GlossaryTermRelationSettings {
  relationTypes: GlossaryTermRelationType[];
}

export const getSettingsConfigFromConfigType = async (
  configType: SettingType
): Promise<AxiosResponse<Settings>> => {
  const response = await axiosClient.get<Settings>(
    `/system/settings/${configType}`
  );

  return response;
};

export const updateSettingsConfig = async (payload: Settings) => {
  const response = await axiosClient.put<Settings>(`/system/settings`, payload);

  return response;
};

/**
 * Patches one Data Asset Rule, found by name, with operations relative to that rule
 * (`/enabled`, not `/entitySemantics/2/enabled`). Unlike {@link updateSettingsConfig}, which
 * replaces the whole rule list and can drop rules another writer added, this sends only the change.
 */
export const patchEntityRule = async (
  ruleName: string,
  operations: Operation[]
) => {
  const response = await axiosClient.patch<
    Operation[],
    AxiosResponse<Settings>
  >(
    `/system/settings/entityRulesSettings/rules/${encodeURIComponent(
      ruleName
    )}`,
    operations,
    { headers: { 'Content-Type': JSON_PATCH_CONTENT_TYPE } }
  );

  return response.data;
};

/**
 * Changes only the fields named by the patch, so a write cannot overwrite fields of the setting
 * that this client never read (unlike {@link updateSettingsConfig}, which replaces the setting).
 */
export const patchSettingsConfig = async (
  configType: SettingType,
  patches: Operation[]
) => {
  const response = await axiosClient.patch<
    Operation[],
    AxiosResponse<Settings>
  >(`/system/settings/${configType}`, patches, {
    headers: { 'Content-Type': JSON_PATCH_CONTENT_TYPE },
  });

  return response.data;
};

/**
 * Admin-only. For each setting that lives both in the deployment configuration and in the
 * database: where it takes its values from, the fields the deployment owns, and the deployment
 * values the stored setting overrides.
 */
export const getSettingsSource = async () => {
  const response = await axiosClient.get<SettingsSourceResponse>(
    '/system/settings/source'
  );

  return response.data;
};

/**
 * Admin-only. Replaces the stored values of `paths` (every overridden field when omitted) with
 * the deployment values, and returns the setting's source status after the change.
 */
export const adoptDeploymentConfig = async (
  configType: SettingSource['configType'],
  paths?: string[]
) => {
  const request: AdoptDeploymentConfigRequest = { paths };
  const response = await axiosClient.post<
    AdoptDeploymentConfigRequest,
    AxiosResponse<SettingSource>
  >(`/system/settings/source/${configType}/adopt`, request);

  return response.data;
};

export const getGlossarySettings = async (): Promise<GlossarySettings> => {
  const response = await getSettingsConfigFromConfigType(
    SettingType.GlossarySettings
  );

  return response.data.config_value as GlossarySettings;
};

export const updateGlossarySettings = async (
  config: GlossarySettings
): Promise<GlossarySettings> => {
  const response = await updateSettingsConfig({
    config_type: SettingType.GlossarySettings,
    config_value: config,
  });

  return response.data.config_value as GlossarySettings;
};

/**
 * Never cached: the theme editors start from the value loaded here and save it back whole, so a
 * cached copy would overwrite another admin's change.
 */
export const getCustomUiThemePreference = async () => {
  const response = await axiosClient.get<UIThemePreference>(
    `system/config/customUiThemePreference`
  );

  return response.data;
};

export const getLoginConfig = async () => {
  const response = await axiosClient.get<LoginConfiguration>(
    `system/config/loginConfig`
  );

  return response.data;
};

/**
 * Tenant-wide "first impression" app-mode default. DB-backed via the
 * generic settings store (yaml-seeded on first boot only); readable by any
 * authenticated user since the boot-time app-mode fallback chain needs it,
 * not just admins.
 */
export const getAppConfiguration = async (): Promise<AppConfiguration> => {
  const response = await axiosClient.get<Settings>(
    `/system/settings/${SettingType.AppConfiguration}`
  );

  return (response.data.config_value as AppConfiguration) ?? {};
};

/**
 * Admin-only. Patches the AppConfiguration using RFC 6902 JSON Patch format.
 * This prevents overwriting other configuration fields and avoids race conditions
 * by targeting only the specific setting being updated.
 */
export const patchAppConfiguration = async (
  patch: Partial<AppConfiguration>
): Promise<void> => {
  const ops = Object.entries(patch).map(([key, value]) => ({
    op: 'add',
    path: `/${key}`,
    value,
  }));

  await axiosClient.patch(
    `/system/settings/${SettingType.AppConfiguration}`,
    ops,
    {
      headers: {
        'Content-Type': JSON_PATCH_CONTENT_TYPE,
      },
    }
  );
};

export const testEmailConnection = async (data: { email: string }) => {
  const response = await axiosClient.put<string>(
    '/system/email/test',
    data,
    APPLICATION_JSON_CONTENT_TYPE_HEADER
  );

  return response;
};

const fetchSettingsByType = async (
  settingType: SettingType,
  signal?: AbortSignal
): Promise<SearchSettings | LineageSettings> => {
  const response = await axiosClient.get<Settings>(
    `/system/settings/${settingType}`,
    { signal }
  );

  return response.data.config_value as SearchSettings | LineageSettings;
};

/**
 * Always reads the server. Settings editors save the whole value they loaded, so they must
 * never start from a cached copy.
 */
export const getSettingsByType = (
  settingType: SettingType
): Promise<SearchSettings | LineageSettings> =>
  fetchSettingsByType(settingType);

/**
 * For readers that run on every app load. Shared within the page load (one request for
 * concurrent callers) and never persisted, so a reload always reflects the server.
 * ADR:2026-12-18-ui-bootstrap-reads-cache-config-across-reloads-and-settings-per-page-load
 */
export const getBootstrapSettingsByType = (
  settingType: SettingType
): Promise<SearchSettings | LineageSettings> =>
  getCachedBootstrapRequest(
    `system:settings:${settingType}`,
    (signal) => fetchSettingsByType(settingType, signal),
    { persist: false, staleWhileRevalidateMs: 0 }
  );

export const restoreSettingsConfig = async (settingType: SettingType) => {
  const response = await axiosClient.put<Settings>(
    `/system/settings/reset/${settingType}`
  );

  return response;
};

export const getSystemConfig = () =>
  getCachedBootstrapRequest('system:config:rdf', async (signal) => {
    const response = await axiosClient.get<{
      basePath: string;
      rdfEnabled: boolean;
    }>(`system/config/rdf`, { signal });

    return response.data;
  });

export const getGlossaryTermRelationSettings =
  async (): Promise<GlossaryTermRelationSettings> => {
    const response = await axiosClient.get<Settings>(
      `/system/settings/glossaryTermRelationSettings`
    );

    return response.data.config_value as GlossaryTermRelationSettings;
  };

export const updateGlossaryTermRelationSettings = async (
  settings: GlossaryTermRelationSettings
): Promise<Settings> => {
  const response = await axiosClient.put<Settings>(`/system/settings`, {
    config_type: 'glossaryTermRelationSettings',
    config_value: settings,
  });

  return response.data;
};
