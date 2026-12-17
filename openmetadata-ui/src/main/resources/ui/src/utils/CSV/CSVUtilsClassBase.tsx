/*
 *  Copyright 2023 Collate.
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
  Autocomplete,
  Box,
  ButtonUtility,
  Divider,
  Select,
  TextArea,
} from '@openmetadata/ui-core-components';
import {
  ArrowUpRight,
  Bold01,
  BookOpen02,
  Check,
  Code01,
  DataProduct,
  Globe02,
  Italic01,
  List,
  Plus,
  Search,
  Sliders02,
  Tag01,
  Type01,
  XClose,
} from '@openmetadata/ui-core-components/icons';
import { isEmpty, startCase, toString } from 'lodash';
import {
  CSSProperties,
  FocusEvent,
  Key,
  KeyboardEvent,
  lazy,
  MouseEvent,
  ReactNode,
  RefObject,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import type { RenderEditCellProps } from 'react-data-grid';
import { createPortal } from 'react-dom';
import { withSuspenseFallback } from '../../components/AppRouter/withSuspenseFallback';
import Certification from '../../components/Certification/Certification.component';
import ClassificationTagPicker, {
  ClassificationTagPickerProps,
} from '../../components/common/ClassificationTagPicker/ClassificationTagPicker';
import { lazyTextEditor } from '../../components/common/DataGrid/LazyDataGrid';
import DomainSelectableList from '../../components/common/DomainSelectableList/DomainSelectableList.component';
import CsvCellPreview from '../../components/common/EntityImport/CsvCellPreview/CsvCellPreview.component';
import ExpressionCodeCell from '../../components/common/EntityImport/ExpressionCodeCell/ExpressionCodeCell.component';
import { useMultiContainerFocusTrap } from '../../components/common/FocusTrap/FocusTrapWithContainer';
import { fqnsToGlossaryTags } from '../../components/common/GlossaryTermPicker/GlossaryTagSuggestionUtils';
import GlossaryTermPicker from '../../components/common/GlossaryTermPicker/GlossaryTermPicker';
import InlineEdit from '../../components/common/InlineEdit/InlineEdit.component';
import {
  KeyDownStopPropagationWrapper,
  onKeyDownStopPropagation,
} from '../../components/common/KeyDownStopPropagationWrapper/KeyDownStopPropagationWrapper';
import TierCard from '../../components/common/TierCard/TierCard';
import { UserTeamSelectableList } from '../../components/common/UserTeamSelectableList/UserTeamSelectableList.component';
import { ValueRendererOnEditCell } from '../../components/common/ValueRendererOnEditCell/ValueRendererOnEditCell';
import DataAssetAsyncSelectList from '../../components/DataAssets/DataAssetAsyncSelectList/DataAssetAsyncSelectList';
import { DataAssetOption } from '../../components/DataAssets/DataAssetAsyncSelectList/DataAssetAsyncSelectList.interface';
import { ModalWithCustomPropertyEditor } from '../../components/Modals/ModalWithCustomProperty/ModalWithCustomPropertyEditor.component';
import {
  ExtensionDataProps,
  ExtensionDataTypes,
} from '../../components/Modals/ModalWithCustomProperty/ModalWithMarkdownEditor.interface';
import SchemaModal from '../../components/Modals/SchemaModal/SchemaModal';
import { ENTITY_TYPE_OPTIONS } from '../../constants/BulkImport.constant';
import {
  PAGE_SIZE_LARGE,
  PAGE_SIZE_MEDIUM,
  ROUTES,
} from '../../constants/constants';
import {
  GlobalSettingOptions,
  GlobalSettingsMenuCategory,
} from '../../constants/GlobalSettings.constants';
import { CSMode } from '../../enums/codemirror.enum';
import { EntityType } from '../../enums/entity.enum';
import { SearchIndex } from '../../enums/search.enum';
import { Tag } from '../../generated/entity/classification/tag';
import { Language } from '../../generated/entity/data/metric';
import { Config, EntityReference, Type } from '../../generated/entity/type';
import {
  LabelType,
  State,
  TagLabel,
  TagSource,
} from '../../generated/type/tagLabel';
import { fetchDataProductsElasticSearch } from '../../rest/dataProductAPI';
import { getDomainList } from '../../rest/domainAPI';
import { getGlossariesList, getGlossaryTerms } from '../../rest/glossaryAPI';
import { getTypeByFQN } from '../../rest/metadataTypeAPI';
import { getMetrics } from '../../rest/metricsAPI';
import { searchQuery } from '../../rest/searchAPI';
import { getTags } from '../../rest/tagAPI';
import { formatTeamsResponse, formatUsersResponse } from '../APIUtils';
import {
  getCustomPropertyReferenceSearchIndex,
  getCustomPropertyTypeDisplayName,
} from '../CustomProperty.utils';
import { getEntityName } from '../EntityNameUtils';
import Fqn from '../Fqn';
import { getSettingOptionByEntityType } from '../GlobalSettingsUtils';
import { t } from '../i18next/LocalUtil';
import { getSettingPath } from '../RouterUtils';
import { getTermQuery } from '../SearchPureUtils';
import {
  getSettingsHashForHref,
  getSettingsLink,
} from '../SettingsModalLinkUtils';
import {
  escapeESReservedCharacters,
  getEncodedFqn,
  removeOuterEscapes,
} from '../StringUtils';
import { getUserRoleRefs } from '../UserRoleUtils';
import { isSystemClassificationTagFqn } from './CSV.utils';
import {
  convertCustomPropertyStringToEntityExtension,
  convertEntityExtensionToCustomPropertyString,
  formatHyperlinkCell,
  getCustomPropertyEntityType,
} from './CSVPureUtils';
import entityBulkEditConfigClassBase from './EntityBulkEditConfigClassBase';

export interface CSVEditorOptions {
  usePlainTextEditor?: boolean;
  /**
   * Reports the live rendered height of a multi-select editor (tags / glossary)
   * so the grid row can grow while the cell is being edited. Called with `null`
   * when the editor unmounts to reset the row back to its content-based height.
   */
  onEditCellHeightChange?: (rowIdx: number, height: number | null) => void;
}

const EDIT_CELL_HEIGHT_BUFFER = 8;

/**
 * Observes an inline editor's container and reports its rendered height so the
 * enclosing grid row can grow to fit a growing multi-select input while editing.
 */
const useEditCellHeightReporter = (
  containerRef: RefObject<HTMLDivElement | null>,
  rowIdx: number,
  onEditCellHeightChange?: (rowIdx: number, height: number | null) => void
) => {
  useEffect(() => {
    const node = containerRef.current;
    if (!node || !onEditCellHeightChange) {
      return;
    }

    const report = () =>
      onEditCellHeightChange(
        rowIdx,
        node.offsetHeight + EDIT_CELL_HEIGHT_BUFFER
      );

    report();
    const observer = new ResizeObserver(report);
    observer.observe(node);

    return () => {
      observer.disconnect();
      onEditCellHeightChange(rowIdx, null);
    };
  }, [containerRef, rowIdx, onEditCellHeightChange]);
};

type CustomPropertyDefinition = NonNullable<Type['customProperties']>[number];

interface InlineDescriptionEditorProps {
  value: string;
  rowIdx: number;
  onCancel: () => void;
  onComplete: (value: string) => void;
  onEditCellHeightChange?: (rowIdx: number, height: number | null) => void;
}

interface InlineTextCellEditorProps {
  value: string;
  onCancel: () => void;
  onComplete: (value: string) => void;
}

const InlineTextCellEditor = ({
  value,
  onCancel,
  onComplete,
}: InlineTextCellEditorProps) => {
  const inputRef = useRef<HTMLInputElement | null>(null);
  const cancelledRef = useRef(false);
  const completedRef = useRef(false);
  const draftRef = useRef(value);
  const [draft, setDraft] = useState(value);

  useEffect(() => {
    const input = inputRef.current;

    if (!input) {
      return;
    }

    input.focus();
    input.setSelectionRange(value.length, value.length);
  }, [value]);

  useEffect(
    () => () => {
      if (
        !cancelledRef.current &&
        !completedRef.current &&
        draftRef.current !== value
      ) {
        const pendingDraft = draftRef.current;
        completedRef.current = true;
        queueMicrotask(() => onComplete(pendingDraft));
      }
    },
    [onComplete, value]
  );

  const handleComplete = (nextValue: string) => {
    completedRef.current = true;
    onComplete(nextValue);
  };

  const handleBlur = () => {
    if (cancelledRef.current) {
      return;
    }

    handleComplete(draftRef.current);
  };

  const handleChange = (nextValue: string) => {
    draftRef.current = nextValue;
    setDraft(nextValue);
  };

  const handleKeyDown = (event: KeyboardEvent<HTMLInputElement>) => {
    if (event.key === 'Escape') {
      event.preventDefault();
      cancelledRef.current = true;
      onCancel();

      return;
    }

    if (event.key === 'Enter') {
      event.preventDefault();
      handleComplete(draftRef.current);
    }
  };

  return (
    <KeyDownStopPropagationWrapper keys={['Enter', 'Escape', 'Tab']}>
      <input
        aria-label={t('label.edit')}
        className="bulk-edit-text-cell-editor"
        data-testid="bulk-edit-text-cell-editor"
        ref={inputRef}
        value={draft}
        onBlur={handleBlur}
        onChange={(event) => handleChange(event.target.value)}
        onClick={(event) => event.stopPropagation()}
        onKeyDown={handleKeyDown}
        onMouseDown={(event) => event.stopPropagation()}
      />
    </KeyDownStopPropagationWrapper>
  );
};

const getInlineTextCellEditor =
  () =>
  ({
    row,
    onRowChange,
    onClose,
    column,
  }: RenderEditCellProps<Record<string, unknown>, unknown>) => {
    const value = String(row[column.key] ?? '');
    const handleComplete = (nextValue: string) => {
      if (nextValue === value) {
        onClose(false);

        return;
      }

      onRowChange({ ...row, [column.key]: nextValue }, true);
      onClose(true);
    };

    return (
      <InlineTextCellEditor
        value={value}
        onCancel={() => onClose(false)}
        onComplete={handleComplete}
      />
    );
  };

const CUSTOM_PROPERTY_TYPE_REQUESTS = new Map<string, Promise<Type>>();

const getCustomPropertyType = (entityType: EntityType) => {
  const customPropertyEntityType = getCustomPropertyEntityType(entityType);
  const activeRequest = CUSTOM_PROPERTY_TYPE_REQUESTS.get(
    customPropertyEntityType
  );

  if (activeRequest) {
    return activeRequest;
  }

  const typePromise = getTypeByFQN(customPropertyEntityType).finally(() => {
    CUSTOM_PROPERTY_TYPE_REQUESTS.delete(customPropertyEntityType);
  });
  CUSTOM_PROPERTY_TYPE_REQUESTS.set(customPropertyEntityType, typePromise);

  return typePromise;
};

const isRecord = (value: unknown): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null && !Array.isArray(value);

const getCustomPropertyConfigValues = (config?: string[] | Config | string) => {
  if (Array.isArray(config)) {
    return config;
  }

  if (isRecord(config) && Array.isArray(config.values)) {
    return config.values.map(String);
  }

  if (typeof config === 'string' && config.trim()) {
    return config.split(',').map((value) => value.trim());
  }

  return [];
};

