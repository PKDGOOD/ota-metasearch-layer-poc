-- scorer 임대를 내가 잡고 있을 때만 늘린다(07 문서 3절). 소유자 확인과 연장을 한 번에 한다.
-- KEYS[1] = scorer:{<sid>}
-- ARGV[1] = 인스턴스 ID
-- ARGV[2] = TTL(ms)
-- 반환: 늘렸으면 1, 아니면 0
if redis.call('GET', KEYS[1]) == ARGV[1] then
  return redis.call('PEXPIRE', KEYS[1], ARGV[2])
end
return 0
