/*
 *  Copyright 2024 Collate.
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
  Button,
  Card,
  FeaturedIcon,
  PageLayout,
  Typography,
} from '@openmetadata/ui-core-components';
import { Plus } from '@openmetadata/ui-core-components/icons';
import { mapValues, startCase } from 'lodash';
import { FC, ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { LearningIcon } from '../../../Learning/LearningIcon/LearningIcon.component';
import ProfilePicture from '../../ProfilePicture/ProfilePicture';

export type PageHeaderVariant = 'default' | 'greeting' | 'search' | 'beta';

type TranslationParams = Record<string, string | number | boolean>;

interface PageHeaderConfig {
  titleKey: string;
  descriptionMessageKey: string;
  /** Values for the description's placeholders; a string value is itself a key. */
  descriptionMessageParams?: TranslationParams;
  actions?: ReactNode;
  createPermission?: boolean;
  addButtonLabelKey?: string;
  /** Values for the add button label's placeholders; a string value is itself a key. */
  addButtonLabelParams?: TranslationParams;
  addButtonTestId?: string;
  onAddClick?: () => void;
  learningPageId?: string;
  /**
   * Visual variant. Defaults to 'default', which renders the original card
   * header unchanged. 'greeting' | 'search' | 'beta' use the shared PageHeader.
   */
  variant?: PageHeaderVariant;
  /** Leading icon for search/beta/default variants; wrapped in a FeaturedIcon tile. */
  icon?: FC<{ className?: string }> | ReactNode;
  iconColor?: 'brand' | 'gray' | 'success' | 'warning' | 'error';
  /** Inline search node (usually from useSearch) rendered in search/beta variants. */
  search?: ReactNode;
  /** Breadcrumb row rendered above the title in shared PageLayout.PageHeader variants. */
  breadcrumb?: ReactNode;
  /** i18n key for the greeting title. Defaults to 'label.hey-comma-name'. */
  greetingNameKey?: string;
  /** i18n key for the beta badge label. Defaults to 'label.beta'. */
  betaLabelKey?: string;
}

export const usePageHeader = (config: PageHeaderConfig) => {
  const { t } = useTranslation();
  const { currentUser } = useApplicationStore();

  const variant = config.variant ?? 'default';
  // Every key is translated here, once: a caller passes keys, never text.
  const translate = (key: string, params?: TranslationParams) =>
    params
      ? t(
          key,
          mapValues(params, (value) =>
            typeof value === 'string' ? t(value) : value
          )
        )
      : t(key);
  const displayTitle = t(config.titleKey);
  const displayDescription = translate(
    config.descriptionMessageKey,
    config.descriptionMessageParams
  );
  const displayButtonLabel = config.addButtonLabelKey
    ? translate(config.addButtonLabelKey, config.addButtonLabelParams)
    : '';

  const addButton =
    config.createPermission && config.addButtonLabelKey && config.onAddClick ? (
      <Button
        color="primary"
        data-testid={config.addButtonTestId || 'add-entity-button'}
        iconLeading={Plus}
        onClick={config.onAddClick}>
        {displayButtonLabel}
      </Button>
    ) : null;

  const isGreeting = variant === 'greeting';

  const renderDefaultHeader = (): ReactNode => (
    <Card className="tw:mb-5 tw:p-5">
      <div className="tw:flex tw:items-center tw:justify-between">
        <div>
          <div className="tw:mb-0.5 tw:flex tw:items-center tw:gap-2">
            <Typography as="h3">{displayTitle}</Typography>
            {config.learningPageId && (
              <LearningIcon pageId={config.learningPageId} />
            )}
          </div>
          {displayDescription && (
            <Typography className="tw:text-secondary" size="text-xs">
              {displayDescription}
            </Typography>
          )}
        </div>
        {config.actions || addButton}
      </div>
    </Card>
  );

  const renderLeading = (): ReactNode => {
    if (isGreeting) {
      return (
        <ProfilePicture
          displayName={currentUser?.displayName}
          name={currentUser?.name ?? ''}
          width="48"
        />
      );
    }

    if (config.icon) {
      return (
        <FeaturedIcon
          color={config.iconColor ?? 'brand'}
          icon={config.icon}
          shape="square"
          size="md"
          theme="gradient"
        />
      );
    }

    return undefined;
  };

  const renderBadge = (): ReactNode => {
    const betaBadge =
      variant === 'beta' ? (
        <Badge color="brand" size="sm" type="color">
          {t(config.betaLabelKey ?? 'label.beta')}
        </Badge>
      ) : null;

    const learningIcon = config.learningPageId ? (
      <LearningIcon pageId={config.learningPageId} />
    ) : null;

    if (!betaBadge && !learningIcon) {
      return undefined;
    }

    return (
      <>
        {betaBadge}
        {learningIcon}
      </>
    );
  };

  const renderShellActions = (): ReactNode => {
    if (isGreeting) {
      return undefined;
    }

    const showSearch = variant === 'search' || variant === 'beta';

    return (
      <>
        {showSearch && config.search}
        {config.actions ?? addButton}
      </>
    );
  };

  const renderShellHeader = (): ReactNode => {
    const greetingName = startCase(
      currentUser?.displayName || currentUser?.name || ''
    );
    const title = isGreeting
      ? t(config.greetingNameKey ?? 'label.hey-comma-name', {
          name: greetingName,
        })
      : displayTitle;

    return (
      <PageLayout.PageHeader
        actions={renderShellActions()}
        badge={renderBadge()}
        breadcrumb={config.breadcrumb}
        className="tw:mb-4"
        data-testid="page-header-container"
        icon={renderLeading()}
        subtitle={displayDescription}
        title={title}
        variant="gradient"
      />
    );
  };

  const pageHeader =
    variant === 'default' ? renderDefaultHeader() : renderShellHeader();

  return { pageHeader };
};
