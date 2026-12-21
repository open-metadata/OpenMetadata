# Ontology library packs are verbatim pinned upstream releases

- **Status:** Accepted
- **Revisions:** v1 2026-11-06 (initial); v2 2026-11-07 (GS1 EPCIS and CBV included pending confirmation); v3 2026-11-07 (verbatim triples: converted-to-Turtle sources; IOF Core and Supply Chain added); v4 2026-11-07 (IOF pack covers every Released module of the production release); v5 2026-11-08 (bounded browsing caches and summary responses); v6 2026-12-08 (packs list their namespaces; library definitions named after the pack); v7 2026-12-15 (the planned counts of every pack are pinned and its plan is checked against the write path; no pack is installed on a database to prove it stores)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `python3 scripts/ontology-packs/generate.py --check` (`make ontology-packs-check`, also a `make harness-check` warning), OntologyPackCatalogTest, OntologyPackVerifierTest, BundledOntologyPackImportTest, NativeOntologyPackInstallJobIT
- **Related:** ADR:2026-10-19-native-ontology-imports-use-working-drafts

## Context

The library packs were four- to ten-concept SKOS sketches written by us, under IRIs we invented (`https://open-metadata.org/library/...`), and named FIBO, FHIR and GS1. A user who installed "FIBO" got concepts that no FIBO document, mapping or SPARQL query recognises. Importing a real standard is now possible because the native importer keeps what it can hold and reports the rest (ADR:2026-10-19-native-ontology-imports-use-working-drafts), so the sketches no longer earn their place where an open, permissively licensed ontology exists.

## Decision

A bundled pack is an upstream release, byte for byte, at a pinned URL, with the publisher's IRIs. `scripts/ontology-packs/sources.json` holds one entry per pack (publisher, version, pinned URL, `sourceSha256`, license and license URL, attribution text, industry, layer, modules). `scripts/ontology-packs/generate.py`, which needs only the Python standard library, is the only writer of the payloads under `openmetadata-spec/src/main/resources/rdf/ontology-packs/`, the manifests and `index.json` under `openmetadata-service/src/main/resources/json/data/ontology/packs/`, the payload README, and the generated block of `NOTICE`. It downloads a payload only when the checked-in file does not already match its pinned hash, so a second run changes nothing, and `--check` verifies everything offline. It never converts a format: Turtle stays Turtle and RDF/XML stays RDF/XML, because the importer reads both. A publisher that changes a pinned file fails the run until a maintainer reviews it and re-pins.

A pack ships only when its license permits redistribution inside an Apache-2.0 distribution with attribution. The generator rejects any license that is not in `allowedLicenses` of the source list: CC BY 4.0 and 1.0, CC0, MIT, BSD-3-Clause, Apache-2.0, the W3C Software and Document and Document licenses, and the Open Data Commons PDDL. A pack names its attribution in the manifest, the Library detail shows it, and `NOTICE` carries it.

These are not bundled, and the source list records the reason for each: schema.org (CC BY-SA 3.0 share-alike needs counsel), DCMI Terms (license unconfirmed), SAREF (the ETSI license text could not be read), QUDT (not evaluated; its header carries a UCUM notice), ISA-95 (a paid standard) and HR Open (no RDF form). Reversing an exclusion needs a new record.

ISA-95 and HR Open keep an OpenMetadata-authored starter, renamed `<Standard> Starter (OpenMetadata-authored)`, licensed Apache-2.0 as part of OpenMetadata, and described as aligned to the standard. A starter never claims to be a subset or a copy of it.

A manifest counts a module's `conceptCount` as the distinct IRIs typed `owl:Class`, `rdfs:Class` or `skos:Concept` in its file, and `relationshipCount` as the distinct IRI-to-IRI `rdfs:subClassOf`, `rdfs:subPropertyOf` and `skos:broader`, `narrower` and `related` statements. They describe the file, so a module that re-declares terms of its dependency counts them again.

Every pack installs through the library install job, whatever its size: there is no per-pack install mode. The preview, review and sample of a pack read its modules through the trusted parser, against their catalogue checksums, and are not held to the 1,000 changed definitions that one interactive native import accepts. The review lists at most 5,000 items. Every pack fits the 50,000-member ontology limit. `BundledOntologyPackImportTest` previews each pack and pins its install plan (amendment v7).

