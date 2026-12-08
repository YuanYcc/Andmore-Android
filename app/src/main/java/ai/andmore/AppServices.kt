package ai.andmore

import ai.andmore.agent.Http
import ai.andmore.agent.StreamingModels
import ai.andmore.auth.ChatGptAccounts
import ai.andmore.auth.ChatGptAuthorization
import ai.andmore.store.LocalStore
import ai.andmore.linux.LocalLinux
import android.content.Context

internal class AppServices private constructor(context: Context) {
    val store = LocalStore(context)
    val http = Http()
    val models = StreamingModels(http)
    val accounts = ChatGptAccounts(store, ChatGptAuthorization(http))
    val linux by lazy { LocalLinux(context) }

    companion object {
        @Volatile private var instance: AppServices? = null
        fun of(context: Context): AppServices = instance ?: synchronized(this) {
            instance ?: AppServices(context.applicationContext).also { instance = it }
        }
    }
}
