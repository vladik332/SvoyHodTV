package ru.svoyhod

import kotlin.random.Random

/**
 * Authoritative rules for a complete "Свой ход" match.
 * The TV process owns this state; phone clients must never submit score changes.
 */
enum class SecretEvent {
    CAT_IN_BAG, AUCTION, NO_RISK, WAGER, ALL_ANSWER, CLOSEST_NUMBER, SURPRISE
}

enum class GameMode { CLASSIC, SHOW, CHAOS }

data class RoundSpec(
    val number: Int,
    val themeCount: Int = 5,
    val questionsPerTheme: Int = 5,
    val basePrice: Int
) {
    val totalCells: Int get() = themeCount * questionsPerTheme
    fun price(level: Int): Int {
        require(level in 1..questionsPerTheme)
        return basePrice * level
    }
}

data class CellKey(val round: Int, val themeIndex: Int, val questionIndex: Int)

data class CellState(
    val key: CellKey,
    val basePrice: Int,
    val secretEvent: SecretEvent? = null,
    var opened: Boolean = false,
    var eventConsumed: Boolean = false
)

data class PlayerStanding(val id: String, var score: Int = 0, var shield: Boolean = false)

object GameRules {
    val rounds = listOf(
        RoundSpec(1, basePrice = 100),
        RoundSpec(2, basePrice = 200),
        RoundSpec(3, basePrice = 300)
    )
    const val FINAL_THEME_COUNT = 10
    const val INTERLUDE_QUESTION_COUNT = 4

    fun createBoard(round: Int, mode: GameMode = GameMode.SHOW, random: Random = Random.Default): List<CellState> {
        val spec = rounds.firstOrNull { it.number == round } ?: error("Раунд должен быть от 1 до 3")
        val keys = (0 until spec.themeCount).flatMap { theme ->
            (0 until spec.questionsPerTheme).map { question ->
                CellKey(round, theme, question)
            }
        }
        val events = when (mode) {
            GameMode.CLASSIC -> emptyList()
            GameMode.SHOW -> listOf(
                SecretEvent.CAT_IN_BAG, SecretEvent.AUCTION, SecretEvent.NO_RISK,
                SecretEvent.WAGER, SecretEvent.ALL_ANSWER, SecretEvent.CLOSEST_NUMBER,
                SecretEvent.SURPRISE
            ).shuffled(random).take(3)
            GameMode.CHAOS -> List(3) { SecretEvent.entries.random(random) }
        }
        val eventCells = keys.shuffled(random).take(events.size).zip(events).toMap()
        return keys.map { key ->
            CellState(key, spec.price(key.questionIndex + 1), eventCells[key])
        }
    }

    fun openCell(cell: CellState): SecretEvent? {
        check(!cell.opened) { "Клетка уже открыта" }
        cell.opened = true
        return cell.secretEvent
    }

    fun consumeEvent(cell: CellState) {
        check(cell.opened) { "Сначала откройте клетку" }
        check(!cell.eventConsumed) { "Событие уже использовано" }
        cell.eventConsumed = true
    }

    fun award(standing: PlayerStanding, amount: Int) {
        standing.score += amount
    }

    fun applyNoRisk(standing: PlayerStanding, basePrice: Int, correct: Boolean) {
        if (correct) award(standing, basePrice * 2)
    }

    fun applyWager(standing: PlayerStanding, wager: Int, correct: Boolean) {
        require(wager >= 0 && wager <= standing.score) { "Ставка вне допустимого диапазона" }
        standing.score += if (correct) wager else -wager
    }

    fun applySurprise(standing: PlayerStanding, effect: SurpriseEffect, amount: Int = 0) {
        when (effect) {
            SurpriseEffect.GIFT -> award(standing, amount.coerceAtLeast(100))
            SurpriseEffect.TRAP -> if (standing.shield) standing.shield = false else standing.score -= amount.coerceAtLeast(100)
            SurpriseEffect.SHIELD -> standing.shield = true
        }
    }

    fun eligibleForFinal(players: List<PlayerStanding>): List<PlayerStanding> =
        players.filter { it.score > 0 }.sortedByDescending { it.score }

    fun validateFinalWager(standing: PlayerStanding, wager: Int) {
        require(standing.score > 0) { "Игрок не прошёл в финал" }
        require(wager in 0..standing.score) { "Ставка должна быть от 0 до текущего счёта" }
    }
}

enum class SurpriseEffect { GIFT, TRAP, SHIELD }


