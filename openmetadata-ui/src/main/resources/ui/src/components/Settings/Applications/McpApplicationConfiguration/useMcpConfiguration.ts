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

import { RJSFSchema } from '@rjsf/utils';
import { AxiosError } from 'axios';
import { isEmpty, omit, pick, uniq } from 'lodash';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ClientErrors } from '../../../../enums/Axios.enum';
import { MCPConfiguration } from '../../../../generated/configuration/mcpConfiguration';
import { SettingType } from '../../../../generated/settings/settings';
import { useSettingsSource } from '../../../../hooks/platform/useSettingsSource';
import {
  getMcpConfigWithVersion,
  getMcpTools,
  updateMcpConfigWithVersion,
  Versioned,
} from '../../../../rest/mcpConfigAPI';
import {
  applyManagedPathsToUiSchema,
  findSettingSource,
  isPathManaged,
  toJsonPointer,
} from '../../../../utils/platform/settingsSource.utils';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import applicationsClassBase from '../AppDetails/ApplicationsClassBase';

/**
 * Server, OAuth, and deployment tool-allowlist (`offeredTools`) settings edited in the JSON Schema
 * form. Read-only mode and per-tool denylist controls (`readOnly`, `disabledTools`) are managed in
 * the dedicated `McpToolsManagement` panel below the form and omitted from general form saves so
 * concurrent tool-policy updates are never overwritten, while `extensions` and hidden settings are
 * merged forward unchanged.
 */
const EDITABLE_MCP_CONFIG_FIELDS: (keyof MCPConfiguration)[] = [
  'enabled',
  'dynamicClientRegistrationEnabled',
  'allowedRedirectHosts',
  'allowLoopbackRedirects',
  'allowNativeRedirects',
  'baseUrl',
  'allowedOrigins',
  'maxResponseChars',
  'offeredTools',
];

const TOOL_CONTROL_FIELDS: (keyof MCPConfiguration)[] = [
  'readOnly',
  'disabledTools',
];

const TOOL_CONTROL_PATHS = ['/readOnly', '/disabledTools'];

const MCP_SETTING_TYPES = [SettingType.MCPConfiguration];

export const withoutToolControlFields = (schema: RJSFSchema): RJSFSchema => ({
  ...schema,
  properties: omit(schema.properties, TOOL_CONTROL_FIELDS),
});

/**
 * Which tools exist depends on the server: Collate adds its own and RDF tools are left out when RDF
 * is off, so the `offeredTools` options are fetched from `/system/mcp/tools`. Saved names stay
 * options, or one the server no longer registers would fail validation and block every save. With
 * no list (it failed, or the server registered none) the picker would offer only "All", which saves
 * nothing, so the field falls back to typing names, like Allowed Origins.
 */
const withOfferedToolNames = (
  schema: RJSFSchema,
  toolNames: string[] | undefined,
  config: MCPConfiguration
): RJSFSchema => {
  const baseSchema = withoutToolControlFields(schema);
  const field = baseSchema.properties?.offeredTools as RJSFSchema | undefined;
  if (!field) {
    return baseSchema;
  }
  const offeredTools: RJSFSchema =
    !toolNames || isEmpty(toolNames)
      ? omit(field, ['uiFieldType', 'expandAllValue'])
      : {
          ...field,
          items: {
            type: 'string',
            enum: uniq([...toolNames, ...(config.offeredTools ?? [])]),
          },
        };

  return {
    ...baseSchema,
    properties: {
      ...baseSchema.properties,
      offeredTools,
    },
  };
};

/**
 * The MCP app entity holds no configuration of its own. Everything the MCP server actually reads
 * lives in the `mcpConfiguration` system setting, so the form talks to `/system/mcp/config`
 * directly rather than going through the app entity's `appConfiguration`.
 */
