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
import { Fragment, Node } from '@tiptap/pm/model';
import { diffArrays } from 'diff';

export type ChangeKind = 'added' | 'changed' | 'removed';

/** A place in the combined document that differs between the two that were compared. */
export interface DocumentChange {
  kind: ChangeKind;
  from: number;
  to: number;
  /** Whether it is a whole block, such as a table, instead of words. */
  isBlock: boolean;
}

export interface DocumentComparison {
  /** The later text, with what was removed from the earlier one still in its place. */
  doc: Node;
  changes: DocumentChange[];
  /** The blocks and list items that differ, for summing up. */
  blocks: Record<ChangeKind, Node[]>;
}

/** A block, or one item of a list: what counts as one line of an article. */
interface Line {
  node: Node;
  list?: Node;
}

interface ComparedLine extends Line {
  kind?: ChangeKind;
  changes: DocumentChange[];
}

interface Merged {
  node: Node;
  changes: DocumentChange[];
}

/** Combines a line with its edited form. A line can hold others, so this calls itself for those. */
type Merge = (before: Node, after: Node) => Merged;

const LISTS = new Set(['bulletList', 'orderedList', 'taskList']);
/** Blocks that are marked as a whole. */
const WHOLE_BLOCKS = new Set([
  'catalogItem',
  'fileAttachment',
  'horizontalRule',
  'table',
  'verifiedQuery',
]);
const WORDS = /\s+|[\p{L}\p{N}_]+|[^\p{L}\p{N}_\s]/gu;
/** Stands for a mention or a line break, which take one place in the text. */
const INLINE_BLOCK = '\ufffc';
/** Lines that share fewer of their words are two lines, not one that was edited. */
const LEAST_SHARED_WORDS = 0.3;

const isWhole = ({ type, isAtom }: Node) =>
  WHOLE_BLOCKS.has(type.name) || isAtom;

const getChildren = ({ content }: Pick<Node, 'content'>): Node[] => {
  const children: Node[] = [];
  content.forEach((child) => void children.push(child));

  return children;
};

const toLines = (parent: Pick<Node, 'content'>): Line[] =>
  getChildren(parent).flatMap((node) =>
    LISTS.has(node.type.name)
      ? getChildren(node).map((item) => ({ node: item, list: node }))
      : [{ node }]
  );

const getWords = (node: Node): string[] =>
  node
    .textBetween(0, node.content.size, ' ', INLINE_BLOCK)
    .match(WORDS)
    ?.map(String) ?? [];

const move = (changes: DocumentChange[], by: number): DocumentChange[] =>
  changes.map((change) => ({
    ...change,
    from: change.from + by,
    to: change.to + by,
  }));

const markBlock = (node: Node, kind: ChangeKind): DocumentChange[] => [
  { kind, from: 0, to: node.nodeSize, isBlock: true },
];

/** Marks everything a block says, or the block itself when it says nothing in words. */
const markAll = (node: Node, kind: ChangeKind): DocumentChange[] => {
  if (isWhole(node)) {
    return markBlock(node, kind);
  }
  if (node.isTextblock) {
    const { size } = node.content;

    return size > 0 ? [{ kind, from: 1, to: 1 + size, isBlock: false }] : [];
  }
  const changes: DocumentChange[] = [];
  node.forEach((child, offset) => {
    changes.push(...move(markAll(child, kind), offset + 1));
  });

  return changes;
};

const mergeWords = (before: Node, after: Node): Merged => {
  let content = Fragment.empty;
  let beforeAt = 0;
  let afterAt = 0;
  const changes: DocumentChange[] = [];
  diffArrays(getWords(before), getWords(after)).forEach((part) => {
    const { length } = part.value.join('');
    const from = 1 + content.size;
    const kept = part.removed
      ? before.content.cut(beforeAt, beforeAt + length)
      : after.content.cut(afterAt, afterAt + length);
    content = content.append(kept);
    beforeAt += part.added ? 0 : length;
    afterAt += part.removed ? 0 : length;
    if (part.added || part.removed) {
      changes.push({
        kind: part.added ? 'added' : 'removed',
        from,
        to: from + length,
        isBlock: false,
      });
    }
  });

  return { node: after.copy(content), changes };
};

const isSameLine = (left: Line, right: Line) =>
  left.list?.type === right.list?.type && left.node.eq(right.node);

const isSameItem = ({ attrs: left }: Node, { attrs: right }: Node) =>
  left.kind === right.kind && left.id === right.id && left.url === right.url;

