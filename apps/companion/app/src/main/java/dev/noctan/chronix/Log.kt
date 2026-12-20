package dev.noctan.chronix

/** A tiny in-memory log the UI tails. Enough for a skeleton; no files. */
object Log {
    private const val MAX = 400
    private val lines = ArrayDeque<String>()
    private val observers = mutableListOf<(String) -> Unit>()

    @Synchronized fun ring(line: String) {
        val stamped = "${time()}  $line"
        lines.addLast(stamped); while (lines.size > MAX) lines.removeFirst()
        observers.toList().forEach { it(stamped) }
    }

    @Synchronized fun snapshot(): String = lines.joinToString("\n")
    @Synchronized fun observe(cb: (String) -> Unit) { observers += cb }
    @Synchronized fun unobserve(cb: (String) -> Unit) { observers -= cb }

    private fun time(): String {
        val t = System.currentTimeMillis() / 1000 % 86400
        return "%02d:%02d:%02d".format(t / 3600, t % 3600 / 60, t % 60)
    }
}
