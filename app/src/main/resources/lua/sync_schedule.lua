-- 조합 하나의 일정을 items에 넣고 cells를 맞춘다(07 문서 3절).
-- KEYS[1] = cells:{<sid>}
-- KEYS[2] = items:{<sid>}:<stayKey>
-- ARGV[1] = stayKey
-- ARGV[2...] = 마감 시각(ms), propertyId 쌍의 나열
-- 이미 items에 있는 숙소는 새 마감이 더 이를 때만 옮긴다(LT). 없는 숙소는 그대로 넣는다.
-- 반환: items의 크기
for i = 2, #ARGV, 2 do
  redis.call('ZADD', KEYS[2], 'LT', ARGV[i], ARGV[i + 1])
end
local first = redis.call('ZRANGE', KEYS[2], 0, 0, 'WITHSCORES')
if #first > 0 then
  redis.call('ZADD', KEYS[1], first[2], ARGV[1])
else
  redis.call('ZREM', KEYS[1], ARGV[1])
end
return redis.call('ZCARD', KEYS[2])