The catalogue reads `json/data/ontology/packs/index.json`, which the generator writes, instead of a hard-coded list. A missing index, a missing or malformed manifest, or a manifest whose `id` differs from its file name stops the server at startup.

**Amendment v2: GS1 EPCIS and CBV are included pending confirmation.** GS1 publishes the EPCIS 2.0.1 and CBV 2.0.1 ontology files openly at ref.gs1.org. The files carry no license statement, and we found no GS1 terms that grant or refuse redistribution. The product owner decided to include them. The `epcis` pack ("GS1 EPCIS 2.0 and CBV") holds both files verbatim as two modules, `cbv` and `epcis` (which depends on `cbv`), and replaces the OpenMetadata-authored EPCIS starter. Its license is recorded as "No license statement published by GS1; included pending confirmation", a value `allowedLicenses` lists by name so no other unlicensed pack can slip in. If GS1 tells us we cannot redistribute them, we remove the pack and ship that in a release: delete the `epcis` entry from `sources.json`, run `make ontology-packs` (it deletes the payloads, manifest and NOTICE entry), and release. An installation already made keeps its concepts, as with any pack the catalogue stops offering.

**Amendment v3: verbatim triples, and the IOF ontologies as a full manufacturing pack.** "Verbatim bytes" becomes "verbatim triples". A source we cannot parse as published is converted to Turtle by the generator. The case is an RDF/XML file that opens with a DOCTYPE declaring internal entities: the XXE guard in `SafeRdfModelParser` refuses every DOCTYPE on every path, `parseTrusted` included, and that guard does not change. A module that declares `"convert": "turtle"` in `sources.json` is downloaded, checked against its pinned `sourceSha256` as before, converted with rdflib, proved isomorphic to the source graph (same triple count, rdflib graph isomorphism), and written as sorted N-Triples-style Turtle with canonical, module-unique blank-node labels (the preview joins module bodies, so labels must not repeat across modules), so a rerun is byte-identical. `sources.json` records both `sourceSha256` (the published file) and `payloadSha256` (the stored Turtle); the manifest's `sha256` is the payload hash and its `sourceSha256` is the published-file hash. `make ontology-packs-check` stays offline and standard-library only: it compares the checked-in payload to `payloadSha256`. rdflib is a dev-only dependency, imported only when a conversion runs; a run that finds every payload current never loads it. IRIs, literals and structure are the publisher's; only the serialization differs. The `iof` pack ("Industrial Ontologies Foundry (IOF)", release 202603) is the first user. It holds four modules pinned to commit `0c5af080dba16489db1b5c7a432a34222524c6e9` of `iofoundry/ontology` (tag `Release_202603`) so a moved tag cannot change the source: `bfo`, `annotation-vocabulary`, `core` (depends on both) and `supply-chain` (depends on `core`). All four are converted, because the pack loader requires one RDF format per selection. The `bfo` module is IOF's own cached copy `cache/bfo/2020/bfo.rdf`, not the BFO purl, which now redirects to a different profile of BFO. IOF is MIT licensed; BFO is CC BY 4.0. A manifest records one license per pack, so the pack license is "MIT; BFO module CC BY 4.0", which `allowedLicenses` lists by name, and the attribution carries both notices and the Open Applications Group copyright of the Supply Chain module. The ISA-95 starter stays as the OpenMetadata-authored outline aligned to the standard; the Library presents IOF as the full manufacturing ontology.

**Amendment v4: the IOF pack mirrors IOF's production release.** The `iof` pack holds every module that a `*/AboutIOFProd.rdf` manifest at `Release_202603` imports and marks `iof-av:maturity Released`, and nothing else. Beyond the four v3 modules that is `maintenance` and `certification` (each imports Core) and the thirteen biopharma modules `biopharma/AboutIOFProd.rdf` imports. Every module's own `owl:imports` was read: all point at Core, Supply Chain, Certification or another Released biopharma module, never at a Provisional module, a Dev-only module or a `cache/` file other than BFO, so the dependency closure is the pack itself, and `sources.json` lists modules dependencies first. Provisional and development modules (production planning, product-service-system, the biopharma Statistics, Design of Experiments, deviation, risk, testing, lifecycle and classification-utility modules, and the Core addenda and mappings) stay out until IOF releases them. Every added module opens with the same entity-declaring DOCTYPE, so all are converted. The pack's attribution now says the Open Applications Group copyright is carried by the IOF modules generally (Core carries it too) and credits ChEBI, from which Molecular Entity adapts terms, under CC BY 4.0.

