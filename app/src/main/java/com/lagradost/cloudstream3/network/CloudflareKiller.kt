package com.lagradost.cloudstream3.network

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Clean-room pass-through Interceptor matching the CloudStream 3 ABI class reference.
 * Deliberately performs NO anti-bot, CAPTCHA, or Cloudflare challenge bypass; it exists
 * only so plugins that lazily instantiate CloudflareKiller can load and report real HTTP
 * responses honestly.
 */
class CloudflareKiller : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response = chain.proceed(chain.request())
}
