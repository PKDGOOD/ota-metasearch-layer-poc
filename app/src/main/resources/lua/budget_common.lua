-- 04 문서 1절, 2절. budget_acquire.lua와 budget_report.lua가 앞에 붙여 쓰는 공통 함수.
-- 스크립트 하나로 합쳐 실행하므로(BudgetScripts) 이 파일만 따로 실행하지 않는다.
local FIELDS = {
  'c:CHECKOUT', 'c:DETAIL', 'c:LIST_WAIT', 'c:BACKGROUND', 'pool',
  'updatedAtMs', 'effectivePermits', 'decreasedAtMs', 'cleanSinceMs', 'blockedUntilMs',
}
local EPS = 1e-9

local function floorEps(x) return math.floor(x + EPS) end
local function ceilEps(x) return math.ceil(x - EPS) end

local function readNowMs()
  local t = redis.call('TIME')
  return tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
end

-- 실효 한도 P에서 burst와 ratePerSec (04 문서 1절)
local function shape(P, cfg)
  local perSec = cfg.perMs / 1000
  local burst, rate
  if cfg.aligned then
    burst = math.max(1, math.min(floorEps(P / perSec), ceilEps(P / 4)))
    rate = (P - burst) / perSec
  else
    burst = math.max(1, math.min(floorEps(P / perSec), P))
    rate = P / perSec
  end
  return burst, rate
end

-- 등급별 칸의 크기 (04 문서 1절)
local function capsOf(burst, cfg)
  local room = burst - 1
  local capC = math.min(cfg.checkoutFloor, room)
  local capD = 0
  if cfg.detailShare > 0 then
    capD = math.min(math.max(cfg.rateTypes, cfg.detailShare * burst), room - capC)
  end
  local capL = 0
  if cfg.listWaitShare > 0 then
    capL = math.min(math.max(cfg.rateTypes, cfg.listWaitShare * burst), room - capC - capD)
  end
  return { C = capC, D = capD, L = capL, B = burst - capC - capD - capL }
end

-- 해시를 읽는다. 없거나 1단계 형식이면 가득 찬 버킷으로 새로 만든다 (04 문서 2절).
local function loadState(key, cfg, now)
  local v = redis.call('HMGET', key, unpack(FIELDS))
  local s = {}
  if not v[7] then
    local burst = shape(cfg.permits, cfg)
    local caps = capsOf(burst, cfg)
    s.C = caps.C
    s.D = 0
    s.L = 0
    s.B = 0
    s.pool = burst - caps.C
    s.updatedAtMs = now
    s.eff = cfg.permits
    s.decreasedAtMs = 0
    s.cleanSinceMs = now
    s.blockedUntilMs = 0
  else
    s.C = tonumber(v[1]) or 0
    s.D = tonumber(v[2]) or 0
    s.L = tonumber(v[3]) or 0
    s.B = tonumber(v[4]) or 0
    s.pool = tonumber(v[5]) or 0
    s.updatedAtMs = tonumber(v[6]) or now
    s.eff = math.min(tonumber(v[7]), cfg.permits)
    s.decreasedAtMs = tonumber(v[8]) or 0
    s.cleanSinceMs = tonumber(v[9]) or now
    s.blockedUntilMs = tonumber(v[10]) or 0
  end
  return s
end

-- 실효 한도의 바닥 (04 문서 3.3절)
local function minPermitsOf(cfg)
  return math.max(cfg.aligned and 2 or 1, ceilEps(cfg.permits * cfg.minRatio))
end

-- 마지막 초과 보고(와 차단) 뒤 흐른 시간만큼 계단식으로 실효 한도를 올린다 (04 문서 3.3절)
local function recover(s, now, cfg)
  if s.eff < cfg.permits and now >= s.cleanSinceMs then
    local n = math.floor((now - s.cleanSinceMs) / cfg.recoverIntervalMs)
    if n > 0 then
      local step = math.max(1, ceilEps(cfg.permits * cfg.recoverStepRatio))
      s.eff = math.min(cfg.permits, s.eff + n * step)
      s.cleanSinceMs = s.cleanSinceMs + n * cfg.recoverIntervalMs
    end
  end