## Consequences

Adding a pack is one entry in the source list and a run of `make ontology-packs`. An update to a pack is a reviewed re-pin, not an edit of a payload. The jar carries about 18 MB of uncompressed RDF, which the build compresses. A mapping or query written against FIBO, DCAT or PROV-O IRIs works against an installed pack. A user who installed an old starter FIBO keeps its concepts, but its recorded version no longer matches the catalogue, so a later install of the same pack id replaces the record. The import preview of a small pack now reports the statements it skipped, which is most of an upstream OWL file.

Revisit when the licenses of an excluded vocabulary are confirmed, or when a third party needs a pack to be split into modules by the publisher.

## Amendment v5: reuse bundled sources while reviewing the current draft

Library browsing reuses checksum-verified native documents and completed samples for the same dependency-expanded module selection. The cache key includes the pack version and each selected module's identity, resource path, format and pinned checksum. Production sampling and review share the document cache. Bundled classpath resources are immutable for the lifetime of the process; a new bundle starts a new cache.

Sample traversal indexes child IRIs by relation target once and preserves the sorted breadth-first selection. It does not rescan every relation for each candidate concept. The chain regression in `OntologyPackSamplerTest` checks the selected concepts and relations together with a relation-read budget.

Documents have a 64 MiB retained serialized-payload budget and samples have a separate 4 MiB budget. Each entry is charged at least 16 KiB to bound the number of small entries as well. Cache misses for the same selection share one computation. Entries retain private serialized bytes and decode a fresh object for each caller, because the generated definition and sample models are mutable. These budgets do not claim to bound peak JVM heap or the transient allocation of a cold parse.

The Library uses `POST /ontologies/{id}/library/{packId}/summary`, which returns `NativeOntologyImportSummary` without a change set. It retains the 5,000-item listing limit and total counts. Existing `/review` and `/preview` response contracts remain available. Summaries and change sets are never cached: every request reads and authorizes the current working draft, then computes its statuses and clash warnings. The install job continues to reconstruct its own plan from verified bundled content.

`OntologyPackModelsTest`, `OntologyPackSamplerTest` and `NativeOntologyLibraryPreviewIT` guard reuse, mutation isolation, eviction, response bounds and current-draft authorization. A cold selection still parses and reconciles the whole pack; a warm summary still reconciles the current draft.

## Amendment v6: packs list their namespaces, and library definitions are named after the pack

**Namespaces.** A manifest carries `namespaces`, the IRI prefixes of the classes and properties the pack declares, so a caller can tell a term of the pack from any other term in an ontology without reading the payload. `generate.py` writes it and `--check` covers it. It reads the declared terms of every module (subjects typed `owl:Class`, `rdfs:Class`, `skos:Concept`, `owl:ObjectProperty`, `owl:DatatypeProperty`, `owl:AnnotationProperty` or `rdf:Property`, by the same scan that counts `conceptCount`), leaves out terms of the RDF, RDFS, OWL and XSD vocabularies themselves, and takes each term's IRI up to its last `/` or `#`. A namespace that another one extends is replaced by it. A chain of single sub-namespaces is walked down to where terms start. A namespace with more than two sub-namespaces is listed whole, so FIBO lists `https://spec.edmcouncil.org/fibo/ontology/` and `https://www.omg.org/spec/Commons/` rather than a hundred folders. A host is listed whole only when a term sits directly under it. A pack lists the namespaces of terms it re-declares from other vocabularies, because installing it stores them. `BundledOntologyPackImportTest` checks both directions on the real payloads: every concept and property the importer reads starts with a listed namespace, and every listed namespace starts a declared class or property.

