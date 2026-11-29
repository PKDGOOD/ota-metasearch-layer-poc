-- 05 문서 5절. 요금 유형 단위로 버전 비교 후 통째로 갈아 끼운다.
-- KEYS[1] = obs:{<pid>}:<sid>:<stayKey>
-- ARGV[1] = rateType, ARGV[2] = state, ARGV[3] = version, ARGV[4] = requestedAtMs, ARGV[5] = ttlSeconds
-- ARGV[6..] = 옵션마다 넷씩: optionId, roomTypeId, totalMinor, currency
-- 반환: 1(반영함) | 0(버전이 같거나 낮아 값을 바꾸지 않음. 같은 버전이면 확인 시각만 늦춘다)
local key = KEYS[1]
local rateType = ARGV[1]
local state = ARGV[2]
local version = ARGV[3]
local stateField = 's:' .. rateType

-- 음수가 아닌 정수 문자열의 a >= b. 자릿수, 그다음 사전순으로 비교해 2^53을 넘는 Long도 정확하다.
local function unsignedAtLeast(a, b)
  if #a ~= #b then
    return #a > #b
  end
  return a >= b
end

-- 부호 있는 정수 문자열의 a >= b. 음수는 절댓값 비교를 뒤집는다.
local function atLeast(a, b)
  local negA = string.sub(a, 1, 1) == '-'
  local negB = string.sub(b, 1, 1) == '-'
  if negA ~= negB then
    return not negA
  end
  if negA then
    return unsignedAtLeast(string.sub(b, 2), string.sub(a, 2))
  end
  return unsignedAtLeast(a, b)
end

local current = redis.call('HGET', key, stateField)
if current then
  local currentVersion = string.match(current, '^[^|]*|([^|]*)|')
  if currentVersion == version then
    -- 같은 버전: 값은 그대로 두고 확인 시각만 늦출 때만 갱신한다(05 문서 5절, 2단계)
    local currentRequestedAt = string.match(current, '^[^|]*|[^|]*|(.*)$')
    if not atLeast(currentRequestedAt, ARGV[4]) then
      redis.call('HSET', key, stateField, string.match(current, '^([^|]*)|') .. '|' .. version .. '|' .. ARGV[4])
      redis.call('EXPIRE', key, ARGV[5])
    end
    return 0
  end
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

for i = 6, #ARGV, 4 do
  redis.call('HSET', key, prefix .. ARGV[i],
    ARGV[i + 1] .. '|' .. ARGV[i + 2] .. '|' .. ARGV[i + 3] .. '|' .. version)
end
-- 상태 버전은 옵션을 모두 쓴 뒤 마지막에 쓴다. 중간에 실패하면 버전이 남지 않아 재시도가 다시 반영한다.
redis.call('HSET', key, stateField, state .. '|' .. version .. '|' .. ARGV[4])

redis.call('EXPIRE', key, ARGV[5])
return 1
