/*
 *  Copyright 2024 Collate.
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
import { SuggestionAction } from '../enums/Suggestion.enum';
import { SuggestionType } from '../types/taskSuggestion';
import APIClient from './axiosClient';
import {
  approveRejectAllSuggestions,
  getSuggestionsByUserId,
  getSuggestionsList,
} from './suggestionsAPI';
import { resolveTask, TaskEntityStatus, TaskResolutionType } from './tasksAPI';

jest.mock('./axiosClient', () => ({
  __esModule: true,
  default: { get: jest.fn() },
}));

jest.mock('./tasksAPI', () => ({
  ...jest.requireActual('./tasksAPI'),
  resolveTask: jest.fn(),
}));

const makeTask = (
  id: string,
  fieldPath: string,
  suggestionType = 'Description'
) => ({
  id,
  about: { type: 'table', fullyQualifiedName: 'db.schema.my_table' },
  payload: {
    fieldPath,
    suggestionType,
    newDescription: `description for ${id}`,
  },
  status: TaskEntityStatus.Open,
  createdBy: { id: 'user-1', name: 'User 1', type: 'user' },
});

describe('suggestionsAPI', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  describe('buildEntityLink', () => {
    it('converts flat column fieldPath to :: entity link format', async () => {
      (APIClient.get as jest.Mock).mockResolvedValue({
        data: {
          data: [makeTask('task-1', 'columns.col_name.description')],
          paging: {},
        },
      });

      const result = await getSuggestionsList();

      expect(result.data[0].entityLink).toBe(
        '<#E::table::db.schema.my_table::columns::col_name>'
      );
    });

    it('preserves dots within nested column names so the column FQN sits at link index [3]', async () => {
      (APIClient.get as jest.Mock).mockResolvedValue({
        data: {
          data: [makeTask('task-1', 'columns.address.zip.description')],
          paging: {},
        },
      });

      const result = await getSuggestionsList();

      // Correct: columns::address.zip (nested column name kept as-is at index [3])
      // Wrong would be: columns::address::zip (zip lands at index [4] = sub-field slot)
      expect(result.data[0].entityLink).toBe(
        '<#E::table::db.schema.my_table::columns::address.zip>'
      );
    });

    it('returns bare entity link for entity-level description fieldPath', async () => {
      (APIClient.get as jest.Mock).mockResolvedValue({
        data: {
          data: [makeTask('task-1', 'description')],
          paging: {},
        },
      });

      const result = await getSuggestionsList();

      expect(result.data[0].entityLink).toBe('<#E::table::db.schema.my_table>');
    });

    it('strips .tags suffix and builds correct entity link', async () => {
      (APIClient.get as jest.Mock).mockResolvedValue({
        data: {
          data: [makeTask('task-1', 'columns.col_name.tags')],
          paging: {},
        },
      });

      const result = await getSuggestionsList();

      expect(result.data[0].entityLink).toBe(
        '<#E::table::db.schema.my_table::columns::col_name>'
      );
    });

    it('uses createdById when expanded createdBy reference is missing', async () => {
      const task = makeTask('task-1', 'description');

      (APIClient.get as jest.Mock).mockResolvedValue({
        data: {
          data: [
            {
              id: task.id,
              about: task.about,
              payload: task.payload,
              status: task.status,
              createdById: '01146525-1f0b-4318-95e0-e7ab3b83fef4',
              updatedBy: 'ingestion-bot',
            },
          ],
          paging: {},
        },
      });

      const result = await getSuggestionsList();

      expect(result.data[0].createdBy).toEqual({
        id: '01146525-1f0b-4318-95e0-e7ab3b83fef4',
        name: 'ingestion-bot',
        type: 'user',
      });
    });
  });

  describe('tagLabels', () => {
    const TAGS = [{ tagFQN: 'PII.Sensitive', source: 'Classification' }];

    const makeTagTask = (suggestedValue: string, suggestionType = 'Tag') => ({
      ...makeTask('task-1', 'columns.col_name.tags', suggestionType),
      payload: {
        fieldPath: 'columns.col_name.tags',
        suggestionType,
        suggestedValue,
      },
    });

    it('reads tag suggestions from the JSON in suggestedValue', async () => {
      (APIClient.get as jest.Mock).mockResolvedValue({
        data: { data: [makeTagTask(JSON.stringify(TAGS))], paging: {} },
      });

      const result = await getSuggestionsList();

      expect(result.data[0].tagLabels).toEqual(TAGS);
    });

    it('leaves tagLabels unset for description suggestions and unparsable values', async () => {
      (APIClient.get as jest.Mock).mockResolvedValue({
        data: {
          data: [
            makeTagTask(JSON.stringify(TAGS), 'Description'),
            makeTagTask('not json'),
          ],
          paging: {},
        },
      });

      const result = await getSuggestionsList();

      expect(result.data[0].tagLabels).toBeUndefined();
      expect(result.data[1].tagLabels).toBeUndefined();
    });

    it('accepts all tag suggestions with the suggested tags as newValue', async () => {
      (APIClient.get as jest.Mock).mockResolvedValue({
        data: { data: [makeTagTask(JSON.stringify(TAGS))], paging: {} },
      });
      (resolveTask as jest.Mock).mockResolvedValue({});

      await approveRejectAllSuggestions(
        'user-1',
        'db.schema.my_table',
        SuggestionType.SuggestTagLabel,
        SuggestionAction.Accept
      );

      expect(resolveTask).toHaveBeenCalledWith('task-1', {
        resolutionType: TaskResolutionType.Approved,
        newValue: JSON.stringify(TAGS),
      });
    });
  });

  describe('getSuggestionsByUserId', () => {
    it('sends createdById (UUID) not createdBy (FQN) as query param', async () => {
      (APIClient.get as jest.Mock).mockResolvedValue({
        data: { data: [], paging: {} },
      });

      await getSuggestionsByUserId('user-uuid-123', {
        entityFQN: 'db.schema.my_table',
      });

      expect(APIClient.get).toHaveBeenCalledWith(
        expect.any(String),
        expect.objectContaining({
          params: expect.objectContaining({ createdById: 'user-uuid-123' }),
        })
      );
    });
  });

  describe('approveRejectAllSuggestions', () => {
    it('sends createdById (UUID) not createdBy (FQN) as query param', async () => {
      (APIClient.get as jest.Mock).mockResolvedValue({
        data: { data: [], paging: {} },
      });

      (resolveTask as jest.Mock).mockResolvedValue({});

      await approveRejectAllSuggestions(
        'user-uuid-123',
        'db.schema.my_table',
        SuggestionType.SuggestDescription,
        SuggestionAction.Accept
      );

      expect(APIClient.get).toHaveBeenCalledWith(
        expect.any(String),
        expect.objectContaining({
          params: expect.objectContaining({ createdById: 'user-uuid-123' }),
        })
      );
    });

    it('continues resolving remaining tasks when one resolveTask call fails', async () => {
      (APIClient.get as jest.Mock).mockResolvedValue({
        data: {
          data: [
            makeTask('task-1', 'columns.col_1.description'),
            makeTask('task-2', 'columns.col_2.description'),
          ],
          paging: {},
        },
      });

      (resolveTask as jest.Mock)
        .mockRejectedValueOnce(new Error('409 Conflict'))
        .mockResolvedValue({});

      const result = await approveRejectAllSuggestions(
        'user-1',
        'db.schema.my_table',
        SuggestionType.SuggestDescription,
        SuggestionAction.Accept
      );

      expect(resolveTask).toHaveBeenCalledTimes(2);
      expect(resolveTask).toHaveBeenNthCalledWith(1, 'task-1', {
        resolutionType: TaskResolutionType.Approved,
        newValue: 'description for task-1',
      });
      expect(resolveTask).toHaveBeenNthCalledWith(2, 'task-2', {
        resolutionType: TaskResolutionType.Approved,
        newValue: 'description for task-2',
      });

      // The caller can now distinguish partial failure from full success.
      expect(result.resolvedTaskIds).toEqual(['task-2']);
      expect(result.failedTaskIds).toEqual(['task-1']);
    });

    it('only resolves tasks matching the requested suggestionType, skipping others', async () => {
      (APIClient.get as jest.Mock).mockResolvedValue({
        data: {
          data: [
            makeTask('task-desc', 'columns.col_1.description', 'Description'),
            makeTask('task-tag', 'columns.col_1.tags', 'Tag'),
          ],
          paging: {},
        },
      });

      (resolveTask as jest.Mock).mockResolvedValue({});

      await approveRejectAllSuggestions(
        'user-1',
        'db.schema.my_table',
        SuggestionType.SuggestDescription,
        SuggestionAction.Accept
      );

      expect(resolveTask).toHaveBeenCalledTimes(1);
      expect(resolveTask).toHaveBeenCalledWith('task-desc', expect.any(Object));
    });

    it('sends the suggestionType server-side filter so non-showable tasks do not consume the page budget', async () => {
      (APIClient.get as jest.Mock).mockResolvedValue({
        data: { data: [], paging: {} },
      });

      await approveRejectAllSuggestions(
        'user-1',
        'db.schema.my_table',
        SuggestionType.SuggestDescription,
        SuggestionAction.Accept
      );

      expect(APIClient.get).toHaveBeenCalledWith(
        expect.any(String),
        expect.objectContaining({
          params: expect.objectContaining({
            suggestionType: 'Description,Tag',
          }),
        })
      );
    });

    it('paginates through all pages following paging.after until exhausted', async () => {
      const page1 = Array.from({ length: 100 }, (_, i) =>
        makeTask(`task-${i + 1}`, `columns.col_${i + 1}.description`)
      );
      const page2 = Array.from({ length: 20 }, (_, i) =>
        makeTask(`task-${i + 101}`, `columns.col_${i + 101}.description`)
      );

      (APIClient.get as jest.Mock)
        .mockResolvedValueOnce({
          data: { data: page1, paging: { after: 'cursor-1' } },
        })
        .mockResolvedValueOnce({
          data: { data: page2, paging: {} },
        });

      (resolveTask as jest.Mock).mockResolvedValue({});

      await approveRejectAllSuggestions(
        'user-1',
        'db.schema.my_table',
        SuggestionType.SuggestDescription,
        SuggestionAction.Accept
      );

      // Both pages were fetched and all 120 tasks were resolved — no silent
      // truncation at the first 100.
      expect(APIClient.get).toHaveBeenCalledTimes(2);
      expect(resolveTask).toHaveBeenCalledTimes(120);

      // The second request must carry the `after` cursor from the first page.
      const secondCallParams = (APIClient.get as jest.Mock).mock.calls[1][1]
        .params;

      expect(secondCallParams.after).toBe('cursor-1');
    });

    it('returns every resolved task id and every failed task id across all pages', async () => {
      (APIClient.get as jest.Mock)
        .mockResolvedValueOnce({
          data: {
            data: [
              makeTask('task-ok-1', 'columns.col_1.description'),
              makeTask('task-fail', 'columns.col_2.description'),
            ],
            paging: { after: 'cursor-1' },
          },
        })
        .mockResolvedValueOnce({
          data: {
            data: [makeTask('task-ok-2', 'columns.col_3.description')],
            paging: {},
          },
        });

      (resolveTask as jest.Mock)
        .mockResolvedValueOnce({})
        .mockRejectedValueOnce(new Error('409 Conflict'))
        .mockResolvedValueOnce({});

      const result = await approveRejectAllSuggestions(
        'user-1',
        'db.schema.my_table',
        SuggestionType.SuggestDescription,
        SuggestionAction.Accept
      );

      expect(result.resolvedTaskIds).toEqual(['task-ok-1', 'task-ok-2']);
      expect(result.failedTaskIds).toEqual(['task-fail']);
    });

    it('does not issue a second request when the first page has no after cursor', async () => {
      (APIClient.get as jest.Mock).mockResolvedValue({
        data: {
          data: [makeTask('task-1', 'columns.col_1.description')],
          paging: {},
        },
      });

      (resolveTask as jest.Mock).mockResolvedValue({});

      await approveRejectAllSuggestions(
        'user-1',
        'db.schema.my_table',
        SuggestionType.SuggestDescription,
        SuggestionAction.Accept
      );

      expect(APIClient.get).toHaveBeenCalledTimes(1);
    });
  });

  describe('a suggestion type the lists cannot show', () => {
    const TAGS = [{ tagFQN: 'PII.Sensitive', source: 'Classification' }];
    const constraintTask = {
      id: 'task-constraint',
      about: { type: 'table', fullyQualifiedName: 'db.schema.my_table' },
      payload: {
        fieldPath: 'tableConstraints',
        suggestionType: 'TableConstraint',
        suggestedValue: '{"constraintType":"UNIQUE","columns":["name"]}',
      },
      status: TaskEntityStatus.Open,
      createdBy: { id: 'user-1', name: 'User 1', type: 'user' },
    };
    const tagTask = {
      ...makeTask('task-tag', 'columns.col_1.tags', 'Tag'),
      payload: {
        fieldPath: 'columns.col_1.tags',
        suggestionType: 'Tag',
        suggestedValue: JSON.stringify(TAGS),
      },
    };
    const mixed = () => ({
      data: {
        data: [
          constraintTask,
          makeTask('task-desc', 'columns.col_1.description', 'Description'),
          tagTask,
        ],
        paging: { total: 3 },
      },
    });

    it('leaves a proposed test case out of the list and keeps the total the server sent', async () => {
      const testCaseTask = {
        ...constraintTask,
        id: 'task-test-case',
        payload: {
          fieldPath: 'testCases',
          suggestionType: 'TestCase',
          suggestedValue: '{"testCase":{"name":"shapeCheck_1"}}',
        },
      };
      (APIClient.get as jest.Mock).mockResolvedValue({
        data: {
          data: [
            testCaseTask,
            makeTask('task-desc', 'columns.col_1.description', 'Description'),
          ],
          paging: { total: 2 },
        },
      });

      const result = await getSuggestionsList();

      expect(result.data.map((s) => [s.id, s.type])).toEqual([
        ['task-desc', SuggestionType.SuggestDescription],
      ]);
      expect(result.paging).toEqual({ total: 2 });
    });

    it('asks the task list for the description and tag types only', async () => {
      (APIClient.get as jest.Mock).mockResolvedValue(mixed());

      await getSuggestionsList();
      await getSuggestionsByUserId('user-1');

      const sent = (APIClient.get as jest.Mock).mock.calls.map(
        ([, config]) => config.params.suggestionType
      );

      expect(sent).toEqual(['Description,Tag', 'Description,Tag']);
    });

    it('lists only the description and the tag suggestion', async () => {
      (APIClient.get as jest.Mock).mockResolvedValue({
        data: { ...mixed().data, paging: { total: 2 } },
      });

      const result = await getSuggestionsList();

      expect(result.data.map((s) => [s.id, s.type])).toEqual([
        ['task-desc', SuggestionType.SuggestDescription],
        ['task-tag', SuggestionType.SuggestTagLabel],
      ]);
      expect(result.paging).toEqual({ total: 2 });
    });

    it('lists the same two for one user', async () => {
      (APIClient.get as jest.Mock).mockResolvedValue({
        data: { ...mixed().data, paging: { total: 2 } },
      });

      const result = await getSuggestionsByUserId('user-1');

      expect(result.data.map((s) => s.id)).toEqual(['task-desc', 'task-tag']);
      expect(result.paging).toEqual({ total: 2 });
    });

    it('accept-all of descriptions and of tags never resolves the constraint suggestion', async () => {
      (APIClient.get as jest.Mock).mockResolvedValue(mixed());
      (resolveTask as jest.Mock).mockResolvedValue({});

      for (const type of [
        SuggestionType.SuggestDescription,
        SuggestionType.SuggestTagLabel,
      ]) {
        await approveRejectAllSuggestions(
          'user-1',
          'db.schema.my_table',
          type,
          SuggestionAction.Accept
        );
      }

      expect(resolveTask).toHaveBeenCalledTimes(2);
      expect(resolveTask).toHaveBeenNthCalledWith(1, 'task-desc', {
        resolutionType: TaskResolutionType.Approved,
        newValue: 'description for task-desc',
      });
      expect(resolveTask).toHaveBeenNthCalledWith(2, 'task-tag', {
        resolutionType: TaskResolutionType.Approved,
        newValue: JSON.stringify(TAGS),
      });
    });

    it('reject-all of descriptions and of tags never resolves the constraint suggestion', async () => {
      (APIClient.get as jest.Mock).mockResolvedValue(mixed());
      (resolveTask as jest.Mock).mockResolvedValue({});

      for (const type of [
        SuggestionType.SuggestDescription,
        SuggestionType.SuggestTagLabel,
      ]) {
        await approveRejectAllSuggestions(
          'user-1',
          'db.schema.my_table',
          type,
          SuggestionAction.Reject
        );
      }

      expect(resolveTask).toHaveBeenCalledTimes(2);
      expect(resolveTask).toHaveBeenNthCalledWith(1, 'task-desc', {
        resolutionType: TaskResolutionType.Rejected,
        newValue: 'description for task-desc',
      });
      expect(resolveTask).toHaveBeenNthCalledWith(2, 'task-tag', {
        resolutionType: TaskResolutionType.Rejected,
        newValue: JSON.stringify(TAGS),
      });
    });
  });
});
