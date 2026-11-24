package rcli.profile

/**
 * What a player profile is willing to execute.
 *
 * `cli-basic` is a character-cell terminal. `cli-kitty` adds rasterized paint, paths, and bitmaps
 * placed with the Kitty graphics protocol. Neither profile runs shaders, particles, mesh/3D,
 * haptics, or pointer-only touch.
 */
enum class CliProfile(
    val id: String,
    val description: String,
) {
    CLI_BASIC(
        "cli-basic",
        "Character cells on any terminal. Rejects shaders, particles, paths, mesh/3D, bitmaps, " +
            "canvas paint, haptics, and pointer-only touch.",
    ),
    CLI_KITTY(
        "cli-kitty",
        "Cells plus rasterized paint, paths, and bitmaps placed with Kitty graphics. " +
            "Still rejects shaders, particles, mesh/3D, haptics, and pointer-only touch.",
    ),
    ;

    fun allows(capability: Capability): Boolean = when (this) {
        CLI_BASIC -> false
        CLI_KITTY -> capability == Capability.PATH ||
            capability == Capability.BITMAP ||
            capability == Capability.CANVAS_PAINT
    }

    companion object {
        fun fromId(id: String): CliProfile =
            entries.firstOrNull { it.id == id }
                ?: throw IllegalArgumentException(
                    "Unknown profile '$id'. Expected ${entries.joinToString { it.id }}.",
                )
    }
}

enum class Capability(val label: String) {
    SHADER("shaders"),
    PARTICLES("particles"),
    PATH("paths"),
    MESH3D("mesh/3D"),
    BITMAP("bitmaps"),
    HAPTIC("haptics"),
    POINTER_TOUCH("pointer-only touch"),
    CANVAS_PAINT("canvas paint"),
}
