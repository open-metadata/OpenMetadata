# The process designer is an in-house reactflow canvas, and every edit is a function over the BPMN XML DOM

- **Status:** Accepted
- **Revisions:** v1 2026-11-09 (initial)
- **Deciders:** Harsha
- **Guard:** `bpmnEdit.utils.test.ts`, `useXmlHistory.test.ts`, `ProcessCanvas.test.tsx`, `ProcessDesigner.test.tsx`, `playwright/e2e/Features/BusinessProcess.spec.ts`, and `render_gallery.mjs` for drawing against the MIWG reference images
- **Related:** `docs/plans/2026-11-09-bpmn-process-models-design.md` ("Pick the editor", Appendix A.4), ADR:2026-11-09-business-process-documents-live-in-entity-extension-rows-by-content-hash

## Context
The design compared four editors. bpmn-js is MIT with an added clause that keeps the bpmn.io
watermark visible on every diagram, and its modeler bundle is 161,121 bytes gzipped. The KIE editor
is Apache-2.0 but brings its own React and PatternFly 5 in a 1,018,879-byte gzipped bundle. The UI
already ships reactflow 11 (`package.json`) and lays out graphs with dagre
(`utils/WorkflowLayout.ts`), and MIWG publishes a reference image for each reference model to check a
drawing against. Harsha chose to build the editor in house.

## Decision
- `ProcessCanvas` draws BPMN on reactflow 11 with glyphs from `BpmnGlyphs.tsx`, `BpmnMarkers.tsx`
  and `BpmnSvg.tsx`, and loads through `withSuspenseFallback(lazy(...))`. No bpmn-js,
  bpmn-moddle, bpmn-auto-layout or bpmnlint is a dependency.
- The designer holds the diagram as one XML string. `editXml(xml, edit)` parses a copy with `DOMParser`,
  runs one edit from `bpmnEdit.utils.ts` (`addElement`, `connect`, `rename`, `moveShape`,
  `deleteElement`, `appendElement` and the others) on that DOM, and serializes it with
  `XMLSerializer`. An edit changes only the elements it names, so vendor extensions and every
  element the palette cannot create stay in the document. The XML declaration is rewritten to
  `encoding="UTF-8"`, because the string is sent as UTF-8.
- The BPMN XML tab refuses malformed XML (`xmlParseError`) before any edit runs.
- Undo keeps 100 steps and at most 20 MiB of XML (`useXmlHistory.ts`). Edits with the same key less
  than 1,500 ms apart are one step, so the keystrokes of one field undo together.
- Zoom runs from 20 % to 300 % and the grid is 10 px (`bpmnEdit.constants.ts`). An imported document
  without BPMNDI gets a dagre layout, written into the document as BPMNDI, and the import preview says so.
- The UI checks only the connection rules of drawing (`connectionRefusal`). Validation runs on the
  server, and the status bar shows the issues the server returned for the last save
  (ADR:2026-11-09-bpmn-elements-that-start-or-end-without-a-flow-are-not-flagged).

## Consequences
The UI carries no watermark clause and no second component library. Its BPMN coverage is what this
code draws and edits. On 2026-11-09 every MIWG reference model drew with its reference's structure.
The envelope on a message flow with a visible message and a group's category label were missing.
Each fix to drawing lands here, not upstream. Revisit if the palette must cover far more of BPMN
than the spec's section 5.
