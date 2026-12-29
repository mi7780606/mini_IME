package io.github.miniime.keyboard.data

import io.github.miniime.keyboard.engine.ZenzaiPromptFormatter

data class RecommendedAiModel(
    val id: String,
    val displayName: String,
    val badge: String,
    val sizeLabel: String,
    val exactSizeBytes: Long,
    val sha256: String,
    val description: String,
    val downloadUrl: String,
    val repoUrl: String,
    val promptFormat: ZenzaiPromptFormat
)

/**
 * Curated offline-friendly catalog of verified Zenzai / sweet-zenz GGUF models.
 * Mini IME stays 100% INTERNET-permission-free: download buttons simply hand off the direct
 * Hugging Face URL to the user's browser, and the imported `.gguf` file is verified by SHA-256
 * digest so generic `ggml-model-Q8_0.gguf` downloads display their authentic identity cleanly.
 */
object RecommendedAiModelCatalog {

    val models: List<RecommendedAiModel> = listOf(
        RecommendedAiModel(
            id = "zenz-v3.5-xsmall-q8",
            displayName = "zenz-v3.5-xsmall (Q8_0)",
            badge = "おすすめ・高速",
            sizeLabel = "55.7 MB",
            exactSizeBytes = 58_415_808L,
            sha256 = "47267b1158ef284d6b1229afd96c66ac6e1c520c41f73219792c49c9381df64b",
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
            sha256 = "31b5e772810428a3ccb1c3553204af316a06bb304ca55249fc5a9ea1fda88a4c",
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
            sha256 = "1d2c4ce15ef2d097e7ede009457164d2173b74b4646c5141c1c48e720fe1776f",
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

    fun matchBySha256(sha256Hex: String?): RecommendedAiModel? {
        val normalized = sha256Hex?.trim()?.lowercase() ?: return null
        if (normalized.length != 64) return null
        return models.firstOrNull { it.sha256 == normalized }
    }

    /**
     * Resolves a human-friendly model name and optimal prompt format when importing a `.gguf` file.
     * When [sha256Hex] is provided (standard SAF import path), curated models are matched strictly
     * by SHA-256 digest so an altered or spoofed file with an identical byte size cannot impersonate
     * a curated model. Size-only matching is retained only when [sha256Hex] is omitted.
     */
    fun resolveDisplayNameAndFormat(
        rawDisplayName: String,
        sizeBytes: Long,
        sha256Hex: String? = null
    ): Pair<String, ZenzaiPromptFormat> {
        val matched = if (sha256Hex != null) {
            matchBySha256(sha256Hex)
        } else {
            matchByExactSize(sizeBytes)
        }
        if (matched != null) {
            return matched.displayName to matched.promptFormat
        }
        val cleanName = rawDisplayName.trim().ifBlank { "zenzai_model.gguf" }
        return cleanName to ZenzaiPromptFormatter.detectFormatFromFilename(cleanName)
    }
}