/** State for the final: themes are eliminated in order until one remains. */
data class FinalRoundState(
    val availableThemes: MutableList<String>,
    val participants: List<String>,
    val wagers: MutableMap<String, Int> = linkedMapOf(),
    val answers: MutableMap<String, Boolean> = linkedMapOf()
) {
    var resolved: Boolean = false
        private set
    val selectedTheme: String? get() = availableThemes.singleOrNull()
    fun eliminateTheme(index: Int) {
        check(!resolved) { "Финал уже завершён" }
        check(wagers.isEmpty()) { "После начала ставок менять тему нельзя" }
        check(availableThemes.size > 1) { "Тема финала уже определена" }
        require(index in availableThemes.indices) { "Неверный номер темы" }
        availableThemes.removeAt(index)
    }
    fun setWager(player: PlayerStanding, wager: Int) {
        check(!resolved) { "Финал уже завершён" }
        require(player.id in participants) { "Игрок не участвует в финале" }
        check(player.id !in wagers) { "Ставка уже зафиксирована" }
        GameRules.validateFinalWager(player, wager)
        wagers[player.id] = wager
    }
    fun submitAnswer(playerId: String, correct: Boolean) {
        check(!resolved) { "Финал уже завершён" }
        require(selectedTheme != null) { "Сначала выберите тему финала" }
        require(playerId in participants) { "Игрок не участвует в финале" }
        require(playerId in wagers) { "Сначала зафиксируйте ставку" }
        check(playerId !in answers) { "Ответ уже зафиксирован" }
        answers[playerId] = correct
    }
    fun resolve(players: Map<String, PlayerStanding>) {
        check(!resolved) { "Результаты финала уже начислены" }
        require(selectedTheme != null) { "Тема финала не выбрана" }
        require(wagers.keys.containsAll(participants)) { "Не все ставки зафиксированы" }
        require(answers.keys.containsAll(participants)) { "Не все ответы зафиксированы" }
        require(participants.all { players.containsKey(it) }) { "Не найден участник финала" }
        participants.forEach { id ->
            val player = players.getValue(id)
            val wager = wagers.getValue(id)
            player.score += if (answers[id] == true) wager else -wager
        }
        resolved = true
    }
}

/** Four quick questions after rounds one and two. */
fun interludeBonus(baseBonus: Int = 200): Int {
    require(baseBonus > 0)
    return baseBonus
}


/**
 * Match progression controller. A round cannot advance until all 25 cells
 * have been opened; a cell can only be selected once.
 */
class MatchController(
    val mode: GameMode = GameMode.SHOW,
    private val random: Random = Random.Default
) {
    var roundNumber: Int = 1
        private set
    var phase: MatchPhase = MatchPhase.LOBBY
        private set
    private var cells: List<CellState> = emptyList()
    private var current: CellState? = null

    fun start() {
        check(phase == MatchPhase.LOBBY || phase == MatchPhase.INTERLUDE)
        cells = GameRules.createBoard(roundNumber, mode, random)
        current = null
        phase = MatchPhase.BOARD
    }

    fun board(): List<CellState> = cells.toList()

    fun select(themeIndex: Int, questionIndex: Int): CellState {
        check(phase == MatchPhase.BOARD) { "Сейчас нельзя выбирать клетку" }
        val cell = cells.firstOrNull {
            it.key.themeIndex == themeIndex && it.key.questionIndex == questionIndex
        } ?: error("Клетка не найдена")
        check(!cell.opened) { "Клетка уже сыграна" }
        cell.opened = true
        current = cell
        phase = MatchPhase.QUESTION
        return cell
    }

    fun revealCurrentEvent(): SecretEvent? {
        check(phase == MatchPhase.QUESTION) { "Нет активного вопроса" }
        val cell = current ?: error("Нет выбранной клетки")
        check(!cell.eventConsumed) { "Событие уже раскрыто" }
        cell.eventConsumed = true
        return cell.secretEvent
    }

    fun finishQuestion() {
        check(phase == MatchPhase.QUESTION || phase == MatchPhase.EVENT)
        current = null
        phase = if (cells.all { it.opened }) {
            if (roundNumber < 3) MatchPhase.INTERLUDE else MatchPhase.FINAL
        } else MatchPhase.BOARD
    }

    fun finishInterlude() {
        check(phase == MatchPhase.INTERLUDE)
        roundNumber += 1
        start()
    }

    fun beginFinal() {
        check(phase == MatchPhase.FINAL)
    }

    fun markEventPhase() {
        check(phase == MatchPhase.QUESTION)
        phase = MatchPhase.EVENT
    }
}

enum class MatchPhase { LOBBY, BOARD, QUESTION, EVENT, INTERLUDE, FINAL, COMPLETE }
