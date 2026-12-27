package io.github.miniime.keyboard.engine

import android.content.Context
import io.github.miniime.keyboard.data.LearnedConversionDao
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Coordinates upstream C++ Mozc (via MozcNativeEngine), automatic fallback Japanese engine,
 * offline English prediction/autocorrect engine, and Sweet IME / Meltype-style persistent
 * LearningEngine behind a single thread-safe facade.
 */
class InputEngineManager(
    context: Context,
    learnedConversionDao: LearnedConversionDao? = null
) {

    private val mozcNativeEngine = MozcNativeEngine(context.applicationContext)
    private var fallbackEngine: FallbackJapaneseEngine? = null
    val learningEngine = LearningEngine(dao = learnedConversionDao)
    val englishEngine = EnglishPredictionEngine(context.applicationContext).apply {
        suppressionPredicate = { word -> learningEngine.isSuppressed(word, word) }
    }

    @Volatile
    private var activeJapaneseEngine: JapaneseConversionEngine? = null

    @Volatile
    private var cachedUserDictionary: List<UserDictWord> = emptyList()

    private val _statusFlow = MutableStateFlow(mozcNativeEngine.status)
    val statusFlow: StateFlow<EngineStatus> = _statusFlow.asStateFlow()

    @Synchronized
    fun ensureInitialized(): EngineStatus {
        if (activeJapaneseEngine == null) {
            if (mozcNativeEngine.initialize()) {
                activeJapaneseEngine = mozcNativeEngine
            } else {
                val fb = FallbackJapaneseEngine(mozcNativeEngine.status.fallbackReason)
                fb.initialize()
                fallbackEngine = fb
                activeJapaneseEngine = fb
            }
            englishEngine.loadIfNeeded()
        }
        val current = status()
        _statusFlow.value = current
        return current
    }

    suspend fun loadPersistentLearning() {
        val enFreq = learningEngine.loadFromDatabase()
        englishEngine.restoreLearnedFrequencies(enFreq)
    }

    fun status(): EngineStatus {
        val engine = activeJapaneseEngine ?: return mozcNativeEngine.status
        return engine.status
    }

    fun isInitialized(): Boolean = activeJapaneseEngine != null

    fun japaneseOrNull(): JapaneseConversionEngine? = activeJapaneseEngine

    fun japanese(): JapaneseConversionEngine {
        activeJapaneseEngine?.let { return it }
        ensureInitialized()
        return activeJapaneseEngine!!
    }

    fun userDictionarySnapshot(): List<UserDictWord> = cachedUserDictionary

    fun syncUserDictionary(entries: List<UserDictWord>) {
        cachedUserDictionary = entries.toList()
        ensureInitialized()
        activeJapaneseEngine?.syncUserDictionary(entries)
    }

    fun forgetCandidate(
        reading: String,
        value: String,
        isEnglish: Boolean,
        mozcCandidateId: Int? = null,
        suppress: Boolean = true
    ): EngineResult? {
        val mozcResult = if (!isEnglish && mozcCandidateId != null) {
            activeJapaneseEngine?.deleteCandidateFromHistory(mozcCandidateId)
        } else {
            null
        }
        if (isEnglish) {
            englishEngine.removeLearnedWord(value)
        }
        learningEngine.forgetCandidate(
            reading = if (isEnglish) value else reading,
            value = value,
            language = if (isEnglish) LearningEngine.LANG_EN else LearningEngine.LANG_JA,
            suppress = suppress
        )
        return mozcResult
    }

    suspend fun deleteLearnedById(id: Long, reading: String, value: String, language: String) {
        learningEngine.deleteById(id, reading, value, language, suppress = true)
        if (language == LearningEngine.LANG_EN) {
            englishEngine.removeLearnedWord(value)
        }
    }

    suspend fun clearUserHistorySince(sinceEpochMs: Long) {
        val remainingEn = learningEngine.clearSince(sinceEpochMs)
        englishEngine.restoreLearnedFrequencies(remainingEn)
    }

    suspend fun clearAllUserHistory() {
        activeJapaneseEngine?.clearUserHistory()
        englishEngine.clearHistory()
        learningEngine.clearAll()
    }

    fun syncData() {
        activeJapaneseEngine?.syncData()
    }

    fun shutdown() {
        activeJapaneseEngine?.shutdown()
        activeJapaneseEngine = null
        _statusFlow.value = mozcNativeEngine.status
    }
}
