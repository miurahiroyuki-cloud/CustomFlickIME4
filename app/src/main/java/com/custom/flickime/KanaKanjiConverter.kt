package com.custom.flickime

import android.content.Context

object KanaKanjiConverter {

    private const val PREFS_NAME = "custom_flick_ime_prefs"
    private const val KEY_LEARNED = "learned_candidates_v2"
    private const val KEY_USER_DICT = "user_dictionary_v2"

    private var loaded = false
    private val learnedMap = LinkedHashMap<String, MutableList<String>>()
    private val userDictMap = LinkedHashMap<String, MutableList<String>>()
    private val baseDict = HashMap<String, MutableList<String>>(6000)

    fun getDictionaryEntryCount(): Int {
        ensureBaseDictBuilt()
        return baseDict.size
    }

    private fun ensureLoaded(context: Context) {
        ensureBaseDictBuilt()
        if (loaded) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        learnedMap.clear()
        val rawLearned = prefs.getString(KEY_LEARNED, "") ?: ""
        for (line in rawLearned.split("\n")) {
            val parts = line.split("\t")
            if (parts.size >= 2 && parts[0].isNotEmpty()) {
                learnedMap[parts[0]] = parts.drop(1).filter { it.isNotEmpty() }.toMutableList()
            }
        }

        userDictMap.clear()
        val rawUserDict = prefs.getString(KEY_USER_DICT, "") ?: ""
        for (line in rawUserDict.split("\n")) {
            val parts = line.split("\t")
            if (parts.size >= 2 && parts[0].isNotEmpty() && parts[1].isNotEmpty()) {
                val list = userDictMap.getOrPut(parts[0]) { mutableListOf() }
                if (!list.contains(parts[1])) {
                    list.add(parts[1])
                }
            }
        }
        loaded = true
    }

    private fun saveLearned(context: Context) {
        val serialized = learnedMap.entries.joinToString("\n") { (k, v) ->
            "$k\t${v.joinToString("\t")}"
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LEARNED, serialized)
            .apply()
    }

    private fun saveUserDict(context: Context) {
        val lines = mutableListOf<String>()
        for ((reading, words) in userDictMap) {
            for (w in words) {
                lines.add("$reading\t$w")
            }
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_USER_DICT, lines.joinToString("\n"))
            .apply()
    }

    fun addUserWord(context: Context, readingRaw: String, wordRaw: String): Boolean {
        ensureLoaded(context)
        val reading = readingRaw.trim()
        val word = wordRaw.trim()
        if (reading.isEmpty() || word.isEmpty()) return false
        val list = userDictMap.getOrPut(reading) { mutableListOf() }
        list.remove(word)
        list.add(0, word)
        saveUserDict(context)
        return true
    }

