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
import { Badge, TreeSelectNode } from '@openmetadata/ui-core-components';
import { GlossaryTerm as GlossaryTermIcon } from '@openmetadata/ui-core-components/icons';
import { kebabCase } from 'lodash';
import { TagSource } from '../../../generated/entity/data/container';
import { Glossary } from '../../../generated/entity/data/glossary';
import {
  EntityStatus,
  GlossaryTerm,
} from '../../../generated/entity/data/glossaryTerm';
import { TagLabel } from '../../../generated/type/tagLabel';
import { getEntityName } from '../../../utils/EntityNameUtils';
import i18n from '../../../utils/i18next/LocalUtil';
import { showInfoToast } from '../../../utils/ToastUtils';
import { ModifiedGlossaryTerm } from '../../Glossary/GlossaryTermTab/GlossaryTermTab.interface';

// A `TagLabel` plus the entity it came from, for callers that need its id.
export interface GlossaryPickerValue extends TagLabel {
  entity?: Glossary | GlossaryTerm;
  // A glossary root is checkable to cascade its terms but is not itself a tag.
  isGlossaryRoot?: boolean;
}

// `TagLabel` is `additionalProperties: false`, so drop the UI-only fields.
export const toTagLabel = ({
  entity: _entity,
  isGlossaryRoot: _isGlossaryRoot,
  ...tag
}: GlossaryPickerValue): TagLabel => tag;

// Filters and conditions store bare FQNs; the picker speaks TagLabel.
export const fqnsToGlossaryTags = (fqns: string[]): TagLabel[] =>
  fqns.reduce<TagLabel[]>((acc, tagFQN) => {
    if (tagFQN) {
      acc.push({ tagFQN, source: TagSource.Glossary } as TagLabel);
    }

    return acc;
  }, []);

export const glossaryTagsToFqns = (tags: TagLabel[]): string[] =>
  tags.map((tag) => tag.tagFQN);

// The payload a term carries; the picker hands it back as the applied tag.
export const glossaryTermValue = (
  term: ModifiedGlossaryTerm | GlossaryTerm
): GlossaryPickerValue =>
  ({
    tagFQN: term.fullyQualifiedName || '',
    name: getEntityName(term),
    displayName: term.displayName,
    source: TagSource.Glossary,
    entity: term,
  } as GlossaryPickerValue);

/**
 * The status of a term that is not Approved, shown beside it in the picker: such a term is held on
 * the asset and only shown there once it is approved. A term without a status counts as Approved.
 */
export const glossaryTermStatusSuffix = (status?: EntityStatus) =>
  status && status !== EntityStatus.Approved ? (
    <Badge
      color={
        status === EntityStatus.Draft || status === EntityStatus.InReview
          ? 'warning'
          : 'gray'
      }
      data-testid={`term-status-${kebabCase(status)}`}
      size="sm"
      title={i18n.t('message.glossary-term-linked-shown-once-approved')}
      type="pill-color">
      {i18n.t(`label.${kebabCase(status)}`, { defaultValue: status })}
    </Badge>
  ) : undefined;

const isUnapprovedPick = (pick: GlossaryPickerValue): boolean => {
  const status =
    pick.entity && 'entityStatus' in pick.entity
      ? pick.entity.entityStatus
      : undefined;

  return status !== undefined && status !== EntityStatus.Approved;
};

/**
 * The terms a save newly applies that are not Approved: the server holds them on the asset instead
 * of showing them, so they are left off the display and the user is told. A pick whose status is
 * unknown is left out.
 */
export const getNewlyHeldGlossaryTerms = (
  picked: GlossaryPickerValue[],
  previousFqns: string[]
): GlossaryPickerValue[] => {
  const previous = new Set(previousFqns);

  return picked.filter(
    (pick) =>
      !pick.isGlossaryRoot &&
      !previous.has(pick.tagFQN) &&
      isUnapprovedPick(pick)
  );
};

export const getGlossaryPickName = (pick: GlossaryPickerValue): string =>
  pick.displayName || pick.name || pick.tagFQN;