export const useMcpConfiguration = (jsonSchema: RJSFSchema) => {
  const { t } = useTranslation();
  const [formConfig, setFormConfig] = useState<MCPConfiguration>({});
  const [toolNames, setToolNames] = useState<string[]>();
  const [isFetching, setIsFetching] = useState<boolean>(true);
  const [fetchFailed, setFetchFailed] = useState(false);
  const [isSaving, setIsSaving] = useState<boolean>(false);
  const storedConfig = useRef<MCPConfiguration>({});
  // ETag of the general settings this form was loaded from, echoed on save as If-Match.
  const configVersion = useRef<string>();
  const { sources, refetch: refetchSources } =
    useSettingsSource(MCP_SETTING_TYPES);

  const { managedFields, isEveryFieldManaged, isToolPolicyManaged } =
    useMemo(() => {
      const mcpSource = findSettingSource(
        sources,
        SettingType.MCPConfiguration
      );
      const fields = EDITABLE_MCP_CONFIG_FIELDS.filter((field) =>
        isPathManaged(mcpSource, toJsonPointer(field))
      );
      const toolManaged = TOOL_CONTROL_PATHS.some((path) =>
        isPathManaged(mcpSource, path)
      );

      return {
        isEveryFieldManaged:
          fields.length === EDITABLE_MCP_CONFIG_FIELDS.length,
        isToolPolicyManaged: toolManaged,
        managedFields: fields,
      };
    }, [sources]);

  const formUiSchema = useMemo(
    () =>
      applyManagedPathsToUiSchema(
        applicationsClassBase.getJSONUISchema(),
        managedFields.map((field) => toJsonPointer(field))
      ),
    [managedFields]
  );

  const applyConfig = useCallback(
    ({ data: config, version }: Versioned<MCPConfiguration>) => {
      storedConfig.current = config;
      configVersion.current = version;
      setFormConfig(pick(config, EDITABLE_MCP_CONFIG_FIELDS));
    },
    []
  );

  const fetchMcpConfig = useCallback(async () => {
    setIsFetching(true);
    setFetchFailed(false);
    try {
      applyConfig(await getMcpConfigWithVersion());
    } catch (error) {
      if ((error as AxiosError)?.response?.status === ClientErrors.NOT_FOUND) {
        applyConfig({ data: {} });
      } else {
        setFetchFailed(true);
        showErrorToast(error as AxiosError);
      }
    } finally {
      setIsFetching(false);
    }
  }, [applyConfig]);

  const fetchMcpTools = useCallback(async () => {
    try {
      setToolNames(await getMcpTools());
    } catch (error) {
      setToolNames([]);
      showErrorToast(error as AxiosError);
    }
  }, []);

  useEffect(() => {
    void fetchMcpConfig();
    void fetchMcpTools();
  }, [fetchMcpConfig, fetchMcpTools]);

  const formSchema = useMemo(
    () => withOfferedToolNames(jsonSchema, toolNames, formConfig),
    [jsonSchema, toolNames, formConfig]
  );

  const saveMcpConfig = useCallback(
    async (formData: MCPConfiguration) => {
      if (fetchFailed) {
        return;
      }
      setIsSaving(true);
      try {
        const payload = omit(
          {
            ...storedConfig.current,
            ...formData,
          },
          TOOL_CONTROL_FIELDS
        );
        applyConfig(
          await updateMcpConfigWithVersion(payload, configVersion.current)
        );
        showSuccessToast(
          t('message.entity-saved-successfully', {
            entity: t('label.configuration'),
          })
        );
      } catch (error) {
        if (
          (error as AxiosError)?.response?.status ===
          ClientErrors.PRECONDITION_FAILED
        ) {
          showErrorToast(t('message.mcp-settings-changed-by-another-user'));
          await fetchMcpConfig();
        } else {
          showErrorToast(error as AxiosError);
        }
      } finally {
        setIsSaving(false);
      }
    },
    [applyConfig, fetchFailed, fetchMcpConfig, t]
  );

  return {
    fetchFailed,
    fetchMcpConfig,
    formConfig,
    formSchema,
    formUiSchema,
    isEveryFieldManaged,
    isFetching,
    isSaving,
    isToolPolicyManaged,
    refetchSources,
    saveMcpConfig,
    sources,
  };
};
