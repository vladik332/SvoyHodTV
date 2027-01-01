package ru.svoyhod

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class GameRulesTest {
    @Test fun showBoardHasTwentyFiveCellsAndThreeSecretEvents() {
        val board = GameRules.createBoard(1, GameMode.SHOW, Random(7))
        assertEquals(25, board.size)
        assertEquals(3, board.count { it.secretEvent != null })
        assertEquals(3, board.mapNotNull { it.secretEvent }.distinct().size)
        assertEquals((100..500 step 100).toList(), board.filter { it.key.themeIndex == 0 }.map { it.basePrice })
    }

    @Test fun controllerAdvancesThroughAllThreeRounds() {
        val match = MatchController(GameMode.CLASSIC, Random(11))
        match.start()
        for (round in 1..3) {
            assertEquals(round, match.roundNumber)
            assertEquals(MatchPhase.BOARD, match.phase)
            val cells = match.board()
            assertEquals(25, cells.size)
            cells.forEach { cell ->
                match.select(cell.key.themeIndex, cell.key.questionIndex)
                assertEquals(MatchPhase.QUESTION, match.phase)
                match.finishQuestion()
            }
            if (round < 3) {
                assertEquals(MatchPhase.INTERLUDE, match.phase)
                match.finishInterlude()
            } else {
                assertEquals(MatchPhase.FINAL, match.phase)
            }
        }
        match.beginFinal()
        assertEquals(MatchPhase.FINAL, match.phase)
    }

    @Test fun openedCellCannotBeSelectedAgain() {
        val match = MatchController(GameMode.CLASSIC, Random(3))
        match.start()
        match.select(0, 0)
        match.finishQuestion()
        try {
            match.select(0, 0)
            fail("Expected an already-opened cell to be rejected")
        } catch (_: IllegalStateException) {
            // Expected.
        }
    }

    @Test fun finalWagersResolveAgainstCorrectness() {
        val alice = PlayerStanding("alice", 700)
        val bob = PlayerStanding("bob", 500)
        val players = mapOf("alice" to alice, "bob" to bob)
        val final = FinalRoundState(mutableListOf("History", "Science"), listOf("alice", "bob"))
        final.eliminateTheme(0)
        final.setWager(alice, 300)
        final.setWager(bob, 200)
        final.submitAnswer("alice", true)
        final.submitAnswer("bob", false)
        final.resolve(players)
        assertEquals(1000, alice.score)
        assertEquals(300, bob.score)
        assertEquals("Science", final.selectedTheme)
    }

    @Test fun wagerCannotExceedCurrentScore() {
        val player = PlayerStanding("p1", 100)
        try {
            GameRules.applyWager(player, 101, true)
            fail("Expected invalid wager to be rejected")
        } catch (_: IllegalArgumentException) {
            assertEquals(100, player.score)
        }
    }
}
