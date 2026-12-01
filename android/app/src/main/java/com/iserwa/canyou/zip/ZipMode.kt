package com.iserwa.canyou.zip

/**
 * 多文件打包模式，对应 PC 版配置项 `zip_mode`（`internal/config/config.go`）。
 *
 * - [STORE]：条目不压缩，条目字节数可精确预估，因此响应能带真实的 `Content-Length`，
 *   浏览器显示百分比进度；缺文件时按声明大小补零（STATUS.md K-9、K-11）。
 * - [DEFLATE]：边压边发，只能分块传输，进度无法按字节推进。
 */
enum class ZipMode(val configValue: String) {
    STORE("store"),
    DEFLATE("deflate");

    companion object {
        /**
         * 归一到合法取值：只有精确的 `deflate` 才是 deflate，其余（空串、乱写、大小写不符）
         * 一律落到 store —— 与 `internal/config/config.go` 的 `if v != ZipModeDeflate` 判定逐字一致。
         */
        fun fromConfig(value: String?): ZipMode =
            if (value == DEFLATE.configValue) DEFLATE else STORE
    }
}
