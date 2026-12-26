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
import { create } from 'zustand';
import { PagePlacement } from '../interface/knowledge-center.interface';

export type ContextCenterMenuTreeName = 'articles' | 'documents';

export interface NewArticle {
  id: string;
  fqn: string;
  /** The ids of the owners and domains it was created with. */
  ownersAndDomains: string[];
}

interface ContextCenterMenuStore {
  /** Whether the Articles and Documents menu items show their tree. */
  openTrees: Record<ContextCenterMenuTreeName, boolean>;
  /** The open levels of each tree, kept while the person moves between pages. */
  expandedKeys: Record<ContextCenterMenuTreeName, string[]>;
  /** The folder the next upload goes to; unset uploads to the top level. */
  uploadFolderFqn?: string;
  /** Goes up with every upload started from the menu, for the list that shows the files. */
  uploadCount: number;
  /** Where the article folder being named will go; set while its dialog is open. */
  articleFolderPlacement?: PagePlacement;
  /** The title last typed on an article page; the menu shows it before search has the new name. */
  typedTitle?: { fqn: string; title: string };
  /** The article page on screen. */
  openArticleFqn?: string;
  /** The article created last from here; it is removed if it is left untouched. */
  newArticle?: NewArticle;
  setTreeOpen: (tree: ContextCenterMenuTreeName, isOpen: boolean) => void;
  setExpandedKeys: (tree: ContextCenterMenuTreeName, keys: string[]) => void;
  /** Opens the given levels without closing any other. */
  expandKeys: (tree: ContextCenterMenuTreeName, keys: string[]) => void;
  setUploadFolderFqn: (folderFqn?: string) => void;
  countUpload: () => void;
  setArticleFolderPlacement: (placement?: PagePlacement) => void;
  setTypedTitle: (fqn: string, title: string) => void;
  clearTypedTitle: () => void;
  setOpenArticleFqn: (fqn?: string) => void;
  setNewArticle: (article?: NewArticle) => void;
}

export const useContextCenterMenuStore = create<ContextCenterMenuStore>()(
  (set) => ({
    openTrees: { articles: false, documents: false },
    expandedKeys: { articles: [], documents: [] },
    uploadFolderFqn: undefined,
    uploadCount: 0,
    articleFolderPlacement: undefined,
    typedTitle: undefined,
    openArticleFqn: undefined,
    newArticle: undefined,

    setTreeOpen: (tree, isOpen) =>
      set((state) => ({ openTrees: { ...state.openTrees, [tree]: isOpen } })),

    setExpandedKeys: (tree, keys) =>
      set((state) => ({
        expandedKeys: { ...state.expandedKeys, [tree]: keys },
      })),

    expandKeys: (tree, keys) =>
      set((state) => {
        const current = state.expandedKeys[tree];
        const missing = keys.filter((key) => !current.includes(key));

        return missing.length === 0
          ? state
          : {
              expandedKeys: {
                ...state.expandedKeys,
                [tree]: [...current, ...missing],
              },
            };
      }),

    setUploadFolderFqn: (uploadFolderFqn) => set({ uploadFolderFqn }),

    countUpload: () =>
      set(({ uploadCount }) => ({ uploadCount: uploadCount + 1 })),

    setArticleFolderPlacement: (articleFolderPlacement) =>
      set({ articleFolderPlacement }),

    setTypedTitle: (fqn, title) => set({ typedTitle: { fqn, title } }),

    clearTypedTitle: () => set({ typedTitle: undefined }),

    setOpenArticleFqn: (openArticleFqn) => set({ openArticleFqn }),

    setNewArticle: (newArticle) => set({ newArticle }),
  })
);
