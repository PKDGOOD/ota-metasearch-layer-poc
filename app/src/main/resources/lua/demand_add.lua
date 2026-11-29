-- 수요 신호를 감쇠해 더한다(07 문서 7절).
-- KEYS[1] = demand:{<stayKey>}
-- ARGV[1] = nowMs
-- ARGV[2] = halfLifeMs
-- ARGV[3] = ttlSeconds
-- ARGV[4...] = 필드, 가중치 쌍의 나열
-- 값은 "<값>|<기준 시각 ms>". 새 값 = 기존 값 * 2^(-(now - 기준 시각) / halfLife) + 가중치.
-- now가 기준 시각보다 이르면(인스턴스 간 시계 차이) 감쇠 없이 더하고 기준 시각은 그대로 둔다.
-- 반환: 쓴 필드 수
local now = tonumber(ARGV[1])
local half = tonumber(ARGV[2])
local written = 0
for i = 4, #ARGV, 2 do
  local field = ARGV[i]
  local weight = tonumber(ARGV[i + 1])
  local value = weight
  local base = now
  local current = redis.call('HGET', KEYS[1], field)
  if current then
    local bar = string.find(current, '|', 1, true)
    local old = tonumber(string.sub(current, 1, bar - 1))
    local at = tonumber(string.sub(current, bar + 1))
    if now >= at then
      value = old * 2 ^ (-(now - at) / half) + weight
    else
      value = old + weight
      base = at
    end
  end
  redis.call('HSET', KEYS[1], field, string.format('%.17g', value) .. '|' .. string.format('%d', base))
  written = written + 1
end
redis.call('EXPIRE', KEYS[1], tonumber(ARGV[3]))
return written
