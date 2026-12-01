package dev.moneylog

import android.app.Application
import dev.moneylog.data.Prefs
import dev.moneylog.data.Repository

class MoneyApp : Application() {
    val repository: Repository by lazy { Repository(this) }
    val prefs: Prefs by lazy { Prefs(this) }
    val online: Online by lazy { Online(this, repository) }
}
