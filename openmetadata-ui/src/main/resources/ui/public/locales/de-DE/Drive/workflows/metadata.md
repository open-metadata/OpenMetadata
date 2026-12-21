# Metadaten

Konfiguration der Metadaten-Pipeline für Drive-Dienste.

## Konfiguration

$$section
### Filtermuster: Verzeichnisse $(id="directoryFilterPattern")

Mit Verzeichnis-Filtermustern legen Sie fest, ob bestimmte Verzeichnisse in die Metadatenerfassung einbezogen werden.

**Einschließen**: Verzeichnisse gezielt einschließen, indem Sie im Feld `Include` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Verzeichnisse ein, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Verzeichnisse werden ausgeschlossen.

Um zum Beispiel nur die Verzeichnisse einzuschließen, deren Name mit dem Wort `project` beginnt, tragen Sie im Feld „Include“ das Regex-Muster `^project.*` ein.

**Ausschließen**: Verzeichnisse gezielt ausschließen, indem Sie im Feld `Exclude` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Verzeichnisse aus, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Verzeichnisse werden eingeschlossen.

Um zum Beispiel alle Verzeichnisse auszuschließen, deren Name das Wort `archive` enthält, tragen Sie im Feld „Exclude“ das Regex-Muster `.*archive.*` ein.

