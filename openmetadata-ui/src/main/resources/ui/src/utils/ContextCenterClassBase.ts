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

import type { TFunction } from 'i18next';
import type React from 'react';
import {
  PLACEHOLDER_ROUTE_FQN,
  PLACEHOLDER_ROUTE_ID,
  PLACEHOLDER_ROUTE_SUB_TAB,
  PLACEHOLDER_ROUTE_TAB,
  PLACEHOLDER_ROUTE_VERSION,
  ROUTES,
} from '../constants/constants';
import { EntityTabs } from '../enums/entity.enum';
import { ContextMemory } from '../generated/entity/context/contextMemory';
import { getEncodedFqn } from './StringUtils';

export interface MemoryMetadataItem {
  key: string;
  label: string;
  value: React.ReactNode;
}

export interface ContextCenterBreadcrumbItem {
  label: React.ReactNode;
  href?: string;
  icon?: React.FC<{ className?: string }>;
  ariaLabel?: string;
}

class ContextCenterClassBase {
  public setEmbeddedMode(_flag: boolean): void {
    // no-op in base; overridden in Collate
  }

  public isEmbeddedMode(): boolean {
    return false;
  }

  public getHeaderCardClassName(): string {
    return '';
  }

  public isBreadcrumbInsideCard(): boolean {
    return false;
  }

  public getContainerClassName(): string {
    return '';
  }

  // Classic pages paint the canvas themselves. In AI mode the page sits in the
  // shell's content card, so it stays transparent and the card's surface shows,
  // as on every other AI-mode page. Subclasses extend the root through
  // getContainerClassName() without having to repeat this.
  public getPageContainerClassName(isAiMode = false): string {
    return `${
      isAiMode ? '' : 'tw:bg-canvas'
    } ${this.getContainerClassName()}`.trim();
  }

  public getHomePath(): string {
    return ROUTES.HOME;
  }

  public getContextCenterPath(): string {
    return ROUTES.CONTEXT_CENTER;
  }

  public getArticlesListPath(): string {
    return ROUTES.CONTEXT_CENTER_ARTICLES;
  }

  /** The page an article starts on. */
  public getNewArticlePath(): string {
    return ROUTES.CONTEXT_CENTER_NEW_ARTICLE;
  }

  public getDocumentsListPath(): string {
    return ROUTES.CONTEXT_CENTER_DOCUMENTS;
  }

  /** A document opens in the documents list, previewed. */
  public getDocumentPath(documentId: string): string {
    return `${this.getDocumentsListPath()}?document=${encodeURIComponent(
      documentId
    )}`;
  }

  /** A document's own page: its preview, the text agents read and its memories. */
  public getDocumentPagePath(documentId: string): string {
    return ROUTES.CONTEXT_CENTER_DOCUMENT_DETAIL.replace(
      PLACEHOLDER_ROUTE_ID,
      encodeURIComponent(documentId)
    );
  }

  public getMemoriesListPath(): string {
    return ROUTES.CONTEXT_CENTER_MEMORIES;
  }

  public getAIContextListPath(): string {
    return ROUTES.CONTEXT_CENTER_AI_CONTEXT;
  }

  public getAIContextPath(personaFqn: string): string {
    return ROUTES.CONTEXT_CENTER_AI_CONTEXT_DETAIL.replace(
      PLACEHOLDER_ROUTE_FQN,
      getEncodedFqn(personaFqn)
    );
  }

  public getArticlePath(
    pageName: string,
    tab?: string,
    subTab = 'all'
  ): string {
    let path = tab
      ? ROUTES.CONTEXT_CENTER_ARTICLE_DETAIL_WITH_TAB
      : ROUTES.CONTEXT_CENTER_ARTICLE_DETAIL;

    if (tab === EntityTabs.ACTIVITY_FEED) {
      path = ROUTES.CONTEXT_CENTER_ARTICLE_DETAIL_WITH_SUB_TAB;
      path = path.replace(PLACEHOLDER_ROUTE_SUB_TAB, subTab);
    }

    if (tab) {
      path = path.replace(PLACEHOLDER_ROUTE_TAB, tab);
    }

    return path.replace(PLACEHOLDER_ROUTE_FQN, pageName);
  }

  public getArticleVersionPath(pageName: string, version: string): string {
    return ROUTES.CONTEXT_CENTER_ARTICLE_VERSION.replace(
      PLACEHOLDER_ROUTE_FQN,
      pageName
    ).replace(PLACEHOLDER_ROUTE_VERSION, version);
  }

  public getMemoryMetadataList(_memory: ContextMemory): MemoryMetadataItem[] {
    return [];
  }

  public getMemoryPromptTranslationKey(): string {
    return 'message.what-should-ai-remember';
  }

  public getContextCenterRootBreadcrumb(
    t: TFunction
  ): ContextCenterBreadcrumbItem {
    return {
      label: t('label.context-center'),
      href: this.getContextCenterPath(),
    };
  }
}

const contextCenterClassBase = new ContextCenterClassBase();

export default contextCenterClassBase;
export { ContextCenterClassBase };
