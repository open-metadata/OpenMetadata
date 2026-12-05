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
  Badge,
  Box,
  Toggle,
  Typography,
} from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { MCPToolStatus } from '../../../../../generated/api/mcp/mcpToolStatus';

export interface McpToolRowProps {
  isDisabled: boolean;
  tool: MCPToolStatus;
  onToggle: (toolName: string, enabled: boolean) => void;
}

const McpToolRow = ({ isDisabled, tool, onToggle }: McpToolRowProps) => {
  const { t } = useTranslation();

  return (
    <div
      className="tw:flex tw:items-start tw:justify-between tw:gap-6 tw:py-4"
      data-testid={`mcp-tool-${tool.name}`}>
      <Box className="tw:min-w-0" direction="col" gap={1}>
        <Box align="center" className="tw:flex-wrap" gap={2}>
          <Typography size="text-sm" weight="semibold">
            {tool.title}
          </Typography>
          <Badge
            color={tool.readOnly ? 'success' : 'warning'}
            size="sm"
            type="pill-color">
            {tool.readOnly ? t('label.read-only') : t('label.write')}
          </Badge>
          {tool.destructive && (
            <Badge color="error" size="sm" type="pill-color">
              {t('label.destructive')}
            </Badge>
          )}
        </Box>
        <Typography color="secondary" size="text-sm">
          {tool.description}
        </Typography>
        <code className="tw:block tw:text-xs tw:text-quaternary">
          {tool.name}
        </code>
      </Box>
      <Toggle
        aria-label={tool.title}
        data-testid={`mcp-tool-toggle-${tool.name}`}
        isDisabled={isDisabled}
        isSelected={tool.enabled}
        onChange={(enabled) => onToggle(tool.name, enabled)}
      />
    </div>
  );
};

export default McpToolRow;