/** Tells the user the saved terms that are held until approved instead of shown. */
export const showHeldGlossaryTermsToast = (
  heldTerms: GlossaryPickerValue[]
) => {
  if (heldTerms.length > 0) {
    showInfoToast(
      i18n.t('message.glossary-terms-held-until-approved', {
        terms: heldTerms.map(getGlossaryPickName).join(', '),
      })
    );
  }
};

// `childrenCount` is a nested count, so any non-zero value means a chevron.
export const glossaryTermToTreeNode = (
  term: GlossaryTerm,
  isParentMutuallyExclusive: boolean
): TreeSelectNode<GlossaryPickerValue> => {
  const fqn = term.fullyQualifiedName || term.name;
  const hasChildren = (term.childrenCount ?? 0) > 0;

  return {
    id: fqn,
    label: getEntityName(term),
    value: fqn,
    isLeaf: !hasChildren,
    allowSelection: true,
    lazyLoad: true,
    icon: <GlossaryTermIcon size={16} />,
    suffix: glossaryTermStatusSuffix(term.entityStatus),
    isParentMutuallyExclusive,
    // Declared, not inferred: a lazy branch has no children to infer from.
    hasExclusiveChildren: term.mutuallyExclusive === true && hasChildren,
    data: glossaryTermValue(term),
  };
};

// The payload a glossary root carries so a parent picker can resolve its entity.
export const glossaryRootValue = (glossary: Glossary): GlossaryPickerValue =>
  ({
    tagFQN: glossary.fullyQualifiedName || glossary.name,
    name: getEntityName(glossary),
    source: TagSource.Glossary,
    entity: glossary,
    isGlossaryRoot: true,
  } as GlossaryPickerValue);

// Drops the excluded FQNs and any subtree under them.
export const pruneNodes = (
  nodes: TreeSelectNode<GlossaryPickerValue>[],
  excluded: Set<string>
): TreeSelectNode<GlossaryPickerValue>[] =>
  nodes
    .filter((node) => !excluded.has(node.value))
    .map((node) =>
      node.children?.length
        ? { ...node, children: pruneNodes(node.children, excluded) }
        : node
    );

export interface TreeOptionNode {
  id: string;
  value: string;
  title: string;
  children?: TreeOptionNode[];
  disabled?: boolean;
  selectable?: boolean;
  lazyLoad?: boolean;
  data?: ModifiedGlossaryTerm;
  isParentMutuallyExclusive?: boolean;
}

export const convertToTreeNodes = (
  options: TreeOptionNode[]
): TreeSelectNode<GlossaryPickerValue>[] => {
  return options.map((option) => ({
    id: option.id,
    label: option.title,
    value: option.value,
    children: option.children ? convertToTreeNodes(option.children) : [],
    isLeaf: !option.children || option.children.length === 0,
    allowSelection: option.selectable !== false,
    icon: <GlossaryTermIcon size={16} />,
    lazyLoad: option.lazyLoad !== false,
    isParentMutuallyExclusive: option.isParentMutuallyExclusive,
    suffix: option.selectable
      ? glossaryTermStatusSuffix(option.data?.entityStatus)
      : undefined,
    data: option.data ? glossaryTermValue(option.data) : undefined,
  }));
};

export const convertGlossaryTermsToTreeOptionsWithNames = (
  options: ModifiedGlossaryTerm[] = [],
  level = 0,
  parentMutuallyExclusive = false
): TreeOptionNode[] => {
  return options.map((option) => {
    const hasChildren =
      'children' in option && option.children && option.children.length > 0;
    const isGlossaryTerm = level !== 0;

    return {
      // FQN first so ids match the tag.tagFQN-keyed selection seeded in GlossaryTermPicker
      id: option.fullyQualifiedName || option.name || option.id,
      value: option.fullyQualifiedName || option.name || option.id,
      title: getEntityName(option),
      children: hasChildren
        ? convertGlossaryTermsToTreeOptionsWithNames(
            option.children as ModifiedGlossaryTerm[],
            level + 1,
            option.mutuallyExclusive === true
          )
        : [],
      disabled: false,
      selectable: isGlossaryTerm, // Only terms are selectable, not the top-level glossary
      lazyLoad: false, // Terms have pre-loaded children from API, no lazy loading needed
      data: option,
      isParentMutuallyExclusive: parentMutuallyExclusive && isGlossaryTerm,
    };
  });
};
