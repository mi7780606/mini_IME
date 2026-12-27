package io.github.miniime.keyboard.data

import androidx.annotation.DrawableRes
import io.github.miniime.keyboard.R

data class EmojiEntry(
    val emoji: String,
    val keywords: String,
    val category: EmojiCategory
)

enum class EmojiCategory(val label: String, @DrawableRes val iconRes: Int) {
    RECENT("履歴", R.drawable.ic_ime_cat_recent),
    SMILEYS("顔・感情", R.drawable.ic_ime_emoji),
    GESTURES("人・手", R.drawable.ic_ime_cat_gestures),
    HEARTS("ハート", R.drawable.ic_ime_cat_hearts),
    ANIMALS("動物・自然", R.drawable.ic_ime_cat_animals),
    FOOD("食べ物", R.drawable.ic_ime_cat_food),
    ACTIVITIES("イベント", R.drawable.ic_ime_cat_activities),
    OBJECTS("記号・物", R.drawable.ic_ime_cat_objects)
}

enum class KaomojiCategory(val label: String) {
    RECENT("履歴"),
    HAPPY("うれしい"),
    GREETING("あいさつ"),
    SURPRISE("驚き・照れ"),
    SAD("悲しい・謝る"),
    SYMBOLS("特殊記号")
}

/**
 * Offline categorized Emoji catalog (with Japanese + English keyword search)
 * and categorized Japanese Kaomoji / Special Symbols palette.
 */
object EmojiAndKaomojiCatalog {

