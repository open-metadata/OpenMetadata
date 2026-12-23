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
import { EntityTags } from 'Models';
import { MemoryRouter } from 'react-router-dom';
import {
  LabelType,
  State,
  TagLabel,
  TagLabelMetadata,
  TagSource,
} from '../../../generated/type/tagLabel';
import { ClassificationTagPickerProps } from '../../common/ClassificationTagPicker/ClassificationTagPicker';
import { GlossaryTermPickerProps } from '../../common/GlossaryTermPicker/GlossaryTermPicker';
import {
  TaskRequestKind,
  TaskRequestMode,
} from '../../TaskRequestDrawer/TaskRequestDrawer.interface';
import { LayoutType } from '../TagsViewer/TagsViewer.interface';
import TagsContainerV2 from './TagsContainerV2';

const TRIGGER_STATE = {
  isOpen: false,
  toggle: jest.fn(),
  open: jest.fn(),
  close: jest.fn(),
  selectedCount: 0,
};

let capturedClassificationProps: ClassificationTagPickerProps | undefined;

jest.mock(
  '../../common/ClassificationTagPicker/ClassificationTagPicker',
  () => {
    return jest
      .fn()
      .mockImplementation((props: ClassificationTagPickerProps) => {
        capturedClassificationProps = props;

        return (
          <div data-testid="mock-classification-picker">
            {props.renderTrigger?.(TRIGGER_STATE)}
          </div>
        );
      });
  }
);

let capturedGlossaryProps: GlossaryTermPickerProps | undefined;

jest.mock('../../common/GlossaryTermPicker/GlossaryTermPicker', () => {
  return jest.fn().mockImplementation((props: GlossaryTermPickerProps) => {
    capturedGlossaryProps = props;

    return (
      <div data-testid="mock-glossary-picker">
        {props.renderTrigger?.(TRIGGER_STATE)}
      </div>
    );
  });
});

// Renders a portaled link alongside its normal output, standing in for the "+n more" popover:
// the Popover mounts overlay content in `document.body`, so it is a React-tree descendant whose
// clicks bubble through the container while being a DOM sibling of it.
// The mock also echoes the `entityFqn` prop it receives back as a data attribute, so propagation
// tests can assert what TagsContainerV2 forwards to TagsViewer without rendering the real chip.
jest.mock('../TagsViewer/TagsViewer', () => {
  const { createPortal } = jest.requireActual('react-dom');

  return jest.fn().mockImplementation((props: { entityFqn?: string }) => (
    <div data-entity-fqn={props.entityFqn} data-testid="tags-viewer">
      {createPortal(
        <a data-testid="portaled-tag-link" href="/tag/PII">
          PII
        </a>,
        document.body
      )}
    </div>
  ));
});

jest.mock('../../Customization/GenericProvider/GenericContext', () => ({
  ...jest.requireActual('../../Customization/GenericProvider/GenericContext'),
  useGenericContext: () => ({
    onThreadLinkSelect: jest.fn(),
    activeTagDropdownKey: null,
    updateActiveTagDropdownKey: jest.fn(),
  }),
}));

jest.mock('../../Suggestions/SuggestionsProvider/SuggestionsProvider', () => ({
  useSuggestionsContext: () => ({ selectedUserSuggestions: undefined }),
}));

jest.mock('../../common/ExpandableCard/ExpandableCard', () =>
  jest
    .fn()
    .mockImplementation(({ children }) => (
      <div data-testid="expandable-card">{children}</div>
    ))
);

jest.mock('../../Suggestions/SuggestionsAlert/SuggestionsAlert', () =>
  jest.fn().mockImplementation(() => <div data-testid="suggestions-alert" />)
);

const mockOpenTaskRequest = jest.fn();

jest.mock('../../TaskRequestDrawer/useTaskRequestDrawer', () => ({
  useTaskRequestDrawer: () => ({
    openTaskRequest: mockOpenTaskRequest,
    taskRequestDrawer: <div data-testid="task-request-drawer" />,
  }),
}));

