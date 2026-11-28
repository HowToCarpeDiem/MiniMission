package com.dronemini3.minimission.mission

/**
 * Punkty lezace (prawie) w tym samym miejscu na mapie - np. punkty jeden nad drugim (lot pionowy) na roznych
 * wysokosciach. Na mapie 2D rysujemy jeden znacznik na stos, a stukniecie przelacza punkty stosu.
 */
object WaypointStacks {

    /** Indeksy punktow pogrupowane po polozeniu (w kolejnosci pierwszego wystapienia). */
    fun group(waypoints: List<Waypoint>, toleranceM: Double = 1.0): List<List<Int>> {
        val stacks = mutableListOf<MutableList<Int>>()
        waypoints.forEachIndexed { i, wp ->
            val stack = stacks.firstOrNull { s ->
                val first = waypoints[s.first()]
                GeoMath.distance(first.lat, first.lng, wp.lat, wp.lng) <= toleranceM
            }
            if (stack != null) stack += i else stacks += mutableListOf(i)
        }
        return stacks
    }

    /** Punkt wybierany stuknieciem stosu: kolejny po aktualnie wybranym, inaczej pierwszy. */
    fun next(stack: List<Int>, selected: Int?): Int {
        val pos = stack.indexOf(selected)
        return if (pos < 0) stack.first() else stack[(pos + 1) % stack.size]
    }
}
