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
  ButtonGroup,
  ButtonGroupItem,
  ButtonUtility,
  Dialog,
  Modal,
  ModalOverlay,
  Typography,
} from '@openmetadata/ui-core-components';
import { Maximize01 } from '@openmetadata/ui-core-components/icons';
import { FC, lazy, ReactNode, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useCurrentUserPreferences } from '../../../../../hooks/currentUserStore/useCurrentUserStore';
import withSuspenseFallback from '../../../../AppRouter/withSuspenseFallback';
import { TextChangeProps, TextChangeView } from './TextChange.types';

const TextChangeDiff = withSuspenseFallback(
  lazy(() => import('./TextChangeDiff'))
);

const ViewSwitch: FC<{
  view: TextChangeView;
  onChange: (view: TextChangeView) => void;
}> = ({ view, onChange }) => {
  const { t } = useTranslation();

  return (
    <ButtonGroup
      disallowEmptySelection
      aria-label={t('label.view-mode')}
      selectedKeys={[view]}
      size="sm"
      onSelectionChange={([next]) => onChange(next as TextChangeView)}>
      <ButtonGroupItem data-testid="text-change-view-original" id="original">
        {t('label.original')}
      </ButtonGroupItem>
      <ButtonGroupItem data-testid="text-change-view-split" id="split">
        {t('label.side-by-side')}
      </ButtonGroupItem>
      <ButtonGroupItem data-testid="text-change-view-inline" id="inline">
        {t('label.inline')}
      </ButtonGroupItem>
    </ButtonGroup>
  );
};

/**
 * A suggested text against the existing one, for whoever has to decide on it:
 * unmarked, side by side or inline. The view is remembered,
 * since a reviewer goes through one task after another.
 */
const TextChange: FC<
  TextChangeProps & { label: string; children: ReactNode }
> = ({ children, label, before, after }) => {
  const { t } = useTranslation();
  const [isFullScreen, setIsFullScreen] = useState(false);
  const {
    preferences: { textChangeView: view = 'split' },
    setPreference,
  } = useCurrentUserPreferences();
  const content =
    view === 'original' ? (
      children
    ) : (
      <TextChangeDiff after={after} before={before} label={label} view={view} />
    );
  const viewSwitch = (
    <ViewSwitch
      view={view}
      onChange={(textChangeView) => setPreference({ textChangeView })}
    />
  );

  return (
    <>
      <Box
        align="center"
        className="tw:border-b tw:border-secondary tw:px-3.5 tw:py-2"
        gap={2}
        justify="between"
        wrap="wrap">
        <Typography color="secondary" size="text-xs" weight="semibold">
          {label}
        </Typography>
        <Box align="center" gap={2}>
          {viewSwitch}
          <ButtonUtility
            color="tertiary"
            data-testid="text-change-full-screen"
            icon={Maximize01}
            size="sm"
            tooltip={t('label.full-screen')}
            onClick={() => setIsFullScreen(true)}
          />
        </Box>
      </Box>
      {!isFullScreen && content}
      <ModalOverlay
        isOpen={isFullScreen}
        presentation="fullscreen"
        onOpenChange={setIsFullScreen}>
        <Modal>
          <Dialog
            showCloseButton
            data-testid="text-change-dialog"
            dividers="scroll"
            title={label}>
            <Dialog.Content>
              <Box justify="end">{viewSwitch}</Box>
              <div className="tw:rounded-lg tw:border tw:border-secondary tw:bg-surface">
                {content}
              </div>
            </Dialog.Content>
          </Dialog>
        </Modal>
      </ModalOverlay>
    </>
  );
};

export default TextChange;