end

-- 칸마다 크기를 넘으면 줄이고 넘친 양은 공용 칸으로 보낸다.
-- 공용 칸은 burst에서 등급 칸 넷의 현재 합을 뺀 만큼까지만 두고 나머지는 버린다.
local function normalize(s, burst, caps)
  local over = 0
  for _, k in ipairs({ 'C', 'D', 'L', 'B' }) do
    if s[k] > caps[k] then
      over = over + (s[k] - caps[k])
      s[k] = caps[k]
    end
  end
  s.pool = math.max(0, math.min(s.pool + over, burst - (s.C + s.D + s.L + s.B)))
end

-- 지난 호출부터 지금까지 채워질 양을 1.1절의 순서로 나눈다.
local function fill(s, now, rate, burst, caps, cfg)
  local delta = math.max(0, now - s.updatedAtMs) / 1000 * rate
  s.updatedAtMs = now
  local toC = math.min(delta, caps.C - s.C)
  s.C = s.C + toC
  local rest = delta - toC
  local shares = { D = cfg.detailShare, L = cfg.listWaitShare, B = 1 - cfg.detailShare - cfg.listWaitShare }
  local over = 0
  for _, k in ipairs({ 'D', 'L', 'B' }) do
    local part = rest * shares[k]
    local added = math.min(part, caps[k] - s[k])
    s[k] = s[k] + added
    over = over + (part - added)
  end
  s.pool = math.max(0, math.min(s.pool + over, burst - (s.C + s.D + s.L + s.B)))
end

local TAKE_ORDER = {
  CHECKOUT = { 'C', 'pool', 'B', 'L', 'D' },
  DETAIL = { 'D', 'pool' },
  LIST_WAIT = { 'L', 'pool' },
  BACKGROUND = { 'B', 'pool' },
}

-- 꺼낼 수 있는 양(칸 합의 내림)만큼 앞 칸부터 뺀다.
local function take(s, budgetClass, want)
  local order = TAKE_ORDER[budgetClass]
  if not order then
    error('unknown budget class: ' .. tostring(budgetClass))
  end
  local sum = 0
  for _, k in ipairs(order) do sum = sum + s[k] end
  local granted = math.min(want, math.max(0, floorEps(sum)))
  local remaining = granted
  for _, k in ipairs(order) do
    local t = math.min(s[k], remaining)
    s[k] = s[k] - t
    remaining = remaining - t
  end
  return granted
end

local function ttlSeconds(burst, rate, blockedUntilMs, now, perMs)
  local ttl = 3600
  if rate > 0 then
    ttl = math.max(ttl, ceilEps(2 * burst / rate))
  else
    -- 채워지는 양이 0이면 구간 길이의 두 배를 쓴다.
    ttl = math.max(ttl, ceilEps(2 * perMs / 1000))
  end
  if blockedUntilMs > now then
    ttl = math.max(ttl, ceilEps((blockedUntilMs - now) / 1000) + 60)
  end
  return ttl
end

local function saveState(key, s, cfg, now, burst, rate)
  redis.call('HSET', key,
    'c:CHECKOUT', tostring(s.C),
    'c:DETAIL', tostring(s.D),
    'c:LIST_WAIT', tostring(s.L),
    'c:BACKGROUND', tostring(s.B),
    'pool', tostring(s.pool),
    'updatedAtMs', string.format('%d', s.updatedAtMs),
    'effectivePermits', string.format('%d', s.eff),
    'decreasedAtMs', string.format('%d', s.decreasedAtMs),
    'cleanSinceMs', string.format('%d', s.cleanSinceMs),
    'blockedUntilMs', string.format('%d', s.blockedUntilMs),
    'permits', string.format('%d', cfg.permits),
    'perMs', string.format('%d', cfg.perMs),
    'windowAligned', cfg.aligned and '1' or '0')
  redis.call('HDEL', key, 'tokens', 'ratePerSec', 'burst', 'checkoutFloor')
  redis.call('EXPIRE', key, string.format('%d', ttlSeconds(burst, rate, s.blockedUntilMs, now, cfg.perMs)))
end