jest.mock('../../common/WidgetCard/WidgetCard', () =>
  jest.fn().mockImplementation(({ children, dataTestId, headerExtra }) => (
    <div data-testid={dataTestId}>
      {headerExtra}
      {children}
    </div>
  ))
);

const PERSONAL_DATA_FQN = 'PersonalData.Personal';
const PII_SENSITIVE_FQN = 'PII.Sensitive';
const TIER_GOLD_FQN = 'Tier.Tier1';

const APPLIED_AT_ISO = '2026-01-01T00:00:00Z';

const personalDataTag: EntityTags = {
  tagFQN: PERSONAL_DATA_FQN,
  source: TagSource.Classification,
  labelType: LabelType.Manual,
  state: State.Confirmed,
  appliedBy: 'admin',
  appliedAt: new Date(APPLIED_AT_ISO),
  description: 'Personal data',
};

const piiSensitiveTag: EntityTags = {
  tagFQN: PII_SENSITIVE_FQN,
  source: TagSource.Classification,
  labelType: LabelType.Manual,
  state: State.Confirmed,
  appliedBy: 'bot-classification',
  appliedAt: new Date(APPLIED_AT_ISO),
};

const tierTag: EntityTags = {
  tagFQN: TIER_GOLD_FQN,
  source: TagSource.Classification,
  labelType: LabelType.Manual,
  state: State.Confirmed,
};

const certificationTag: EntityTags = {
  tagFQN: 'Certification.Gold',
  source: TagSource.Classification,
  labelType: LabelType.Manual,
  state: State.Confirmed,
};

const mrrTerm: EntityTags = {
  tagFQN: 'Finance.MRR',
  source: TagSource.Glossary,
  labelType: LabelType.Automated,
  state: State.Suggested,
  appliedBy: 'bot-glossary',
  appliedAt: new Date(APPLIED_AT_ISO),
};

const renderTagsContainer = (props: {
  selectedTags: EntityTags[];
  onSelectionChange: jest.Mock;
}) => {
  capturedClassificationProps = undefined;

  return render(
    <MemoryRouter>
      <TagsContainerV2
        permission
        showInlineEditButton
        entityFqn="sample.db.schema.table"
        entityType="table"
        selectedTags={props.selectedTags}
        tagType={TagSource.Classification}
        onSelectionChange={props.onSelectionChange}
      />
    </MemoryRouter>
  );
};

const renderTagsContainerInsideClickableParent = (props: {
  selectedTags: EntityTags[];
  onSelectionChange: jest.Mock;
  onParentClick: jest.Mock;
  isGlossaryType?: boolean;
  newLook?: boolean;
}) => {
  capturedClassificationProps = undefined;

  return render(
    <MemoryRouter>
      <div
        data-testid="clickable-parent"
        role="presentation"
        onClick={props.onParentClick}>
        <TagsContainerV2
          permission
          showInlineEditButton
          entityFqn="sample.db.schema.table"
          entityType="table"
          newLook={props.newLook ?? false}
          selectedTags={props.selectedTags}
          tagType={
            props.isGlossaryType ? TagSource.Glossary : TagSource.Classification
          }
          onSelectionChange={props.onSelectionChange}
        />
      </div>
    </MemoryRouter>
  );
};

const emitClassificationChange = (tags: TagLabel[]) => {
  const onChange = capturedClassificationProps?.onChange;

  if (!onChange) {
    throw new Error('ClassificationTagPicker was never rendered');
  }

  return onChange(tags);
};

