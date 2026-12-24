SELECT t0.`id`, t1.`ledger`, t1.`seq`
FROM `shop`.`accounts` t0
JOIN `shop`.`entries` t1 ON t1.`account_id` = t0.`id`
WHERE t0.`id` = 1
  AND t1.`ledger` IS NOT NULL
  AND t1.`seq` IS NOT NULL
  AND (t1.`ledger` > 'a' OR (t1.`ledger` = 'a' AND t1.`seq` > 25))
ORDER BY t1.`ledger`, t1.`seq`
LIMIT 26
