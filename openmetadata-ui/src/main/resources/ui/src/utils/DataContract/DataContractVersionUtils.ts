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
import { diffLines } from 'diff';
import { isEmpty, toString } from 'lodash';
import type { DataContract } from '../../generated/entity/data/dataContract';
import type { Column } from '../../generated/entity/data/table';
import type { ChangeDescription } from '../../generated/entity/type';
import type { EntityHistory } from '../../generated/type/entityHistory';
import { isDescriptionContentEmpty } from '../BlockEditorPureUtils';
import { parseVersionDiffObject } from '../EntityDiffPureUtils';
import { pruneEmptyChildren } from '../TablePureUtils';

export type ContractDiffStatus = 'added' | 'removed' | 'unchanged';

export interface ContractListDiffEntry<T> {
  item: T;
  previous?: T;
  status: ContractDiffStatus;
}

export type ContractYamlLineType = 'added' | 'removed' | 'context';

export interface ContractYamlLine {
  type: ContractYamlLineType;
  text: string;
  oldLineNumber?: number;
  newLineNumber?: number;
}

export interface ContractYamlHunk {
  key: string;
  columns: string[];
  lines: ContractYamlLine[];
}

export interface ContractYamlDiff {
  hunks: ContractYamlHunk[];
  added: number;
  removed: number;
}

/**
 * A version that changes only these fields carries no contract change, so the page labels it
 * instead of showing a diff. The server records one only straight after a contract is created;
 * later validation results merge into the latest version.
 */
const VALIDATION_ONLY_FIELDS = new Set(['latestResult', 'testSuite']);

// Changed lines further apart than this start a new hunk, even under the same top-level key.
const MAX_LINES_BETWEEN_CHANGES_IN_HUNK = 6;

const TOP_LEVEL_KEY_PATTERN = /^([A-Za-z_][\w-]*):/;
const SCHEMA_COLUMN_PATTERN = /^ {2}- name: (.+)$/;
const SCHEMA_KEY = 'schema';

export const parseContractVersions = (
  versionList?: EntityHistory
): DataContract[] =>
  (versionList?.versions ?? [])
    .map((version) => parseVersionDiffObject<DataContract>(toString(version)))
    .filter((contract) => !isEmpty(contract));

export const getContractVersionPair = (
  versions: DataContract[],
  version: string
): { current?: DataContract; previous?: DataContract } => {
  const currentIndex = versions.findIndex(
    (contract) => toString(contract.version) === version
  );
  const current = versions[currentIndex];
  const previousVersion = current?.changeDescription?.previousVersion;
  const previous =
    previousVersion === undefined || previousVersion === current?.version
      ? undefined
      : versions.find((contract) => contract.version === previousVersion) ??
        versions[currentIndex + 1];

  return { current, previous };
};

export const isValidationOnlyChange = (
  changeDescription?: ChangeDescription
): boolean => {
  const changedFields = [
    ...(changeDescription?.fieldsAdded ?? []),
    ...(changeDescription?.fieldsUpdated ?? []),
    ...(changeDescription?.fieldsDeleted ?? []),
  ];

  return (
    changedFields.length > 0 &&
    changedFields.every((field) =>
      VALIDATION_ONLY_FIELDS.has(toString(field.name).split('.')[0])
    )
  );
};

/**
 * Lists the current items in order, each marked added or unchanged, with every item that was
 * removed placed back after the item that preceded it in the previous list.
 */
export const diffContractList = <T>(
  previous: T[] | undefined,
  current: T[] | undefined,
  getKey: (item: T) => string
): ContractListDiffEntry<T>[] => {
  const previousItems = previous ?? [];
  const previousByKey = new Map(
    previousItems.map((item) => [getKey(item), item])
  );
  const currentKeys = new Set((current ?? []).map(getKey));

  const result: ContractListDiffEntry<T>[] = (current ?? []).map((item) => {
    const previousItem = previousByKey.get(getKey(item));

    return {
      item,
      previous: previousItem,
      status: previousItem === undefined ? 'added' : 'unchanged',
    };
  });

  previousItems.forEach((item, index) => {
    if (!currentKeys.has(getKey(item))) {
      const anchorKeys = previousItems.slice(0, index).map(getKey).reverse();
      const anchorKey = anchorKeys.find((key) =>
        result.some((entry) => getKey(entry.item) === key)
      );
      const insertAt =
        anchorKey === undefined
          ? 0
          : result.findIndex((entry) => getKey(entry.item) === anchorKey) + 1;

      result.splice(insertAt, 0, { item, status: 'removed' });
    }
  });

  return result;
};

const splitLines = (value: string) => {
  const lines = value.split('\n');

  return lines.at(-1) === '' ? lines.slice(0, -1) : lines;
};

