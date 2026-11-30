/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import { inject, type InjectionKey } from 'vue';

export interface OntologyDraftGuardApi {
  setDirty: (id: string, dirty: boolean) => void;
  setLocked: (id: string, locked: boolean) => void;
  guard: (action: () => void) => void;
  runConfirmed: (action: () => void) => void;
}

const noOp = (_id: string, _next: boolean): void => undefined;
const passthrough = (action: () => void) => action();

/** Official OntologyDraftContext default: guard is a no-op passthrough when no provider is mounted. */
export const defaultOntologyDraftGuard: OntologyDraftGuardApi = {
  setDirty: noOp,
  setLocked: noOp,
  guard: passthrough,
  runConfirmed: passthrough,
};

export const ontologyDraftGuardKey: InjectionKey<OntologyDraftGuardApi> = Symbol('ontologyDraftGuard');

export function useOntologyDraftContext(): OntologyDraftGuardApi {
  return inject(ontologyDraftGuardKey, defaultOntologyDraftGuard);
}

/** Official useOntologyDraftGuard: the provider's guard, or a no-op outside the provider. */
export function useOntologyDraftGuard(): OntologyDraftGuardApi['guard'] {
  return useOntologyDraftContext().guard;
}
