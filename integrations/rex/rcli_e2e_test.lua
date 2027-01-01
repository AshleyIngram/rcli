-- Live end-to-end Lua 5.1 harness connecting integrations/rex/rcli.lua (both plugin and player
-- modes) to a real `rcli stream --profile standard` process over stdio.
--
-- Invoked by RexLuaStreamIntegrationTest:
--   lua5.1 integrations/rex/rcli_e2e_test.lua <scenario> <rc_path>
--
-- Protocol note: io.stdout carries ONLY the raw wire bytes from rcli.lua's player to rcli stream;
-- all diagnostics and failures are written to io.stderr.

local SCRIPT_DIR = debug.getinfo(1, "S").source:gsub("^@", ""):match("^(.*)/[^/]+$") or "."
local RCLI_LUA = SCRIPT_DIR .. "/rcli.lua"

local scenario = arg[1]
local rc_path = arg[2]
if not scenario or not rc_path then
  io.stderr:write("usage: lua5.1 rcli_e2e_test.lua <form_lifecycle|invalid_document> <rc_path>\n")
  os.exit(2)
end

--------------------------------------------------------------------------------
-- Minimal pure-Lua 5.1 JSON encoder/decoder (for mocking rex.json)
--------------------------------------------------------------------------------
local ARRAY_MT = {}

local function json_array(list)
  return setmetatable(list or {}, ARRAY_MT)
end

local function is_array(t)
  if getmetatable(t) == ARRAY_MT then return true end
  local n = #t
  if n == 0 then return false end
  local count = 0
  for _ in pairs(t) do count = count + 1 end
  return count == n
end

local function json_escape(s)
  return (s:gsub('[%z\1-\31\\"]', function(c)
    if c == '"' then return '\\"'
    elseif c == '\\' then return '\\\\'
    elseif c == '\n' then return '\\n'
    elseif c == '\r' then return '\\r'
    elseif c == '\t' then return '\\t'
    else return string.format("\\u%04x", c:byte())
    end
  end))
end

