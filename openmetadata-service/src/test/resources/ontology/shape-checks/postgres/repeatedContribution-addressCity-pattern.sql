SELECT COUNT(*) AS violations
FROM (
  SELECT DISTINCT t0.id AS k0
  FROM shop.customers t0
  JOIN shop.customer_addresses t1 ON t1.customer_id = t0.id
  WHERE t0.id IS NOT NULL
    AND NOT (CAST(t1.city AS text) COLLATE "C" ~ E'^[A-Z][a-z0-9]+[^\\n\\r](:|\\.|''|\\\\)*[^ ]{2,}$')
) c
