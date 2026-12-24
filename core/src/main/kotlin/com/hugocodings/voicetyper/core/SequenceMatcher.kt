package com.hugocodings.voicetyper.core

/**
 * Port of Python's difflib.SequenceMatcher (no junk, autojunk off), as used by desktop `correction.py`:
 * matching blocks, opcodes and ratio give the same results as the desktop.
 */
class SequenceMatcher<T>(private val a: List<T>, private val b: List<T>) {

    data class Opcode(val tag: String, val i1: Int, val i2: Int, val j1: Int, val j2: Int)

    private val b2j: Map<T, List<Int>> = HashMap<T, MutableList<Int>>().also { m ->
        b.forEachIndexed { j, x -> m.getOrPut(x) { mutableListOf() }.add(j) }
    }

    private fun findLongestMatch(alo: Int, ahi: Int, blo: Int, bhi: Int): Triple<Int, Int, Int> {
        var besti = alo
        var bestj = blo
        var bestsize = 0
        var j2len = HashMap<Int, Int>()
        for (i in alo until ahi) {
            val newj2len = HashMap<Int, Int>()
            for (j in b2j[a[i]] ?: emptyList()) {
                if (j < blo) continue
                if (j >= bhi) break
                val k = (j2len[j - 1] ?: 0) + 1
                newj2len[j] = k
                if (k > bestsize) { besti = i - k + 1; bestj = j - k + 1; bestsize = k }
            }
            j2len = newj2len
        }
        return Triple(besti, bestj, bestsize)
    }

    val matchingBlocks: List<Triple<Int, Int, Int>> by lazy {
        val queue = ArrayDeque<IntArray>().apply { add(intArrayOf(0, a.size, 0, b.size)) }
        val found = mutableListOf<Triple<Int, Int, Int>>()
        while (queue.isNotEmpty()) {
            val (alo, ahi, blo, bhi) = queue.removeLast()
            val (i, j, k) = findLongestMatch(alo, ahi, blo, bhi)
            if (k > 0) {
                found += Triple(i, j, k)
                if (alo < i && blo < j) queue.add(intArrayOf(alo, i, blo, j))
                if (i + k < ahi && j + k < bhi) queue.add(intArrayOf(i + k, ahi, j + k, bhi))
            }
        }
        found.sortWith(compareBy({ it.first }, { it.second }))
        val collapsed = mutableListOf<Triple<Int, Int, Int>>()
        var i1 = 0; var j1 = 0; var k1 = 0
        for ((i2, j2, k2) in found) {
            if (i1 + k1 == i2 && j1 + k1 == j2) k1 += k2
            else {
                if (k1 > 0) collapsed += Triple(i1, j1, k1)
                i1 = i2; j1 = j2; k1 = k2
            }
        }
        if (k1 > 0) collapsed += Triple(i1, j1, k1)
        collapsed += Triple(a.size, b.size, 0)
        collapsed
    }

    fun opcodes(): List<Opcode> {
        var i = 0
        var j = 0
        val out = mutableListOf<Opcode>()
        for ((ai, bj, size) in matchingBlocks) {
            val tag = when {
                i < ai && j < bj -> "replace"
                i < ai -> "delete"
                j < bj -> "insert"
                else -> ""
            }
            if (tag.isNotEmpty()) out += Opcode(tag, i, ai, j, bj)
            i = ai + size; j = bj + size
            if (size > 0) out += Opcode("equal", ai, i, bj, j)
        }
        return out
    }

    fun ratio(): Double {
        val total = a.size + b.size
        if (total == 0) return 1.0
        return 2.0 * matchingBlocks.sumOf { it.third } / total
    }

    companion object {
        fun ofStrings(a: String, b: String) = SequenceMatcher(a.toList(), b.toList())
    }
}
