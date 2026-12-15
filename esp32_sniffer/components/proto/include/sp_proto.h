/*
 * ESP32 USB sniffer protocol v1: constants.
 * Contract: docs/ESP32_SNIFFER_PROTOCOL.md. Nothing in components/proto may
 * include an ESP-IDF header: this code is also built and tested on the host.
 */
#ifndef SP_PROTO_H
#define SP_PROTO_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define SP_PROTO_VERSION 1

#define SP_MAX_PAYLOAD 1024
/* type + payload + CRC */
#define SP_MAX_RAW (1 + SP_MAX_PAYLOAD + 2)
/* COBS adds one byte per started 254 bytes, plus the 0x00 delimiter. */
#define SP_MAX_ENCODED (SP_MAX_RAW + (SP_MAX_RAW / 254) + 1 + 1)

/* Host to device */
#define SP_T_HELLO 0x80
#define SP_T_START 0x81
#define SP_T_STOP 0x82
#define SP_T_PING 0x83

/* Device to host */
#define SP_T_HELLO_RSP 0x01
#define SP_T_ACK 0x02
#define SP_T_LOG 0x03
#define SP_T_WIFI_FRAME 0x10
#define SP_T_BLE_ADV 0x11
#define SP_T_IEEE154_FRAME 0x12
#define SP_T_SUBGHZ_LEVEL 0x13
#define SP_T_NRF24_ENERGY 0x14
#define SP_T_STATS 0x1F

/* ACK status */
#define SP_ST_OK 0
#define SP_ST_BAD_ARG 1
#define SP_ST_UNSUPPORTED 2
#define SP_ST_BUSY 3
#define SP_ST_INTERNAL 4

/* Capability bits, in the order they are listed in HELLO_RSP caps=. */
#define SP_CAP_WIFI (1u << 0)
#define SP_CAP_BLE (1u << 1)
#define SP_CAP_BLE_EXT (1u << 2)
#define SP_CAP_IEEE154 (1u << 3)
#define SP_CAP_SUBGHZ (1u << 4)
#define SP_CAP_NRF24 (1u << 5)

/* WIFI_FRAME flags */
#define SP_WF_HAS_FCS 0x01
#define SP_WF_BAD_FCS 0x02
#define SP_WF_TRUNCATED 0x04

/* BLE_ADV properties */
#define SP_BP_CONNECTABLE 0x01
#define SP_BP_SCANNABLE 0x02
#define SP_BP_DIRECTED 0x04
#define SP_BP_SCAN_RSP 0x08
#define SP_BP_LEGACY 0x10
/* The data is not the whole extended advertisement: it was longer than one
 * record (255 bytes) or the controller truncated it. */
#define SP_BP_PARTIAL 0x20

/* Fixed header sizes of the records */
#define SP_WIFI_HDR 12
#define SP_BLE_HDR 20
#define SP_154_HDR 8
#define SP_SUBGHZ_LEN 12
#define SP_NRF24_HDR 7
#define SP_STATS_LEN 30

#endif
