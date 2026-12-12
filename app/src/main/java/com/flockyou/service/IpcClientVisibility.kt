package com.flockyou.service

import android.os.Messenger
import java.util.concurrent.CopyOnWriteArraySet

/**
 * IPC clients that reported they have nothing on screen (MSG_CLIENT_VISIBILITY).
 *
 * The service pushes state to its clients every few seconds and on every detection. Each push
 * is a oneway Binder transaction, and Android freezes a process that has nothing visible: the
 * frozen UI process does not read them, they pile up in its transaction buffer for as long as
 * the screen is off, and the system logs that the scanning process "seems to be sending too
 * many oneway calls". Once the buffer is full a small message fails the same way a dead
 * process does, and the client was dropped until the app was restarted or refreshed by hand.
 *
 * A hidden client is therefore skipped by the pushes (answers to its own requests are still
 * sent). When it becomes visible again it registers and asks for the full state, as it does
 * when it connects, so it misses nothing.
 *
 * One service per process, so the set is process-wide like the service's other push state.
 */
private val hiddenIpcClients = CopyOnWriteArraySet<Messenger>()

internal fun ScanningService.markIpcClientHidden(client: Messenger) {
    if (client in ipcClients) hiddenIpcClients.add(client)
}

internal fun markIpcClientVisible(client: Messenger) {
    hiddenIpcClients.remove(client)
}

/** The clients that pushes go to: registered and not hidden. */
internal fun ScanningService.pushClients(): List<Messenger> =
    if (hiddenIpcClients.isEmpty()) ipcClients else ipcClients.filter { it !in hiddenIpcClients }

internal fun clearHiddenIpcClients() = hiddenIpcClients.clear()
