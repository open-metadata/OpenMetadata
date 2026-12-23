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
import { applyPatch, deepClone, Operation } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { CreateTask } from '../../../generated/api/tasks/createTask';
import { ResolveTask } from '../../../generated/api/tasks/resolveTask';
import { Table } from '../../../generated/entity/data/table';
import { TaskFormSchema } from '../../../generated/entity/feed/taskFormSchema';
import {
  ResolutionType,
  Task,
  TaskAvailableTransition,
  TaskCategory,
  TaskComment,
  TaskStatus,
  TaskType,
} from '../../../generated/entity/tasks/task';
import { EntityReference } from '../../../generated/type/entityReference';
import { uid } from '../fixtures/entities';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';

/** The task form schemas the server seeds (`json/data/taskFormSchemas`), by name. */
const SEEDED_FORMS: Record<string, TaskFormSchema> = Object.fromEntries(
  Object.values(
    import.meta.glob<TaskFormSchema>(
      '../../../../../../../../../openmetadata-service/src/main/resources/json/data/taskFormSchemas/*.json',
      { eager: true, import: 'default' }
    )
  ).map((form) => [form.name, form])
);

/** The statuses `statusGroup=open` lists; every other status is closed. */
const OPEN = new Set([
  TaskStatus.Open,
  TaskStatus.InProgress,
  TaskStatus.Pending,
]);

export const userRef = (user: {
  id: string;
  name: string;
  displayName?: string;
}): EntityReference => ({
  id: user.id,
  type: 'user',
  name: user.name,
  fullyQualifiedName: user.name,
  displayName: user.displayName ?? user.name,
});

export const tableRef = (fqn: string, id: string): EntityReference => ({
  id,
  type: 'table',
  name: fqn.split('.').pop(),
  fullyQualifiedName: fqn,
});

/**
 * The entity a new task is about, from its `<#E::type::fqn>` link, as the
 * server resolves it.
 */