const isCustomPropertyValueSet = (value: ExtensionDataTypes | undefined) => {
  if (value === undefined || value === null || value === '') {
    return false;
  }

  if (Array.isArray(value)) {
    return value.length > 0;
  }

  if (isRecord(value)) {
    return Object.values(value).some((item) => {
      if (Array.isArray(item)) {
        return item.length > 0;
      }

      return item !== undefined && item !== null && item !== '';
    });
  }

  return true;
};

const getCleanCustomPropertyDraft = (draft: ExtensionDataProps) =>
  Object.entries(draft).reduce<ExtensionDataProps>((acc, [key, value]) => {
    if (isCustomPropertyValueSet(value)) {
      acc[key] = value;
    }

    return acc;
  }, {});

const getCustomPropertyValueAsString = (
  value: ExtensionDataTypes | undefined
): string => {
  if (value === undefined || value === null) {
    return '';
  }

  if (Array.isArray(value)) {
    return value.map(getCustomPropertyValueAsString).join(', ');
  }

  if (isRecord(value)) {
    if ('fullyQualifiedName' in value) {
      return String(value.fullyQualifiedName ?? '');
    }

    // A hyperlink is edited in its cell form, URL|display text, not as JSON.
    if ('url' in value) {
      return formatHyperlinkCell(value as ExtensionDataTypes);
    }

    return JSON.stringify(value);
  }

  return String(value);
};

const getCustomPropertyEnumValues = (value: ExtensionDataTypes | undefined) => {
  if (Array.isArray(value)) {
    return value.map(String);
  }

  if (value === undefined || value === null || value === '') {
    return [];
  }

  return [String(value)];
};

const isCustomPropertyEnumMultiSelect = (
  customProperty: CustomPropertyDefinition
) => {
  const config = customProperty.customPropertyConfig?.config;

  return isRecord(config) && Boolean(config.multiSelect);
};

type CsvEntityReference = Omit<EntityReference, 'id'> & { id?: string };

const isEntityReferenceValue = (
  value: unknown
): value is CsvEntityReference => {
  if (!isRecord(value) || typeof value.type !== 'string') {
    return false;
  }

  const validStrings = [
    'id',
    'name',
    'fullyQualifiedName',
    'displayName',
    'description',
    'href',
  ].every((key) => value[key] === undefined || typeof value[key] === 'string');
  const validFlags = ['deleted', 'inherited'].every(
    (key) => value[key] === undefined || typeof value[key] === 'boolean'
  );

  return (
    validStrings &&
    validFlags &&
    Boolean(value.fullyQualifiedName ?? value.name ?? value.id)
  );
};

const getEntityReferenceOptionValue = (reference: CsvEntityReference) =>
  reference.fullyQualifiedName ?? reference.name ?? reference.id ?? '';

const getEntityReferenceOption = (
  reference: CsvEntityReference
): DataAssetOption => {
  const label = getEntityName(reference);
  const value = getEntityReferenceOptionValue(reference);

  return {
    displayName: label,
    label,
    name: reference.name,
    reference: { ...reference, id: reference.id ?? value },
    value,
  };
};

const getEntityReferenceInitialOptions = (
  value: ExtensionDataTypes | undefined
) => {
  const values: unknown[] = Array.isArray(value) ? value : [value];

  return values.filter(isEntityReferenceValue).map(getEntityReferenceOption);
};

const getEntityReferenceSelectValue = (
  value: ExtensionDataTypes | undefined
) => {
  if (Array.isArray(value)) {
    const references: unknown[] = value;

    return references
      .filter(isEntityReferenceValue)
      .map(getEntityReferenceOptionValue);
  }

  if (isEntityReferenceValue(value)) {
    return getEntityReferenceOptionValue(value);
  }

  return undefined;
};

const BULK_EDIT_PICKER_WIDTH = 340;

const getBulkEditFloatingEditorPosition = (
  trigger: HTMLElement,
  width = BULK_EDIT_PICKER_WIDTH
): CSSProperties => {
  const rect = trigger.getBoundingClientRect();
  const viewportGap = 8;
  const triggerGap = 4;
  const viewportWidth = window.innerWidth;
  const viewportHeight = window.innerHeight;
  const editorWidth = Math.min(width, viewportWidth - viewportGap * 2);
  const spaceBelow = viewportHeight - rect.bottom;
  const spaceAbove = rect.top;
  const openUp = spaceBelow < 240 && spaceAbove > spaceBelow;
  const maxHeight = Math.max(
    160,
    Math.min(340, (openUp ? spaceAbove : spaceBelow) - viewportGap - triggerGap)
  );
  const left = Math.max(
    viewportGap,
    Math.min(rect.left, viewportWidth - editorWidth - viewportGap)
  );

  return {
    bottom: openUp ? viewportHeight - rect.top + triggerGap : 'auto',
    left,
    maxHeight,
    position: 'fixed',
    top: openUp ? 'auto' : rect.bottom + triggerGap,
    width: editorWidth,
  };
};

interface InlineCustomPropertiesEditorProps {
  entityType: EntityType;
  value: string;
  onCancel: () => void;
  onComplete: (value: string) => void;
}

type BulkEditPickerColumn =
  | 'domains'
  | 'dataProducts'
  | 'tags'
  | 'glossaryTerms'
  | 'owners'
  | 'owner'
  | 'reviewers'
  | 'relatedMetrics';

type BulkEditPickerOptionType =
  | 'domain'
  | 'dataProduct'
  | 'tag'
  | 'glossary'
  | 'user'
  | 'team'
  | 'metric';

interface BulkEditPickerOption {
  avatarLabel?: string;
  avatarStyle?: CSSProperties;
  color?: string;
  description?: string;
  kind: BulkEditPickerOptionType;
  label: string;
  value: string;
}

interface BulkEditPickerOptionInput {
  avatarLabel?: string;
  avatarStyle?: CSSProperties;
  color?: string;
  description?: string;
  displayName?: string;
  fullyQualifiedName?: string;
  kind: BulkEditPickerOptionType;
  name?: string;
  value?: string;
}

interface BulkEditPickerConfig {
  actionPath: string;
  actionStyle: 'primary' | 'secondary';
  description: string;
  emptyIcon: ReactNode;
  emptyTitle: string;
  hint?: string;
  placeholder: string;
  primaryActionLabel: string;
  searchPlaceholder: string;
  secondaryActionLabel?: string;
  secondaryActionPath?: string;
  title: string;
}

interface InlineBulkEditReferencePickerEditorProps {
  columnKey: BulkEditPickerColumn;
  includeTeams?: boolean;
  value: string;
  onCancel: () => void;
  onComplete: (value: string) => void;
}

const getBulkEditPickerValues = (value: string) =>
  value
    ? value
        .split(';')
        .map((item) => removeOuterEscapes(item.trim()))
        .filter(Boolean)
    : [];

const BULK_EDIT_AVATAR_STYLES = [
  { backgroundColor: '#fee4e2', color: '#b42318' },
  { backgroundColor: '#dcfae6', color: '#067647' },
  { backgroundColor: '#eef4ff', color: '#3538cd' },
  { backgroundColor: '#fef6ee', color: '#b93815' },
  { backgroundColor: '#f4f3ff', color: '#5925dc' },
  { backgroundColor: '#e0f2fe', color: '#026aa2' },
];

const getBulkEditAvatarInitials = (label: string) => {
  const parts = label.replace(/[_-]/g, ' ').split(/\s+/).filter(Boolean);

  if (parts.length > 1) {
    return parts
      .slice(0, 2)
      .map((part) => part.charAt(0).toUpperCase())
      .join('');
  }

  return label.slice(0, 2).toUpperCase();
};

const getBulkEditAvatarStyle = (seed: string): CSSProperties => {
  const index = Array.from(seed).reduce(
    (sum, char) => sum + char.charCodeAt(0),
    0
  );

  return BULK_EDIT_AVATAR_STYLES[index % BULK_EDIT_AVATAR_STYLES.length];
};

const getBulkEditPickerOption = ({
  avatarLabel,
  avatarStyle,
  color,
  description,
  displayName,
  fullyQualifiedName,
  kind,
  name,
  value,
}: BulkEditPickerOptionInput): BulkEditPickerOption | undefined => {
  const optionValue = value ?? fullyQualifiedName ?? name;

  if (!optionValue) {
    return undefined;
  }

  const label = displayName ?? name ?? optionValue;

  return {
    avatarLabel,
    avatarStyle,
    color,
    description,
    kind,
    label,
    value: optionValue,
  };
};

const getBulkEditOptionContext = (entity: string, context?: string) =>
  context
    ? t('message.bulk-edit-picker-option-context', { context, entity })
    : entity;

const getBulkEditTagFqn = (tag: Tag) =>
  tag.fullyQualifiedName ??
  [tag.classification?.name, tag.name].filter(Boolean).join('.');

const getBulkEditGlossaryTermHierarchyLabel = (
  glossaryTerm: Awaited<ReturnType<typeof getGlossaryTerms>>['data'][number]
) => {
  const fallback =
    glossaryTerm.displayName ??
    glossaryTerm.name ??
    glossaryTerm.fullyQualifiedName;

  if (!glossaryTerm.fullyQualifiedName) {
    return fallback;
  }

  try {
    const hierarchy = Fqn.split(glossaryTerm.fullyQualifiedName).filter(
      Boolean
    );

    return hierarchy.length > 1 ? hierarchy.join(' / ') : fallback;
  } catch {
    return fallback;
  }
};

const getFirstEntityName = (
  refs?: Array<{ displayName?: string; name?: string }>
) => refs?.map(getEntityName).filter(Boolean)[0];

const getBulkEditUserDescription = (
  user: ReturnType<typeof formatUsersResponse>[number]
) => {
  const role = getFirstEntityName(
    getUserRoleRefs(user, t('label.admin-superuser'))
  );
  const team = getFirstEntityName(user.teams);

  if (role && team) {
    return getBulkEditOptionContext(role, team);
  }

  return role ?? team ?? user.email;
};

const loadBulkEditUserOptions = async (
  searchText: string,
  includeTeams: boolean
) => {
  const usersPromise = searchQuery({
    pageNumber: 1,
    pageSize: PAGE_SIZE_MEDIUM,
    query: searchText,
    queryFilter: getTermQuery({ isBot: 'false' }),
    searchIndex: SearchIndex.USER,
    sortField: 'displayName.keyword',
    sortOrder: 'asc',
  });
  const teamsPromise = includeTeams
    ? searchQuery({
        pageNumber: 1,
        pageSize: PAGE_SIZE_MEDIUM,
        query: searchText,
        queryFilter: getTermQuery({}, 'must', undefined, {
          matchTerms: { teamType: 'Group' },
        }),
        searchIndex: SearchIndex.TEAM,
        sortField: 'displayName.keyword',
        sortOrder: 'asc',
      })
    : Promise.resolve(undefined);

  const [usersResponse, teamsResponse] = await Promise.all([
    usersPromise,
    teamsPromise,
  ]);

  const users = formatUsersResponse(usersResponse.hits.hits)
    .map((user) => {
      const label = getEntityName(user);

      return getBulkEditPickerOption({
        avatarLabel: getBulkEditAvatarInitials(label),
        avatarStyle: getBulkEditAvatarStyle(label),
        description: getBulkEditUserDescription(user),
        displayName: user.displayName,
        kind: 'user',
        name: user.name,
        value: `${EntityType.USER}:${user.name}`,
      });
    })
    .filter((option): option is BulkEditPickerOption => Boolean(option));
  const teams =
    teamsResponse === undefined
      ? []
      : formatTeamsResponse(teamsResponse.hits.hits)
          .map((team) => {
            const label = getEntityName(team);

            return getBulkEditPickerOption({
              avatarLabel: getBulkEditAvatarInitials(label),
              avatarStyle: getBulkEditAvatarStyle(label),
              description: t('label.team'),
              displayName: team.displayName,
              kind: 'team',
              name: team.name,
              value: `${EntityType.TEAM}:${team.name}`,
            });
          })
          .filter((option): option is BulkEditPickerOption => Boolean(option));

  return [...users, ...teams];
};