**Names.** The importer used to name a definition after the local name of its IRI, so the pack's `gs1:Product` took the name `Product` and a person's own `Product` in the same ontology had to be renamed. A library install now names each concept and property it adds `<packId>-<local>` (`gs1-Product`). The IRI and the label stay the publisher's. A term the publisher gives no label keeps no label, so a store that compares a stored definition with the pack's finds it unchanged. Names are cut so that prefix and name together stay within 64 characters. The preview, the review and the install job all use the prefix, and so does the check that a stamped library draft still matches the plan the server computes. Axiom names are unchanged.

An installation made before this amendment keeps its names. Reconcile matches a definition by IRI, and the comparison of a stored definition with the pack's does not look at names, so installing the same pack again finds nothing to change and renames nothing. Only a definition the pack adds for the first time is named with the prefix, which includes terms an upgraded pack adds to an old installation. A person who wants the prefixed names on an old installation removes the pack's definitions and installs again.

**Access.** `OntologyResourceAccess.requireLibraryInstall`, the rule that authorizes a library install (edit on the ontology and create on each kind of definition), is public, so a caller outside the resource applies the same rule.

`NativeOntologyPackSubclassIT` installs a pack and checks that a class of the same ontology can be put under a class the pack installed with a `SUBCLASS_OF` axiom and that a class declared only in another ontology is refused as a parent.

## Amendment v7: every pack's planned counts are pinned; no pack is installed to prove it stores

`NativeOntologyEveryPackInstallIT` is deleted. It installed every pack but FIBO through the install
job on a real database, about 60,000 members at roughly 8 ms each, which took 14 to 21 minutes of
the serial integration-test lane on every database profile. The writes were the cost, and how fast
an install writes does not depend on the pack. What depends on the pack is its content, and that
is now checked without a database, for every pack including FIBO, in `BundledOntologyPackImportTest`:

- **What each pack installs.** Each pack is planned into an empty ontology with the install's name
  prefix, as the library preview does, and its number of concepts, properties and axioms is
  pinned as a literal. A change to a pack payload or to the importer that adds or drops members
  shows up as a changed literal in the pull request that causes it. Content is not pinned: a hash
  of the plan would change with every intended importer improvement without showing a reviewer
  what changed, and the importer's own unit tests check how it reads each field.
- **Each slice passes the change-set preflight.** The plan is cut into the slices the install
  applies (`OntologyPackSlicePlan`, 1,000 members), and each slice passes the preflight on its own,
  with the concepts of earlier slices as the stored ones.
- **Each member passes the repository checks and stores unchanged.** No two members of one table
  share a name or an IRI (the `fqnHash` and `(ontologyId, iriHash)` unique keys); names fit the
  `name` column; no member exceeds the 1 MiB member limit; concepts carry a type and absolute IRIs;
  properties pass `OntologyPropertyRules.firstViolation`; axioms pass the OWL profile guard; no two
  rules state the same thing and no subject holds more rules than the working-model bound; the whole
  plan passes the working-model structure checks; and the storage form
  (`JsonStorageUtils.sanitizeNulCharacters`) leaves every member unchanged.
- **The Library shows a sample of every pack.**

`NativeOntologyPackInstallJobIT` still proves the install job on `sosa-ssn` through the worker
(install, install again, a lost job resumed in 50-member slices, definitions that name each other
across slices), and `NativeOntologyPackSubclassIT` installs `sosa-ssn` to check that a person's class
can be a kind of a class the pack installed. Both take the `NATIVE_ONTOLOGY_IMPORTS` lock instead of
running alone.

No test installs GS1 any more. Two methods of `NativeOntologyPackInstallJobIT` were removed: the
real GS1 install (its one GS1-specific check, the single sub-property link the plan keeps, moved to
the unit test) and a 2,600-member synthetic install,
which `NativeOntologyCapacityPerfIT` already covers with a 2,000-member synthetic install through
the job in every run.

**Not covered any more.** The working model validates each slice against the definitions earlier
slices stored, reading at most 10,000 related definitions from the database. No test now installs a
large real pack in the merge queue, so a pack update whose slices reach past that bound, or a
member a database stores differently from the plan, would first show in a real install. The plan
checks above make both unlikely. No scheduled job installs a large real pack either:
`NativeOntologyCapacityPerfIT` can install the upstream FHIR R5 and FIBO files, but only when run by
hand with `-Dontology.capacity.fhirPath` or `-Dontology.capacity.fiboPath`. If a real install fails
for a reason the plan checks cannot see, add that reason to them.
