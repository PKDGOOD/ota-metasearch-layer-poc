-- 07 문서 8절. 공급사 통계의 n, c, t를 한 번에 올려 일부만 오른 상태가 남지 않게 한다.
-- KEYS[1] = rate-sum:{<sid>}
-- ARGV[1] = changed (0|1), ARGV[2] = intervalMs
-- 반환: n
redis.call('HINCRBY', KEYS[1], 'c', ARGV[1])
redis.call('HINCRBY', KEYS[1], 't', ARGV[2])
return redis.call('HINCRBY', KEYS[1], 'n', 1)
