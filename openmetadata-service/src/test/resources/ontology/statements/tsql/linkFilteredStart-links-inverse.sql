SELECT COUNT(*) AS links
FROM (
  SELECT DISTINCT t0.[id] AS k0, t1.[id] AS r0
  FROM [shop].[parties] t0
  JOIN [shop].[parties] t1 ON t1.[employer_id] = t0.[id]
  WHERE t0.[id] IS NOT NULL
    AND t0.[kind] = N'organization'
    AND t1.[id] IS NOT NULL
    AND t1.[kind] = N'person'
) k
