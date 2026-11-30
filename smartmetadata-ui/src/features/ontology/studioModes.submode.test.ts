/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { describe, expect, it } from 'vitest';
import {
  getSubModeCaption,
  getSubModeConfiguration,
  resolveEditSurfaceChange,
  resolveQuerySurfaceChange,
  resolveViewSurfaceChange,
} from './studioModes';

const t = (key: string) => key;

describe('official Studio submode helpers', () => {
  it('uses the official explore and author captions', () => {
    expect(getSubModeCaption('view', t)).toBe('label.explore');
    expect(getSubModeCaption('edit', t)).toBe('label.author');
    expect(getSubModeCaption('query', t)).toBe('label.query');
  });

  it('exposes official view graph and tree surfaces', () => {
    const config = getSubModeConfiguration(
      'view',
      { editSurface: 'graph', viewSurface: 'graph', querySurface: 'console' },
      true,
      true,
      t,
    );
    expect(config).toEqual({
      id: 'graph',
      items: [
        { id: 'graph', label: 'label.graph' },
        { id: 'tree', label: 'label.tree' },
      ],
    });
    expect(resolveViewSurfaceChange('tree')).toBe('tree');
  });

  it('exposes official edit graph and term surfaces only for a native ontology', () => {
    const native = getSubModeConfiguration(
      'edit',
      { editSurface: 'definitions', viewSurface: 'graph', querySurface: 'console' },
      true,
      true,
      t,
    );
    expect(native).toEqual({
      id: 'definitions',
      items: [
        { id: 'graph', label: 'label.graph' },
        { id: 'definitions', label: 'label.term' },
      ],
    });
    const imported = getSubModeConfiguration(
      'edit',
      { editSurface: 'definitions', viewSurface: 'graph', querySurface: 'console' },
      true,
      false,
      t,
    );
    expect(imported).toEqual({
      id: 'graph',
      items: [{ id: 'graph', label: 'label.graph' }],
    });
    expect(resolveEditSurfaceChange('definitions')).toBe('definitions');
  });

  it('exposes official query console and visual-builder surfaces when RDF is on or the ontology is native', () => {
    const surfaces = { editSurface: 'graph', viewSurface: 'graph', querySurface: 'console' } as const;
    const rdf = getSubModeConfiguration('query', surfaces, true, false, t);
    expect(rdf).toEqual({
      id: 'console',
      items: [
        { id: 'console', label: 'label.sparql-console' },
        { id: 'builder', label: 'label.visual-builder' },
      ],
    });
    const nativeWithoutRdf = getSubModeConfiguration('query', surfaces, false, true, t);
    expect(nativeWithoutRdf.items.map((item) => item.id)).toEqual(['console', 'builder']);
    const glossaryWithoutRdf = getSubModeConfiguration('query', surfaces, false, false, t);
    expect(glossaryWithoutRdf).toEqual({ id: 'console', items: [] });
    expect(resolveQuerySurfaceChange('builder')).toBe('builder');
  });
});
