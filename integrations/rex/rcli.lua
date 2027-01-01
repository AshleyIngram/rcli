-- Shows RemoteCompose documents as blocks in Rex (https://www.superlogical.com/rex).
--
-- Each block runs one `rcli stream`, sends it sizes, keys and the mouse as JSON lines, and draws the
-- frames that come back. See README.md. Rex runs this with Lua 5.1, and its API for blocks
-- (`rex.block_type`) is experimental.

local RCLI = (rex.settings or {}).rcli or "rcli"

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
  local process = self.cache.process
  if process then process:write(rex.json.encode(message) .. "\n") end
end

local function send_size(self, width, height)
  send(self, { type = "resize", columns = width, rows = height })
end

-- The document as rcli's binary frame: a 2, the length in four bytes, and the bytes.
local function binary_frame(bytes)
  local length = {}
  for i = 1, 4 do length[i] = math.floor(#bytes / 256 ^ (4 - i)) % 256 end
  return "\2" .. string.char(unpack(length)) .. bytes
end

-- Sends the document once there are both a process and a size, so that it starts at the right size.
local function send_document(self)
  local cache = self.cache
  if not cache.process or not cache.width or not cache.document then return end
  send_size(self, cache.width, cache.height)
  for _, message in ipairs(cache.queue) do send(self, message) end
  cache.process:write(binary_frame(cache.document))
  cache.document, cache.queue = nil, nil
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
  cache.output = cache.output .. output
  while true do
    local line, rest = cache.output:match("^([^\n]*)\n(.*)$")
    if not line then return end
    cache.output = rest
    local read, message = pcall(rex.json.decode, line)
    if not read or type(message) ~= "table" then
      rex.log("warn", "rcli said something that isn't JSON: " .. line)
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

-- Runs `action` in one of the block's own callbacks, if the block is still there.
local function in_block(self, action)
  if self.cache.closed then return end
  local done, problem = pcall(self.after, self, 0, action)
  if not done then rex.log("warn", "an rcli block is gone: " .. tostring(problem)) end
end

-- Rex stops a program when the callback that started it returns, and a block gets no keys or sizes
-- while one of its own callbacks runs. So one timer of the plugin starts rcli for every block, and
-- returns only when none of them is left.
local waiting, processes, supervising = {}, {}, false

local function start_process(self)
  if self.cache.closed then return end
  local process, problem = rex.exec.start({ RCLI, "stream", "--profile", "standard" }, {
    env = { PATH = rex.exec.login_path() },
    stdin = true,
    -- Rex shows a redraw only if it is asked for in one of the block's own callbacks.
    stdout = function(output) in_block(self, function() receive(self, output) end) end,
  })
  if not process then
    in_block(self, function() fail(self, "Can't run rcli: " .. tostring(problem)) end)
  elseif self.cache.closed then
    process:kill()
  else
    self.cache.process = process
    processes[process] = self
    in_block(self, function() send_document(self) end)
  end
end

local function supervise()
  if supervising then return end
  supervising = true
  repeat
    local starting = waiting
    waiting = {}
    for _, self in ipairs(starting) do start_process(self) end
    rex.sleep(0.1)
    for process, self in pairs(processes) do
      if not process:running() then
        processes[process] = nil
        self.cache.process = nil
        in_block(self, function() fail(self, "rcli stopped") end)
      end
    end
  until not next(processes) and #waiting == 0
  supervising = false
end

-- Starts the block. Rex calls `create` for a new one, and may only `draw` one that it restores.
local function start(self)
  local cache = self.cache
  if cache.screen then return end
  cache.output, cache.queue, cache.screen = "", {}, new_screen()
  self:after(0, function()
    local document, problem = rex.fs.read(self.options.path)
    if not document then return fail(self, tostring(problem)) end
    cache.document = document
    waiting[#waiting + 1] = self
    rex.after(0, supervise)
  end)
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
  options = { path = "string" },
  events = { host_action = { id = "string", name = "string", value = "string" } },

  create = start,

  close = function(self)
    self.cache.closed = true
    if self.cache.process then self.cache.process:kill() end
  end,

  methods = {
    set = {
      description = "Set a named text in the document.",
      args = { name = "string", value = "string" },
      run = function(self, args)
        local message = { type = "set_variable", name = args.name, stringValue = args.value }
        local queue = self.cache.queue
        if queue then queue[#queue + 1] = message else send(self, message) end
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
    if cache.width ~= width or cache.height ~= height then
      cache.width, cache.height, cache.screen = width, height, new_screen()
      -- Every size is sent, even one that has already changed again: rcli draws the whole document
      -- only for a size that differs from the last.
      self:after(0, function()
        if cache.document then send_document(self) else send_size(self, width, height) end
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
