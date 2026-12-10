-- Postgres rejects UPDATE and DELETE on a table in a publication (AWS DMS, Debezium, RDS blue/green)
-- unless the table has a replica identity, and tables without a primary key have none. App run
-- statuses, tag removals and retention clean-ups then fail. Each such table gets a unique index on
-- NOT NULL columns as its identity, or the full row when it has none. Neither setting adds WAL
-- unless wal_level is logical. Index names differ between install histories, so they are looked up.
DO $$
DECLARE
    tbl RECORD;
    identity_index TEXT;
BEGIN
    FOR tbl IN
        SELECT c.oid, c.relname
        FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = current_schema()
          AND c.relkind = 'r'
          AND c.relreplident = 'd'
          AND pg_has_role(c.relowner, 'USAGE')
          AND NOT EXISTS (
              SELECT 1 FROM pg_constraint k WHERE k.conrelid = c.oid AND k.contype = 'p'
          )
    LOOP
        SELECT ic.relname INTO identity_index
        FROM pg_index i
        JOIN pg_class ic ON ic.oid = i.indexrelid
        WHERE i.indrelid = tbl.oid
          AND i.indisunique
          AND i.indimmediate
          AND i.indisvalid
          AND i.indpred IS NULL
          AND i.indexprs IS NULL
          AND NOT EXISTS (
              SELECT 1 FROM pg_attribute a
              WHERE a.attrelid = tbl.oid
                AND a.attnum = ANY (i.indkey)
                AND NOT a.attnotnull
          )
        ORDER BY i.indnatts, ic.relname
        LIMIT 1;

        IF identity_index IS NULL THEN
            EXECUTE format('ALTER TABLE %I REPLICA IDENTITY FULL', tbl.relname);
        ELSE
            EXECUTE format('ALTER TABLE %I REPLICA IDENTITY USING INDEX %I', tbl.relname, identity_index);
        END IF;
    END LOOP;
END $$;
