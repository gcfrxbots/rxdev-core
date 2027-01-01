package com.keepebble.core.foodvisor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FoodvisorCalorieParserTest {

    @Test
    fun parsesTopCenterJournalHeroWhenUnlabeled() {
        val nodes = listOf(
            FoodvisorObservedNode("12:43", centerXFrac = 0.14f, centerYFrac = 0.03f, heightPx = 30),
            FoodvisorObservedNode("Journal", centerXFrac = 0.50f, centerYFrac = 0.08f, heightPx = 42),
            FoodvisorObservedNode("1,240", centerXFrac = 0.50f, centerYFrac = 0.21f, heightPx = 110),
            FoodvisorObservedNode("Eaten", centerXFrac = 0.18f, centerYFrac = 0.22f, heightPx = 28),
            FoodvisorObservedNode("760", centerXFrac = 0.18f, centerYFrac = 0.19f, heightPx = 48),
            FoodvisorObservedNode("Burned", centerXFrac = 0.82f, centerYFrac = 0.22f, heightPx = 28),
            FoodvisorObservedNode("180", centerXFrac = 0.82f, centerYFrac = 0.19f, heightPx = 48),
            FoodvisorObservedNode("Protein 82g", centerXFrac = 0.25f, centerYFrac = 0.34f, heightPx = 30),
            FoodvisorObservedNode("8,420 steps", centerXFrac = 0.50f, centerYFrac = 0.72f, heightPx = 30),
        )

        val reading = FoodvisorCalorieParser.parseJournalNodes(nodes)
        assertNotNull(reading)
        assertEquals(1240, reading!!.remainingKcal)
        assertEquals(760, reading.eatenKcal)
        assertEquals(180, reading.burnedKcal)
    }

    @Test
    fun parsesLabeledOverBudgetAsNegative() {
        val nodes = listOf(
            FoodvisorObservedNode("145 kcal over", centerXFrac = 0.50f, centerYFrac = 0.20f, heightPx = 80),
            FoodvisorObservedNode("Eaten 2,145", centerXFrac = 0.20f, centerYFrac = 0.25f, heightPx = 32),
            FoodvisorObservedNode("Goal 2,000", centerXFrac = 0.80f, centerYFrac = 0.25f, heightPx = 32),
        )
        val reading = FoodvisorCalorieParser.parseJournalNodes(nodes)
        assertNotNull(reading)
        assertEquals(-145, reading!!.remainingKcal)
        assertEquals(2145, reading.eatenKcal)
        assertEquals(2000, reading.goalKcal)
    }

    @Test
    fun parsesNeighborLabelRemaining() {
        val nodes = listOf(
            FoodvisorObservedNode("890", centerXFrac = 0.50f, centerYFrac = 0.18f, heightPx = 96),
            FoodvisorObservedNode("Remaining", centerXFrac = 0.50f, centerYFrac = 0.23f, heightPx = 32),
        )
        val reading = FoodvisorCalorieParser.parseJournalNodes(nodes)
        assertNotNull(reading)
        assertEquals(890, reading!!.remainingKcal)
    }

    @Test
    fun parsesWidgetInlineAndFractionFormats() {
        val inline = FoodvisorCalorieParser.parseWidgetNodes(
            listOf(
                FoodvisorObservedNode("1,050 kcal left"),
                FoodvisorObservedNode("Goal 2,100"),
            ),
        )
        assertNotNull(inline)
        assertEquals(1050, inline!!.remainingKcal)
        assertEquals(2100, inline.goalKcal)

        val fraction = FoodvisorCalorieParser.parseWidgetNodes(
            listOf(FoodvisorObservedNode("760 / 2,000 kcal")),
        )
        assertNotNull(fraction)
        assertEquals(1240, fraction!!.remainingKcal)
        assertEquals(760, fraction.eatenKcal)
        assertEquals(2000, fraction.goalKcal)
    }

    @Test
    fun rejectsNoiseOnlyNodes() {
        val nodes = listOf(
            FoodvisorObservedNode("12:43", centerXFrac = 0.50f, centerYFrac = 0.20f, heightPx = 60),
            FoodvisorObservedNode("68%", centerXFrac = 0.50f, centerYFrac = 0.22f, heightPx = 60),
            FoodvisorObservedNode("120g", centerXFrac = 0.50f, centerYFrac = 0.24f, heightPx = 60),
            FoodvisorObservedNode("5,120 steps", centerXFrac = 0.50f, centerYFrac = 0.26f, heightPx = 60),
        )
        assertNull(FoodvisorCalorieParser.parseJournalNodes(nodes))
        assertNull(FoodvisorCalorieParser.parseWidgetNodes(nodes))
    }
}
