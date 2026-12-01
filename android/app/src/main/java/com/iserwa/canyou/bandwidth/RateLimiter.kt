package com.iserwa.canyou.bandwidth

/**
 * 传输限速的最小契约：写入前按字节取令牌。
 *
 * PC 版是 `bandwidth.Manager` 的 transfer 包一层 writer；这里把「取令牌」抽出来，
 * 让文件服务、zip、上传各自在写之前调用，而不必再套一层输出流。
 */
fun interface RateLimiter {
    /** 取 [bytes] 个令牌，不足时阻塞等待（或按实现直接放行） */
    fun acquire(bytes: Int)
}
