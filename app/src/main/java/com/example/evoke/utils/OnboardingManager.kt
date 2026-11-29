package com.example.evoke.utils

import android.content.Context
import android.util.Log

object OnboardingManager {
    private const val PREFS = "evoke_onboarding"
    private const val KEY_REGISTERED = "registered"

    fun isRegistered(context: Context): Boolean {
        val value = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_REGISTERED, false)
        Log.d("Onboarding", "isRegistered = $value")
        return value
    }

    fun setRegistered(context: Context, value: Boolean) {
        val ok = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_REGISTERED, value).commit()   // commit = written before it returns
        Log.d("Onboarding", "setRegistered($value) saved = $ok")
    }

    fun hasBeenSet(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .contains(KEY_REGISTERED)
}