describe('TagsContainerV2 handleClassificationTagsChange', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    capturedClassificationProps = undefined;
  });

  it('preserves appliedBy and appliedAt on existing tag when a new tag is added', async () => {
    const onSelectionChange = jest.fn().mockResolvedValue(undefined);
    renderTagsContainer({
      selectedTags: [personalDataTag],
      onSelectionChange,
    });

    expect(capturedClassificationProps).toBeDefined();

    await act(async () => {
      await emitClassificationChange([
        personalDataTag,
        {
          tagFQN: TIER_GOLD_FQN,
          source: TagSource.Classification,
          labelType: LabelType.Manual,
          state: State.Confirmed,
          name: 'Tier1',
        },
      ]);
    });

    expect(onSelectionChange).toHaveBeenCalledTimes(1);

    const emitted = onSelectionChange.mock.calls[0][0] as EntityTags[];
    const survived = emitted.find((t) => t.tagFQN === PERSONAL_DATA_FQN);

    expect(survived).toEqual(
      expect.objectContaining({
        tagFQN: PERSONAL_DATA_FQN,
        source: TagSource.Classification,
        labelType: LabelType.Manual,
        state: State.Confirmed,
        appliedBy: 'admin',
        appliedAt: personalDataTag.appliedAt,
        description: 'Personal data',
      })
    );
  });

  it('passes every TagLabel schema field through to onSelectionChange', async () => {
    const onSelectionChange = jest.fn().mockResolvedValue(undefined);
    renderTagsContainer({
      selectedTags: [piiSensitiveTag],
      onSelectionChange,
    });

    expect(capturedClassificationProps).toBeDefined();

    const fullTag: Required<TagLabel> = {
      tagFQN: PERSONAL_DATA_FQN,
      source: TagSource.Classification,
      labelType: LabelType.Manual,
      state: State.Confirmed,
      name: 'Personal',
      displayName: 'Personal Data',
      description: 'Full TagLabel coverage fixture',
      style: { color: '#ABCDEF', iconURL: 'icon-url' },
      href: 'https://example.openmetadata/api/v1/tags/PersonalData.Personal',
      appliedBy: 'admin',
      appliedAt: new Date('2026-01-01T00:00:00Z'),
      metadata: {
        recognizer: {
          recognizerId: 'rec-1',
          recognizerName: 'pii-recognizer',
          score: 0.95,
        },
      } as TagLabelMetadata,
      reason: 'auto-classified',
    };

    await act(async () => {
      await emitClassificationChange([fullTag]);
    });

    expect(onSelectionChange).toHaveBeenCalledTimes(1);

    const emitted = onSelectionChange.mock.calls[0][0] as TagLabel[];
    const survived = emitted.find((t) => t.tagFQN === PERSONAL_DATA_FQN);

    for (const key of Object.keys(fullTag) as (keyof TagLabel)[]) {
      expect(survived?.[key]).toEqual(fullTag[key]);
    }
  });

  it('preserves style: null without converting it to an empty object', async () => {
    const tagWithNullStyle: EntityTags = {
      tagFQN: PERSONAL_DATA_FQN,
      source: TagSource.Classification,
      labelType: LabelType.Manual,
      state: State.Confirmed,
      style: null as unknown as EntityTags['style'],
      appliedBy: 'admin',
      appliedAt: new Date(APPLIED_AT_ISO),
    };

    const onSelectionChange = jest.fn().mockResolvedValue(undefined);
    renderTagsContainer({
      selectedTags: [piiSensitiveTag],
      onSelectionChange,
    });

    expect(capturedClassificationProps).toBeDefined();

    await act(async () => {
      await emitClassificationChange([tagWithNullStyle]);
    });

    expect(onSelectionChange).toHaveBeenCalledTimes(1);

    const emitted = onSelectionChange.mock.calls[0][0] as TagLabel[];
    const tag = emitted.find((t) => t.tagFQN === PERSONAL_DATA_FQN);

    expect(tag?.style).toBeNull();
  });

  it('add-one-remove-another in same save keeps surviving tag fields intact', async () => {
    const onSelectionChange = jest.fn().mockResolvedValue(undefined);
    renderTagsContainer({
      selectedTags: [personalDataTag, piiSensitiveTag],
      onSelectionChange,
    });

    expect(capturedClassificationProps).toBeDefined();

    await act(async () => {
      await emitClassificationChange([
        personalDataTag,
        {
          tagFQN: TIER_GOLD_FQN,
          source: TagSource.Classification,
          labelType: LabelType.Manual,
          state: State.Confirmed,
          name: 'Tier1',
        },
      ]);
    });

    expect(onSelectionChange).toHaveBeenCalledTimes(1);

    const emitted = onSelectionChange.mock.calls[0][0] as EntityTags[];

    expect(emitted).toHaveLength(2);

    const survived = emitted.find((t) => t.tagFQN === PERSONAL_DATA_FQN);
    const added = emitted.find((t) => t.tagFQN === TIER_GOLD_FQN);

    expect(survived).toEqual(
      expect.objectContaining({
        appliedBy: 'admin',
        appliedAt: personalDataTag.appliedAt,
        description: 'Personal data',
      })
    );
    expect(added).toEqual(
      expect.objectContaining({
        tagFQN: TIER_GOLD_FQN,
        source: TagSource.Classification,
        labelType: LabelType.Manual,
        state: State.Confirmed,
      })
    );
    expect(added?.appliedBy).toBeUndefined();
    expect(added?.appliedAt).toBeUndefined();
  });

  it('keeps the hidden Tier and Certification tags and the glossary terms when tags are saved', async () => {
    const onSelectionChange = jest.fn().mockResolvedValue(undefined);
    renderTagsContainer({
      selectedTags: [personalDataTag, tierTag, certificationTag, mrrTerm],
      onSelectionChange,
    });

    expect(capturedClassificationProps?.value).toEqual([personalDataTag]);

    await act(async () => {
      await emitClassificationChange([piiSensitiveTag]);
    });

    expect(onSelectionChange).toHaveBeenCalledWith([
      expect.objectContaining({ tagFQN: PII_SENSITIVE_FQN }),
      tierTag,
      certificationTag,
      mrrTerm,
    ]);
  });
});