local function json_encode(v)
  local tv = type(v)
  if tv == "nil" then return "null"
  elseif tv == "boolean" then return v and "true" or "false"
  elseif tv == "number" then return tostring(v)
  elseif tv == "string" then return '"' .. json_escape(v) .. '"'
  elseif tv == "table" then
    local out = {}
    if is_array(v) then
      for i = 1, #v do out[i] = json_encode(v[i]) end
      return "[" .. table.concat(out, ",") .. "]"
    else
      local keys = {}
      for k in pairs(v) do keys[#keys + 1] = k end
      table.sort(keys)
      for _, k in ipairs(keys) do
        out[#out + 1] = json_encode(tostring(k)) .. ":" .. json_encode(v[k])
      end
      return "{" .. table.concat(out, ",") .. "}"
    end
  end
  error("unsupported json type: " .. tv)
end

local function json_decode(s)
  local i = 1
  local function skip_ws()
    i = s:match("^%s*()", i)
  end
  local parse_value
  local function parse_string()
    i = i + 1
    local parts = {}
    while i <= #s do
      local c = s:sub(i, i)
      if c == '"' then
        i = i + 1
        return table.concat(parts)
      elseif c == "\\" then
        local nxt = s:sub(i + 1, i + 1)
        if nxt == '"' or nxt == "\\" or nxt == "/" then parts[#parts + 1] = nxt; i = i + 2
        elseif nxt == "n" then parts[#parts + 1] = "\n"; i = i + 2
        elseif nxt == "r" then parts[#parts + 1] = "\r"; i = i + 2
        elseif nxt == "t" then parts[#parts + 1] = "\t"; i = i + 2
        elseif nxt == "u" then
          local hex = s:sub(i + 2, i + 5)
          local code = tonumber(hex, 16)
          if not code then error("invalid unicode escape") end
          if code < 128 then
            parts[#parts + 1] = string.char(code)
          elseif code < 0x800 then
            parts[#parts + 1] = string.char(0xC0 + math.floor(code / 64), 0x80 + (code % 64))
          else
            parts[#parts + 1] = string.char(
              0xE0 + math.floor(code / 4096),
              0x80 + (math.floor(code / 64) % 64),
              0x80 + (code % 64)
            )
          end
          i = i + 6
        else
          error("invalid escape: \\" .. nxt)
        end
      else
        parts[#parts + 1] = c
        i = i + 1
      end
    end
    error("unterminated string")
  end
  parse_value = function()
    skip_ws()
    local c = s:sub(i, i)
    if c == '"' then return parse_string()
    elseif c == "{" then
      i = i + 1
      local obj = {}
      skip_ws()
      if s:sub(i, i) == "}" then i = i + 1; return obj end
      while true do
        skip_ws()
        local k = parse_string()
        skip_ws()
        assert(s:sub(i, i) == ":", "expected ':'")
        i = i + 1
        obj[k] = parse_value()
        skip_ws()
        local sep = s:sub(i, i)
        if sep == "}" then i = i + 1; return obj end
        assert(sep == ",", "expected ',' or '}'")
        i = i + 1
      end
    elseif c == "[" then
      i = i + 1
      local arr = {}
      skip_ws()
      if s:sub(i, i) == "]" then i = i + 1; return arr end
      while true do
        arr[#arr + 1] = parse_value()
        skip_ws()
        local sep = s:sub(i, i)
        if sep == "]" then i = i + 1; return arr end
        assert(sep == ",", "expected ',' or ']'")
        i = i + 1
      end
    elseif s:sub(i, i + 3) == "true" then i = i + 4; return true
    elseif s:sub(i, i + 4) == "false" then i = i + 5; return false
    elseif s:sub(i, i + 3) == "null" then i = i + 4; return nil
    else
      local num_str = s:match("^-?%d+%.?%d*[eE]?[+-]?%d*", i)
      if not num_str or num_str == "" then error("unexpected token at " .. i) end
      i = i + #num_str
      return tonumber(num_str)
    end
  end
  local result = parse_value()
  skip_ws()
  assert(i > #s, "trailing JSON content at " .. i)
  return result
end

--------------------------------------------------------------------------------
-- Assertions & unified Rex runtime bridging plugin mode + player mode over stdio
--------------------------------------------------------------------------------
local function assert_eq(actual, expected, msg)
  if actual ~= expected then
    error(string.format("%s: expected %s, got %s", msg or "assert_eq", tostring(expected), tostring(actual)), 2)
  end
end

local function assert_true(cond, msg)
  if not cond then error(msg or "expected true", 2) end
end

local function create_e2e_harness(path)
  local registered = nil
  local listeners = {}
  local stdout_cb = nil
  local player_stopped = false
  local blk = nil

  local mock_rex = {
    settings = { rcli = "rcli" },
    json = { encode = json_encode, decode = json_decode, array = json_array },
    time = { now = function() return 1000 end, monotonic = function() return 10.0 end },
    log = function(level, msg) io.stderr:write("[" .. level .. "] " .. tostring(msg) .. "\n") end,
    text = {
      width = function(ch)
        if ch == "\239\184\143" or ch == "\226\128\141" then return 0 end
        return 1
      end,
    },
    tui = {
      style = function(spec)
        return setmetatable({ spec = spec }, {
          __call = function(self, text) return { text = text, spec = self.spec } end,
        })
      end,
    },
    on = function(name, fn) listeners[name] = fn end,
    every = function() end,
    stop = function() player_stopped = true end,
    exec = {
      login_path = function() return os.getenv("PATH") or "/usr/bin:/bin" end,
      start = function(cmd, opts)
        assert_eq(cmd[2], "stream", "player launches rcli stream")
        assert_eq(cmd[3], "--profile", "player passes --profile")
        assert_eq(cmd[4], "standard", "player uses standard profile")
        stdout_cb = opts.stdout
        return {
          write = function(_, data)
            io.stdout:write(data)
            io.stdout:flush()
          end,
          running = function() return not player_stopped end,
        }
      end,
    },
  }

  mock_rex.block_type = function(spec) registered = spec end

  mock_rex.call = function(method, args)
    if method == "client.action" then
      assert_eq(args.action, "rcli_play", "client.action invokes rcli_play")
      -- Load rcli.lua a second time in player script mode with rex.args set.
      mock_rex.args = args.args
      local chunk = assert(loadfile(RCLI_LUA))
      chunk()
      mock_rex.args = nil
      return { ok = true }, nil
    elseif method == "session.list" then
      return { sessions = { { session_id = "sess-1" } } }
    elseif method == "session.attach" or method == "session.detach" then
      return { ok = true }
    elseif method == "session.list_blocks" then
      return { blocks = { { block_id = blk.id } } }
    elseif method == "block.method" then
      assert_eq(args.method, "player", "calls block player method")
      local res = registered.methods.player.run(blk, args.args)
      return { result = res }
    end
    return {}
  end

  _G.rex = mock_rex
  local plugin_chunk = assert(loadfile(RCLI_LUA))
  plugin_chunk()
  assert_true(registered ~= nil, "block_type must be registered")

  local emitted = {}
  local timers = {}
  local redraws = 0
  blk = {
    id = "e2e-blk",
    options = { path = path },
    cache = {},
    _emitted = emitted,
    _timers = timers,
    _redraws = function() return redraws end,
    emit = function(_, name, payload)
      emitted[#emitted + 1] = { name = name, payload = payload }
      if name == "player_input" and listeners.block_event then
        listeners.block_event({ block_id = blk.id }, { name = "player_input", payload = payload })
      end
    end,
    after = function(_, delay, fn) timers[#timers + 1] = { delay = delay, fn = fn } end,
    redraw = function() redraws = redraws + 1 end,
  }

  local function draw_and_collect(w, h)
    local prints = {}
    local frame = {
      width = w,
      height = h,
      print = function(_, x, y, val) prints[#prints + 1] = { x = x, y = y, val = val } end,
    }
    registered.draw(blk, frame)
    return prints
  end

  local function collect_text(prints)
    local buf = {}
    for _, p in ipairs(prints) do
      if type(p.val) == "table" then buf[#buf + 1] = p.val.text
      else buf[#buf + 1] = tostring(p.val) end
    end
    return table.concat(buf, "\n")
  end

  local function pump_until(predicate, max_lines)
    assert_true(stdout_cb ~= nil, "player stdout callback must be registered")
    for _ = 1, (max_lines or 40) do
      if predicate() then return true end
      local line = io.stdin:read("*l")
      if not line then return predicate() end
      stdout_cb(line .. "\n")
    end
    return predicate()
  end

  local function run_latest_timer()
    local t = blk._timers[#blk._timers]
    assert_true(t ~= nil, "expected pending timer")
    t.fn()
  end

  return {
    spec = registered,
    blk = blk,
    draw_and_collect = draw_and_collect,
    collect_text = collect_text,
    pump_until = pump_until,
    run_latest_timer = run_latest_timer,
  }
end

--------------------------------------------------------------------------------
-- Scenarios
--------------------------------------------------------------------------------
local ok, err = pcall(function()
  local h = create_e2e_harness(rc_path)
  local blk = h.blk

  if scenario == "form_lifecycle" then
    -- 1. Initial draw triggers resize + player startup + binary_frame(form.rc).
    h.draw_and_collect(60, 15)
    h.run_latest_timer()
    assert_true(h.pump_until(function() return blk._redraws() >= 1 end), "initial frame rendered")

    local prints1 = h.draw_and_collect(60, 15)
    local text1 = h.collect_text(prints1)
    assert_true(text1:find("RCLI Interactive Form", 1, true) ~= nil, "renders form title: " .. text1)
    assert_true(text1:find("Tab to focus, Enter to submit", 1, true) ~= nil, "renders initial status")

    -- Verify styled SGR truecolor foreground (#88ddff) parsed from real rcli ANSI wire.
    local saw_cyan = false
    for _, p in ipairs(prints1) do
      if type(p.val) == "table" and p.val.spec and p.val.spec.fg == "#88ddff" then
        saw_cyan = true
      end
    end
    assert_true(saw_cyan, "expected #88ddff SGR foreground from live rcli stream wire")

    -- 2. set_variable updates named text live and re-renders.
    local redraws_before = blk._redraws()
    h.spec.methods.set.run(blk, { name = "formStatus", value = "Updated from Rex" })
    assert_true(h.pump_until(function() return blk._redraws() > redraws_before end), "variable update rendered")
    local text2 = h.collect_text(h.draw_and_collect(60, 15))
    assert_true(text2:find("Updated from Rex", 1, true) ~= nil, "renders updated formStatus: " .. text2)

    -- 3. Tab + Enter triggers host_action 101 from live rcli stream.
    assert_eq(h.spec.key(blk, { key = "tab" }), true, "tab key accepted")
    assert_eq(h.spec.key(blk, { key = "enter" }), true, "enter key accepted")
    local found_action = nil
    assert_true(h.pump_until(function()
      for _, ev in ipairs(blk._emitted) do
        if ev.name == "host_action" and ev.payload.id == "101" then
          found_action = ev
          return true
        end
      end
      return false
    end), "receives host_action 101 from live rcli stream")
    assert_eq(found_action.payload.id, "101", "host_action id")

    -- 4. Resize to 80x20 emits new resize and renders at new dimensions.
    local redraws_before_resize = blk._redraws()
    h.draw_and_collect(80, 20)
    h.run_latest_timer()
    assert_true(h.pump_until(function() return blk._redraws() > redraws_before_resize end), "resized frame rendered")
    local text3 = h.collect_text(h.draw_and_collect(80, 20))
    assert_true(text3:find("RCLI Interactive Form", 1, true) ~= nil, "renders title after resize")
  elseif scenario == "invalid_document" then
    -- Negative control: corrupt .rc file surfaces invalid_document error onto the block.
    h.draw_and_collect(60, 15)
    h.run_latest_timer()
    assert_true(h.pump_until(function() return blk.cache.error ~= nil end), "receives invalid_document error")
    local prints = h.draw_and_collect(60, 15)
    assert_eq(prints[1].val, blk.cache.error, "draws error message to block")
  else
    error("unknown scenario: " .. tostring(scenario))
  end
end)

if not ok then
  io.stderr:write("E2E FAIL (" .. scenario .. "): " .. tostring(err) .. "\n")
  os.exit(1)
end
