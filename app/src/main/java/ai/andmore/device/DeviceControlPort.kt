package ai.andmore.device

import ai.andmore.agent.obj
import ai.andmore.agent.str
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class WorkspaceTarget(val kind: Kind, val resource: String) {
    @Serializable enum class Kind { FILE, APP }
}

/** Android 本机与未来 Windows 伴侣端共用的、与传输方式无关的操控契约。 */
interface DeviceControlPort {
    suspend fun capabilities(): ControlCapabilities
    suspend fun execute(command: ControlCommand): ControlResult
}

@Serializable
enum class DevicePlatform { ANDROID, WINDOWS }

@Serializable
enum class ControlOperation { INSPECT_WINDOW, ACTIVATE_CONTROL, ENTER_TEXT, LAUNCH_APP, REVEAL_FILE, LIST_DIRECTORY }

@Serializable
data class ControlCapabilities(val platform: DevicePlatform, val operations: Set<ControlOperation>, val version: Int = 1)

@Serializable
data class ControlCommand(val id: String, val operation: ControlOperation, val target: String,
                          val session: String, val arguments: JsonObject, val version: Int = 1)

@Serializable
enum class ControlResultCode { OK, UNSUPPORTED, DENIED, STALE_OBSERVATION, NOT_FOUND, FAILED }

@Serializable
data class ControlResult(val id: String, val code: ControlResultCode, val payload: JsonObject? = null,
                         val detail: String? = null, val version: Int = 1)

internal class AndroidWorkspaceControl(private val show: suspend (WorkspaceTarget) -> Boolean) : DeviceControlPort {
    override suspend fun capabilities() = ControlCapabilities(DevicePlatform.ANDROID, setOf(ControlOperation.REVEAL_FILE))

    override suspend fun execute(command: ControlCommand): ControlResult {
        if (command.version != 1 || command.operation != ControlOperation.REVEAL_FILE)
            return ControlResult(command.id, ControlResultCode.UNSUPPORTED)
        val kind = WorkspaceTarget.Kind.entries.firstOrNull { it.name == command.arguments.str("kind") }
            ?: return ControlResult(command.id, ControlResultCode.DENIED)
        val revealed = show(WorkspaceTarget(kind, command.target))
        return ControlResult(command.id, if (revealed) ControlResultCode.OK else ControlResultCode.DENIED)
    }

    suspend fun reveal(target: WorkspaceTarget): Boolean = execute(ControlCommand(
        java.util.UUID.randomUUID().toString(), ControlOperation.REVEAL_FILE, target.resource, "local-ui",
        obj("kind" to target.kind.name))).code == ControlResultCode.OK
}
