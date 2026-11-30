import { describe, expect, it } from 'vitest';
import type { OntologyPackManifestLike } from './ontologyLibrary.utils';
import {
  defaultModuleIds,
  selectedModuleTotals,
  updateModuleSelection,
} from './ontologyLibrary.utils';

const PACK: OntologyPackManifestLike = {
  modules: [
    {
      conceptCount: 2,
      dependencies: [],
      description: 'Core',
      format: 'Turtle',
      id: 'core',
      name: 'Core',
      relationshipCount: 1,
      selectedByDefault: true,
    },
    {
      conceptCount: 3,
      dependencies: ['core'],
      description: 'Clinical',
      format: 'Turtle',
      id: 'clinical',
      name: 'Clinical',
      relationshipCount: 2,
      selectedByDefault: false,
    },
    {
      conceptCount: 5,
      dependencies: ['clinical'],
      description: 'Workflow',
      format: 'Turtle',
      id: 'workflow',
      name: 'Workflow',
      relationshipCount: 4,
      selectedByDefault: false,
    },
  ],
};

describe('OntologyLibrary utils', () => {
  it('includes dependencies while preserving manifest order', () => {
    expect(updateModuleSelection(PACK, [], 'workflow', true)).toEqual([
      'core',
      'clinical',
      'workflow',
    ]);
  });

  it('removes dependent modules when a prerequisite is deselected', () => {
    expect(
      updateModuleSelection(PACK, ['core', 'clinical', 'workflow'], 'clinical', false),
    ).toEqual(['core']);
  });

  it('derives defaults and live totals from selected modules', () => {
    const selectedIds = defaultModuleIds(PACK);

    expect(selectedIds).toEqual(['core']);
    expect(selectedModuleTotals(PACK, ['core', 'clinical'])).toEqual({
      concepts: 5,
      relationships: 3,
    });
  });
});
