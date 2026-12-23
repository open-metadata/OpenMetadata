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
  Button,
  ButtonGroup,
  ButtonGroupItem,
  ButtonUtility,
  Card,
  Divider,
  Dropdown,
  FeaturedIcon,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  ArrowLeft,
  Edit01,
  Eye,
  RefreshCcw01,
  Users01,
  XClose,
} from '@openmetadata/ui-core-components/icons';
import { useTranslation } from 'react-i18next';
import { Persona } from '../../../../generated/entity/teams/persona';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import type { PersonaAppMode } from '../../../discovery/personal-space/Profile/tabs/personas/Personas.types';
import { PREBUILT_PERSONA_APPS } from '../../../discovery/personal-space/Profile/tabs/personas/prebuiltPersona.constants';
import { isPrebuiltPersona } from '../../../discovery/personal-space/Profile/tabs/personas/prebuiltPersona.utils';

interface PersonaCustomizeBarProps {
  persona: Persona;
  mode: PersonaAppMode;
  canEdit: boolean;
  isDirty: boolean;
  isSaving: boolean;
  canRestore: boolean;
  /** Name of the open details page; undefined on the pages of the sidebar. */
  detailsTitle?: string;
  onBack: () => void;
  onModeChange: (mode: PersonaAppMode) => void;
  onRestore: () => void;
  onDiscard: () => void;
  onSave: () => void;
  onClose: () => void;
}

/** The floating bar of the visual customize mode, shared by all its pages. */
const PersonaCustomizeBar = ({
  persona,
  mode,
  canEdit,
  isDirty,
  isSaving,
  canRestore,
  detailsTitle,
  onBack,
  onModeChange,
  onRestore,
  onDiscard,
  onSave,
  onClose,
}: PersonaCustomizeBarProps) => {
  const { t } = useTranslation();
  const userCount = t('label.count-user', { count: persona.userCount ?? 0 });

  return (
    <section
      aria-label={t('label.customize-entity', {
        entity: getEntityName(persona),
      })}
      className="tw:absolute tw:inset-x-6 tw:top-3.5 tw:z-10"
      data-testid="persona-customize-bar">
      <Card variant="elevated">
        <Box align="center" className="tw:min-h-15 tw:px-3 tw:py-2" gap={3}>
          <Box align="center" className="tw:min-w-0 tw:flex-1" gap={3}>
            {detailsTitle ? (
              <>
                <ButtonUtility
                  color="tertiary"
                  data-testid="persona-customize-back"
                  icon={ArrowLeft}
                  size="sm"
                  tooltip={t('label.back')}
                  onClick={onBack}
                />
                <Typography
                  as="h1"
                  className="not-prose tw:m-0 tw:truncate"
                  data-testid="persona-customize-title"
                  size="text-md"
                  weight="semibold">
                  {t('label.entity-page', { entity: detailsTitle })}
                </Typography>
              </>
            ) : (
              <>
                <FeaturedIcon
                  color="brand"
                  icon={PREBUILT_PERSONA_APPS[persona.name]?.icon ?? Users01}
                  shape="square"
                  size="sm"
                  theme="light"
                />
                <Box className="tw:min-w-0" direction="col">
                  <Typography
                    as="h1"
                    className="not-prose tw:m-0 tw:truncate"
                    data-testid="persona-customize-title"
                    size="text-sm"
                    weight="semibold">
                    {getEntityName(persona)}
                  </Typography>
                  <Typography
                    className="tw:truncate"
                    color="secondary"
                    size="text-xs">
                    {isPrebuiltPersona(persona)
                      ? `${t('label.prebuilt-persona')} · ${userCount}`
                      : userCount}
                  </Typography>
                </Box>
              </>
            )}
            {isDirty && (
              <Badge
                color="warning"
                data-testid="unsaved-changes-badge"
                size="sm"
                type="pill-color">
                {t('label.unsaved-changes')}
              </Badge>
            )}
          </Box>

          {canEdit && (
            <>
              <ButtonGroup
                disallowEmptySelection
                aria-label={t('label.mode')}
                selectedKeys={[mode]}
                size="sm"
                onSelectionChange={(keys) => {
                  const [selected] = [...keys] as PersonaAppMode[];
                  onModeChange(selected);
                }}>
                <ButtonGroupItem
                  data-testid="mode-edit"
                  iconLeading={Edit01}
                  id="edit">
                  {t('label.edit')}
                </ButtonGroupItem>
                <ButtonGroupItem
                  data-testid="mode-preview"
                  iconLeading={Eye}
                  id="preview">
                  {t('label.preview')}
                </ButtonGroupItem>
              </ButtonGroup>
              <Dropdown.Root>
                <Dropdown.DotsButton data-testid="persona-customize-actions" />
                <Dropdown.Popover className="tw:w-56">
                  <Dropdown.Menu
                    aria-label={t('label.more-action-plural')}
                    disabledKeys={canRestore ? [] : ['restore']}
                    selectionMode="none"
                    onAction={onRestore}>
                    <Dropdown.Item
                      data-testid="restore-to-default"
                      icon={RefreshCcw01}
                      id="restore"
                      label={t('label.restore-to-default')}
                    />
                  </Dropdown.Menu>
                </Dropdown.Popover>
              </Dropdown.Root>
              <Divider
                className="tw:h-6 tw:self-center"
                orientation="vertical"
              />
              <Button
                color="secondary"
                data-testid="persona-customize-discard"
                isDisabled={!isDirty || isSaving}
                size="sm"
                onPress={onDiscard}>
                {t('label.discard')}
              </Button>
              <Button
                color="primary"
                data-testid="persona-customize-save"
                isDisabled={!isDirty}
                isLoading={isSaving}
                size="sm"
                onPress={onSave}>
                {t('label.save-changes')}
              </Button>
              <Divider
                className="tw:h-6 tw:self-center"
                orientation="vertical"
              />
            </>
          )}
          <ButtonUtility
            color="tertiary"
            data-testid="persona-customize-close"
            icon={XClose}
            size="sm"
            tooltip={t('message.close-persona-customize')}
            onClick={onClose}
          />
        </Box>
      </Card>
    </section>
  );
};

export default PersonaCustomizeBar;
