SELECT COUNT(*) AS violations
FROM (
  SELECT DISTINCT t0.id AS k0
  FROM shop.parties t0
  WHERE t0.id IS NOT NULL
    AND t0.kind = 'person'
    AND NOT (CAST(t0.name AS text) COLLATE "C" ~ E'^[A-Z][a-z0-9]+[^\\n\\r](:|\\.|''|\\\\)*[^ ]{2,}$')
) c