const getFilteredBulkEditPickerOptions = (
  options: BulkEditPickerOption[],
  searchText: string
) => {
  if (!searchText.trim()) {
    return options;
  }

  const normalizedSearchText = searchText.trim().toLowerCase();

  return options.filter(
    (option) =>
      option.label.toLowerCase().includes(normalizedSearchText) ||
      option.value.toLowerCase().includes(normalizedSearchText) ||
      Boolean(option.description?.toLowerCase().includes(normalizedSearchText))
  );
};

const loadBulkEditDomainOptions = async (searchText: string) => {
  const response = await getDomainList({ limit: 50 });

  return getFilteredBulkEditPickerOptions(
    response.data
      .map((domain) =>
        getBulkEditPickerOption({
          color: domain.style?.color,
          description: getBulkEditOptionContext(t('label.domain')),
          displayName: domain.displayName,
          fullyQualifiedName: domain.fullyQualifiedName,
          kind: 'domain',
          name: domain.name,
        })
      )
      .filter((option): option is BulkEditPickerOption => Boolean(option)),
    searchText
  );
};

const loadBulkEditDataProductOptions = async (searchText: string) => {
  const response = await fetchDataProductsElasticSearch(searchText, [], 1);

  return response.data
    .map(({ value }) =>
      getBulkEditPickerOption({
        color: value.style?.color,
        description: getBulkEditOptionContext(t('label.data-product')),
        displayName: value.displayName,
        fullyQualifiedName: value.fullyQualifiedName,
        kind: 'dataProduct',
        name: value.name,
      })
    )
    .filter((option): option is BulkEditPickerOption => Boolean(option));
};

const loadBulkEditTagOptions = async (searchText: string) => {
  // Search the catalog rather than filtering only the first page of tags.
  const tags = searchText.trim()
    ? (
        await searchQuery({
          pageNumber: 1,
          pageSize: PAGE_SIZE_LARGE,
          query: `*${getEncodedFqn(escapeESReservedCharacters(searchText))}*`,
          queryFilter: getTermQuery({ disabled: 'false' }),
          searchIndex: SearchIndex.TAG,
        })
      ).hits.hits.map(({ _source }) => _source)
    : (await getTags({ disabled: false, limit: PAGE_SIZE_LARGE })).data;

  return tags
    .filter((tag) => !isSystemClassificationTagFqn(getBulkEditTagFqn(tag)))
    .map((tag) =>
      getBulkEditPickerOption({
        color: tag.style?.color,
        description: tag.description,
        displayName: tag.displayName,
        fullyQualifiedName: tag.fullyQualifiedName,
        kind: 'tag',
        name: tag.name,
      })
    )
    .filter((option): option is BulkEditPickerOption => Boolean(option));
};

const loadBulkEditGlossaryTermOptions = async (searchText: string) => {
  const [glossaries, glossaryTerms] = await Promise.all([
    getGlossariesList({ limit: 1 }),
    getGlossaryTerms({ limit: 50 }),
  ]);

  if (!glossaries.data.length && !glossaryTerms.data.length) {
    return [];
  }

  return getFilteredBulkEditPickerOptions(
    glossaryTerms.data
      .map((glossaryTerm) =>
        getBulkEditPickerOption({
          color: glossaryTerm.style?.color,
          description: getBulkEditOptionContext(
            t('label.glossary'),
            getEntityName(glossaryTerm.glossary)
          ),
          displayName: getBulkEditGlossaryTermHierarchyLabel(glossaryTerm),
          fullyQualifiedName: glossaryTerm.fullyQualifiedName,
          kind: 'glossary',
          name: glossaryTerm.name,
        })
      )
      .filter((option): option is BulkEditPickerOption => Boolean(option)),
    searchText
  );
};

const loadBulkEditRelatedMetricOptions = async (searchText: string) => {
  const response = await getMetrics({ fields: 'domains', limit: 50 });

  return getFilteredBulkEditPickerOptions(
    response.data
      .map((metric) =>
        getBulkEditPickerOption({
          description: getBulkEditOptionContext(
            t('label.metric'),
            metric.domains?.map(getEntityName).filter(Boolean).join(', ')
          ),
          displayName: metric.displayName,
          fullyQualifiedName: metric.fullyQualifiedName,
          kind: 'metric',
          name: metric.name,
        })
      )
      .filter((option): option is BulkEditPickerOption => Boolean(option)),
    searchText
  );
};

const BULK_EDIT_PICKER_LOADERS: Record<
  BulkEditPickerColumn,
  (searchText: string, includeTeams: boolean) => Promise<BulkEditPickerOption[]>
> = {
  owner: (searchText, includeTeams) =>
    loadBulkEditUserOptions(searchText, includeTeams),
  owners: (searchText, includeTeams) =>
    loadBulkEditUserOptions(searchText, includeTeams),
  reviewers: (searchText, includeTeams) =>
    loadBulkEditUserOptions(searchText, includeTeams),
  domains: (searchText) => loadBulkEditDomainOptions(searchText),
  dataProducts: (searchText) => loadBulkEditDataProductOptions(searchText),
  tags: (searchText) => loadBulkEditTagOptions(searchText),
  glossaryTerms: (searchText) => loadBulkEditGlossaryTermOptions(searchText),
  relatedMetrics: (searchText) => loadBulkEditRelatedMetricOptions(searchText),
};

const loadBulkEditPickerOptions = async (
  columnKey: BulkEditPickerColumn,
  searchText: string,
  includeTeams = false
) => BULK_EDIT_PICKER_LOADERS[columnKey]?.(searchText, includeTeams);

const serializeBulkEditPickerValues = (
  columnKey: BulkEditPickerColumn,
  values: string[]
) => {
  if (columnKey === 'domains') {
    return values.map((value) => `"${value.replace(/"/g, '""')}"`).join(';');
  }

  return values.join(';');
};

const getBulkEditPickerConfig = (
  columnKey: BulkEditPickerColumn
): BulkEditPickerConfig => {
  switch (columnKey) {
    case 'owner':
    case 'owners':
      return {
        actionPath: getSettingPath(GlobalSettingsMenuCategory.MEMBERS),
        actionStyle: 'secondary',
        description: t('message.bulk-edit-owners-empty-description'),
        emptyIcon: <Sliders02 size={20} />,
        emptyTitle: t('message.bulk-edit-no-owners-available'),
        placeholder: t('message.bulk-edit-owners-placeholder'),
        primaryActionLabel: t('message.bulk-edit-open-users-and-teams'),
        searchPlaceholder: t('message.bulk-edit-owners-search-placeholder'),
        title: t('label.owner-plural'),
      };

    case 'reviewers':
      return {
        actionPath: getSettingPath(
          GlobalSettingsMenuCategory.MEMBERS,
          GlobalSettingOptions.USERS
        ),
        actionStyle: 'secondary',
        description: t('message.bulk-edit-reviewers-empty-description'),
        emptyIcon: <Sliders02 size={20} />,
        emptyTitle: t('message.bulk-edit-no-reviewers-available'),
        placeholder: t('message.bulk-edit-reviewers-placeholder'),
        primaryActionLabel: t('message.bulk-edit-open-users'),
        searchPlaceholder: t('message.bulk-edit-reviewers-search-placeholder'),
        title: t('label.reviewer-plural'),
      };

    case 'domains':
      return {
        actionPath: ROUTES.DOMAIN,
        actionStyle: 'secondary',
        description: t('message.bulk-edit-domains-empty-description'),
        emptyIcon: <Globe02 size={20} />,
        emptyTitle: t('message.bulk-edit-no-domains-available'),
        hint: t('message.bulk-edit-domains-empty-hint'),
        placeholder: t('message.bulk-edit-domains-placeholder'),
        primaryActionLabel: t('message.bulk-edit-open-domains-settings'),
        searchPlaceholder: t('message.bulk-edit-domains-search-placeholder'),
        title: t('label.domain-plural'),
      };

    case 'dataProducts':
      return {
        actionPath: ROUTES.DATA_PRODUCT,
        actionStyle: 'secondary',
        description: t('message.bulk-edit-data-products-empty-description'),
        emptyIcon: <DataProduct size={20} />,
        emptyTitle: t('message.bulk-edit-no-data-products-available'),
        hint: t('message.bulk-edit-data-products-empty-hint'),
        placeholder: t('message.bulk-edit-data-products-placeholder'),
        primaryActionLabel: t('message.bulk-edit-open-data-products'),
        searchPlaceholder: t(
          'message.bulk-edit-data-products-search-placeholder'
        ),
        title: t('label.data-product-plural'),
      };

    case 'tags':
      return {
        actionPath: ROUTES.TAGS,
        actionStyle: 'primary',
        description: t('message.bulk-edit-tags-empty-description'),
        emptyIcon: <Tag01 size={20} />,
        emptyTitle: t('message.bulk-edit-no-tags-yet'),
        placeholder: t('message.bulk-edit-tags-placeholder'),
        primaryActionLabel: t('message.bulk-edit-create-a-tag'),
        searchPlaceholder: t('message.bulk-edit-tags-search-placeholder'),
        secondaryActionLabel: t('message.bulk-edit-manage-classifications'),
        secondaryActionPath: ROUTES.TAGS,
        title: t('label.tag-plural'),
      };

    case 'glossaryTerms':
      return {
        actionPath: ROUTES.GLOSSARY,
        actionStyle: 'primary',
        description: t('message.bulk-edit-glossary-terms-empty-description'),
        emptyIcon: <BookOpen02 size={20} />,
        emptyTitle: t('message.bulk-edit-no-glossary-terms-yet'),
        placeholder: t('message.bulk-edit-glossary-terms-placeholder'),
        primaryActionLabel: t('message.bulk-edit-create-glossary-term'),
        searchPlaceholder: t(
          'message.bulk-edit-glossary-terms-search-placeholder'
        ),
        secondaryActionLabel: t('message.bulk-edit-open-glossary'),
        secondaryActionPath: ROUTES.GLOSSARY,
        title: t('label.glossary-term-plural'),
      };

    case 'relatedMetrics':
      return {
        actionPath: ROUTES.METRICS,
        actionStyle: 'secondary',
        description: t('message.bulk-edit-related-metrics-empty-description'),
        emptyIcon: <Sliders02 size={20} />,
        emptyTitle: t('message.bulk-edit-no-related-metrics-available'),
        placeholder: t('message.bulk-edit-related-metrics-placeholder'),
        primaryActionLabel: t('message.bulk-edit-open-metrics'),
        searchPlaceholder: t(
          'message.bulk-edit-related-metrics-search-placeholder'
        ),
        title: t('label.related-metric-plural'),
      };
  }
};