describe('TagsContainerV2 click propagation', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    capturedClassificationProps = undefined;
  });

  // These two used to assert the opposite. Swallowing every click in the container also swallowed
  // the ones on its padding and on the gaps between chips, so on a clickable row or card the whole
  // tags column became a dead zone and the surface read as broken. Only the inner controls — the
  // tag links, the add/edit buttons, "+n more" — keep their clicks now.
  it('bubbles a click on the container itself to a clickable ancestor', () => {
    const onParentClick = jest.fn();
    renderTagsContainerInsideClickableParent({
      selectedTags: [personalDataTag],
      onSelectionChange: jest.fn().mockResolvedValue(undefined),
      onParentClick,
    });

    fireEvent.click(screen.getByTestId('tags-container'));

    expect(onParentClick).toHaveBeenCalledTimes(1);
  });

  it('bubbles a click on the glossary container itself to a clickable ancestor', () => {
    const onParentClick = jest.fn();
    renderTagsContainerInsideClickableParent({
      selectedTags: [],
      onSelectionChange: jest.fn().mockResolvedValue(undefined),
      onParentClick,
      isGlossaryType: true,
    });

    fireEvent.click(screen.getByTestId('glossary-container'));

    expect(onParentClick).toHaveBeenCalledTimes(1);
  });

  // The guard runs on the container, but the popover's content lives in `document.body`. A DOM
  // containment check treats it as foreign and lets the click through to the card behind it.
  it('keeps a click on portaled popover content from reaching the ancestor', () => {
    const onParentClick = jest.fn();
    renderTagsContainerInsideClickableParent({
      selectedTags: [personalDataTag],
      onSelectionChange: jest.fn().mockResolvedValue(undefined),
      onParentClick,
    });

    fireEvent.click(screen.getByTestId('portaled-tag-link'));

    expect(onParentClick).not.toHaveBeenCalled();
  });

  it('keeps inner controls working while blocking propagation to the ancestor', () => {
    const onParentClick = jest.fn();
    renderTagsContainerInsideClickableParent({
      selectedTags: [personalDataTag],
      onSelectionChange: jest.fn().mockResolvedValue(undefined),
      onParentClick,
    });

    // The picker is already rendered with the trigger button inside; clicking
    // the button opens the popover without propagating to the ancestor.
    const picker = screen.getByTestId('mock-classification-picker');
    fireEvent.click(within(picker).getByTestId('edit-button'));

    expect(onParentClick).not.toHaveBeenCalled();
  });

  it('still reaches the ancestor when the click originates outside the container', () => {
    const onParentClick = jest.fn();
    renderTagsContainerInsideClickableParent({
      selectedTags: [personalDataTag],
      onSelectionChange: jest.fn().mockResolvedValue(undefined),
      onParentClick,
    });

    fireEvent.click(screen.getByTestId('clickable-parent'));

    expect(onParentClick).toHaveBeenCalledTimes(1);
  });

  it('does not bubble newLook widget content clicks to a clickable ancestor', () => {
    const onParentClick = jest.fn();
    renderTagsContainerInsideClickableParent({
      newLook: true,
      selectedTags: [personalDataTag],
      onSelectionChange: jest.fn().mockResolvedValue(undefined),
      onParentClick,
    });

    fireEvent.click(screen.getByTestId('entity-tags'));

    expect(onParentClick).not.toHaveBeenCalled();
  });

  it('does not bubble newLook glossary widget content clicks to a clickable ancestor', () => {
    const onParentClick = jest.fn();
    renderTagsContainerInsideClickableParent({
      newLook: true,
      isGlossaryType: true,
      selectedTags: [personalDataTag],
      onSelectionChange: jest.fn().mockResolvedValue(undefined),
      onParentClick,
    });

    fireEvent.click(screen.getByTestId('entity-tags'));

    expect(onParentClick).not.toHaveBeenCalled();
  });

  it('keeps newLook inner controls working while blocking propagation to the ancestor', () => {
    const onParentClick = jest.fn();
    renderTagsContainerInsideClickableParent({
      newLook: true,
      selectedTags: [personalDataTag],
      onSelectionChange: jest.fn().mockResolvedValue(undefined),
      onParentClick,
    });

    const picker = screen.getByTestId('mock-classification-picker');
    fireEvent.click(within(picker).getByTestId('edit-button'));

    expect(onParentClick).not.toHaveBeenCalled();
  });
});

