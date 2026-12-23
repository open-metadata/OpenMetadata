SELECT t0.`ledger`, t0.`seq`, t1.`id`, t1.`name`
FROM `shop`.`entries` t0
JOIN `shop`.`accounts` t1 ON t1.`id` = t0.`account_id`
WHERE t0.`ledger` = 'b'
  AND t0.`seq` = 7
  AND t1.`id` IS NOT NULL
  AND t1.`id` > 0
ORDER BY t1.`id`
LIMIT 26
