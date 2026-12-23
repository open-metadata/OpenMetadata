SELECT COUNT(*) AS links
FROM (
  SELECT DISTINCT t0.[id] AS k0, t0.[employer_id] AS r0
  FROM [shop].[parties] t0
  WHERE t0.[id] IS NOT NULL
    AND t0.[kind] = N'person'
    AND t0.[employer_id] IS NOT NULL
) k
