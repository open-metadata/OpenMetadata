/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { asNumber, asRecord, asString, mapEntityRefs, parsePaged } from '@/api/json';
import { parseRecognizerFeedbackPayload } from '@/catalog/recognizerFeedback';
import { parseTaskSuggestionPayload } from '@/catalog/taskSuggestions';
import type { Paged } from '@/types/admin';
import type {
  CollaborationTask,
  CreateTaskRequest,
  DataAccessRequestPayload,
  MemoryConflictReviewPayload,
  ResolveTaskRequest,
  TaskAvailableTransition,
  TaskComment,
  TaskResolutionDetail,
} from '@/types/collaboration';
import type { JsonPatchOp } from '@/admin/jsonPatch';
import { apiRequest } from './client';

export const TASK_LIST_FIELDS = 'assignees,about,createdBy';
// availableTransitions + resolution are requested explicitly (D-F13):
// the server's single-GET default field set carries availableTransitions
// but not resolution, and an explicit fields param replaces the default
// outright — without them here the detail view never sees either.
export const TASK_DETAIL_FIELDS =
  'assignees,reviewers,watchers,about,domains,comments,createdBy,payload,availableTransitions,resolution';

export interface ListTasksQuery {
  limit?: number;
  after?: string;
  status?: string;
  statusGroup?: string;
  category?: string;
  type?: string;
  aboutEntity?: string;
  /** Official TaskResource: assignee / createdBy / mentionedUser FQNs. */
  assignee?: string;
  createdBy?: string;
  mentionedUser?: string;
  domain?: string;
  /** Field list override; defaults to TASK_LIST_FIELDS. Review lists need payload. */
  fields?: string;
}

/** Pin TaskCount schema (openmetadata-spec …/tasks/taskCount.json). */
export interface TaskCount {
  approved?: number;
  completed?: number;
  granted?: number;
  inProgress?: number;
  open?: number;
  total?: number;
}

export interface GetTaskCountsQuery {
  assignee?: string;
  createdBy?: string;
  aboutEntity?: string;
  mentionedUser?: string;
  view?: string;
  domain?: string;
}

function mapComments(value: unknown): TaskComment[] {
  if (!Array.isArray(value)) {
    return [];
  }
  return value.flatMap((item) => {
    const rec = asRecord(item);
    if (!rec) {
      return [];
    }
    const message = asString(rec.message);
    if (!message) {
      return [];
    }
    return [
      {
        id: asString(rec.id) || undefined,
        message,
        createdAt: asNumber(rec.createdAt),
        author: mapEntityRefs(rec.author ? [rec.author] : [])[0],
      },
    ];
  });
}

function mapDataAccessPayload(value: unknown): DataAccessRequestPayload | undefined {
  const rec = asRecord(value);
  if (!rec) {
    return undefined;
  }
  const accessType = asString(rec.accessType);
  if (!accessType) {
    return undefined;
  }
  const columns = Array.isArray(rec.columns)
    ? rec.columns.filter((item): item is string => typeof item === 'string' && item.length > 0)
    : undefined;
  const assets = mapEntityRefs(rec.assets);
  return {
    accessType,
    requestedAccess: asString(rec.requestedAccess) || undefined,
    columns: columns?.length ? columns : undefined,
    duration: asString(rec.duration) || undefined,
    reason: asString(rec.reason) || undefined,
    assets: assets.length ? assets : undefined,
    ticketId: asString(rec.ticketId) || undefined,
    expirationDate: asNumber(rec.expirationDate),
    manualGrantReason: asString(rec.manualGrantReason) || undefined,
  };
}

function mapAvailableTransitions(value: unknown): TaskAvailableTransition[] {
  if (!Array.isArray(value)) {
    return [];
  }
  return value.flatMap((item) => {
    const rec = asRecord(item);
    const id = rec ? asString(rec.id) : '';
    const label = rec ? asString(rec.label) : '';
    const targetStageId = rec ? asString(rec.targetStageId) : '';
    const targetTaskStatus = rec ? asString(rec.targetTaskStatus) : '';
    if (!rec || !id || !label) {
      return [];
    }
    return [
      {
        id,
        label,
        formRef: asString(rec.formRef) || undefined,
        requiresComment: typeof rec.requiresComment === 'boolean' ? rec.requiresComment : undefined,
        resolutionType: asString(rec.resolutionType) || undefined,
        targetStageId,
        targetTaskStatus,
      },
    ];
  });
}

