# RemoteCompose blocks in Rex

Shows a `.rc` document as a block in [Rex](https://www.superlogical.com/rex), next to your terminals.
It animates, takes keys, clicks and the wheel, and its host actions are events that scripts can hear.

Rex doesn't document its Lua API for blocks yet, so an update of Rex can break this. It was tested
with the server of Rex 1.1.0-preview.5 on Linux.

## Install

1. Build rcli with `./gradlew :rcli-app:installDist`. Put `rcli-app/build/install/rcli/bin/rcli` on your
   shell's `PATH`, on the computer that runs the Rex server.
2. Copy `rcli.lua` to `~/.config/rex/`, and add this to `~/.config/rex/init.lua`:

   ```lua
   rex.plugin{ name = "rcli", module = "rcli" }
   require("rcli").setup()
   ```

   If rcli isn't on the `PATH`, say where it is:
   `rex.plugin{ name = "rcli", module = "rcli", settings = { rcli = "/path/to/rcli" } }`.
3. Run `rex config reload`.

## Use

```sh
rex block new codes.ingram.rcli.document '{"path":"/absolute/path/card.rc"}'
rex block call -b BLOCK set '{"name":"title","value":"Hello"}'   # a named text in the document
rex events -s SESSION --json                                     # with the document's host actions
```

## How it works

Each block has one `rcli stream --profile standard`, and draws the `frame` messages it sends back.
For a document that animates, it sends `request_frame` once `nextWakeDelayMs` has passed, at most 20
times a second, and only after Rex has drawn the last frame. Rex draws a block that nobody looks at
about once a second, so a hidden one costs little.

Rex stops any program that a block starts after at most 30 seconds. Only the configuration can start
one that keeps running, which is why `init.lua` needs `setup()`. It adds an action that runs `rcli.lua`
again as a script (`rex do`). That script runs rcli, hears the block's keys, clicks and sizes as its
`player_input` events, and hands what rcli says to the block's `player` method. It ends with the block
or the server, and rcli ends with it.

## Limits

- It draws with text cells only, not with Kitty images.
- Each block is a JVM of its own, and a `rex do` of about 50 MB.
- `rex events` also shows the keys, clicks and sizes that blocks pass to rcli, so anything that
  listens to Rex's events can read what you type into a document.
- Only text variables can be set, and pasted text is ignored.
