package com.lagradost.cloudstream3.plugins

import android.content.Context
import android.content.res.Resources

/**
 * The base class CloudStream plugins extend. CloudStream keeps it in its app rather
 * than its library, so Kumo supplies it under the same name. Plugins that also
 * register "video click actions" (a CloudStream app feature) aren't supported.
 */
abstract class Plugin : BasePlugin() {
    @Throws(Throwable::class)
    open fun load(context: Context) {
        load()
    }

    var resources: Resources? = null

    var openSettings: ((context: Context) -> Unit)? = null
}
