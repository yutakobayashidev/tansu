package com.yutakobayashi.yosuga.domain

/**
 * 解析の由来。どのモデルと指示で、いつ読んだか（ADR 0017）。
 *
 * モデルが新しくなったときに、古いモデルで読んだ名刺を選んで解析し直せるように残す。
 *
 * @property model 解析に使ったモデルの名前。認証方式が名前を持たなければ `null`。
 * @property promptVersion 指示文と出力スキーマから求めた識別子。どちらかを変えると変わる。
 * @property analyzedAtMillis 読み取り結果を受け取った時刻（エポックからのミリ秒）。
 */
data class AnalysisProvenance(val model: String?, val promptVersion: String, val analyzedAtMillis: Long)