/** Whether a removed line and an added one are the same line, edited. */
const isEdited = (before: Line, after: Line): boolean => {
  if (
    before.node.type !== after.node.type ||
    before.list?.type !== after.list?.type
  ) {
    return false;
  }
  if (isWhole(before.node)) {
    return isSameItem(before.node, after.node);
  }
  const isWord = (word: string) => word.trim() !== '';
  const earlier = new Set(getWords(before.node).filter(isWord));
  const later = new Set(getWords(after.node).filter(isWord));
  const shared = [...later].filter((word) => earlier.has(word)).length;

  return shared >= LEAST_SHARED_WORDS * Math.max(earlier.size, later.size, 1);
};

/** Finds which removed line each added one was before; matches keep the order of both. */
const findEarlier = (removed: Line[], added: Line[]): number[] => {
  let next = 0;

  return added.map((line) => {
    const match = removed.findIndex(
      (earlier, index) => index >= next && isEdited(earlier, line)
    );
    next = match < 0 ? next : match + 1;

    return match;
  });
};

const compareRun = (
  removed: Line[],
  added: Line[],
  merge: Merge
): ComparedLine[] => {
  const compared: ComparedLine[] = [];
  let next = 0;
  let isNew: Line[] = [];
  /** What was removed stands before what took its place. */
  const settle = (end: number) => {
    const mark = (line: Line, kind: ChangeKind) =>
      compared.push({ ...line, kind, changes: markAll(line.node, kind) });
    removed.slice(next, end).forEach((line) => void mark(line, 'removed'));
    isNew.forEach((line) => void mark(line, 'added'));
    isNew = [];
    next = end + 1;
  };
  findEarlier(removed, added).forEach((match, index) => {
    const line = added[index];
    if (match < 0) {
      isNew.push(line);
    } else {
      settle(match);
      const merged = merge(removed[match].node, line.node);
      compared.push({ ...merged, list: line.list, kind: 'changed' });
    }
  });
  settle(removed.length);

  return compared;
};

const compareLines = (
  before: Line[],
  after: Line[],
  merge: Merge
): ComparedLine[] => {
  const compared: ComparedLine[] = [];
  let removed: Line[] = [];
  const settle = (added: Line[] = []) => {
    compared.push(...compareRun(removed, added, merge));
    removed = [];
  };
  diffArrays(before, after, { comparator: isSameLine }).forEach((part) => {
    if (part.removed) {
      removed = part.value;
    } else if (part.added) {
      settle(part.value);
    } else {
      settle();
      compared.push(...part.value.map((line) => ({ ...line, changes: [] })));
    }
  });
  settle();

  return compared;
};

/** Puts lines back into the lists they came from. */
const joinLines = (
  lines: ComparedLine[]
): { content: Fragment; changes: DocumentChange[] } => {
  const blocks: Node[] = [];
  const changes: DocumentChange[] = [];
  let at = 0;
  let open: { list: Node; later?: Node; items: Node[] } | undefined;
  const close = () => {
    if (open) {
      blocks.push(open.list.copy(Fragment.from(open.items)));
      at += 1;
    }
    open = undefined;
  };
  lines.forEach(({ node, list, kind, changes: inside }) => {
    const later = kind === 'removed' ? undefined : list;
    const continues =
      open?.list.type === list?.type &&
      (!later || !open?.later || open.later === later);
    if (!continues) {
      close();
    }
    if (list) {
      if (!open) {
        open = { list, items: [] };
        at += 1;
      }
      open.later ??= later;
      open.items.push(node);
    } else {
      blocks.push(node);
    }
    changes.push(...move(inside, at));
    at += node.nodeSize;
  });
  close();

  return { content: Fragment.from(blocks), changes };
};

const mergeContent = (before: Node, after: Node, merge: Merge): Merged => {
  const { content, changes } = joinLines(
    compareLines(toLines(before), toLines(after), merge)
  );

  return { node: after.copy(content), changes: move(changes, 1) };
};

const mergeEdited: Merge = (before, after) => {
  let merged: Merged = { node: after, changes: [] };
  if (!isWhole(after)) {
    merged = after.isTextblock
      ? mergeWords(before, after)
      : mergeContent(before, after, mergeEdited);
  }

  // Other formatting or another setting, with the same words.
  return merged.changes.length > 0
    ? merged
    : { node: after, changes: markBlock(after, 'changed') };
};

const isWritten = ({ node }: Line) => isWhole(node) || node.content.size > 0;

/** Combines two texts into one that shows what the later one changed. */
export const compareDocuments = (
  before: Node | undefined,
  after: Node
): DocumentComparison => {
  const lines = compareLines(
    before ? toLines(before) : [],
    toLines(after),
    mergeEdited
  );
  const { content, changes } = joinLines(lines);
  const getBlocks = (kind: ChangeKind) =>
    lines
      .filter((line) => line.kind === kind && isWritten(line))
      .map(({ node }) => node);

  return {
    doc: after.copy(content),
    changes,
    blocks: {
      added: getBlocks('added'),
      changed: getBlocks('changed'),
      removed: getBlocks('removed'),
    },
  };
};
