/** Official OntologyLibrary.utils: default, dependency-aware module selection, and totals. */

export interface OntologyPackModuleSelection {
  id: string;
  name: string;
  description?: string;
  format?: string;
  conceptCount?: number;
  relationshipCount?: number;
  dependencies?: string[];
  selectedByDefault?: boolean;
  resourcePath?: string;
  sha256?: string;
  sourceUrl?: string;
}

export interface OntologyPackManifestLike {
  modules?: OntologyPackModuleSelection[];
}

export function defaultModuleIds(pack: OntologyPackManifestLike): string[] {
  return (pack.modules ?? [])
    .filter((module) => module.selectedByDefault && module.id)
    .map((module) => module.id);
}

export function updateModuleSelection(
  pack: OntologyPackManifestLike,
  selectedIds: string[],
  moduleId: string,
  selected: boolean,
): string[] {
  const modules = pack.modules ?? [];
  const next = new Set(selectedIds);

  if (selected) {
    const pending = [moduleId];

    while (pending.length > 0) {
      const currentId = pending.pop();
      if (!currentId || next.has(currentId)) {
        continue;
      }

      next.add(currentId);
      const current = modules.find((module) => module.id === currentId);
      pending.push(...(current?.dependencies ?? []));
    }
  } else {
    next.delete(moduleId);

    let changed = true;
    while (changed) {
      changed = false;
      for (const module of modules) {
        if (
          module.id &&
          next.has(module.id) &&
          (module.dependencies ?? []).some((dependency) => !next.has(dependency))
        ) {
          next.delete(module.id);
          changed = true;
        }
      }
    }
  }

  return modules
    .map((module) => module.id)
    .filter((id): id is string => Boolean(id) && next.has(id));
}

export function selectedModuleTotals(
  pack: OntologyPackManifestLike,
  selectedIds: string[],
): { concepts: number; relationships: number } {
  const selected = new Set(selectedIds);

  return (pack.modules ?? []).reduce(
    (totals, module) => {
      if (!module.id || !selected.has(module.id)) {
        return totals;
      }

      return {
        concepts: totals.concepts + (module.conceptCount ?? 0),
        relationships: totals.relationships + (module.relationshipCount ?? 0),
      };
    },
    { concepts: 0, relationships: 0 },
  );
}
