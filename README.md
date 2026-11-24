# rcli

Portable Kotlin/JVM player for AndroidX Remote Compose (`.rc`) documents. It loads bytes with `androidx.compose.remote:remote-core`, checks them against a capability profile, and plays layout, text, focus, and clicks in the terminal.

This repository is player-only. It does not ship an authoring CLI. `documents/` is a separate Gradle project that writes the sample `.rc` fixtures the tests load.

## Build

```bash
./gradlew :rcli:shadowJar
```

The fat JAR is `rcli/build/libs/rcli.jar`.

```bash
java -jar rcli/build/libs/rcli.jar check samples/hello.rc
java -jar rcli/build/libs/rcli.jar dump samples/hello.rc
java -jar rcli/build/libs/rcli.jar play samples/hello.rc
```

Omit the path, or pass `-`, to read the document from stdin.

```bash
java -jar rcli/build/libs/rcli.jar play --profile cli-kitty --columns 80 --rows 24 samples/kitty.rc
```

`./gradlew test` runs load, check, dump, and cell-grid play tests. `./gradlew check` is the same plus the build.

## Commands

| Command | What it does | Exit |
| --- | --- | --- |
| `check` | Walks the inflated operations and reports opcodes the selected profile rejects | 0 pass, 1 rejected ops, 2 usage or I/O |
| `dump` | Prints document size, text values, the operation list, and `remote-core`'s component hierarchy. Does not play the document | 0, or 2 on I/O |
| `play` | Lays the document out on the host and paints a character grid with ANSI color. Tab moves focus, Enter or Space runs the focused click, and a mouse click hits the cell under the pointer. `q` quits. Click actions update document state. Pointer ripples are not animated on the cell grid | 1 if `check` would fail, otherwise 0 |

## Profiles

Both profiles allow layout containers (row, column, box), text, padding and size modifiers, backgrounds painted as cell colors, and click actions that update document state or emit a host action name.

| | `cli-basic` | `cli-kitty` |
| --- | --- | --- |
| Terminal | Any | Kitty-capable terminal for images; cells still play everywhere |
| Cells | yes | yes |
| Paths | reject | rasterize, then place with Kitty |
| Bitmaps | reject | rasterize, then place with Kitty |
| Canvas paint (rect, circle, oval, arc, line, round rect, canvas text) | reject | rasterize non-rect shapes; rectangles also fill cells |
| Shaders | reject | reject |
| Particles | reject | reject |
| Mesh / 3D | reject | reject |
| Haptics | reject | reject |
| Pointer-only touch (touch down / up / cancel, touch expressions) | reject | reject |

`check` is about the document, not the live terminal. A path or bitmap document passes `cli-kitty` even when the current terminal cannot show images.

**When `play --profile cli-kitty` runs on a terminal without Kitty graphics:** the player prints

```text
cli-kitty: this terminal does not support the Kitty graphics protocol; path, bitmap, and canvas paint were not placed. The cell layout is still shown.
```

and still draws the cell layout. It does not fail the command for a missing graphics protocol. Rectangles and text remain on the grid. Paths and bitmaps are rasterized in memory but are not written to the terminal. On a Kitty-capable terminal (Kitty, Ghostty, WezTerm, and others JLine reports), that raster is placed with the Kitty graphics protocol underneath the grid.

Detection and placement use JLine `KittyGraphics` / `TerminalGraphics`. Sixel and iTerm2 are not used for `cli-kitty`; the profile is Kitty-only.

## Modules

- `rcli-core` — profiles, document load, check, dump, cell grid, host playback, Kitty placement
- `rcli` — `check`, `dump`, and `play` entry points, packaged as a fat JAR
- `documents/` — separate Gradle project. Generates `.rc` fixtures. Not a user-facing tool and not on the player classpath

Regenerate fixtures:

```bash
./gradlew -p documents run --args="../rcli-core/src/test/resources/fixtures"
cp rcli-core/src/test/resources/fixtures/hello.rc samples/hello.rc
cp rcli-core/src/test/resources/fixtures/kitty.rc samples/kitty.rc
cp rcli-core/src/test/resources/fixtures/rejected.rc samples/rejected.rc
```

## Dependency pins

| Coordinate | Version |
| --- | --- |
| `androidx.compose.remote:remote-core` | `1.0.0-alpha24` |
| `androidx.compose.remote:remote-creation-core` (fixtures only) | `1.0.0-alpha24` |
| `androidx.compose.remote:remote-creation-jvm` (fixtures only) | `1.0.0-alpha24` |
| `org.jline:jline` | `4.7.0` |
| Kotlin | `2.2.20` |
| JDK | 21 |

Resolved from Google Maven (`https://dl.google.com/dl/android/maven2/`) and Maven Central. `remote-creation-compose` 1.0.0-alpha24 can target the JVM, but its document-capture API is internal, so the fixture project authors bytes with the creation-core DSL and `JvmRcPlatformServices` instead.

JLine's Kitty and Sixel types landed in the 4.x line of the jline3 project. They are not in the `3.30.13` artifact, so the player pins `4.7.0` and uses that library for raw mode, mouse tracking, Kitty detection, and image display.

## Out of scope

Shaders, particles, and mesh/3D are rejected rather than executed. There is no custom wire parser, no network transport, no Graal native image, and no authoring command.
