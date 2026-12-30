package io.github.miniime.keyboard.engine

enum class KeyboardInputMode {
    JA_12KEY,
    JA_QWERTY,
    EN_QWERTY,
    NUMPAD,
    SYMBOLS
}

enum class FlickDirection {
    CENTER,
    LEFT,
    UP,
    RIGHT,
    DOWN
}

data class ProbableKey(
    val keyCode: Int,
    val probability: Double
)

data class CandidateItem(
    val id: Int,
    val value: String,
    val reading: String = "",
    val annotation: String = "",
    val isFromUserDictionary: Boolean = false,
    val isSynthetic: Boolean = false,
    val isTypingCorrection: Boolean = false
)

data class EngineResult(
    val preedit: String = "",
    val cursor: Int = 0,
    val committedText: String? = null,
    val committedCursorOffset: Int = 0,
    val candidates: List<CandidateItem> = emptyList(),
    val consumed: Boolean = false,
    val deletionRangeOffset: Int = 0,
    val deletionRangeLength: Int = 0,
    val isToggleable: Boolean = false
)

data class EngineStatus(
    val isNativeMozcActive: Boolean,
    val dataVersion: String,
    val fallbackReason: String? = null
)

data class UserDictWord(
    val reading: String,
    val word: String,
    val pos: String = "名詞",
    val comment: String = "",
    val applyToLiveConversion: Boolean = false
)