const GLOSSARY_MRR_FQN = mrrTerm.tagFQN;
const GLOSSARY_ARR_FQN = 'Finance.ARR';

// A term freshly picked from the glossary listing: no server-managed fields.
const arrTerm = {
  tagFQN: GLOSSARY_ARR_FQN,
  source: TagSource.Glossary,
} as TagLabel;

const emitGlossaryChange = (terms: TagLabel[]) => {
  const onChange = capturedGlossaryProps?.onChange;

  if (!onChange) {
    throw new Error('GlossaryTermPicker was never rendered');
  }

  return onChange(terms, terms);
};

const renderGlossaryContainer = (props: {
  selectedTags: EntityTags[];
  onSelectionChange: jest.Mock;
  newLook?: boolean;
}) => {
  capturedGlossaryProps = undefined;

  return render(
    <MemoryRouter>
      <TagsContainerV2
        permission
        showInlineEditButton
        entityFqn="sample.db.schema.table"
        entityType="table"
        newLook={props.newLook ?? true}
        selectedTags={props.selectedTags}
        tagType={TagSource.Glossary}
        onSelectionChange={props.onSelectionChange}
      />
    </MemoryRouter>
  );
};

describe('TagsContainerV2 glossary picker', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    capturedGlossaryProps = undefined;
  });

  it('anchors the picker to the add/edit icon rather than swapping the body', () => {
    renderGlossaryContainer({
      selectedTags: [mrrTerm],
      onSelectionChange: jest.fn(),
    });

    const picker = screen.getByTestId('mock-glossary-picker');

    // The icon is the picker's trigger, and the body still shows the terms.
    expect(within(picker).getByTestId('edit-button')).toBeInTheDocument();
    expect(screen.getByTestId('tags-viewer')).toBeInTheDocument();
    expect(screen.queryByTestId('mock-classification-picker')).toBeNull();
  });

  it('commits on Apply rather than per toggle', () => {
    renderGlossaryContainer({
      selectedTags: [mrrTerm],
      onSelectionChange: jest.fn(),
    });

    expect(capturedGlossaryProps?.commitMode).toBe('staged');
  });

  it('opens the popover when the icon is clicked', () => {
    renderGlossaryContainer({
      selectedTags: [mrrTerm],
      onSelectionChange: jest.fn(),
    });

    expect(capturedGlossaryProps?.isOpen).toBe(false);

    const picker = screen.getByTestId('mock-glossary-picker');
    fireEvent.click(within(picker).getByTestId('edit-button'));

    expect(capturedGlossaryProps?.isOpen).toBe(true);
  });

  it('seeds the picker with only the glossary labels', () => {
    renderGlossaryContainer({
      selectedTags: [mrrTerm, piiSensitiveTag],
      onSelectionChange: jest.fn(),
    });

    expect(capturedGlossaryProps?.value).toEqual([mrrTerm]);
  });

  it('keeps classification tags when glossary terms are saved', async () => {
    const onSelectionChange = jest.fn().mockResolvedValue(undefined);
    renderGlossaryContainer({
      selectedTags: [mrrTerm, piiSensitiveTag],
      onSelectionChange,
    });

    await act(async () => {
      await emitGlossaryChange([arrTerm]);
    });

    expect(onSelectionChange).toHaveBeenCalledWith([
      expect.objectContaining({
        tagFQN: GLOSSARY_ARR_FQN,
        source: TagSource.Glossary,
        labelType: LabelType.Manual,
        state: State.Confirmed,
      }),
      piiSensitiveTag,
    ]);
  });

  it('keeps the hidden Tier tag when glossary terms are saved', async () => {
    const onSelectionChange = jest.fn().mockResolvedValue(undefined);
    renderGlossaryContainer({
      selectedTags: [mrrTerm, tierTag, piiSensitiveTag],
      onSelectionChange,
    });

    await act(async () => {
      await emitGlossaryChange([arrTerm]);
    });

    expect(onSelectionChange).toHaveBeenCalledWith([
      expect.objectContaining({ tagFQN: GLOSSARY_ARR_FQN }),
      tierTag,
      piiSensitiveTag,
    ]);
  });

  it('keeps a classification tag that shares its FQN with a removed glossary term', async () => {
    const sameFqnTerm: EntityTags = {
      ...piiSensitiveTag,
      source: TagSource.Glossary,
    };
    const onSelectionChange = jest.fn().mockResolvedValue(undefined);
    renderGlossaryContainer({
      selectedTags: [sameFqnTerm, piiSensitiveTag],
      onSelectionChange,
    });

    await act(async () => {
      await emitGlossaryChange([arrTerm]);
    });

    expect(onSelectionChange).toHaveBeenCalledWith([
      expect.objectContaining({ tagFQN: GLOSSARY_ARR_FQN }),
      piiSensitiveTag,
    ]);
  });

  it('preserves server-managed fields on a term that survives the save', async () => {
    const onSelectionChange = jest.fn().mockResolvedValue(undefined);
    renderGlossaryContainer({
      selectedTags: [mrrTerm],
      onSelectionChange,
    });

    // GlossaryTermPicker hands back the applied label untouched.
    await act(async () => {
      await emitGlossaryChange([mrrTerm, arrTerm]);
    });

    expect(onSelectionChange).toHaveBeenCalledWith([
      expect.objectContaining({
        tagFQN: GLOSSARY_MRR_FQN,
        appliedBy: 'bot-glossary',
        appliedAt: new Date(APPLIED_AT_ISO),
        labelType: LabelType.Automated,
        state: State.Suggested,
      }),
      expect.objectContaining({ tagFQN: GLOSSARY_ARR_FQN }),
    ]);
  });

  it('skips the save when the selection is unchanged', async () => {
    const onSelectionChange = jest.fn().mockResolvedValue(undefined);
    renderGlossaryContainer({
      selectedTags: [mrrTerm],
      onSelectionChange,
    });

    await act(async () => {
      await emitGlossaryChange([mrrTerm]);
    });

    expect(onSelectionChange).not.toHaveBeenCalled();
  });
});

