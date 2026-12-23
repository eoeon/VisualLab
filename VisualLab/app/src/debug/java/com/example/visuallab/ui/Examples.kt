package com.example.visuallab.ui

import com.example.visuallab.R

// Debug-only fixtures. Never include these in the user's observations or drafts.
object Examples {
    val photos = listOf(
        PreviewPhoto(R.drawable.portrait, "겨울의 초상"),
        PreviewPhoto(R.drawable.flowers, "꽃길 산책"),
        PreviewPhoto(R.drawable.cafe, "오후의 창가"),
        PreviewPhoto(R.drawable.shirt, "오후의 빛"),
        PreviewPhoto(R.drawable.yellow, "귤빛 거리"),
        PreviewPhoto(R.drawable.street, "거리의 코트"),
        PreviewPhoto(R.drawable.fabric, "코트의 결")
    )
    val goals = listOf(
        GoalExample("도달", listOf(12840, 9560, 7810, 6590, 5370), "명"),
        GoalExample("저장", listOf(214, 358, 175, 128, 106), "회"),
        GoalExample("공유", listOf(74, 98, 136, 53, 36), "회"),
        GoalExample("프로필 방문", listOf(288, 301, 249, 396, 162), "회"),
        GoalExample("팔로우", listOf(25, 38, 22, 31, 72), "회")
    )
}