    val emojis: List<EmojiEntry> = listOf(
        // Smileys
        EmojiEntry("😀", "わらう えがお smile grin happy", EmojiCategory.SMILEYS),
        EmojiEntry("😃", "わらう えがお smile happy", EmojiCategory.SMILEYS),
        EmojiEntry("😄", "わらう えがお ニコニコ smile laugh", EmojiCategory.SMILEYS),
        EmojiEntry("😁", "わらう にやり grin", EmojiCategory.SMILEYS),
        EmojiEntry("😆", "わらう ばくしょう laugh lol", EmojiCategory.SMILEYS),
        EmojiEntry("😅", "あせ 苦笑い sweat smile", EmojiCategory.SMILEYS),
        EmojiEntry("🤣", "ばくしょう 大笑い rofl lol", EmojiCategory.SMILEYS),
        EmojiEntry("😂", "うれしなき わらいなき joy tears lol", EmojiCategory.SMILEYS),
        EmojiEntry("🙂", "ほほえみ smile slight", EmojiCategory.SMILEYS),
        EmojiEntry("😉", "ういんく wink", EmojiCategory.SMILEYS),
        EmojiEntry("😊", "えがお うれしい blush happy", EmojiCategory.SMILEYS),
        EmojiEntry("😇", "てんし angel", EmojiCategory.SMILEYS),
        EmojiEntry("🥰", "すき だいちゅき ほれぼれ love heart", EmojiCategory.SMILEYS),
        EmojiEntry("😍", "めろめろ すき heart eyes love", EmojiCategory.SMILEYS),
        EmojiEntry("🤩", "きらきら すごい star struck", EmojiCategory.SMILEYS),
        EmojiEntry("😘", "きす kiss love", EmojiCategory.SMILEYS),
        EmojiEntry("😋", "おいしい ぺろり yum delicious", EmojiCategory.SMILEYS),
        EmojiEntry("😜", "あっかんべー wink tongue", EmojiCategory.SMILEYS),
        EmojiEntry("🤔", "かんがえる うーん think hmm", EmojiCategory.SMILEYS),
        EmojiEntry("😐", "むひょうじょう neutral", EmojiCategory.SMILEYS),
        EmojiEntry("😶", "むごん silent", EmojiCategory.SMILEYS),
        EmojiEntry("😏", "にやり smirk", EmojiCategory.SMILEYS),
        EmojiEntry("😒", "じとめ unamused", EmojiCategory.SMILEYS),
        EmojiEntry("🙄", "あきれ eye roll", EmojiCategory.SMILEYS),
        EmojiEntry("😌", "あんしん ほっと relieved", EmojiCategory.SMILEYS),
        EmojiEntry("😔", "しょんぼり pensive sad", EmojiCategory.SMILEYS),
        EmojiEntry("😪", "ねむい sleepy", EmojiCategory.SMILEYS),
        EmojiEntry("😴", "ねる すいみん sleep zzz", EmojiCategory.SMILEYS),
        EmojiEntry("😷", "ますく かぜ mask sick", EmojiCategory.SMILEYS),
        EmojiEntry("🤒", "ねつ びょうき fever sick", EmojiCategory.SMILEYS),
        EmojiEntry("🤯", "しょうげき ばくはつ mind blown", EmojiCategory.SMILEYS),
        EmojiEntry("🥳", "おいわい ぱーてぃー party celebrate", EmojiCategory.SMILEYS),
        EmojiEntry("😎", "かっこいい さんぐらす cool sunglasses", EmojiCategory.SMILEYS),
        EmojiEntry("🧐", "かんさつ けんとう monocle inspect", EmojiCategory.SMILEYS),
        EmojiEntry("😕", "こまる confused", EmojiCategory.SMILEYS),
        EmojiEntry("😟", "しんぱい worried", EmojiCategory.SMILEYS),
        EmojiEntry("😮", "おどろき surprised", EmojiCategory.SMILEYS),
        EmojiEntry("😳", "てれる びっくり flushed", EmojiCategory.SMILEYS),
        EmojiEntry("🥺", "ぴえん おねがい pleading puppy", EmojiCategory.SMILEYS),
        EmojiEntry("😢", "なく かなしい cry sad", EmojiCategory.SMILEYS),
        EmojiEntry("😭", "ごうきゅう なく sob cry", EmojiCategory.SMILEYS),
        EmojiEntry("😱", "きょうふ ぎゃー scream shocked", EmojiCategory.SMILEYS),
        EmojiEntry("😤", "ぷんぷん はないき triumph huff", EmojiCategory.SMILEYS),
        EmojiEntry("😡", "おこる いかり angry mad", EmojiCategory.SMILEYS),
        EmojiEntry("🤬", "げきおこ swearing angry", EmojiCategory.SMILEYS),
        EmojiEntry("💀", "どくろ しんだ skull dead", EmojiCategory.SMILEYS),
        EmojiEntry("💩", "うんち poop", EmojiCategory.SMILEYS),
        EmojiEntry("👻", "おばけ ghost", EmojiCategory.SMILEYS),
        EmojiEntry("🤖", "ろぼっと robot ai", EmojiCategory.SMILEYS),

        // Gestures
        EmojiEntry("👍", "いいね ぐっど ok thumbs up good", EmojiCategory.GESTURES),
        EmojiEntry("👎", "ばっど だめ thumbs down bad", EmojiCategory.GESTURES),
        EmojiEntry("👏", "はくしゅ ぱちぱち clap applause", EmojiCategory.GESTURES),
        EmojiEntry("🙌", "ばんざい やったー hooray hands", EmojiCategory.GESTURES),
        EmojiEntry("🙏", "ありがとう おねがい ごめん pray please thanks", EmojiCategory.GESTURES),
        EmojiEntry("🤝", "あくしゅ よろしく handshake", EmojiCategory.GESTURES),
        EmojiEntry("👌", "おっけー ok", EmojiCategory.GESTURES),
        EmojiEntry("✌", "ぴーす いえい peace victory", EmojiCategory.GESTURES),
        EmojiEntry("🤞", "こううん fingers crossed luck", EmojiCategory.GESTURES),
        EmojiEntry("👋", "ばいばい またね はろー wave hello bye", EmojiCategory.GESTURES),
        EmojiEntry("💪", "がんばる きんにく muscle strong", EmojiCategory.GESTURES),
        EmojiEntry("🙇", "おじぎ ありがとう すみません bow sorry thanks", EmojiCategory.GESTURES),
        EmojiEntry("🙆", "まる おっけー ok woman", EmojiCategory.GESTURES),
        EmojiEntry("🙅", "ばつ だめ ng no", EmojiCategory.GESTURES),
        EmojiEntry("🙋", "はい きょしゅ raise hand", EmojiCategory.GESTURES),
        EmojiEntry("🤦", "やれやれ facepalm", EmojiCategory.GESTURES),
        EmojiEntry("🤷", "しらない shrug", EmojiCategory.GESTURES),
        EmojiEntry("👀", "みる ちゅうもく eyes look", EmojiCategory.GESTURES),

        // Hearts
        EmojiEntry("❤️", "はーと あい すき heart love red", EmojiCategory.HEARTS),
        EmojiEntry("🧡", "はーと おれんじ orange heart", EmojiCategory.HEARTS),
        EmojiEntry("💛", "はーと きいろ yellow heart", EmojiCategory.HEARTS),
        EmojiEntry("💚", "はーと みどり green heart", EmojiCategory.HEARTS),
        EmojiEntry("💙", "はーと あお blue heart", EmojiCategory.HEARTS),
        EmojiEntry("💜", "はーと むらさき purple heart", EmojiCategory.HEARTS),
        EmojiEntry("🤍", "はーと しろ white heart", EmojiCategory.HEARTS),
        EmojiEntry("🖤", "はーと くろ black heart", EmojiCategory.HEARTS),
        EmojiEntry("💕", "はーと すき two hearts", EmojiCategory.HEARTS),
        EmojiEntry("💖", "はーと きらきら sparkling heart", EmojiCategory.HEARTS),
        EmojiEntry("💗", "はーと どきどき growing heart", EmojiCategory.HEARTS),
        EmojiEntry("💘", "はーと や cupids arrow heart", EmojiCategory.HEARTS),
        EmojiEntry("💔", "しつれん broken heart", EmojiCategory.HEARTS),
        EmojiEntry("💯", "ひゃくてん かんぺき 100 perfect", EmojiCategory.HEARTS),
        EmojiEntry("💢", "いかり anger", EmojiCategory.HEARTS),
        EmojiEntry("💥", "しょうげき ばくはつ boom", EmojiCategory.HEARTS),
        EmojiEntry("💦", "あせ sweat", EmojiCategory.HEARTS),
        EmojiEntry("💤", "ねむい zzz sleep", EmojiCategory.HEARTS),

        // Animals & Nature
        EmojiEntry("🐱", "ねこ cat", EmojiCategory.ANIMALS),
        EmojiEntry("🐶", "いぬ dog", EmojiCategory.ANIMALS),
        EmojiEntry("🐰", "うさぎ rabbit", EmojiCategory.ANIMALS),
        EmojiEntry("🐻", "くま bear", EmojiCategory.ANIMALS),
        EmojiEntry("🐼", "ぱんだ panda", EmojiCategory.ANIMALS),
        EmojiEntry("🦊", "きつね fox", EmojiCategory.ANIMALS),
        EmojiEntry("🐸", "かえる frog", EmojiCategory.ANIMALS),
        EmojiEntry("🐧", "ぺんぎん penguin", EmojiCategory.ANIMALS),
        EmojiEntry("🐦", "とり bird", EmojiCategory.ANIMALS),
        EmojiEntry("🦋", "ちょう butterfly", EmojiCategory.ANIMALS),
        EmojiEntry("🌸", "さくら はな cherry blossom sakura", EmojiCategory.ANIMALS),
        EmojiEntry("🌻", "ひまわり sunflower", EmojiCategory.ANIMALS),
        EmojiEntry("🍀", "よつば くろーばー clover luck", EmojiCategory.ANIMALS),
        EmojiEntry("☀️", "はれ たいよう sun sunny", EmojiCategory.ANIMALS),
        EmojiEntry("☁️", "くもり くも cloud", EmojiCategory.ANIMALS),
        EmojiEntry("🌧️", "あめ rain", EmojiCategory.ANIMALS),
        EmojiEntry("❄️", "ゆき snow", EmojiCategory.ANIMALS),
        EmojiEntry("🌈", "にじ rainbow", EmojiCategory.ANIMALS),
        EmojiEntry("🌙", "つき よる moon night", EmojiCategory.ANIMALS),
        EmojiEntry("⭐", "ほし star", EmojiCategory.ANIMALS),

        // Food
        EmojiEntry("🍚", "ごはん こめ rice", EmojiCategory.FOOD),
        EmojiEntry("🍙", "おにぎり onigiri", EmojiCategory.FOOD),
        EmojiEntry("🍣", "すし sushi", EmojiCategory.FOOD),
        EmojiEntry("🍜", "らーめん めん ramen noodle", EmojiCategory.FOOD),
        EmojiEntry("🍛", "かれー curry", EmojiCategory.FOOD),
        EmojiEntry("🍱", "べんとう bento", EmojiCategory.FOOD),
        EmojiEntry("🍔", "はんばーがー burger", EmojiCategory.FOOD),
        EmojiEntry("🍕", "ぴざ pizza", EmojiCategory.FOOD),
        EmojiEntry("🍰", "けーき cake", EmojiCategory.FOOD),
        EmojiEntry("🍫", "ちょこ chocolate", EmojiCategory.FOOD),
        EmojiEntry("🍓", "いちご strawberry", EmojiCategory.FOOD),
        EmojiEntry("🍎", "りんご apple", EmojiCategory.FOOD),
        EmojiEntry("☕", "こーひー おちゃ coffee cafe", EmojiCategory.FOOD),
        EmojiEntry("🍵", "おちゃ まっちゃ tea matcha", EmojiCategory.FOOD),
        EmojiEntry("🍺", "びーる かんぱい beer", EmojiCategory.FOOD),
        EmojiEntry("🍻", "かんぱい のみかい cheers beer", EmojiCategory.FOOD),

        // Activities
        EmojiEntry("🎉", "おいわい おめでとう party popper tada", EmojiCategory.ACTIVITIES),
        EmojiEntry("🎊", "くすだま おいわい confetti", EmojiCategory.ACTIVITIES),
        EmojiEntry("🎁", "ぷれぜんと gift present", EmojiCategory.ACTIVITIES),
        EmojiEntry("🎂", "たんじょうび けーき birthday cake", EmojiCategory.ACTIVITIES),
        EmojiEntry("🎵", "おんがく おんぷ music note", EmojiCategory.ACTIVITIES),
        EmojiEntry("🎶", "おんがく うた music notes", EmojiCategory.ACTIVITIES),
        EmojiEntry("🎮", "げーむ game", EmojiCategory.ACTIVITIES),
        EmojiEntry("🎬", "えいが どうが movie", EmojiCategory.ACTIVITIES),
        EmojiEntry("📷", "かめら しゃしん camera photo", EmojiCategory.ACTIVITIES),
        EmojiEntry("✈️", "ひこうき りょこう airplane travel", EmojiCategory.ACTIVITIES),
        EmojiEntry("🚃", "でんしゃ train", EmojiCategory.ACTIVITIES),
        EmojiEntry("🚗", "くるま car", EmojiCategory.ACTIVITIES),

        // Objects & Symbols
        EmojiEntry("✨", "きらきら ぴかぴか sparkles", EmojiCategory.OBJECTS),
        EmojiEntry("🔥", "ほのお もえる あつい fire hot", EmojiCategory.OBJECTS),
        EmojiEntry("💡", "ひらめき あいであ でんきゅう idea bulb", EmojiCategory.OBJECTS),
        EmojiEntry("📱", "すまほ けいたい phone smartphone", EmojiCategory.OBJECTS),
        EmojiEntry("💻", "ぱそこん laptop pc computer", EmojiCategory.OBJECTS),
        EmojiEntry("⌨️", "きーぼーど keyboard", EmojiCategory.OBJECTS),
        EmojiEntry("📝", "めも のーと memo note", EmojiCategory.OBJECTS),
        EmojiEntry("📌", "ぴん pin", EmojiCategory.OBJECTS),
        EmojiEntry("📅", "かれんだー よてい calendar", EmojiCategory.OBJECTS),
        EmojiEntry("⏰", "じかん あらーむ clock alarm", EmojiCategory.OBJECTS),
        EmojiEntry("🔍", "けんさく さがす search", EmojiCategory.OBJECTS),
        EmojiEntry("🔒", "かぎ ろっく lock security", EmojiCategory.OBJECTS),
        EmojiEntry("✅", "ちぇっく かんりょう check done ok", EmojiCategory.OBJECTS),
        EmojiEntry("❌", "ばつ だめ cross no", EmojiCategory.OBJECTS),
        EmojiEntry("⚠️", "ちゅうい けいこく warning", EmojiCategory.OBJECTS),
        EmojiEntry("❓", "はてな しつもん question", EmojiCategory.OBJECTS),
        EmojiEntry("❗", "びっくり exclamation", EmojiCategory.OBJECTS),
        EmojiEntry("➡️", "やじるし みぎ arrow right", EmojiCategory.OBJECTS)
    )

