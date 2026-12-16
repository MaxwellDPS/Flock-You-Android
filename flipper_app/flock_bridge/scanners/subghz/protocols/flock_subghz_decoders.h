#pragma once

/**
 * Sub-GHz decoders of Flock Bridge that the SDK registry does not have.
 *
 * All of them are receive-only: `encoder` is NULL and the Send flag is not
 * set, so the SDK transmitter cannot be created for them.
 *
 * Each protocol is split in two: `<name>_codec.c` is plain C without any Furi
 * or SDK dependency (bit clock, error check, field extraction, text) and is
 * unit tested on the host (tests/unit/test_subghz_decoders.c); `flock_<name>.c`
 * is the SubGhzProtocol glue.
 *
 * Text of a decoded frame (get_string, sent to the phone in
 * FlockMsgTypeSubGhzDecoded): lines separated by '\n', first line = protocol
 * name, then Key:Value lines.
 *
 *   POCSAG / RIC:<decimal> / Func:<0-3> / Baud:<512|1200|2400> /
 *       Type:<ALPHA|NUM|TONE> / Msg:<text, may be empty>
 *   ERT-SCM / ID:<decimal> / Type:<decimal> / Tamper:<phy>/<enc> /
 *       Consumption:<decimal>
 *   Acurite-592TXR | Acurite-606TX | LaCrosse-TX141THBv2 / Id:<hex> / Ch:<n> /
 *       Temp:<signed, one decimal>C / Hum:<n>% (only with a humidity sensor) /
 *       Batt:<0|1> (1 = ok)
 *   Honeywell-5800 / Id:<hex, 5 digits> / Ch:<n> / Event:<hex> / Open:<0|1> /
 *       Tamper:<0|1> / Alarm:<0|1> / Batt:<0|1> (1 = ok) / Heartbeat:<0|1>
 *   TPMS-Ford | TPMS-Toyota / Id:<hex, 8 upper-case digits> /
 *       kPa:<one decimal; Toyota can read below 0, then with a '-'> /
 *       Temp:<signed integer>C (left out when the frame has no valid
 *       temperature: Ford sends other data in that byte while moving) /
 *       Flags:<hex, 2 digits> (Ford: the frame's flag byte - 0x40 moving,
 *       0x08 learn, 0x04 normal; Toyota: rtl_433's "status" - 0x80 normal,
 *       0xA0 woken by a tool. See tpms_codec.h)
 */

#include <lib/subghz/types.h>

#ifdef __cplusplus
extern "C" {
#endif

#define FLOCK_PROTOCOL_POCSAG_NAME              "POCSAG"
#define FLOCK_PROTOCOL_ERT_SCM_NAME             "ERT-SCM"
#define FLOCK_PROTOCOL_ACURITE_592TXR_NAME      "Acurite-592TXR"
#define FLOCK_PROTOCOL_ACURITE_606TX_NAME       "Acurite-606TX"
#define FLOCK_PROTOCOL_LACROSSE_TX141THBV2_NAME "LaCrosse-TX141THBv2"
#define FLOCK_PROTOCOL_HONEYWELL5800_NAME       "Honeywell-5800"
#define FLOCK_PROTOCOL_TPMS_FORD_NAME           "TPMS-Ford"
#define FLOCK_PROTOCOL_TPMS_TOYOTA_NAME         "TPMS-Toyota"

/**
 * Extra bits in SubGhzProtocol.flag, above the SDK's (which end at bit 10).
 * The SDK receiver feeds a decoder when `(protocol->flag & filter) != 0`, so
 * subghz_receiver_set_filter(receiver, FLOCK_SUBGHZ_FLAG_ERT) feeds only the
 * ERT decoder and none of the 53 SDK decoders. A listener profile that expects
 * one kind of signal can use this to save the worker thread the other
 * decoders; the ERT profile needs it (see flock_subghz_presets.h). The default
 * filter (SubGhzProtocolFlag_Decodable) still feeds everything.
 */
#define FLOCK_SUBGHZ_FLAG_POCSAG  ((SubGhzProtocolFlag)(1 << 12))
#define FLOCK_SUBGHZ_FLAG_ERT     ((SubGhzProtocolFlag)(1 << 13))
#define FLOCK_SUBGHZ_FLAG_WEATHER ((SubGhzProtocolFlag)(1 << 14))
#define FLOCK_SUBGHZ_FLAG_ALARM   ((SubGhzProtocolFlag)(1 << 15))
/**
 * Bit 11, not 16: the firmware is built with short enums, and
 * SubGhzProtocolFlag (largest SDK value 1 << 10) is 2 bytes wide. A bit 16
 * would be cut off to 0 and the decoder would never be fed. Bit 11 is the last
 * free one: the SDK uses 0-10, the flags above 12-15.
 */
#define FLOCK_SUBGHZ_FLAG_TPMS    ((SubGhzProtocolFlag)(1 << 11))

extern const SubGhzProtocol flock_protocol_pocsag;
extern const SubGhzProtocol flock_protocol_ert_scm;
extern const SubGhzProtocol flock_protocol_acurite_592txr;
extern const SubGhzProtocol flock_protocol_acurite_606tx;
extern const SubGhzProtocol flock_protocol_lacrosse_tx141thbv2;
extern const SubGhzProtocol flock_protocol_honeywell5800;
extern const SubGhzProtocol flock_protocol_tpms_ford;
extern const SubGhzProtocol flock_protocol_tpms_toyota;

#ifdef __cplusplus
}
#endif
