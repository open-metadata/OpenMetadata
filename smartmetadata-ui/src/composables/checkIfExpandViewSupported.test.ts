import { describe, expect, it } from "vitest";
import { checkIfExpandViewSupported } from "./checkIfExpandViewSupported";

describe("checkIfExpandViewSupported", () => {
  it("is true on the official glossary terms tab and term overview tab", () => {
    expect(checkIfExpandViewSupported("Glossary", "terms")).toBe(true);
    expect(checkIfExpandViewSupported("GlossaryTerm", "overview")).toBe(true);
    expect(checkIfExpandViewSupported("Glossary", "", "terms")).toBe(true);
  });

  it("is false on other official tabs", () => {
    expect(checkIfExpandViewSupported("Glossary", "review")).toBe(false);
    expect(checkIfExpandViewSupported("GlossaryTerm", "assets")).toBe(false);
    expect(checkIfExpandViewSupported("Glossary", "", "review")).toBe(false);
  });
});
