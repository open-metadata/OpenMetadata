# The German UI calls a data asset "Daten-Asset" and an asset "Asset"

- **Status:** Accepted
- **Revisions:** v1 2026-11-24 (initial) · v2 2026-11-26 (ingestion is "Erfassung") · v3 2026-11-26 (domain is "Domäne") · v4 2026-11-27 (service is "Dienst") · v5 2026-11-28 (owner is "Eigentümer") · v6 2026-11-28 (tier, classification, test case, data product and connector) · v7 2026-11-28 (lineage is "Lineage", tag is "Tag") · v8 2026-11-30 (governance is "Governance") · v9 2026-11-30 (an @mention is "erwähnen") · v10 2026-11-30 (alert, topic, edge, conversation, health, insight and application) · v11 2026-12-01 (clear, assignee, stage and words that keep their product meaning) · v12 2026-12-02 (formal address, capitalization in `-lowercase` keys, quotation marks, final punctuation) · v13 2026-12-03 (ontology release, capture, binding and roll back) · v14 2026-12-04 (AI, memory, bulk edit, impersonation and words that stay English) · v15 2026-12-04 (a release of OpenMetadata is a "Version") · v16 2026-12-10 (soft delete is "vorläufig löschen", permanent delete is "endgültig löschen") · v17 2026-12-15 (ingestion components keep "Ingestion-", sample data is "Beispieldaten", "Authority" stays English)
- **Deciders:** Sascha Halm (proposal), the reviewers of the linked PR
- **Guard:** reviewer
- **Related:** open-metadata/OpenMetadata#38630, open-metadata/OpenMetadata#37334, open-metadata/OpenMetadata#37335, open-metadata/OpenMetadata#38843, open-metadata/OpenMetadata#38869, open-metadata/OpenMetadata#38934, open-metadata/OpenMetadata#39199, open-metadata/OpenMetadata#39207, open-metadata/OpenMetadata#39210, open-metadata/OpenMetadata#39281, open-metadata/OpenMetadata#39301, open-metadata/OpenMetadata#39383, open-metadata/OpenMetadata#39484, open-metadata/OpenMetadata#39551, open-metadata/OpenMetadata#39633, open-metadata/OpenMetadata#39815, open-metadata/OpenMetadata#39866, open-metadata/OpenMetadata#40310, open-metadata/OpenMetadata#40639

## Context
`de-de.json` rendered the English "data asset" with seven different words: "Daten-Asset",
"Datenasset", "Datenvermögenswert", "Datenobjekt", "Datenressource", "Datenbestand" and
"Datenanlage". The plain "asset" was
mostly "Asset", but 15 keys said "Vermögenswert", which in German is a balance-sheet term
(a financial asset), not a catalog entry.

## Decision
- English "data asset" is "Daten-Asset" (plural "Daten-Assets"), neuter: "das Daten-Asset".
  Compounds hyphenate through: "Daten-Asset-Regel", "Daten-Asset-Seiten".
- English "asset" on its own is "Asset" (plural "Assets"), neuter.
- "Datenbestand" stays reserved for "data estate" (`label.browse-estate`,
  `message.your-data-estate`).
- "Vermögenswert", "Datenobjekt", "Datenressource" and "Datenanlage" are not used for either term.

## Consequences
- A new or changed `de-de` string with "data asset" or "asset" uses these words; a reviewer
  rejects the other variants.
- Other core terms (Ingestion, Domain, Service, Owner, …) are proposed in the linked
  glossary issue and are added to this record as amendments when their PRs land.
- Revisit only if the English product term changes.

## Amendment — 2026-11-26: ingestion is "Erfassung"

Second term from the glossary in #38630, tracked in #38843. `de-de.json` mixed "Ingestion", "Aufnahme",
"Datenaufnahme", "Datenübernahme" and "Verwendungsaufnahme" for the English "ingestion", next to
"Erfassung", which the navigation label `label.ingestion` already used.

