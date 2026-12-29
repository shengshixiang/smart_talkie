package com.smarttalkie

import java.net.URI

/** Keep the external /talkie/ prefix. Never resolve an absolute /api path over it. */
class ServerAddress(input: String, debug: Boolean) {
    val base: String
    init {
        val uri = URI(input.trim())
        require(uri.host != null && uri.userInfo == null && uri.rawQuery == null && uri.rawFragment == null) {
            "请输入完整服务器地址，不含账号、查询参数或片段"
        }
        val local = debug && uri.scheme == "http" && uri.host in setOf("127.0.0.1", "10.0.2.2") &&
            uri.port == 17880 && uri.path.orEmpty() in setOf("", "/")
        require(uri.scheme == "https" || local) { "正式连接必须使用 HTTPS；调试仅允许本机 17880 端口" }
        require(!uri.rawPath.orEmpty().contains("..") && !uri.rawPath.orEmpty().contains('%')) { "服务器路径无效" }
        base = input.trim().trimEnd('/') + "/"
    }
    fun http(path: String) = base + path.trimStart('/')
    fun webSocket() = http("ws").replaceFirst("https://", "wss://").replaceFirst("http://", "ws://")
}
