# Impala
In diesem Abschnitt finden Sie Anleitungen und Referenzen zur Verwendung des Impala-Konnektors. Die vollständige Dokumentation zu Impala finden Sie <a href="https://docs.open-metadata.org/connectors/database/impala" target="_blank">hier</a>.

## Requirements
Um Metadaten zu extrahieren, muss der Benutzer der Verbindung in der Datenbank bzw. dem Schema, aus dem die Metadaten extrahiert werden sollen, die Operationen `SELECT`, `SHOW` und `DESCRIBE` ausführen dürfen.

### Profiler & Data Quality
Für den Profiler-Workflow und für Datenqualitätstests braucht der Benutzer die Berechtigung `SELECT` für die Tabellen und Schemata, auf denen Profiler oder Tests laufen. Mehr zur Einrichtung des Profiler-Workflows finden Sie <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/profiler/profiler-workflow" target="_blank">hier</a>, zu Datenqualitätstests <a href="https://docs.open-metadata.org/how-to-guides/data-quality-observability/quality" target="_blank">hier</a>.

Weitere Informationen zum Impala-Konnektor finden Sie in der <a href="https://docs.open-metadata.org/connectors/database/impala" target="_blank">Dokumentation</a>.

## Verbindungsdaten

$$section
### Scheme $(id="scheme")
Optionen für das SQLAlchemy-Treiberschema. Wenn Sie bei dieser Einstellung unsicher sind, können Sie den Standardwert verwenden. OpenMetadata unterstützt `Impala`.
$$

$$section
### Username $(id="username")
Benutzername für die Verbindung zu Impala. Der Benutzer sollte die im Abschnitt oben beschriebenen Berechtigungen haben.
$$


$$section
### Password $(id="password")
Passwort für die Verbindung zu Impala.
$$

$$section
### Host Port $(id="hostPort")

Dieser Parameter gibt Host und Port der Impala-Instanz an, als Zeichenfolge im Format `hostname:port`. Sie können hostPort zum Beispiel auf `myimpalahost:21050` setzen.

Wenn die OpenMetadata-Erfassung in Docker läuft und Ihre Dienste auf `localhost` gehostet werden, verwenden Sie `host.docker.internal:21050` als Wert.
$$

$$section
### Auth Mechanism$(id="authMechanism")
Dieser Parameter legt die Authentifizierungsmethode für die Verbindung zum Impala-Server fest. Mögliche Werte sind `NOSASL`, `PLAIN`, `GSSAPI`, `LDAP`, `JWT`. Für die Kerberos-Authentifizierung setzen Sie auth auf `GSSAPI`. 
$$

$$section
### Kerberos Service Name $(id="kerberosServiceName")
Dieser Parameter gibt den Kerberos-Dienstnamen für die Authentifizierung an. Geben Sie ihn nur bei Kerberos-Authentifizierung an.
$$

$$section
### Database Schema $(id="databaseSchema")
Schema der Datenquelle. Dieser Parameter ist optional, falls Sie das Lesen der Metadaten auf ein einziges Schema beschränken möchten. Bleibt er leer, versucht die OpenMetadata-Erfassung, alle Schemata zu durchsuchen.
$$

$$section
### Database Name $(id="databaseName")
In OpenMetadata ist die Hierarchie eines Datenbankdienstes so aufgebaut:
```
Database Service > Database > Schema > Table
```
Bei Impala gibt es keine Datenbank in diesem Sinne. Wenn Ihre Daten in einer Datenbank mit einem anderen Namen als `default` erscheinen sollen, können Sie den Namen in diesem Feld angeben.
$$

$$section
### Auth Options $(id="authOptions")
Authentifizierungsoptionen, die an den Impala-Konnektor übergeben werden. Die Optionen basieren auf SQLAlchemy.
$$

$$section
### Use SSL $(id="useSSL")
Aktiviert SSL für den Konnektor.
$$

$$section
### Connection Options $(id="connectionOptions")
Zusätzliche Verbindungsoptionen zum Aufbau der URL, die beim Verbindungsaufbau an den Dienst übergeben werden. Der Parameter connectionOptions hängt von der verwendeten Verbindungsmethode ab.
$$

$$section
### Connection Arguments $(id="connectionArguments")

Zusätzliche Verbindungsargumente, etwa Sicherheits- oder Protokolleinstellungen, die beim Verbindungsaufbau an den Dienst übergeben werden. Wenn Sie zum Beispiel SSL-Verschlüsselung verwenden, setzen Sie die Parameter auf {'use_ssl': 'true', 'ssl_cert': '/path/to/ca/cert'}.
Stellen Sie sicher, dass der Server auf das Zertifikat zugreifen kann. Wenn Sie OpenMetadata mit Docker oder Kubernetes betreiben, aktualisieren Sie das CA-Zertifikat im OpenMetadata-Server.
$$
