package com.densky.awgpanel.util

/** One highlight colour: the panel's own for the dark theme, a darker shade of the same hue for the light one. */
data class Accent(val dark: Long, val light: Long)

/** `PALETTE` from awg_panel.py, in its order, as ARGB. */
val palette: List<Accent> = listOf(
    Accent(0xFF4ADE80, 0xFF16A34A),
    Accent(0xFF38BDF8, 0xFF0284C7),
    Accent(0xFFF472B6, 0xFFDB2777),
    Accent(0xFFFB923C, 0xFFEA580C),
    Accent(0xFFA78BFA, 0xFF7C3AED),
    Accent(0xFFE879F9, 0xFFC026D3),
    Accent(0xFF2DD4BF, 0xFF0D9488),
    Accent(0xFFF87171, 0xFFDC2626),
    Accent(0xFFBEF264, 0xFF65A30D),
    Accent(0xFF60A5FA, 0xFF2563EB),
    Accent(0xFFFDBA74, 0xFFC2410C),
    Accent(0xFF6EE7B7, 0xFF059669),
)

/**
 * Hands out the highlight colours the way the panel's page does: a client that transfers data
 * keeps its colour for as long as it stays active, and a newcomer gets the next free one, so
 * two active clients are never painted alike (until there are more of them than colours).
 *
 * The server sends no colours: this is the app's own business, same as the page's.
 */
class ActiveColours(private val colours: List<Accent> = palette) {
    private val own = LinkedHashMap<String, Int>()
    private var next = 0

    /** Colours for the clients that are active right now; call once per poll, in any order. */
    fun assign(active: List<String>): Map<String, Accent> {
        val list = active.distinct().sorted()
        own.keys.retainAll(list.toSet())
        val used = own.values.toMutableSet()
        for (name in list) {
            if (own.containsKey(name)) continue
            var index = next
            var steps = 0
            while (index in used && steps < colours.size) {
                index = (index + 1) % colours.size
                steps++
            }
            own[name] = index
            used.add(index)
            next = (index + 1) % colours.size
        }
        return own.mapValues { (_, index) -> colours[index] }
    }
}
