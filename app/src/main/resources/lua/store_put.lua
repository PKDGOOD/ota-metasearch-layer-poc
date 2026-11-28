-- 05 문서 5절. 요금 유형 단위로 버전 비교 후 통째로 갈아 끼운다.
-- KEYS[1] = obs:{<pid>}:<sid>:<stayKey>
-- ARGV[1] = rateType, ARGV[2] = state, ARGV[3] = version, ARGV[4] = requestedAtMs, ARGV[5] = ttlSeconds
-- ARGV[6..] = 옵션마다 넷씩: optionId, roomTypeId, totalMinor, currency
-- 반환: 1(반영함) | 0(버전이 같거나 낮아 건너뜀)
local key = KEYS[1]
local rateType = ARGV[1]
local state = ARGV[2]
local version = ARGV[3]
local stateField = 's:' .. rateType

-- 음수가 아닌 정수 문자열의 a >= b. 자릿수, 그다음 사전순으로 비교해 2^53을 넘는 Long도 정확하다.
local function atLeast(a, b)
  if #a ~= #b then
    return #a > #b
  end
  return a >= b
end

local current = redis.call('HGET', key, stateField)
if current then
  local currentVersion = string.match(current, '^[^|]*|([^|]*)|')
  if atLeast(currentVersion, version) then
    return 0
  end
end

local prefix = 'o:' .. rateType .. ':'
for _, field in ipairs(redis.call('HKEYS', key)) do
  if string.sub(field, 1, #prefix) == prefix then
    redis.call('HDEL', key, field)
  end
end

redis.call('HSET', key, stateField, state .. '|' .. version .. '|' .. ARGV[4])
for i = 6, #ARGV, 4 do
  redis.call('HSET', key, prefix .. ARGV[i],
    ARGV[i + 1] .. '|' .. ARGV[i + 2] .. '|' .. ARGV[i + 3] .. '|' .. version)
end

redis.call('EXPIRE', key, ARGV[5])
return 1
