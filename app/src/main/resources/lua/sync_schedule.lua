-- 조합 하나의 일정을 items에 넣고 cells를 맞춘다(07 문서 3절, 10절).
-- KEYS[1] = cells:{<sid>}
-- KEYS[2] = items:{<sid>}:<stayKey>
-- ARGV[1] = stayKey
-- ARGV[2] = protectUntilMs   이 시각 이하의 기존 마감은 앞당기지 않는다. "+inf"면 어떤 마감도 앞당기지 않는다
-- ARGV[3] = allowLater       "1"이면 기존보다 늦은 새 마감으로 덮는다. "0"이면 덮지 않는다
-- ARGV[4...] = 마감(ms 또는 "+inf"), propertyId 쌍의 나열
-- 기존이 없으면 넣는다. 새 마감이 더 늦으면 allowLater일 때만 덮고, 더 이르면 기존이 protectUntilMs보다 멀 때만 덮는다.
-- 되돌리기는 ("+inf", "0")으로 불러 이미 있는 마감을 건드리지 않는다. 재시도 마감을 일정 계산이 앞당기지 않게 하려는 것이다.
-- 반환: items의 크기
local function toNumber(text)
  if text == '+inf' or text == 'inf' then
    return math.huge
  end
  return tonumber(text)
end

local protectUntil = toNumber(ARGV[2])
local allowLater = ARGV[3] == '1'
for i = 4, #ARGV, 2 do
  local deadline = ARGV[i]
  local id = ARGV[i + 1]
  local existing = redis.call('ZSCORE', KEYS[2], id)
  if not existing then
    redis.call('ZADD', KEYS[2], deadline, id)
  else
    local old = toNumber(existing)
    local new = toNumber(deadline)
    if new > old then
      if allowLater then
        redis.call('ZADD', KEYS[2], deadline, id)
      end
    elseif new < old and old > protectUntil then
      redis.call('ZADD', KEYS[2], deadline, id)
    end
  end
end
local first = redis.call('ZRANGE', KEYS[2], 0, 0, 'WITHSCORES')
if #first > 0 then
  redis.call('ZADD', KEYS[1], first[2], ARGV[1])
else
  redis.call('ZREM', KEYS[1], ARGV[1])
end
return redis.call('ZCARD', KEYS[2])