- English "ingestion" is "Erfassung", feminine: "die Erfassung". New compounds follow the forms
  already in the file: closed for established words ("Erfassungspipeline", "Erfassungsworkflow",
  "Nutzungserfassung"), hyphenated with a product or English term ("dbt-Erfassung",
  "Erfassungs-Scheduler"). Existing forms such as "Metadaten-Erfassung" stay unchanged.
- The verb "ingest" in the service page sub-headers is rendered with the noun as well:
  "Erfassung von Metadaten aus …".
- Exception: `message.field-ca-certs-description` keeps "Ingestion-Container", because it names the
  technical component (the ingestion container), not the activity.

## Amendment — 2026-11-26: domain is "Domäne"

Third term from the glossary in #38630, tracked in #38869. Most `de-de` strings already said
"Domäne", but the label keys behind the navigation and the domain pages said "Bereich", and others
said "Domain", "Datenbereich", "Datendomain" or "Geschäftsbereich". "Bereich" also renders "range"
and "scope" elsewhere in the file, so it is ambiguous.

- English "domain" (the catalog entity) is "Domäne", feminine: "die Domäne", plural "Domänen".
  Compounds are closed: "Domänentyp", "Domänenebene", "Datendomäne". "Sub domain" is "Subdomäne".
- Not affected: "domain" in other senses keeps its own word — the domain of an ontology property
  (`label.property-domain`), an internet domain (`message.marketplace-verify-msg`, "Domain") and a
  subject area in general prose (glossary help texts, "business domain" → "Geschäftsbereich").

## Amendment — 2026-11-27: service is "Dienst"

Fourth term from the glossary in #38630, tracked in #38934. Most `de-de` strings already said
"Dienst", but the service creation form, the lineage table columns and the service insights widgets
said "Service" ("Servicename", "Servicetyp", "Quellservices").

- English "service" (the connected source system) is "Dienst", masculine: "der Dienst", plural
  "Dienste". Compounds are closed for German words ("Dienstname", "Diensttyp", "Dienstkonto",
  "Dienstverbindung", "Dienstkonnektoren") and hyphenated with a product or English term
  ("Pipeline-Dienst", "Dienstkonto-E-Mail"). Exception: a label in a series keeps the form of its
  siblings, so the lineage level label stays "Dienst-Ebene" next to "Datenbank-Ebene" and
  "Datei-Ebene".
- "Service account" is "Dienstkonto", as in the German Google Cloud documentation.
- Outside the service page sub-headers (see the ingestion amendment), the verb "ingest" is
  "erfassen": "erfassen Sie Metadaten", "Was sollen wir erfassen?". `de-de` has no "ingestieren".
- Not affected: fixed terms and component names keep their own words — "Terms of Service"
  ("Nutzungsbedingungen"), "Service Level Agreement" (SLA), the "Pipeline Service Client" /
  "Platform Service Client" component and the SPARQL `SERVICE` keyword.

## Amendment — 2026-11-28: owner is "Eigentümer"

Fifth term from the glossary in #38630, tracked in #39199. `de-de` mixed "Eigentümer" and
"Besitzer" for the English "owner" — the navigation label `label.owner` said "Besitzer", while
`label.assign-an-owner` said "Eigentümer zuweisen" — and rendered "ownership" as "Eigentum",
"Eigentümerschaft" or "Besitz". In German, "Besitz" (possession) and "Eigentum" (property) are
different legal concepts, and *Dateneigentümer* is the established role name in German data
governance.

- English "owner" is "Eigentümer", masculine, the same in singular and plural ("die Eigentümer",
  dative plural "Eigentümern"). With a simple German word the compound is closed, as for "Dienst"
  ("Eigentümerabdeckung"). It is hyphenated after a word that is itself a compound, for readability
  ("Testfall-Eigentümer"), and with an English word or abbreviation ("Pipeline-Eigentümer",
  "Eigentümer-KPI").
