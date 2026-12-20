package dev.noctan.chronix

/** Face-upload progress (0..100), observable by the UI. -1 means no upload running. */
object FaceProgress {
    @Volatile var percent: Int = -1; private set
    private val observers = mutableListOf<(Int) -> Unit>()

    @Synchronized fun set(value: Int) {
        percent = value
        observers.toList().forEach { it(value) }
    }

    @Synchronized fun observe(cb: (Int) -> Unit) { observers += cb; cb(percent) }
    @Synchronized fun unobserve(cb: (Int) -> Unit) { observers -= cb }
}
