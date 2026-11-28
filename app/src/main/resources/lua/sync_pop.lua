-- 조합의 items에서 숙소를 마감이 이른 순으로 꺼내고 cells를 맞춘다(07 문서 4절).
-- 여러 워커가 같은 숙소를 꺼내지 않게 하나의 스크립트로 한다.
-- KEYS[1] = cells:{<sid>}
-- KEYS[2] = items:{<sid>}:<stayKey>
-- ARGV[1] = stayKey
-- ARGV[2] = count
-- 반환: 꺼낸 propertyId 목록
local popped = redis.call('ZPOPMIN', KEYS[2], tonumber(ARGV[2]))
local ids = {}
for i = 1, #popped, 2 do
  ids[#ids + 1] = popped[i]
end
local first = redis.call('ZRANGE', KEYS[2], 0, 0, 'WITHSCORES')
if #first > 0 then
  redis.call('ZADD', KEYS[1], first[2], ARGV[1])
else
  redis.call('ZREM', KEYS[1], ARGV[1])
end
return ids
