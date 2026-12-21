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
import type { ArchitectureLayer } from '../../generated/configuration/lineageSettings';

/**
 * Editing architecture layers in the lineage settings forms.
 * See ADR:2026-12-02-lineage-architecture-layers-are-ordered-groups-matched-by-fqn-or-tag.
 */

/** Limits from the `architectureLayers` schema in lineageSettings.json. */
export const MAX_ARCHITECTURE_LAYERS = 10;
export const MAX_LAYER_NAME_LENGTH = 64;
export const MAX_LAYER_FQN_PATTERNS = 20;
export const MAX_LAYER_TAGS = 20;

const LAYER_COLOR_PATTERN = /^#[0-9a-fA-F]{6}$/;

/**
 * A layer as the form edits it. Patterns are one text block, one pattern per
 * line, and `key` keeps a row's identity while layers are moved or removed.
 */
export interface ArchitectureLayerDraft {
  key: string;
  name: string;
  color: string;
  fqnPatterns: string;
  tags: string[];
}

export type ArchitectureLayerDraftField =
  | 'name'
  | 'color'
  | 'fqnPatterns'
  | 'tags';

/** Problems with one layer, as translation keys with their values. */
export type ArchitectureLayerDraftErrors = Partial<
  Record<
    ArchitectureLayerDraftField,
    { key: string; values?: Record<string, unknown> }
  >
>;

let draftKeySequence = 0;

const nextDraftKey = () => {
  draftKeySequence += 1;

  return `architecture-layer-${draftKeySequence}`;
};

export const createLayerDraft = (
  layer?: ArchitectureLayer
): ArchitectureLayerDraft => ({
  key: nextDraftKey(),
  name: layer?.name ?? '',
  color: layer?.color ?? '',
  fqnPatterns: (layer?.fqnPatterns ?? []).join('\n'),
  tags: layer?.tags ?? [],
});

export const toLayerDrafts = (
  layers: ArchitectureLayer[] = []
): ArchitectureLayerDraft[] => layers.map(createLayerDraft);

/** The non-empty lines of a patterns block, trimmed. */
export const splitFqnPatterns = (text: string): string[] =>
  text
    .split('\n')
    .map((pattern) => pattern.trim())
    .filter(Boolean);

/**
 * Turns drafts back into the stored shape. Empty lists and an empty colour are
 * left out, because the schema rejects empty `fqnPatterns` and `tags` arrays.
 */
export const toArchitectureLayers = (
  drafts: ArchitectureLayerDraft[]
): ArchitectureLayer[] =>
  drafts.map((draft) => {
    const fqnPatterns = splitFqnPatterns(draft.fqnPatterns);
    const color = draft.color.trim();

    return {
      name: draft.name.trim(),
      ...(color ? { color } : {}),
      ...(fqnPatterns.length > 0 ? { fqnPatterns } : {}),
      ...(draft.tags.length > 0 ? { tags: draft.tags } : {}),
    };
  });

/**
 * The `architectureLayers` value to save: the layers, or `undefined` when there
 * are none, so the key is dropped instead of saved as an empty list.
 */
export const toArchitectureLayersSetting = (
  drafts: ArchitectureLayerDraft[]
): ArchitectureLayer[] | undefined =>
  drafts.length > 0 ? toArchitectureLayers(drafts) : undefined;

/** A layer with no pattern and no tag matches no asset. */
export const isLayerWithoutRules = (draft: ArchitectureLayerDraft): boolean =>
  splitFqnPatterns(draft.fqnPatterns).length === 0 && draft.tags.length === 0;

const getNameError = (
  name: string,
  duplicateNames: Set<string>
): ArchitectureLayerDraftErrors['name'] => {
  const trimmed = name.trim();

  if (!trimmed) {
    return { key: 'label.field-required', values: { field: 'label.name' } };
  }
  if (trimmed.length > MAX_LAYER_NAME_LENGTH) {
    return {
      key: 'message.entity-maximum-size',
      values: { entity: 'label.name', max: MAX_LAYER_NAME_LENGTH },
    };
  }
  if (duplicateNames.has(trimmed.toLowerCase())) {
    return { key: 'message.name-already-exists' };
  }

  return undefined;
};

const getDraftErrors = (
  draft: ArchitectureLayerDraft,
  duplicateNames: Set<string>
): ArchitectureLayerDraftErrors => {
  const errors: ArchitectureLayerDraftErrors = {};
  const color = draft.color.trim();

  errors.name = getNameError(draft.name, duplicateNames);
  if (color && !LAYER_COLOR_PATTERN.test(color)) {
    errors.color = { key: 'message.hex-color-validation' };
  }
  if (isLayerWithoutRules(draft)) {
    errors.fqnPatterns = { key: 'message.architecture-layer-no-match-rule' };
  } else if (
    splitFqnPatterns(draft.fqnPatterns).length > MAX_LAYER_FQN_PATTERNS
  ) {
    errors.fqnPatterns = {
      key: 'message.architecture-layer-pattern-limit',
      values: { count: MAX_LAYER_FQN_PATTERNS },
    };
  }
  if (draft.tags.length > MAX_LAYER_TAGS) {
    errors.tags = {
      key: 'message.architecture-layer-tag-limit',
      values: { count: MAX_LAYER_TAGS },
    };
  }

  return errors;
};

const findDuplicateNames = (drafts: ArchitectureLayerDraft[]) => {
  const seen = new Set<string>();
  const duplicates = new Set<string>();

  drafts.forEach(({ name }) => {
    const normalized = name.trim().toLowerCase();
    if (normalized && seen.has(normalized)) {
      duplicates.add(normalized);
    }
    seen.add(normalized);
  });

  return duplicates;
};

/**
 * The problems of every layer, by draft key. Names are compared ignoring case,
 * like patterns and tags, and every layer that shares a name is marked, not
 * only the later ones. A layer needs a pattern or a tag: the schema cannot
 * say "one of the two", so the editor checks it.
 */
export const getLayerDraftErrors = (
  drafts: ArchitectureLayerDraft[]
): Record<string, ArchitectureLayerDraftErrors> => {
  const duplicateNames = findDuplicateNames(drafts);

  return Object.fromEntries(
    drafts.map((draft) => [draft.key, getDraftErrors(draft, duplicateNames)])
  );
};

export const hasLayerDraftErrors = (
  drafts: ArchitectureLayerDraft[]
): boolean =>
  drafts.length > MAX_ARCHITECTURE_LAYERS ||
  Object.values(getLayerDraftErrors(drafts)).some((errors) =>
    Object.values(errors).some(Boolean)
  );

/** Moves the item at `from` one step up (-1) or down (+1). */
export const moveItem = <T>(items: T[], from: number, step: -1 | 1): T[] => {
  const to = from + step;
  if (to < 0 || to >= items.length) {
    return items;
  }
  const next = [...items];
  [next[from], next[to]] = [next[to], next[from]];

  return next;
};
