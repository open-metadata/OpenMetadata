/*
 *  Copyright 2025 Collate.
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

// Base components
export * from './base/alert/alert';
export * from './base/autocomplete/autocomplete';
export * from './base/autocomplete/autocomplete-item';
export * from './base/avatar/avatar';
export * from './base/avatar/avatar-group';
export * from './base/avatar/avatar-label-group';
export * from './base/avatar/avatar-profile-photo';
export * from './base/avatar/avatar-stack';
export * from './base/avatar/base-components';
export * from './base/avatar/utils';
export * from './application/owner/owner.types';
export * from './base/badges/badge-groups';
export * from './base/badges/badge-types';
export * from './base/badges/badges';
export * from './base/box/box';
export {
  ButtonGroup,
  ButtonGroupItem,
  styles as buttonGroupStyles,
} from './base/button-group/button-group';
export * from './base/buttons/app-store-buttons';
export {
  AppGalleryButton as AppGalleryButtonOutline,
  AppStoreButton as AppStoreButtonOutline,
  GalaxyStoreButton as GalaxyStoreButtonOutline,
  GooglePlayButton as GooglePlayButtonOutline,
} from './base/buttons/app-store-buttons-outline';
export * from './base/buttons/button';
export {
  ButtonUtility,
  styles as buttonUtilityStyles,
  type CommonProps as ButtonUtilityCommonProps,
  type ButtonProps as ButtonUtilityProps,
  type Props as ButtonUtilityPropsUnion,
} from './base/buttons/button-utility';
export * from './base/buttons/close-button';
export {
  SocialButton,
  styles as socialButtonStyles,
  type SocialButtonProps,
} from './base/buttons/social-button';
export * from './base/buttons/social-logos';
export * from './base/card/card';
export * from './base/checkbox/checkbox';
export * from './base/divider/divider';
export * from './base/dropdown/dropdown';
export * from './base/file-upload-trigger/file-upload-trigger';
export * from './base/form/form';
export * from './base/form/hook-form';
export * from './base/grid/grid';
export * from './base/input/hint-text';
export * from './base/input/input';
export * from './base/input/number-input';
export * from './base/input/input-group';
export * from './base/input/label';
export * from './base/input/password-input';
export * from './base/progress-indicators/progress-circles';
export * from './base/progress-indicators/progress-indicators';
export * from './base/progress-indicators/run-history-bar';
export * from './base/progress-indicators/simple-circle';
export * from './base/radio-buttons/radio-buttons';
export * from './base/select/combobox';
export * from './base/select/multi-select';
export { Popover as SelectPopover } from './base/select/popover';
export * from './base/select/select';
export * from './base/select/select-item';
export * from './base/select/select-native';
export * from './base/select/tag-select';
export * from './base/skeleton/skeleton';
export * from './base/skeleton/skeleton-paragraph';
export * from './base/slider/slider';
export * from './base/sparkline/sparkline';
export * from './base/tags/base-components/tag-checkbox';
export * from './base/tags/base-components/tag-close-x';
export * from './base/tags/tags';
export * from './base/textarea/textarea';
export * from './base/time-picker/time-picker';
export * from './base/toggle/toggle';
export * from './base/tooltip/tooltip';
export * from './base/video-player/icons';
export * from './base/video-player/play-button-icon';

// Application components
export * from './application/form-field/form-field.types';
export * from './application/form-field/form-item-label';
export * from './application/form-field/fields/color-picker-field';
export * from './application/form-field/fields/icon-picker-field';
export { CoverImageUploadField } from './application/form-field/fields/cover-image-upload-field';
export * from './application/form-field/field-doc-panel';
export * from './application/form-field/field-doc-popover';
export {
  FieldDocProvider,
  useActiveFieldDoc,
  useFieldDoc,
  useFieldDocRegistry,
} from './application/form-field/field-doc-context';
export type { FieldDocEntry } from './application/form-field/field-doc-context';
export {
  Field,
  FormFields,
  getField,
} from './application/form-field/form-field';
export * from './application/accordion/accordion';
export * from './application/breadcrumbs/breadcrumbs';
export * from './application/tag/tag-chip-content';
export * from './application/tag/classification-tag';
export * from './application/tag/glossary-tag';
export * from './application/tag/domain-tag';
export * from './application/tag/data-product-tag';
export * from './application/tag/auto-classification-tag';
export * from './application/tag/metric-tag';
export * from './application/tag/tag.types';
export * from './application/tree/tree';
export * from './application/tree-select/tree-select.types';
export * from './application/tree-select/tree-select';
export { MobileNavigationHeader } from './application/app-navigation/base-components/mobile-header';
export {
  NavAccountCard,
  NavAccountMenu,
} from './application/app-navigation/base-components/nav-account-card';
export { NavItemBase } from './application/app-navigation/base-components/nav-item';
export { NavItemButton } from './application/app-navigation/base-components/nav-item-button';
export { NavList } from './application/app-navigation/base-components/nav-list';
export type {
  NavItemDividerType,
  NavItemType,
} from './application/app-navigation/config';
export * from './application/credential-file-input/credential-file-input';
export * from './application/credential-file-input/credential-file-input.types';
// Only the size cap is part of the public contract; the other constants are
// internal defaults and `DEFAULT_LABELS`/`DEFAULT_VALIDATION_MESSAGES` are names
// sibling components use locally too. The utils module stays internal.
export { DEFAULT_CREDENTIAL_FILE_MAX_SIZE } from './application/credential-file-input/credential-file-input.constants';
export * from './application/file-upload/file-upload';
export * from './application/filter-bar/filter-bar';
export * from './application/filter-select/filter-select';
export * from './application/filter-select/filter-select.types';
// Active-filter look and staged footer for toolbar filters built on Dropdown or Popover rather than FilterSelect
// (ADR:2026-11-06-filter-triggers-turn-brand-only-when-filtering).
export {
  DropdownStagedFooter,
  selectedTriggerClassName,
  TriggerCountBadge,
} from './application/filter-select/filter-select.shared';
export * from './application/date-picker/calendar';
export * from './application/date-picker/cell';
export * from './application/date-picker/date-input';
export * from './application/date-picker/date-picker';
export * from './application/date-picker/date-range-picker';
export * from './application/date-picker/range-calendar';
export * from './application/date-picker/range-preset';
export * from './application/empty-placeholder/empty-placeholder';
export * from './application/context-card/context-card';
export * from './application/context-card/context-card.types';
export * from './application/context-card/context-hover-card';
export * from './application/hover-card/hover-card';
export * from './application/modals/modal';
export * from './application/modals/simple-modal';
export * from './application/page-layout/page-layout';
export * from './application/pagination/pagination';
export * from './application/pagination/pagination-base';
export * from './application/pagination/pagination-dot';
export * from './application/pagination/pagination-line';
export * from './application/popover/popover';
export * from './application/confirm-popover/confirm-popover';
export * from './application/progress-steps/progress-steps';
export { SlideoutMenu } from './application/slideout-menus/slideout-menu';
export * from './application/scroll-shadow/scroll-shadow';
export * from './application/table/table';
export {
  GridList,
  GridListItem,
  ListLayout,
  Virtualizer,
} from 'react-aria-components';
export * from './application/tabs/tabs';
export * from './application/toast/toast';
export * from './application/toast/toast-provider';
export { toast, showToast, toastQueue } from './application/toast/toast-store';
export type {
  ToastContent,
  ShowToastOptions,
} from './application/toast/toast-store';

// Common
export * from './common/document-title/document-title';

// Page header
export * from './application/page-header/page-header';
export * from './application/stat-card/stat-card';
export * from './application/user/user-avatar';
export * from './application/user/user-avatar-stack';
export * from './application/user/user-badge';

// Foundations
export * from './foundations/dot-icon';
export * from './foundations/featured-icon/featured-icon';
// `Icon` itself is intentionally NOT re-exported here: it (and the ICON_MAP it
// carries, a plain object referencing ~44 icon components) would otherwise be
// pulled into every consumer of this barrel whether or not they use it. Icon
// is only reachable as `@openmetadata/ui-core-components/icon` (see
// package.json `exports`) so callers opt in — and, ideally, React.lazy it.
export * from './foundations/icon/icon.types';
export * from './foundations/typography';

// Other components
export * from './checkbox-icons';

// Owner
export * from './application/owner/owner';
export * from './application/owner/owner-chip';
export * from './application/owner/owner-avatar-stack';
export * from './application/owner/owner-renderer';
export * from './application/owner/owner-utils';
export type {
  OwnerProps,
  OwnerChipProps,
  OwnerAvatarStackProps,
} from './application/owner/owner.types';

export * from './base/input/number-input';
