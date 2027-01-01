package com.cezar.camera

import android.app.Application

/** Обработка живёт вместе с процессом, а не с экраном. */
class CezarApp : Application() {
    val settings by lazy { AppSettings(this) }
    val processor by lazy { Processor(this, settings) }
}