// In AI mode settings live in the settings modal, not on a page: open it over
// the grid instead of a new tab, which would neither keep AI mode nor the edits.
const openBulkEditPickerPath = (path: string) => {
  const settingsHash = getSettingsHashForHref(path);
  if (settingsHash === undefined) {
    window.open(path, '_blank', 'noopener,noreferrer');
  } else {
    globalThis.location.hash = settingsHash;
  }
};

const renderBulkEditPickerOptionMarker = (option: BulkEditPickerOption) => {
  if (option.avatarLabel) {
    return (
      <span
        className={`bulk-edit-picker-option-avatar ${option.kind}`}
        style={option.avatarStyle}>
        {option.avatarLabel}
      </span>
    );
  }

  return (
    <span
      className={`bulk-edit-picker-option-swatch ${option.kind}`}
      style={option.color ? { backgroundColor: option.color } : undefined}
    />
  );
};

const InlineBulkEditReferencePickerEditor = ({
  columnKey,
  includeTeams = false,
  value,
  onCancel,
  onComplete,
}: InlineBulkEditReferencePickerEditorProps) => {
  const config = getBulkEditPickerConfig(columnKey);
  const [searchText, setSearchText] = useState('');
  const [options, setOptions] = useState<BulkEditPickerOption[]>([]);
  const [draft, setDraft] = useState(() => getBulkEditPickerValues(value));
  const [isLoading, setIsLoading] = useState(true);
  const triggerRef = useRef<HTMLDivElement>(null);
  const editorRef = useRef<HTMLDivElement>(null);
  const [editorPosition, setEditorPosition] = useState<CSSProperties>({
    left: 0,
    position: 'fixed',
    top: 0,
    visibility: 'hidden',
    width: BULK_EDIT_PICKER_WIDTH,
  });

  useEffect(() => {
    let isMounted = true;
    setIsLoading(true);

    loadBulkEditPickerOptions(columnKey, searchText, includeTeams)
      .then((nextOptions) => {
        if (isMounted) {
          setOptions(nextOptions);
        }
      })
      .catch(() => {
        if (isMounted) {
          setOptions([]);
        }
      })
      .finally(() => {
        if (isMounted) {
          setIsLoading(false);
        }
      });

    return () => {
      isMounted = false;
    };
  }, [columnKey, includeTeams, searchText]);

  useEffect(() => {
    const updatePosition = () => {
      if (!triggerRef.current) {
        return;
      }

      setEditorPosition(getBulkEditFloatingEditorPosition(triggerRef.current));
    };

    updatePosition();
    window.addEventListener('resize', updatePosition);
    window.addEventListener('scroll', updatePosition, {
      capture: true,
      passive: true,
    });

    return () => {
      window.removeEventListener('resize', updatePosition);
      window.removeEventListener('scroll', updatePosition, true);
    };
  }, []);

  useEffect(() => {
    const handleMouseDown = (event: globalThis.MouseEvent) => {
      const target = event.target as Node;

      if (
        triggerRef.current?.contains(target) ||
        editorRef.current?.contains(target)
      ) {
        return;
      }

      onCancel();
    };

    document.addEventListener('mousedown', handleMouseDown);

    return () => document.removeEventListener('mousedown', handleMouseDown);
  }, [onCancel]);

  const selectedSet = useMemo(() => new Set(draft), [draft]);
  const hasOptions = options.length > 0;
  // A draft can outlive a search with no matches; keep Update reachable.
  const showFooter = options.length + draft.length > 0;

  const handleToggleOption = (option: BulkEditPickerOption) => {
    setDraft((previous) =>
      previous.includes(option.value)
        ? previous.filter((item) => item !== option.value)
        : [...previous, option.value]
    );
  };

  const handleComplete = () =>
    onComplete(serializeBulkEditPickerValues(columnKey, draft));
  const handleClearAll = () => setDraft([]);

  const optionsOrEmptyContent = hasOptions ? (
    <div className="bulk-edit-picker-option-list">
      {options.map((option) => {
        const isSelected = selectedSet.has(option.value);

        return (
          <button
            className={`bulk-edit-picker-option${
              isSelected ? ' selected' : ''
            }`}
            data-testid={`bulk-edit-picker-option-${option.value}`}
            key={option.value}
            type="button"
            onClick={() => handleToggleOption(option)}>
            {renderBulkEditPickerOptionMarker(option)}
            <span className="bulk-edit-picker-option-meta">
              <span className="bulk-edit-picker-option-label">
                {option.label}
              </span>
              {option.description && (
                <span className="bulk-edit-picker-option-value">
                  {option.description}
                </span>
              )}
            </span>
            {isSelected && <Check size={18} />}
          </button>
        );
      })}
    </div>
  ) : (
    <div className="bulk-edit-picker-empty-state">
      <div className={`bulk-edit-picker-empty-icon ${config.actionStyle}`}>
        {config.emptyIcon}
      </div>
      <div className="bulk-edit-picker-empty-title">{config.emptyTitle}</div>
      <div className="bulk-edit-picker-empty-description">
        {config.description}
      </div>
      <button
        className={`bulk-edit-picker-empty-action ${config.actionStyle}`}
        type="button"
        onClick={() => openBulkEditPickerPath(config.actionPath)}>
        {config.actionStyle === 'primary' ? (
          <Plus size={14} />
        ) : (
          <ArrowUpRight size={14} />
        )}
        <span>{config.primaryActionLabel}</span>
      </button>
      {config.secondaryActionLabel && config.secondaryActionPath && (
        <button
          className="bulk-edit-picker-empty-secondary-action"
          type="button"
          onClick={() =>
            openBulkEditPickerPath(config.secondaryActionPath ?? '')
          }>
          <span>{config.secondaryActionLabel}</span>
          <ArrowUpRight size={14} />
        </button>
      )}
      {config.hint && (
        <span className="bulk-edit-picker-empty-hint">{config.hint}</span>
      )}
    </div>
  );

  const editor = (
    <KeyDownStopPropagationWrapper>
      <div
        className="bulk-edit-picker-editor"
        data-testid={`bulk-edit-${columnKey}-picker-editor`}
        ref={editorRef}
        role="presentation"
        style={editorPosition}
        onClick={(event) => event.stopPropagation()}
        onMouseDown={(event) => event.stopPropagation()}>
        <div className="bulk-edit-picker-body-card">
          <div className="bulk-edit-picker-search">
            <Search size={14} />
            <input
              // eslint-disable-next-line jsx-a11y/no-autofocus -- focus the search input when the picker opens
              autoFocus
              aria-label={config.searchPlaceholder}
              autoComplete="off"
              placeholder={config.searchPlaceholder}
              value={searchText}
              onChange={(event) => setSearchText(event.target.value)}
            />
          </div>
          <div className="bulk-edit-picker-content">
            {isLoading ? (
              <span className="bulk-edit-picker-loading">
                {t('label.loading')}
              </span>
            ) : (
              optionsOrEmptyContent
            )}
          </div>
          {showFooter && (
            <div className="bulk-edit-picker-footer">
              <button
                className="bulk-edit-picker-clear"
                disabled={!draft.length}
                type="button"
                onClick={handleClearAll}>
                {t('label.clear-all')}
              </button>
              <div className="bulk-edit-picker-actions">
                <button
                  className="bulk-edit-picker-cancel"
                  type="button"
                  onClick={onCancel}>
                  {t('label.cancel')}
                </button>
                <button
                  className="bulk-edit-picker-update"
                  type="button"
                  onClick={handleComplete}>
                  {t('label.update')}
                </button>
              </div>
            </div>
          )}
        </div>
      </div>
    </KeyDownStopPropagationWrapper>
  );

  return (
    <>
      <div
        className="bulk-edit-custom-property-cell-trigger"
        data-testid={`bulk-edit-${columnKey}-cell-trigger`}
        ref={triggerRef}
        role="presentation"
        onClick={(event) => event.stopPropagation()}
        onMouseDown={(event) => event.stopPropagation()}>
        {value ? (
          <CsvCellPreview column={columnKey} value={value} />
        ) : (
          <span className="bulk-edit-custom-property-placeholder">
            {config.placeholder}
          </span>
        )}
      </div>
      {typeof document === 'undefined'
        ? editor
        : createPortal(editor, document.body)}
    </>
  );
};

const getInlineBulkEditReferencePickerEditor =
  (
    columnKey: BulkEditPickerColumn,
    pickerOptions: Pick<
      InlineBulkEditReferencePickerEditorProps,
      'includeTeams'
    > = {}
  ) =>
  ({
    row,
    onRowChange,
    onClose,
    column,
  }: RenderEditCellProps<Record<string, unknown>, unknown>) => {
    const value = String(row[column.key] ?? '');
    // eslint-disable-next-line sonarjs/no-identical-functions -- distinct editor closure
    const handleComplete = (nextValue: string) => {
      if (nextValue === value) {
        onClose(false);

        return;
      }

      onRowChange({ ...row, [column.key]: nextValue }, true);
      onClose(true);
    };

    return (
      <InlineBulkEditReferencePickerEditor
        columnKey={columnKey}
        includeTeams={pickerOptions.includeTeams}
        value={value}
        onCancel={() => onClose(false)}
        onComplete={handleComplete}
      />
    );
  };

