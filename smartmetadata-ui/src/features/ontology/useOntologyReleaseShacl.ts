/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { type Ref, computed, ref, watch } from 'vue';
import { message } from 'ant-design-vue';
import { getOntologyReleaseValidation } from '@/api/ontologyEdit';
import {
  exportOntologyRelease,
  gateValidationReport,
} from '@/api/ontologyRelease';
import { ApiError } from '@/api/client';
import type { OntologyReleaseValidation } from '@/types/ontologyPublication';
import type {
  OntologyReleaseExportFormat,
  OntologyReleaseExportOptions,
} from '@/types/ontologyPublication';

const GATE_STATUS = 422;

/**
 * Official useOntologyReleaseShacl: run validation for a release and honor
 * the 422 SHACL gate on export download.
 */
export function useOntologyReleaseShacl(releaseId: Ref<string | undefined>) {
  const lastReport = ref<OntologyReleaseValidation>();
  const isRunning = ref(false);
  const isDownloading = ref(false);

  const report = computed(() =>
    lastReport.value?.releaseId && lastReport.value.releaseId === releaseId.value
      ? lastReport.value
      : undefined,
  );

  watch(releaseId, () => {
    /* Official: a report only applies to the release it was run against. */
  });

  const showFailure = (error: unknown) => {
    const text =
      error instanceof ApiError
        ? error.message
        : error instanceof Error
          ? error.message
          : String(error);
    void message.error(text);
  };

  const run = async () => {
    if (!releaseId.value) {
      throw new Error('Missing active ontology release');
    }
    isRunning.value = true;
    try {
      lastReport.value = await getOntologyReleaseValidation(releaseId.value);
    } catch (error) {
      showFailure(error);
    } finally {
      isRunning.value = false;
    }
  };

  const download = async (
    request: { format: OntologyReleaseExportFormat; options: OntologyReleaseExportOptions },
    handlers?: { onSuccess?: (file: string) => void },
  ) => {
    if (!releaseId.value) {
      throw new Error('Missing active ontology release');
    }
    isDownloading.value = true;
    try {
      try {
        const file = await exportOntologyRelease(releaseId.value, request.format, request.options);
        handlers?.onSuccess?.(file);
        return file;
      } catch (error) {
        const blocking = gateValidationReport(error);
        if (blocking) {
          lastReport.value = blocking;
          return undefined;
        }
        throw error;
      }
    } catch (error) {
      showFailure(error);
      return undefined;
    } finally {
      isDownloading.value = false;
    }
  };

  return {
    download,
    isDownloading: computed(() => isDownloading.value),
    isRunning: computed(() => isRunning.value),
    report,
    run,
  };
}

export { GATE_STATUS };
