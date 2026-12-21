package com.sameerasw.airsync.utils

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

object TabNavigator {
    const val PAGE_REMOTE = 1

    private val _requests = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    val requests: SharedFlow<Int> = _requests

    fun requestPage(page: Int) {
        _requests.tryEmit(page)
    }
}
