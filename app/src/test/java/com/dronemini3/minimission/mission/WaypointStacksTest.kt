package com.dronemini3.minimission.mission

import org.junit.Assert.assertEquals
import org.junit.Test

class WaypointStacksTest {

    @Test
    fun `points above each other share one marker`() {
        // Lot pionowy: 0 -> 1 (to samo miejsce, wyzej) -> 2 (obok) -> 3 (znow nad punktem 0).
        val wps = listOf(
            Waypoint(52.0, 21.0, 20.0, 5.0), Waypoint(52.0, 21.0, 40.0, 5.0),
            Waypoint(52.0003, 21.0, 40.0, 5.0), Waypoint(52.0, 21.0, 60.0, 5.0),
        )
        assertEquals(listOf(listOf(0, 1, 3), listOf(2)), WaypointStacks.group(wps))
    }

    @Test
    fun `separate points stay separate`() {
        val wps = listOf(Waypoint(52.0, 21.0, 30.0, 5.0), Waypoint(52.0001, 21.0, 30.0, 5.0))
        assertEquals(listOf(listOf(0), listOf(1)), WaypointStacks.group(wps))
    }

    @Test
    fun `tapping a stack cycles through its points`() {
        val stack = listOf(1, 26, 51)
        assertEquals(1, WaypointStacks.next(stack, null))
        assertEquals(1, WaypointStacks.next(stack, 7))
        assertEquals(26, WaypointStacks.next(stack, 1))
        assertEquals(51, WaypointStacks.next(stack, 26))
        assertEquals(1, WaypointStacks.next(stack, 51))
    }
}