const InlineCustomPropertiesEditor = ({
  entityType,
  value,
  onCancel,
  onComplete,
}: InlineCustomPropertiesEditorProps) => {
  const [isLoading, setIsLoading] = useState(true);
  const [customPropertyType, setCustomPropertyType] = useState<Type>();
  const [draft, setDraft] = useState<ExtensionDataProps>({});
  const triggerRef = useRef<HTMLDivElement>(null);
  const editorRef = useRef<HTMLDivElement>(null);
  const [editorPosition, setEditorPosition] = useState<CSSProperties>({
    left: 0,
    position: 'fixed',
    top: 0,
    visibility: 'hidden',
    width: BULK_EDIT_PICKER_WIDTH,
  });

  useEffect(() => {
    let isMounted = true;
    setIsLoading(true);

    getCustomPropertyType(entityType)
      .then((type) => {
        if (!isMounted) {
          return;
        }

        setCustomPropertyType(type);
        setDraft(convertCustomPropertyStringToEntityExtension(value, type));
      })
      .catch(() => undefined)
      .finally(() => {
        if (isMounted) {
          setIsLoading(false);
        }
      });

    return () => {
      isMounted = false;
    };
  }, [entityType, value]);

  useEffect(() => {
    // eslint-disable-next-line sonarjs/no-identical-functions -- distinct effect closure; extraction would cross scopes
    const updatePosition = () => {
      if (!triggerRef.current) {
        return;
      }

      setEditorPosition(getBulkEditFloatingEditorPosition(triggerRef.current));
    };

    updatePosition();
    window.addEventListener('resize', updatePosition);
    window.addEventListener('scroll', updatePosition, {
      capture: true,
      passive: true,
    });

    return () => {
      window.removeEventListener('resize', updatePosition);
      window.removeEventListener('scroll', updatePosition, true);
    };
  }, []);

  useEffect(() => {
    const handleMouseDown = (event: globalThis.MouseEvent) => {
      const target = event.target as Node;

      // Select dropdowns portal to document.body, outside the editor.
      if (
        triggerRef.current?.contains(target) ||
        editorRef.current?.contains(target) ||
        (target as Element).closest?.(
          '.bulk-edit-custom-property-select-dropdown'
        )
      ) {
        return;
      }

      onCancel();
    };

    document.addEventListener('mousedown', handleMouseDown);

    return () => document.removeEventListener('mousedown', handleMouseDown);
  }, [onCancel]);

  const customProperties = customPropertyType?.customProperties ?? [];
  const cleanDraft = useMemo(() => getCleanCustomPropertyDraft(draft), [draft]);
  const setCount = Object.keys(cleanDraft).length;
  const setLabel =
    t('label.is-set').toLowerCase().split(/\s+/).pop() ??
    t('label.is-set').toLowerCase();

  const handleUpdateDraft = (key: string, nextValue: ExtensionDataTypes) => {
    setDraft((prev) => ({
      ...prev,
      [key]: nextValue,
    }));
  };

  const handleClearAll = () => setDraft({});

  const handleOpenCustomPropertySettings = () => {
    window.open(
      getSettingsLink(
        getSettingPath(
          GlobalSettingsMenuCategory.CUSTOM_PROPERTIES,
          getSettingOptionByEntityType(entityType)
        )
      ),
      '_blank',
      'noopener,noreferrer'
    );
  };

  const handleComplete = () => {
    onComplete(
      convertEntityExtensionToCustomPropertyString(
        cleanDraft,
        customPropertyType
      ) ?? ''
    );
  };

  const renderEnumField = (
    customProperty: CustomPropertyDefinition,
    propertyValue: ExtensionDataTypes | undefined
  ) => {
    const enumValues = getCustomPropertyConfigValues(
      customProperty.customPropertyConfig?.config
    );
    const selectedValues = getCustomPropertyEnumValues(propertyValue);
    const isMultiSelect = isCustomPropertyEnumMultiSelect(customProperty);
    const items = enumValues.map((option) => ({ id: option, label: option }));

    // Single-value enums need to swap one value for another, which a chip
    // Autocomplete refuses while it holds a value; a Select replaces natively.
    if (!isMultiSelect) {
      const selectedValue = selectedValues[0] ?? null;

      return (
        <Box align="center" gap={1}>
          <Select
            aria-label={getEntityName(customProperty)}
            className="bulk-edit-custom-property-enum-select tw:flex-1"
            data-testid={`${customProperty.name}-enum-select`}
            items={items}
            placeholder={t('label.enum-value-plural')}
            popoverClassName="bulk-edit-custom-property-select-dropdown"
            value={selectedValue}
            onChange={(key) =>
              handleUpdateDraft(
                customProperty.name,
                key === null ? [] : [String(key)]
              )
            }>
            {(item) => <Select.Item id={item.id} label={item.label} />}
          </Select>
          {selectedValue && (
            <ButtonUtility
              aria-label={t('label.clear')}
              data-testid={`${customProperty.name}-enum-clear`}
              icon={XClose}
              size="xs"
              onClick={() => handleUpdateDraft(customProperty.name, [])}
            />
          )}
        </Box>
      );
    }

    const handleInserted = (key: Key) =>
      handleUpdateDraft(customProperty.name, [
        ...new Set([...selectedValues, String(key)]),
      ]);

    const handleCleared = (key: Key) =>
      handleUpdateDraft(
        customProperty.name,
        selectedValues.filter((value) => value !== String(key))
      );

    return (
      <Autocomplete
        multiple
        aria-label={getEntityName(customProperty)}
        className="bulk-edit-custom-property-enum-select"
        data-testid={`${customProperty.name}-enum-select`}
        items={items}
        placeholder={t('label.enum-value-plural')}
        popoverClassName="bulk-edit-custom-property-select-dropdown"
        selectedItems={items.filter((item) => selectedValues.includes(item.id))}
        onItemCleared={handleCleared}
        onItemInserted={handleInserted}>
        {(item) => <Autocomplete.Item id={item.id} label={item.label} />}
      </Autocomplete>
    );
  };

  const renderReferenceField = (
    customProperty: CustomPropertyDefinition,
    propertyValue: ExtensionDataTypes | undefined,
    isReferenceList: boolean
  ) => {
    const initialOptions = getEntityReferenceInitialOptions(propertyValue);

    const handleReferenceChange = (
      option?: DataAssetOption | DataAssetOption[]
    ) => {
      if (Array.isArray(option)) {
        handleUpdateDraft(
          customProperty.name,
          option.map((item) => item.reference)
        );

        return;
      }

      handleUpdateDraft(
        customProperty.name,
        option?.reference ?? (isReferenceList ? [] : '')
      );
    };

    return (
      <DataAssetAsyncSelectList
        initialOptions={initialOptions}
        multiple={isReferenceList}
        placeholder={
          isReferenceList
            ? t('label.entity-reference-plural')
            : t('label.entity-reference')
        }
        popoverClassName="bulk-edit-custom-property-select-dropdown"
        searchIndex={getCustomPropertyReferenceSearchIndex(customProperty)}
        value={getEntityReferenceSelectValue(propertyValue)}
        onChange={handleReferenceChange}
      />
    );
  };

  const renderTimeIntervalField = (
    customProperty: CustomPropertyDefinition,
    propertyValue: ExtensionDataTypes | undefined
  ) => {
    const interval = (isRecord(propertyValue) ? propertyValue : {}) as Partial<{
      start: number;
      end: number;
    }>;

    return (
      <div className="bulk-edit-custom-property-time-interval">
        <input
          aria-label={t('label.start')}
          className="bulk-edit-custom-property-input"
          placeholder={t('label.start')}
          type="number"
          value={String(interval.start ?? '')}
          onChange={(event) =>
            handleUpdateDraft(customProperty.name, {
              ...interval,
              start: Number(event.target.value),
            } as { start: number; end: number })
          }
        />
        <input
          aria-label={t('label.end')}
          className="bulk-edit-custom-property-input"
          placeholder={t('label.end')}
          type="number"
          value={String(interval.end ?? '')}
          onChange={(event) =>
            handleUpdateDraft(customProperty.name, {
              ...interval,
              end: Number(event.target.value),
            } as { start: number; end: number })
          }
        />
      </div>
    );
  };

  const renderField = (customProperty: CustomPropertyDefinition) => {
    const propertyType = customProperty.propertyType.name ?? '';
    const propertyValue = draft[customProperty.name];

    if (propertyType === 'enum') {
      return renderEnumField(customProperty, propertyValue);
    }

    if (
      propertyType === 'entityReference' ||
      propertyType === 'entityReferenceList'
    ) {
      return renderReferenceField(
        customProperty,
        propertyValue,
        propertyType === 'entityReferenceList'
      );
    }

    if (propertyType === 'markdown' || propertyType === 'sqlQuery') {
      return (
        <textarea
          aria-label={customProperty.name}
          className="bulk-edit-custom-property-input"
          rows={2}
          value={getCustomPropertyValueAsString(propertyValue)}
          onChange={(event) =>
            handleUpdateDraft(customProperty.name, event.target.value)
          }
        />
      );
    }

    if (propertyType === 'timeInterval') {
      return renderTimeIntervalField(customProperty, propertyValue);
    }

    return (
      <input
        aria-label={customProperty.name}
        className="bulk-edit-custom-property-input"
        type={['integer', 'number'].includes(propertyType) ? 'number' : 'text'}
        value={getCustomPropertyValueAsString(propertyValue)}
        onChange={(event) =>
          handleUpdateDraft(customProperty.name, event.target.value)
        }
      />
    );
  };

  const hasNoCustomPropertyDefinitions =
    !isLoading && customProperties.length === 0;
  const customPropertyEntityLabel =
    entityType === EntityType.METRIC
      ? t('label.metric-plural')
      : startCase(entityType);

  const editor = (
    <KeyDownStopPropagationWrapper>
      <div
        className={`bulk-edit-custom-property-editor${
          hasNoCustomPropertyDefinitions
            ? ' bulk-edit-custom-property-editor-empty'
            : ''
        }`}
        data-testid="bulk-edit-custom-property-editor"
        ref={editorRef}
        role="presentation"
        style={editorPosition}
        onClick={(event) => event.stopPropagation()}
        onMouseDown={(event) => event.stopPropagation()}>
        {hasNoCustomPropertyDefinitions ? (
          <div className="bulk-edit-custom-property-empty-card">
            <div className="bulk-edit-custom-property-empty-icon">
              <Sliders02 size={20} />
            </div>
            <div className="bulk-edit-custom-property-empty-title">
              {t('label.no-custom-properties-defined')}
            </div>
            <div className="bulk-edit-custom-property-empty-description">
              {t('message.custom-properties-defined-by-admins', {
                entity: customPropertyEntityLabel,
              })}
            </div>
            <button
              className="bulk-edit-custom-property-empty-action"
              type="button"
              onClick={handleOpenCustomPropertySettings}>
              <ArrowUpRight size={14} />
              <span>
                {t('label.add-a-entity', {
                  entity: t('label.custom-property').toLowerCase(),
                })}
              </span>
            </button>
            <span className="bulk-edit-custom-property-empty-hint">
              {t('label.admin-access-required')}
            </span>
          </div>
        ) : (
          <>
            <div className="bulk-edit-custom-property-editor-header">
              <span>{t('label.custom-property-plural')}</span>
              <span className="bulk-edit-custom-property-count">
                {`${setCount} ${t('label.of-lowercase')} ${
                  customProperties.length
                } ${setLabel}`}
              </span>
            </div>
            <div className="bulk-edit-custom-property-editor-body">
              {isLoading ? (
                <span className="csv-import-muted-text">
                  {t('label.loading')}
                </span>
              ) : (
                customProperties.map((customProperty) => {
                  const propertyLabel =
                    customProperty.displayName ||
                    startCase(customProperty.name);

                  return (
                    <div
                      className="bulk-edit-custom-property-field"
                      key={customProperty.name}>
                      <div className="bulk-edit-custom-property-label">
                        <span>{propertyLabel}</span>
                        <span className="bulk-edit-custom-property-type">
                          {getCustomPropertyTypeDisplayName(
                            customProperty.propertyType.name
                          )}
                        </span>
                      </div>
                      {renderField(customProperty)}
                    </div>
                  );
                })
              )}
            </div>
            <div className="bulk-edit-custom-property-editor-footer">
              <button
                className="bulk-edit-custom-property-clear"
                disabled={setCount === 0}
                type="button"
                onClick={handleClearAll}>
                {t('label.clear-entity', {
                  entity: t('label.all-lowercase'),
                })}
              </button>
              <div className="bulk-edit-custom-property-actions">
                <button
                  className="bulk-edit-custom-property-cancel"
                  type="button"
                  onClick={onCancel}>
                  {t('label.cancel')}
                </button>
                <button
                  className="bulk-edit-custom-property-update"
                  type="button"
                  onClick={handleComplete}>
                  {t('label.update')}
                </button>
              </div>
            </div>
          </>
        )}
      </div>
    </KeyDownStopPropagationWrapper>
  );

  return (
    <>
      <div
        className="bulk-edit-custom-property-cell-trigger"
        data-testid="bulk-edit-custom-property-cell-trigger"
        ref={triggerRef}
        role="presentation"
        onClick={(event) => event.stopPropagation()}
        onMouseDown={(event) => event.stopPropagation()}>
        {value ? (
          <CsvCellPreview column="extension" value={value} />
        ) : (
          <span className="bulk-edit-custom-property-placeholder">
            {t('label.add-entity', {
              entity: t('label.custom-property-plural').toLowerCase(),
            })}
          </span>
        )}
      </div>
      {typeof document === 'undefined'
        ? editor
        : createPortal(editor, document.body)}
    </>
  );
};

