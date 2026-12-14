# Couchbase
In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Couchbase-Konnektors. Die vollständige Dokumentation zu Couchbase finden Sie <a href="https://docs.open-metadata.org/connectors/database/couchbase" target="_blank">hier</a>.
## Requirements
Um Metadaten zu extrahieren, braucht der Benutzer der Verbindung alle nötigen Zugriffsberechtigungen.

Weitere Informationen zum Couchbase-Konnektor finden Sie <a href="https://docs.open-metadata.org/connectors/database/couchbase" target="_blank">hier</a>.

## Verbindungsdaten

$$section
### Username $(id="username")
Benutzername für die Verbindung zu Couchbase..
$$

$$section
### Password $(id="password")
Passwort für die Verbindung zu Couchbase.
$$

$$section
### Hostport $(id="hostport")

Dieser Parameter gibt den Hostnamen bzw. Endpunkt an, über den sich Ihr Client mit der Couchbase-Instanz verbindet.
$$

$$section

### Bucket Name $(id="bucket")
In OpenMetadata ist die Hierarchie eines Datenbankdienstes so aufgebaut:
```
Database Service > Bucket > Schema > Table
```
Wenn Sie bei Couchbase keinen Bucket-Namen angeben, werden standardmäßig alle verfügbaren Buckets erfasst.
$$