// TagsContainerV2 receives its own `entityFqn` prop for entity-level callers (e.g.
// EntityRightPanel) that have no `columnData`. Until this fix, both layout paths forwarded
// `columnData?.fqn ?? ''` to TagsViewer, dropping `entityFqn` entirely. That made the
// `tag.labelType === LabelType.Generated && entityFqn` guard in TagsViewer fail on the empty
// string, so a Generated tag on entity-level `tags` fell through to ClassificationTag instead of
// AutoClassificationTag. These tests assert the `entityFqn` value that actually reaches
// TagsViewer in each layout and caller scenario.
describe('TagsContainerV2 entityFqn propagation to TagsViewer', () => {
  const COLUMN_FQN = 'sample.db.schema.table.columns.col1';

  const generatedTag: EntityTags = {
    tagFQN: PII_SENSITIVE_FQN,
    source: TagSource.Classification,
    labelType: LabelType.Generated,
    state: State.Confirmed,
  };

  const renderForPropagation = (props: {
    entityFqn?: string;
    columnData?: { fqn: string; name?: string };
    layoutType?: LayoutType;
    newLook?: boolean;
  }) => {
    return render(
      <MemoryRouter>
        <TagsContainerV2
          permission
          columnData={props.columnData}
          entityFqn={props.entityFqn}
          entityType="table"
          layoutType={props.layoutType}
          newLook={props.newLook}
          selectedTags={[generatedTag]}
          tagType={TagSource.Classification}
        />
      </MemoryRouter>
    );
  };

  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('forwards entityFqn in vertical layout when columnData is absent (entity-level)', () => {
    renderForPropagation({ entityFqn: 'sample.db.schema.table' });

    expect(screen.getByTestId('tags-viewer')).toHaveAttribute(
      'data-entity-fqn',
      'sample.db.schema.table'
    );
  });

  it('forwards columnData.fqn in vertical layout when columnData is present (column-level)', () => {
    renderForPropagation({
      entityFqn: 'sample.db.schema.table',
      columnData: { fqn: COLUMN_FQN },
    });

    expect(screen.getByTestId('tags-viewer')).toHaveAttribute(
      'data-entity-fqn',
      COLUMN_FQN
    );
  });

  it('forwards entityFqn in horizontal layout when columnData is absent (entity-level)', () => {
    renderForPropagation({
      entityFqn: 'sample.db.schema.table',
      layoutType: LayoutType.HORIZONTAL,
    });

    expect(screen.getByTestId('tags-viewer')).toHaveAttribute(
      'data-entity-fqn',
      'sample.db.schema.table'
    );
  });

  it('forwards columnData.fqn in horizontal layout when columnData is present (column-level)', () => {
    renderForPropagation({
      entityFqn: 'sample.db.schema.table',
      columnData: { fqn: COLUMN_FQN },
      layoutType: LayoutType.HORIZONTAL,
    });

    expect(screen.getByTestId('tags-viewer')).toHaveAttribute(
      'data-entity-fqn',
      COLUMN_FQN
    );
  });

  it('forwards empty string when neither entityFqn nor columnData is provided', () => {
    renderForPropagation({});

    expect(screen.getByTestId('tags-viewer')).toHaveAttribute(
      'data-entity-fqn',
      ''
    );
  });

  it('forwards entityFqn in newLook vertical layout when columnData is absent', () => {
    renderForPropagation({
      entityFqn: 'sample.db.schema.table',
      newLook: true,
    });

    expect(screen.getByTestId('tags-viewer')).toHaveAttribute(
      'data-entity-fqn',
      'sample.db.schema.table'
    );
  });
});

