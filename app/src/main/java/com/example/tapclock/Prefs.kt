package com.example.tapclock

import android.content.Context

class Prefs(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences("tapclock", Context.MODE_PRIVATE)

    var target: String
        get() = sp.getString("target", "12:00:00.000") ?: "12:00:00.000"
        set(v) {
            sp.edit().putString("target", v).apply()
        }

    var delayMs: Long
        get() = sp.getLong("delay_ms", 100L)
        set(v) {
            sp.edit().putLong("delay_ms", v).apply()
        }

    var action: ActionType
        get() = ActionType.from(sp.getString("action", ActionType.TAP.name))
        set(v) {
            sp.edit().putString("action", v.name).apply()
        }

    var x: Float
        get() = sp.getFloat("x", -1f)
        set(v) {
            sp.edit().putFloat("x", v).apply()
        }

    var y: Float
        get() = sp.getFloat("y", -1f)
        set(v) {
            sp.edit().putFloat("y", v).apply()
        }

    var swipeDist: Int
        get() = sp.getInt("swipe_dist", 300)
        set(v) {
            sp.edit().putInt("swipe_dist", v).apply()
        }

    var swipeMs: Int
        get() = sp.getInt("swipe_ms", 200)
        set(v) {
            sp.edit().putInt("swipe_ms", v).apply()
        }

    val hasCoord: Boolean
        get() = sp.getFloat("x", -1f) > 0f && sp.getFloat("y", -1f) > 0f

    /** 玄契是否已激活，激活后一直保留 */
    var activated: Boolean
        get() = sp.getBoolean("activated", false)
        set(v) {
            sp.edit().putBoolean("activated", v).apply()
        }
}
