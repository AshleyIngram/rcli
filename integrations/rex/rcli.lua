-- Shows RemoteCompose documents as blocks in Rex (https://www.superlogical.com/rex).
--
-- Rex stops a program that a block starts within 30 seconds. So this file runs in three places:
--   * As the plugin, it draws blocks. Each asks the configuration for a player of its own.
--   * In the configuration, `setup` has the action that starts a player.
--   * As a script, it is the player: it runs one `rcli stream`, passes the block what rcli says, and
--     rcli the block's sizes, keys and mouse events.
--
-- With RexKit and rcrender a block can show pictures instead: rcrender takes the same messages, and
-- keeps replacing an image file.
--
-- See README.md. Rex runs this with Lua 5.1, and its API for blocks (`rex.block_type`) is
-- experimental.

local PLAY = "rcli_play"

-- The document as rcli's binary frame: a 2, the length in four bytes, and the bytes.
local function binary_frame(bytes)
  local length = {}
  for i = 1, 4 do length[i] = math.floor(#bytes / 256 ^ (4 - i)) % 256 end
  return "\2" .. string.char(unpack(length)) .. bytes
end

-- The session that the block is in. A script hears from a session, and can look into it, once it is
-- attached to it.
local function attach_to_session_of(block)
  local listed = rex.call("session.list", {})
  for _, session in ipairs(listed and listed.sessions or {}) do
    local id = { session_id = session.session_id }
    rex.call("session.attach", id)
    local blocks = rex.call("session.list_blocks", id)
    for _, one in ipairs(blocks and blocks.blocks or {}) do
      if one.block_id == block then return session.session_id end
    end
    rex.call("session.detach", id)
  end
end

-- The player. It ends with the block, and rcli ends with it.
local function play(job)
  local session = attach_to_session_of(job.block)
  local process, output, telling = nil, "", false
  local last_error = "" -- the end of what rcrender says about what went wrong

  -- Ends the player. rcrender goes first, or it could replace the picture after it is removed.
  local function quit()
    if process and job.picture then
      process:kill()
      process:wait(2)
      os.remove(job.picture)
      os.remove(job.picture .. ".part")
    end
    rex.stop(0)
  end

  -- Calls the block. It answers with nothing once it is closed, or has another player.
  local function tell(message)
    message.token = job.token
    local function call()
      local reply = session and rex.call("block.method", {
        session_id = session, block_id = job.block, method = "player", args = message,
      })
      return reply and (reply.result or reply)
    end
    local answer = call()
    if not answer then
      session = attach_to_session_of(job.block) -- its window may have moved to another session
      answer = call()
    end
    if not answer or not answer.playing then quit() end
    return answer
  end

  -- Passes output on in order: more may arrive while the block is being told. Only whole lines,
  -- because a piece may end inside a character.
  local function pass_on()
    if telling then return end
    telling = true
    while true do
      local lines, rest = output:match("^(.*\n)(.*)$")
      if not lines then break end
      output = rest
      tell({ output = lines })
    end
    telling = false
  end

  local function stop(problem)
    tell({ problem = problem })
    quit()
  end

  local file, problem = io.open(job.path, "rb")
  if not file then return stop(problem) end
  local document = file:read("*a")
  file:close()

  rex.on("block_event", function(ctx, event)
    local fields = event.payload or event
    if ctx.block_id ~= job.block or event.name ~= "player_input" then return end
    fields = fields.payload or fields
    if fields.token == job.token and process then process:write(fields.line .. "\n") end
  end)
  rex.on("block_closed", function(_, event)
    -- This also happens when the block's window moves to another session.
    if event.block_id == job.block then tell({}) end
  end)

  local command = job.picture and { job.rcrender, "-l", "-i", job.picture, job.path }
    or { job.rcli, "stream", "--profile", "standard" }
  process, problem = rex.exec.start(command, {
    env = { PATH = rex.exec.login_path() },
    stdin = true,
    stdout = function(text)
      output = output .. text
      pass_on()
    end,
    stderr = job.picture and function(text) last_error = (last_error .. text):sub(-2000) end or nil,
  })
  if not process then return stop("Can't run " .. command[1] .. ": " .. tostring(problem)) end
  -- What the block wanted to say before now, which starts with its size.
  for _, line in ipairs(tell({ ready = true }).lines or {}) do process:write(line .. "\n") end
  if not job.picture then process:write(binary_frame(document)) end

  local checks = 0
  rex.every(1, function()
    if not process:running() then
      local reason = last_error:match("([^\n]+)%s*$")
      return stop((job.picture and "rcrender" or "rcli") .. " stopped" .. (reason and ": " .. reason or ""))
    end
    -- In case the block went without an event.
    checks = checks + 1
    if checks % 5 == 0 then tell({}) end
  end)
end

if rex.args and rex.args.rcli_block then
  local args = rex.args
  play({
    block = args.rcli_block, token = args.token, path = args.path,
    rcli = args.rcli, rcrender = args.rcrender, picture = args.picture,
  })
  return
end

local THIS_FILE = debug.getinfo(1, "S").source:gsub("^@", "")

-- Rex's own program, which is what runs this.
local function rex_program()
  local ask = "readlink /proc/$PPID/exe 2>/dev/null || ps -o comm= -p $PPID"
  local parent = rex.exec({ "/bin/sh", "-c", ask }, { timeout = 5 })
  return os.getenv("REX_BIN") or parent and parent.stdout:match("^(/[^\n]*/rex)\n") or "rex"
end

local function setup()
  rex.action{
    name = PLAY,
    title = "RemoteCompose: Start a Player",
    description = "A RemoteCompose block does this itself.",
    args = { rcli_block = "string", token = "string", path = "string", rcli = "string",
      rcrender = "string?", picture = "string?" },
    run = function(_, args)
      local command = {
        rex_program(), "do", "--autostart=false", THIS_FILE, "--args", rex.json.encode(args),
      }
      -- Only what the configuration starts may run on by itself.
      local player, problem = rex.exec.start(command, { detach = true, stdout = false, stderr = false })
      if not player then error("Can't run " .. command[1] .. ": " .. tostring(problem), 0) end
    end,
  }
end

if not rex.block_type then return { setup = setup } end

local RCLI = (rex.settings or {}).rcli or "rcli"

-- What pictures need: rcrender, and RexKit, which has the directory only if Rex can show them.
local RCRENDER = (rex.settings or {}).rcrender
local has_kit, kit = pcall(require, "rexkit")
local PICTURES = RCRENDER and has_kit and os.getenv("REXKIT_IMAGES")

-- The most columns of a picture that RexKit shows.
local PICTURE_COLUMNS = 160

-- The width of a cell in a document's pixels, as in rcli.
local CELL_WIDTH = 10

-- The most frames a second for a document that animates.
local FRAMES_PER_SECOND = 20

-- Rex's names for keys, to rcli's.
local KEYS = {
  backspace = "backspace", delete = "delete", down = "down", ["end"] = "end", enter = "enter",
  esc = "escape", escape = "escape", home = "home", left = "left", pagedown = "page_down", pageup = "page_up",
  right = "right", space = "space", tab = "tab", up = "up",
}

local MODIFIERS = { alt = true, cmd = true, ctrl = true, meta = true, shift = true, super = true }

-- Turns SGR parameters, such as "1;38;2;255;0;0", into changes to `pen`.
local SGR = {
  ["0"] = function(pen) for name in pairs(pen) do pen[name] = nil end end,
  ["1"] = function(pen) pen.bold = true end,
  ["2"] = function(pen) pen.dim = true end,
  ["3"] = function(pen) pen.italic = true end,
  ["7"] = function(pen) pen.reverse = true end,
  ["9"] = function(pen) pen.strikethrough = true end,
  ["22"] = function(pen) pen.bold, pen.dim = nil, nil end,
  ["23"] = function(pen) pen.italic = nil end,
  ["24"] = function(pen) pen.underline = nil end,
  ["27"] = function(pen) pen.reverse = nil end,
  ["29"] = function(pen) pen.strikethrough = nil end,
  ["39"] = function(pen) pen.fg = nil end,
  ["49"] = function(pen) pen.bg = nil end,
}

local function apply_sgr(pen, parameters)
  local list = {}
  for parameter in parameters:gmatch("[^;]+") do list[#list + 1] = parameter end
  if #list == 0 then list[1] = "0" end
  local i = 1
  while i <= #list do
    local code = list[i]
    if (code == "38" or code == "48") and list[i + 1] == "2" then
      pen[code == "38" and "fg" or "bg"] =
        string.format("#%02x%02x%02x", list[i + 2], list[i + 3], list[i + 4])
      i = i + 4
    elseif SGR[code] then
      SGR[code](pen)
    elseif code:match("^4") then
      -- Rex has one underline, for all of rcli's (4, and 4:2 to 4:5).
      pen.underline = true
    end
    i = i + 1
  end
end

local styles = {}

-- The Rex style for `pen`. Cells that look the same get the same one.
local function style_of(pen)
  local key = table.concat({
    pen.fg or "", pen.bg or "", pen.bold and "b" or "", pen.dim and "d" or "",
    pen.italic and "i" or "", pen.underline and "u" or "", pen.reverse and "r" or "",
    pen.strikethrough and "s" or "",
  }, ",")
  if not styles[key] then
    local copy = {}
    for name, value in pairs(pen) do copy[name] = value end
    styles[key] = rex.tui.style(copy)
  end
  return styles[key]
end

-- Parts of an emoji that is made of several characters.
local EMOJI_STYLE, JOINER = "\239\184\143", "\226\128\141"
local SKIN_TONE, FLAG_LETTER = "^\240\159\143[\187-\191]$", "^\240\159\135[\166-\191]$"

-- Whether `character` belongs to the character that `cell` holds, as rcli counts them.
local function continues(cell, character)
  if not cell then return false end
  return rex.text.width(character) == 0
    or character:match(SKIN_TONE) ~= nil
    or cell.text:sub(-#JOINER) == JOINER
    or (character:match(FLAG_LETTER) ~= nil and cell.text:match(FLAG_LETTER) ~= nil)
end

local function put(screen, character)
  local row = screen.rows[screen.y] or {}
  screen.rows[screen.y] = row
  local cell = screen.last
  if continues(cell, character) then
    cell.text, cell.joined = cell.text .. character, true
    local wide = character == EMOJI_STYLE or character:match(FLAG_LETTER)
    if wide and cell.width == 1 then cell.width, screen.x = 2, screen.x + 1 end
  else
    local width = math.max(rex.text.width(character), 1)
    cell = { text = character, width = width, style = screen.style }
    row[screen.x] = cell
    screen.last, screen.x = cell, screen.x + width
  end
  -- What a wide character covers is no longer there.
  if cell.width == 2 then row[screen.x - 1] = nil end
end

-- Applies a frame from rcli to the grid: absolute cursor moves, styles, and text.
local function apply_wire(screen, wire)
  local i = 1
  while i <= #wire do
    local _, last, parameters, command = wire:find("^\27%[([%d;:?]*)(%a)", i)
    if last then
      if command == "H" then
        local row, column = parameters:match("^(%d*);?(%d*)")
        screen.y, screen.x, screen.last = tonumber(row) or 1, tonumber(column) or 1, nil
      elseif command == "m" then
        apply_sgr(screen.pen, parameters)
        screen.style = style_of(screen.pen)
      end
      i = last + 1
    else
      local character = wire:match("^[%z\1-\127\194-\244][\128-\191]*", i) or wire:sub(i, i)
      put(screen, character)
      i = i + #character
    end
  end
end

local function new_screen()
  return { rows = {}, x = 1, y = 1, pen = {}, style = style_of({}) }
end

local function send(self, message)
  local cache, line = self.cache, rex.json.encode(message)
  if cache.lines then
    cache.lines[#cache.lines + 1] = line
  else
    self:emit("player_input", { token = cache.token, line = line })
  end
end

local function send_size(self, width, height)
  -- A picture has the shape of the cells. RexKit knows it, some time after it first draws.
  local cell = self.cache.picture and self.cache.rexkit_cell
  send(self, {
    type = "resize",
    columns = width,
    rows = height,
    cellPixelWidth = cell and CELL_WIDTH or nil,
    cellPixelHeight = cell and CELL_WIDTH * cell.tall / cell.wide or nil,
  })
end

local function fail(self, message)
  self.cache.error = message
  self:redraw()
end

-- Asks for the next frame of a document that animates. `draw` does this, so a block that nobody
-- looks at hardly animates. Keys and clicks bring frames too, so only the earliest request counts.
local function request_frame(self)
  local cache = self.cache
  if not cache.wake then return end
  local delay = math.max(cache.wake / 1000, 1 / FRAMES_PER_SECOND)
  local due = rex.time.monotonic() + delay
  cache.wake = nil
  if cache.due and cache.due <= due then return end
  cache.due = due
  self:after(delay, function()
    if cache.due ~= due then return end
    cache.due = nil
    send(self, { type = "request_frame" })
  end)
end

local function receive(self, output)
  local cache = self.cache
  for line in output:gmatch("([^\n]*)\n") do
    local read, message = pcall(rex.json.decode, line)
    if not read or type(message) ~= "table" then
      rex.log("warn", "rcli said something that isn't JSON: " .. line)
    elseif message.type == "frame" and cache.picture then
      -- rcrender answers the next request only when something has changed.
      cache.wake = 0
      self:redraw()
    elseif message.type == "frame" then
      -- A frame for an earlier size is followed by one for this size.
      if message.columns == cache.width and message.rows == cache.height then
        cache.wake = message.nextWakeDelayMs
        if message.wire == "" then
          request_frame(self)
        else
          apply_wire(cache.screen, message.wire)
          self:redraw()
        end
      end
    elseif message.type == "host_action" then
      self:emit("host_action", {
        id = message.actionId and tostring(message.actionId) or "",
        name = message.name or "",
        value = message.value or message.metadata or "",
      })
    elseif message.type == "error" then
      rex.log("warn", "rcli: " .. tostring(message.message))
      if message.code == "invalid_document" then fail(self, message.message) end
    end
  end
end

-- Starts the block. Rex calls `create` for a new one, and may only `draw` one that it restores.
local function start(self)
  local cache = self.cache
  if cache.screen then return end
  cache.lines, cache.screen = {}, new_screen()
  cache.token = self.id .. "-" .. rex.time.now()
  cache.picture = PICTURES and not self.options.text and PICTURES .. "/rcli-" .. cache.token .. ".png" or nil
end

-- Says so when the player has gone without a word. It calls at least every five seconds.
local function watch_player(self)
  local cache = self.cache
  self:after(5, function()
    if cache.error then return end
    cache.silence = cache.silence + 1
    if cache.silence > 3 then return fail(self, "The player of this block stopped") end
    watch_player(self)
  end)
end

-- Starts the player, once the block has a size, so that the document starts at the right one.
local function start_player(self)
  self.cache.silence = 0
  local _, problem = rex.call("client.action", {
    action = PLAY,
    args = {
      rcli_block = self.id, token = self.cache.token, path = self.options.path, rcli = RCLI,
      rcrender = RCRENDER, picture = self.cache.picture,
    },
  })
  if problem then
    fail(self, "Can't start rcli. Is setup() in init.lua, as the README says? " .. tostring(problem))
  else
    watch_player(self)
  end
end

-- The modifiers in `text`, such as "ctrl+shift+".
local function modifiers_of(text)
  local list = {}
  for word in text:gmatch("%a+") do
    if MODIFIERS[word] then list[#list + 1] = word end
  end
  return rex.json.array(list)
end

rex.block_type{
  name = "codes.ingram.rcli.document",
  title = "RemoteCompose",
  description = "Plays a RemoteCompose document with rcli.",
  options = { path = "string", text = "boolean?" },
  events = {
    host_action = { id = "string", name = "string", value = "string" },
    player_input = { token = "string", line = "string" },
  },

  create = start,

  methods = {
    set = {
      description = "Set a named text in the document.",
      args = { name = "string", value = "string" },
      run = function(self, args)
        start(self)
        send(self, { type = "set_variable", name = args.name, stringValue = args.value })
      end,
    },
    player = {
      description = "For the block's own player.",
      args = { token = "string", ready = "boolean?", output = "string?", problem = "string?" },
      run = function(self, args)
        local cache = self.cache
        if args.token ~= cache.token then return { playing = false } end
        cache.silence = 0
        if args.output then receive(self, args.output) end
        if args.problem then fail(self, args.problem) end
        local lines = args.ready and cache.lines or nil
        if lines then cache.lines = nil end
        return { playing = true, lines = lines }
      end,
    },
  },

  key = function(self, event)
    local prefix, name = event.key:match("^(.*%+)(.+)$")
    name = name or event.key
    local key, text = KEYS[name], event.text or name
    local _, characters = text:gsub("[^\128-\191]", "")
    if not key and characters ~= 1 then return false end
    send(self, {
      type = "key_event",
      key = key or "char",
      char = not key and text or nil,
      modifiers = modifiers_of(prefix or ""),
    })
    return true
  end,

  on = {
    mouse = function(self, event)
      send(self, {
        type = "mouse_event",
        kind = event.kind,
        button = event.button or "none",
        modifiers = modifiers_of(event.mods or ""),
        col = event.x - 1,
        row = event.y - 1,
        scrollDeltaY = math.floor((event.dy or 0) + 0.5),
      })
    end,
  },

  draw = function(self, frame)
    local cache = self.cache
    start(self)
    if cache.error then
      frame:print(1, 1, cache.error)
      return
    end
    local width, height = frame.width, frame.height
    local shape
    if cache.picture then
      width = math.min(width, PICTURE_COLUMNS)
      kit.stream(self, frame, cache.picture, { fps = 30 })
      shape = cache.rexkit_cell and cache.rexkit_cell.tall / cache.rexkit_cell.wide
    end
    if cache.width ~= width or cache.height ~= height or cache.shape ~= shape then
      cache.shape = shape
      local first = not cache.width
      cache.width, cache.height, cache.screen = width, height, new_screen()
      -- Every size is sent, even one that has already changed again: rcli draws the whole document
      -- only for a size that differs from the last.
      self:after(0, function()
        send_size(self, width, height)
        if first then start_player(self) end
      end)
    end
    for y, row in pairs(cache.screen.rows) do
      local x = 1
      while x <= width do
        local cell = row[x]
        if cell then
          local from, style, text, joined = x, cell.style, {}, false
          -- Rex may count the width of a joined emoji differently, so print what follows it apart.
          while cell and cell.style == style and not joined do
            text[#text + 1], joined = cell.text, cell.joined
            x = x + cell.width
            cell = row[x]
          end
          frame:print(from, y, style(table.concat(text)))
        else
          x = x + 1
        end
      end
    end
    request_frame(self)
  end,
}
