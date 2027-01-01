-- Lua 5.1 unit test suite for integrations/rex/rcli.lua.
-- Run with: lua5.1 integrations/rex/rcli_test.lua

local SCRIPT_DIR = debug.getinfo(1, "S").source:gsub("^@", ""):match("^(.*)/[^/]+$") or "."
local RCLI_LUA = SCRIPT_DIR .. "/rcli.lua"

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
    i = i + 1 -- opening "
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
-- Minimal test runner & assertion helpers
--------------------------------------------------------------------------------
local passed, failed = 0, 0

local function assert_eq(actual, expected, msg)
  if actual ~= expected then
    error(string.format("%s: expected %s, got %s", msg or "assert_eq", tostring(expected), tostring(actual)), 2)
  end
end

local function assert_true(cond, msg)
  if not cond then error(msg or "expected true", 2) end
end

local function run_test(name, fn)
  local ok, err = pcall(fn)
  if ok then
    passed = passed + 1
  else
    failed = failed + 1
    io.stderr:write("FAIL " .. name .. ": " .. tostring(err) .. "\n")
  end
end

--------------------------------------------------------------------------------
-- Mock Rex environment builders
--------------------------------------------------------------------------------
local function make_base_rex()
  local now = 1000
  local mono = 10.0
  local logs = {}
  return {
    _logs = logs,
    _set_mono = function(t) mono = t end,
    json = { encode = json_encode, decode = json_decode, array = json_array },
    time = {
      now = function() return now end,
      monotonic = function() return mono end,
    },
    log = function(level, msg) logs[#logs + 1] = { level = level, msg = msg } end,
  }
end

local function load_rcli(mock_rex)
  local prev = _G.rex
  _G.rex = mock_rex
  local chunk, err = loadfile(RCLI_LUA)
  if not chunk then
    _G.rex = prev
    error("failed to load rcli.lua: " .. tostring(err))
  end
  local ok, res = pcall(chunk)
  if not ok then
    _G.rex = prev
    error(res)
  end
  return res, function() _G.rex = prev end
end

local function utf8_width_mock(ch)
  -- Zero-width: variation selector-16 (U+FE0F), ZWJ (U+200D), combining acute (U+0301)
  if ch == "\239\184\143" or ch == "\226\128\141" or ch == "\204\129" then return 0 end
  -- Unpaired regional indicator symbols have width 1 until joined into a 2-cell flag.
  if ch:match("^\240\159\135[\166-\191]$") then return 1 end
  -- Wide: CJK (U+4E2D '中') and 4-byte emoji.
  local b1 = ch:byte(1) or 0
  if ch == "\228\184\173" or b1 >= 240 then return 2 end
  return 1
end

local function make_plugin_env(settings)
  local rex = make_base_rex()
  local registered = nil
  local calls = {}
  rex.settings = settings or { rcli = "/opt/bin/rcli" }
  rex.text = { width = utf8_width_mock }
  rex.tui = {
    style = function(spec)
      return setmetatable({ spec = spec }, {
        __call = function(self, text)
          return { text = text, spec = self.spec }
        end,
      })
    end,
  }
  rex.call = function(method, args)
    calls[#calls + 1] = { method = method, args = args }
    if rex._call_handler then return rex._call_handler(method, args) end
    return { ok = true }, nil
  end
  rex.block_type = function(spec) registered = spec end

  local _, restore = load_rcli(rex)
  assert_true(registered ~= nil, "block_type should be registered")

  local function make_block(id, path)
    local emitted = {}
    local timers = {}
    local redraws = 0
    local block = {
      id = id or "blk-1",
      options = { path = path or "/tmp/doc.rc" },
      cache = {},
      _emitted = emitted,
      _timers = timers,
      _redraws = function() return redraws end,
      emit = function(_, name, payload) emitted[#emitted + 1] = { name = name, payload = payload } end,
      after = function(_, delay, fn) timers[#timers + 1] = { delay = delay, fn = fn } end,
      redraw = function() redraws = redraws + 1 end,
    }
    return block
  end

  local function make_frame(w, h)
    local prints = {}
    return {
      width = w,
      height = h,
      _prints = prints,
      print = function(_, x, y, val) prints[#prints + 1] = { x = x, y = y, val = val } end,
    }
  end

  return {
    rex = rex,
    spec = registered,
    calls = calls,
    make_block = make_block,
    make_frame = make_frame,
    restore = restore,
  }
end

--------------------------------------------------------------------------------
-- Tests: Setup mode
--------------------------------------------------------------------------------
run_test("setup_registersPlayActionAndSpawnsDetachedPlayer", function()
  local rex = make_base_rex()
  local registered_action = nil
  local started = nil
  rex.action = function(spec) registered_action = spec end
  rex.exec = setmetatable({
    start = function(cmd, opts)
      started = { cmd = cmd, opts = opts }
      return { pid = 42 }
    end,
  }, {
    __call = function() return { stdout = "/usr/local/bin/rex\n" } end,
  })

  local mod, restore = load_rcli(rex)
  local ok, err = pcall(function()
    assert_true(type(mod) == "table" and type(mod.setup) == "function", "returns { setup }")
    mod.setup()
    assert_eq(registered_action.name, "rcli_play", "action name")
    registered_action.run({}, { rcli_block = "b1", token = "t1", path = "/a.rc", rcli = "rcli" })
    assert_eq(started.cmd[1], "/usr/local/bin/rex", "rex executable path")
    assert_eq(started.cmd[2], "do", "subcommand")
    assert_eq(started.cmd[3], "--autostart=false", "autostart flag")
    assert_eq(started.cmd[5], "--args", "args flag")
    assert_eq(started.opts.detach, true, "detached process")
    local decoded = json_decode(started.cmd[6])
    assert_eq(decoded.rcli_block, "b1", "encoded block id")
  end)
  restore()
  if not ok then error(err) end
end)

run_test("setup_execStartFailure_raisesError", function()
  local rex = make_base_rex()
  local registered_action = nil
  rex.action = function(spec) registered_action = spec end
  rex.exec = setmetatable({
    start = function() return nil, "permission denied" end,
  }, {
    __call = function() return { stdout = "/usr/bin/rex\n" } end,
  })

  local mod, restore = load_rcli(rex)
  local ok, err = pcall(function()
    mod.setup()
    local run_ok, run_err = pcall(registered_action.run, {}, { rcli_block = "b1" })
    assert_eq(run_ok, false, "should error when player cannot start")
    assert_true(tostring(run_err):find("permission denied", 1, true) ~= nil, "includes failure reason")
  end)
  restore()
  if not ok then error(err) end
end)

--------------------------------------------------------------------------------
-- Tests: Player script mode (binary_frame, line buffering, event routing)
--------------------------------------------------------------------------------
run_test("playerMode_sendsBinaryFrameAndBuffersPartialLines", function()
  local tmp_path = os.tmpname()
  local restore = nil
  local ok, err = pcall(function()
    local payload = "RC_HEADER_" .. string.rep("X", 290)
    local f = assert(io.open(tmp_path, "wb"))
    f:write(payload)
    f:close()

    local rex = make_base_rex()
    rex.args = { rcli_block = "blk-9", token = "tok-9", path = tmp_path, rcli = "/bin/rcli" }

    local listeners = {}
    local every_cb = nil
    local method_calls = {}
    local writes = {}
    local stdout_cb = nil
    local stopped_code = nil
    local is_running = true

    rex.on = function(name, fn) listeners[name] = fn end
    rex.every = function(_, fn) every_cb = fn end
    rex.stop = function(code) stopped_code = code end
    rex.call = function(name, args)
      if name == "session.list" then
        return { sessions = { { session_id = "s-other" }, { session_id = "s-hit" } } }
      elseif name == "session.list_blocks" then
        if args.session_id == "s-hit" then return { blocks = { { block_id = "blk-9" } } } end
        return { blocks = {} }
      elseif name == "block.method" then
        method_calls[#method_calls + 1] = args
        if args.args.ready then
          return { result = { playing = true, lines = { '{"type":"resize","columns":40,"rows":10}' } } }
        end
        return { result = { playing = true } }
      end
      return {}
    end
    rex.exec = {
      login_path = function() return "/usr/bin:/bin" end,
      start = function(cmd, opts)
        assert_eq(cmd[1], "/bin/rcli", "rcli binary")
        assert_eq(cmd[2], "stream", "stream subcommand")
        assert_eq(cmd[3], "--profile", "profile flag")
        assert_eq(cmd[4], "standard", "standard profile")
        stdout_cb = opts.stdout
        return {
          write = function(_, data) writes[#writes + 1] = data end,
          running = function() return is_running end,
        }
      end,
    }

    local _
    _, restore = load_rcli(rex)

    -- 1. Queued resize line sent first, followed by binary_frame(payload) (> 255 bytes).
    assert_eq(#writes, 2, "initial writes: resize + binary frame")
    assert_eq(writes[1], '{"type":"resize","columns":40,"rows":10}\n', "queued resize line")
    local frame = writes[2]
    assert_eq(frame:byte(1), 2, "binary frame marker 0x02")
    assert_eq(frame:byte(4), 1, "high byte of 300-byte length")
    assert_eq(frame:byte(5), 44, "low byte of 300-byte length")
    local len = ((frame:byte(2) * 256 + frame:byte(3)) * 256 + frame:byte(4)) * 256 + frame:byte(5)
    assert_eq(len, #payload, "big-endian payload length")
    assert_eq(frame:sub(6), payload, "binary frame payload")

    -- 2. Partial stdout chunks are buffered until newline.
    local calls_before = #method_calls
    stdout_cb('{"type":"frame",')
    assert_eq(#method_calls, calls_before, "partial line must not flush")
    stdout_cb('"wire":"hi"}\n{"type":"partial"')
    assert_eq(#method_calls, calls_before + 1, "complete line flushes")
    assert_eq(method_calls[#method_calls].args.output, '{"type":"frame","wire":"hi"}\n', "complete line only")

    -- 3. block_event forwards matching token only (negative control: wrong token ignored).
    listeners.block_event(
      { block_id = "blk-9" },
      { name = "player_input", payload = { token = "wrong-token", line = "ignored" } }
    )
    assert_eq(#writes, 2, "wrong token must be ignored")
    listeners.block_event(
      { block_id = "blk-9" },
      { name = "player_input", payload = { token = "tok-9", line = '{"type":"request_frame"}' } }
    )
    assert_eq(writes[3], '{"type":"request_frame"}\n', "matching player_input forwarded")

    -- 4. Process exit stops player cleanly with problem message.
    is_running = false
    every_cb()
    assert_eq(method_calls[#method_calls].args.problem, "rcli stopped", "reports stopped problem")
    assert_eq(stopped_code, 0, "calls rex.stop(0)")
  end)
  os.remove(tmp_path)
  if restore then restore() end
  if not ok then error(err) end
end)

run_test("playerMode_picture_runsRcrenderWithoutSendingTheDocument", function()
  local tmp_path, picture = os.tmpname(), os.tmpname()
  local restore = nil
  local ok, err = pcall(function()
    local rex = make_base_rex()
    rex.args = {
      rcli_block = "blk-9", token = "tok-9", path = tmp_path, rcli = "/bin/rcli",
      rcrender = "/bin/rcrender", picture = picture,
    }
    local started, writes, running, every_cb, problem = nil, {}, true, nil, nil
    local stderr_cb, killed = nil, false
    rex.on = function() end
    rex.every = function(_, fn) every_cb = fn end
    rex.stop = function() end
    rex.call = function(name, args)
      if name == "session.list" then return { sessions = { { session_id = "s" } } } end
      if name == "session.list_blocks" then return { blocks = { { block_id = "blk-9" } } } end
      if name == "block.method" then
        problem = args.args.problem or problem
        return { result = { playing = true, lines = args.args.ready and { "size" } or nil } }
      end
      return {}
    end
    rex.exec = {
      login_path = function() return "/usr/bin:/bin" end,
      start = function(cmd, opts)
        started, stderr_cb = cmd, opts.stderr
        return {
          kill = function() killed = true end,
          wait = function() end,
          write = function(_, data) writes[#writes + 1] = data end,
          running = function() return running end,
        }
      end,
    }
    local _
    _, restore = load_rcli(rex)

    assert_eq(table.concat(started, " "), "/bin/rcrender -l -i " .. picture .. " " .. tmp_path, "command")
    assert_eq(#writes, 1, "only the queued line: rcrender reads the document itself")
    assert_eq(writes[1], "size\n", "queued line")
    running = false
    stderr_cb("starting\nrcrender: Truncated input\n")
    every_cb()
    assert_eq(problem, "rcrender stopped: rcrender: Truncated input", "names the program, and why it stopped")
    assert_eq(killed, true, "stops rcrender before it removes the picture")
    assert_eq(io.open(picture), nil, "removes the picture")
  end)
  os.remove(tmp_path)
  os.remove(picture)
  if restore then restore() end
  if not ok then error(err) end
end)

--------------------------------------------------------------------------------
-- Tests: Plugin / Block mode (SGR, wire, wide/emoji, keys, mouse, throttling)
--------------------------------------------------------------------------------
run_test("blockMode_drawResizeStartsPlayerOnceAndRendersSgrStyledText", function()
  local env = make_plugin_env()
  local ok, err = pcall(function()
    local blk = env.make_block("b1", "/tmp/demo.rc")
    local frame = env.make_frame(20, 5)
    env.spec.draw(blk, frame)
    assert_eq(#blk._timers, 1, "schedules initial resize + start_player timer")
    blk._timers[1].fn()
    assert_eq(#env.calls, 1, "calls client.action to start player")
    assert_eq(env.calls[1].method, "client.action", "starts player via client.action")
    assert_eq(env.calls[1].args.action, "rcli_play", "action name")

    -- Player reports ready and receives buffered resize line.
    local ready_reply = env.spec.methods.player.run(blk, { token = blk.cache.token, ready = true })
    assert_eq(ready_reply.playing, true, "valid token accepted")
    assert_eq(#ready_reply.lines, 1, "flushes buffered resize")
    local resize_msg = json_decode(ready_reply.lines[1])
    assert_eq(resize_msg.type, "resize", "resize message type")
    assert_eq(resize_msg.columns, 20, "resize columns")
    assert_eq(resize_msg.rows, 5, "resize rows")

    -- Stale token is rejected (negative control).
    local stale = env.spec.methods.player.run(blk, { token = "stale-token" })
    assert_eq(stale.playing, false, "stale token rejected")

    -- Feed SGR + cursor positioning wire frame.
    local wire = "\27[2;3H\27[1;3;4:3;38;2;255;16;32;48;2;1;2;3mHi\27[0m!"
    local line = json_encode({ type = "frame", columns = 20, rows = 5, wire = wire }) .. "\n"
    env.spec.methods.player.run(blk, { token = blk.cache.token, output = line })
    assert_eq(blk._redraws(), 1, "triggers redraw on non-empty wire")

    local frame2 = env.make_frame(20, 5)
    env.spec.draw(blk, frame2)
    assert_eq(#frame2._prints, 2, "two style runs: styled 'Hi' and reset '!'")
    assert_eq(frame2._prints[1].x, 3, "first run column")
    assert_eq(frame2._prints[1].y, 2, "first run row")
    assert_eq(frame2._prints[1].val.text, "Hi", "first run text")
    assert_eq(frame2._prints[1].val.spec.bold, true, "bold set")
    assert_eq(frame2._prints[1].val.spec.italic, true, "italic set")
    assert_eq(frame2._prints[1].val.spec.underline, true, "curly underline mapped to underline")
    assert_eq(frame2._prints[1].val.spec.fg, "#ff1020", "truecolor fg")
    assert_eq(frame2._prints[1].val.spec.bg, "#010203", "truecolor bg")

    assert_eq(frame2._prints[2].x, 5, "second run column after 'Hi'")
    assert_eq(frame2._prints[2].val.text, "!", "second run text")
    assert_eq(frame2._prints[2].val.spec.fg, nil, "reset cleared fg")
    assert_eq(frame2._prints[2].val.spec.bold, nil, "reset cleared bold")

    -- Resizing sends a new resize event without starting a second player.
    local timers_before = #blk._timers
    env.spec.draw(blk, env.make_frame(30, 6))
    assert_eq(#blk._timers, timers_before + 1, "schedules resize timer")
    blk._timers[#blk._timers].fn()
    assert_eq(#env.calls, 1, "does not restart player on subsequent resize")
    local resize2 = json_decode(blk._emitted[#blk._emitted].payload.line)
    assert_eq(resize2.type, "resize", "emits second resize")
    assert_eq(resize2.columns, 30, "updated columns")
    assert_eq(resize2.rows, 6, "updated rows")
  end)
  env.restore()
  if not ok then error(err) end
end)

run_test("blockMode_wideCharsAndJoinedEmojiSplitRunsAndClearCoveredCell", function()
  local env = make_plugin_env()
  local ok, err = pcall(function()
    local blk = env.make_block("b2", "/tmp/emoji.rc")
    env.spec.draw(blk, env.make_frame(20, 3))
    env.spec.methods.player.run(blk, { token = blk.cache.token, ready = true })

    -- Pre-populate row 1 cols 1..2 with "XY", then overwrite with wide '中' + 'A' so col 2 clearing is proven.
    local seed = json_encode({ type = "frame", columns = 20, rows = 3, wire = "\27[1;1HXY" }) .. "\n"
    env.spec.methods.player.run(blk, { token = blk.cache.token, output = seed })
    assert_eq(blk.cache.screen.rows[1][2].text, "Y", "col 2 populated before wide overwrite")

    local wire = "\27[1;1H\228\184\173A\27[2;1H\226\157\164\239\184\143B"
    local line = json_encode({ type = "frame", columns = 20, rows = 3, wire = wire }) .. "\n"
    env.spec.methods.player.run(blk, { token = blk.cache.token, output = line })

    local frame = env.make_frame(20, 3)
    env.spec.draw(blk, frame)
    local by_row = {}
    for _, p in ipairs(frame._prints) do
      by_row[p.y] = by_row[p.y] or {}
      by_row[p.y][#by_row[p.y] + 1] = p
    end

    assert_eq(#by_row[1], 1, "row 1 merges non-joined wide char + ASCII")
    assert_eq(by_row[1][1].val.text, "\228\184\173A", "row 1 text")
    assert_eq(blk.cache.screen.rows[1][2], nil, "covered trailing cell of wide char cleared")

    -- Joined emoji prints separately from following 'B' at column 3.
    assert_eq(#by_row[2], 2, "row 2 splits after joined emoji")
    assert_eq(by_row[2][1].x, 1, "emoji at col 1")
    assert_eq(by_row[2][1].val.text, "\226\157\164\239\184\143", "emoji with VS16")
    assert_eq(by_row[2][2].x, 3, "'B' placed at col 3 after wide emoji")
    assert_eq(by_row[2][2].val.text, "B", "following text")
  end)
  env.restore()
  if not ok then error(err) end
end)

run_test("blockMode_keysMouseHostActionErrorsAndRequestFrameThrottling", function()
  local env = make_plugin_env()
  local ok, err = pcall(function()
    local blk = env.make_block("b3", "/tmp/interactive.rc")
    env.spec.draw(blk, env.make_frame(10, 4))
    env.spec.methods.player.run(blk, { token = blk.cache.token, ready = true })

    -- Key mapping: named key, char + modifiers, and unknown multi-char rejected.
    assert_eq(env.spec.key(blk, { key = "ctrl+pagedown" }), true, "named key accepted")
    local key1 = json_decode(blk._emitted[#blk._emitted].payload.line)
    assert_eq(key1.type, "key_event", "key_event type")
    assert_eq(key1.key, "page_down", "pagedown mapped to page_down")
    assert_eq(key1.modifiers[1], "ctrl", "ctrl modifier")

    assert_eq(env.spec.key(blk, { key = "shift+a", text = "A" }), true, "single char accepted")
    local key2 = json_decode(blk._emitted[#blk._emitted].payload.line)
    assert_eq(key2.key, "char", "char key")
    assert_eq(key2.char, "A", "char payload")

    assert_eq(env.spec.key(blk, { key = "unknown_key" }), false, "unknown multi-char key rejected")

    -- Mouse mapping: 1-based -> 0-based and rounded scrollDeltaY.
    env.spec.on.mouse(blk, { kind = "scroll", button = "none", mods = "alt+shift", x = 5, y = 3, dy = 1.6 })
    local mouse = json_decode(blk._emitted[#blk._emitted].payload.line)
    assert_eq(mouse.type, "mouse_event", "mouse_event type")
    assert_eq(mouse.col, 4, "0-based col")
    assert_eq(mouse.row, 2, "0-based row")
    assert_eq(mouse.scrollDeltaY, 2, "rounded scrollDeltaY")
    assert_eq(#mouse.modifiers, 2, "alt and shift modifiers")

    -- set method sends set_variable.
    env.spec.methods.set.run(blk, { name = "title", value = "Hi" })
    local set_msg = json_decode(blk._emitted[#blk._emitted].payload.line)
    assert_eq(set_msg.type, "set_variable", "set_variable type")
    assert_eq(set_msg.name, "title", "variable name")
    assert_eq(set_msg.stringValue, "Hi", "variable stringValue")

    -- host_action emitted; non-fatal error logged only; invalid_document fails block.
    local out = table.concat({
      json_encode({ type = "host_action", actionId = 7, name = "click", value = "ok" }),
      json_encode({ type = "error", code = "transient", message = "minor" }),
      "not valid json",
    }, "\n") .. "\n"
    env.spec.methods.player.run(blk, { token = blk.cache.token, output = out })
    local ha = blk._emitted[#blk._emitted]
    assert_eq(ha.name, "host_action", "emits host_action")
    assert_eq(ha.payload.id, "7", "stringified actionId")
    assert_eq(blk.cache.error, nil, "transient error does not fail block")

    -- Empty wire with nextWakeDelayMs=10 throttles to 1/20s = 0.05s and emits request_frame.
    local timers_before = #blk._timers
    local wake_line = json_encode({ type = "frame", columns = 10, rows = 4, wire = "", nextWakeDelayMs = 10 }) .. "\n"
    env.spec.methods.player.run(blk, { token = blk.cache.token, output = wake_line })
    assert_eq(#blk._timers, timers_before + 1, "schedules throttled request_frame")
    assert_eq(blk._timers[#blk._timers].delay, 0.05, "clamped to 1/20s")
    blk._timers[#blk._timers].fn()
    local req = json_decode(blk._emitted[#blk._emitted].payload.line)
    assert_eq(req.type, "request_frame", "emits request_frame")

    -- invalid_document fails block and renders error on draw.
    local fatal = json_encode({ type = "error", code = "invalid_document", message = "corrupt rc" }) .. "\n"
    env.spec.methods.player.run(blk, { token = blk.cache.token, output = fatal })
    assert_eq(blk.cache.error, "corrupt rc", "sets block error")
    local err_frame = env.make_frame(10, 4)
    env.spec.draw(blk, err_frame)
    assert_eq(err_frame._prints[1].val, "corrupt rc", "draws error message")
  end)
  env.restore()
  if not ok then error(err) end
end)

run_test("blockMode_mismatchedFrameSizeIgnoredAndSkinToneZwjFlagJoined", function()
  local env = make_plugin_env()
  local ok, err = pcall(function()
    local blk = env.make_block("b4", "/tmp/emoji2.rc")
    env.spec.draw(blk, env.make_frame(20, 4))
    env.spec.methods.player.run(blk, { token = blk.cache.token, ready = true })

    -- Negative control: frame with wrong dimensions is ignored.
    local stale_size = json_encode({ type = "frame", columns = 19, rows = 4, wire = "\27[1;1HNOPE" }) .. "\n"
    env.spec.methods.player.run(blk, { token = blk.cache.token, output = stale_size })
    assert_eq(blk._redraws(), 0, "mismatched frame size must not redraw")
    assert_eq(blk.cache.screen.rows[1], nil, "mismatched frame size must not mutate grid")

    -- Skin tone (👍 + 🏽), ZWJ (👨 + ZWJ + 💻), and flag (🇬 + 🇧) join into single cells.
    local thumb = "\240\159\145\141\240\159\143\189"
    local zwj_dev = "\240\159\145\168\226\128\141\240\159\146\187"
    local flag_gb = "\240\159\135\172\240\159\135\167"
    local wire = "\27[1;1H" .. thumb .. "X\27[2;1H" .. zwj_dev .. "Y\27[3;1H" .. flag_gb .. "Z"
    local line = json_encode({ type = "frame", columns = 20, rows = 4, wire = wire }) .. "\n"
    env.spec.methods.player.run(blk, { token = blk.cache.token, output = line })

    assert_eq(blk.cache.screen.rows[1][1].text, thumb, "skin tone joined")
    assert_eq(blk.cache.screen.rows[1][1].joined, true, "skin tone marked joined")
    assert_eq(blk.cache.screen.rows[1][3].text, "X", "text after skin tone at col 3")

    assert_eq(blk.cache.screen.rows[2][1].text, zwj_dev, "ZWJ sequence joined")
    assert_eq(blk.cache.screen.rows[2][3].text, "Y", "text after ZWJ at col 3")

    assert_eq(blk.cache.screen.rows[3][1].text, flag_gb, "flag regional indicators joined")
    assert_eq(blk.cache.screen.rows[3][1].width, 2, "flag width is 2")
    assert_eq(blk.cache.screen.rows[3][3].text, "Z", "text after flag at col 3")
  end)
  env.restore()
  if not ok then error(err) end
end)

run_test("playerMode_missingFile_reportsProblemAndStops", function()
  local rex = make_base_rex()
  rex.args = {
    rcli_block = "blk-missing",
    token = "tok-m",
    path = "/nonexistent/rcli-test-missing-file.rc",
    rcli = "rcli",
  }
  local problem_seen = nil
  local stopped_code = nil
  rex.stop = function(code) stopped_code = code end
  rex.call = function(name, args)
    if name == "session.list" then return { sessions = { { session_id = "s1" } } }
    elseif name == "session.list_blocks" then return { blocks = { { block_id = "blk-missing" } } }
    elseif name == "block.method" then
      problem_seen = args.args.problem
      return { result = { playing = true } }
    end
    return {}
  end

  local _, restore = load_rcli(rex)
  local ok, err = pcall(function()
    assert_true(type(problem_seen) == "string" and #problem_seen > 0, "reports file open error")
    assert_eq(stopped_code, 0, "stops player after reporting problem")
  end)
  restore()
  if not ok then error(err) end
end)

run_test("blockMode_picture_streamsImageAndAsksForFramesAfterEachPicture", function()
  local getenv, kit_before = os.getenv, package.loaded.rexkit
  local streamed = {}
  os.getenv = function(name) return name == "REXKIT_IMAGES" and "/tmp/pictures" or getenv(name) end
  package.loaded.rexkit = {
    stream = function(blk, _, path)
      streamed[#streamed + 1] = path
      if #streamed > 1 then blk.cache.rexkit_cell = { wide = 8, tall = 16 } end
    end,
  }
  local loaded, env = pcall(make_plugin_env, { rcrender = "/bin/rcrender" })
  local ok, err = pcall(function()
    assert_true(loaded, env)
    local blk = env.make_block("b5", "/tmp/demo.rc")
    env.spec.draw(blk, env.make_frame(20, 5))
    local picture = "/tmp/pictures/rcli-" .. blk.cache.token .. ".png"
    assert_eq(streamed[1], picture, "shows the player's own picture")
    blk._timers[1].fn()
    assert_eq(env.calls[1].args.args.picture, picture, "tells the player where it is")
    local ready = env.spec.methods.player.run(blk, { token = blk.cache.token, ready = true })
    local size = json_decode(ready.lines[1])
    assert_eq(size.columns, 20, "columns")
    assert_eq(size.cellPixelHeight, nil, "RexKit doesn't know the cell's shape yet")

    -- A frame of a picture has no cells. It redraws, and the draw asks for the next one.
    local out = json_encode({ type = "frame", bytes = 9 }) .. "\n"
    env.spec.methods.player.run(blk, { token = blk.cache.token, output = out })
    assert_eq(blk._redraws(), 1, "redraws for a new picture")
    local timers_before = #blk._timers
    env.spec.draw(blk, env.make_frame(200, 5))
    for i = timers_before + 1, #blk._timers do blk._timers[i].fn() end
    local sent = {}
    for _, event in ipairs(blk._emitted) do
      local message = json_decode(event.payload.line)
      sent[message.type] = message
    end
    assert_true(sent.request_frame, "asks for the next picture")
    assert_eq(sent.resize.columns, 160, "no wider than RexKit shows")
    assert_eq(sent.resize.cellPixelWidth, 10, "cell width, as in rcli")
    assert_eq(sent.resize.cellPixelHeight, 20, "cell height from the terminal's cell shape")

    -- Negative control: a block with `text` shows no picture.
    local text = env.make_block("b6", "/tmp/demo.rc")
    text.options.text = true
    local before = #streamed
    env.spec.draw(text, env.make_frame(20, 5))
    assert_eq(#streamed, before, "no picture for a text block")
    assert_eq(text.cache.picture, nil, "no picture path")

    -- Nor does any block where Rex can't show pictures.
    env.restore()
    os.getenv = getenv
    env = make_plugin_env({ rcrender = "/bin/rcrender" })
    local plain = env.make_block("b7", "/tmp/demo.rc")
    env.spec.draw(plain, env.make_frame(20, 5))
    assert_eq(#streamed, before, "no picture without REXKIT_IMAGES")
  end)
  os.getenv, package.loaded.rexkit = getenv, kit_before
  if loaded then env.restore() end
  if not ok then error(err) end
end)

--------------------------------------------------------------------------------
-- Summary
--------------------------------------------------------------------------------
print(string.format("rex/rcli.lua tests: %d passed, %d failed", passed, failed))
if failed > 0 then os.exit(1) end
