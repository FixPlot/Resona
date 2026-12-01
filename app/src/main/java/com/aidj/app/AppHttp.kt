package com.aidj.app

import okhttp3.OkHttpClient
import java.net.Proxy
import java.util.concurrent.TimeUnit

object AppHttp {
    val shared: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun withTimeouts(
        connectSec: Long = 12L,
        readSec: Long = 25L,
        writeSec: Long = 15L,
        noProxy: Boolean = false
    ): OkHttpClient =
        shared.newBuilder()
            .connectTimeout(connectSec, TimeUnit.SECONDS)
            .readTimeout(readSec, TimeUnit.SECONDS)
            .writeTimeout(writeSec, TimeUnit.SECONDS)
            .apply { if (noProxy) proxy(Proxy.NO_PROXY) }
            .build()
}
