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

import { BreadcrumbItemType } from '@openmetadata/ui-core-components';
import { Governance, HomeLine } from '@openmetadata/ui-core-components/icons';
import { TFunction } from 'i18next';
import { ROUTES } from '../../../constants/constants';

/**
 * Icon-only base crumb shared by the Governance-section headers (Glossary,
 * Ontology Explorer, Classification, Metrics, Column Bulk Operations, Workflows).
 * Renders the governance icon as a section marker, not a link: Governance has no page
 * of its own, so it must not send people to the glossary. Use with
 * `showHome={false}` as the first item. The icon is sized by HeaderBreadcrumb's
 * default (16px).
 */
export const getGlossaryHomeCrumb = (
  t: TFunction
): Omit<BreadcrumbItemType, 'id'> => ({
  label: null,
  ariaLabel: t('label.governance'),
  icon: Governance,
  isDisabled: true,
});

/**
 * Icon-only base crumb linking back to the app root. Classic (AI-off) headers
 * use this as their first item (with `showHome={false}`), mirroring the
 * governance crumb so the base crumb is chosen explicitly per mode rather than
 * relying on HeaderBreadcrumb's default home crumb.
 */
export const getHomeCrumb = (t: TFunction): Omit<BreadcrumbItemType, 'id'> => ({
  label: null,
  ariaLabel: t('label.home'),
  icon: HomeLine,
  href: ROUTES.HOME,
});