- English "ownership" is "Eigentümerschaft" (the role relation), not "Eigentum" (the thing owned).
- The verb "own" is rendered through the role, not with "besitzen": "Assets, deren Eigentümer Sie
  sind", "Im Eigentum von" (owned by), "Ist Eigentümer von" (owns). The "Owned" pill of the
  "Yours and followed" widget is "Eigene", next to the existing "Eigene Assets".
- Not affected: "Kontoinhaber" for the owner of a GitHub account (`message.git-sink-signing-key-hint`)
  and "Verantwortung übernehmen" for "take ownership" in general prose
  (`message.create-new-domain-guide`).

## Amendment — 2026-11-28: tier, classification, test case, data product and connector

Remaining terms from the glossary in #38630, tracked in #39207, plus "connector", which the
glossary did not list. Each was already translated one way in most keys; the rest used the English
word, a second German word or was still English.

- "tier" is "Stufe" ("Stufe 1", "Automatische Stufe"); "Ebene" stays reserved for "level".
- "classification" is "Klassifizierung", not "Klassifikation".
- "test case" is "Testfall", not "TestCase" or "test case".
- "data product" is "Datenprodukt", not "Datenerzeugnis". Not affected: the standard name
  "Open Data Product Standard (ODPS)".
- "connector" is "Konnektor", not "Verbinder" or "Connector". Compounds follow the v4 rule:
  "Erfassungskonnektoren", "Dienstkonnektoren".

## Amendment — 2026-11-28: lineage is "Lineage", tag is "Tag"