    val kaomojiByCategory: Map<KaomojiCategory, List<String>> = mapOf(
        KaomojiCategory.HAPPY to listOf(
            "(^^)", "(^-^)", "(*^^*)", "(^o^)", "(≧∇≦)", "(´∀｀)",
            "(*´ω｀*)", "(๑˃̵ᴗ˂̵)و", "ヽ(´▽｀)/", "\\(^o^)/", "(●´ω｀●)", "(о´∀`о)",
            "(*'▽'*)", "(ﾉ◕ヮ◕)ﾉ*:・ﾟ✧", "(o^^o)", "٩(ˊᗜˋ*)و"
        ),
        KaomojiCategory.GREETING to listOf(
            "( ´ ▽ ` )ﾉ", "(^-^)/", "m(_ _)m", "(o_ _)o", "(*ᴗˬᴗ)⁾⁾",
            "(*･ω･)ﾉ", "(*ﾟ▽ﾟ)ﾉ", "( ´ ▽ ` )ノ", "(=ﾟωﾟ)ﾉ", "ヾ(･ω･`)",
            "おつかれさま( ´ ▽ ` )ﾉ", "よろしく(｡･ω･｡)ﾉ"
        ),
        KaomojiCategory.SURPRISE to listOf(
            "(・o・)", "(ﾟДﾟ)", "(;´д｀)", "(^_^;)", "(・_・;)", "(´・ω・`)",
            "(´･_･`)", "(°_°)", "Σ(ﾟДﾟ)", "(◎_◎;)", "(///∇///)", "(〃ω〃)",
            "(-_-;)", "( ;∀;)", "(￣▽￣;)", "(･_･;"
        ),
        KaomojiCategory.SAD to listOf(
            "(T_T)", "(;_;)", "(´;ω;`)", "(ToT)", "(>_<)", "(ﾉД`)",
            "(´；ω；｀)", "(っ´;ω;`с)", "｡ﾟ(ﾟ´Д｀ﾟ)ﾟ｡", "(-_-)", "(´-ω-`)", "(´Д` )"
        ),
        KaomojiCategory.SYMBOLS to listOf(
            "→", "←", "↑", "↓", "↔", "⇒", "⇐", "⇔",
            "★", "☆", "♪", "♫", "♡", "♥", "◆", "◇",
            "■", "□", "▲", "△", "▼", "▽", "●", "○",
            "◎", "※", "〒", "〆", "々", "〜", "…", "‥",
            "【", "】", "『", "』", "「", "」", "《", "》",
            "〈", "〉", "〔", "〕", "±", "×", "÷", "≠",
            "≒", "≦", "≧", "∞", "℃", "‰", "†", "‡"
        )
    )

