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

import { Document } from '../../generated/entity/docStore/document';
import { Persona } from '../../generated/entity/teams/persona';
import { PageType } from '../../generated/system/ui/page';
import {
  selectIsDirty,
  selectIsReady,
  usePersonaCustomizeStore,
} from './usePersonaCustomizeStore';

// A custom persona: the store must not depend on `provider`.
const persona = {
  id: 'p1',
  name: 'steward',
  fullyQualifiedName: 'steward',
} as Persona;

const documentWith = (...pageTypes: PageType[]) =>
  ({
    id: 'doc',
    name: 'steward',
    data: { pages: pageTypes.map((pageType) => ({ pageType })) },
  } as unknown as Document);

const saved = documentWith(PageType.Domain);
const edited = documentWith(PageType.Domain, PageType.Table);

const store = () => usePersonaCustomizeStore.getState();

describe('usePersonaCustomizeStore', () => {
  beforeEach(() => {
    store().stop();
    store().start(persona, saved, true);
  });

  it('is clean and ready for the opened persona only', () => {
    expect(selectIsDirty(store())).toBe(false);
    expect(selectIsReady('steward')(store())).toBe(true);
    expect(selectIsReady('other')(store())).toBe(false);
  });

  it('is dirty after an edit, without reloading the open editors', () => {
    const { revision } = store();
    store().updateDraft(() => edited);

    expect(selectIsDirty(store())).toBe(true);
    expect(store().revision).toBe(revision);
  });

  it('resumes unsaved edits when the same persona is opened again', () => {
    store().updateDraft(() => edited);
    store().start(persona, saved, false);

    expect(store().draftDocument?.data).toEqual(edited.data);
    expect(store().canEdit).toBe(false);
  });

  it('resumes edits on top of what someone else saved since', () => {
    const latest = documentWith(PageType.Domain, PageType.Metric);
    store().updateDraft(() => edited);
    store().start(persona, latest, true);

    const { savedDocument, draftDocument } = store();

    expect(savedDocument).toBe(latest);
    expect(draftDocument?.data.pages).toEqual([
      { pageType: PageType.Domain },
      { pageType: PageType.Metric },
      { pageType: PageType.Table },
    ]);
  });

  it('drops the edits when another persona is opened', () => {
    store().updateDraft(() => edited);
    store().start({ ...persona, id: 'p2' }, saved, true);

    expect(store().draftDocument).toBe(saved);
  });

  it('reloads the open editors when the draft is replaced or discarded', () => {
    const { revision } = store();
    store().replaceDraft(() => edited);

    expect(store().draftDocument).toBe(edited);
    expect(store().revision).toBe(revision + 1);

    store().discard();

    expect(store().draftDocument).toBe(saved);
    expect(store().revision).toBe(revision + 2);
  });

  it('is clean again once saved', () => {
    store().updateDraft(() => edited);
    store().markSaved(edited, edited);

    expect(selectIsDirty(store())).toBe(false);
    expect(store().savedDocument).toBe(edited);
  });

  it('keeps edits made while an earlier draft was being saved', () => {
    const later = documentWith(PageType.Domain, PageType.Metric);
    store().updateDraft(() => edited);
    store().updateDraft(() => later);
    store().markSaved(edited, edited);

    expect(store().savedDocument).toBe(edited);
    expect(store().draftDocument).toEqual(later);
    expect(selectIsDirty(store())).toBe(true);
  });

  it('reloads the open editors only for what someone else saved', () => {
    const { revision } = store();
    store().updateDraft(() => edited);
    store().markSaved(edited, edited);

    expect(store().revision).toBe(revision);

    store().markSaved(saved, edited, true);

    expect(store().revision).toBe(revision + 1);
  });

  it('ignores a save that finishes after another persona was opened', () => {
    const late = { ...edited, fullyQualifiedName: 'persona.other' };
    store().markSaved(late, edited);

    expect(store().savedDocument).toBe(saved);
  });

  it('ignores edits while no persona is open', () => {
    store().stop();
    store().updateDraft(() => edited);
    store().replaceDraft(() => edited);

    expect(store().draftDocument).toBeUndefined();
  });
});
