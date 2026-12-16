package com.example.tapclock

enum class ActionType(val label: String) {
    TAP("点击"),
    SWIPE_LEFT("左滑"),
    SWIPE_RIGHT("右滑"),
    SWIPE_UP("上滑"),
    SWIPE_DOWN("下滑");

    companion object {
        fun from(name: String?): ActionType = values().firstOrNull { it.name == name } ?: TAP
    }
}