const aboutRef = (about: string | undefined, i: number): EntityReference => {
  const [type, fqn] = String(about)
    .replace(/^<#E::|>$/g, '')
    .split('::');

  return {
    id: uid('7d3e4f5e', i),
    type,
    name: fqn?.split('.').pop(),
    fullyQualifiedName: fqn,
  };
};

/**
 * The transitions the server attaches to an open description task, from the
 * seeded DescriptionUpdateTaskWorkflow's review stage: Reject asks for a comment.
 */
export const DESCRIPTION_TRANSITIONS: TaskAvailableTransition[] = [
  {
    id: 'approve',
    label: 'Approve',
    targetStageId: 'approved',
    targetTaskStatus: TaskStatus.Approved,
    resolutionType: ResolutionType.Approved,
    formRef: 'approve',
    requiresComment: false,
  },
  {
    id: 'reject',
    label: 'Reject',
    targetStageId: 'rejected',
    targetTaskStatus: TaskStatus.Rejected,
    resolutionType: ResolutionType.Rejected,
    formRef: 'reject',
    requiresComment: true,
  },
];

/**
 * The transitions of a new incident, from the seeded
 * IncidentResolutionTaskWorkflow's `new` stage: no approve or reject.
 */
export const INCIDENT_TRANSITIONS: TaskAvailableTransition[] = [
  {
    id: 'ack',
    label: 'Acknowledge',
    targetStageId: 'ack',
    targetTaskStatus: TaskStatus.InProgress,
  },
  {
    id: 'assign',
    label: 'Assign',
    targetStageId: 'assigned',
    targetTaskStatus: TaskStatus.InProgress,
  },
  {
    id: 'resolve',
    label: 'Resolve',
    targetStageId: 'resolved',
    targetTaskStatus: TaskStatus.Completed,
    resolutionType: ResolutionType.Completed,
    formRef: 'resolve',
    requiresComment: true,
  },
];

/** A task as the server returns it, filed by `createdBy` about `about`. */
export const taskOf = (
  i: number,
  about: EntityReference,
  overrides: Partial<Task> = {}
): Task => ({
  id: uid('7d3e4f5a', i),
  taskId: `TASK-${String(i).padStart(5, '0')}`,
  name: `Task ${i}`,
  category: TaskCategory.MetadataUpdate,
  type: TaskType.DescriptionUpdate,
  status: TaskStatus.Open,
  about,
  createdBy: userRef(ADMIN_USER),
  assignees: [],
  comments: [],
  createdAt: Date.UTC(2026, 0, i),
  updatedAt: Date.UTC(2026, 0, i),
  payload: { fieldPath: 'description', suggestedValue: `Suggested ${i}` },
  ...overrides,
});

/** A new Freshness incident about `about`, in the workflow's `new` stage. */
export const incidentOf = (
  i: number,
  about: EntityReference,
  overrides: Partial<Task> = {}
): Task =>
  taskOf(i, about, {
    name: 'Orders went stale',
    category: TaskCategory.Incident,
    type: TaskType.IncidentResolution,
    workflowStageId: 'new',
    availableTransitions: INCIDENT_TRANSITIONS,
    payload: { incidentType: 'Freshness', severity: 'High' },
    ...overrides,
  });

export interface TaskServer {
  current: (id: string) => Task;
  /** Stores `task` as though filed elsewhere; later reads return it. */
  add: (task: Task) => void;
  created: CreateTask[];
  resolved: { id: string; body: ResolveTask }[];
  closed: { id: string; comment: string | null }[];
  comments: { id: string; message: string }[];
  editedComments: { id: string; commentId: string; message: string }[];
  deletedComments: { id: string; commentId: string }[];
  patches: { id: string; ops: Operation[] }[];
  /** The query of every list read, in order. */
  lists: URLSearchParams[];
  /** The path of every list read, in order, matching `lists`. */
  listPaths: string[];
  /** The URL of every single-task read, by id or by task id, in order. */
  reads: URL[];
}

/**
 * The task endpoints the activity feed, task panel and task forms call,
 * answered from an in-memory store the way `TaskResource` does: lists by
 * `q`, `aboutEntity`, `statusGroup`, `status` and `type`; comments, resolve, close
 * and PATCH all change the stored task, which later reads return. `actor` is
 * the signed-in user, who authors comments and files new tasks.
 */
export const serveTasks = (
  tasks: Task[],
  actor: EntityReference = userRef(ADMIN_USER)
): TaskServer => {
  const store = new Map(tasks.map((t) => [t.id, deepClone(t) as Task]));
  let next = tasks.length;
  const server: TaskServer = {
    current: (id) => store.get(id) as Task,
    add: (task) => {
      store.set(task.id, deepClone(task) as Task);
    },
    created: [],
    resolved: [],
    closed: [],
    comments: [],
    editedComments: [],
    deletedComments: [],
    patches: [],
    lists: [],
    listPaths: [],
    reads: [],
  };
  // An absent filter matches every task.
  const is = (wanted: string | null, actual?: string) =>
    !wanted || actual === wanted;
  const inGroup = (group: string | null, t: Task) =>
    !group || (group === 'closed') !== OPEN.has(t.status as TaskStatus);
  // `q` matches what TaskResource searches: the task's name and display
  // name, the request reason in its payload, and the about-entity's display
  // name and FQN, case-insensitively.
  const found = (q: string | null, t: Task) =>
    !q ||
    [
      t.name,
      t.displayName,
      (t.payload as { reason?: string } | undefined)?.reason,
      t.about?.displayName,
      t.about?.fullyQualifiedName,
    ].some((v) => v?.toLowerCase().includes(q.toLowerCase()));
  const matches = (params: URLSearchParams) => (t: Task) =>
    [
      found(params.get('q'), t),
      is(params.get('aboutEntity'), t.about?.fullyQualifiedName),
      is(params.get('status'), t.status),
      is(params.get('type'), t.type),
      inGroup(params.get('statusGroup'), t),
    ].every(Boolean);
  const newestFirst = (a: Task, b: Task) =>
    (b.createdAt ?? 0) - (a.createdAt ?? 0);
  const page = (data: Task[]) =>
    HttpResponse.json({ data, paging: { total: data.length } });
  const update = (id: string, change: (t: Task) => Task) => {
    const updated = change(deepClone(store.get(id)) as Task);
    store.set(id, { ...updated, updatedAt: Date.now() });

    return HttpResponse.json(store.get(id));
  };
  const list =
    (scope: (t: Task) => boolean = () => true) =>
    ({ request }: { request: Request }) => {
      const { pathname, searchParams: params } = new URL(request.url);
      server.lists.push(params);
      server.listPaths.push(pathname);

      return page(
        [...store.values()]
          .filter(scope)
          .filter(matches(params))
          .sort(newestFirst)
      );
    };
  const isAssignee = (t: Task) =>
    Boolean(t.assignees?.some((a) => a.id === actor.id));

  worker.use(
    // The cards show each creator's and assignee's profile.
    http.get('/api/v1/users/name/:name', ({ params }) =>
      HttpResponse.json({
        id: uid('7d3e4f5d', 1),
        name: params.name,
        displayName: params.name,
        fullyQualifiedName: params.name,
        email: `${params.name}@open-metadata.org`,
      })
    ),
    // No custom task forms: each type uses its built-in form.
    http.get('/api/v1/taskFormSchemas', () =>
      HttpResponse.json({ data: [], paging: { total: 0 } })
    ),
    // The forms the server seeds, by name: what a task's panel renders from.
    http.get('/api/v1/taskFormSchemas/name/:name', ({ params }) => {
      const seeded = SEEDED_FORMS[String(params.name)];

      return seeded
        ? HttpResponse.json(seeded)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    http.get('/api/v1/tasks/count', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const all = [...store.values()].filter(matches(params));
      const open = all.filter((t) => OPEN.has(t.status)).length;

      return HttpResponse.json({
        open,
        completed: all.length - open,
        total: all.length,
      });
    }),
    http.get('/api/v1/tasks/name/:taskId', ({ params, request }) => {
      server.reads.push(new URL(request.url));

      return HttpResponse.json(
        [...store.values()].find((t) => t.taskId === params.taskId)
      );
    }),
    http.get('/api/v1/tasks/assigned', list(isAssignee)),
    http.get(
      '/api/v1/tasks/created',
      list((t) => t.createdBy?.id === actor.id)
    ),
    http.get('/api/v1/tasks/owned', list()),
    http.get('/api/v1/tasks/visible', list()),
    http.get('/api/v1/tasks', list()),
    http.get('/api/v1/tasks/:id', ({ params, request }) => {
      server.reads.push(new URL(request.url));

      return store.has(String(params.id))
        ? HttpResponse.json(store.get(String(params.id)))
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    http.post('/api/v1/tasks', async ({ request }) => {
      const body = (await request.json()) as CreateTask;
      server.created.push(body);
      next += 1;
      const task = taskOf(next, aboutRef(body.about, next), {
        name: body.name,
        type: body.type as unknown as TaskType,
        category: body.category as unknown as TaskCategory,
        payload: body.payload,
        createdBy: actor,
        createdAt: Date.now(),
        assignees: (body.assignees ?? []).map((name) => ({
          id: uid('7d3e4f5b', next),
          type: 'user',
          name,
          fullyQualifiedName: name,
        })),
      });
      store.set(task.id, task);

      return HttpResponse.json(task, { status: 201 });
    }),
    http.patch('/api/v1/tasks/:id', async ({ params, request }) => {
      const ops = (await request.json()) as Operation[];
      server.patches.push({ id: String(params.id), ops });

      return update(
        String(params.id),
        (t) => applyPatch(t, ops).newDocument as Task
      );
    }),
    http.post('/api/v1/tasks/:id/resolve', async ({ params, request }) => {
      const body = (await request.json()) as ResolveTask;
      server.resolved.push({ id: String(params.id), body });

      return update(String(params.id), (t) => ({
        ...t,
        status:
          body.resolutionType === 'Rejected'
            ? TaskStatus.Rejected
            : TaskStatus.Approved,
      }));
    }),
    http.post('/api/v1/tasks/:id/close', ({ params, request }) => {
      const comment = new URL(request.url).searchParams.get('comment');
      server.closed.push({ id: String(params.id), comment });

      return update(String(params.id), (t) => ({
        ...t,
        status: TaskStatus.Cancelled,
      }));
    }),
    http.post('/api/v1/tasks/:id/comments', async ({ params, request }) => {
      const { message } = (await request.json()) as { message: string };
      server.comments.push({ id: String(params.id), message });

      return update(String(params.id), (t) => {
        const comment: TaskComment = {
          id: uid('7d3e4f5c', (t.comments?.length ?? 0) + 1),
          message,
          author: actor,
          createdAt: Date.now(),
        };

        return {
          ...t,
          comments: [...(t.comments ?? []), comment],
          commentCount: (t.comments?.length ?? 0) + 1,
        };
      });
    }),
    http.patch(
      '/api/v1/tasks/:id/comments/:commentId',
      async ({ params, request }) => {
        const { message } = (await request.json()) as { message: string };
        server.editedComments.push({
          id: String(params.id),
          commentId: String(params.commentId),
          message,
        });

        return update(String(params.id), (t) => ({
          ...t,
          comments: t.comments?.map((c) =>
            c.id === params.commentId ? { ...c, message } : c
          ),
        }));
      }
    ),
    http.delete('/api/v1/tasks/:id/comments/:commentId', ({ params }) => {
      server.deletedComments.push({
        id: String(params.id),
        commentId: String(params.commentId),
      });

      return update(String(params.id), (t) => ({
        ...t,
        comments: t.comments?.filter((c) => c.id !== params.commentId),
      }));
    })
  );

  return server;
};

/**
 * What a task's detail panel reads about the table it is about: the table,
 * and its downstream count (none). Returns the URL of every table read.
 */
export const serveTaskAboutTable = (table: Table) => {
  const reads: URL[] = [];
  worker.use(
    http.get('/api/v1/tables/name/:fqn', ({ request }) => {
      reads.push(new URL(request.url));

      return HttpResponse.json(table);
    }),
    http.get('/api/v1/lineage/getLineageByEntityCount', () =>
      HttpResponse.json({
        nodes: {},
        upstreamEdges: {},
        downstreamEdges: {},
        paginationInfo: { totalDownstreamEntities: 0 },
      })
    )
  );

  return reads;
};