Weitere Beispiele für Filtermuster finden Sie in [diesem](https://docs.open-metadata.org/connectors/ingestion/workflows/metadata/filter-patterns) Dokument.
$$

$$section
### Filtermuster: Dateien $(id="fileFilterPattern")

Mit Datei-Filtermustern legen Sie anhand von Namen oder Dateiendungen fest, welche Dateien in die Metadatenextraktion einbezogen werden.

**Einschließen**: Geben Sie reguläre Ausdrücke an, um bestimmte Dateitypen einzuschließen. Zum Beispiel:
- `.*\.xlsx?$` – Excel-Dateien einschließen
- `.*\.csv$` – CSV-Dateien einschließen
- `.*\.pdf$` – PDF-Dokumente einschließen
- `.*\.docx?$` – Word-Dokumente einschließen
**Ausschließen**: Geben Sie reguläre Ausdrücke an, um bestimmte Dateitypen auszuschließen. Zum Beispiel:
- `~\$.*` – Temporäre Dateien ausschließen
- `\.tmp$` – Dateien mit der Endung .tmp ausschließen
- `^\..*` – Versteckte Dateien ausschließen
$$

$$section
### Filtermuster: Tabellenkalkulationen $(id="spreadsheetFilterPattern")

Mit Tabellenkalkulations-Filtermustern legen Sie fest, welche Tabellenkalkulationsdateien (etwa Google Sheets oder Excel-Dateien) in die Metadatenextraktion einbezogen werden.

**Einschließen**: Geben Sie reguläre Ausdrücke an, um bestimmte Tabellenkalkulationen anhand ihres Namens einzuschließen.

**Ausschließen**: Geben Sie reguläre Ausdrücke an, um bestimmte Tabellenkalkulationen auszuschließen.

Das ist besonders nützlich, wenn Sie nur bestimmte Tabellenkalkulationen als Datenquellen verarbeiten und andere ignorieren möchten.
$$

$$section
### Filtermuster: Arbeitsblätter $(id="worksheetFilterPattern")

Mit Arbeitsblatt-Filtermustern legen Sie fest, welche Arbeitsblätter innerhalb von Tabellenkalkulationen in die Metadatenextraktion einbezogen werden.

**Einschließen**: Geben Sie reguläre Ausdrücke an, um bestimmte Arbeitsblätter anhand ihres Namens einzuschließen. Zum Beispiel:
- `^data_.*` – Arbeitsblätter einschließen, deren Name mit „data_“ beginnt
- `.*_final$` – Arbeitsblätter einschließen, deren Name auf „_final“ endet

**Ausschließen**: Geben Sie reguläre Ausdrücke an, um bestimmte Arbeitsblätter auszuschließen. Zum Beispiel:
- `^temp_.*` – Temporäre Arbeitsblätter ausschließen
- `.*_draft$` – Arbeitsblattentwürfe ausschließen
$$

$$section
### Include Directories $(id="includeDirectories")

Optionale Einstellung, um das Abrufen von Metadaten für Verzeichnisse ein- oder auszuschalten.

Wenn aktiviert (Standard: true), extrahiert der Konnektor Metadaten zu Verzeichnissen, darunter:
- Verzeichnisstruktur und -hierarchie
- Verzeichnisberechtigungen und Eigentümerschaft
- Verzeichnismetadaten wie Erstellungs- und Änderungsdatum
Deaktivieren Sie die Option, wenn Sie nur Metadaten auf Dateiebene ohne Verzeichnisinformationen extrahieren möchten.
$$

$$section
### Include Files $(id="includeFiles")

Optionale Einstellung, um das Abrufen von Metadaten für Dateien ein- oder auszuschalten.

Wenn aktiviert (Standard: true), extrahiert der Konnektor Metadaten zu allen Dateitypen, darunter:
- Dokumente (PDF, Word usw.)
- Bilder
- Videos
- Andere Dateitypen
Deaktivieren Sie die Option, wenn Sie nur Metadaten zu Verzeichnissen oder Tabellenkalkulationen extrahieren möchten.
$$

$$section
### Include Spreadsheets $(id="includeSpreadsheets")

Optionale Einstellung, um das Abrufen von Metadaten für Tabellenkalkulationen ein- oder auszuschalten.

Wenn aktiviert (Standard: true), verarbeitet der Konnektor Tabellenkalkulationsdateien (Google Sheets, Excel) als strukturierte Datenquellen und extrahiert:
- die Struktur der Tabellenkalkulation
- die Namen der Arbeitsblätter und ihre Beziehungen
- grundlegende Schemainformationen
Deaktivieren Sie die Option, wenn Sie Tabellenkalkulationen nicht als Datenquellen verarbeiten möchten.
$$

$$section
### Include Worksheets $(id="includeWorksheets")

Optionale Einstellung, um das Abrufen von Metadaten für einzelne Arbeitsblätter innerhalb von Tabellenkalkulationen ein- oder auszuschalten.

Wenn aktiviert (Standard: true), extrahiert der Konnektor für jedes Arbeitsblatt detaillierte Metadaten, darunter:
- Spaltenüberschriften und Datentypen
- Zeilenanzahl
- arbeitsblattspezifische Metadaten
Deaktivieren Sie die Option, wenn Sie nur Metadaten auf Ebene der Tabellenkalkulation ohne Details zu den Arbeitsblättern erfassen möchten.
$$

$$section
### Include Tags $(id="includeTags")

Optionale Einstellung, um die Erfassung von Tags ein- oder auszuschalten.

Wenn aktiviert (Standard: true), extrahiert der Konnektor Tags aus dem Drive-System der Quelle und weist sie den erfassten Entitäten in OpenMetadata zu.
$$

$$section
### Include Owners $(id="includeOwners")

Mit dem Schalter „Include Owners“ legen Sie fest, ob bei der Metadatenerfassung der erfassten Entität Eigentümer zugewiesen werden, wenn die E-Mail-Adresse des Eigentümers zu einem im OpenMetadata-Server gespeicherten Benutzer passt.

Hat die erfasste Entität bereits einen Eigentümer, wird dieser nicht überschrieben.

Standard: false
$$

$$section
### Mark Deleted Directories $(id="markDeletedDirectories")

Optionale Einstellung, um Verzeichnisse in OpenMetadata vorläufig zu löschen, wenn die Verzeichnisse in der Quelle gelöscht werden.

Wenn aktiviert (Standard: true) und ein Verzeichnis in der Quelle gelöscht wird:
- wird das Verzeichnis in OpenMetadata als gelöscht markiert
- werden alle zugehörigen Entitäten (Dateien, Tabellenkalkulationen, Arbeitsblätter, Lineage) ebenfalls gelöscht

Deaktivieren Sie die Option, um die Verzeichnismetadaten in OpenMetadata zu behalten, auch wenn das Verzeichnis in der Quelle gelöscht wurde.
$$

$$section
### Mark Deleted Files $(id="markDeletedFiles")

Optionale Einstellung, um Dateien in OpenMetadata vorläufig zu löschen, wenn die Dateien in der Quelle gelöscht werden.

Wenn aktiviert (Standard: true) und eine Datei in der Quelle gelöscht wird:
- wird die Datei in OpenMetadata als gelöscht markiert
- werden alle zugehörigen Entitäten (Lineage, Beziehungen) ebenfalls gelöscht

Deaktivieren Sie die Option, um die Dateimetadaten in OpenMetadata zu behalten, auch wenn die Datei in der Quelle gelöscht wurde.
$$

$$section
### Mark Deleted Spreadsheets $(id="markDeletedSpreadsheets")

Optionale Einstellung, um Tabellenkalkulationen in OpenMetadata vorläufig zu löschen, wenn die Tabellenkalkulationen in der Quelle gelöscht werden.

Wenn aktiviert (Standard: true) und eine Tabellenkalkulation in der Quelle gelöscht wird:
- wird die Tabellenkalkulation in OpenMetadata als gelöscht markiert
- werden alle zugehörigen Arbeitsblätter und die Lineage ebenfalls gelöscht

Deaktivieren Sie die Option, um die Metadaten der Tabellenkalkulation in OpenMetadata zu behalten, auch wenn sie in der Quelle gelöscht wurde.
$$

$$section
### Mark Deleted Worksheets $(id="markDeletedWorksheets")

Optionale Einstellung, um Arbeitsblätter in OpenMetadata vorläufig zu löschen, wenn die Arbeitsblätter in der Quelle gelöscht werden.

Wenn aktiviert (Standard: true) und ein Arbeitsblatt in der Quelle gelöscht wird:
- wird das Arbeitsblatt in OpenMetadata als gelöscht markiert
- wird die gesamte zugehörige Lineage ebenfalls gelöscht

Deaktivieren Sie die Option, um die Arbeitsblattmetadaten in OpenMetadata zu behalten, auch wenn das Arbeitsblatt in der Quelle gelöscht wurde.
$$

$$section
### Use FQN For Filtering $(id="useFqnForFiltering")

Wenn aktiviert, werden die Regex-Muster auf den vollqualifizierten Namen (FQN) statt nur auf den reinen Namen angewendet.

Zum Beispiel:
- FQN: `service_name.directory_name.file_name`
- Reiner Name: `file_name`

Das ist nützlich, wenn Sie nach dem vollständigen Pfad oder der Hierarchie filtern möchten statt nur nach dem Namen des Elements.

Standard: false
$$

$$section
### Override Metadata $(id="overrideMetadata")

Mit dem Schalter „Override Metadata“ legen Sie fest, ob die vorhandenen Metadaten im OpenMetadata-Server durch die aus der Quelle abgerufenen Metadaten überschrieben werden.

Ist der Schalter `enabled`, überschreiben und ersetzen die aus der Quelle abgerufenen Metadaten die vorhandenen Metadaten in OpenMetadata.

Ist der Schalter `disabled`, überschreiben die aus der Quelle abgerufenen Metadaten die vorhandenen Metadaten im OpenMetadata-Server nicht. In diesem Fall werden nur die Felder aktualisiert, die in OpenMetadata noch keinen Wert haben.

Das gilt für Felder wie Beschreibung, Tags, Eigentümer und Anzeigename.

Standard: false
$$

$$section
### Number of Threads $(id="threads")

Anzahl der Threads, mit denen die Drive-Erfassung parallelisiert wird.

Mehr Threads können die Erfassung bei großen Drive-Strukturen beschleunigen, erhöhen aber auch den Ressourcenverbrauch und die Last auf die Ratenlimits der API.

Empfohlene Werte:
- 1 Thread: sichere Voreinstellung für kleine bis mittelgroße Drives
- 2–4 Threads: mittelgroße bis große Drives mit guter Netzwerkbandbreite
- 5+ Threads: sehr große Drives mit API-Limits für Unternehmen
Standard: 1
$$