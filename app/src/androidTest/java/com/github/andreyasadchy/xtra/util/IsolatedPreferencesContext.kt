package com.github.andreyasadchy.xtra.util

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.io.Closeable
import java.util.UUID

/** prefs() resolves applicationContext before looking up the default and encrypted stores. */
internal class IsolatedPreferencesContext(base: Context) : ContextWrapper(base), Closeable {
    private val prefix = "test-${UUID.randomUUID()}-"
    private val stores = mutableSetOf<String>()

    override fun getApplicationContext(): Context = this

    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        val store = prefix + name
        stores.add(store)
        return baseContext.getSharedPreferences(store, mode)
    }

    override fun close() {
        stores.forEach(baseContext::deleteSharedPreferences)
    }
}
