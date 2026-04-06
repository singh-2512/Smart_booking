-- Token bucket, evaluated atomically by Redis (REDIS-05).
-- KEYS[1]  bucket hash {tokens, ts}
-- ARGV[1]  capacity (tokens)
-- ARGV[2]  refill period in milliseconds (time to refill an empty bucket completely)
-- Returns  {allowed (1/0), tokens left (floor), retry-after in milliseconds}
--
-- Time comes from the Redis server (TIME), not from the API instances, so instances with skewed
-- clocks still share one consistent bucket.
local capacity = tonumber(ARGV[1])
local period = tonumber(ARGV[2])
local rate = capacity / period

local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)

local state = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens = tonumber(state[1])
local ts = tonumber(state[2])
if tokens == nil or ts == nil then
  tokens = capacity
  ts = now
end

tokens = math.min(capacity, tokens + math.max(0, now - ts) * rate)

local allowed = 0
local retry = 0
if tokens >= 1 then
  tokens = tokens - 1
  allowed = 1
else
  retry = math.ceil((1 - tokens) / rate)
end

redis.call('HSET', KEYS[1], 'tokens', tostring(tokens), 'ts', tostring(now))
-- An idle bucket refills completely within one period; keep it a little longer, then let it go.
redis.call('PEXPIRE', KEYS[1], period + 1000)
return {allowed, math.floor(tokens), retry}