const toYamlLines = (previousYaml: string, currentYaml: string) => {
  const lines: ContractYamlLine[] = [];
  let oldLineNumber = 1;
  let newLineNumber = 1;

  diffLines(previousYaml, currentYaml).forEach((change) => {
    splitLines(change.value).forEach((text) => {
      if (change.added) {
        lines.push({ type: 'added', text, newLineNumber: newLineNumber++ });
      } else if (change.removed) {
        lines.push({ type: 'removed', text, oldLineNumber: oldLineNumber++ });
      } else {
        lines.push({
          type: 'context',
          text,
          oldLineNumber: oldLineNumber++,
          newLineNumber: newLineNumber++,
        });
      }
    });
  });

  return lines;
};

interface YamlPosition {
  key: string;
  column: string;
}

const advancePosition = (position: YamlPosition, text: string) => {
  const keyMatch = TOP_LEVEL_KEY_PATTERN.exec(text);
  if (keyMatch) {
    position.key = keyMatch[1];
    position.column = '';
  }
  const columnMatch = SCHEMA_COLUMN_PATTERN.exec(text);
  if (position.key === SCHEMA_KEY && columnMatch) {
    position.column = columnMatch[1];
  }
};

/**
 * Line diff of two YAML documents with the unchanged lines dropped. Changed lines are grouped
 * into hunks named after the top-level key they sit under and, for `schema`, the columns they
 * belong to, so a reader can place a change without the surrounding lines. A line's key is read
 * from its own document: the diff reports a block of removed lines before the added lines that
 * replace them, and those can span several keys.
 */
export const getContractYamlDiff = (
  previousYaml: string,
  currentYaml: string
): ContractYamlDiff => {
  const previousPosition: YamlPosition = { key: '', column: '' };
  const currentPosition: YamlPosition = { key: '', column: '' };
  const hunks: (ContractYamlHunk & { lastIndex: number })[] = [];
  let run: { line: ContractYamlLine; position: YamlPosition }[] = [];
  let added = 0;
  let removed = 0;

  const flushRun = (runEndIndex: number) => {
    const keys = [...new Set(run.map(({ position }) => position.key))];
    keys.forEach((key) => {
      const entries = run.filter(({ position }) => position.key === key);
      const lastHunk = hunks.at(-1);
      const hunk =
        lastHunk?.key === key &&
        runEndIndex - entries.length - lastHunk.lastIndex <=
          MAX_LINES_BETWEEN_CHANGES_IN_HUNK
          ? lastHunk
          : { key, columns: [], lines: [], lastIndex: runEndIndex };

      if (hunk !== lastHunk) {
        hunks.push(hunk);
      }
      entries.forEach(({ line, position }) => {
        if (position.column && !hunk.columns.includes(position.column)) {
          hunk.columns.push(position.column);
        }
        hunk.lines.push(line);
      });
      hunk.lastIndex = runEndIndex;
    });
    run = [];
  };

  const lines = toYamlLines(previousYaml, currentYaml);
  lines.forEach((line, index) => {
    if (line.type === 'context') {
      advancePosition(previousPosition, line.text);
      advancePosition(currentPosition, line.text);
      if (run.length > 0) {
        flushRun(index - 1);
      }
    } else {
      const position =
        line.type === 'added' ? currentPosition : previousPosition;
      advancePosition(position, line.text);
      run.push({ line, position: { ...position } });
      added += line.type === 'added' ? 1 : 0;
      removed += line.type === 'removed' ? 1 : 0;
    }
  });
  if (run.length > 0) {
    flushRun(lines.length - 1);
  }

  return {
    hunks: hunks.map(({ key, columns, lines: hunkLines }) => ({
      key,
      columns,
      lines: hunkLines,
    })),
    added,
    removed,
  };
};

/**
 * Diffs a list that belongs to an item of an outer list: every entry of an added or removed
 * parent shares its status, and outside a version comparison (`previous` and the parent status
 * both unset) every entry is unchanged.
 */
export const diffNestedContractList = <T>(
  current: T[] | undefined,
  previous: T[] | undefined,
  parentStatus: ContractDiffStatus,
  getKey: (item: T) => string
): ContractListDiffEntry<T>[] => {
  if (parentStatus === 'added') {
    return diffContractList([], current, getKey);
  }

  if (parentStatus === 'removed') {
    return diffContractList(current, [], getKey);
  }

  return diffContractList(previous ?? current, current, getKey);
};

export interface KeyedContractItem<T> {
  key: string;
  value: T;
}

/**
 * Pairs each item with the key it is diffed and rendered by. Names are free text, so they can
 * repeat (two "Read Only" policies) or be empty. Untitled items are told apart by position, and
 * the n-th repeat of a name gets `name#n`, so it pairs with the n-th repeat in the other version.
 * A generated key can equal another item's literal name (`Read Only#1`), so the suffix grows
 * until the key is unused.
 */