const getInlineCustomPropertiesEditor =
  (entityType: EntityType) =>
  ({
    row,
    onRowChange,
    onClose,
    column,
  }: RenderEditCellProps<Record<string, unknown>, unknown>) => {
    const value = String(row[column.key] ?? '');
    // eslint-disable-next-line sonarjs/no-identical-functions -- distinct editor closure
    const handleComplete = (nextValue: string) => {
      if (nextValue === value) {
        onClose(false);

        return;
      }

      onRowChange({ ...row, [column.key]: nextValue }, true);
      onClose(true);
    };

    return (
      <InlineCustomPropertiesEditor
        entityType={entityType}
        value={value}
        onCancel={() => onClose(false)}
        onComplete={handleComplete}
      />
    );
  };

const InlineDescriptionEditor = ({
  value,
  rowIdx,
  onCancel,
  onComplete,
  onEditCellHeightChange,
}: InlineDescriptionEditorProps) => {
  const textareaRef = useRef<HTMLTextAreaElement | null>(null);
  const containerRef = useRef<HTMLDivElement | null>(null);
  // The editor is taller than a grid row; growing the row keeps it from covering the next one.
  useEditCellHeightReporter(containerRef, rowIdx, onEditCellHeightChange);
  const [draft, setDraft] = useState(value);

  useEffect(() => {
    const textarea = textareaRef.current;

    if (!textarea) {
      return;
    }

    textarea.focus();
    textarea.setSelectionRange(value.length, value.length);
  }, [value]);

  const restoreSelection = (
    nextValue: string,
    selectionStart: number,
    selectionEnd = selectionStart
  ) => {
    setDraft(nextValue);
    requestAnimationFrame(() => {
      textareaRef.current?.focus();
      textareaRef.current?.setSelectionRange(selectionStart, selectionEnd);
    });
  };

  const handleToolbarMouseDown = (event: MouseEvent<HTMLButtonElement>) => {
    event.preventDefault();
  };

  const applyInlineFormat = (prefix: string, suffix = prefix) => {
    const textarea = textareaRef.current;
    const selectionStart = textarea?.selectionStart ?? draft.length;
    const selectionEnd = textarea?.selectionEnd ?? draft.length;
    const selectedText = draft.slice(selectionStart, selectionEnd);
    const nextValue = `${draft.slice(
      0,
      selectionStart
    )}${prefix}${selectedText}${suffix}${draft.slice(selectionEnd)}`;
    const cursorStart = selectionStart + prefix.length;
    const cursorEnd = cursorStart + selectedText.length;

    restoreSelection(nextValue, cursorStart, cursorEnd);
  };

  const applyLineFormat = (formatter: (index: number) => string) => {
    const textarea = textareaRef.current;
    const selectionStart = textarea?.selectionStart ?? draft.length;
    const selectionEnd = textarea?.selectionEnd ?? draft.length;
    const lineStart = draft.lastIndexOf('\n', selectionStart - 1) + 1;
    const nextBreakIndex = draft.indexOf('\n', selectionEnd);
    const lineEnd = nextBreakIndex === -1 ? draft.length : nextBreakIndex;
    const selectedBlock = draft.slice(lineStart, lineEnd);
    const nextBlock = selectedBlock
      .split('\n')
      .map(
        (line, index) =>
          `${formatter(index)}${line.replace(/^(\s*([-*]|\d+\.)\s+)/, '')}`
      )
      .join('\n');
    const nextValue = `${draft.slice(0, lineStart)}${nextBlock}${draft.slice(
      lineEnd
    )}`;

    restoreSelection(
      nextValue,
      selectionStart,
      selectionStart + nextBlock.length
    );
  };

  const clearFormatting = () => {
    const nextValue = draft
      .replace(/\*\*(.*?)\*\*/g, '$1')
      .replace(/_(.*?)_/g, '$1')
      .replace(/`([^`]+)`/g, '$1')
      .replace(/^\s*[-*]\s+/gm, '')
      .replace(/^\s*\d+\.\s+/gm, '');

    restoreSelection(nextValue, nextValue.length);
  };

  const handleBlur = (event: FocusEvent<HTMLDivElement>) => {
    const relatedTarget = event.relatedTarget;

    if (
      relatedTarget instanceof Node &&
      event.currentTarget.contains(relatedTarget)
    ) {
      return;
    }

    onComplete(draft);
  };

  const handleKeyDown = (event: KeyboardEvent) => {
    if (event.key === 'Escape') {
      event.preventDefault();
      onCancel();

      return;
    }

    if (event.key === 'Enter' && (event.metaKey || event.ctrlKey)) {
      event.preventDefault();
      onComplete(draft);
    }
  };

  return (
    <KeyDownStopPropagationWrapper keys={['Enter', 'Escape', 'Tab']}>
      <Box
        className="bulk-edit-description-editor tw:z-10 tw:gap-2.5 tw:px-3.5 tw:pt-2.5 tw:pb-3"
        data-testid="bulk-edit-description-editor"
        direction="col"
        ref={containerRef}
        role="presentation"
        onBlur={handleBlur}>
        <Box
          align="center"
          className="bulk-edit-description-editor-toolbar tw:pb-2"
          gap={1}>
          {[
            {
              label: 'label.bold',
              icon: Bold01,
              onClick: () => applyInlineFormat('**'),
            },
            {
              label: 'label.italic',
              icon: Italic01,
              onClick: () => applyInlineFormat('_'),
            },
            {
              label: 'label.bulleted-list',
              icon: List,
              onClick: () => applyLineFormat(() => '- '),
            },
            {
              label: 'label.numbered-list',
              icon: <span className="tw:text-xs tw:font-semibold">1.</span>,
              onClick: () => applyLineFormat((index) => `${index + 1}. `),
            },
            {
              label: 'label.code',
              icon: Code01,
              onClick: () => applyInlineFormat('`'),
            },
          ].map(({ label, icon, onClick }) => (
            <ButtonUtility
              icon={icon}
              key={label}
              size="lg"
              tooltip={t(label)}
              onClick={onClick}
              onMouseDown={handleToolbarMouseDown}
            />
          ))}
          <Divider className="tw:mx-2 tw:h-5" orientation="vertical" />
          <ButtonUtility
            icon={Type01}
            size="lg"
            tooltip={t('label.clear-formatting')}
            onClick={clearFormatting}
            onMouseDown={handleToolbarMouseDown}
          />
        </Box>
        <TextArea
          aria-label={t('label.description')}
          textAreaClassName="bulk-edit-description-editor-textarea"
          textAreaRef={textareaRef}
          value={draft}
          onChange={setDraft}
          onKeyDown={handleKeyDown}
        />
      </Box>
    </KeyDownStopPropagationWrapper>
  );
};

const ModalWithMarkdownEditor = withSuspenseFallback(
  lazy(() =>
    import(
      '../../components/Modals/ModalWithMarkdownEditor/ModalWithMarkdownEditor'
    ).then((m) => ({ default: m.ModalWithMarkdownEditor }))
  )
);

type CSVCellEditor =
  | ((
      props: RenderEditCellProps<Record<string, unknown>, unknown>
    ) => ReactNode)
  | undefined;

interface CSVEditorContext {
  column: string;
  entityType: EntityType;
  multipleOwner: {
    user: boolean;
    team: boolean;
  };
  options: CSVEditorOptions;
}

type CSVEditorFactory = (ctx: CSVEditorContext) => CSVCellEditor;

// Grid enum cells open their list straight away, like the inline editors
// beside them; the popover keeps the grid's custom-editor class so the
// grid's key handling leaves typing inside the list alone. Closing the list
// ends the edit: re-picking the current value fires no selection change, so
// without this the cell would stay in edit mode.
const renderGridEnumSelect = ({
  ariaLabel,
  options = [],
  testId,
  value,
  onChange,
  onDismiss,
}: {
  ariaLabel: string;
  options?: Array<{ label: string; value: string }>;
  testId: string;
  value: string;
  onChange: (value: string) => void;
  onDismiss: () => void;
}) => (
  <Select
    // eslint-disable-next-line jsx-a11y/no-autofocus -- focus the editor when the inline cell opens
    autoFocus
    defaultOpen
    aria-label={ariaLabel}
    className="react-grid-select-dropdown tw:w-full"
    data-testid={testId}
    items={options.map((option) => ({ id: option.value, label: option.label }))}
    // The list portals to <body>; it takes the cell's width (core default) with a floor, never
    // the page's width.
    popoverClassName="react-grid-select-dropdown tw:min-w-48"
    size="sm"
    value={value || null}
    // A cleared selection reports null; keep the cell empty rather than "null".
    onChange={(key) => onChange(key === null ? '' : String(key))}
    onOpenChange={(isOpen) => !isOpen && onDismiss()}>
    {(item) => <Select.Item id={item.id} label={item.label} />}
  </Select>
);

const getCsvOwnerEditor: CSVEditorFactory = ({
  column,
  entityType,
  multipleOwner,
  options,
}) => {
  if (options.usePlainTextEditor && entityType === EntityType.METRIC) {
    return getInlineBulkEditReferencePickerEditor(
      column as BulkEditPickerColumn,
      {
        includeTeams: multipleOwner.team,
      }
    );
  }

  return ({
    row,
    onRowChange,
    onClose,
    column,
  }: RenderEditCellProps<Record<string, unknown>, unknown>) => {
    const value = String(row[column.key] ?? '');
    const owners = value.split(';').filter(Boolean);
    const ownerEntityRef = owners.map((owner: string) => {
      const [type, user] = owner.split(':');

      return {
        type,
        name: user,
        id: user,
      } as EntityReference;
    });

    const handleChange = (owners?: EntityReference[]) => {
      if (!owners || owners.length === 0) {
        onRowChange({ ...row, [column.key]: '' }, true);

        return;
      }
      const ownerText = owners
        .map((owner) => `${owner.type}:${owner.name}`)
        .join(';');
      onRowChange({ ...row, [column.key]: ownerText }, true);
    };

    return (
      <UserTeamSelectableList
        hasPermission
        multiple={multipleOwner}
        owner={ownerEntityRef}
        popoverProps={{
          open: true,
        }}
        onClose={onClose}
        onUpdate={handleChange}>
        <ValueRendererOnEditCell>{value}</ValueRendererOnEditCell>
      </UserTeamSelectableList>
    );
  };
};

