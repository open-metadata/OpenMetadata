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

import { Box, Divider, Typography } from '@openmetadata/ui-core-components';
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { readDetails } from '../ProcessCanvas/bpmnRead.utils';
import { accessibleName } from '../ProcessCanvas/ProcessCanvas.utils';
import ElementFields from './ElementFields';
import ElementLinks, { LinkRow } from './ElementLinks';
import FlowFields from './FlowFields';
import { ProcessElementPanelProps } from './ProcessElementPanel.types';
import {
  getLinkPickerGroups,
  hasLinkPickers,
} from './ProcessElementPanel.utils';

const ProcessElementPanel = ({
  canEdit,
  canEditLinks,
  doc,
  element,
  links,
  model,
  businessProcessFqn,
  onChangeLinks,
  onEdit,
}: ProcessElementPanelProps) => {
  const { t } = useTranslation();
  const details = useMemo(
    () => readDetails(doc, element.id),
    [doc, element.id]
  );
  const isShape = 'laneIds' in element;
  const allLinks = links?.links ?? [];
  const danglingLinks = allLinks.filter(({ dangling }) => dangling);
  const groups = getLinkPickerGroups(links?.linkTargets ?? [], element.kind);
  const restrictedCount =
    links?.restricted?.find(({ elementId }) => elementId === element.id)
      ?.count ?? 0;

  return (
    <Box
      data-testid="process-element-panel"
      direction="col"
      gap={4}
      key={element.id}>
      <Box direction="col" gap={1}>
        <Typography data-testid="process-element-type-label" weight="semibold">
          {accessibleName({ ...element, name: undefined }, t)}
        </Typography>
        <Typography
          color="secondary"
          data-testid="process-element-kind"
          size="text-xs">
          {`${t('label.bpmn-tag')}: bpmn:${element.kind}`}
        </Typography>
        <Typography
          color="secondary"
          data-testid="process-element-id"
          size="text-xs">
          {`${t('label.id')}: ${element.id}`}
        </Typography>
      </Box>

      {isShape ? (
        <ElementFields
          canEdit={canEdit}
          details={details}
          element={element}
          model={model}
          onEdit={onEdit}
        />
      ) : (
        <FlowFields
          canEdit={canEdit}
          details={details}
          element={element}
          model={model}
          onEdit={onEdit}
        />
      )}

      {isShape && hasLinkPickers(groups) && (
        <ElementLinks
          businessProcessFqn={businessProcessFqn}
          canEdit={canEditLinks}
          elementId={element.id}
          groups={groups}
          kind={element.kind}
          links={allLinks.filter(
            ({ elementId, dangling }) => elementId === element.id && !dangling
          )}
          restrictedCount={restrictedCount}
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
                canEdit={canEditLinks}
                key={`${link.elementId}-${link.entity.id}`}
                link={link}
                onChangeLinks={onChangeLinks}
              />
            ))}
          </Box>
        </>
      )}
    </Box>
  );
};

export default ProcessElementPanel;