Last two terms from the glossary in #38630, tracked in #39210. Both keep the English word,
because German has no precise everyday word for them (see the guiding principle in #38630).

- "lineage" is "Lineage", feminine ("die Lineage"), not "Abstammung", "Herkunft" or
  "Datenherkunft". Compounds are hyphenated: "Lineage-Konfiguration", "Lineage-Knoten",
  "Entitäts-Lineage". A lineage edge is a "Lineage-Verbindung". Upstream and downstream lineage are
  "vorgelagerte" and "nachgelagerte Lineage".
- "upstream"/"downstream" is "vorgelagert"/"nachgelagert" ("Vorgelagerte Tiefe", "Nachgelagertes
  Asset hinzufügen"), not "stromaufwärts"/"stromabwärts" or "Upstream". Not in #38630, added here.
- "tag" is "Tag", neuter ("das Tag", plural "Tags"), not "Etikett" or "Schlagwort". The verb
  "tag" (assign tags) is "mit Tags versehen". Not affected: "tag" in the sense of an @mention.
- Not affected: "Herkunft" for "provenance".

## Amendment — 2026-11-30: governance is "Governance"

Follow-up to #38630, tracked in #39281. "Governance" was not in the glossary, but the navigation
rendered it as "Regierungsführung" (political governance of a state) and "Verwalten".

- "governance" is "Governance", feminine ("die Governance"), not "Regierungsführung" or
  "Datenmanagement". "data governance" is "Data Governance". Compounds are hyphenated:
  "Governance-Richtlinie", "Governance-Einstellungen", "Data-Governance-Workflows".
- The navigation label "Govern" (`label.govern`) is also "Governance", not "Verwalten". "Verwalten"
  stays reserved for "manage".

## Amendment — 2026-11-30: an @mention is "erwähnen"

Follow-up to #38630, tracked in #39301. The v7 amendment kept "tag" in the sense of an @mention
out of the tag rule; this amendment settles it.

- "mention" and "tag" in the sense of an @mention are "erwähnen" ("Erwähnungen", "hat Sie erwähnt"),
  not "markieren" or "kennzeichnen". "Markieren" stays reserved for "mark" and "check".
- The trigger characters stay as they are, without a word after them: "mit @", "mit #". "#" links a
  data asset and is "verweisen auf", not "erwähnen".

## Amendment — 2026-11-30: alert, topic, edge, conversation, health, insight and application

Second round of terms after #38630, tracked in #39383. Each was rendered with two to four German
words, some with a different meaning.

- "alert" is "Alarm", masculine ("der Alarm", plural "Alarme"), not "Warnung", "Benachrichtigung"
  or "Alert". Compounds are closed: "Alarmtyp", "Alarmdetails", "Benachrichtigungsalarm"; with an
  English word hyphenated: "Observability-Alarm". "Warnung" stays reserved for "warning",
  "Benachrichtigung" for "notification".
- "topic" in the messaging sense (Kafka, Pulsar, Kinesis) is "Topic", neuter ("das Topic"), not
  "Thema". "Thema" stays for a subject ("Themen zum Nachholen", "nach Thema gruppieren").
- "edge" is "Verbindung", as in "Lineage-Verbindung" (v7), not "Kante".
- "conversation" is "Unterhaltung", not "Konversation" or "Gespräch".
- "health" is "Zustand" ("Datenzustand", "Clusterzustand"), not "Gesundheit". "Datenqualität"
  stays reserved for "data quality". Not affected: "Systemprüfung" for "Health Check" and "Status"
  where a value already says so.
- "Data Insight(s)" is the name of a feature and stays English; compounds are hyphenated
  ("Data-Insight-Bericht"). Otherwise "insight" is "Erkenntnis", not "Einblick" or "Datenüberblick".
- "application" is "Anwendung", not "Applikation". "app" stays "App".


## Amendment — 2026-12-01: clear, assignee, stage and words that keep their product meaning

Follow-up to #38630, tracked in #39484. Several base labels were translated with the everyday
meaning of the English word instead of its meaning in the product.

- "clear" (a search field, a filter, a selection, a date range) is "zurücksetzen" ("Alle
  zurücksetzen", "Domäne zurücksetzen"), not "löschen". "Löschen" stays reserved for "delete" and
  "entfernen" for "remove"; clearing finished jobs or formatting removes them ("entfernen").
- "assignee" is "Zuständig" as a field name, plural "Zuständige"; in a sentence "zuständige Person".
  Not "Zuweiser" (the person who assigns) or "Beauftragte".
- "stage" (lifecycle, workflow, search ranking) is "Phase". "Stufe" stays reserved for "tier" (v6).
  Snowflake's "stage" is a product name and stays "Stage".
- These stay English, as German software uses them: "Port", "Boost" ("Begriffs-Boost"),
  "Messaging" ("Messaging-Dienst"), "Drive" ("Drive-Dienst"), "Thread", "Tab", "Limit",
  "Details" (not "Einzelheiten"), "Standard" (not "Norm") and "Operation" (not "Betrieb").
  "ML model" is "ML-Modell", not "KI-Modell".
- "layer" is "Schicht" ("Lineage-Schicht", "Knoten pro Schicht", "Datenschicht", "API-Schicht"),
  so that it stays distinct from "level", which is "Ebene" (v6). In the lineage map, "Dienst" is a
  layer and "Dienst-Ebene" a level. The Shift and Return keys are "Umschalt" and "Eingabe", not
  "Schicht" and "Zurück".
- SKOS "broader" and "narrower" are "Oberbegriff" and "Unterbegriff", the terms of German thesaurus
  practice (DIN 1463).

## Amendment — 2026-12-02: address, capitalization, quotation marks and final punctuation

Follow-up to #38630, tracked in #39551. These rules are about style, not terms; each one was
applied inconsistently in `de-de.json`.

- The UI addresses the user formally: "Sie", "Ihr", imperatives such as "Wählen Sie …". Not "du",
  "dein" or the informal imperative ("Wähle …", "Sieh dir … an"). Exception: example text that the
  user writes to the AI assistant (`message.persona-context-prompt-placeholder`) keeps "du", as
  German prompts usually do.
- `*-lowercase` keys exist because English inserts them mid-sentence. German capitalizes nouns
  everywhere, so a noun in such a key starts with a capital letter ("Tabelle", "Domäne",
  "Erinnerung"). Only words that German writes in lower case stay lower case: verbs, adjectives,
  participles, prepositions and conjunctions ("entfernen", "dauerhaft", "gelöscht", "von").
  A verb that the code inserts into "Fehler beim {{operation}} …" is used as a noun and is
  capitalized ("Erstellen", "Bereitstellen").
- Quotations in running text use German quotation marks: „…“, also around placeholders
  („{{name}}“). Code, field names and values the user types keep ASCII quotes ('tag:TagName',
  "entries", 'PnYnMnDTnHnMnS'). A quoted button or field name uses the label exactly as the UI
  shows it.
- Final punctuation follows what the text is, not the English source. Descriptions (subtitles,
  help texts, field descriptions, hints) end with a period, also without a verb, so that a family
  of subtitles looks the same. Toasts, error and validation messages end with a period when they
  are full sentences. Titles and headings, timeline entries ("{{user}} hat diese Aufgabe
  genehmigt"), counters and status lines ("{{count}} Prüfungen bestanden"), options and buttons
  take none. Placeholders in input fields, texts the UI continues ("Aufgabe für …") and values
  that end in a space are left as they are.
- Not decided here: "..." versus "…". `de-de` follows `en-us`, which mixes both.

## Amendment — 2026-12-03: ontology release, capture, binding and roll back

Follow-up to #38630, tracked in #39633. The ontology screens used "Version" and "Release" for the
same thing, "erfassen" for capturing a release, and "verknüpfen" for both linking and binding.

- An ontology "release" is "das Release", plural "Releases" ("Release aktivieren", "Release-Verlauf",
  "Ontologie-Release"). "Version" stays for "version" (a version number, "Versionsverlauf", "die
  Version {{version}}"). A release of OpenMetadata itself is not covered here: "in einer kommenden
  Version" and "Versionshinweise" stay.
- "capture a release" is "ein Release erstellen", "captured" is "erstellt". "Erfassen" stays reserved
  for "ingest" (v2).
- "bind" and "binding" (a property bound to a column, an asset bound to a concept) are "binden" and
  "Bindung" ("An Spalte binden", "Spaltenbindung", "gebundene Assets"). "Verknüpfen" stays reserved for
  "link" (a table linked to a concept, "Verknüpfung aufheben" for "unlink").
- "roll back to" a version is "zurückkehren zu" ("Zu {{version}} zurückkehren?"). "Zurücksetzen" stays
  for "clear" (v11). Exception: the status `label.rolled-back` stays "Zurückgesetzt", because
  "Zurückgekehrt" does not work as a status.
- Highlighted is "hervorgehoben", not "markiert" ("Markieren" stays reserved for "mark" and "check",
  v9). Validation is "Validierung" where "Prüfung" already means a review in the same flow.
- Where the role of a key in the UI cannot be seen (most ontology keys have no call site in this
  repository), final punctuation follows `en-us` and the sibling keys. The v12 rule applies wherever
  the role is visible.

## Amendment — 2026-12-04: AI, memory, bulk edit, impersonation and words that stay English

Follow-up to #38630, tracked in #39815. The remaining English values in `de-de.json` use terms that
the file already translates one way in most places; this records that way.

- "AI" is "KI" ("KI-Seitenleiste", "KI-Einstellungen", "KI-Aktivität"), as in 57 of 59 translated
  values. Product names keep their English form: "Collate AI", "Ask Collate".
- "memory" has two words. A single stored memory, a fact the AI keeps, is "eine Erinnerung"
  ("Neue Erinnerung", "Erinnerungen genehmigen", "Erinnerungskonflikt", "Erinnerungsextraktion",
  because single memories are extracted). The capability or component as a whole is "Gedächtnis"
  ("Gedächtnisagent"). Not "Speicher", which reads as storage.
- "bulk edit" is "Massenbearbeitung", a bulk import is a "Massenimport".
- "impersonation" (a bot acting on behalf of a user) is "Identitätswechsel", not "imitieren".
- The data marketplace is the "Daten-Marktplatz" (also in the main navigation), not "Marketplace".
  A recognizer (PII detection) is an "Erkennungsregel" ("Feedback zur Erkennungsregel").
- "Steward" stays as the name of the data governance role. "Gate" (a blocking step in the
  connection test) stays.
- These stay English, as the file already has them: "Job" ("Hintergrund-Jobs", "CSV-Jobs",
  "Import-Job"), "Prompt" ("System-Prompt") and "Dark Mode". "Origin" stays as the name of the
  HTTP header ("Allowed Origins", "Origin-Header-URI").
- A compound with the product name or an English word takes a hyphen: "{{brandName}}-Logo",
  "{{brandName}}-URL", "MCP-Server", "CSV-Datei".

## Amendment — 2026-12-04: a release of OpenMetadata is a "Version"

Follow-up to #38630, tracked in #39866. v13 made "Release" the word for an ontology release and left a
release of OpenMetadata itself open; `de-de.json` used "Version" and "Release" for it.

- A release of OpenMetadata is a "Version" ("in einer kommenden Version", "in der nächsten Version",
  "neue Versionen"). Release notes stay "Versionshinweise". "Release" stays for an ontology release (v13).
- "What's New" is "Neuigkeiten", also with a version number ("Neuigkeiten in ({{version}})").

## Amendment — 2026-12-10: soft delete is "vorläufig löschen", permanent delete is "endgültig löschen"

Follow-up to #38630, tracked in #40310. `de-de.json` used five wordings for soft delete
("Soft-Löschung", "soft-gelöscht", "Soft-Löschen", "sanftes Löschen", "vorläufiges Löschen") and two
for permanent delete ("dauerhaft", "endgültig").

- Soft delete is "vorläufig löschen" ("Vorläufig löschen", "vorläufig gelöscht", "das vorläufige
  Löschen"), not "Soft-Löschung", "sanft" or "weich". The option title in the delete dialog is a verb,
  like its neighbour "Endgültig löschen".
- Permanent (hard) delete is "endgültig löschen" ("Endgültig löschen", "endgültig gelöscht", "das
  endgültige Löschen"), not "dauerhaft". This also covers "forever" and German confirmations that
  already stress that a delete cannot be undone.
- The two words form a pair: `label.soft-lowercase` and `label.permanently-lowercase` fill the same
  `{{deleteType}}` slot ("… werden ebenfalls {{deleteType}} gelöscht").
- "endgültig" keeps its meaning "terminal" for test results ("endgültige Testergebnisse"); that is
  not a delete.
- "discovery" in the deactivation messages is "Entdeckung" ("Entdeckungs-, Lese- oder
  Schreibvorgänge"), as the file uses "entdecken" for "discover" elsewhere.

## Amendment — 2026-12-15: ingestion components keep "Ingestion-", sample data is "Beispieldaten", "Authority" stays English

Follow-up to #38630, tracked in #40639. Some values still rendered "ingest" with other verbs
("aufgenommen", "einlesen", "übernommen", "einfügen"), two service page sub-headers said
"Erfassen Sie …" although v2 asks for the noun, and sample data had two words.

- The v2 exception is not limited to `message.field-ca-certs-description`: names of components of the
  ingestion framework keep "Ingestion-" as a prefix ("Ingestion-Container", "Ingestion-Runner"). The
  activity stays "Erfassung", the verb "erfassen".
- Sample data is "Beispieldaten", as in most values, not "Musterdaten".
- "Authority" (the identity provider authority in the SSO configuration, `label.authority`) stays
  English; it is not a government authority, so not "Behörde".
