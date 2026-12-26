package codes.ingram.rcli.demos.catalog

/** Node in the nested `:rcli-demos` catalog tree with a CLI-safe kebab-case [id]. */
sealed interface DemoNode {
  val id: String
  val title: String
  val description: String

  /** Folder node enforcing non-empty [children] and subtree-wide unique [id]s. */
  class Category(
    override val id: String,
    override val title: String,
    override val description: String,
    children: List<DemoNode>,
  ) : DemoNode {
    val children: List<DemoNode> = children.toList()
    val totalDemoCount: Int

    init {
      validateNode(id, title, description)
      require(this.children.isNotEmpty()) { "Category '$id' must have children" }
      totalDemoCount = countSubtree(this.children, hashSetOf(id))
    }

    override fun toString() = "Category(id='$id', totalDemos=$totalDemoCount)"
  }

  /** Runnable RemoteCompose demo leaf returning a caller-owned `.rc` [ByteArray]. */
  class DemoEntry(
    override val id: String,
    override val title: String,
    override val description: String,
    tags: List<String> = emptyList(),
    private val documentBuilder: () -> ByteArray,
  ) : DemoNode {
    val tags: List<String> = tags.toList()

    init {
      validateNode(id, title, description)
      require(this.tags.all { it.isNotBlank() }) { "DemoEntry '$id' has a blank tag" }
      require(this.tags.distinct().size == this.tags.size) { "Duplicate tags on '$id'" }
    }

    fun buildDocument(): ByteArray = documentBuilder().copyOf()

    override fun toString() = "DemoEntry(id='$id', tags=$tags)"
  }
}

private val SLUG = Regex("^[a-z0-9]+(?:-[a-z0-9]+)*$")

private fun validateNode(id: String, title: String, desc: String) {
  require(SLUG.matches(id)) { "DemoNode id '$id' must be kebab-case" }
  require(title.isNotBlank() && desc.isNotBlank()) { "DemoNode '$id' metadata must not be blank" }
}

private fun countSubtree(children: List<DemoNode>, seen: MutableSet<String>): Int =
  children.sumOf { c ->
    require(seen.add(c.id)) { "Duplicate DemoNode id '${c.id}'" }
    if (c is DemoNode.Category) countSubtree(c.children, seen) else 1
  }