    private val lowerKeywords: List<Pair<EmojiEntry, String>> =
        emojis.map { it to it.keywords.lowercase() }

    private val tokenizedKeywords: List<Pair<EmojiEntry, List<String>>> =
        emojis.map { it to it.keywords.lowercase().split(' ') }

    fun searchEmojis(query: String): List<EmojiEntry> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emojis
        val out = ArrayList<EmojiEntry>()
        for ((entry, kw) in lowerKeywords) {
            if (kw.contains(q) || entry.emoji == q) {
                out += entry
            }
        }
        return out
    }

    /**
     * Precision-focused emoji lookup for inline prediction candidates (matches pre-tokenized
     * keyword prefixes with zero per-keystroke string splitting).
     */
    fun searchEmojisForPrediction(query: String, limit: Int = 4): List<EmojiEntry> {
        val q = query.trim().lowercase()
        if (q.length < 2) return emptyList()
        val exact = ArrayList<EmojiEntry>(limit)
        val prefix = ArrayList<EmojiEntry>(limit)
        val seen = HashSet<String>(limit * 2)
        for ((entry, tokens) in tokenizedKeywords) {
            var isExact = false
            var isPrefix = false
            for (t in tokens) {
                if (t == q) {
                    isExact = true
                    break
                } else if (!isPrefix && t.startsWith(q)) {
                    isPrefix = true
                }
            }
            if (isExact) {
                if (seen.add(entry.emoji)) exact += entry
            } else if (isPrefix) {
                if (seen.add(entry.emoji)) prefix += entry
            }
        }
        if (exact.size >= limit) return exact.take(limit)
        val combined = ArrayList<EmojiEntry>(minOf(limit, exact.size + prefix.size))
        combined.addAll(exact)
        for (p in prefix) {
            if (combined.size >= limit) break
            combined.add(p)
        }
        return combined
    }
}
