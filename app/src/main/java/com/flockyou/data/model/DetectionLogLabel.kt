package com.flockyou.data.model

/**
 * What a system-log line may say about a detection: device type, protocol, threat level and
 * the row's random id. Never an observed identifier (address, network or device name, cell
 * id, coordinates) or free text built from one: the system log ends up in bug reports and is
 * readable over adb, and in ephemeral mode nothing observed may be kept anywhere.
 */
fun Detection.logLabel(): String =
    "${deviceType.name} ${protocol.name} ${threatLevel.name} id=$id"
