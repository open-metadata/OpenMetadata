# Purview

In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Microsoft-Purview-Konnektors.

Der Konnektor migriert kuratierte Metadaten aus Microsoft Purview auf Assets, die in OpenMetadata schon vorhanden sind: Beschreibungen, Eigentümer und Experten, Klassifizierungen, Glossare, Domänen, Datenprodukte, in Purview gezeichnete Lineage, Datenqualitätsregeln und benutzerdefinierte Attribute. Er legt nie Tabellen, Benutzer oder Teams an. Führen Sie deshalb zuerst die nativen Konnektoren für Ihre Quellen aus und stellen Sie die Benutzer per SSO oder SCIM bereit.

## Requirements

- Eine App-Registrierung in Microsoft Entra ID mit einem Client-Geheimnis oder einem Zertifikat.
- Die Rolle **Data Reader** für die Stammsammlung der Purview Data Map.
- Eine Leserolle für Unified Catalog, um Domänen, Datenprodukte, Begriffe aus Unified Catalog, kritische Datenelemente und Datenqualitätsregeln zu migrieren. Schalten Sie **Enable Unified Catalog** aus, wenn das Konto keinen Unified Catalog hat.

## Verbindungsdaten

$$section
### Purview Account Name $(id="accountName")

Der Name des Purview-Kontos, wie in `https://<accountName>.purview.azure.com`.
$$

$$section
### Entra Tenant ID $(id="tenantId")

Der Mandant in Microsoft Entra ID, zu dem die App-Registrierung gehört.
$$

$$section
### Entra Application Client ID $(id="clientId")

Die Anwendungs-ID (Client-ID) der App-Registrierung.
$$

$$section
### Entra Service Principal Credential $(id="authType")

Ein Client-Geheimnis oder ein PEM-Zertifikat mit seinem privaten Schlüssel (mit der Passphrase, wenn der Schlüssel verschlüsselt ist).
$$

$$section
### Authority URI $(id="authorityUri")

Die Authority für die Anmeldung bei Microsoft Entra ID. Standardwert ist `https://login.microsoftonline.com/`. Ändern Sie ihn nur für eine souveräne Cloud.
$$

$$section
### Data Map Endpoint $(id="dataMapEndpoint")

Überschreibt die Adresse der Data Map, standardmäßig `https://<accountName>.purview.azure.com`. Setzen Sie sie, wenn das Konto über einen privaten Endpunkt oder eine souveräne Cloud erreicht wird.
$$

$$section
### Unified Catalog Endpoint $(id="unifiedCatalogEndpoint")

Die Adresse der Unified-Catalog-API. Standardwert ist `https://api.purview-service.microsoft.com`.
$$

$$section
### Enable Classic Catalog $(id="enableClassicCatalog")

Liest die Purview Data Map: klassische Glossare, Kuratierung an Assets und Lineage.
$$

$$section
### Enable Unified Catalog $(id="enableUnifiedCatalog")

Liest den Unified Catalog: Domänen, Datenprodukte, Begriffe, kritische Datenelemente und Datenqualitätsregeln. Schalten Sie die Option aus, wenn das Konto keinen Unified Catalog hat oder die App-Registrierung keine Leserolle für Unified Catalog besitzt.
$$

$$section
### Dry Run $(id="dryRun")

Standardmäßig eingeschaltet. Der Lauf liest Purview, ordnet die Assets zu und meldet, was er schreiben würde, ohne etwas zu schreiben. Schalten Sie die Option aus, um zu migrieren.
$$

$$section
### Overwrite Metadata $(id="overwriteMetadata")

Ersetzt Beschreibungen, Anzeigenamen und Zertifizierungen, die in OpenMetadata schon gesetzt sind. Eigentümer, Tags und andere Listen werden immer zusammengeführt.
$$

$$section
### Include Legacy Descriptions $(id="includeLegacyDescriptions")

