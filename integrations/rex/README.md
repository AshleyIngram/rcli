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

Each block runs one `rcli stream --profile standard`, and draws the `frame` messages it sends back.
For a document that animates, it sends `request_frame` once `nextWakeDelayMs` has passed, at most 20
times a second, and only after Rex has drawn the last frame. Rex draws a block that nobody looks at
about once a second, so a hidden one costs little.

## Limits

- It draws with text cells only, not with Kitty images.
- Each block is a JVM of its own.
- Only text variables can be set, and pasted text is ignored.
