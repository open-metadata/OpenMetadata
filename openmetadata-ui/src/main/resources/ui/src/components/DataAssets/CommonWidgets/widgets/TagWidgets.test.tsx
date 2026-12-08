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
import { render, screen } from '@testing-library/react';
import { EntityType } from '../../../../enums/entity.enum';
import { useGenericContext } from '../../../Customization/GenericProvider/GenericContext';
import { GlossaryWidget } from './GlossaryWidget';
import { TagsWidget } from './TagsWidget';

jest.mock('../../../Customization/GenericProvider/GenericContext');

const mockTagsContainer = jest.fn();

jest.mock('../../../Tag/TagsContainerV2/TagsContainerV2', () => ({
  __esModule: true,
  default: (props: Record<string, unknown>) => {
    mockTagsContainer(props);

    return <div data-testid="tags-container" />;
  },
}));

jest.mock('../CommonWidgets.hooks', () => ({
  useUpdatedEntityData: (data: unknown) => data,
  useTierSplit: () => ({ tier: undefined, tags: [] }),
  useTagsUpdateHandler: () => ({
    onTagsChange: jest.fn(),
    confirmationModal: null,
  }),
}));

const renderWidget = (
  Widget: typeof TagsWidget,
  {
    deleted = false,
    isVersionView = false,
  }: { deleted?: boolean; isVersionView?: boolean }
) => {
  (useGenericContext as jest.Mock).mockReturnValue({
    data: { id: 'id-1', fullyQualifiedName: 'svc.db.schema.t', deleted },
    type: EntityType.TABLE,
    permissions: { EditAll: true },
    entityRules: { canAddMultipleGlossaryTerm: true },
    isVersionView,
  });

  return render(
    <Widget
      showTaskHandler
      entityType={EntityType.TABLE}
      widgetConfig={{} as never}
    />
  );
};

const lastProps = () =>
  mockTagsContainer.mock.calls[mockTagsContainer.mock.calls.length - 1][0];

describe.each([
  ['TagsWidget', TagsWidget],
  ['GlossaryWidget', GlossaryWidget],
])('%s task buttons', (_, Widget) => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('turns the task buttons on for a live entity', async () => {
    renderWidget(Widget, {});
    await screen.findByTestId('tags-container');

    expect(lastProps().showTaskHandler).toBe(true);
  });

  it('turns the task buttons off for a soft-deleted entity', async () => {
    renderWidget(Widget, { deleted: true });
    await screen.findByTestId('tags-container');

    expect(lastProps().showTaskHandler).toBe(false);
  });

  it('turns the task buttons off on a version page', async () => {
    renderWidget(Widget, { isVersionView: true });
    await screen.findByTestId('tags-container');

    expect(lastProps().showTaskHandler).toBe(false);
  });
});