Verwendet die `description` eines klassischen Assets, wenn es keine Benutzerbeschreibung hat. Standardmäßig aus, weil Purview-Scans `description` aus der Quelle füllen können. Ohne Wirkung, wenn **Include Descriptions** aus ist.
$$

$$section
### Include Descriptions $(id="includeDescriptions")

Migriert Beschreibungen auf vorhandene Assets und ihre Spalten.
$$

$$section
### Include Owners $(id="includeOwners")

Migriert Eigentümer und Experten aus Purview und ordnet sie vorhandenen Benutzern und Teams zu.
$$

$$section
### Include Tags $(id="includeTags")

Migriert Klassifizierungen und Labels aus Purview als Tags.
$$

$$section
### Include Glossaries $(id="includeGlossaries")

Migriert Glossare und Begriffe aus Purview. Ist die Option aus, werden auch die Begriffszuordnungen an Assets übersprungen.
$$

$$section
### Include Lineage $(id="includeLineage")

Migriert Lineage, die nur in Purview besteht, zwischen vorhandenen Assets. Eine Verbindung, die OpenMetadata schon kennt, behält ihre Details und erhält die Spalten-Lineage aus Purview.
$$

$$section
### Include Custom Properties $(id="includeCustomProperties")

Migriert benutzerdefinierte Attribute aus Purview als benutzerdefinierte Eigenschaften.
$$

$$section
### Classification Name $(id="classificationName")

Die Klassifizierung in OpenMetadata, unter der Klassifizierungen und Labels aus Purview angelegt werden. Standardwert ist `Purview`.
$$

$$section
### Target Services $(id="targetServices")

Die Dienste in OpenMetadata, die die von Purview beschriebenen Assets enthalten. Jedes Purview-Asset wird dem aufgeführten Dienst zugeordnet, dessen Verbindung dieselbe Quelle nennt: ihren Host, das Snowflake-Konto, den Namen der Data Factory oder das Speicherkonto. Bleibt die Liste leer, wird jeder Dienst berücksichtigt. Setzen Sie **Purview Server** in einer Zeile, wenn Purview die Quelle anders benennt, etwa über einen privaten Endpunkt, und bei jedem Dienst für Databricks oder Unity Catalog, dort auf dessen Metastore-ID: Diese Assets passen nur zu einem fest zugewiesenen Dienst. Ein Asset, das zu keinem oder zu mehreren aufgeführten Diensten passt, wird gemeldet und nicht geschrieben.
$$

$$section
### Advanced Asset Mappings $(id="assetMappings")

Regeln mit regulären Ausdrücken für Purview-Asset-Typen, die der Konnektor nicht von selbst zuordnet, oder um zu ersetzen, wie ein eingebauter Typ zugeordnet wird. Eine Regel für einen Typ entscheidet für diesen Typ allein.
$$

$$section
### Identity Limit $(id="identityLimit")

Die Höchstzahl an Benutzern und Teams aus OpenMetadata, die gelesen werden, um Purview-Kontakte zuzuordnen. Standardwert ist 100.000. Gibt es mehr, wird in diesem Lauf kein Kontakt zugeordnet, weil Eigentümer aus einer unvollständigen Liste falsch sein könnten. Alles andere wird trotzdem migriert.
$$

$$section
### Page Size $(id="pageSize")

Wie viele Einträge jede Purview-Anfrage zurückgibt, von 1 bis 1.000. Standardwert ist 100.
$$

$$section
### Request Timeout (Seconds) $(id="requestTimeoutSeconds")

Wie lange auf jede Purview-Anfrage gewartet wird, von 1 bis 300 Sekunden. Standardwert ist 60.
$$

$$section
### Max Retries $(id="maxRetries")

Wie oft eine gedrosselte oder fehlgeschlagene Purview-Anfrage (HTTP 429 oder 5xx) wiederholt wird, von 0 bis 10. Standardwert ist 5. Ein `Retry-After`-Header von Purview wird berücksichtigt.
$$
