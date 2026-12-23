# ClickZetta

Mit diesem Konnektor erfassen Sie die Metadaten von Datenbanken, Schemata, Tabellen,
Ansichten und Spalten aus ClickZetta in OpenMetadata.

## Requirements

Legen Sie in ClickZetta einen Benutzer mit Lesezugriff auf den Arbeitsbereich, den virtuellen Cluster,
die Schemata und die Tabellen an, die OpenMetadata katalogisieren soll. Die Extraktion der Metadaten
wird direkt unterstützt. Für die Extraktion von Verwendung und Abfrage-Lineage brauchen Sie zusätzlich
eine nur lesbare Tabelle oder Ansicht mit dem Abfrageverlauf, die Sie unten konfigurieren. Der Konnektor unterstützt
den Standard-Profiler und die Testsuite von OpenMetadata auf Basis von SQLAlchemy sowie native
Stichproben in ClickZetta nach Zeilenzahl und Prozentsatz über `TABLESAMPLE ROW` oder
`SYSTEM`. Der Datenvergleich nutzt die Metadaten aus `DESCRIBE` in ClickZetta und daraus erzeugte
Vergleichsabfragen. DBT-Artefakte lassen sich über die standardmäßige DBT-Pipeline dieses Dienstes
erfassen; OpenMetadata führt keine DBT-Modelle aus.

## Verbindungsdaten

$$section
### Host and Port $(id="hostPort")

Geben Sie die ClickZetta-Instanz und den Host des Dienstes ein. Geben Sie den Port nur an, wenn Ihre
Bereitstellung nicht den Standardport des Protokolls verwendet.
$$

$$section
### Username $(id="username")

Geben Sie den ClickZetta-Benutzer ein, der Lesezugriff auf die zu erfassenden Metadaten hat.
$$

$$section
### Authentication $(id="authType")

Geben Sie das Passwort des ClickZetta-Benutzers ein. OpenMetadata speichert diesen Wert als
Geheimnis und nimmt ihn nicht in erzeugte Dokumentation oder Screenshots auf.
$$

$$section
### Workspace $(id="databaseName")

Geben Sie den Arbeitsbereich in ClickZetta ein. OpenMetadata bildet den Arbeitsbereich in der
Diensthierarchie als Datenbankebene ab.
$$

$$section
### Virtual Cluster $(id="virtualCluster")

Geben Sie den virtuellen Cluster ein, auf dem der Konnektor seine Metadatenabfragen ausführt.
$$

$$section
### Database Schema $(id="databaseSchema")

Optional können Sie die Erfassung auf ein Schema beschränken. Lassen Sie das Feld leer, damit der
Konnektor alle Schemata findet, die der konfigurierte Benutzer sehen kann.
$$

$$section
### Query History Table $(id="queryHistoryTable")

Optionale Tabelle oder Ansicht für die Workflows für Verwendung und Abfrage-Lineage. Für den
nativen Verlauf von ClickZetta im eigenen Arbeitsbereich geben Sie ein:

`information_schema.job_history`

Verwenden Sie die arbeitsbereichsübergreifende Quelle nur, wenn die Identität der Erfassung ausdrücklich
Zugriff auf das gemeinsame Systemschema von ClickZetta hat:

`sys.information_schema.job_history`

Der Konnektor ordnet die nativen Spalten des Jobverlaufs von ClickZetta zu und beschränkt die Quelle
automatisch auf den konfigurierten Arbeitsbereich und das Schema. Eine eigene Tabelle oder
Ansicht muss diese Standardspalten bereitstellen:

`query_text`, `query_type`, `user_name`, `database_name`, `schema_name`,
`start_time`, `end_time`, `duration`, `aborted` und `cost`.

Wenn Sie im Workflow `filterCondition` setzen, verwenden Sie nur mit `AND` verbundene Prädikate mit `=`,
`!=`, `<>`, `LIKE` oder `NOT LIKE` auf `database_name`,
`schema_name`, `query_type` oder `user_name`, mit Zeichenkettenwerten in einfachen Anführungszeichen.
Zum Beispiel: `schema_name = 'seller_center' AND user_name != 'system'`.
Beliebiges SQL, Funktionen, Unterabfragen, Kommentare und Prädikate mit `OR` werden
abgelehnt, damit über die Konfiguration des Workflows kein SQL eingeschleust werden kann.

Lassen Sie das Feld leer, wenn Sie nur Metadaten erfassen. Für eine erste Prüfung
geben Sie der Identität der Erfassung Lesezugriff auf das native Verlaufsobjekt und setzen ein
kleines Ergebnislimit für das Abfrageprotokoll. Der Konnektor wendet ein Zeitfenster und ein
Ergebnislimit an; Workflows, die Daten lesen, bleiben davon getrennt und brauchen eine eigene,
begrenzte Konfiguration.
$$

$$section
### Protocol $(id="protocol")

Wählen Sie `https` für normale Bereitstellungen. Verwenden Sie `http` nur, wenn der Endpunkt von
ClickZetta in einer vertrauenswürdigen Umgebung bewusst ohne TLS erreichbar ist.
Die fest vorgegebene Treiberversion nutzt die Vertrauenseinstellungen des Treibers und des Systems; ein eigenes CA-Zertifikat,
ein Client-Zertifikat und Einstellungen zur TLS-Prüfung sind nicht verfügbar, weil die
fest vorgegebene Treiberversion sie nicht unterstützt.

Profiling, Tests, eigenes SQL und Datenvergleich können Tabellendaten lesen. Steuern Sie die Last in ClickZetta
über die Stichprobeneinstellungen des Profilers in OpenMetadata, Workflow-Filter und ausdrücklich
begrenzte Konfigurationen für Tests oder Datenvergleiche.
$$
