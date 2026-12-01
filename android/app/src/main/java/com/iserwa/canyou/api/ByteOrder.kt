package com.iserwa.canyou.api

import java.nio.charset.StandardCharsets

/**
 * 名字排序与 Go `sort.Strings` 对齐：按 **UTF-8 字节**比较，而不是 Java 的 UTF-16 码元。
 *
 * 两者在辅助平面字符上结论不同：`～`(U+FF5E) 的 UTF-8 是 `EF BD 9E`，`😀`(U+1F600) 是
 * `F0 9F 98 80`，于是字节序里 `～` 在前；换成 UTF-16 码元比较（`FF5E` 对 `D83D`）就反过来。
 * 目录列表、zip 条目、上传落盘后的列举都要用这一份，否则两端顺序会错位（STATUS.md K-30）。
 */
internal fun compareUtf8(a: String, b: String): Int {
    val x = a.toByteArray(StandardCharsets.UTF_8)
    val y = b.toByteArray(StandardCharsets.UTF_8)
    val common = minOf(x.size, y.size)
    for (i in 0 until common) {
        val diff = (x[i].toInt() and 0xff) - (y[i].toInt() and 0xff)
        if (diff != 0) return diff
    }
    return x.size - y.size
}

/** 按 UTF-8 字节序升序；`List.sortedWith(NAME_ORDER_UTF8)` */
internal val NAME_ORDER_UTF8: Comparator<String> = Comparator { a, b -> compareUtf8(a, b) }
