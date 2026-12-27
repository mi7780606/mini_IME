package io.github.miniime.keyboard.engine

interface JapaneseConversionEngine {
    val status: EngineStatus

    fun initialize(): Boolean

    fun configureMode(
        mode: KeyboardInputMode,
        flickOnly: Boolean,
        incognito: Boolean,
        learningEnabled: Boolean = true,
        spatialTypoCorrectionEnabled: Boolean = true
    )

    /**
     * Input a Japanese character (from 12-key flick) or ASCII character (from QWERTY romaji).
     */
    fun inputText(
        text: String,
        isToggleTap: Boolean = false,
        keyCodeHint: Int? = null,
        precedingText: String = "",
        probableKeys: List<ProbableKey> = emptyList()
    ): EngineResult

    /**
     * Cycle dakuten/handakuten/small-kana on the character before cursor in preedit.
     */
    fun toggleKanaModifier(): EngineResult

    fun backspace(): EngineResult

    fun commitCandidate(candidateId: Int): EngineResult

    fun commitRaw(): EngineResult

    fun movePreeditCursor(delta: Int): EngineResult

    fun undo(): EngineResult

    fun stopKeyToggling()

    fun resetContext(): EngineResult

    fun requestZeroQuerySuggestions(precedingText: String): EngineResult

    fun syncUserDictionary(entries: List<UserDictWord>)

    fun deleteCandidateFromHistory(candidateId: Int): EngineResult

    fun addUserHistory(reading: String, value: String)

    fun clearUserHistory()

    fun syncData()

    fun shutdown()
}