function mapReviewPayload(value: unknown): MemoryConflictReviewPayload | undefined {
  const rec = asRecord(value);
  if (!rec || !Array.isArray(rec.disputes)) {
    return undefined;
  }
  const disputes = rec.disputes.flatMap((item) => {
    const dispute = asRecord(item);
    const memory = dispute ? mapEntityRefs(dispute.memory ? [dispute.memory] : [])[0] : undefined;
    if (!memory?.id) {
      return [];
    }
    const detectedAt = dispute ? asNumber(dispute.detectedAt) : undefined;
    return [{ memory, ...(detectedAt !== undefined ? { detectedAt } : {}) }];
  });
  return { disputes };
}

function mapTaskResolution(value: unknown): TaskResolutionDetail | undefined {
  const rec = asRecord(value);
  if (!rec) {
    return undefined;
  }
  return {
    type: asString(rec.type) || undefined,
    resolvedBy: mapEntityRefs(rec.resolvedBy ? [rec.resolvedBy] : [])[0],
    resolvedAt: asNumber(rec.resolvedAt),
    comment: asString(rec.comment) || undefined,
    newValue: asString(rec.newValue) || undefined,
  };
}

function mapTask(raw: Record<string, unknown>): CollaborationTask | null {
  const id = asString(raw.id);
  if (!id) {
    return null;
  }
  const isDar = asString(raw.type) === 'DataAccessRequest';
  const isReview = asString(raw.type) === 'MemoryConflictReview';
  return {
    id,
    taskId: asString(raw.taskId) || undefined,
    name: asString(raw.name) || undefined,
    displayName: asString(raw.displayName) || undefined,
    description: asString(raw.description) || undefined,
    category: asString(raw.category) || undefined,
    type: asString(raw.type) || undefined,
    status: asString(raw.status) || undefined,
    priority: asString(raw.priority) || undefined,
    about: mapEntityRefs(raw.about ? [raw.about] : [])[0],
    assignees: mapEntityRefs(raw.assignees),
    createdBy: mapEntityRefs(raw.createdBy ? [raw.createdBy] : [])[0],
    createdAt: asNumber(raw.createdAt),
    comments: mapComments(raw.comments),
    payload: isDar ? mapDataAccessPayload(raw.payload) : undefined,
    suggestionPayload: isDar ? undefined : parseTaskSuggestionPayload(raw.payload),
    reviewPayload: isReview ? mapReviewPayload(raw.payload) : undefined,
    rawPayload: isDar ? undefined : (asRecord(raw.payload) ?? undefined),
    availableTransitions: mapAvailableTransitions(raw.availableTransitions),
    feedbackPayload: parseRecognizerFeedbackPayload(raw.payload),
    resolution: mapTaskResolution(raw.resolution),
  };
}

function requireTask(raw: Record<string, unknown>, action: string): CollaborationTask {
  const mapped = mapTask(raw);
  if (!mapped) {
    throw new Error(`${action} succeeded but the response had no task`);
  }
  return mapped;
}

/** Official getTaskCounts (rest/tasksAPI.ts): GET /v1/tasks/count. */
export function getTaskCounts(query: GetTaskCountsQuery = {}): Promise<TaskCount> {
  return apiRequest<TaskCount>('/v1/tasks/count', { query });
}

export function listTasks(query: ListTasksQuery = {}): Promise<Paged<CollaborationTask>> {
  return apiRequest<unknown>('/v1/tasks', {
    query: {
      fields: query.fields ?? TASK_LIST_FIELDS,
      limit: query.limit ?? 50,
      after: query.after,
      status: query.status,
      statusGroup: query.statusGroup,
      category: query.category,
      type: query.type,
      aboutEntity: query.aboutEntity,
      assignee: query.assignee,
      createdBy: query.createdBy,
      mentionedUser: query.mentionedUser,
      domain: query.domain,
    },
  }).then((payload) => parsePaged(payload, mapTask));
}

