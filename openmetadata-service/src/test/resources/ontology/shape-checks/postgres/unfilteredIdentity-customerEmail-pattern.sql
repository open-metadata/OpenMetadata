SELECT COUNT(*) AS violations
FROM (
  SELECT DISTINCT t0.id AS k0
  FROM shop.customers t0
  WHERE t0.id IS NOT NULL
    AND NOT (CAST(t0.email AS text) COLLATE "C" ~ E'^[A-Z][a-z0-9]+[^\\n\\r](:|\\.|''|\\\\)*[^ ]{2,}$')
) c
