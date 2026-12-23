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

import { act, fireEvent, render, screen } from '@testing-library/react';
import { EntityTags } from 'Models';
import { MemoryRouter } from 'react-router-dom';
import {
  LabelType,
  State,
  TagLabel,
  TagLabelMetadata,
  TagSource,
} from '../../../generated/type/tagLabel';
import TagsContainerV2 from './TagsContainerV2';

let capturedOnSubmit:
  | ((data: { value: string; data?: Partial<EntityTags> }[]) => Promise<void>)
  | undefined;

jest.mock('../TagsSelectForm/TagsSelectForm.component', () => {
  return jest.fn().mockImplementation((props) => {
    capturedOnSubmit = props.onSubmit;

    return <div data-testid="mock-tag-select-form">TagSelectForm</div>;
  });
});

// Renders a portaled link alongside its normal output, standing in for the "+n more" popover:
// antd mounts overlay content in `document.body`, so it is a React-tree descendant whose clicks
// bubble through the container while being a DOM sibling of it.
jest.mock('../TagsViewer/TagsViewer', () => {
  const { createPortal } = jest.requireActual('react-dom');

  return jest.fn().mockImplementation(() => (
    <div data-testid="tags-viewer">
      {createPortal(
        <a data-testid="portaled-tag-link" href="/tag/PII">
          PII
        </a>,
        document.body
      )}
    </div>
  ));
});

jest.mock('../TagsV1/TagsV1.component', () =>
  jest.fn().mockImplementation(() => <div data-testid="tags-v1" />)
);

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

jest.mock('../../common/WidgetCard/WidgetCard', () =>
  jest
    .fn()
    .mockImplementation(({ children, dataTestId }) => (
      <div data-testid={dataTestId}>{children}</div>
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

const GLOSSARY_ARR_FQN = 'Finance.ARR';

const renderTagsContainer = (props: {
  selectedTags: EntityTags[];
  onSelectionChange: jest.Mock;
  tagType?: TagSource;
}) => {
  capturedOnSubmit = undefined;

  return render(
    <MemoryRouter>
      <TagsContainerV2
        permission
        showInlineEditButton
        entityFqn="sample.db.schema.table"
        entityType="table"
        selectedTags={props.selectedTags}
        tagType={props.tagType ?? TagSource.Classification}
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
  capturedOnSubmit = undefined;

  return render(
    <MemoryRouter>
      <div data-testid="clickable-parent" onClick={props.onParentClick}>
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

const enterEditMode = async () => {
  const editButton = screen.getByTestId('edit-button');
  fireEvent.click(editButton);
  await screen.findByTestId('mock-tag-select-form');
};

describe('TagsContainerV2 handleSave', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    capturedOnSubmit = undefined;
  });

  it('preserves appliedBy and appliedAt on existing tag when a new tag is added', async () => {
    const onSelectionChange = jest.fn().mockResolvedValue(undefined);
    renderTagsContainer({
      selectedTags: [personalDataTag],
      onSelectionChange,
    });

    await enterEditMode();

    expect(capturedOnSubmit).toBeDefined();

    await act(async () => {
      await capturedOnSubmit?.([
        { value: PERSONAL_DATA_FQN, data: personalDataTag },
        {
          value: TIER_GOLD_FQN,
          data: { name: 'Tier1', tagFQN: TIER_GOLD_FQN },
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
    // Seed with a different tag so the new selection genuinely changes the FQN list
    // and isn't short-circuited by the no-op guard inside handleSave.
    renderTagsContainer({
      selectedTags: [piiSensitiveTag],
      onSelectionChange,
    });

    await enterEditMode();

    expect(capturedOnSubmit).toBeDefined();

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
      await capturedOnSubmit?.([{ value: fullTag.tagFQN, data: fullTag }]);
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

    await enterEditMode();

    expect(capturedOnSubmit).toBeDefined();

    await act(async () => {
      await capturedOnSubmit?.([
        { value: PERSONAL_DATA_FQN, data: tagWithNullStyle },
      ]);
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

    await enterEditMode();

    expect(capturedOnSubmit).toBeDefined();

    await act(async () => {
      await capturedOnSubmit?.([
        { value: PERSONAL_DATA_FQN, data: personalDataTag },
        {
          value: TIER_GOLD_FQN,
          data: { name: 'Tier1', tagFQN: TIER_GOLD_FQN },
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

    await enterEditMode();

    await act(async () => {
      await capturedOnSubmit?.([
        { value: PII_SENSITIVE_FQN, data: piiSensitiveTag },
      ]);
    });

    expect(onSelectionChange).toHaveBeenCalledWith([
      expect.objectContaining({ tagFQN: PII_SENSITIVE_FQN }),
      tierTag,
      certificationTag,
      mrrTerm,
    ]);
  });

  it('keeps the hidden Tier tag when glossary terms are saved', async () => {
    const onSelectionChange = jest.fn().mockResolvedValue(undefined);
    renderTagsContainer({
      selectedTags: [mrrTerm, tierTag, piiSensitiveTag],
      onSelectionChange,
      tagType: TagSource.Glossary,
    });

    await enterEditMode();

    await act(async () => {
      await capturedOnSubmit?.([{ value: GLOSSARY_ARR_FQN }]);
    });

    expect(onSelectionChange).toHaveBeenCalledWith([
      expect.objectContaining({
        tagFQN: GLOSSARY_ARR_FQN,
        source: TagSource.Glossary,
      }),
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
    renderTagsContainer({
      selectedTags: [sameFqnTerm, piiSensitiveTag],
      onSelectionChange,
      tagType: TagSource.Glossary,
    });

    await enterEditMode();

    await act(async () => {
      await capturedOnSubmit?.([{ value: GLOSSARY_ARR_FQN }]);
    });

    expect(onSelectionChange).toHaveBeenCalledWith([
      expect.objectContaining({ tagFQN: GLOSSARY_ARR_FQN }),
      piiSensitiveTag,
    ]);
  });
});

describe('TagsContainerV2 click propagation', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    capturedOnSubmit = undefined;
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

  it('keeps inner controls working while blocking propagation to the ancestor', async () => {
    const onParentClick = jest.fn();
    renderTagsContainerInsideClickableParent({
      selectedTags: [personalDataTag],
      onSelectionChange: jest.fn().mockResolvedValue(undefined),
      onParentClick,
    });

    await enterEditMode();

    expect(screen.getByTestId('mock-tag-select-form')).toBeInTheDocument();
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

  it('keeps newLook inner controls working while blocking propagation to the ancestor', async () => {
    const onParentClick = jest.fn();
    renderTagsContainerInsideClickableParent({
      newLook: true,
      selectedTags: [personalDataTag],
      onSelectionChange: jest.fn().mockResolvedValue(undefined),
      onParentClick,
    });

    await enterEditMode();

    expect(screen.getByTestId('mock-tag-select-form')).toBeInTheDocument();
    expect(onParentClick).not.toHaveBeenCalled();
  });
});