export const keyContractItems = <T>(
  items: T[] | undefined,
  getName: (item: T) => string | undefined
): KeyedContractItem<T>[] | undefined => {
  const used = new Set<string>();

  return items?.map((value, index) => {
    const name = getName(value) || `#${index}`;
    let key = name;
    for (let repeat = 1; used.has(key); repeat++) {
      key = `${name}#${repeat}`;
    }
    used.add(key);

    return { key, value };
  });
};

export const splitContractClassification = (classification?: string) =>
  (classification ?? '')
    .split(',')
    .map((item) => item.trim())
    .filter(Boolean);

export type ContractSchemaDiffRow = Column & {
  diffStatus?: ContractDiffStatus;
  previousColumn?: Column;
};

export const getContractSchemaDiffRows = (
  schema: Column[],
  previousSchema?: Column[]
): ContractSchemaDiffRow[] =>
  previousSchema === undefined
    ? schema
    : diffContractList(previousSchema, schema, (column) => column.name).map(
        ({ item, previous, status }) => ({
          ...item,
          diffStatus: status,
          previousColumn: previous,
        })
      );

/**
 * Terms of use are an object on the entity but a plain string in the create payload, and older
 * stored versions can hold either.
 */
export const getContractTermsOfUse = (
  contract?: DataContract
): { content: string; inherited?: boolean } => {
  const termsOfUse: unknown = contract?.termsOfUse;

  if (typeof termsOfUse === 'string') {
    return { content: termsOfUse };
  }

  const terms = termsOfUse as { content?: string; inherited?: boolean } | null;

  return { content: terms?.content ?? '', inherited: terms?.inherited };
};

export interface ContractSectionVisibility {
  description: boolean;
  terms: boolean;
  schema: boolean;
  security: boolean;
  semantics: boolean;
}

/**
 * The sections a contract shows. In a version comparison a section the previous version had
 * stays visible even when this version dropped it, so the removal can be marked.
 */
export const getContractSectionVisibility = (
  contract: DataContract,
  previousContract?: DataContract
): ContractSectionVisibility => {
  const hasSections = (item?: DataContract) => ({
    description: !isDescriptionContentEmpty(item?.description ?? ''),
    terms: !isDescriptionContentEmpty(getContractTermsOfUse(item).content),
    schema: !isEmpty(pruneEmptyChildren(item?.schema ?? [])),
    security: !isEmpty(item?.security),
    semantics: !isEmpty(item?.semantics),
  });
  const current = hasSections(contract);
  const previous = previousContract ? hasSections(previousContract) : current;

  return {
    description: current.description || previous.description,
    terms: current.terms || previous.terms,
    schema: current.schema || previous.schema,
    security: current.security || previous.security,
    semantics: current.semantics || previous.semantics,
  };
};

export interface PreviousContractSections {
  description?: string;
  terms?: string;
  sla?: DataContract['sla'];
  schema?: Column[];
  security?: DataContract['security'];
  semantics?: DataContract['semantics'];
}

/**
 * What each section is compared with: all `undefined` outside a version comparison, and an
 * empty value for a section the previous version did not have, so everything in it reads as added.
 */
export const getPreviousContractSections = (
  previousContract?: DataContract
): PreviousContractSections =>
  previousContract
    ? {
        description: previousContract.description ?? '',
        terms: getContractTermsOfUse(previousContract).content,
        sla: previousContract.sla ?? {},
        schema: pruneEmptyChildren(previousContract.schema ?? []),
        security: previousContract.security ?? {},
        semantics: previousContract.semantics ?? [],
      }
    : {};

export interface TaggedSentencePart {
  text: string;
  bold: boolean;
  /** Offset in the sentence, unique per part. */
  start: number;
}

/**
 * Splits a translated sentence on its `<0>…</0>` tags, the markup the SLA messages use for the
 * emphasised label and value, so a diff can mark the value and keep the emphasis.
 */
export const splitTaggedSentence = (sentence: string): TaggedSentencePart[] => {
  const parts: TaggedSentencePart[] = [];
  let cursor = 0;

  for (const match of sentence.matchAll(/<(\d+)>(.*?)<\/\1>/g)) {
    const index = match.index ?? 0;
    if (index > cursor) {
      parts.push({
        text: sentence.slice(cursor, index),
        bold: false,
        start: cursor,
      });
    }
    parts.push({ text: match[2], bold: true, start: index });
    cursor = index + match[0].length;
  }

  if (cursor < sentence.length) {
    parts.push({ text: sentence.slice(cursor), bold: false, start: cursor });
  }

  return parts;
};