describe('TagsContainerV2 table cell action row', () => {
  const renderTableCell = (selectedTags: EntityTags[]) =>
    render(
      <MemoryRouter>
        <TagsContainerV2
          permission
          showBottomEditButton
          entityFqn="sample.db.schema.table"
          entityType="table"
          selectedTags={selectedTags}
          tagType={TagSource.Classification}>
          <span data-testid="task-icons" />
        </TagsContainerV2>
      </MemoryRouter>
    );

  it('renders the add button in the same row as the task icons when there are no tags', () => {
    renderTableCell([]);

    const taskIcons = screen.getByTestId('task-icons');

    expect(screen.getByTestId('add-tag').closest('.w-full.d-flex')).toBe(
      taskIcons.parentElement
    );
    expect(screen.queryByTestId('entity-tags')).toBeNull();
  });

  it('renders the edit button in the same row as the task icons when tags exist', () => {
    renderTableCell([personalDataTag]);

    const taskIcons = screen.getByTestId('task-icons');

    expect(screen.getByTestId('edit-button').closest('.w-full.d-flex')).toBe(
      taskIcons.parentElement
    );
    expect(screen.queryByTestId('add-tag')).toBeNull();
  });
});

describe('TagsContainerV2 task buttons for users who cannot edit tags', () => {
  const renderHeader = (props: {
    permission: boolean;
    showTaskHandler?: boolean;
    selectedTags?: EntityTags[];
  }) =>
    render(
      <MemoryRouter>
        <TagsContainerV2
          newLook
          entityFqn="sample.db.schema.table"
          entityType="table"
          permission={props.permission}
          selectedTags={props.selectedTags ?? [personalDataTag]}
          showTaskHandler={props.showTaskHandler}
          tagType={TagSource.Classification}
        />
      </MemoryRouter>
    );

  it.each([
    ['an update', [personalDataTag], TaskRequestMode.Update],
    ['a request', [], TaskRequestMode.Request],
  ])('opens %s for the asset tags in the drawer', (_, selectedTags, mode) => {
    mockOpenTaskRequest.mockClear();
    renderHeader({ permission: false, showTaskHandler: true, selectedTags });

    fireEvent.click(screen.getByTestId('request-entity-tags'));

    expect(mockOpenTaskRequest).toHaveBeenCalledWith({
      kind: TaskRequestKind.Tags,
      mode,
      entityType: 'table',
      entityFqn: 'sample.db.schema.table',
    });
    expect(screen.getByTestId('task-request-drawer')).toBeInTheDocument();
  });

  it('shows request and conversation buttons, but no edit button, when the caller enables tasks', () => {
    renderHeader({ permission: false, showTaskHandler: true });

    expect(screen.getByTestId('request-entity-tags')).toBeInTheDocument();
    expect(screen.getByTestId('tag-thread')).toBeInTheDocument();
    expect(screen.queryByTestId('edit-button')).toBeNull();
  });

  it('shows no buttons on a read-only view that leaves showTaskHandler unset', () => {
    renderHeader({ permission: false });

    expect(screen.queryByTestId('request-entity-tags')).toBeNull();
    expect(screen.queryByTestId('tag-thread')).toBeNull();
    expect(screen.queryByTestId('edit-button')).toBeNull();
  });

  it('keeps every button for a user who can edit tags', () => {
    renderHeader({ permission: true });

    expect(screen.getByTestId('edit-button')).toBeInTheDocument();
    expect(screen.getByTestId('request-entity-tags')).toBeInTheDocument();
    expect(screen.getByTestId('tag-thread')).toBeInTheDocument();
  });

  it('hides the task buttons when the caller turns them off', () => {
    renderHeader({ permission: true, showTaskHandler: false });

    expect(screen.getByTestId('edit-button')).toBeInTheDocument();
    expect(screen.queryByTestId('request-entity-tags')).toBeNull();
    expect(screen.queryByTestId('tag-thread')).toBeNull();
  });
});
