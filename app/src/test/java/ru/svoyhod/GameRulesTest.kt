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

    @Test fun secretEventCanOnlyBeConsumedOnce() {
        val match = MatchController(GameMode.SHOW, Random(19))
        match.start()
        val secret = match.board().first { it.secretEvent != null }
        match.select(secret.key.themeIndex, secret.key.questionIndex)
        assertEquals(secret.secretEvent, match.revealCurrentEvent())
        try {
            match.revealCurrentEvent()
            fail("Expected a secret event to be revealable only once")
        } catch (_: IllegalStateException) {
            // Expected.
        }
    }

    @Test fun noRiskAndWagerApplyTheirDistinctScoringRules() {
        val player = PlayerStanding("p1", 500)
        GameRules.applyNoRisk(player, 200, correct = false)
        assertEquals(500, player.score)
        GameRules.applyNoRisk(player, 200, correct = true)
        assertEquals(900, player.score)
        GameRules.applyWager(player, 300, correct = false)
        assertEquals(600, player.score)
    }

    @Test fun shieldBlocksOneTrapAndIsConsumed() {
        val player = PlayerStanding("p1", 800)
        GameRules.applySurprise(player, SurpriseEffect.SHIELD)
        GameRules.applySurprise(player, SurpriseEffect.TRAP, 300)
        assertEquals(800, player.score)
        assertFalse(player.shield)
        GameRules.applySurprise(player, SurpriseEffect.TRAP, 300)
        assertEquals(500, player.score)
    }

    @Test fun onlyPositiveScoresQualifyForFinal() {
        val players = listOf(
            PlayerStanding("first", 900),
            PlayerStanding("zero", 0),
            PlayerStanding("negative", -100),
            PlayerStanding("second", 300)
        )
        assertEquals(listOf("first", "second"), GameRules.eligibleForFinal(players).map { it.id })
    }

    @Test fun finalCannotAwardScoresTwice() {
        val player = PlayerStanding("p1", 500)
        val final = FinalRoundState(mutableListOf("Science"), listOf("p1"))
        final.setWager(player, 200)
        final.submitAnswer("p1", true)
        final.resolve(mapOf("p1" to player))
        assertEquals(700, player.score)
        try {
            final.resolve(mapOf("p1" to player))
            fail("Expected duplicate final settlement to be rejected")
        } catch (_: IllegalStateException) {
            assertEquals(700, player.score)
        }
    }

    @Test fun finalSettlementRequiresEveryParticipantRecord() {
        val alice = PlayerStanding("alice", 500)
        val bob = PlayerStanding("bob", 400)
        val final = FinalRoundState(mutableListOf("History"), listOf("alice", "bob"))
        final.setWager(alice, 100)
        final.setWager(bob, 100)
        final.submitAnswer("alice", true)
        final.submitAnswer("bob", false)
        try {
            final.resolve(mapOf("alice" to alice))
            fail("Expected missing participant to reject settlement")
        } catch (_: IllegalArgumentException) {
            assertEquals(500, alice.score)
            assertEquals(400, bob.score)
            assertFalse(final.resolved)
        }
    }

    @Test fun finalWagerCannotBeChangedAfterSubmission() {
        val player = PlayerStanding("p1", 500)
        val final = FinalRoundState(mutableListOf("History", "Science"), listOf("p1"))
        final.setWager(player, 200)
        try {
            final.setWager(player, 100)
            fail("Expected a locked final wager to reject changes")
        } catch (_: IllegalStateException) {
            assertEquals(200, final.wagers["p1"])
        }
    }

    @Test fun finalAnswerRequiresLockedWagerAndCannotBeChanged() {
        val player = PlayerStanding("p1", 500)
        val final = FinalRoundState(mutableListOf("History"), listOf("p1"))
        try {
            final.submitAnswer("p1", true)
            fail("Expected answer before wager to be rejected")
        } catch (_: IllegalArgumentException) {
            assertTrue(final.answers.isEmpty())
        }
        final.setWager(player, 250)
        final.submitAnswer("p1", true)
        try {
            final.submitAnswer("p1", false)
            fail("Expected duplicate final answer to be rejected")
        } catch (_: IllegalStateException) {
            assertEquals(true, final.answers["p1"])
        }
    }

    @Test fun finalRejectsWagersFromPlayersWhoDidNotQualify() {
        val player = PlayerStanding("late", 100)
        val final = FinalRoundState(mutableListOf("History"), listOf("winner"))
        try {
            final.setWager(player, 50)
            fail("Expected a non-finalist to be rejected")
        } catch (_: IllegalArgumentException) {
            assertTrue(final.wagers.isEmpty())
        }
    }

    @Test fun finalCannotEliminateThemeAfterWageringStarts() {
        val player = PlayerStanding("p1", 500)
        val final = FinalRoundState(mutableListOf("History", "Science"), listOf("p1"))
        final.setWager(player, 100)
        try {
            final.eliminateTheme(0)
            fail("Expected theme selection to lock once wagers begin")
        } catch (_: IllegalStateException) {
            assertEquals(listOf("History", "Science"), final.availableThemes)
        }
    }

}
