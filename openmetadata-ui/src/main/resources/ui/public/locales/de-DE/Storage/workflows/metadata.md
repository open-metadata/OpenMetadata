# Metadaten

Konfiguration der Metadaten-Pipeline für Speicherdienste.

## Konfiguration

$$section

### Filtermuster: Container $(id="containerFilterPattern")

Mit Container-Filtermustern legen Sie fest, ob Container in die Metadatenerfassung einbezogen werden.

**Einschließen**: Container gezielt einschließen, indem Sie im Feld `Include` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Container ein, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Container werden ausgeschlossen.

Um zum Beispiel nur die Container einzuschließen, deren Name mit dem Wort `demo` beginnt, tragen Sie im Feld „Include“ das Regex-Muster `^demo.*` ein.

**Ausschließen**: Container gezielt ausschließen, indem Sie im Feld `Exclude` eine Liste regulärer Ausdrücke angeben. OpenMetadata schließt alle Container aus, deren Name zu mindestens einem der angegebenen regulären Ausdrücke passt. Alle anderen Container werden eingeschlossen.

Um zum Beispiel alle Container auszuschließen, deren Name das Wort `demo` enthält, tragen Sie im Feld „Exclude“ das Regex-Muster `.*demo.*` ein.

Weitere Beispiele für Filtermuster finden Sie in <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/metadata/filter-patterns/database#database-filter-pattern" target="_blank">diesem</a> Dokument.
$$

$$section
### Enable Debug Logs $(id="enableDebugLog")

Mit dem Schalter `Enable Debug Log` setzen Sie die Protokollierungsstufe des Prozesses auf Debug. Diese Protokolle finden Sie im Reiter „Agenten“ des Dienstes, dort können Sie gefundenen Fehlern genauer nachgehen.
$$

$$section
### Default Manifest $(id="defaultManifest")

Manifest mit der niedrigsten Priorität, das nur als Rückfall dient, wenn weder die globale `storageMetadataConfigSource` noch eine bucketeigene `openmetadata.json` Einträge für einen Bucket liefert. Nützlich, wenn ein Administrator aus der Pipeline-Konfiguration ein erstes Manifest vorgeben möchte, die Bucket-Eigentümer später aber selbst ein eigenes Manifest hochladen sollen.

**Rangfolge** (von der höchsten zur niedrigsten):

1. Die globale `storageMetadataConfigSource` (falls konfiguriert).
2. Die eigene Manifestdatei `openmetadata.json` des Buckets.
3. `defaultManifest` aus dieser Pipeline-Konfiguration.

Die Abgleichregeln sind dieselben wie bei einer `openmetadata.json` auf Bucket-Ebene, das Schema unterscheidet sich aber je nach Ablageort. In `defaultManifest` **muss jeder Eintrag `containerName` enthalten**, weil dieser Rückfall auf Pipeline-Ebene mehrere Buckets betreffen kann. Eine `openmetadata.json` auf Bucket-Ebene gehört bereits zu genau einem Bucket, deshalb ist `containerName` dort nicht nötig. Jeder Eintrag akzeptiert entweder einen festen `dataPath` oder ein Muster im Glob-Stil: `*` für ein einzelnes Pfadsegment, `**` für beliebige Tiefe und `?` für ein einzelnes Zeichen.

**Beispiel für `defaultManifest`** (beachten Sie das erforderliche `containerName`):

```json
{
  "entries": [
    {
      "containerName": "analytics-prod",
      "dataPath": "data/*/events/*.parquet",
      "structureFormat": "parquet",
      "autoPartitionDetection": true
    },
    {
      "containerName": "analytics-prod",
      "dataPath": "logs/**/*.json",
      "structureFormat": "json"
    },
    {
      "containerName": "analytics-prod",
      "dataPath": "exports/**/*.json.gz",
      "structureFormat": "json",
      "partitionFolderPattern": "(19|20)\\d{2}"
    }
  ]
}
```

