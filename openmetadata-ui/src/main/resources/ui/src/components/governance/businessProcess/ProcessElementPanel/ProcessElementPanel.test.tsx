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
import { act, fireEvent, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { BusinessProcessLinks } from '../../../../generated/api/data/businessProcessLinks';
import {
  mockCatalogTranslation,
  restoreKeyTranslation,
} from '../../../../test/unit/catalogTranslation';
import { parseBpmnXml } from '../ProcessCanvas/bpmnParse.utils';
import ProcessElementPanel from './ProcessElementPanel';

const mockIsAppleDevice = jest.fn();

jest.mock('@react-aria/utils', () => ({
  ...jest.requireActual('@react-aria/utils'),
  isAppleDevice: () => mockIsAppleDevice(),
}));

jest.mock(
  '../../../DataAssets/DataAssetSelectList/DataAssetSelectList',
  () => ({
    __esModule: true,
    default: ({
      onChange,
      renderTrigger,
    }: {
      onChange: (next: unknown) => void;
      renderTrigger: (state: { open: () => void }) => JSX.Element;
    }) =>
      renderTrigger({
        open: () =>
          onChange({
            reference: { id: 't-2', type: 'table', name: 'customers' },
          }),
      }),
  })
);

const XML =
  '<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" id="D" targetNamespace="urn:t"><bpmn:process id="P"><bpmn:startEvent id="S"/><bpmn:userTask id="U" name="Review"/><bpmn:serviceTask id="SVC_ext" name="Post invoice"><bpmn:extensionElements><om:property xmlns:om="https://open-metadata.org/schema/bpmn" name="implementationType" value="external"/></bpmn:extensionElements></bpmn:serviceTask><bpmn:serviceTask id="SVC_none" name="Notify"/><bpmn:exclusiveGateway id="GW_merge"/><bpmn:sequenceFlow id="Flow_gw" sourceRef="GW_merge" targetRef="U"/><bpmn:sequenceFlow id="Flow_named" sourceRef="U" targetRef="GW_merge"/><bpmn:task id="T_plain"/><bpmn:sequenceFlow id="Flow_no" name="No" sourceRef="GW_merge" targetRef="T_plain"/><bpmn:serviceTask id="SVC_odd" name="Legacy"><bpmn:extensionElements><om:property xmlns:om="https://open-metadata.org/schema/bpmn" name="implementationType" value="topic"/></bpmn:extensionElements></bpmn:serviceTask><bpmn:dataStore id="DS_1" name="Orders DB"><bpmn:documentation>Holds every order</bpmn:documentation></bpmn:dataStore></bpmn:process></bpmn:definitions>';
const parsed = parseBpmnXml(XML);
if (!parsed.ok) {
  throw new Error(parsed.error);
}
const { doc, model } = parsed;
const shapeOf = (id: string) => {
  const found = model.shapes.get(id);
  if (!found) {
    throw new Error(`no shape ${id}`);
  }

  return found;
};

const edgeOf = (id: string) => {
  const found = model.edges.get(id);
  if (!found) {
    throw new Error(`no edge ${id}`);
  }

  return found;
};

const links: BusinessProcessLinks = {
  hiddenLinks: 0,
  restricted: [{ elementId: 'DS_1', count: 2 }],
  linkTargets: [{ kind: 'dataStore', entityTypes: ['table'] }],
  links: [
    {
      elementId: 'DS_1',
      entity: {
        id: 't-1',
        type: 'table',
        name: 'orders',
        fullyQualifiedName: 'db.orders',
      },
    },
    {
      deleted: true,
      elementId: 'DS_1',
      entity: {
        id: 't-3',
        type: 'table',
        name: 'old',
        fullyQualifiedName: 'db.old',
      },
    },
    {
      dangling: true,
      elementId: 'Gone_1',
      entity: {
        id: 't-9',
        type: 'table',
        name: 'legacy',
        fullyQualifiedName: 'db.legacy',
      },
    },
  ],
};

/** Opens a core select by its test id and lists its options as [id, text] pairs. */
const openSelect = async (testId: string) => {
  const user = userEvent.setup({ delay: null });
  await user.click(within(screen.getByTestId(testId)).getByRole('button'));

  return {
    user,
    options: screen.getAllByRole('option'),
  };
};

const renderPanel = (props = {}) => {
  const onChangeLinks = jest.fn().mockResolvedValue(undefined);
  const onEdit = jest.fn();

  render(
    <MemoryRouter>
      <ProcessElementPanel
        canEdit
        canEditLinks
        businessProcessFqn="orders-flow"
        doc={doc}
        element={shapeOf('DS_1')}
        links={links}
        model={model}
        onChangeLinks={onChangeLinks}
        onEdit={onEdit}
        {...props}
      />
    </MemoryRouter>
  );

  return { onChangeLinks, onEdit };
};

describe('ProcessElementPanel', () => {
  it('shows the element, its links, a deleted badge, restricted rows and removed-element links', () => {
    renderPanel();

    expect(screen.getByTestId('process-element-kind')).toHaveTextContent(
      'bpmn:dataStore · DS_1'
    );
    expect(screen.getByTestId('process-element-bounds')).toHaveTextContent(
      /^x \d+y \d+\d+ × \d+$/
    );
    expect(screen.getByTestId('process-element-name-input')).toHaveValue(
      'Orders DB'
    );
    expect(screen.getByTestId('process-link-t-1')).toHaveTextContent('orders');
    expect(screen.getAllByText('label.table').length).toBeGreaterThan(0);
    expect(screen.getByTestId('deleted-asset-t-3')).toBeInTheDocument();
    expect(screen.getAllByTestId('restricted-asset')).toHaveLength(2);
    expect(screen.getByTestId('process-dangling-links')).toHaveTextContent(
      'Gone_1: legacy'
    );
  });

  it('removes a link with the literal remove payload', () => {
    const { onChangeLinks } = renderPanel();

    fireEvent.click(screen.getByTestId('unlink-t-1'));

    expect(onChangeLinks).toHaveBeenCalledWith({
      remove: [links.links[0]],
    });
  });

  it('removes a link to an element that left the diagram', () => {
    const { onChangeLinks } = renderPanel();

    fireEvent.click(screen.getByTestId('unlink-t-9'));

    expect(onChangeLinks).toHaveBeenCalledWith({
      remove: [expect.objectContaining({ elementId: 'Gone_1' })],
    });
  });

  it('adds the asset a picker selects with the literal add payload', () => {
    const { onChangeLinks } = renderPanel();

    fireEvent.click(
      screen.getByRole('button', { name: 'label.link-a-data-asset' })
    );

    expect(onChangeLinks).toHaveBeenCalledWith({
      add: [{ elementId: 'DS_1', entity: { id: 't-2', type: 'table' } }],
      remove: [],
    });
  });

  it('offers no link section for a kind the server does not allow links on', () => {
    renderPanel({ element: shapeOf('S') });

    expect(
      screen.queryByRole('button', { name: 'label.link-a-data-asset' })
    ).not.toBeInTheDocument();
    expect(screen.queryByTestId('process-link-t-1')).not.toBeInTheDocument();
  });

  it('hides link edit actions when links cannot be edited', () => {
    renderPanel({ canEditLinks: false });

    expect(screen.queryByTestId('unlink-t-1')).not.toBeInTheDocument();
    expect(
      screen.queryByRole('button', { name: 'label.link-a-data-asset' })
    ).not.toBeInTheDocument();
  });

  it('emits a name edit for the selected element', () => {
    const { onEdit } = renderPanel({ element: shapeOf('U') });

    fireEvent.change(screen.getByTestId('process-element-name-input'), {
      target: { value: 'Approve' },
    });

    expect(onEdit).toHaveBeenCalledWith({
      type: 'name',
      id: 'U',
      value: 'Approve',
    });
  });

  it('emits a performer edit on an activity', () => {
    const { onEdit } = renderPanel({ element: shapeOf('U') });

    fireEvent.change(screen.getByTestId('process-element-performer'), {
      target: { value: 'Finance' },
    });

    expect(onEdit).toHaveBeenCalledWith({
      type: 'property',
      id: 'U',
      name: 'performer',
      value: 'Finance',
    });
  });

  describe('edit rights', () => {
    it('shows an editor the step’s fields as inputs', () => {
      renderPanel({ canEdit: true, element: shapeOf('DS_1') });

      expect(
        screen
          .getAllByRole('textbox')
          .map((box) => (box as HTMLInputElement).value)
      ).toEqual(['Orders DB', 'Holds every order']);
    });

    it('shows a viewer the step’s values as plain text, with no textbox', () => {
      renderPanel({ canEdit: false, element: shapeOf('DS_1') });

      expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
      expect(
        screen.getByTestId('process-element-name-input')
      ).toHaveTextContent('Orders DB');
      expect(
        screen.getByTestId('process-element-documentation-input')
      ).toHaveTextContent('Holds every order');
    });

    it('shows a viewer an empty value as a placeholder dash', () => {
      renderPanel({ canEdit: false, element: shapeOf('U') });

      expect(screen.getByTestId('process-element-performer')).toHaveTextContent(
        '--'
      );
    });

    it('shows a viewer the flow’s label and default choice as plain text', () => {
      renderPanel({ canEdit: false, element: edgeOf('Flow_no') });

      expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
      expect(screen.getByTestId('process-flow-label')).toHaveTextContent('No');
      expect(screen.getByTestId('process-flow-default')).toHaveTextContent(
        'label.no'
      );
    });

    it('shows an editor the flow’s fields as inputs', () => {
      renderPanel({ canEdit: true, element: edgeOf('Flow_no') });

      expect(screen.getAllByRole('textbox')).toHaveLength(2);
    });
  });

  describe('flow ends', () => {
    afterEach(restoreKeyTranslation);

    const endsOf = () =>
      Array.from(
        screen.getByTestId('process-flow-ends').querySelectorAll('span')
      ).map((end) => end.textContent);

    it.each([
      ['en-US', 'Exclusive gateway → Review'],
      ['ru-RU', 'Исключающий шлюз → Review'],
    ] as const)(
      'names an unnamed end by its element type in %s and a named end by its name',
      async (language, text) => {
        await mockCatalogTranslation(language);
        renderPanel({ element: edgeOf('Flow_gw') });

        expect(endsOf()).toEqual(text.split(' → '));
      }
    );

    it('names an unnamed target by its element type', async () => {
      await mockCatalogTranslation('en-US');
      renderPanel({ element: edgeOf('Flow_named') });

      expect(endsOf()).toEqual(['Review', 'Exclusive gateway']);
    });
  });

  describe('default flow picker', () => {
    afterEach(restoreKeyTranslation);

    it.each([
      ['en-US', ['None', 'Unlabeled → Review', 'No → Task']],
      ['ru-RU', ['Отсутствует', 'Без метки → Review', 'No → Задача']],
    ] as const)(
      'names an unnamed target by its element type in %s',
      async (language, labels) => {
        await mockCatalogTranslation(language);
        renderPanel({ element: shapeOf('GW_merge') });
        const { options } = await openSelect('process-element-default-flow');

        expect(options.map((option) => option.textContent)).toEqual(labels);
      }
    );

    it('explains the picker with the taken-when line', async () => {
      await mockCatalogTranslation('en-US');
      renderPanel({ element: shapeOf('GW_merge') });

      expect(
        screen.getByText('Taken when no other condition matches.')
      ).toBeInTheDocument();
    });
  });

  describe('help lines', () => {
    afterEach(restoreKeyTranslation);

    const linkable = (kind: string): BusinessProcessLinks => ({
      hiddenLinks: 0,
      links: [],
      linkTargets: [{ kind, entityTypes: ['table'] }],
    });

    it.each([
      ['en-US', 'Taken when no condition matches'],
      ['ru-RU', 'Выбирается, если ни одно условие не выполнено'],
    ] as const)(
      'explains the default flow toggle of a gateway flow in %s',
      async (language, hint) => {
        await mockCatalogTranslation(language);
        renderPanel({ element: edgeOf('Flow_gw') });

        expect(screen.getByTestId('process-flow-default')).toHaveTextContent(
          hint
        );
      }
    );

    it.each([
      [
        'en-US',
        'Tables, topics, pipelines and dashboards this step reads or writes.',
      ],
      [
        'ru-RU',
        'Таблицы, топики, пайплайны и дашборды, которые этот шаг читает или записывает.',
      ],
    ] as const)(
      'explains the data assets of a step in %s',
      async (language, hint) => {
        await mockCatalogTranslation(language);
        renderPanel({
          element: shapeOf('SVC_none'),
          links: linkable('serviceTask'),
        });

        expect(screen.getByTestId('process-element-links')).toHaveTextContent(
          hint
        );
      }
    );

    it('explains the data assets of a data store', async () => {
      await mockCatalogTranslation('en-US');
      renderPanel({ element: shapeOf('DS_1'), links: linkable('dataStore') });

      expect(screen.getByTestId('process-element-links')).toHaveTextContent(
        'Catalog assets this store or document represents.'
      );
    });
  });

  describe('implementation type', () => {
    afterEach(restoreKeyTranslation);

    const valueOf = () =>
      within(
        screen.getByTestId('process-element-implementation-type')
      ).getByRole('button').textContent;

    it.each([
      ['en-US', 'External worker (topic)'],
      ['ru-RU', 'Внешний исполнитель (тема)'],
    ] as const)(
      'shows a stored external implementation as its own option in %s',
      async (language, label) => {
        await mockCatalogTranslation(language);
        renderPanel({ element: shapeOf('SVC_ext') });

        expect(valueOf()).toBe(label);
      }
    );

    it('offers the class, expression and external options', async () => {
      await mockCatalogTranslation('en-US');
      renderPanel({ element: shapeOf('SVC_ext') });
      const { options } = await openSelect(
        'process-element-implementation-type'
      );

      expect(options.map(({ textContent }) => textContent)).toEqual([
        'Java class',
        'Expression',
        'External worker (topic)',
      ]);
    });

    it('asks for a value when nothing is stored, and choosing Java class stores it', async () => {
      await mockCatalogTranslation('en-US');
      const { onEdit } = renderPanel({ element: shapeOf('SVC_none') });

      expect(valueOf()).toBe('Select Implementation');

      const { user, options } = await openSelect(
        'process-element-implementation-type'
      );
      await user.click(options[0]);

      expect(onEdit).toHaveBeenCalledWith({
        type: 'property',
        id: 'SVC_none',
        name: 'implementationType',
        value: 'class',
      });
    });

    it('shows a stored value outside the list as stored, not as another option', async () => {
      await mockCatalogTranslation('en-US');
      renderPanel({ element: shapeOf('SVC_odd') });

      expect(valueOf()).toBe('topic');
    });
  });

  describe('delete control', () => {
    afterEach(() => {
      restoreKeyTranslation();
      jest.useRealTimers();
    });

    it.each([
      [true, 'Delete (⌫)'],
      [false, 'Delete (Del)'],
    ])(
      'names the delete shortcut on Apple devices %s',
      async (isApple, expected) => {
        jest.useFakeTimers();
        mockIsAppleDevice.mockReturnValue(isApple);
        await mockCatalogTranslation('en-US');
        const onDelete = jest.fn();
        renderPanel({ onDelete });
        const user = userEvent.setup({
          advanceTimers: jest.advanceTimersByTime,
        });
        const button = screen.getByTestId('process-element-delete');
        const settle = () =>
          act(async () => {
            jest.advanceTimersByTime(1000);
          });

        await user.hover(button);
        await settle();
        await user.unhover(button);
        await user.hover(button);
        await settle();

        expect(screen.getByRole('tooltip')).toHaveTextContent(expected);
        expect(button).toHaveAccessibleName('Delete');

        await user.click(button);

        expect(onDelete).toHaveBeenCalledWith('DS_1');
      }
    );
  });
});
