package com.bunnygate.vpn

import io.nekohasekai.libbox.StringIterator

class StringIterator(private val values: List<String>) : StringIterator {
    private var index = 0
    override fun hasNext(): Boolean = index < values.size
    override fun next(): String = if (index < values.size) values[index++] else ""
    override fun len(): Int = values.size
}