/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

import { Task, TaskCategory, TaskEntityType } from '../rest/tasksAPI';
import { getTaskResolvePayload } from './TaskFormSchemaUtils';

const task = (suggestionType: string): Task =>
  ({
    id: 'task-1',
    type: TaskEntityType.Suggestion,
    category: TaskCategory.MetadataUpdate,
    payload: { suggestionType },
  } as unknown as Task);

const schema = {
  name: 'TableConstraintSuggestion',
  taskType: 'Suggestion',
  formSchema: {
    type: 'object',
    properties: { suggestedValue: {}, reasoning: {} },
  },
};

const FORM_DATA = {
  fieldPath: 'tableConstraints',
  suggestedValue: '{"constraintType":"UNIQUE","columns":["name"]}',
  reasoning: 'Checked',
  comment: 'Not unique',
  newDescription: 'a default',
};

describe('getTaskResolvePayload', () => {
  it('keeps only the keys the form declares for a table constraint suggestion', () => {
    expect(
      getTaskResolvePayload(task('TableConstraint'), FORM_DATA, schema)
    ).toEqual({
      suggestedValue: '{"constraintType":"UNIQUE","columns":["name"]}',
      reasoning: 'Checked',
    });
  });

  it('sends no payload for a transition whose form declares nothing', () => {
    expect(
      getTaskResolvePayload(task('TableConstraint'), FORM_DATA, schema, {
        id: 'reject',
      })
    ).toBeUndefined();
  });

  it.each(['Description', 'Tag'])(
    'sends a %s suggestion the form data as it is',
    (suggestionType) => {
      expect(
        getTaskResolvePayload(task(suggestionType), FORM_DATA, schema)
      ).toEqual(FORM_DATA);
    }
  );
});
