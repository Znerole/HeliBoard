package helium314.keyboard.event

/** Input modes available on a numeric hardware keypad. */
enum class T9InputMode {
    NUMERIC,
    MULTI_TAP;

    fun next(): T9InputMode = if (this == NUMERIC) MULTI_TAP else NUMERIC
}