    fun addBulkUserWords(context: Context, bulkText: String): Int {
        ensureLoaded(context)
        var addedCount = 0
        for (rawLine in bulkText.split("\n")) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val parts = line.split(Regex("[\\t,、　 ]+"), limit = 2)
            if (parts.size == 2) {
                val r = parts[0].trim()
                val w = parts[1].trim()
                if (r.isNotEmpty() && w.isNotEmpty()) {
                    val list = userDictMap.getOrPut(r) { mutableListOf() }
                    list.remove(w)
                    list.add(0, w)
                    addedCount++
                }
            }
        }
        if (addedCount > 0) {
            saveUserDict(context)
        }
        return addedCount
    }

    fun removeUserWord(context: Context, reading: String, word: String) {
        ensureLoaded(context)
        val list = userDictMap[reading] ?: return
        list.remove(word)
        if (list.isEmpty()) {
            userDictMap.remove(reading)
        }
        saveUserDict(context)
    }

    fun getUserWords(context: Context): List<Pair<String, String>> {
        ensureLoaded(context)
        val out = mutableListOf<Pair<String, String>>()
        for ((reading, words) in userDictMap) {
            for (w in words) {
                out.add(reading to w)
            }
        }
        return out
    }

    fun recordSelection(context: Context, reading: String, chosen: String) {
        ensureLoaded(context)
        if (reading.isEmpty() || chosen.isEmpty()) return
        val list = learnedMap.getOrPut(reading) { mutableListOf() }
        list.remove(chosen)
        list.add(0, chosen)
        if (list.size > 6) {
            list.removeAt(list.lastIndex)
        }
        while (learnedMap.size > 500) {
            val firstKey = learnedMap.keys.firstOrNull() ?: break
            learnedMap.remove(firstKey)
        }
        saveLearned(context)
    }

    fun getCandidates(context: Context, hiragana: String): List<String> {
        ensureLoaded(context)
        if (hiragana.isEmpty()) return emptyList()
        val result = LinkedHashSet<String>()

        userDictMap[hiragana]?.let { result.addAll(it) }
        learnedMap[hiragana]?.let { result.addAll(it) }
        baseDict[hiragana]?.let { result.addAll(it) }

        if (hiragana.length >= 2) {
            val primaryClause = segmentBestPath(hiragana, altIndex = 0)
            if (primaryClause != hiragana) {
                result.add(primaryClause)
            }
            val secondaryClause = segmentBestPath(hiragana, altIndex = 1)
            if (secondaryClause != hiragana) {
                result.add(secondaryClause)
            }
        }

        result.add(hiragana)
        val katakana = toKatakana(hiragana)
        if (katakana != hiragana) {
            result.add(katakana)
        }

        return result.toList()
    }

    private fun lookupCandidatesForSub(sub: String): List<String>? {
        val u = userDictMap[sub]
        val l = learnedMap[sub]
        val b = baseDict[sub]
        if (u == null && l == null && b == null) return null
        val merged = LinkedHashSet<String>()
        u?.let { merged.addAll(it) }
        l?.let { merged.addAll(it) }
        b?.let { merged.addAll(it) }
        return merged.toList()
    }

    private fun segmentBestPath(input: String, altIndex: Int): String {
        val n = input.length
        val dpCost = IntArray(n + 1) { Int.MAX_VALUE / 2 }
        val prevIdx = IntArray(n + 1) { -1 }
        val chosenSeg = arrayOfNulls<String>(n + 1)
        dpCost[0] = 0

        for (i in 0 until n) {
            if (dpCost[i] >= Int.MAX_VALUE / 2) continue
            val maxLen = minOf(16, n - i)

            for (len in 1..maxLen) {
                val sub = input.substring(i, i + len)

                val cands = lookupCandidatesForSub(sub)
                if (cands != null && cands.isNotEmpty()) {
                    val word = cands[minOf(altIndex, cands.size - 1)]
                    val cost = if (len == 1) 18 else maxOf(4, 24 - len * 3)
                    if (dpCost[i] + cost < dpCost[i + len]) {
                        dpCost[i + len] = dpCost[i] + cost
                        prevIdx[i + len] = i
                        chosenSeg[i + len] = word
                    }
                }

                if (sub in PARTICLES_AND_SUFFIXES) {
                    val cost = if (len >= 2) 10 else 12
                    if (dpCost[i] + cost < dpCost[i + len]) {
                        dpCost[i + len] = dpCost[i] + cost
                        prevIdx[i + len] = i
                        chosenSeg[i + len] = PARTICLES_AND_SUFFIXES[sub] ?: sub
                    }
                }
            }

            if (dpCost[i] + 35 < dpCost[i + 1]) {
                dpCost[i + 1] = dpCost[i] + 35
                prevIdx[i + 1] = i
                chosenSeg[i + 1] = input.substring(i, i + 1)
            }
        }

        val parts = mutableListOf<String>()
        var cur = n
        while (cur > 0 && prevIdx[cur] >= 0) {
            parts.add(chosenSeg[cur] ?: input.substring(prevIdx[cur], cur))
            cur = prevIdx[cur]
        }
        parts.reverse()
        return parts.joinToString("")
    }

    fun toKatakana(hiragana: String): String {
        val sb = StringBuilder(hiragana.length)
        for (ch in hiragana) {
            if (ch in '\u3041'..'\u3096') {
                sb.append((ch.code + 0x60).toChar())
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun addEntry(reading: String, vararg words: String) {
        if (reading.isEmpty()) return
        val list = baseDict.getOrPut(reading) { mutableListOf() }
        for (w in words) {
            if (w.isNotEmpty() && !list.contains(w)) {
                list.add(w)
            }
        }
    }

    private fun loadBlock(tsv: String) {
        for (rawLine in tsv.split("\n")) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val tabIdx = line.indexOf('\t')
            if (tabIdx <= 0) continue
            val reading = line.substring(0, tabIdx).trim()
            val cands = line.substring(tabIdx + 1).split(",")
            val list = baseDict.getOrPut(reading) { mutableListOf() }
            for (c in cands) {
                val trimmed = c.trim()
                if (trimmed.isNotEmpty() && !list.contains(trimmed)) {
                    list.add(trimmed)
                }
            }
        }
    }

    private fun ensureBaseDictBuilt() {
        if (baseDict.isNotEmpty()) return
        loadGeneralNounsAndPhrases()
        loadPlacesAndBusiness()
        loadKatakanaWords()
        loadConjugatedVerbs()
        loadConjugatedAdjectives()
    }

    private fun loadGeneralNounsAndPhrases() {
        loadBlock("""
おはよう	おはよう,お早う
おはようございます	おはようございます,お早うございます
こんにちは	こんにちは,今日は
こんばんは	こんばんは,今晩は
おやすみ	おやすみ,お休み
おやすみなさい	おやすみなさい,お休みなさい
ありがとう	ありがとう,有難う
ありがとうございます	ありがとうございます,有難うございます
ありがとうございました	ありがとうございました,有難うございました
すみません	すみません,済みません
ごめんなさい	ごめんなさい,御免なさい
ごめん	ごめん,御免
よろしく	よろしく,宜しく
よろしくお願いします	よろしくお願いします,宜しくお願いします
よろしくお願いいたします	よろしくお願いいたします,宜しくお願いいたします
おねがい	お願い,おねがい
おねがいします	お願いします,おねがいします
おつかれ	お疲れ,おつかれ
おつかれさま	お疲れ様,お疲れさま
おつかれさまです	お疲れ様です,お疲れさまです
おつかれさまでした	お疲れ様でした,お疲れさまでした
おせわになっております	お世話になっております
しょうち	承知,しょうち
しょうちしました	承知しました,承知いたしました
りょうかい	了解,りょうかい
りょうかいです	了解です
だいじょうぶ	大丈夫,だいじょうぶ
だいじょうぶです	大丈夫です
がんばって	頑張って,がんばって
がんばります	頑張ります
おめでとう	おめでとう,御目出度う
おめでとうございます	おめでとうございます,御目出度うございます
ただいま	ただいま,只今
おかえり	おかえり,お帰り
おかえりなさい	おかえりなさい,お帰りなさい
いってきます	行ってきます,いってきます
いってらっしゃい	行ってらっしゃい,いってらっしゃい
いただきます	いただきます,頂きます
ごちそうさま	ごちそうさま,ご馳走様
ごちそうさまでした	ごちそうさまでした,ご馳走様でした
はじめまして	初めまして,はじめまして
ひさしぶり	久しぶり,久し振り
おひさしぶりです	お久しぶりです
きょう	今日,京,強
あした	明日,あした
あす	明日,あす
あさって	明後日,あさって
しあさって	明々後日,しあさって
きのう	昨日,機能
おととい	一昨日,おととい
いま	今,居間
さっき	さっき,先刻
あとで	後で,あとで
のちほど	後ほど,後程
すこし	少し,すこし
ちょっと	ちょっと,一寸
もうすぐ	もうすぐ,もう直ぐ
じかん	時間,次官
じこく	時刻,自国
あさ	朝,麻
ひる	昼,ヒル
ゆうがた	夕方,ゆうがた
よる	夜,寄る
しんや	深夜,しんや
まいあさ	毎朝,まいあさ
まいばん	毎晩,まいばん
まいにち	毎日,まいにち
まいしゅう	毎週,まいしゅう
まいつき	毎月,まいつき
まいとし	毎年,まいとし
まいねん	毎年,まいねん
こんしゅう	今週,今周
らいしゅう	来週,来周
せんしゅう	先週,先周
こんげつ	今月,こんげつ
らいげつ	来月,らいげつ
せんげつ	先月,せんげつ
ことし	今年,ことし
らいねん	来年,らいねん
きょねん	去年,きょねん
さくねん	昨年,さくねん
しゅうまつ	週末,終末
へいじつ	平日,へいじつ
きゅうじつ	休日,きゅうじつ
しゅくじつ	祝日,しゅくじつ
やすみ	休み,やすみ
なつやすみ	夏休み,なつやすみ
ふゆやすみ	冬休み,ふゆやすみ
はるやすみ	春休み,はるやすみ
はる	春,貼る,張る
なつ	夏,なつ
あき	秋,空き
ふゆ	冬,ふゆ
げつようび	月曜日,げつようび
かようび	火曜日,かようび
すいようび	水曜日,すいようび
もくようび	木曜日,もくようび
きんようび	金曜日,きんようび
どようび	土曜日,どようび
にちようび	日曜日,にちようび
わたし	私,わたし
わたくし	私,わたくし
ぼく	僕,ぼく
おれ	俺,おれ
じぶん	自分,じぶん
あなた	あなた,貴方
みんな	みんな,皆
みなさん	皆さん,みなさん
みなさま	皆様,みなさま
ともだち	友達,ともだち
ゆうじん	友人,ゆうじん
しんゆう	親友,しんゆう
かぞく	家族,かぞく
りょうしん	両親,りょうしん
ちち	父,乳
はは	母,はは
おとうさん	お父さん,おとうさん
おかあさん	お母さん,おかあさん
あに	兄,あに
あね	姉,あね
おとうと	弟,おとうと
いもうと	妹,いもうと
こども	子供,子ども
むすこ	息子,むすこ
むすめ	娘,むすめ
おっと	夫,おっと
つま	妻,つま
おくさん	奥さん,おくさん
しゅじん	主人,しゅじん
せんせい	先生,宣誓
せいと	生徒,せいと
がくせい	学生,がくせい
かいしゃいん	会社員,かいしゃいん
しゃいん	社員,しゃいん
ぶちょう	部長,ぶちょう
かちょう	課長,かちょう
しゃちょう	社長,しゃちょう
てんちょう	店長,てんちょう
おきゃくさま	お客様,お客さま
ひと	人,ひと
ひとびと	人々,ひとびと
かた	方,肩,型
なまえ	名前,なまえ
しめい	氏名,使命
みょうじ	苗字,名字
でんわばんごう	電話番号,でんわばんごう
じゅうしょ	住所,じゅうしょ
めーるあどれす	メールアドレス,めーるあどれす
いえ	家,いえ
うち	うち,家,内
かてい	家庭,過程
へや	部屋,へや
げんかん	玄関,げんかん
りびんぐ	リビング,りびんぐ
だいどころ	台所,だいどころ
おふろ	お風呂,おふろ
まど	窓,まど
かぎ	鍵,かぎ
でんき	電気,伝記
すいどう	水道,すいどう
がす	ガス,がす
てんき	天気,転機
てんきよほう	天気予報,てんきよほう
あめ	雨,飴
おおあめ	大雨,おおあめ
はれ	晴れ,はれ
くもり	曇り,くもり
ゆき	雪,行き
かぜ	風,風邪
たいふう	台風,たいふう
かみなり	雷,かみなり
きおん	気温,きおん
しつど	湿度,しつど
そら	空,そら
くも	雲,蜘蛛
たいよう	太陽,たいよう
つき	月,つき
ほし	星,ほし
うみ	海,うみ
やま	山,やま
かわ	川,皮,革
みずうみ	湖,みずうみ
もり	森,盛り
はやし	林,はやし
はな	花,鼻
き	木,気
くさ	草,臭
いし	石,医師,意思
つち	土,つち
ひ	火,日,灯
みず	水,みず
おゆ	お湯,おゆ
こおり	氷,こおり
ごはん	ご飯,ごはん
あさごはん	朝ご飯,朝食
ひるごはん	昼ご飯,昼食
ばんごはん	晩ご飯,夕食
ちょうしょく	朝食,ちょうしょく
ちゅうしょく	昼食,ちゅうしょく
ゆうしょく	夕食,ゆうしょく
しょくじ	食事,しょくじ
りょうり	料理,りょうり
おべんとう	お弁当,おべんとう
おかし	お菓子,おかし
おちゃ	お茶,おちゃ
こうちゃ	紅茶,こうちゃ
ぎゅうにゅう	牛乳,ぎゅうにゅう
おさけ	お酒,おさけ
にく	肉,にく
ぎゅうにく	牛肉,ぎゅうにく
ぶたにく	豚肉,ぶたにく
とりにく	鶏肉,とりにく
さかな	魚,さかな
やさい	野菜,やさい
くだもの	果物,くだもの
たまご	卵,玉子
こめ	米,こめ
むぎ	麦,むぎ
しお	塩,潮
さとう	砂糖,佐藤
しょうゆ	醤油,しょうゆ
みそ	味噌,みそ
あぶら	油,脂
おかね	お金,おかね
げんきん	現金,げんきん
さいふ	財布,さいふ
かばん	鞄,かばん
くつ	靴,くつ
ふく	服,吹く
ようふく	洋服,ようふく
めがね	眼鏡,めがね
とけい	時計,とけい
かさ	傘,かさ
ほん	本,ほん
ざっし	雑誌,ざっし
しんぶん	新聞,しんぶん
てがみ	手紙,てがみ
はがき	葉書,はがき
きって	切手,きって
にもつ	荷物,にもつ
たくはいびん	宅配便,たくはいびん
おくりもの	贈り物,おくりもの
しゃしん	写真,しゃしん
どうが	動画,どうが
おんがく	音楽,おんがく
えいが	映画,えいが
びじゅつ	美術,びじゅつ
うんどう	運動,うんどう
さんぽ	散歩,さんぽ
りょこう	旅行,りょこう
かんこう	観光,かんこう
おんせん	温泉,おんせん
かいもの	買い物,かいもの
そうじ	掃除,そうじ
せんたく	洗濯,選択
べんきょう	勉強,べんきょう
しゅくだい	宿題,しゅくだい
しけん	試験,私見
じゅぎょう	授業,じゅぎょう
けんきゅう	研究,けんきゅう
もじ	文字,もじ
ことば	言葉,ことば
かんじ	漢字,感じ,幹事
ひらがな	ひらがな,平仮名
かたかな	カタカナ,片仮名
えいご	英語,えいご
にほんご	日本語,にほんご
いみ	意味,いみ
りゆう	理由,りゆう
ほうほう	方法,ほうほう
ないよう	内容,ないよう
けっか	結果,けっか
げんいん	原因,げんいん
もくてき	目的,もくてき
もくひょう	目標,もくひょう
けいかく	計画,けいかく
よてい	予定,よてい
やくそく	約束,やくそく
きぼう	希望,きぼう
あんしん	安心,あんしん
しんぱい	心配,しんぱい
ふあん	不安,ふあん
きもち	気持ち,きもち
きぶん	気分,きぶん
たいちょう	体調,たいちょう
けんこう	健康,けんこう
びょうき	病気,びょうき
けが	怪我,けが
くすり	薬,くすり
あたま	頭,あたま
かお	顔,かお
め	目,芽
みみ	耳,みみ
くち	口,くち
は	歯,葉
のど	喉,のど
くび	首,くび
かた	肩,方,型
うで	腕,うで
て	手,て
ゆび	指,ゆび
むね	胸,むね
おなか	お腹,おなか
せなか	背中,せなか
こし	腰,こし
あし	足,脚
ひざ	膝,ひざ
こころ	心,こころ
からだ	体,身体
いのち	命,いのち
せかい	世界,せかい
くに	国,くに
しゃかい	社会,しゃかい
せいかつ	生活,せいかつ
ぶんか	文化,ぶんか
れきし	歴史,れきし
かがく	科学,化学
しぜん	自然,しぜん
かんきょう	環境,かんきょう
あんぜん	安全,あんぜん
きけん	危険,きけん
じこ	事故,自己
じしん	地震,自信
かじ	火事,家事
けいさつ	警察,けいさつ
しょうぼう	消防,しょうぼう
いち	一,1,位置
に	に,二,2
さん	さん,三,3
よん	四,4,よん
し	し,四,市
ご	五,5,後,語
ろく	六,6,ろく
なな	七,7,なな
しち	七,7,しち
はち	八,8,はち
きゅう	九,9,急
く	九,区,苦
じゅう	十,10,重
ひゃく	百,100
せん	千,1000,線
まん	万,10000
ぜんぶ	全部,ぜんぶ
すべて	全て,すべて
みんな	みんな,皆
たくさん	たくさん,沢山
おおぜい	大勢,おおぜい
すこし	少し,すこし
ちょっと	ちょっと,一寸
ぜんぜん	全然,ぜんぜん
まったく	全く,まったく
とても	とても,迚も
すごく	凄く,すごく
たいへん	大変,たいへん
かなり	かなり,可成り
けっこう	結構,けっこう
ちょうど	丁度,ちょうど
だいたい	大体,だいたい
ほぼ	ほぼ,略
おそらく	恐らく,おそらく
たぶん	多分,たぶん
きっと	きっと,屹度
かならず	必ず,かならず
ぜったい	絶対,ぜったい
とくに	特に,とくに
べつに	別に,べつに
じつは	実は,じつは
やはり	やはり,矢張り
やっぱり	やっぱり,矢張り
もちろん	勿論,もちろん
とりあえず	取り敢えず,とりあえず
そろそろ	そろそろ,徐々
ようやく	漸く,ようやく
やっと	やっと,漸と
ついに	遂に,ついに
いきなり	いきなり,行き成り
とつぜん	突然,とつぜん
きゅうに	急に,きゅうに
すぐに	直ぐに,すぐに
すぐ	直ぐ,すぐ
いつも	いつも,何時も
ときどき	時々,ときどき
たまに	たまに,偶に
めったに	滅多に,めったに
ふだん	普段,ふだん
つねに	常に,つねに
ずっと	ずっと,直っと
まだ	まだ,未だ
もう	もう,既に
すでに	既に,すでに
これから	これから,此れから
いままで	今まで,いままで
さいきん	最近,さいきん
このあいだ	この間,此の間
こないだ	こないだ,この間
さきほど	先ほど,先程
これ	これ,此れ
それ	それ,其れ
あれ	あれ,彼れ
どれ	どれ,何れ
この	この,此の
その	その,其の
あの	あの,彼の
どの	どの,何の
ここ	ここ,此処
そこ	そこ,其処
あそこ	あそこ,彼処
どこ	どこ,何処
こちら	こちら,此方
そちら	そちら,其方
あちら	あちら,彼方
どちら	どちら,何方
こっち	こっち,此方
そっち	そっち,其方
あっち	あっち,彼方
どっち	どっち,何方
いつ	いつ,何時
だれ	誰,だれ
どなた	どなた,何方
なに	何,なに
なん	何,なん
なぜ	なぜ,何故
どうして	どうして,如何して
どう	どう,如何
いかが	如何,いかが
どのくらい	どのくらい,どの位
いくら	幾ら,いくら
いくつ	幾つ,いくつ
なぜなら	なぜなら,何故なら
しかし	しかし,然し
だが	だが,然し
けれど	けれど,けれど
けれども	けれども,けれども
でも	でも,然し
だけど	だけど,然し
そして	そして,然して
それから	それから,其れから
それに	それに,其れに
さらに	更に,さらに
また	また,又
または	又は,または
あるいは	或いは,あるいは
もしくは	若しくは,もしくは
つまり	つまり,詰まり
すなわち	即ち,すなわち
たとえば	例えば,たとえば
ちなみに	因みに,ちなみに
ところで	所で,ところで
さて	さて,扨
では	では,それでは
それでは	それでは,其れでは
だから	だから,其れ故
したがって	従って,したがって
そのため	そのため,其の為
なのに	なのに,其れなのに
ただ	ただ,唯,無料
もっとも	最も,尤も
せめて	せめて,攻めて
もし	もし,若し
まんがいち	万が一,まんがいち
        """)
    }

    private fun loadPlacesAndBusiness() {
        loadBlock("""
がっこう	学校,がっこう
しょうがっこう	小学校,しょうがっこう
ちゅうがっこう	中学校,ちゅうがっこう
こうこう	高校,高等学校
だいがく	大学,だいがく
かいしゃ	会社,かいしゃ
ほんしゃ	本社,ほんしゃ
してん	支店,視点
えいぎょうしょ	営業所,えいぎょうしょ
こうじょう	工場,向上
そうこ	倉庫,そうこ
じむしょ	事務所,じむしょ
おふぃす	オフィス,おふぃす
みせ	店,みせ
びょういん	病院,美容院
いいん	医院,委員
やっきょく	薬局,やっきょく
ぎんこう	銀行,ぎんこう
ゆうびんきょく	郵便局,ゆうびんきょく
やくしょ	役所,やくしょ
しやくしょ	市役所,しやくしょ
けんちょう	県庁,けんちょう
としょかん	図書館,としょかん
びじゅつかん	美術館,びじゅつかん
はくぶつかん	博物館,はくぶつかん
こうえん	公園,公演,講演
えき	駅,液
くうこう	空港,くうこう
みなと	港,みなと
どうろ	道路,どうろ
こうそくどうろ	高速道路,こうそくどうろ
ちゅうしゃじょう	駐車場,ちゅうしゃじょう
でんしゃ	電車,でんしゃ
しんかんせん	新幹線,しんかんせん
ちかてつ	地下鉄,ちかてつ
くるま	車,くるま
じどうしゃ	自動車,じどうしゃ
じてんしゃ	自転車,じてんしゃ
ひこうき	飛行機,ひこうき
ふね	船,舟
ばしょ	場所,ばしょ
ちず	地図,ちず
ほうこう	方向,ほうこう
みぎ	右,みぎ
ひだり	左,ひだり
まえ	前,まえ
うしろ	後ろ,うしろ
うえ	上,うえ
した	下,した
なか	中,仲
そと	外,そと
となり	隣,となり
ちかく	近く,知覚
とおく	遠く,とおく
きた	北,来た
みなみ	南,みなみ
ひがし	東,ひがし
にし	西,にし
にほん	日本,二本
にっぽん	日本,にっぽん
ほっかいどう	北海道,ほっかいどう
あおもり	青森,あおもり
いわて	岩手,いわて
みやぎ	宮城,みやぎ
せんだい	仙台,せんだい
あきた	秋田,あきた
やまがた	山形,やまがた
ふくしま	福島,ふくしま
いばらき	茨城,いばらき
いばらきけん	茨城県,いばらきけん
こが	古河,こが
こがし	古河市,こがし
みと	水戸,みと
つくば	つくば,筑波
とちぎ	栃木,とちぎ
うつのみや	宇都宮,うつのみや
ぐんま	群馬,ぐんま
さいたま	埼玉,さいたま
ちば	千葉,ちば
とうきょう	東京,とうきょう
とうきょうと	東京都,とうきょうと
しんじゅく	新宿,しんじゅく
しぶや	渋谷,しぶや
いけぶくろ	池袋,いけぶくろ
ぎんざ	銀座,ぎんざ
あきはばら	秋葉原,あきはばら
うえの	上野,うえの
しながわ	品川,しながわ
かながわ	神奈川,かながわ
よこはま	横浜,よこはま
かわさき	川崎,かわさき
にいがた	新潟,にいがた
とやま	富山,とやま
いしかわ	石川,いしかわ
かなざわ	金沢,かなざわ
ふくい	福井,ふくい
やまなし	山梨,やまなし
ながの	長野,ながの
ぎふ	岐阜,ぎふ
しずおか	静岡,しずおか
あいち	愛知,あいち
なごや	名古屋,なごや
みえ	三重,みえ
しが	滋賀,しが
きょうと	京都,きょうと
おおさか	大阪,おおさか
おおさかふ	大阪府,おおさかふ
うめだ	梅田,うめだ
なんば	難波,なんば
ひょうご	兵庫,ひょうご
こうべ	神戸,こうべ
なら	奈良,なら
わかやま	和歌山,わかやま
とっとり	鳥取,とっとり
しまね	島根,しまね
おかやま	岡山,おかやま
ひろしま	広島,ひろしま
やまぐち	山口,やまぐち
とくしま	徳島,とくしま
かがわ	香川,かがわ
えひめ	愛媛,えひめ
こうち	高知,こうち
ふくおか	福岡,ふくおか
はかた	博多,はかた
さが	佐賀,さが
ながさき	長崎,ながさき
くまもと	熊本,くまもと
おおいた	大分,おおいた
みやざき	宮崎,みやざき
かごしま	鹿児島,かごしま
おきなわ	沖縄,おきなわ
しごと	仕事,しごと
ぎょうむ	業務,ぎょうむ
さぎょう	作業,さぎょう
かいぎ	会議,かいぎ
うちあわせ	打ち合わせ,打合せ
しょうだん	商談,しょうだん
えいぎょう	営業,えいぎょう
はんばい	販売,はんばい
こうにゅう	購入,こうにゅう
ちゅうもん	注文,ちゅうもん
よやく	予約,よやく
けいやく	契約,けいやく
せいきゅう	請求,せいきゅう
しはらい	支払い,支払
ふりこみ	振込,振り込み
りょうしゅうしょ	領収書,りょうしゅうしょ
みつもり	見積もり,見積
のうひん	納品,のうひん
はっそう	発送,発想
はいそう	配送,はいそう
うけとり	受け取り,受取
へんぴん	返品,へんぴん
こうかん	交換,好感
しゅうり	修理,しゅうり
れんらく	連絡,れんらく
ほうこく	報告,ほうこく
そうだん	相談,そうだん
かくにん	確認,かくにん
せつめい	説明,せつめい
あんない	案内,あんない
しょうかい	紹介,照会
しつもん	質問,しつもん
かいとう	回答,解答
へんしん	返信,変身
そうしん	送信,そうしん
じゅしん	受信,じゅしん
でんわ	電話,でんわ
つうわ	通話,つうわ
じゅんび	準備,じゅんび
かいし	開始,かいし
しゅうりょう	終了,しゅうりょう
かんりょう	完了,かんりょう
ちゅうし	中止,ちゅうし
えんき	延期,演技
へんこう	変更,へんこう
しゅうせい	修正,しゅうせい
ついか	追加,ついか
さくじょ	削除,さくじょ
こうしん	更新,行進
ほぞん	保存,ほぞん
せってい	設定,せってい
とうろく	登録,とうろく
けんさく	検索,けんさく
にゅうりょく	入力,にゅうりょく
へんかん	変換,返還
かくてい	確定,かくてい
せんたく	選択,洗濯
けってい	決定,けってい
しょうにん	承認,証人
きょか	許可,きょか
きんし	禁止,きんし
ちゅうい	注意,ちゅうい
たいおう	対応,たいおう
かいけつ	解決,かいけつ
もんだい	問題,もんだい
かだい	課題,かだい
ひつよう	必要,ひつよう
ふよう	不要,ふよう
じゅうよう	重要,じゅうよう
たいせつ	大切,たいせつ
だいじ	大事,だいじ
しりょう	資料,飼料
しょるい	書類,しょるい
ほうこくしょ	報告書,ほうこくしょ
ぎじろく	議事録,ぎじろく
めいし	名刺,名詞
いんさつ	印刷,いんさつ
がめん	画面,がめん
でんげん	電源,でんげん
じゅうでん	充電,じゅうでん
さいきどう	再起動,さいきどう
つうしん	通信,つうしん
せつぞく	接続,せつぞく
あんしょうばんごう	暗証番号,あんしょうばんごう
        """)
    }

    private fun loadKatakanaWords() {
        loadBlock("""
すまほ	スマホ
すまーとふぉん	スマートフォン
ぱそこん	パソコン
のーとぱそこん	ノートパソコン
たぶれっと	タブレット
あぷり	アプリ
しすてむ	システム
でーた	データ
ふぁいる	ファイル
ふぉるだ	フォルダ
だうんろーど	ダウンロード
いんすとーる	インストール
あっぷろーど	アップロード
あっぷでーと	アップデート
いんたーねっと	インターネット
わいふぁい	Wi-Fi,ワイファイ
ぶるーとぅーす	Bluetooth,ブルートゥース
めーる	メール
めっせーじ	メッセージ
ちゃっと	チャット
らいん	LINE,ライン
すけじゅーる	スケジュール
かれんだー	カレンダー
みーてぃんぐ	ミーティング
ぷろじぇくと	プロジェクト
ぷれぜん	プレゼン
こぴー	コピー
ぺーすと	ペースト
くりっぷぼーど	クリップボード
ばってりー	バッテリー
かめら	カメラ
びでお	ビデオ
てれび	テレビ
らじお	ラジオ
にゅーす	ニュース
すぽーつ	スポーツ
さっかー	サッカー
やきゅう	野球
てにす	テニス
ごるふ	ゴルフ
ほてる	ホテル
れすとらん	レストラン
かふぇ	カフェ
こんびに	コンビニ
すーぱー	スーパー
でぱーと	デパート
えれべーたー	エレベーター
えすかれーたー	エスカレーター
えあこん	エアコン
といれ	トイレ
べっど	ベッド
てーぶる	テーブル
そふぁ	ソファ
どあ	ドア
ぱん	パン
こーひー	コーヒー,珈琲
じゅーす	ジュース
みるく	ミルク
びーる	ビール
わいん	ワイン
らーめん	ラーメン
かれー	カレー
はんばーぐ	ハンバーグ
すてーき	ステーキ
さらだ	サラダ
けーき	ケーキ
ちょこれーと	チョコレート
あいすくりーむ	アイスクリーム
あいす	アイス
ふるーつ	フルーツ
ばなな	バナナ
りんご	リンゴ,林檎
おれんじ	オレンジ
いちご	イチゴ,苺
れもん	レモン
とまと	トマト
きゃべつ	キャベツ
れたす	レタス
ぽてと	ポテト
ちきん	チキン
ぽーく	ポーク
びーふ	ビーフ
さーもん	サーモン
まぐろ	マグロ,鮪
えび	エビ,海老
かに	カニ,蟹
ちーず	チーズ
ばたー	バター
よーぐると	ヨーグルト
さんどいっち	サンドイッチ
ぴざ	ピザ
ぱすた	パスタ
すーぷ	スープ
そーす	ソース
まよねーず	マヨネーズ
けちゃっぷ	ケチャップ
ちけっと	チケット
ぱすぽーと	パスポート
くれじっとかーど	クレジットカード
かーど	カード
ぽいんと	ポイント
くーぽん	クーポン
せーる	セール
ぷれぜんと	プレゼント
ぎふと	ギフト
いべんと	イベント
ぱーてぃー	パーティー
くりすます	クリスマス
はろうぃん	ハロウィン
ばれんたいん	バレンタイン
ごーるでんうぃーく	ゴールデンウィーク
        """)
    }

    private enum class VerbType {
        ICHIDAN, GODAN_K, GODAN_G, GODAN_S, GODAN_T, GODAN_N, GODAN_B, GODAN_M, GODAN_R, GODAN_W, SURU, KURU
    }

    private fun registerVerb(kanaStem: String, kanjiStem: String, type: VerbType) {
        when (type) {
            VerbType.ICHIDAN -> {
                addEntry(kanaStem + "る", kanjiStem + "る")
                addEntry(kanaStem + "ます", kanjiStem + "ます")
                addEntry(kanaStem + "ました", kanjiStem + "ました")
                addEntry(kanaStem + "ません", kanjiStem + "ません")
                addEntry(kanaStem + "ない", kanjiStem + "ない")
                addEntry(kanaStem + "なかった", kanjiStem + "なかった")
                addEntry(kanaStem + "た", kanjiStem + "た")
                addEntry(kanaStem + "て", kanjiStem + "て")
                addEntry(kanaStem + "てる", kanjiStem + "てる")
                addEntry(kanaStem + "ている", kanjiStem + "ている")
                addEntry(kanaStem + "ています", kanjiStem + "ています")
                addEntry(kanaStem + "てます", kanjiStem + "てます")
                addEntry(kanaStem + "たい", kanjiStem + "たい")
                addEntry(kanaStem + "たかった", kanjiStem + "たかった")
                addEntry(kanaStem + "られる", kanjiStem + "られる")
                addEntry(kanaStem + "られない", kanjiStem + "られない")
                addEntry(kanaStem + "よう", kanjiStem + "よう")
                addEntry(kanaStem + "れば", kanjiStem + "れば")
                addEntry(kanaStem + "ろ", kanjiStem + "ろ")
            }
            VerbType.GODAN_K -> {
                addEntry(kanaStem + "く", kanjiStem + "く")
                addEntry(kanaStem + "きます", kanjiStem + "きます")
                addEntry(kanaStem + "きました", kanjiStem + "きました")
                addEntry(kanaStem + "きません", kanjiStem + "きません")
                addEntry(kanaStem + "かない", kanjiStem + "かない")
                addEntry(kanaStem + "かなかった", kanjiStem + "かなかった")
                addEntry(kanaStem + "いた", kanjiStem + "いた")
                addEntry(kanaStem + "いて", kanjiStem + "いて")
                addEntry(kanaStem + "いてる", kanjiStem + "いてる")
                addEntry(kanaStem + "いている", kanjiStem + "いている")
                addEntry(kanaStem + "いています", kanjiStem + "いています")
                addEntry(kanaStem + "きたい", kanjiStem + "きたい")
                addEntry(kanaStem + "ける", kanjiStem + "ける")
                addEntry(kanaStem + "けない", kanjiStem + "けない")
                addEntry(kanaStem + "こう", kanjiStem + "こう")
                addEntry(kanaStem + "けば", kanjiStem + "けば")
            }
            VerbType.GODAN_G -> {
                addEntry(kanaStem + "ぐ", kanjiStem + "ぐ")
                addEntry(kanaStem + "ぎます", kanjiStem + "ぎます")
                addEntry(kanaStem + "ぎました", kanjiStem + "ぎました")
                addEntry(kanaStem + "ぎません", kanjiStem + "ぎません")
                addEntry(kanaStem + "がない", kanjiStem + "がない")
                addEntry(kanaStem + "いだ", kanjiStem + "いだ")
                addEntry(kanaStem + "いで", kanjiStem + "いで")
                addEntry(kanaStem + "いでいる", kanjiStem + "いでいる")
                addEntry(kanaStem + "ぎたい", kanjiStem + "ぎたい")
                addEntry(kanaStem + "げる", kanjiStem + "げる")
                addEntry(kanaStem + "ごう", kanjiStem + "ごう")
                addEntry(kanaStem + "げば", kanjiStem + "げば")
            }
            VerbType.GODAN_S -> {
                addEntry(kanaStem + "す", kanjiStem + "す")
                addEntry(kanaStem + "します", kanjiStem + "します")
                addEntry(kanaStem + "しました", kanjiStem + "しました")
                addEntry(kanaStem + "しません", kanjiStem + "しません")
                addEntry(kanaStem + "さない", kanjiStem + "さない")
                addEntry(kanaStem + "した", kanjiStem + "した")
                addEntry(kanaStem + "して", kanjiStem + "して")
                addEntry(kanaStem + "してる", kanjiStem + "してる")
                addEntry(kanaStem + "している", kanjiStem + "している")
                addEntry(kanaStem + "しています", kanjiStem + "しています")
                addEntry(kanaStem + "したい", kanjiStem + "したい")
                addEntry(kanaStem + "せる", kanjiStem + "せる")
                addEntry(kanaStem + "そう", kanjiStem + "そう")
                addEntry(kanaStem + "せば", kanjiStem + "せば")
            }
            VerbType.GODAN_T -> {
                addEntry(kanaStem + "つ", kanjiStem + "つ")
                addEntry(kanaStem + "ちます", kanjiStem + "ちます")
                addEntry(kanaStem + "ちました", kanjiStem + "ちました")
                addEntry(kanaStem + "ちません", kanjiStem + "ちません")
                addEntry(kanaStem + "たない", kanjiStem + "たない")
                addEntry(kanaStem + "った", kanjiStem + "った")
                addEntry(kanaStem + "って", kanjiStem + "って")
                addEntry(kanaStem + "ってる", kanjiStem + "ってる")
                addEntry(kanaStem + "っている", kanjiStem + "っている")
                addEntry(kanaStem + "っています", kanjiStem + "っています")
                addEntry(kanaStem + "ちたい", kanjiStem + "ちたい")
                addEntry(kanaStem + "てる", kanjiStem + "てる")
                addEntry(kanaStem + "とう", kanjiStem + "とう")
                addEntry(kanaStem + "てば", kanjiStem + "てば")
            }
            VerbType.GODAN_N -> {
                addEntry(kanaStem + "ぬ", kanjiStem + "ぬ")
                addEntry(kanaStem + "にます", kanjiStem + "にます")
                addEntry(kanaStem + "なない", kanjiStem + "なない")
                addEntry(kanaStem + "んだ", kanjiStem + "んだ")
                addEntry(kanaStem + "んで", kanjiStem + "んで")
            }
            VerbType.GODAN_B -> {
                addEntry(kanaStem + "ぶ", kanjiStem + "ぶ")
                addEntry(kanaStem + "びます", kanjiStem + "びます")
                addEntry(kanaStem + "びました", kanjiStem + "びました")
                addEntry(kanaStem + "ばない", kanjiStem + "ばない")
                addEntry(kanaStem + "んだ", kanjiStem + "んだ")
                addEntry(kanaStem + "んで", kanjiStem + "んで")
                addEntry(kanaStem + "んでいる", kanjiStem + "んでいる")
                addEntry(kanaStem + "びたい", kanjiStem + "びたい")
                addEntry(kanaStem + "べる", kanjiStem + "べる")
                addEntry(kanaStem + "ぼう", kanjiStem + "ぼう")
            }
            VerbType.GODAN_M -> {
                addEntry(kanaStem + "む", kanjiStem + "む")
                addEntry(kanaStem + "みます", kanjiStem + "みます")
                addEntry(kanaStem + "みました", kanjiStem + "みました")
                addEntry(kanaStem + "みません", kanjiStem + "みません")
                addEntry(kanaStem + "まない", kanjiStem + "まない")
                addEntry(kanaStem + "んだ", kanjiStem + "んだ")
                addEntry(kanaStem + "んで", kanjiStem + "んで")
                addEntry(kanaStem + "んでる", kanjiStem + "んでる")
                addEntry(kanaStem + "んでいる", kanjiStem + "んでいる")
                addEntry(kanaStem + "んでいます", kanjiStem + "んでいます")
                addEntry(kanaStem + "みたい", kanjiStem + "みたい")
                addEntry(kanaStem + "める", kanjiStem + "める")
                addEntry(kanaStem + "もう", kanjiStem + "もう")
                addEntry(kanaStem + "めば", kanjiStem + "めば")
            }
            VerbType.GODAN_R -> {
                addEntry(kanaStem + "る", kanjiStem + "る")
                addEntry(kanaStem + "ります", kanjiStem + "ります")
                addEntry(kanaStem + "りました", kanjiStem + "りました")
                addEntry(kanaStem + "りません", kanjiStem + "りません")
                addEntry(kanaStem + "らない", kanjiStem + "らない")
                addEntry(kanaStem + "らなかった", kanjiStem + "らなかった")
                addEntry(kanaStem + "った", kanjiStem + "った")
                addEntry(kanaStem + "って", kanjiStem + "って")
                addEntry(kanaStem + "ってる", kanjiStem + "ってる")
                addEntry(kanaStem + "っている", kanjiStem + "っている")
                addEntry(kanaStem + "っています", kanjiStem + "っています")
                addEntry(kanaStem + "りたい", kanjiStem + "りたい")
                addEntry(kanaStem + "れる", kanjiStem + "れる")
                addEntry(kanaStem + "れない", kanjiStem + "れない")
                addEntry(kanaStem + "ろう", kanjiStem + "ろう")
                addEntry(kanaStem + "れば", kanjiStem + "れば")
            }
            VerbType.GODAN_W -> {
                addEntry(kanaStem + "う", kanjiStem + "う")
                addEntry(kanaStem + "います", kanjiStem + "います")
                addEntry(kanaStem + "いました", kanjiStem + "いました")
                addEntry(kanaStem + "いません", kanjiStem + "いません")
                addEntry(kanaStem + "わない", kanjiStem + "わない")
                addEntry(kanaStem + "わなかった", kanjiStem + "わなかった")
                addEntry(kanaStem + "った", kanjiStem + "った")
                addEntry(kanaStem + "って", kanjiStem + "って")
                addEntry(kanaStem + "ってる", kanjiStem + "ってる")
                addEntry(kanaStem + "っている", kanjiStem + "っている")
                addEntry(kanaStem + "っています", kanjiStem + "っています")
                addEntry(kanaStem + "いたい", kanjiStem + "いたい")
                addEntry(kanaStem + "える", kanjiStem + "える")
                addEntry(kanaStem + "えない", kanjiStem + "えない")
                addEntry(kanaStem + "おう", kanjiStem + "おう")
                addEntry(kanaStem + "えば", kanjiStem + "えば")
            }
            VerbType.SURU -> {
                addEntry(kanaStem, kanjiStem)
                addEntry(kanaStem + "する", kanjiStem + "する")
                addEntry(kanaStem + "します", kanjiStem + "します")
                addEntry(kanaStem + "しました", kanjiStem + "しました")
                addEntry(kanaStem + "しません", kanjiStem + "しません")
                addEntry(kanaStem + "しない", kanjiStem + "しない")
                addEntry(kanaStem + "しなかった", kanjiStem + "しなかった")
                addEntry(kanaStem + "した", kanjiStem + "した")
                addEntry(kanaStem + "して", kanjiStem + "して")
                addEntry(kanaStem + "してる", kanjiStem + "してる")
                addEntry(kanaStem + "している", kanjiStem + "している")
                addEntry(kanaStem + "しています", kanjiStem + "しています")
                addEntry(kanaStem + "したい", kanjiStem + "したい")
                addEntry(kanaStem + "できる", kanjiStem + "できる")
                addEntry(kanaStem + "できます", kanjiStem + "できます")
                addEntry(kanaStem + "される", kanjiStem + "される")
                addEntry(kanaStem + "しよう", kanjiStem + "しよう")
                addEntry(kanaStem + "すれば", kanjiStem + "すれば")
            }
            VerbType.KURU -> {
                addEntry("くる", "来る")
                addEntry("きます", "来ます")
                addEntry("きました", "来ました")
                addEntry("きません", "来ません")
                addEntry("こない", "来ない")
                addEntry("こなかった", "来なかった")
                addEntry("きた", "来た")
                addEntry("きて", "来て")
                addEntry("きてる", "来てる")
                addEntry("きている", "来ている")
                addEntry("きています", "来ています")
                addEntry("きたい", "来たい")
                addEntry("こられる", "来られる")
                addEntry("こよう", "来よう")
                addEntry("くれば", "来れば")
            }
        }
    }

    private fun loadConjugatedVerbs() {
        registerVerb("い", "行", VerbType.GODAN_K)
        addEntry("いった", "行った", "言った")
        addEntry("いって", "行って", "言って")
        addEntry("いってる", "行ってる", "言ってる")
        addEntry("いっている", "行っている", "言っている")
        addEntry("いっています", "行っています", "言っています")
        registerVerb("", "", VerbType.KURU)

        val ichidan = listOf(
            "たべ" to "食べ", "み" to "見", "おき" to "起き", "ね" to "寝",
            "あけ" to "開け", "しめ" to "閉め", "はじめ" to "始め", "おえ" to "終え",
            "おしえ" to "教え", "おぼえ" to "覚え", "わすれ" to "忘れ", "かんがえ" to "考え",
            "しらべ" to "調べ", "つたえ" to "伝え", "とどけ" to "届け", "つづけ" to "続け",
            "きめ" to "決め", "かえ" to "変え", "たすけ" to "助け", "しんじ" to "信じ",
            "かんじ" to "感じ", "でき" to "出来", "で" to "出", "いれ" to "入れ",
            "かり" to "借り", "き" to "着", "おり" to "降り", "すぎ" to "過ぎ",
            "たり" to "足り", "のび" to "伸び", "おち" to "落ち", "あつめ" to "集め",
            "ならべ" to "並べ", "くらべ" to "比べ", "そだて" to "育て", "たて" to "建て",
            "すて" to "捨て", "まけ" to "負け", "にげ" to "逃げ", "はれ" to "晴れ",
            "ぬれ" to "濡れ", "こわれ" to "壊れ", "おれ" to "折れ", "きれ" to "切れ",
            "われ" to "割れ", "よごれ" to "汚れ", "つかれ" to "疲れ", "なれ" to "慣れ",
            "うまれ" to "生まれ", "いき" to "生き", "かけ" to "掛け", "つけ" to "付け",
            "とめ" to "止め", "あきらめ" to "諦め", "みつけ" to "見つけ", "うけ" to "受け",
            "あげ" to "上げ", "さげ" to "下げ", "ひろげ" to "広げ", "まとめ" to "まとめ",
            "ふえ" to "増え", "へり" to "減り", "もえ" to "燃え", "きえ" to "消え"
        )
        for ((k, j) in ichidan) registerVerb(k, j, VerbType.ICHIDAN)

        val godanK = listOf(
            "か" to "書", "き" to "聞", "はたら" to "働", "ある" to "歩",
            "な" to "泣", "さ" to "咲", "ひら" to "開", "うご" to "動",
            "とど" to "届", "つづ" to "続", "お" to "置", "ひ" to "引",
            "ふ" to "吹", "や" to "焼", "た" to "炊", "ま" to "巻",
            "は" to "履", "だ" to "抱", "みが" to "磨", "かがや" to "輝",
            "おどろ" to "驚", "きづ" to "気づ", "おちつ" to "落ち着", "ちかづ" to "近づ",
            "かたづ" to "片づ", "つ" to "着", "と" to "解", "わ" to "沸"
        )
        for ((k, j) in godanK) registerVerb(k, j, VerbType.GODAN_K)

        val godanG = listOf(
            "いそ" to "急", "およ" to "泳", "ぬ" to "脱", "さわ" to "騒",
            "そそ" to "注", "ふせ" to "防", "かせ" to "稼", "つな" to "繋"
        )
        for ((k, j) in godanG) registerVerb(k, j, VerbType.GODAN_G)

        val godanS = listOf(
            "はな" to "話", "だ" to "出", "かえ" to "返", "わた" to "渡",
            "さが" to "探", "なお" to "直", "お" to "押", "け" to "消",
            "か" to "貸", "さ" to "指", "た" to "足", "ふや" to "増や",
            "へら" to "減ら", "ひや" to "冷や", "もや" to "燃や", "ぬら" to "濡ら",
            "かわか" to "乾か", "うごか" to "動か", "おこ" to "起こ", "おと" to "落と",
            "のこ" to "残", "こわ" to "壊", "たお" to "倒", "なが" to "流",
            "とば" to "飛ば", "のば" to "伸ば", "まわ" to "回", "とお" to "通",
            "ゆる" to "許", "ため" to "試", "しめ" to "示", "あらわ" to "表",
            "くら" to "暮ら", "すご" to "過ご", "めざ" to "目指", "おもいだ" to "思い出",
            "とりだ" to "取り出", "ひきだ" to "引き出"
        )
        for ((k, j) in godanS) registerVerb(k, j, VerbType.GODAN_S)

        val godanT = listOf(
            "ま" to "待", "も" to "持", "た" to "立", "か" to "勝",
            "う" to "打", "そだ" to "育", "やくだ" to "役立", "めだ" to "目立"
        )
        for ((k, j) in godanT) registerVerb(k, j, VerbType.GODAN_T)

        val godanB = listOf(
            "あそ" to "遊", "えら" to "選", "よ" to "呼", "と" to "飛",
            "はこ" to "運", "なら" to "並", "よろこ" to "喜", "まな" to "学",
            "むす" to "結", "さけ" to "叫", "ころ" to "転", "うか" to "浮か"
        )
        for ((k, j) in godanB) registerVerb(k, j, VerbType.GODAN_B)

        val godanM = listOf(
            "よ" to "読", "の" to "飲", "やす" to "休", "す" to "住",
            "すす" to "進", "たの" to "頼", "たのし" to "楽し", "かなし" to "悲し",
            "くるし" to "苦し", "なや" to "悩", "いた" to "痛", "ぬす" to "盗",
            "つつ" to "包", "く" to "組", "ふ" to "踏", "か" to "噛",
            "しず" to "沈", "つ" to "積", "のぞ" to "望", "かこ" to "囲", "こ" to "込"
        )
        for ((k, j) in godanM) registerVerb(k, j, VerbType.GODAN_M)

        val godanR = listOf(
            "かえ" to "帰", "つく" to "作", "う" to "売", "し" to "知",
            "の" to "乗", "ふ" to "降", "と" to "取", "き" to "切",
            "はし" to "走", "はい" to "入", "い" to "要", "おく" to "送",
            "おわ" to "終わ", "はじま" to "始ま", "かわ" to "変わ", "たすか" to "助か",
            "みつか" to "見つか", "うか" to "受か", "かか" to "かか", "あが" to "上が",
            "さが" to "下が", "ひろが" to "広が", "あつま" to "集ま", "きま" to "決ま",
            "しま" to "閉ま", "とま" to "止ま", "もど" to "戻", "とお" to "通",
            "まも" to "守", "やぶ" to "破", "お" to "折", "わ" to "割",
            "は" to "貼", "ぬ" to "塗", "つ" to "釣", "さわ" to "触",
            "すわ" to "座", "ねむ" to "眠", "おこ" to "怒", "いの" to "祈",
            "ひか" to "光", "すべ" to "滑", "しゃべ" to "喋", "がんば" to "頑張",
            "こま" to "困", "あま" to "余", "くも" to "曇", "こお" to "凍",
            "ふと" to "太", "のこ" to "残", "のぼ" to "登", "わた" to "渡",
            "あた" to "当た", "はか" to "測", "くば" to "配", "かざ" to "飾",
            "にぎ" to "握", "け" to "蹴", "けず" to "削", "しぼ" to "絞",
            "しば" to "縛", "あやま" to "謝", "ことわ" to "断", "うけたまわ" to "承"
        )
        for ((k, j) in godanR) registerVerb(k, j, VerbType.GODAN_R)

        val godanW = listOf(
            "か" to "買", "つか" to "使", "あ" to "会", "い" to "言",
            "おも" to "思", "わら" to "笑", "あら" to "洗", "はら" to "払",
            "うた" to "歌", "てつだ" to "手伝", "たたか" to "戦", "あらそ" to "争",
            "きそ" to "競", "まよ" to "迷", "かよ" to "通", "いわ" to "祝",
            "ねが" to "願", "ねら" to "狙", "ひろ" to "拾", "す" to "吸",
            "ぬ" to "縫", "よ" to "酔", "きら" to "嫌", "うたが" to "疑",
            "したが" to "従", "ともな" to "伴", "おぎな" to "補", "やしな" to "養",
            "うしな" to "失", "あつか" to "扱", "やと" to "雇", "さそ" to "誘"
        )
        for ((k, j) in godanW) registerVerb(k, j, VerbType.GODAN_W)

        val suruVerbs = listOf(
            "べんきょう" to "勉強", "れんらく" to "連絡", "かくにん" to "確認", "じゅんび" to "準備",
            "よやく" to "予約", "そうだん" to "相談", "ほうこく" to "報告", "せつめい" to "説明",
            "あんない" to "案内", "しょうかい" to "紹介", "しつもん" to "質問", "かいとう" to "回答",
            "へんしん" to "返信", "そうしん" to "送信", "じゅしん" to "受信", "ほぞん" to "保存",
            "さくじょ" to "削除", "へんこう" to "変更", "ついか" to "追加", "こうしん" to "更新",
            "せってい" to "設定", "けんさく" to "検索", "とうろく" to "登録", "いんさつ" to "印刷",
            "じゅうでん" to "充電", "さいきどう" to "再起動", "うんてん" to "運転", "いどう" to "移動",
            "しゅっぱつ" to "出発", "とうちゃく" to "到着", "きたく" to "帰宅", "がいしゅつ" to "外出",
            "かいもの" to "買い物", "りょうり" to "料理", "そうじ" to "掃除", "せんたく" to "洗濯",
            "うんどう" to "運動", "さんぽ" to "散歩", "りょこう" to "旅行", "しゅくはく" to "宿泊",
            "きゅうけい" to "休憩", "すいみん" to "睡眠", "しょくじ" to "食事", "ちゅうもん" to "注文",
            "しはらい" to "支払い", "けいさん" to "計算", "けいかく" to "計画", "かいし" to "開始",
            "しゅうりょう" to "終了", "かんりょう" to "完了", "せいこう" to "成功", "しっぱい" to "失敗",
            "どりょく" to "努力", "おうえん" to "応援", "かんしゃ" to "感謝", "しゃざい" to "謝罪",
            "やくそく" to "約束", "さんか" to "参加", "しゅっせき" to "出席", "けっせき" to "欠席",
            "ちこく" to "遅刻", "そうたい" to "早退", "ざんぎょう" to "残業", "しゅっちょう" to "出張",
            "かいぎ" to "会議", "うちあわせ" to "打ち合わせ", "ていあん" to "提案", "しょうにん" to "承認",
            "けいやく" to "契約", "こうにゅう" to "購入", "はんばい" to "販売", "しゅうり" to "修理",
            "こうかん" to "交換", "へんぴん" to "返品", "かいけつ" to "解決", "たいおう" to "対応",
            "ちゅうい" to "注意", "いしき" to "意識", "しゅうちゅう" to "集中", "りかい" to "理解",
            "きおく" to "記憶", "はんだん" to "判断", "せんたく" to "選択", "けってい" to "決定"
        )
        for ((k, j) in suruVerbs) registerVerb(k, j, VerbType.SURU)
    }

    private fun registerIAdj(kanaStem: String, kanjiStem: String) {
        addEntry(kanaStem + "い", kanjiStem + "い")
        addEntry(kanaStem + "いです", kanjiStem + "いです")
        addEntry(kanaStem + "く", kanjiStem + "く")
        addEntry(kanaStem + "くない", kanjiStem + "くない")
        addEntry(kanaStem + "くないです", kanjiStem + "くないです")
        addEntry(kanaStem + "かった", kanjiStem + "かった")
        addEntry(kanaStem + "かったです", kanjiStem + "かったです")
        addEntry(kanaStem + "くなかった", kanjiStem + "くなかった")
        addEntry(kanaStem + "くて", kanjiStem + "くて")
        addEntry(kanaStem + "ければ", kanjiStem + "ければ")
        addEntry(kanaStem + "さ", kanjiStem + "さ")
    }

    private fun registerNaAdj(kanaStem: String, kanjiStem: String) {
        addEntry(kanaStem, kanjiStem)
        addEntry(kanaStem + "な", kanjiStem + "な")
        addEntry(kanaStem + "に", kanjiStem + "に")
        addEntry(kanaStem + "だ", kanjiStem + "だ")
        addEntry(kanaStem + "です", kanjiStem + "です")
        addEntry(kanaStem + "でした", kanjiStem + "でした")
        addEntry(kanaStem + "じゃない", kanjiStem + "じゃない")
        addEntry(kanaStem + "ではない", kanjiStem + "ではない")
    }

    private fun loadConjugatedAdjectives() {
        val iAdjs = listOf(
            "あたらし" to "新し", "ふる" to "古", "おおき" to "大き", "ちいさ" to "小さ",
            "たか" to "高", "ひく" to "低", "やす" to "安", "はや" to "早",
            "おそ" to "遅", "よ" to "良", "わる" to "悪", "なが" to "長",
            "みじか" to "短", "ひろ" to "広", "せま" to "狭", "おも" to "重",
            "かる" to "軽", "つよ" to "強", "よわ" to "弱", "あかる" to "明る",
            "くら" to "暗", "あたたか" to "暖か", "すずし" to "涼し", "さむ" to "寒",
            "あつ" to "暑", "つめた" to "冷た", "あま" to "甘", "から" to "辛",
            "すっぱ" to "酸っぱ", "にが" to "苦", "おいし" to "美味し", "まず" to "不味",
            "たのし" to "楽し", "うれし" to "嬉し", "かなし" to "悲し", "さびし" to "寂し",
            "はずかし" to "恥ずかし", "うらやまし" to "羨まし", "くやし" to "悔し", "こわ" to "怖",
            "いた" to "痛", "かゆ" to "痒", "ねむ" to "眠", "いそがし" to "忙し",
            "むずかし" to "難し", "やさし" to "優し", "きびし" to "厳し", "ただし" to "正し",
            "おもしろ" to "面白", "すばらし" to "素晴らし", "すご" to "凄", "かわい" to "可愛",
            "うつくし" to "美し", "きたな" to "汚", "くさ" to "臭", "あぶな" to "危な",
            "わか" to "若", "おさな" to "幼", "かしこ" to "賢", "するど" to "鋭",
            "にぶ" to "鈍", "こまか" to "細か", "ふと" to "太", "ほそ" to "細",
            "あつ" to "厚", "うす" to "薄", "ふか" to "深", "あさ" to "浅",
            "とお" to "遠", "ちか" to "近", "おお" to "多", "すくな" to "少な",
            "めずらし" to "珍し", "ほし" to "欲し", "まる" to "丸", "しろ" to "白",
            "くろ" to "黒", "あか" to "赤", "あお" to "青", "きいろ" to "黄色", "ちゃいろ" to "茶色"
        )
        for ((k, j) in iAdjs) registerIAdj(k, j)
        addEntry("いい", "いい", "良い")
        addEntry("はやい", "早い", "速い")
        addEntry("あつい", "暑い", "熱い", "厚い")
        addEntry("やさしい", "優しい", "易しい")

        val naAdjs = listOf(
            "げんき" to "元気", "しずか" to "静か", "にぎやか" to "賑やか", "べんり" to "便利",
            "ふべん" to "不便", "かんたん" to "簡単", "ふくざつ" to "複雑", "じゅうよう" to "重要",
            "ひつよう" to "必要", "ふよう" to "不要", "たいせつ" to "大切", "だいじ" to "大事",
            "あんぜん" to "安全", "きけん" to "危険", "あんしん" to "安心", "ふあん" to "不安",
            "じゆう" to "自由", "しぜん" to "自然", "とくべつ" to "特別", "ふつう" to "普通",
            "いっぱん" to "一般", "ゆうめい" to "有名", "にんき" to "人気", "すてき" to "素敵",
            "きれい" to "綺麗", "せいけつ" to "清潔", "ていねい" to "丁寧", "しんせつ" to "親切",
            "りっぱ" to "立派", "じょうず" to "上手", "へた" to "下手", "とくい" to "得意",
            "にがて" to "苦手", "すき" to "好き", "だいすき" to "大好き", "きらい" to "嫌い",
            "だいじょうぶ" to "大丈夫", "むり" to "無理", "むだ" to "無駄", "たいくつ" to "退屈",
            "ひま" to "暇", "まじめ" to "真面目", "しょうじき" to "正直", "すなお" to "素直",
            "おだやか" to "穏やか", "さわやか" to "爽やか", "あざやか" to "鮮やか", "ゆたか" to "豊か",
            "たしか" to "確か", "あきらか" to "明らか", "せいかく" to "正確", "てきとう" to "適当",
            "しんけん" to "真剣", "ひっし" to "必死", "まんぞく" to "満足", "ふまん" to "不満",
            "しあわせ" to "幸せ", "けんこう" to "健康", "しんせん" to "新鮮", "ほうふ" to "豊富",
            "きちょう" to "貴重", "かいてき" to "快適", "かんぺき" to "完璧"
        )
        for ((k, j) in naAdjs) registerNaAdj(k, j)
    }

    private val PARTICLES_AND_SUFFIXES: Map<String, String> = mapOf(
        "は" to "は", "が" to "が", "を" to "を", "に" to "に", "で" to "で",
        "と" to "と", "も" to "も", "の" to "の", "へ" to "へ", "か" to "か",
        "よ" to "よ", "ね" to "ね", "な" to "な", "わ" to "わ", "ぞ" to "ぞ",
        "から" to "から", "まで" to "まで", "より" to "より", "だけ" to "だけ",
        "しか" to "しか", "ほど" to "程", "くらい" to "くらい", "ぐらい" to "ぐらい",
        "など" to "など", "って" to "って", "ても" to "ても", "でも" to "でも",
        "のに" to "のに", "ので" to "ので", "けど" to "けど", "けれど" to "けれど",
        "ながら" to "ながら", "たり" to "たり", "だり" to "だり",
        "さん" to "さん", "さま" to "様", "くん" to "君", "ちゃん" to "ちゃん",
        "たち" to "たち", "えん" to "円", "じ" to "時", "ふん" to "分", "ぷん" to "分",
        "びょう" to "秒", "にち" to "日", "がつ" to "月", "ねん" to "年", "しゅう" to "週",
        "かい" to "回", "こ" to "個", "まい" to "枚", "ほん" to "本", "ぽん" to "本",
        "ぼん" to "本", "さつ" to "冊", "だい" to "台", "ひき" to "匹", "ぴき" to "匹",
        "びき" to "匹", "にん" to "人", "めい" to "名", "ばん" to "番", "ごう" to "号",
        "さい" to "歳", "わり" to "割", "ばい" to "倍", "ど" to "度", "けん" to "件",
        "てん" to "点", "しゅるい" to "種類", "いろ" to "色", "えき" to "駅",
        "けん" to "県", "し" to "市", "く" to "区", "まち" to "町", "むら" to "村"
    )
}