/**
 * Official listMyAssignedTasks (rest/tasksAPI.ts): GET /v1/tasks/assigned,
 * filtered by the current user and their teams server-side, cursor-paged
 * (before/after via listInternal) — never the offset mode of
 * listDataAccessRequests. The My Tasks widget calls it with
 * fields=assignees,createdBy,about,payload, limit=100 and
 * statusGroup=open (official useMyTasks); no type default — the widget
 * wants every open task, not only MemoryConflictReview. Callers that
 * need one type pass `type` explicitly (G-21 passes
 * MemoryConflictReview). The review payload mapping (R-W13-2) is done:
 * mapTask fills reviewPayload for MemoryConflictReview tasks.
 */
export interface ListMyAssignedTasksQuery {
  limit?: number;
  after?: string;
  before?: string;
  type?: string;
  status?: string;
  statusGroup?: string;
  fields?: string;
}

export function listMyAssignedTasks(
  query: ListMyAssignedTasksQuery = {},
): Promise<Paged<CollaborationTask>> {
  return apiRequest<unknown>('/v1/tasks/assigned', {
    query: {
      fields: query.fields ?? 'assignees,createdBy,about,payload',
      limit: query.limit ?? 100,
      after: query.after,
      before: query.before,
      type: query.type,
      status: query.status,
      statusGroup: query.statusGroup,
    },
  }).then((payload) => parsePaged(payload, mapTask));
}

/**
 * Official listMyCreatedTasks (rest/tasksAPI.ts): GET /v1/tasks/created.
 */
export function listMyCreatedTasks(
  query: ListMyAssignedTasksQuery = {},
): Promise<Paged<CollaborationTask>> {
  return apiRequest<unknown>('/v1/tasks/created', {
    query: {
      fields: query.fields ?? TASK_LIST_FIELDS,
      limit: query.limit ?? 50,
      after: query.after,
      before: query.before,
      type: query.type,
      status: query.status,
      statusGroup: query.statusGroup,
    },
  }).then((payload) => parsePaged(payload, mapTask));
}

/**
 * Official listMyVisibleTasks (rest/tasksAPI.ts): GET /v1/tasks/visible.
 * Official getTaskData uses this on the viewer's own profile (OWNER_OR_FOLLOWS / ALL).
 */
export function listMyVisibleTasks(
  query: ListMyAssignedTasksQuery = {},
): Promise<Paged<CollaborationTask>> {
  return apiRequest<unknown>('/v1/tasks/visible', {
    query: {
      fields: query.fields ?? TASK_LIST_FIELDS,
      limit: query.limit ?? 50,
      after: query.after,
      before: query.before,
      type: query.type,
      status: query.status,
      statusGroup: query.statusGroup,
    },
  }).then((payload) => parsePaged(payload, mapTask));
}

export async function getTask(id: string): Promise<CollaborationTask> {
  const raw = await apiRequest<Record<string, unknown>>(`/v1/tasks/${encodeURIComponent(id)}`, {
    query: { fields: TASK_DETAIL_FIELDS },
  });
  return requireTask(raw, 'Get task');
}

export async function createTask(body: CreateTaskRequest): Promise<CollaborationTask> {
  const raw = await apiRequest<Record<string, unknown>>('/v1/tasks', {
    method: 'POST',
    json: {
      category: body.category,
      type: body.type,
      name: body.name,
      displayName: body.displayName,
      description: body.description,
      about: body.about,
      assignees: body.assignees,
      priority: body.priority,
      payload: body.payload,
    },
  });
  return requireTask(raw, 'Create task');
}

/**
 * Official listDataAccessRequests
 * (openmetadata-ui/.../rest/tasksAPI.ts): GET
 * /v1/tasks/dataAccessRequests. The server pre-applies
 * category=DataAccess and type=DataAccessRequest and paginates by
 * offset, not by cursor — so callers page with offset, never after.
 * statusGroup buckets are the server's own: open = awaiting review,
 * active = full non-terminal lifecycle (an Approved request still
 * awaits its grant), closed = terminal bucket.
 */
