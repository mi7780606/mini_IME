package io.github.miniime.keyboard.engine

import android.content.Context
import android.util.Log
import com.google.android.apps.inputmethod.libs.mozc.session.MozcJni
import org.mozc.android.inputmethod.japanese.protobuf.ProtoCandidateWindow
import org.mozc.android.inputmethod.japanese.protobuf.ProtoCommands
import org.mozc.android.inputmethod.japanese.protobuf.ProtoConfig
import org.mozc.android.inputmethod.japanese.protobuf.ProtoUserDictionaryStorage
import java.io.File
import java.io.FileOutputStream

/**
 * Upstream C++ Mozc conversion engine wired over JNI + Protocol Buffers (protobuf-javalite).
 * Expects libmozc.so in jniLibs/arm64-v8a/ and mozc.data in assets/mozc.data.
 */
class MozcNativeEngine(
    private val context: Context
) : JapaneseConversionEngine {

    companion object {
        private const val TAG = "MiniIme.MozcNative"
        private const val ASSET_DATA_NAME = "mozc.data"
        private const val PROFILE_DIR_NAME = "mozc_profile"
        private const val USER_DICT_FILENAME = "user_dictionary.db"
    }

    private val mozcLock = Any()

    private var sessionId: Long = 0L
    private var currentMode: KeyboardInputMode = KeyboardInputMode.JA_12KEY
    private var currentFlickOnly: Boolean = false
    private var currentIncognito: Boolean = false
    private var currentLearningEnabled: Boolean = true
    private var currentSpatialTypoEnabled: Boolean = true
    private var configuredOnce: Boolean = false
    @Volatile
    private var initialized: Boolean = false
    @Volatile
    private var fallbackReason: String? = null
    private var lastPreedit: String = ""
    private var lastCursor: Int = 0

    override val status: EngineStatus
        get() = EngineStatus(
            isNativeMozcActive = initialized && MozcJni.isInitialized(),
            dataVersion = MozcJni.safeGetDataVersion(),
            fallbackReason = fallbackReason
        )

    private fun profileDir(): File = File(context.filesDir, PROFILE_DIR_NAME).apply { mkdirs() }

    private fun extractMozcDataIfPresent(): File? {
        val hasAsset = try {
            context.assets.list("")?.contains(ASSET_DATA_NAME) == true
        } catch (_: Throwable) {
            false
        }
        if (!hasAsset) {
            fallbackReason = "assets/mozc.data 未配置（scripts/build_mozc.sh または GitHub Actions で生成可能）"
            return null
        }
        val destDir = File(context.filesDir, "mozc_data").apply { mkdirs() }
        val destFile = File(destDir, ASSET_DATA_NAME)
        val assetSize = try {
            context.assets.openFd(ASSET_DATA_NAME).use { it.length }
        } catch (_: Throwable) {
            -1L
        }
        if (!destFile.exists() || (assetSize > 0 && destFile.length() != assetSize)) {
            val tmpFile = File(destDir, "$ASSET_DATA_NAME.tmp")
            var succeeded = false
            try {
                context.assets.open(ASSET_DATA_NAME).use { input ->
                    FileOutputStream(tmpFile).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                        output.fd.sync()
                    }
                }
                if (destFile.exists()) {
                    destFile.delete()
                }
                if (!tmpFile.renameTo(destFile)) {
                    tmpFile.copyTo(destFile, overwrite = true)
                    tmpFile.delete()
                }
                succeeded = true
            } finally {
                if (!succeeded && tmpFile.exists()) {
                    runCatching { tmpFile.delete() }
                }
            }
        }
        return destFile
    }

    override fun initialize(): Boolean = synchronized(mozcLock) {
        if (initialized && sessionId != 0L) return@synchronized true
        val dataFile = extractMozcDataIfPresent()
        val dataPath = dataFile?.absolutePath
        val loaded = MozcJni.load(profileDir().absolutePath, dataPath)
        if (!loaded) {
            fallbackReason = MozcJni.getLastError()
                ?: "libmozc.so 未配置（scripts/build_mozc.sh または GitHub Actions で生成可能）"
            initialized = false
            return@synchronized false
        }

        // Create Mozc session
        val createOutput = evalInput(
            ProtoCommands.Input.newBuilder()
                .setType(ProtoCommands.Input.CommandType.CREATE_SESSION)
                .setCapability(
                    ProtoCommands.Capability.newBuilder()
                        .setTextDeletion(ProtoCommands.Capability.TextDeletionCapabilityType.DELETE_PRECEDING_TEXT)
                )
                .build()
        )
        if (createOutput == null || createOutput.errorCode != ProtoCommands.Output.ErrorCode.SESSION_SUCCESS) {
            fallbackReason = "Mozc CREATE_SESSION failed"
            initialized = false
            return@synchronized false
        }
        sessionId = createOutput.id

        // Enable Gboard-equivalent Mozc typing correction, dakuten/small-kana tolerance,
        // spelling correction, and emoji conversion via SET_CONFIG (defaults are false in Mozc Config!).
        evalInput(
            ProtoCommands.Input.newBuilder()
                .setType(ProtoCommands.Input.CommandType.SET_CONFIG)
                .setId(sessionId)
                .setConfig(
                    ProtoConfig.Config.newBuilder()
                        .setUseTypingCorrection(true)
                        .setUseKanaModifierInsensitiveConversion(true)
                        .setUseSpellingCorrection(true)
                        .setUseEmojiConversion(true)
                        .setUseHistorySuggest(true)
                        .setUseDictionarySuggest(true)
                        .setUseRealtimeConversion(true)
                        .build()
                )
                .build()
        )

        // Turn on Hiragana IME mode
        evalSessionCommand(
            ProtoCommands.SessionCommand.newBuilder()
                .setType(ProtoCommands.SessionCommand.CommandType.TURN_ON_IME)
                .setCompositionMode(ProtoCommands.CompositionMode.HIRAGANA)
                .build()
        )
        initialized = true
        configuredOnce = false
        fallbackReason = if (dataFile == null) {
            "mozc.data 未配置のため最小辞書で稼働中"
        } else {
            null
        }
        configureMode(
            currentMode,
            currentFlickOnly,
            currentIncognito,
            currentLearningEnabled,
            currentSpatialTypoEnabled
        )
        true
    }

    private var lastConfigIncognito: Boolean? = null
    private var lastConfigLearning: Boolean? = null
    private var lastRequestJaMode: KeyboardInputMode? = null
    private var lastRequestFlickOnly: Boolean? = null
    private var lastRequestIncognito: Boolean? = null
    private var lastRequestSpatialTypo: Boolean? = null

    override fun configureMode(
        mode: KeyboardInputMode,
        flickOnly: Boolean,
        incognito: Boolean,
        learningEnabled: Boolean,
        spatialTypoCorrectionEnabled: Boolean
    ) = synchronized(mozcLock) {
        currentMode = mode
        currentFlickOnly = flickOnly
        currentIncognito = incognito
        currentLearningEnabled = learningEnabled
        currentSpatialTypoEnabled = spatialTypoCorrectionEnabled
        if (!initialized || sessionId == 0L) return@synchronized

        val needConfig = !configuredOnce ||
            lastConfigIncognito != incognito ||
            lastConfigLearning != learningEnabled

        val isJapaneseMode = mode == KeyboardInputMode.JA_12KEY || mode == KeyboardInputMode.JA_QWERTY
        val needRequest = isJapaneseMode && (
            !configuredOnce ||
                lastRequestJaMode != mode ||
                lastRequestFlickOnly != flickOnly ||
                lastRequestIncognito != incognito ||
                lastRequestSpatialTypo != spatialTypoCorrectionEnabled
            )

        if (!needConfig && !needRequest) return@synchronized
        configuredOnce = true

        if (needConfig) {
            lastConfigIncognito = incognito
            lastConfigLearning = learningEnabled
            val historyLevel = when {
                incognito -> ProtoConfig.Config.HistoryLearningLevel.NO_HISTORY
                !learningEnabled -> ProtoConfig.Config.HistoryLearningLevel.READ_ONLY
                else -> ProtoConfig.Config.HistoryLearningLevel.DEFAULT_HISTORY
            }
            evalInput(
                ProtoCommands.Input.newBuilder()
                    .setType(ProtoCommands.Input.CommandType.SET_CONFIG)
                    .setId(sessionId)
                    .setConfig(
                        ProtoConfig.Config.newBuilder()
                            .setUseTypingCorrection(true)
                            .setUseKanaModifierInsensitiveConversion(true)
                            .setUseSpellingCorrection(true)
                            .setUseEmojiConversion(true)
                            .setUseHistorySuggest(!incognito)
                            .setUseDictionarySuggest(true)
                            .setUseRealtimeConversion(true)
                            .setIncognitoMode(incognito)
                            .setHistoryLearningLevel(historyLevel)
                            .build()
                    )
                    .build()
            )
        }

        if (needRequest) {
            lastRequestJaMode = mode
            lastRequestFlickOnly = flickOnly
            lastRequestIncognito = incognito
            lastRequestSpatialTypo = spatialTypoCorrectionEnabled
            val table = when (mode) {
                KeyboardInputMode.JA_12KEY -> if (flickOnly) {
                    ProtoCommands.Request.SpecialRomanjiTable.FLICK_TO_HIRAGANA
                } else {
                    ProtoCommands.Request.SpecialRomanjiTable.TOGGLE_FLICK_TO_HIRAGANA
                }
                KeyboardInputMode.JA_QWERTY -> ProtoCommands.Request.SpecialRomanjiTable.QWERTY_MOBILE_TO_HIRAGANA
                else -> ProtoCommands.Request.SpecialRomanjiTable.QWERTY_MOBILE_TO_HALFWIDTHASCII
            }

            val request = ProtoCommands.Request.newBuilder()
                .setMixedConversion(true)
                .setZeroQuerySuggestion(true)
                .setAutoPartialSuggestion(true)
                .setUpdateInputModeFromSurroundingText(false)
                .setSpecialRomanjiTable(table)
                .setSpaceOnAlphanumeric(ProtoCommands.Request.SpaceOnAlphanumeric.COMMIT)
                .setEmojiRewriterCapability(ProtoCommands.Request.RewriterCapability.ALL_VALUE)
                .addAllAdditionalRenderableCharacterGroups(
                    listOf(
                        ProtoCommands.Request.AdditionalRenderableCharacterGroup.EMOJI_12_1,
                        ProtoCommands.Request.AdditionalRenderableCharacterGroup.EMOJI_13_0,
                        ProtoCommands.Request.AdditionalRenderableCharacterGroup.EMOJI_13_1,
                        ProtoCommands.Request.AdditionalRenderableCharacterGroup.EMOJI_14_0,
                        ProtoCommands.Request.AdditionalRenderableCharacterGroup.EMOJI_15_0,
                        ProtoCommands.Request.AdditionalRenderableCharacterGroup.EMOJI_15_1,
                        ProtoCommands.Request.AdditionalRenderableCharacterGroup.EMOJI_16_0
                    )
                )
                .setKanaModifierInsensitiveConversion(true)
                .setDecoderExperimentParams(
                    ProtoCommands.DecoderExperimentParams.newBuilder()
                        .setTypingCorrectionApplyUserHistorySize(if (spatialTypoCorrectionEnabled) 3 else 0)
                        .build()
                )
                .setLanguageAwareInput(
                    if (mode == KeyboardInputMode.JA_QWERTY) {
                        ProtoCommands.Request.LanguageAwareInputBehavior.LANGUAGE_AWARE_SUGGESTION
                    } else {
                        ProtoCommands.Request.LanguageAwareInputBehavior.NO_LANGUAGE_AWARE_INPUT
                    }
                )
                .setIsIncognitoMode(incognito)
                .setCandidatesSizeLimit(40)
                .build()

            evalInput(
                ProtoCommands.Input.newBuilder()
                    .setType(ProtoCommands.Input.CommandType.SET_REQUEST)
                    .setId(sessionId)
                    .setRequest(request)
                    .build()
            )
        }
    }

    override fun inputText(
        text: String,
        isToggleTap: Boolean,
        keyCodeHint: Int?,
        precedingText: String,
        probableKeys: List<ProbableKey>
    ): EngineResult = synchronized(mozcLock) {
        if (!initialized) return@synchronized EngineResult()
        val keyBuilder = ProtoCommands.KeyEvent.newBuilder()
            .setActivated(true)
            .setMode(ProtoCommands.CompositionMode.HIRAGANA)
            .setTimestampMsec(System.currentTimeMillis())

        if (currentMode == KeyboardInputMode.JA_12KEY && keyCodeHint != null) {
            // Always send official Mozc 12-key ASCII keycodes (for both taps & flicks)
            // so Mozc's toggle_flick-hiragana.tsv & flick-hiragana.tsv maintain proper
            // {*}/{?} composer state and natively handle dakuten/handakuten/small-kana (*).
            keyBuilder.setKeyCode(keyCodeHint)
        } else if (currentMode == KeyboardInputMode.JA_QWERTY && text.length == 1 && text[0].code in 0x20..0x7E) {
            keyBuilder.setKeyCode(text[0].code)
        } else {
            keyBuilder.setKeyString(text)
            keyBuilder.setInputStyle(ProtoCommands.KeyEvent.InputStyle.FOLLOW_MODE)
        }

        if (currentSpatialTypoEnabled && probableKeys.isNotEmpty() &&
            (currentMode == KeyboardInputMode.JA_12KEY || currentMode == KeyboardInputMode.JA_QWERTY)
        ) {
            for (pk in probableKeys) {
                if (pk.keyCode > 0 && pk.probability > 0.0) {
                    keyBuilder.addProbableKeyEvent(
                        ProtoCommands.KeyEvent.ProbableKeyEvent.newBuilder()
                            .setKeyCode(pk.keyCode)
                            .setProbability(pk.probability.coerceIn(0.01, 0.99))
                    )
                }
            }
        }

        val safeContext = if (precedingText.isNotEmpty() && !currentIncognito) {
            ZenzaiPromptFormatter.takeLastSurrogateSafe(precedingText, 64)
        } else {
            ""
        }
        val input = ProtoCommands.Input.newBuilder()
            .setType(ProtoCommands.Input.CommandType.SEND_KEY)
            .setId(sessionId)
            .setKey(keyBuilder)
            .setContext(buildContext(safeContext))
            .build()
        parseOutput(evalInput(input))
    }

    override fun toggleKanaModifier(): EngineResult = synchronized(mozcLock) {
        if (!initialized) return@synchronized EngineResult()
        val prevPreedit = lastPreedit
        val prevCursor = lastCursor
        val keyEvent = ProtoCommands.KeyEvent.newBuilder()
            .setKeyCode('*'.code)
            .setActivated(true)
            .setMode(ProtoCommands.CompositionMode.HIRAGANA)
            .setTimestampMsec(System.currentTimeMillis())
            .build()
        val input = ProtoCommands.Input.newBuilder()
            .setType(ProtoCommands.Input.CommandType.SEND_KEY)
            .setId(sessionId)
            .setKey(keyEvent)
            .setContext(buildContext())
            .build()
        val result = parseOutput(evalInput(input))

        // Guard 1: if '*' was ever emitted literally, remove it and toggle the preceding kana cleanly
        val cursorPos = result.cursor.coerceIn(0, result.preedit.length)
        if (cursorPos > 0 && result.preedit[cursorPos - 1] == '*') {
            val cleaned = backspace()
            return@synchronized fallbackToggleCharBeforeCursor(cleaned)
        }

        // Guard 2: if preedit did not change (e.g. cursor moved back onto an earlier closed chunk),
        // toggle a modifiable kana immediately before the cursor cleanly
        if (result.preedit == prevPreedit && prevCursor > 0 && prevCursor <= prevPreedit.length) {
            val targetChar = prevPreedit[prevCursor - 1]
            if (FlickAndRomajiTables.toggleKanaModifier(targetChar) != null) {
                return@synchronized fallbackToggleCharBeforeCursor(result)
            }
        }
        result
    }

    private fun fallbackToggleCharBeforeCursor(current: EngineResult): EngineResult {
        val cPos = current.cursor.coerceIn(0, current.preedit.length)
        if (cPos <= 0) return current
        val targetChar = current.preedit[cPos - 1]
        val toggled = FlickAndRomajiTables.toggleKanaModifier(targetChar) ?: return current
        backspace()
        return inputText(toggled.toString(), isToggleTap = false, keyCodeHint = null)
    }

    override fun backspace(): EngineResult = synchronized(mozcLock) {
        if (!initialized) return@synchronized EngineResult()
        sendSpecialKey(ProtoCommands.KeyEvent.SpecialKey.BACKSPACE)
    }

    override fun commitCandidate(candidateId: Int): EngineResult = synchronized(mozcLock) {
        if (!initialized) return@synchronized EngineResult()
        val output = evalSessionCommand(
            ProtoCommands.SessionCommand.newBuilder()
                .setType(ProtoCommands.SessionCommand.CommandType.SUBMIT_CANDIDATE)
                .setId(candidateId)
                .build()
        )
        parseOutput(output)
    }

    override fun commitRaw(): EngineResult = synchronized(mozcLock) {
        if (!initialized) return@synchronized EngineResult()
        // Use SUBMIT (equivalent to Enter) to commit the composed Hiragana text as-is.
        // Never use COMMIT_RAW_TEXT here because 12-key flick sends ASCII keycodes ($, ;, |, etc.).
        val output = evalSessionCommand(
            ProtoCommands.SessionCommand.newBuilder()
                .setType(ProtoCommands.SessionCommand.CommandType.SUBMIT)
                .build()
        )
        parseOutput(output)
    }

    override fun movePreeditCursor(delta: Int): EngineResult = synchronized(mozcLock) {
        if (!initialized) return@synchronized EngineResult()
        val special = if (delta < 0) {
            ProtoCommands.KeyEvent.SpecialKey.LEFT
        } else {
            ProtoCommands.KeyEvent.SpecialKey.RIGHT
        }
        sendSpecialKey(special)
    }

    override fun undo(): EngineResult = synchronized(mozcLock) {
        if (!initialized) return@synchronized EngineResult()
        val output = evalSessionCommand(
            ProtoCommands.SessionCommand.newBuilder()
                .setType(ProtoCommands.SessionCommand.CommandType.UNDO_OR_REWIND)
                .build()
        )
        parseOutput(output)
    }

    override fun stopKeyToggling() = synchronized(mozcLock) {
        if (!initialized) return@synchronized
        evalSessionCommand(
            ProtoCommands.SessionCommand.newBuilder()
                .setType(ProtoCommands.SessionCommand.CommandType.STOP_KEY_TOGGLING)
                .build()
        )
        Unit
    }

    override fun resetContext(): EngineResult = synchronized(mozcLock) {
        if (!initialized) return@synchronized EngineResult()
        val output = evalSessionCommand(
            ProtoCommands.SessionCommand.newBuilder()
                .setType(ProtoCommands.SessionCommand.CommandType.RESET_CONTEXT)
                .build()
        )
        parseOutput(output)
    }

    override fun requestZeroQuerySuggestions(precedingText: String): EngineResult = synchronized(mozcLock) {
        if (!initialized || currentIncognito) return@synchronized EngineResult()
        val input = ProtoCommands.Input.newBuilder()
            .setType(ProtoCommands.Input.CommandType.SEND_COMMAND)
            .setId(sessionId)
            .setCommand(
                ProtoCommands.SessionCommand.newBuilder()
                    .setType(ProtoCommands.SessionCommand.CommandType.REQUEST_NWP)
            )
            .setContext(
                buildContext(ZenzaiPromptFormatter.takeLastSurrogateSafe(precedingText, 64))
            )
            .build()
        parseOutput(evalInput(input))
    }

    override fun syncUserDictionary(entries: List<UserDictWord>) {
        if (!initialized) return
        // Build protobuf and write + fsync temp file OUTSIDE mozcLock so Main-thread typing never stalls on flash I/O
        val dir = profileDir()
        val targetFile = File(dir, USER_DICT_FILENAME)
        val tmpFile = File(dir, "$USER_DICT_FILENAME.${System.nanoTime()}.tmp")
        var moved = false
        try {
            val dictBuilder = ProtoUserDictionaryStorage.UserDictionary.newBuilder()
                .setId(1L)
                .setName("Mini IME User Dictionary")
            for (word in entries) {
                val key = io.github.miniime.keyboard.data.TsvDictionaryCodec.normalizeReading(word.reading)
                val value = word.word.trim()
                if (key.isEmpty() || value.isEmpty()) continue
                val mappedPos = mapPosType(word.pos)
                // Critical Mozc guard: 1-char user dictionary entries registered as NOUN hijack
                // Viterbi lattice conversion and partial suggestions on every longer word starting
                // with that kana (e.g. "く" hijacking "くりすますぷれぜんと"). Syncing 1-char entries
                // as SUGGESTION_ONLY prevents lattice splitting while exact-match still works!
                val effectivePos = if (key.length == 1 && mappedPos != ProtoUserDictionaryStorage.UserDictionary.PosType.SUPPRESSION_WORD) {
                    ProtoUserDictionaryStorage.UserDictionary.PosType.SUGGESTION_ONLY
                } else {
                    mappedPos
                }
                dictBuilder.addEntries(
                    ProtoUserDictionaryStorage.UserDictionary.Entry.newBuilder()
                        .setKey(key)
                        .setValue(value)
                        .setPos(effectivePos)
                        .setComment(word.comment)
                )
            }
            val storage = ProtoUserDictionaryStorage.UserDictionaryStorage.newBuilder()
                .setVersion(1)
                .addDictionaries(dictBuilder)
                .build()
            FileOutputStream(tmpFile).use { out ->
                storage.writeTo(out)
                out.fd.sync()
            }

            synchronized(mozcLock) {
                if (!initialized) return
                if (targetFile.exists()) {
                    targetFile.delete()
                }
                if (!tmpFile.renameTo(targetFile)) {
                    tmpFile.copyTo(targetFile, overwrite = true)
                    tmpFile.delete()
                }
                moved = true
                evalInput(
                    ProtoCommands.Input.newBuilder()
                        .setType(ProtoCommands.Input.CommandType.RELOAD_AND_WAIT)
                        .setId(sessionId)
                        .build()
                )
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to sync Mozc user dictionary", t)
        } finally {
            if (!moved && tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }

    override fun deleteCandidateFromHistory(candidateId: Int): EngineResult = synchronized(mozcLock) {
        if (!initialized) return@synchronized EngineResult()
        val output = evalSessionCommand(
            ProtoCommands.SessionCommand.newBuilder()
                .setType(ProtoCommands.SessionCommand.CommandType.DELETE_CANDIDATE_FROM_HISTORY)
                .setId(candidateId)
                .build()
        )
        parseOutput(output)
    }

    override fun addUserHistory(reading: String, value: String) = synchronized(mozcLock) {
        if (!initialized || currentIncognito || !currentLearningEnabled) return@synchronized
        val k = reading.trim()
        val v = value.trim()
        if (k.isEmpty() || v.isEmpty()) return@synchronized
        evalInput(
            ProtoCommands.Input.newBuilder()
                .setType(ProtoCommands.Input.CommandType.ADD_USER_HISTORY)
                .setId(sessionId)
                .setUserHistoryData(
                    ProtoCommands.UserHistoryData.newBuilder()
                        .setKey(k)
                        .setValue(v)
                        .build()
                )
                .build()
        )
        Unit
    }

    override fun clearUserHistory() = synchronized(mozcLock) {
        if (!initialized) return@synchronized
        evalInput(
            ProtoCommands.Input.newBuilder()
                .setType(ProtoCommands.Input.CommandType.CLEAR_USER_HISTORY)
                .setId(sessionId)
                .build()
        )
        evalInput(
            ProtoCommands.Input.newBuilder()
                .setType(ProtoCommands.Input.CommandType.CLEAR_USER_PREDICTION)
                .setId(sessionId)
                .build()
        )
        Unit
    }

    override fun syncData() = synchronized(mozcLock) {
        if (!initialized) return@synchronized
        evalInput(
            ProtoCommands.Input.newBuilder()
                .setType(ProtoCommands.Input.CommandType.SYNC_DATA)
                .setId(sessionId)
                .build()
        )
        Unit
    }

    override fun shutdown() = synchronized(mozcLock) {
        if (!initialized || sessionId == 0L) return@synchronized
        syncData()
        evalInput(
            ProtoCommands.Input.newBuilder()
                .setType(ProtoCommands.Input.CommandType.DELETE_SESSION)
                .setId(sessionId)
                .build()
        )
        sessionId = 0L
        initialized = false
        configuredOnce = false
    }

    private fun sendSpecialKey(specialKey: ProtoCommands.KeyEvent.SpecialKey): EngineResult {
        val input = ProtoCommands.Input.newBuilder()
            .setType(ProtoCommands.Input.CommandType.SEND_KEY)
            .setId(sessionId)
            .setKey(
                ProtoCommands.KeyEvent.newBuilder()
                    .setSpecialKey(specialKey)
                    .setActivated(true)
                    .setTimestampMsec(System.currentTimeMillis())
            )
            .setContext(buildContext())
            .build()
        return parseOutput(evalInput(input))
    }

    private fun evalSessionCommand(sessionCommand: ProtoCommands.SessionCommand): ProtoCommands.Output? {
        val input = ProtoCommands.Input.newBuilder()
            .setType(ProtoCommands.Input.CommandType.SEND_COMMAND)
            .setId(sessionId)
            .setCommand(sessionCommand)
            .setContext(buildContext())
            .build()
        return evalInput(input)
    }

    private fun buildContext(preceding: String = ""): ProtoCommands.Context {
        val historyLevel = when {
            currentIncognito -> ProtoConfig.Config.HistoryLearningLevel.NO_HISTORY
            !currentLearningEnabled -> ProtoConfig.Config.HistoryLearningLevel.READ_ONLY
            else -> ProtoConfig.Config.HistoryLearningLevel.DEFAULT_HISTORY
        }
        val builder = ProtoCommands.Context.newBuilder()
            .setInputFieldType(
                if (currentIncognito) {
                    ProtoCommands.Context.InputFieldType.PASSWORD
                } else {
                    ProtoCommands.Context.InputFieldType.NORMAL
                }
            )
            .setHistoryLearningLevel(historyLevel)
        if (preceding.isNotEmpty()) {
            builder.setPrecedingText(preceding)
        }
        return builder.build()
    }

    private fun evalInput(input: ProtoCommands.Input): ProtoCommands.Output? {
        if (!MozcJni.isInitialized()) return null
        return try {
            val command = ProtoCommands.Command.newBuilder()
                .setInput(input)
                .build()
            val responseBytes = MozcJni.evalCommand(command.toByteArray()) ?: return null
            val parsed = ProtoCommands.Command.parseFrom(responseBytes)
            if (parsed.hasOutput()) parsed.output else null
        } catch (t: Throwable) {
            Log.e(TAG, "Mozc evalCommand error", t)
            null
        }
    }

    private fun parseOutput(output: ProtoCommands.Output?): EngineResult {
        if (output == null) return EngineResult()

        val committed = if (output.hasResult() && output.result.type == ProtoCommands.Result.ResultType.STRING) {
            output.result.value
        } else {
            null
        }
        val committedCursorOffset = if (output.hasResult() && output.result.hasCursorOffset()) {
            output.result.cursorOffset
        } else {
            0
        }

        val preeditText = if (output.hasPreedit()) {
            output.preedit.segmentList.joinToString("") { it.value }
        } else {
            ""
        }
        val cursor = if (output.hasPreedit()) output.preedit.cursor else 0
        val isToggleable = if (output.hasPreedit()) output.preedit.isToggleable else false

        val candidates = mutableListOf<CandidateItem>()
        if (output.hasAllCandidateWords() && output.allCandidateWords.candidatesCount > 0) {
            for (word in output.allCandidateWords.candidatesList) {
                candidates += CandidateItem(
                    id = word.id,
                    value = word.value,
                    reading = word.key,
                    annotation = if (word.hasAnnotation()) word.annotation.description else "",
                    isFromUserDictionary = word.attributesList.contains(
                        ProtoCandidateWindow.CandidateAttribute.USER_DICTIONARY
                    ),
                    isTypingCorrection = word.attributesList.contains(
                        ProtoCandidateWindow.CandidateAttribute.TYPING_CORRECTION
                    )
                )
            }
        } else if (output.hasCandidateWindow()) {
            for (cand in output.candidateWindow.candidateList) {
                candidates += CandidateItem(
                    id = if (cand.hasId()) cand.id else cand.index,
                    value = cand.value,
                    annotation = if (cand.hasAnnotation()) cand.annotation.description else ""
                )
            }
        }

        val delOffset = if (output.hasDeletionRange()) output.deletionRange.offset else 0
        val delLength = if (output.hasDeletionRange()) output.deletionRange.length else 0

        lastPreedit = preeditText
        lastCursor = cursor

        return EngineResult(
            preedit = preeditText,
            cursor = cursor,
            committedText = committed,
            committedCursorOffset = committedCursorOffset,
            candidates = candidates,
            consumed = output.consumed,
            deletionRangeOffset = delOffset,
            deletionRangeLength = delLength,
            isToggleable = isToggleable
        )
    }

    private fun mapPosType(pos: String): ProtoUserDictionaryStorage.UserDictionary.PosType {
        val base = pos.substringBefore(":").trim()
        return when (base) {
            "名詞" -> ProtoUserDictionaryStorage.UserDictionary.PosType.NOUN
            "短縮よみ" -> ProtoUserDictionaryStorage.UserDictionary.PosType.ABBREVIATION
            "サジェストのみ" -> ProtoUserDictionaryStorage.UserDictionary.PosType.SUGGESTION_ONLY
            "固有名詞" -> ProtoUserDictionaryStorage.UserDictionary.PosType.PROPER_NOUN
            "人名" -> ProtoUserDictionaryStorage.UserDictionary.PosType.PERSONAL_NAME
            "姓" -> ProtoUserDictionaryStorage.UserDictionary.PosType.FAMILY_NAME
            "名" -> ProtoUserDictionaryStorage.UserDictionary.PosType.FIRST_NAME
            "組織" -> ProtoUserDictionaryStorage.UserDictionary.PosType.ORGANIZATION_NAME
            "地名" -> ProtoUserDictionaryStorage.UserDictionary.PosType.PLACE_NAME
            "名詞サ変" -> ProtoUserDictionaryStorage.UserDictionary.PosType.SA_IRREGULAR_CONJUGATION_NOUN
            "名詞形動" -> ProtoUserDictionaryStorage.UserDictionary.PosType.ADJECTIVE_VERBAL_NOUN
            "数" -> ProtoUserDictionaryStorage.UserDictionary.PosType.NUMBER
            "アルファベット" -> ProtoUserDictionaryStorage.UserDictionary.PosType.ALPHABET
            "記号" -> ProtoUserDictionaryStorage.UserDictionary.PosType.SYMBOL
            "顔文字" -> ProtoUserDictionaryStorage.UserDictionary.PosType.EMOTICON
            "副詞" -> ProtoUserDictionaryStorage.UserDictionary.PosType.ADVERB
            "連体詞" -> ProtoUserDictionaryStorage.UserDictionary.PosType.PRENOUN_ADJECTIVAL
            "接続詞" -> ProtoUserDictionaryStorage.UserDictionary.PosType.CONJUNCTION
            "感動詞" -> ProtoUserDictionaryStorage.UserDictionary.PosType.INTERJECTION
            "形容詞" -> ProtoUserDictionaryStorage.UserDictionary.PosType.ADJECTIVE
            "抑制単語" -> ProtoUserDictionaryStorage.UserDictionary.PosType.SUPPRESSION_WORD
            else -> ProtoUserDictionaryStorage.UserDictionary.PosType.NOUN
        }
    }
}