Glob-Einträge fassen die gefundenen Dateien je Ordner zu einem Container zusammen und beginnen eine neue Partition bei Ordnern im Hive-Stil (`year=2024`) und bei Datumsordnern (`20240115`, `2024-01-15`). Für andere Strukturen setzen Sie `partitionFolderPattern` auf einen regulären Ausdruck: Ein Ordner unterhalb der obersten Ebene, dessen ganzer Name dazu passt, beginnt dann ebenfalls eine Partition. Mit `(19|20)\d{2}` (in JSON als `\\d` maskiert) werden Dateien unter `exports/sales/2026/01/15/file.json.gz` zu einem Container `exports/sales` statt zu einem Container pro Tag. Halten Sie das Muster eng: Ein zu weites Muster wie `\d+` fasst auch Ordner mit numerischen IDs zusammen.
$$

$$section
### Override Metadata $(id="overrideMetadata")

Mit dem Schalter `Override Metadata` legen Sie fest, ob die vorhandenen Metadaten im OpenMetadata-Server durch die aus der Quelle abgerufenen Metadaten überschrieben werden.

Ist der Schalter `enabled`, überschreiben und ersetzen die aus der Quelle abgerufenen Metadaten die vorhandenen Metadaten in OpenMetadata.

Ist der Schalter `disabled`, überschreiben die aus der Quelle abgerufenen Metadaten die vorhandenen Metadaten im OpenMetadata-Server nicht. In diesem Fall werden nur die Felder aktualisiert, die in OpenMetadata noch keinen Wert haben.

Das gilt für Felder wie Beschreibung, Tags, Eigentümer und Anzeigename

$$

$$section
### Max Schema Inference Depth $(id="maxSchemaInferenceDepth")

Maximale Verschachtelungstiefe der Unterelemente von Spalten, die die Erfassung aus JSON-Stichprobenwerten in der Beispieldatei eines Containers ableitet. Die direkten Unterelemente einer Spalte haben die Tiefe 1.

Tiefere Unterelemente werden nicht erfasst. Eine Spalte an der Grenze behält ihren Datentyp (`JSON` oder `ARRAY` von `STRUCT`), aber keine Unterelemente. Mit `0` werden überhaupt keine abgeleiteten Unterelemente behalten. Lassen Sie das Feld leer, wenn es keine Grenze geben soll.

Gilt für JSON-Dateien und für CSV- oder TSV-Zellen mit JSON-Objekten, auch für Dateien in ZIP- und TAR-Archiven. Deklarierte Schemata (JSON-Schema-Dateien, Avro, Parquet, Iceberg- oder Delta-Metadaten) werden nie begrenzt.

Entfernt die Grenze Unterelemente, meldet der Lauf pro Beispieldatei oder Archiv eine Warnung, die die betroffenen Spalten nennt.
$$

$$section
### Max Children Per Column $(id="maxChildrenPerColumn")

Höchstzahl direkter Unterelemente, die für eine aus JSON-Stichprobenwerten abgeleitete Spalte behalten werden, auf jeder Verschachtelungsebene.

Hat eine Spalte mehr Unterelemente, werden diejenigen behalten, deren Namen in Codepunkt-Reihenfolge zuerst kommen, und zwar in ihrer ursprünglichen Reihenfolge. Die Auswahl hängt weder von der Reihenfolge der Stichprobendatensätze ab noch davon, welche Datei gelesen wurde, solange die Dateien dieselben Schlüssel haben. Wiederholte Läufe behalten also dieselben Unterelemente und erzeugen keine neuen Container-Versionen. Mit `0` werden überhaupt keine abgeleiteten Unterelemente behalten. Lassen Sie das Feld leer, wenn es keine Grenze geben soll.

Zusammen mit `Max Schema Inference Depth` begrenzt es jeden abgeleiteten Baum auf so viele Unterelemente pro Spalte und so viele Ebenen. Es gilt für dieselben Dateien und meldet seine Warnungen auf dieselbe Weise.
$$

$$section
### Anzahl der Wiederholungen $(id="retries")

Wie oft der Workflow wiederholt wird, wenn er mit einem Fehler endet.
$$

$$section
### Fehler beim Ausführen anzeigen $(id="raiseOnError")

Den Workflow als fehlgeschlagen markieren oder das Auslösen von Ausnahmen vermeiden.
$$