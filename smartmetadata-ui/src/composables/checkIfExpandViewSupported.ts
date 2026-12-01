/**
 * Copyright 2026 SmartMetadata authors.
 * Licensed under the Apache License, Version 2.0.
 *
 * Official checkIfExpandViewSupported (CustomizePageEntityTabUtils.ts):
 * the expand control is shown only on the page type\'s expand-supported tab.
 */
export type ExpandViewPageType = "Glossary" | "GlossaryTerm";

const EXPAND_VIEW_SUPPORTED_TAB: Record<ExpandViewPageType, string> = {
  Glossary: "terms",
  GlossaryTerm: "overview",
};

export function checkIfExpandViewSupported(
  pageType: ExpandViewPageType,
  activeTab: string,
  firstTabKey?: string,
): boolean {
  const expandTab = EXPAND_VIEW_SUPPORTED_TAB[pageType];
  return (!activeTab && firstTabKey === expandTab) || activeTab === expandTab;
}
