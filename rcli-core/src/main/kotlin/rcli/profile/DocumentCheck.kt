package rcli.profile

import rcli.document.RcDocument

data class CheckResult(
    val profile: CliProfile,
    val passed: Boolean,
    val operationCount: Int,
    val failures: List<OpFact>,
) {
    fun report(sourceName: String): String = buildString {
        appendLine("profile: ${profile.id}")
        appendLine("document: $sourceName")
        appendLine("operations: $operationCount")
        if (passed) {
            appendLine("result: pass")
        } else {
            appendLine("result: fail")
            appendLine("rejected:")
            for (failure in failures) {
                val opcode = if (failure.opcode >= 0) failure.opcode.toString() else "?"
                appendLine(
                    "  ${failure.opcodeName} ($opcode) ${failure.typeName} — " +
                        "${failure.capability.label} not allowed by ${profile.id}",
                )
            }
        }
    }.trimEnd()
}

object DocumentCheck {
    fun check(document: RcDocument, profile: CliProfile): CheckResult {
        var count = 0
        val failures = linkedMapOf<String, OpFact>()
        eachOperation(document.document.operations) { op ->
            count++
            val fact = classify(op) ?: return@eachOperation
            if (!profile.allows(fact.capability)) {
                val key = "${fact.opcodeName}:${fact.typeName}"
                failures.putIfAbsent(key, fact)
            }
        }
        return CheckResult(profile, failures.isEmpty(), count, failures.values.toList())
    }
}
