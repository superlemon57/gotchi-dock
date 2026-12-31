package io.github.gotchidock

import android.app.Application

class DockApp : Application() {
    val store by lazy { Store(this) }
    val dock by lazy { Dock(this, store) }
}

val android.content.Context.dock get() = (applicationContext as DockApp).dock
