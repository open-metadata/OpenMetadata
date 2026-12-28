# Odoo

In this section, we provide guides and references to use the Odoo connector.

## Requirements

OpenMetadata reads the Odoo model registry through Odoo's [external XML-RPC API](https://www.odoo.com/documentation/17.0/developer/reference/external_api.html). Every Odoo model (`res.partner`, `sale.order`, ...) is ingested as a table and every field as a column.

The Odoo user needs:

- **API access**: the user must be able to log in to the external API. Odoo Online (SaaS) and some plans restrict it, so check that your plan includes it.
- **Technical settings**: read access to the models and fields registry (`ir.model` and `ir.model.fields`). In Odoo, enable developer mode and grant the user the **Technical Features** group, or an equivalent.

Only models the user can see are ingested.

## Connection Details

$$section
### Host Port $(id="hostPort")

URL of the Odoo server, including the scheme, for example `https://mycompany.odoo.com` or `http://localhost:8069`.
$$

$$section
### Odoo Database $(id="odooDatabase")

Name of the Odoo database to connect to. A single Odoo server can host several databases and the external API authenticates against one of them. You can find it on the database selector of the login page, or in the `db_name` setting of the Odoo configuration.

This is also the name of the database in OpenMetadata.
$$

$$section
### Username $(id="username")

Login of the Odoo user used to read metadata, usually an email address.
$$

$$section
### Password or API Key $(id="password")

Password or API key of the Odoo user. An API key is recommended and is required when the user has two-factor authentication enabled. You can create one in Odoo under **Preferences > Account Security > New API Key**.
$$

$$section
### Verify SSL $(id="verifySSL")

Client SSL verification. Use `validate` together with the SSL configuration below when your Odoo server uses a certificate signed by an internal certificate authority, and `ignore` only for testing.
$$

$$section
### SSL Configuration $(id="sslConfig")

Certificate authority certificate used to validate the Odoo server when **Verify SSL** is set to `validate`.
$$

$$section
### Table Filter Pattern $(id="tableFilterPattern")

Regex to include or exclude Odoo models. A model is a table, named by its technical name, for example `res.partner`. To skip every technical model, exclude `^ir\..*`.
$$
