# Neo4j
In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Neo4j-Konnektors.

Der Konnektor liest das Graph-Schema einer Neo4j-Datenbank und bildet es auf die Datenbankhierarchie von OpenMetadata ab:
```
Database Service > Database > Schema > Table
```
- **Database**: die Neo4j-Datenbank.
- **Schema**: `nodes` für Node Labels und `relationships` für Relationship Types.
- **Table**: eine pro Node Label bzw. Relationship Type, mit seinen Properties als Spalten.

## Requirements
Der Benutzer braucht `ACCESS` auf die Datenbank und die Berechtigung, die Prozeduren `db.info`, `db.labels`, `db.relationshipTypes`, `db.schema.nodeTypeProperties` und `db.schema.relTypeProperties` auszuführen. Die eingebaute Rolle `reader` reicht aus. Über das hinaus, was die Schema-Prozeduren liefern, werden keine Daten von Nodes oder Relationships gelesen.

## Verbindungsdaten

$$section
### Connection Scheme $(id="scheme")
Das URI-Schema des Neo4j-Treibers. Verwenden Sie `neo4j` für eine geroutete Verbindung zu einem Cluster oder einem einzelnen Server, oder `bolt` für eine direkte Verbindung zu einem Server. Hängen Sie `+s` an, um mit vollständiger Zertifikatsprüfung zu verschlüsseln, oder `+ssc`, um zu verschlüsseln und ein selbstsigniertes Zertifikat zu akzeptieren.

Neo4j Aura verlangt `neo4j+s`.
$$

$$section
### Host and Port $(id="hostPort")
Host und Port des Neo4j-Servers, zum Beispiel `localhost:7687`. Ohne Port wird der Bolt-Standardport `7687` verwendet.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:7687` als Wert.
$$

$$section
### Username $(id="username")
Benutzername für die Verbindung zu Neo4j. Der Benutzer braucht Lesezugriff auf das Graph-Schema der Datenbank.
$$

$$section
### Password $(id="password")
Passwort für die Verbindung zu Neo4j.
$$

$$section
### Database Name $(id="databaseName")
Die Neo4j-Datenbank, aus der die Metadaten extrahiert werden. Bleibt das Feld leer, wird die Home-Datenbank des Benutzers verwendet.
$$

$$section
### Include Relationships $(id="includeRelationships")
Erfasst zusätzlich die Relationship Types als Tabellen im Schema `relationships`, mit ihren Properties als Spalten. Standardmäßig aktiviert.
$$

$$section
### Property Filter Pattern $(id="propertyFilterPattern")
Regulärer Ausdruck, um nur bestimmte Properties von Nodes und Relationships (Spalten) einzuschließen oder auszuschließen. Nützlich, um Properties wegzulassen, die Graph-Algorithmen zurückschreiben, zum Beispiel durch Ausschließen von `louvain.*` oder `communityId`.
$$
