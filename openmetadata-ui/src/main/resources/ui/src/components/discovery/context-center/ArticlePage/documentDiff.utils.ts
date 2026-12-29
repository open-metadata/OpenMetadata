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

/** A text, with where it differs from another one. */
export interface MarkedText {
  doc: Node;
  changes: DocumentChange[];
}

/** Blocks that are read together when two texts stand side by side. */
export interface ComparedRow {
  isChanged: boolean;
  /** Unchanged, and too far from a change to help in reading it. */
  isFarFromChanges: boolean;
  blockCount: number;
  /** What the earlier text says here; unset when it says nothing. */
  before?: MarkedText;
  /** What the later text says here; unset when it says nothing. */
  after?: MarkedText;
  /** Both in one text, what was removed ahead of what took its place. */
  combined: MarkedText;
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

interface ComparedLine extends Line, SideMarks {
  kind?: ChangeKind;
  changes: DocumentChange[];
  /** The line in the earlier text, unless it is new. */
  before?: Line;
  /** The line in the later text, unless it was removed. */
  after?: Line;
}

interface SideMarks {
  /** Keep both versions when a whole block cannot be merged inline. */
  stackBlock?: boolean;
  beforeChanges?: DocumentChange[];
  afterChanges?: DocumentChange[];
}

interface Merged extends SideMarks {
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
/** How many unchanged blocks stay beside a change, to show where it is. */
const BLOCKS_AROUND_CHANGE = 1;
/** Fewer blocks than this take no more room than the button that would hide them. */
const LEAST_HIDDEN_BLOCKS = 2;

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

// Lists with different numbering must remain separate in the combined document.
const sameListMarkup = (left?: Node, right?: Node) =>
  left && right ? left.sameMarkup(right) : left === right;

const isSameLine = (left: Line, right: Line) =>
  sameListMarkup(left.list, right.list) && left.node.eq(right.node);

const isSameItem = ({ attrs: left }: Node, { attrs: right }: Node) =>
  left.kind === right.kind && left.id === right.id && left.url === right.url;

/** Whether a removed line and an added one are the same line, edited. */
const isEdited = (before: Line, after: Line): boolean => {
  if (
    before.node.type !== after.node.type ||
    !sameListMarkup(before.list, after.list)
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
      compared.push({
        ...line,
        kind,
        changes: markAll(line.node, kind),
        [kind === 'removed' ? 'before' : 'after']: line,
      });
    removed.slice(next, end).forEach((line) => void mark(line, 'removed'));
    isNew.forEach((line) => void mark(line, 'added'));
    isNew = [];
    next = end + 1;
  };
  // A lone row replacement between unchanged rows can share no words.
  const replaceRow =
    removed.length === 1 &&
    added.length === 1 &&
    removed[0].node.type.name === 'tableRow' &&
    added[0].node.type.name === 'tableRow';
  const matches = replaceRow ? [0] : findEarlier(removed, added);
  matches.forEach((match, index) => {
    const line = added[index];
    if (match < 0) {
      isNew.push(line);
    } else {
      settle(match);
      const merged = merge(removed[match].node, line.node);
      compared.push({
        ...merged,
        list: line.list,
        kind: 'changed',
        before: removed[match],
        after: line,
      });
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
  let beforeAt = 0;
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
      const same = before.slice(beforeAt, beforeAt + part.value.length);
      compared.push(
        ...part.value.map((line, index) => ({
          ...line,
          changes: [],
          before: same[index],
          after: line,
        }))
      );
    }
    beforeAt += part.added ? 0 : part.value.length;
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
      sameListMarkup(open?.list, list) &&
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

// Project the same edit script onto each document. Reversing the comparison
// can choose a different matching word when words trade places.
const splitWords = (merged: Merged): SideMarks => {
  const beforeChanges: DocumentChange[] = [];
  const afterChanges: DocumentChange[] = [];
  let added = 0;
  let removed = 0;
  for (const change of merged.changes) {
    const { from, to, kind } = change;
    if (kind === 'removed') {
      beforeChanges.push({ ...change, from: from - added, to: to - added });
      removed += to - from;
    } else {
      afterChanges.push({ ...change, from: from - removed, to: to - removed });
      added += to - from;
    }
  }

  return { beforeChanges, afterChanges };
};

const sideContent = (lines: ComparedLine[], side: 'before' | 'after') =>
  joinLines(
    lines.flatMap((line): ComparedLine[] => {
      const own = line[side];
      if (!own) {
        return [];
      }
      const marks = side === 'before' ? line.beforeChanges : line.afterChanges;

      return [{ ...own, changes: marks ?? line.changes }];
    })
  );

const toSide = (
  parent: Node,
  lines: ComparedLine[],
  side: 'before' | 'after'
): MarkedText | undefined => {
  const { content, changes } = sideContent(lines, side);

  return content.size ? { doc: parent.copy(content), changes } : undefined;
};

const markStacked = (
  own: Node,
  changes: DocumentChange[] = [],
  kind: 'added' | 'removed'
): DocumentChange[] => [
  ...markBlock(own, kind),
  ...changes.filter(({ isBlock }) => !isBlock),
];

/** Stack whole-block replacements only when no inline comparison is available. */
const combinedContent = (lines: ComparedLine[]) =>
  joinLines(
    lines.flatMap((line): ComparedLine[] => {
      const { kind, before, after } = line;
      if (kind !== 'changed' || !before || !after || !line.stackBlock) {
        return [line];
      }

      return [
        {
          ...before,
          kind: 'removed',
          changes: markStacked(before.node, line.beforeChanges, 'removed'),
        },
        {
          ...after,
          kind: 'added',
          changes: markStacked(after.node, line.afterChanges, 'added'),
        },
      ];
    })
  );

// Combining incompatible grids could shift values under the wrong headers.
const canCombineTable = (before: Node, after: Node) => {
  const width = after.firstChild?.childCount;

  return [before, after].every((table) =>
    getChildren(table).every(
      (row) =>
        row.childCount === width &&
        getChildren(row).every(
          ({ attrs }) => attrs.colspan === 1 && attrs.rowspan === 1
        )
    )
  );
};

const matchColumns = (type: string, left: Line[], right: Line[]) => {
  const singleCellBlock =
    ['tableCell', 'tableHeader'].includes(type) && left.length === 1;

  return (
    (type === 'tableRow' || singleCellBlock) &&
    left.length === right.length &&
    left.every((line, i) => line.node.type === right[i].node.type && !line.list)
  );
};

const reviewChildren = (before: Node, after: Node, merge: Merge) => {
  const left = toLines(before);
  const right = toLines(after);
  const type = after.type.name;

  // Match cells by column even when the entire value was replaced.
  if (matchColumns(type, left, right)) {
    return right.map((line, i): ComparedLine => {
      const previous = left[i];
      const pair = { before: previous, after: line };
      if (isSameLine(previous, line)) {
        return { ...pair, ...line, changes: [] };
      }

      return { ...pair, ...merge(previous.node, line.node), kind: 'changed' };
    });
  }

  const lines = compareLines(left, right, merge);
  if (type === 'table') {
    for (const line of lines) {
      if (line.kind === 'added' || line.kind === 'removed') {
        line.changes = markBlock(line.node, line.kind);
      }
    }
  }

  return lines;
};

const mergeReview: Merge = (before, after) => {
  if (after.isTextblock) {
    const merged = mergeWords(before, after);
    if (merged.changes.length) {
      return { ...merged, ...splitWords(merged) };
    }
  } else if (!isWhole(after) || after.type.name === 'table') {
    const lines = reviewChildren(before, after, mergeReview);
    if (lines.some(({ kind }) => kind !== undefined)) {
      const { content, changes } = combinedContent(lines);
      const stack = isWhole(after) && !canCombineTable(before, after);

      return {
        stackBlock: stack,
        node: stack ? after : after.copy(content),
        changes: stack ? markBlock(after, 'changed') : move(changes, 1),
        beforeChanges: move(sideContent(lines, 'before').changes, 1),
        afterChanges: move(sideContent(lines, 'after').changes, 1),
      };
    }
  }

  // Only formatting or block attributes changed.
  return {
    stackBlock: isWhole(after),
    node: after,
    changes: markBlock(after, 'changed'),
    beforeChanges: markBlock(before, 'changed'),
    afterChanges: markBlock(after, 'changed'),
  };
};

const toCombined = (parent: Node, lines: ComparedLine[]): MarkedText => {
  const { content, changes } = combinedContent(lines);

  return { doc: parent.copy(content), changes };
};

/** Lines that cannot be shown apart: a list stays whole, so that it keeps its numbers. */
const toBlocks = (lines: ComparedLine[]): ComparedLine[][] => {
  const blocks: ComparedLine[][] = [];
  lines.forEach((line) => {
    const last = blocks.at(-1);
    if (line.list && last?.at(-1)?.list) {
      last.push(line);
    } else {
      blocks.push([line]);
    }
  });

  return blocks;
};

const isChangedBlock = (block: ComparedLine[]) =>
  block.some(({ kind }) => kind !== undefined);

/** Whether a block takes the place of what the row removed, or goes on with it. */
const continuesRow = (row: ComparedLine[], block: ComparedLine[]): boolean => {
  const isOnly = (lines: ComparedLine[], ...kinds: ChangeKind[]) =>
    lines.every(({ kind }) => kind !== undefined && kinds.includes(kind));

  return (
    (isOnly(row, 'removed') && isOnly(block, 'removed', 'added')) ||
    (isOnly(row, 'removed', 'added') && isOnly(block, 'added'))
  );
};

/** Marks the blocks that are far from every change, where there are enough of them to hide. */
const findFarBlocks = (blocks: ComparedLine[][]): boolean[] => {
  const isFar = blocks.map(
    (_, index) =>
      !blocks
        .slice(
          Math.max(index - BLOCKS_AROUND_CHANGE, 0),
          index + BLOCKS_AROUND_CHANGE + 1
        )
        .some(isChangedBlock)
  );
  let start = 0;
  isFar.forEach((far, index) => {
    const isLast = far && !isFar[index + 1];
    if (isLast && index + 1 - start < LEAST_HIDDEN_BLOCKS) {
      isFar.fill(false, start, index + 1);
    }
    start = far && !isLast ? start : index + 1;
  });

  return isFar;
};

/** Splits two texts into rows that say the same, or that take each other's place. */
export const compareInRows = (before: Node, after: Node): ComparedRow[] => {
  const blocks = toBlocks(
    compareLines(toLines(before), toLines(after), mergeReview).filter(isWritten)
  );
  const isFar = findFarBlocks(blocks);
  const rows: {
    lines: ComparedLine[];
    blockCount: number;
    isChanged: boolean;
    isFarFromChanges: boolean;
  }[] = [];
  blocks.forEach((block, index) => {
    const row = rows.at(-1);
    const isChanged = isChangedBlock(block);
    const isFarFromChanges = isFar[index];
    const isSameKind =
      row?.isChanged === isChanged && row.isFarFromChanges === isFarFromChanges;
    if (row && isSameKind && (!isChanged || continuesRow(row.lines, block))) {
      row.lines.push(...block);
      row.blockCount += 1;
    } else {
      rows.push({
        lines: [...block],
        blockCount: 1,
        isChanged,
        isFarFromChanges,
      });
    }
  });

  return rows.map(({ lines, ...row }) => ({
    ...row,
    before: toSide(before, lines, 'before'),
    after: toSide(after, lines, 'after'),
    combined: toCombined(after, lines),
  }));
};