// The modal's focus scope restores focus to the cell node rdg replaced while
// editing, which leaves focus on <body> and breaks arrow-key navigation.
// Focus the cell right away, so the next key press is not lost, and again once
// the scope's own restore has run.
const focusActiveGridCell = () => {
  const focusCell = () =>
    document
      .querySelector<HTMLElement>('.rdg-cell[aria-selected="true"]')
      ?.focus();

  focusCell();
  requestAnimationFrame(() => requestAnimationFrame(focusCell));
};

const getCsvDescriptionEditor: CSVEditorFactory = ({ options }) => {
  if (options.usePlainTextEditor) {
    return ({
      row,
      rowIdx,
      onRowChange,
      onClose,
      column,
    }: RenderEditCellProps<Record<string, unknown>, unknown>) => {
      const value = String(row[column.key] ?? '');
      const handleComplete = (description: string) => {
        if (description === value) {
          onClose(false);

          return;
        }

        onRowChange({ ...row, [column.key]: description }, true);
        onClose(true);
      };

      return (
        <InlineDescriptionEditor
          rowIdx={rowIdx}
          value={value}
          onCancel={() => onClose(false)}
          onComplete={handleComplete}
          onEditCellHeightChange={options.onEditCellHeightChange}
        />
      );
    };
  }

  return ({
    row,
    onRowChange,
    onClose,
    column,
  }: RenderEditCellProps<Record<string, unknown>, unknown>) => {
    const value = String(row[column.key] ?? '');
    const handleSave = async (description: string) => {
      onRowChange({ ...row, [column.key]: description }, true);
      focusActiveGridCell();
    };
    const handleCancel = () => {
      onClose(false);
      focusActiveGridCell();
    };

    return (
      <>
        <ValueRendererOnEditCell>{value}</ValueRendererOnEditCell>
        <ModalWithMarkdownEditor
          visible
          header="Edit Description"
          placeholder="Description"
          value={value}
          onCancel={handleCancel}
          onSave={handleSave}
        />
      </>
    );
  };
};

const CSV_TAGS_PICKER_TESTID = 'csv-tags-picker';
const CSV_GLOSSARY_PICKER_TESTID = 'csv-glossary-terms-picker';
// Matches react-aria's own trigger-to-popover gap.
const CSV_PICKER_POPOVER_GAP = 8;

// CSV stores tags and glossary terms as a `;`-joined list of FQNs.
const csvValueToClassificationTags = (value: string): TagLabel[] =>
  value
    ? value.split(';').map((tagFQN) => ({
        tagFQN,
        source: TagSource.Classification,
        labelType: LabelType.Manual,
        state: State.Confirmed,
        name: Fqn.split(tagFQN).pop(),
      }))
    : [];

const csvValueToGlossaryTags = (value: string): TagLabel[] =>
  fqnsToGlossaryTags(value ? value.split(';') : []);

type CsvPickerProps = Pick<
  ClassificationTagPickerProps,
  | 'isOpen'
  | 'className'
  | 'data-testid'
  | 'offset'
  | 'renderTrigger'
  | 'value'
  | 'onChange'
  | 'onOpenChange'
>;

interface CsvPickerCellEditorProps
  extends RenderEditCellProps<Record<string, unknown>, unknown> {
  options: CSVEditorOptions;
  testId: string;
  toTags: (value: string) => TagLabel[];
  renderPicker: (props: CsvPickerProps) => ReactNode;
}

const CsvPickerCellEditor = ({
  row,
  rowIdx,
  onRowChange,
  onClose,
  column,
  options,
  testId,
  toTags,
  renderPicker,
}: CsvPickerCellEditorProps) => {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const triggerRef = useRef<HTMLDivElement | null>(null);
  const [popoverEl, setPopoverEl] = useState<HTMLElement | null>(null);
  const [popoverOffset, setPopoverOffset] = useState(CSV_PICKER_POPOVER_GAP);
  const popoverSelector = `[data-testid="${testId}-popover"]`;

  // The popover is portaled and mounts a frame late, so poll until it is there.
  useEffect(() => {
    let frame = 0;
    const findPopover = () => {
      const el = document.querySelector<HTMLElement>(popoverSelector);
      if (el) {
        setPopoverEl(el);
      } else {
        frame = requestAnimationFrame(findPopover);
      }
    };
    findPopover();

    return () => cancelAnimationFrame(frame);
  }, [popoverSelector]);

  // Hang the popover off the cell: its own gap would overlap the taller row.
  useLayoutEffect(() => {
    const trigger = triggerRef.current;
    const cell = trigger?.closest('.rdg-cell');

    if (trigger && cell) {
      setPopoverOffset(
        cell.getBoundingClientRect().bottom -
          trigger.getBoundingClientRect().bottom +
          CSV_PICKER_POPOVER_GAP
      );
    }
  }, []);

  // Focus the popover's search box: the in-cell trigger has nothing to type into.
  const focusTrapOptions = useMemo(
    () => ({ initialFocus: `${popoverSelector} input` }),
    [popoverSelector]
  );

  useMultiContainerFocusTrap({
    containers: [containerRef.current, popoverEl],
    active: true,
    options: focusTrapOptions,
  });

  useEditCellHeightReporter(
    containerRef,
    rowIdx,
    options.onEditCellHeightChange
  );

  const value = toString(row[column.key] ?? '');
  const tags = useMemo(() => toTags(value), [toTags, value]);

  const handleChange = (selected: TagLabel[]) => {
    onRowChange({
      ...row,
      [column.key]: selected.map((tag) => tag.tagFQN).join(';'),
    });
  };

  return (
    // No save/cancel: each toggle is written to the row, so closing is enough.
    // No height: the row is measured from this container, so it must not stretch.
    <div
      ref={containerRef}
      role="presentation"
      onKeyDown={onKeyDownStopPropagation}>
      {renderPicker({
        isOpen: true,
        // Fill the cell; the wrapper is inline-block, which would shrink the trigger.
        className: 'tw:block tw:w-full',
        'data-testid': testId,
        offset: popoverOffset,
        // A custom trigger moves the search box and footer into the popover.
        renderTrigger: () => (
          <div
            className="bulk-edit-custom-property-cell-trigger"
            data-testid={testId}
            ref={triggerRef}>
            <CsvCellPreview column={column.key} value={value} />
          </div>
        ),
        value: tags,
        onChange: handleChange,
        onOpenChange: (open) => !open && onClose(true, true),
      })}
    </div>
  );
};

const getCsvTagsEditor: CSVEditorFactory = ({ options }) => {
  // Commit the picker draft and close together so the CSV export sees the selected tags.
  if (options.usePlainTextEditor) {
    return getInlineBulkEditReferencePickerEditor('tags');
  }

  return (props: RenderEditCellProps<Record<string, unknown>, unknown>) => (
    <CsvPickerCellEditor
      {...props}
      options={options}
      renderPicker={(pickerProps) => (
        <ClassificationTagPicker {...pickerProps} />
      )}
      testId={CSV_TAGS_PICKER_TESTID}
      toTags={csvValueToClassificationTags}
    />
  );
};

const getCsvGlossaryTermsEditor: CSVEditorFactory = ({
  column,
  entityType,
  options,
}) => {
  if (
    column === 'glossaryTerms' &&
    options.usePlainTextEditor &&
    entityType === EntityType.METRIC
  ) {
    return getInlineBulkEditReferencePickerEditor('glossaryTerms');
  }

  return (props: RenderEditCellProps<Record<string, unknown>, unknown>) => (
    <CsvPickerCellEditor
      {...props}
      options={options}
      renderPicker={(pickerProps) => <GlossaryTermPicker {...pickerProps} />}
      testId={CSV_GLOSSARY_PICKER_TESTID}
      toTags={csvValueToGlossaryTags}
    />
  );
};

const getCsvTiersEditor: CSVEditorFactory = ({ entityType, options }) => {
  if (options.usePlainTextEditor && entityType === EntityType.METRIC) {
    return ({
      row,
      onRowChange,
      onClose,
      column,
    }: RenderEditCellProps<Record<string, unknown>, unknown>) => {
      const value = String(row[column.key] ?? '');
      const handleChange = (selectedValue: string) => {
        onRowChange({ ...row, [column.key]: selectedValue }, true);
        onClose(true);
      };

      return (
        <KeyDownStopPropagationWrapper>
          {renderGridEnumSelect({
            ariaLabel: startCase(column.key),
            options:
              entityBulkEditConfigClassBase.getEnumColumnOptions(entityType)[
                column.key
              ],
            testId: `${column.key}-select`,
            value,
            onChange: handleChange,
            onDismiss: () => onClose(false),
          })}
        </KeyDownStopPropagationWrapper>
      );
    };
  }

  return ({
    row,
    onRowChange,
    onClose,
    column,
  }: RenderEditCellProps<Record<string, unknown>, unknown>) => {
    const value = String(row[column.key] ?? '');
    const handleChange = async (tag?: Tag) => {
      onRowChange(
        {
          ...row,
          [column.key]: tag?.fullyQualifiedName,
        },
        true
      );
    };

    // The popover takes focus on open, so its keydowns bubble (via the portal)
    // to the rdg EditCell, which closes the editor on Enter / navigates on Tab.
    // The trigger fills the cell, so the popover opens below the cell.
    return (
      <KeyDownStopPropagationWrapper className="tw:h-full">
        <TierCard
          open
          className="tw:flex tw:size-full"
          currentTier={value}
          updateTier={handleChange}
          onClose={() => onClose(false)}>
          <ValueRendererOnEditCell>{value}</ValueRendererOnEditCell>
        </TierCard>
      </KeyDownStopPropagationWrapper>
    );
  };
};

const getCsvCertificationEditor: CSVEditorFactory =
  () =>
  ({
    row,
    onRowChange,
    onClose,
    column,
  }: RenderEditCellProps<Record<string, unknown>, unknown>) => {
    const value = String(row[column.key] ?? '');
    // eslint-disable-next-line sonarjs/no-identical-functions -- distinct editor closure
    const handleChange = async (tag?: Tag) => {
      onRowChange(
        {
          ...row,
          [column.key]: tag?.fullyQualifiedName,
        },
        true
      );
    };

    // The search box takes focus on open; keep its keydowns from the rdg EditCell.
    // The trigger fills the cell, so the popover opens below the cell.
    return (
      <KeyDownStopPropagationWrapper className="tw:h-full">
        <Certification
          permission
          className="tw:flex tw:size-full"
          currentCertificate={value}
          popoverProps={{ open: true }}
          onCertificationUpdate={handleChange}
          onClose={() => onClose(false)}>
          <ValueRendererOnEditCell>{value}</ValueRendererOnEditCell>
        </Certification>
      </KeyDownStopPropagationWrapper>
    );
  };

