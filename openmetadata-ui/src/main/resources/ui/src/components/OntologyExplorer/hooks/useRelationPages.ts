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

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { GlossaryTermRelationGraph } from '../../../generated/api/data/glossaryTermRelationGraph';
import { getRelationPage } from '../../../rest/glossaryAPI';
import type {
  OntologyGraphData,
  OntologyNode,
} from '../OntologyExplorer.interface';

const ROOT = 'root';

export const MAX_RELATION_NODES = 500;
export const MAX_RELATION_EDGES = 1000;

interface Cursor {
  after?: string;
  edgeOffset?: number;
}

interface Branch {
  nodes: GlossaryTermRelationGraph['nodes'];
  edges: GlossaryTermRelationGraph['edges'];
  total?: number;
  next?: Cursor;
}

function mergeById<T extends { id: string }>(items: T[]) {
  return [...new Map(items.map((item) => [item.id, item])).values()];
}

function appendPage(
  previous: Branch | undefined,
  page: GlossaryTermRelationGraph
): Branch {
  let next: Cursor | undefined;
  if (page.nextEdgeOffset != null) {
    next = { after: previous?.next?.after, edgeOffset: page.nextEdgeOffset };
  } else if (page.paging?.after) {
    next = { after: page.paging.after };
  }

  return {
    next,
    total: page.paging?.total,
    nodes: mergeById([...(previous?.nodes ?? []), ...page.nodes]),
    edges: mergeById([...(previous?.edges ?? []), ...page.edges]),
  };
}

function combine(
  branches: Map<string, Branch>,
  parentLabel: string
): OntologyGraphData {
  const pages = [...branches.values()];
  const edges = mergeById(pages.flatMap((page) => page.edges)).map((edge) => ({
    ...edge,
    label: edge.relationType === 'parentOf' ? parentLabel : edge.relationType,
  }));
  const connected = new Set(edges.flatMap((edge) => [edge.from, edge.to]));
  const nodes = mergeById(pages.flatMap((page) => page.nodes)).map(
    (node): OntologyNode => ({
      id: node.id,
      label: node.displayName || node.name,
      fullyQualifiedName: node.fullyQualifiedName,
      glossaryId: node.glossaryId,
      group: node.glossaryName,
      type: connected.has(node.id) ? 'glossaryTerm' : 'glossaryTermIsolated',
    })
  );

  return { nodes, edges };
}

// A branch remains visible if any other path from the root still reaches it.
function withoutBranch(branches: Map<string, Branch>, id: string) {
  const result = new Map<string, Branch>();
  const pending = [ROOT];
  while (pending.length) {
    const key = pending.pop() as string;
    const branch = branches.get(key);
    if (branch && key !== id && !result.has(key)) {
      result.set(key, branch);
      pending.push(...branch.nodes.map((node) => node.id));
    }
  }

  return result;
}

export function useRelationPages(glossary?: string, termId?: string) {
  const { t } = useTranslation();
  const [branches, setBranches] = useState(new Map<string, Branch>());
  const [focus, setFocus] = useState<string>();
  const [revision, setRevision] = useState(0);
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState<string>();
  const [capped, setCapped] = useState(false);
  const request = useRef<AbortController>();
  const rootId = focus ?? termId;
  const parentLabel = t('label.parent');
  const graph = useMemo(
    () => (branches.size ? combine(branches, parentLabel) : null),
    [branches, parentLabel]
  );
  const load = useCallback(
    async (current: Map<string, Branch>, key: string) => {
      if (request.current) {
        return;
      }
      const controller = new AbortController();
      request.current = controller;
      setBusy(true);
      setFailed(undefined);
      try {
        const page = await getRelationPage(
          {
            glossary,
            termId: key === ROOT ? rootId : key,
            ...current.get(key)?.next,
          },
          controller.signal
        );
        if (!controller.signal.aborted) {
          const updated = new Map(current).set(
            key,
            appendPage(current.get(key), page)
          );
          const data = combine(updated, parentLabel);
          if (
            data.nodes.length > MAX_RELATION_NODES ||
            data.edges.length > MAX_RELATION_EDGES
          ) {
            setCapped(true);
          } else {
            setBranches(updated);
            setCapped(
              data.nodes.length === MAX_RELATION_NODES ||
                data.edges.length === MAX_RELATION_EDGES
            );
          }
        }
      } catch {
        if (!controller.signal.aborted) {
          setFailed(key);
        }
      } finally {
        if (!controller.signal.aborted) {
          request.current = undefined;
          setBusy(false);
        }
      }
    },
    [glossary, rootId, parentLabel]
  );

  useEffect(() => {
    setFocus(undefined);
  }, [glossary, termId]);
  useEffect(() => {
    setBranches(new Map());
    setCapped(false);
    setFailed(undefined);
    if (glossary || rootId) {
      void load(new Map(), ROOT);
    } else {
      setBusy(false);
    }

    return () => {
      request.current?.abort();
      request.current = undefined;
    };
  }, [load, revision, glossary, rootId]);

  const root = branches.get(ROOT);

  return {
    graph,
    busy,
    failed,
    capped,
    rootId,
    focus,
    total: root?.total,
    hasMore: Boolean(root?.next),
    more: () => load(branches, ROOT),
    retry: () => load(branches, failed ?? ROOT),
    expand: (id: string) => load(branches, id),
    expanded: (id: string) => branches.has(id),
    canExpand: (id: string) =>
      !capped && (!branches.has(id) || Boolean(branches.get(id)?.next)),
    collapse: (id: string) => {
      setBranches(withoutBranch(branches, id));
      setCapped(false);
      setFailed(undefined);
    },
    recenter: setFocus,
    refresh: useCallback(() => setRevision((value) => value + 1), []),
  };
}
