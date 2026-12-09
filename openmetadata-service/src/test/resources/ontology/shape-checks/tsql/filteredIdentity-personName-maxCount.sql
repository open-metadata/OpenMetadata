SELECT COUNT(*) AS violations
FROM (
  SELECT k.k0
  FROM (
    SELECT DISTINCT t0.[id] AS k0, t0.[name] AS v0
    FROM [shop].[parties] t0
    WHERE t0.[id] IS NOT NULL
      AND t0.[kind] = N'person'
      AND t0.[name] IS NOT NULL
  ) k
  GROUP BY k.k0
  HAVING COUNT(*) > 1
) c
