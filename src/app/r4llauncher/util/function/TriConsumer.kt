package app.r4llauncher.util.function

fun interface TriConsumer<A, B, C> {
    fun accept(a: A, b: B, c: C)
}