const getCsvDomainsEditor: CSVEditorFactory = ({ entityType, options }) => {
  if (options.usePlainTextEditor && entityType === EntityType.METRIC) {
    return getInlineBulkEditReferencePickerEditor('domains');
  }

  return ({
    row,
    onRowChange,
    column,
  }: RenderEditCellProps<Record<string, unknown>, unknown>) => {
    const value = String(row[column.key] ?? '');
    const domains = value
      ? (value?.split(';') ?? []).map((domain: string) => {
          const fqn = removeOuterEscapes(domain.trim());

          return {
            type: EntityType.DOMAIN,
            name: fqn,
            id: '',
            fullyQualifiedName: fqn,
          };
        })
      : [];

    const handleChange = async (domain?: EntityReference[]) => {
      if (!domain || isEmpty(domain)) {
        onRowChange(
          {
            ...row,
            [column.key]: [],
          },
          true
        );

        return;
      }
      onRowChange(
        {
          ...row,
          [column.key]:
            domain
              .map((d) => {
                const fqn = removeOuterEscapes(d.fullyQualifiedName ?? '');

                // Wrap in quotes to match CSV import format; escape any internal " for CSV safety
                return `"${fqn.replace(/"/g, '""')}"`;
              })
              .join(';') ?? '',
        },
        true
      );
    };

    return (
      // The picker anchors below its trigger; the trigger must fill the cell or
      // the dropdown opens mid-cell, over the field being edited.
      <DomainSelectableList
        fullWidthTrigger
        hasPermission
        multiple
        className="tw:h-full tw:w-full"
        popoverProps={{ open: true }}
        selectedDomain={domains}
        onUpdate={(domain) => handleChange(domain as EntityReference[])}>
        <ValueRendererOnEditCell>{value}</ValueRendererOnEditCell>
      </DomainSelectableList>
    );
  };
};

const getCsvReviewersEditor: CSVEditorFactory = ({ entityType, options }) => {
  if (options.usePlainTextEditor && entityType === EntityType.METRIC) {
    return getInlineBulkEditReferencePickerEditor('reviewers');
  }

  return ({
    row,
    onRowChange,
    onClose,
    column,
  }: RenderEditCellProps<Record<string, unknown>, unknown>) => {
    const value = String(row[column.key] ?? '');
    const reviewers = value.split(';').filter(Boolean);
    const reviewersEntityRef = reviewers.map((reviewer: string) => {
      const [type, user] = reviewer.split(':');

      return {
        type,
        name: user,
        id: user,
      } as EntityReference;
    });

    const handleChange = (reviewers?: EntityReference[]) => {
      if (!reviewers || reviewers.length === 0) {
        onRowChange(
          {
            ...row,
            [column.key]: '',
          },
          true
        );

        return;
      }
      const reviewerText = reviewers
        .map((reviewer) => `${reviewer.type}:${reviewer.name}`)
        .join(';');
      onRowChange(
        {
          ...row,
          [column.key]: reviewerText,
        },
        true
      );
    };

    return (
      <UserTeamSelectableList
        hasPermission
        previewSelected
        label={t('label.reviewer-plural')}
        listHeight={200}
        multiple={{ user: true, team: false }}
        owner={reviewersEntityRef}
        popoverProps={{
          open: true,
        }}
        onClose={onClose}
        onUpdate={handleChange}>
        <ValueRendererOnEditCell>{value}</ValueRendererOnEditCell>
      </UserTeamSelectableList>
    );
  };
};

const getCsvExtensionEditor: CSVEditorFactory = ({ entityType, options }) => {
  if (options.usePlainTextEditor && entityType === EntityType.METRIC) {
    return getInlineCustomPropertiesEditor(entityType);
  }

  return ({
    row,
    onRowChange,
    onClose,
    column,
  }: RenderEditCellProps<Record<string, unknown>, unknown>) => {
    const value = String(row[column.key] ?? '');
    const handleSave = async (extension?: string) => {
      onRowChange({ ...row, [column.key]: extension }, true);
    };

    return (
      <>
        <ValueRendererOnEditCell>{value}</ValueRendererOnEditCell>
        <ModalWithCustomPropertyEditor
          visible
          entityType={getCustomPropertyEntityType(entityType)}
          header="Edit CustomProperty"
          value={value}
          onCancel={() => onClose(false)}
          onSave={handleSave}
        />
      </>
    );
  };
};

const getCsvEntityTypeEditor: CSVEditorFactory =
  () =>
  ({
    row,
    onRowChange,
    onClose,
    column,
  }: RenderEditCellProps<Record<string, unknown>, unknown>) => {
    const value = String(row[column.key] ?? '');
    const handleChange = (typeValue: string) =>
      onRowChange({ ...row, [column.key]: typeValue }, true);
    const translatedEntityTypeOptions = () =>
      ENTITY_TYPE_OPTIONS.map((opt) => ({
        ...opt,
        label: t(opt.label),
      }));

    return (
      <KeyDownStopPropagationWrapper>
        {renderGridEnumSelect({
          ariaLabel: startCase(column.key),
          options: translatedEntityTypeOptions(),
          testId: 'entity-type-select',
          value: toString(value),
          onChange: handleChange,
          onDismiss: () => onClose(false),
        })}
      </KeyDownStopPropagationWrapper>
    );
  };

const getCsvMultiSelectEditor: CSVEditorFactory = ({
  column,
  entityType,
  options,
}) => {
  if (
    (column === 'dataProducts' || column === 'relatedMetrics') &&
    options.usePlainTextEditor &&
    entityType === EntityType.METRIC
  ) {
    return getInlineBulkEditReferencePickerEditor(
      column as BulkEditPickerColumn
    );
  }

  return ({
    row,
    onRowChange,
    onClose,
    column,
  }: RenderEditCellProps<Record<string, unknown>, unknown>) => {
    const value = String(row[column.key] ?? '');
    const selected = value ? String(value).split(';').filter(Boolean) : [];
    const handleChange = (values: string[]) => {
      onRowChange({ ...row, [column.key]: values.join(';') }, true);
    };

    return (
      <KeyDownStopPropagationWrapper>
        <InlineEdit
          onCancel={() => onClose(false)}
          onSave={() => onClose(true)}>
          <Autocomplete
            allowsCreation
            // eslint-disable-next-line jsx-a11y/no-autofocus -- focus the editor when the inline cell opens
            autoFocus
            hideDropdown
            multiple
            aria-label={startCase(column.key)}
            className="react-grid-select-dropdown tw:w-full tw:min-w-48"
            icon={null}
            items={[]}
            placeholder={t('label.add-entity', {
              entity: startCase(column.key),
            })}
            selectedItems={selected.map((item) => ({ id: item, label: item }))}
            onItemCleared={(key) =>
              handleChange(selected.filter((item) => item !== String(key)))
            }
            onItemInserted={(key) => {
              const value = String(key).trim();
              if (value) {
                handleChange([...new Set([...selected, value])]);
              }
            }}>
            {null}
          </Autocomplete>
        </InlineEdit>
      </KeyDownStopPropagationWrapper>
    );
  };
};

const getCsvExpressionCodeEditor: CSVEditorFactory =
  () =>
  ({
    row,
    onRowChange,
    onClose,
    column,
  }: RenderEditCellProps<Record<string, unknown>, unknown>) => {
    const language = (row.expressionLanguage as Language) || Language.SQL;
    const handleCommit = (code: string, selectedLanguage: Language) => {
      onRowChange(
        {
          ...row,
          [column.key]: code,
          expressionLanguage: selectedLanguage,
        },
        true
      );
      onClose(true);
    };

    return (
      <>
        <ValueRendererOnEditCell>
          {String(row[column.key] ?? '')}
        </ValueRendererOnEditCell>
        <ExpressionCodeCell
          language={language}
          value={String(row[column.key] ?? '')}
          onCancel={() => onClose(false)}
          onCommit={handleCommit}
        />
      </>
    );
  };

const getCsvEnumEditor: CSVEditorFactory =
  ({ entityType }) =>
  ({
    row,
    onRowChange,
    onClose,
    column,
  }: RenderEditCellProps<Record<string, unknown>, unknown>) => {
    const value = String(row[column.key] ?? '');
    const handleChange = (selectedValue: string) => {
      onRowChange({ ...row, [column.key]: selectedValue }, true);
      onClose(true);
    };

    return (
      <KeyDownStopPropagationWrapper>
        {renderGridEnumSelect({
          ariaLabel: startCase(column.key),
          options:
            entityBulkEditConfigClassBase.getEnumColumnOptions(entityType)[
              column.key
            ],
          testId: `${column.key}-select`,
          value: toString(value),
          onChange: handleChange,
          onDismiss: () => onClose(false),
        })}
      </KeyDownStopPropagationWrapper>
    );
  };

const getCsvCodeEditor: CSVEditorFactory = ({ options }) => {
  if (options.usePlainTextEditor) {
    return getInlineTextCellEditor();
  }

  return ({
    row,
    onRowChange,
    onClose,
    column,
  }: RenderEditCellProps<Record<string, unknown>, unknown>) => {
    const value = String(row[column.key] ?? '');
    const handleChange = (value: string) => {
      onRowChange({ ...row, [column.key]: value });
    };

    return (
      <>
        <ValueRendererOnEditCell>{value}</ValueRendererOnEditCell>
        <SchemaModal
          isFooterVisible
          visible
          data={value}
          editorClass="custom-code-mirror-theme full-screen-editor-height"
          mode={{ name: CSMode.SQL }}
          onChange={handleChange}
          onClose={() => onClose(false)}
          onSave={() => onClose(true)}
        />
      </>
    );
  };
};

const CSV_EDITOR_FACTORIES: Record<string, CSVEditorFactory> = {
  owner: getCsvOwnerEditor,
  owners: getCsvOwnerEditor,
  description: getCsvDescriptionEditor,
  tags: getCsvTagsEditor,
  relatedTerms: getCsvGlossaryTermsEditor,
  glossaryTerms: getCsvGlossaryTermsEditor,
  tiers: getCsvTiersEditor,
  certification: getCsvCertificationEditor,
  domains: getCsvDomainsEditor,
  reviewers: getCsvReviewersEditor,
  extension: getCsvExtensionEditor,
  'entityType*': getCsvEntityTypeEditor,
  relatedMetrics: getCsvMultiSelectEditor,
  dataProducts: getCsvMultiSelectEditor,
  expressionCode: getCsvExpressionCodeEditor,
  metricType: getCsvEnumEditor,
  unitOfMeasurement: getCsvEnumEditor,
  granularity: getCsvEnumEditor,
  entityStatus: getCsvEnumEditor,
  code: getCsvCodeEditor,
};

class CSVUtilsClassBase {
  public hideImportsColumnList() {
    return ['glossaryStatus', 'inspectionQuery'];
  }

  public columnsWithMultipleValuesEscapeNeeded() {
    return [
      'parent',
      'extension',
      'synonyms',
      'description',
      'tags',
      'glossaryTerms',
      'tiers',
      'relatedTerms',
      'column.description',
      'column.tags',
      'column.glossaryTerms',
      'storedProcedure.code',
      'column.name*',
      'name*',
      'parameterValues',
    ];
  }

  public getEditor(
    column: string,
    entityType: EntityType,
    multipleOwner: {
      user: boolean;
      team: boolean;
    },
    options: CSVEditorOptions = {}
  ): CSVCellEditor {
    const factory = CSV_EDITOR_FACTORIES[column];

    if (factory) {
      return factory({ column, entityType, multipleOwner, options });
    }

    if (options.usePlainTextEditor) {
      return getInlineTextCellEditor();
    }

    return lazyTextEditor;
  }
}

const csvUtilsClassBase = new CSVUtilsClassBase();

export default csvUtilsClassBase;
export { CSVUtilsClassBase };
