-- 조합 하나의 일정을 items에 넣고 cells를 맞춘다(07 문서 3절).
-- KEYS[1] = cells:{<sid>}
-- KEYS[2] = items:{<sid>}:<stayKey>
-- ARGV[1] = stayKey
-- ARGV[2...] = 마감 시각(ms), propertyId 쌍의 나열
-- 이미 items에 있는 숙소는 건드리지 않는다(NX). 되돌리기로 넣은 재시도 마감을 앞당겨 덮지 않게 하려는 것이다.
-- 반환: items의 크기
for i = 2, #ARGV, 2 do
  redis.call('ZADD', KEYS[2], 'NX', ARGV[i], ARGV[i + 1])
end
local first = redis.call('ZRANGE', KEYS[2], 0, 0, 'WITHSCORES')
if #first > 0 then
  redis.call('ZADD', KEYS[1], first[2], ARGV[1])
else
  redis.call('ZREM', KEYS[1], ARGV[1])
end
return redis.call('ZCARD', KEYS[2])