export interface ListDataAccessRequestsQuery {
  limit?: number;
  offset?: number;
  status?: string;
  statusGroup?: string;
  dataset?: string;
  service?: string;
  requestedBy?: string;
  approver?: string;
  accessType?: string;
  assignee?: string;
  domain?: string;
  q?: string;
  sortOrder?: string;
}

export function listDataAccessRequests(
  query: ListDataAccessRequestsQuery = {},
): Promise<Paged<CollaborationTask>> {
  return apiRequest<unknown>('/v1/tasks/dataAccessRequests', {
    query: {
      // The server list default omits payload; the list shows each
      // request's access scope and reason, so payload is requested.
      fields: `${TASK_LIST_FIELDS},payload`,
      limit: query.limit ?? 50,
      offset: query.offset ?? 0,
      status: query.status,
      statusGroup: query.statusGroup,
      dataset: query.dataset,
      service: query.service,
      requestedBy: query.requestedBy,
      approver: query.approver,
      accessType: query.accessType,
      assignee: query.assignee,
      domain: query.domain,
      q: query.q,
      sortOrder: query.sortOrder ?? 'desc',
    },
  }).then((payload) => parsePaged(payload, mapTask));
}

export async function resolveTask(id: string, body: ResolveTaskRequest): Promise<CollaborationTask> {
  const raw = await apiRequest<Record<string, unknown>>(`/v1/tasks/${encodeURIComponent(id)}/resolve`, {
    method: 'POST',
    json: {
      resolutionType: body.resolutionType,
      comment: body.comment,
      newValue: body.newValue,
      payload: body.payload,
      transitionId: body.transitionId,
    },
  });
  return requireTask(raw, 'Resolve task');
}

/**
 * Close a task without resolution. Official shape
 * (openmetadata-ui/.../rest/tasksAPI.ts closeTask): POST /{id}/close with
 * the comment as a query parameter. Live acceptance by the product
 * backend is unverified (R8); the shape itself is official, not invented.
 */
export async function closeTask(id: string, comment?: string): Promise<CollaborationTask> {
  const raw = await apiRequest<Record<string, unknown>>(`/v1/tasks/${encodeURIComponent(id)}/close`, {
    method: 'POST',
    query: { comment },
  });
  return requireTask(raw, 'Close task');
}

/**
 * Official deleteTask (openmetadata-ui/.../rest/tasksAPI.ts): DELETE
 * /{id} with ?hardDelete (default false). The snapshot defines the
 * endpoint but no page-level button calls it; the detail-page button
 * placement follows the R6 domain-delete presentation pattern.
 */
export async function deleteTask(id: string, hardDelete = false): Promise<void> {
  await apiRequest(`/v1/tasks/${encodeURIComponent(id)}`, {
    method: 'DELETE',
    query: { hardDelete },
  });
}

export async function addTaskComment(id: string, message: string): Promise<CollaborationTask> {
  const raw = await apiRequest<Record<string, unknown>>(`/v1/tasks/${encodeURIComponent(id)}/comments`, {
    method: 'POST',
    json: { message },
  });
  return requireTask(raw, 'Add task comment');
}

/**
 * Official patchTask (openmetadata-ui/.../rest/tasksAPI.ts): PATCH
 * /v1/tasks/{id} with a JSON Patch document (application/json-patch+json).
 * The server gates field families itself: assignees/priority need
 * ReassignTask, status/resolution/approvedBy/approvedAt need ResolveTask,
 * description needs EditAll — the UI gate (canAct) is the task-level
 * official TaskFeedCard rule, never a substitute for the server check.
 */
export async function patchTask(id: string, patch: JsonPatchOp[]): Promise<CollaborationTask> {
  const raw = await apiRequest<Record<string, unknown>>(`/v1/tasks/${encodeURIComponent(id)}`, {
    method: 'PATCH',
    json: patch,
    contentType: 'application/json-patch+json',
  });
  return requireTask(raw, 'Patch task');
}
