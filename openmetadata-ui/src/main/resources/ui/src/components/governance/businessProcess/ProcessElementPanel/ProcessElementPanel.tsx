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
  Box,
  ButtonUtility,
  Divider,
  Typography,
} from '@openmetadata/ui-core-components';
import { Trash01 } from '@openmetadata/ui-core-components/icons';
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { Bounds, EdgeInfo, ShapeInfo } from '../ProcessCanvas/bpmn.types';
import { ADD_KIND_SIZES, AddKind } from '../ProcessCanvas/bpmnEdit.constants';
import { addKindOf } from '../ProcessCanvas/bpmnProperties.utils';
import { readDetails } from '../ProcessCanvas/bpmnRead.utils';
import PaletteIcon from '../ProcessCanvas/PaletteIcon';
import { paletteGlyph } from '../ProcessCanvas/ProcessPalette.utils';
import { withShortcut } from '../ProcessCanvas/ProcessCanvas.shortcuts';
import { accessibleName } from '../ProcessCanvas/ProcessCanvas.utils';
import {
  ActivityFields,
  ConfigurationFields,
  DocumentationField,
  IdentityFields,
} from './ElementFields';
import ElementLinks, { LinkRow } from './ElementLinks';
import FlowFields from './FlowFields';
import { ProcessElementPanelProps } from './ProcessElementPanel.types';
import {
  getLinkPickerGroups,
  hasLinkPickers,
} from './ProcessElementPanel.utils';

const FALLBACK_KIND: AddKind = 'task';
const FLOW_ICON_PATH = 'M3 6h7v12h8M15 15l3 3-3 3';

const iconKindOf = (element: ShapeInfo): AddKind => {
  const family = addKindOf(element);
  if (family) {
    return family;
  }

  return element.kind in ADD_KIND_SIZES
    ? (element.kind as AddKind)
    : FALLBACK_KIND;
};

const PanelHeader = ({
  canDelete,
  element,
  onDelete,
}: {
  canDelete: boolean;
  element: ShapeInfo | EdgeInfo;
  onDelete?: (elementId: string) => void;
}) => {
  const { t } = useTranslation();
  const isShape = 'laneIds' in element;

  return (
    <Box align="start" className="tw:gap-2.5">
      <span className="tw:flex tw:size-9 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-lg tw:border tw:border-secondary">
        {isShape ? (
          <PaletteIcon glyph={paletteGlyph(iconKindOf(element))} />
        ) : (
          <svg aria-hidden height={20} viewBox="0 0 24 24" width={20}>
            <path
              className="tw:fill-none tw:stroke-utility-gray-600"
              d={FLOW_ICON_PATH}
              strokeLinecap="round"
              strokeLinejoin="round"
              strokeWidth={1.8}
            />
          </svg>
        )}
      </span>
      <Box className="tw:min-w-0 tw:flex-1 tw:gap-0.5" direction="col">
        <Typography
          className="tw:leading-[normal]"
          data-testid="process-element-type-label"
          size="text-md"
          weight="semibold">
          {accessibleName({ ...element, name: undefined }, t)}
        </Typography>
        <Typography
          className="tw:font-mono tw:leading-[normal] tw:break-words"
          color="secondary"
          data-testid="process-element-kind"
          size="text-xs">
          {isShape ? `bpmn:${element.kind} · ${element.id}` : element.id}
        </Typography>
      </Box>
      {canDelete && onDelete && (
        <ButtonUtility
          aria-label={t('label.delete')}
          color="secondary-destructive"
          data-testid="process-element-delete"
          icon={Trash01}
          size="lg"
          tooltip={withShortcut(t, t('label.delete'), 'delete')}
          onClick={() => onDelete(element.id)}
        />
      )}
    </Box>
  );
};

const BoundsFooter = ({ bounds }: { bounds: Bounds }) => (
  <Typography
    className="tw:flex tw:gap-2 tw:leading-[normal] tw:tabular-nums"
    color="quaternary"
    data-testid="process-element-bounds"
    size="text-xs">
    <span>{`x ${Math.round(bounds.x)}`}</span>
    <span>{`y ${Math.round(bounds.y)}`}</span>
    <span>{`${Math.round(bounds.width)} × ${Math.round(bounds.height)}`}</span>
  </Typography>
);

const ProcessElementPanel = ({
  canEdit,
  canEditLinks,
  doc,
  element,
  links,
  model,
  businessProcessFqn,
  onChangeLinks,
  onDelete,
  onEdit,
}: ProcessElementPanelProps) => {
  const { t } = useTranslation();
  const details = useMemo(
    () => readDetails(doc, element.id),
    [doc, element.id]
  );
  const allLinks = links?.links ?? [];
  const danglingLinks = allLinks.filter(({ dangling }) => dangling);
  const groups = getLinkPickerGroups(links?.linkTargets ?? [], element.kind);
  const restrictedCount =
    links?.restricted?.find(({ elementId }) => elementId === element.id)
      ?.count ?? 0;
  const bounds = useMemo(
    () =>
      model.diagrams
        .flatMap(({ shapes }) => shapes)
        .find(({ elementId }) => elementId === element.id)?.bounds,
    [model, element.id]
  );
  const fieldProps = { canEdit, details, onEdit };

  return (
    <Box
      className="tw:**:data-label:leading-[normal]"
      data-testid="process-element-panel"
      direction="col"
      gap={4}
      key={element.id}>
      <PanelHeader canDelete={canEdit} element={element} onDelete={onDelete} />

      {'laneIds' in element ? (
        <>
          <IdentityFields {...fieldProps} element={element} />
          <ActivityFields {...fieldProps} element={element} />
          {hasLinkPickers(groups) && (
            <ElementLinks
              businessProcessFqn={businessProcessFqn}
              canEdit={canEditLinks}
              elementId={element.id}
              groups={groups}
              kind={element.kind}
              links={allLinks.filter(
                ({ elementId, dangling }) =>
                  elementId === element.id && !dangling
              )}
              restrictedCount={restrictedCount}
              onChangeLinks={onChangeLinks}
            />
          )}
          <ConfigurationFields
            {...fieldProps}
            element={element}
            model={model}
          />
          <DocumentationField {...fieldProps} element={element} />
        </>
      ) : (
        <FlowFields {...fieldProps} element={element} model={model} />
      )}

      {bounds && <BoundsFooter bounds={bounds} />}

      {danglingLinks.length > 0 && (
        <>
          <Divider />
          <Box data-testid="process-dangling-links" direction="col" gap={2}>
            <Typography
              className="tw:leading-[normal]"
              size="text-sm"
              weight="semibold">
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
