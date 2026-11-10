# The BPMN reader refuses DTDs and external entities and caps a document at 5 MiB

- **Status:** Accepted
- **Revisions:** v1 2026-11-09 (initial) · v2 2026-11-10 (limit wording, name and id length) · v3 2026-11-10 (a publish replaces a document the reader refuses) · v4 2026-11-10 (references are bounded like ids)
- **Deciders:** Harsha. The 5 MiB cap comes from the Business Process Designer spec v0.1 (NFR-4), which Harsha set as the target. The other caps are defaults chosen during design review and implementation. Harsha did not set them.
- **Guard:** `BpmnDocumentReaderTest.hostileDocumentsAreRejectedWithoutAnyConnection`, `BpmnDocumentReaderTest.malformedXmlIsRejectedByName`, `BpmnDocumentReaderTest.largestReferenceModelParsesQuickly`, `BusinessProcessDraftIT.aDraftOfFiveMebibytes_isStoredAndOneByteMoreIsRefused`, `BusinessProcessDraftIT.aDocumentWithADoctype_400`, `BusinessProcessPublishIT.aCorrectedDraft_isPublishedOverADocumentTheReaderNoLongerReads`, `BpmnDocumentReaderTest.aReferenceLongerThanAnyIdIsALimitAndNeverRepeatedInAnError`
- **Related:** `docs/plans/2026-11-09-bpmn-process-models-design.md` (Appendix A.3, A.5), ADR:2026-11-03-input-parsing-is-bounded, ADR:2026-11-09-business-process-documents-live-in-entity-extension-rows-by-content-hash

## Context
Every draft save sends user XML to the server, and the server parses it to validate the draft,
compute steps and diff a publish. A DTD is how an XML document asks a parser to fetch a URL or read
a file. Flowable's converter, already on the classpath, fetched a DTD and external entities over HTTP
when run with `validateSchema=true` and `enableSafeBpmnXml=false` (design doc Appendix A.3). A StAX
parser may also split one text node into several events, and Flowable on the JDK parser kept only
the last piece of 11 vendor texts (Appendix A.2).

## Decision
`BpmnDocumentReader.read` is a pure function from bytes to `Parsed` or `Rejected`. It never calls
Flowable. `BpmnXmlInput` builds a `WstxInputFactory` directly with:

| Setting | Value | Why |
|---|---|---|
| `SUPPORT_DTD`, `IS_SUPPORTING_EXTERNAL_ENTITIES` | false | No DTD or entity resolves |
| `IS_COALESCING` | true | Split text is joined before use |
| `P_MAX_ELEMENT_COUNT` | 50,000 | The prototype's 10,000 binds near 1 MB: ADONIS's MIWG export of B.2.0 has 7,212 elements in 907 KB (measured in design review). 50,000 lets a 5 MiB file of that density through |
| `P_MAX_ELEMENT_DEPTH` | 64 | The deepest MIWG reference model nests 11 levels |
| `P_MAX_ATTRIBUTE_SIZE` | 65,536 | Bounds one attribute |
| `P_MAX_TEXT_LENGTH` | 1,048,576 | Bounds one text node |

The reader also caps what it keeps. `MAX_BYTES` is 5 MiB, from spec NFR-4, and `PUT .../draft`
reads at most one byte more before it answers 413. Each `documentation` keeps its first 8,000
characters in the graph. The document keeps all of it. The summary keeps the first 20 warnings and
counts all of them. An `om:property` needs a name of at most 64 characters, a value is cut to 1,000
characters, and a node keeps at most 20 properties. A link row keeps at most 25 steps with their
total (`BpmnGraph.MAX_STEPS`).

A rejection names its error with a code:

| Code | When |
|---|---|
| `document-too-large` | More than 5 MiB |
| `dtd-not-allowed` | The parser reports a DTD event, before any entity resolves |
| `processing-instruction-not-allowed` | Any processing instruction, such as `xml-stylesheet` |
| `root-not-bpmn-definitions` | The root is not `definitions` in `http://www.omg.org/spec/BPMN/20100524/MODEL` |
| `limit-exceeded` | A Woodstox limit above is hit |
| `malformed-xml` | Woodstox cannot parse the bytes |
| `duplicate-linkable-id` | Two linkable elements share an id. A duplicate on other elements is a warning |
| `om-links-in-document` | The document holds an `om:dataAsset` (ADR:2026-11-09-business-process-links-are-staged-uses-rows-filtered-per-caller) |

The reader does not validate against the BPMN XSD. `BpmnDocumentReader.VERSION` is 4 and is stored
in each published summary as `readerVersion`.

## Consequences
The 11 hostile documents of the design's prototype each fail with their code, and the test's local
listener receives no connection. A stored document that a later reader rejects would make its draft
and outline unreadable. A change that tightens a rule must bump `VERSION` and say what happens to
stored documents. Raising `MAX_BYTES` also raises the size of each draft content row by four thirds
of the new value.

## Amendment (v2, 2026-11-10): every parser limit is a limit, and names and ids are bounded
Woodstox words its limits differently ("Maximum element count limit (N) exceeded", "Text size limit
(N) exceeded", "Attribute limit (N) exceeded"). `BpmnXmlInput` now matches `limit (N) exceeded`
without regard to case, so each of them is `limit-exceeded`. Before, three of them came back as
`malformed-xml`.

Woodstox 5.4.0 accepts an attribute of more than 65,536 characters, so nothing else bounded one.
`BpmnDocumentReader.MAX_LABEL_CHARS` is 256, the length the platform allows an entity name
(`basic.json` `entityName`). A name is cut to it in the graph, so link rows, outlines and issues
carry at most that. The document keeps the name whole. An id longer than it is `limit-exceeded`
without repeating the id, because links are keyed by id and a cut id could match another one. A
warning is cut to `BusinessProcessDocuments.MAX_TEXT_CHARS`.

This tightens the reader, so `VERSION` is 3. A stored document with an id over 256 characters is
rejected by the new reader and its draft and outline become unreadable. No such document exists
outside development databases, because the feature is unreleased.

## Amendment (v3, 2026-11-10): a publish replaces a document the reader refuses
A publish read the document it replaces to count what changed, and refused with 400 when the reader
rejected it. So a document published before a rule tightened could never be replaced: every later
publish of a corrected draft failed. A publish now reads that document only for the diff. When the
reader refuses it, the new summary has no `changes`, and the version history shows no counts for
that revision, because the server cannot say what changed. Saving the corrected draft never reads
the old document. Until that publish, the old document's published links and its outline stay
unreadable, as v2 says.

## Amendment (v4, 2026-11-10): references are bounded like ids
v2 bounded names and ids but kept each reference whole: `calledElement`, `attachedToRef`,
`processRef`, `default`, a flow's ends, a data reference, a data association, a lane's
`flowNodeRef` and a diagram's `bpmnElement`. A 60,000-character `calledElement` was published, and
the MCP outline carried it. A reference names an element by its id, so one whose local part is
longer than `MAX_LABEL_CHARS` can never resolve. It is now `limit-exceeded`, without repeating the
reference, like a long id.

This tightens the reader, so `VERSION` is 4. A stored document with such a reference is rejected
by the new reader: its draft and outline become unreadable, and v3 lets a corrected draft be
published over it. No such document exists outside development databases, because the feature is
unreleased.
