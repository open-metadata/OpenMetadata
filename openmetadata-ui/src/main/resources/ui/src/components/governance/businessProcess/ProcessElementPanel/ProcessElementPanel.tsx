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
  Card,
  Divider,
  Typography,
} from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import ElementLinks, { LinkRow } from './ElementLinks';
import { ProcessElementPanelProps } from './ProcessElementPanel.types';
import {
  getLinkPickerGroups,
  hasLinkPickers,
} from './ProcessElementPanel.utils';

const ElementSummary = ({
  element,
}: Pick<ProcessElementPanelProps, 'element'>) => {
  const { t } = useTranslation();

  return element ? (
    <Box direction="col" gap={2}>
      <Typography
        data-testid="process-element-name"
        size="text-md"
        weight="semibold">
        {element.name ?? element.id}
      </Typography>
      <Box>
        <Badge color="gray" data-testid="process-element-kind" size="sm">
          {element.kind}
        </Badge>
      </Box>
      {element.documentation && (
        <Typography
          className="tw:text-secondary"
          data-testid="process-element-documentation"
          size="text-sm">
          {element.documentation}
        </Typography>
      )}
    </Box>
  ) : (
    <Typography className="tw:text-secondary" size="text-sm">
      {t('message.select-process-element')}
    </Typography>
  );
};

const ProcessElementPanel = ({
  canEdit,
  element,
  links,
  businessProcessFqn,
  onChangeLinks,
}: ProcessElementPanelProps) => {
  const { t } = useTranslation();
  const allLinks = links?.links ?? [];
  const danglingLinks = allLinks.filter(({ dangling }) => dangling);
  const groups = getLinkPickerGroups(
    links?.linkTargets ?? [],
    element?.kind ?? ''
  );

  return (
    <Card
      className="tw:w-80 tw:shrink-0 tw:self-stretch tw:overflow-y-auto tw:p-4"
      data-testid="process-element-panel">
      <Box direction="col" gap={4}>
        <ElementSummary element={element} />

        {element && hasLinkPickers(groups) && (
          <ElementLinks
            businessProcessFqn={businessProcessFqn}
            canEdit={canEdit}
            elementId={element.id}
            groups={groups}
            links={allLinks.filter(
              ({ elementId, dangling }) => elementId === element.id && !dangling
            )}
            onChangeLinks={onChangeLinks}
          />
        )}

        {danglingLinks.length > 0 && (
          <>
            <Divider />
            <Box data-testid="process-dangling-links" direction="col" gap={2}>
              <Typography size="text-sm" weight="semibold">
                {t('label.removed-element-plural')}
              </Typography>
              {danglingLinks.map((link) => (
                <LinkRow
                  showElement
                  canEdit={canEdit}
                  key={`${link.elementId}-${link.entity.id}`}
                  link={link}
                  onChangeLinks={onChangeLinks}
                />
              ))}
            </Box>
          </>
        )}

        {Boolean(links?.hiddenLinks) && (
          <Typography
            className="tw:text-secondary"
            data-testid="process-hidden-links"
            size="text-xs">
            {t('message.business-process-hidden-links', {
              count: links?.hiddenLinks,
            })}
          </Typography>
        )}
      </Box>
    </Card>
  );
};

export default ProcessElementPanel;
