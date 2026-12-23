package com.example.visuallab.ui

import androidx.annotation.DrawableRes

data class PreviewPhoto(@DrawableRes val image: Int, val title: String)
data class GoalExample(val label: String, val values: List<Int>, val unit: String)
