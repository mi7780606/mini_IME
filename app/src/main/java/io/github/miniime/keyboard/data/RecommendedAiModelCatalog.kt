package io.github.miniime.keyboard.data

import io.github.miniime.keyboard.engine.ZenzaiPromptFormatter

data class RecommendedAiModel(
    val id: String,
    val displayName: String,
    val badge: String,
    val sizeLabel: String,
    val exactSizeBytes: Long,
    val description: String,
    val downloadUrl: String,
    val repoUrl: String,
    val promptFormat: ZenzaiPromptFormat
)

/**
 * Curated offline-friendly catalog of verified Zenzai / sweet-zenz GGUF models.
 * Mini IME stays 100% INTERNET-permission-free: download buttons simply hand off the direct
 * Hugging Face URL to the user's browser, and the imported `.gguf` file is auto-identified
 * by exact byte size so generic `ggml-model-Q8_0.gguf` downloads display a friendly name.
 */
object RecommendedAiModelCatalog {

    val models: List<RecommendedAiModel> = listOf(
        RecommendedAiModel(
            id = "zenz-v3.5-xsmall-q8",
            displayName = "zenz-v3.5-xsmall (Q8_0)",
            badge = "おすすめ・高速",
            sizeLabel = "55.7 MB",
            exactSizeBytes = 58_415_808L,
            description = "新世代アーキテクチャで非常に高速。ライブ変換の反応速度と変換精度を両立したバランス型です。",
            downloadUrl = "https://huggingface.co/Miwa-Keita/zenz-v3.5-xsmall-gguf/resolve/main/ggml-model-Q8_0.gguf?download=true",
            repoUrl = "https://huggingface.co/Miwa-Keita/zenz-v3.5-xsmall-gguf",
            promptFormat = ZenzaiPromptFormat.V3
        ),
        RecommendedAiModel(
            id = "sweet-zenz-v1.2-xsmall-q8",
            displayName = "sweet-zenz-v1.2-xsmall (Q8_0)",
            badge = "軽量・低スペック向け",
            sizeLabel = "24.6 MB",
            exactSizeBytes = 25_775_008L,
            description = "省メモリで軽快に動作。エントリー機やバッテリー重視でも日常会話・短い単語を自然に変換します。",
            downloadUrl = "https://huggingface.co/haruuuuu-1256/sweet-zenz-v1.2-xsmall-gguf/resolve/main/ggml-model-Q8_0.gguf?download=true",
            repoUrl = "https://huggingface.co/haruuuuu-1256/sweet-zenz-v1.2-xsmall-gguf",
            promptFormat = ZenzaiPromptFormat.SWEET_ZENZ
        ),
        RecommendedAiModel(
            id = "sweet-zenz-v1.2-small-q8",
            displayName = "sweet-zenz-v1.2-small (Q8_0)",
            badge = "最高精度・上位機向け",
            sizeLabel = "94.4 MB",
            exactSizeBytes = 98_970_144L,
            description = "性能に余裕のある端末向け。会話文・ネット語・技術用語・同音異義語まで最高クラスの精度です。",
            downloadUrl = "https://huggingface.co/haruuuuu-1256/sweet-zenz-v1.2-small-gguf/resolve/main/ggml-model-Q8_0.gguf?download=true",
            repoUrl = "https://huggingface.co/haruuuuu-1256/sweet-zenz-v1.2-small-gguf",
            promptFormat = ZenzaiPromptFormat.SWEET_ZENZ
        )
    )

    fun matchByExactSize(sizeBytes: Long): RecommendedAiModel? {
        if (sizeBytes <= 0L) return null
        return models.firstOrNull { it.exactSizeBytes == sizeBytes }
    }

    /**
     * Resolves a human-friendly model name and optimal prompt format when importing a `.gguf` file.
     * Because Hugging Face repositories share the generic filename `ggml-model-Q8_0.gguf`, matching
     * exact byte size restores the true model identity cleanly without requiring network access.
     */
    fun resolveDisplayNameAndFormat(
        rawDisplayName: String,
        sizeBytes: Long
    ): Pair<String, ZenzaiPromptFormat> {
        val matched = matchByExactSize(sizeBytes)
        if (matched != null) {
            return matched.displayName to matched.promptFormat
        }
        val cleanName = rawDisplayName.trim().ifBlank { "zenzai_model.gguf" }
        return cleanName to ZenzaiPromptFormatter.detectFormatFromFilename(cleanName)
    }
}
