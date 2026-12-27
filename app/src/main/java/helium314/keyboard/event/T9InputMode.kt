package helium314.keyboard.event

/** Input modes available on a numeric hardware keypad. */
enum class T9InputMode {
    NUMERIC,
    MULTI_TAP;

    fun next(): T9InputMode = if (this == NUMERIC) MULTI_TAP else NUMERIC
}

/** Case state for characters entered through the numeric keypad. */
enum class T9CaseMode {
    OFF,
    SHIFT,
    CAPS_LOCK;

    fun next(): T9CaseMode = when (this) {
        OFF -> SHIFT
        SHIFT -> CAPS_LOCK
        CAPS_LOCK -> OFF
    }

    val isUppercase: Boolean get() = this != OFF
}
