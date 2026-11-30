/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

/**
 * Official OntologyExplorerPage studio modes. Review has no tab;
 * a memory "view draft" link (`?draft=`) still opens it. Mode is
 * internal state, not a URL tab, except that leftover
 * `/govern/ontology/studio` replace-navigates onto official
 * `/governance/ontology` and can request edit via history state.
 */
export type StudioMode = 'view' | 'edit' | 'query' | 'ai' | 'review';

export interface StudioModeTab {
  id: StudioMode;
  labelKey: string;
}

export function computeModeTabs(
  canEditOntology: boolean,
  isOntologyAiEnabled: boolean,
): StudioModeTab[] {
  const editModeTabs: StudioModeTab[] = canEditOntology
    ? [{ id: 'edit', labelKey: 'label.edit' }]
    : [];
  const aiModeTabs: StudioModeTab[] = isOntologyAiEnabled
    ? [{ id: 'ai', labelKey: 'label.ai' }]
    : [];
  return [
    { id: 'view', labelKey: 'label.view' },
    ...editModeTabs,
    { id: 'query', labelKey: 'label.query' },
    ...aiModeTabs,
  ];
}

export function studioModeFor(draftId?: string): StudioMode {
  return draftId ? 'review' : 'view';
}

export function readPendingStudioMode(state: unknown): StudioMode | undefined {
  const mode = (state as { ontologyStudioMode?: unknown } | null)?.ontologyStudioMode;
  if (mode === 'view' || mode === 'edit' || mode === 'query' || mode === 'ai' || mode === 'review') {
    return mode;
  }
  return undefined;
}

export function linkedDraftId(query: Record<string, unknown> | { draft?: unknown }): string | undefined {
  const raw = (query as { draft?: unknown }).draft;
  return typeof raw === 'string' && raw.trim() ? raw : undefined;
}


export type ViewSurface = 'graph' | 'tree';
export type EditSurface = 'graph' | 'definitions';
export type QuerySurface = 'console' | 'builder';

export interface StudioTab {
  id: string;
  label: string;
}

export interface StudioSubMode {
  id: string;
  items: StudioTab[];
}

export function getSubModeCaption(
  mode: 'view' | 'edit' | 'query' | 'ai' | 'review',
  t: (key: string) => string,
): string {
  if (mode === 'view') {
    return t('label.explore');
  }
  if (mode === 'edit') {
    return t('label.author');
  }
  return t('label.query');
}

export function getViewSubModeConfiguration(
  viewSurface: ViewSurface,
  t: (key: string) => string,
): StudioSubMode {
  return {
    id: viewSurface,
    items: [
      { id: 'graph', label: t('label.graph') },
      { id: 'tree', label: t('label.tree') },
    ],
  };
}

export function getQuerySubModeConfiguration(
  querySurface: QuerySurface,
  isRdfEnabled: boolean,
  showVisualBuilder: boolean,
  t: (key: string) => string,
): StudioSubMode {
  return {
    id: querySurface,
    items: isRdfEnabled
      ? [
          { id: 'console', label: t('label.sparql-console') },
          ...(showVisualBuilder ? [{ id: 'builder', label: t('label.visual-builder') }] : []),
        ]
      : [],
  };
}

export function getSubModeConfiguration(
  mode: 'view' | 'edit' | 'query' | 'ai' | 'review',
  surfaces: {
    editSurface: EditSurface;
    viewSurface: ViewSurface;
    querySurface: QuerySurface;
  },
  isRdfEnabled: boolean,
  isNativeOntology: boolean,
  t: (key: string) => string,
): StudioSubMode {
  const configByMode: Record<typeof mode, () => StudioSubMode> = {
    ai: () => ({ id: 'ai', items: [] }),
    edit: () => ({
      id: isNativeOntology ? surfaces.editSurface : 'graph',
      items: [
        { id: 'graph', label: t('label.graph') },
        ...(isNativeOntology ? [{ id: 'definitions', label: t('label.term') }] : []),
      ],
    }),
    query: () => getQuerySubModeConfiguration(
      surfaces.querySurface,
      isRdfEnabled || isNativeOntology,
      true,
      t,
    ),
    review: () => ({ id: 'review', items: [] }),
    view: () => getViewSubModeConfiguration(surfaces.viewSurface, t),
  };
  return configByMode[mode]();
}

export function resolveViewSurfaceChange(id: string): ViewSurface | undefined {
  return id === 'graph' || id === 'tree' ? id : undefined;
}

export function resolveEditSurfaceChange(id: string): EditSurface | undefined {
  return id === 'graph' || id === 'definitions' ? id : undefined;
}

export function resolveQuerySurfaceChange(id: string): QuerySurface | undefined {
  return id === 'console' || id === 'builder' ? id : undefined;
}
