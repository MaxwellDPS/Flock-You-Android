package com.flockyou.service.telephony

import java.lang.reflect.Modifier

/**
 * Checks that a callback class really implements the listener interfaces the platform supplies.
 *
 * The cellular transparency listeners are hidden framework interfaces whose method names this
 * app could not verify against SDK stubs (see [OemSecurityCallback]). The callback is compiled
 * against same-named stubs, so a platform interface with a different method still links and
 * registers; the failure only shows up later as AbstractMethodError on every event. Comparing
 * the two by reflection first lets the monitor report the feature unavailable instead.
 *
 * A platform that hides an interface's methods from reflection yields an empty list here: that
 * means "could not check", not "verified".
 */
internal object ListenerSignatureCheck {

    /**
     * Abstract methods of [interfaces] that [implementation] has no concrete method for
     * (same name and parameter types), described as `Interface#method(ParamTypes)`.
     */
    fun unimplemented(implementation: Class<*>, interfaces: List<Class<*>>): List<String> {
        val missing = mutableListOf<String>()
        for (iface in interfaces) {
            for (method in iface.methods) {
                if (!Modifier.isAbstract(method.modifiers)) continue
                val implemented = try {
                    val found = implementation.getMethod(method.name, *method.parameterTypes)
                    !Modifier.isAbstract(found.modifiers)
                } catch (e: NoSuchMethodException) {
                    false
                }
                if (!implemented) {
                    val params = method.parameterTypes.joinToString(",") { it.simpleName }
                    missing += "${iface.name.substringAfterLast('.')}#${method.name}($params)"
                }
            }
        }
        return missing
    }
}
