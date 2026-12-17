/**
 * Host test of the decoded-transmitter identity (scanners/subghz/subghz_identity.c).
 * The texts are in the formats the decoders print: the SDK's
 * (Princeton, KeeLoq, CAME) and this app's (protocols/).
 */

#include "subghz_identity.h"

#include <stdio.h>

static int failures = 0;

#define CHECK(cond, what)                                   \
    do {                                                    \
        if (!(cond)) {                                      \
            printf("FAIL %s:%d %s\n", __FILE__, __LINE__, what); \
            failures++;                                     \
        }                                                   \
    } while (0)

static SubGhzIdentity id_of(const char* name, const char* text, SubGhzIdentityCodeKind kind) {
    SubGhzIdentity id;
    subghz_identity_compute(name, text, kind, &id);
    return id;
}

int main(void) {
    SubGhzIdentity a, b;

    // Rolling code: counter and hop change, the fixed part does not
    a = id_of("KeeLoq",
              "KeeLoq 64bit\r\nKey:1A2B3C4D5E6F7081\r\nFix:0x20ABCDEF    Cnt:0010\r\n"
              "Hop:0x11223344    Btn:2\r\nMF:Unknown\r\n",
              SubGhzIdentityCodeRolling);
    b = id_of("KeeLoq",
              "KeeLoq 64bit\r\nKey:99887766554433FF\r\nFix:0x20ABCDEF    Cnt:0011\r\n"
              "Hop:0x55667788    Btn:2\r\nMF:Unknown\r\n",
              SubGhzIdentityCodeRolling);
    CHECK(a.flags & SUBGHZ_IDENTITY_FLAG_PRESENT, "rolling code with Fix has an identity");
    CHECK(a.flags & SUBGHZ_IDENTITY_FLAG_FIX, "taken from the fixed part");
    CHECK(a.flags & SUBGHZ_IDENTITY_FLAG_ROLLING, "marked rolling");
    CHECK(!(a.flags & SUBGHZ_IDENTITY_FLAG_WEAK), "8 digits are not weak");
    CHECK(a.hash == b.hash && a.hash != 0, "same identity across presses");

    // Another remote of the same protocol
    b = id_of("KeeLoq",
              "KeeLoq 64bit\r\nKey:1A2B3C4D5E6F7081\r\nFix:0x20ABCDEE    Cnt:0010\r\n"
              "Hop:0x11223344    Btn:2\r\nMF:Unknown\r\n",
              SubGhzIdentityCodeRolling);
    CHECK(a.hash != b.hash, "different fixed part, different identity");

    // Rolling code without any fixed field: the key changes every press
    a = id_of("Security+ 2.0", "Security+ 2.0 62bit\r\nKey:1122334455667788\r\n",
              SubGhzIdentityCodeRolling);
    CHECK(a.flags == 0 && a.hash == 0, "rolling key alone is no identity");

    // Serial number beats the key; the button is not part of it
    a = id_of("Princeton",
              "Princeton 24bit\r\nKey:0x00ABCDE1\r\nYek:0x0087B3D5\r\nSn:0xABCDE Btn:1\r\nTe:390us\r\n",
              SubGhzIdentityCodeStatic);
    b = id_of("Princeton",
              "Princeton 24bit\r\nKey:0x00ABCDE2\r\nYek:0x0047B3D5\r\nSn:0xABCDE Btn:2\r\nTe:392us\r\n",
              SubGhzIdentityCodeStatic);
    CHECK(a.flags & SUBGHZ_IDENTITY_FLAG_SERIAL, "serial number field used");
    CHECK(a.hash == b.hash, "other button, same remote");

    // The protocol is part of the identity
    b = id_of("Other", "Other 24bit\r\nSn:0xABCDE Btn:1\r\n", SubGhzIdentityCodeStatic);
    CHECK(a.hash != b.hash, "same serial in another protocol is another transmitter");

    // Static key: only when long enough to tell remotes apart
    a = id_of("CAME", "CAME 12bit\r\nKey:0x00000ABC\r\nYek:0x0000053D\r\n", SubGhzIdentityCodeStatic);
    CHECK(a.flags == 0, "12-bit static key is no identity");
    a = id_of("CAME", "CAME 24bit\r\nKey:0x00ABCDEF\r\nYek:0x00F7B3D5\r\n", SubGhzIdentityCodeStatic);
    CHECK((a.flags & SUBGHZ_IDENTITY_FLAG_KEY) && a.hash != 0, "24-bit static key is one");
    a = id_of("Mystery", "Mystery 24bit\r\nKey:0x00ABCDEF\r\n", SubGhzIdentityCodeUnknown);
    CHECK(a.flags == 0, "key of a protocol not known to be static is not used");

    // Own decoders
    a = id_of("TPMS-Ford", "TPMS-Ford\nId:0A1B2C3D\nkPa:230\nC:21\n", SubGhzIdentityCodeStatic);
    b = id_of("TPMS-Ford", "TPMS-Ford\nId:0A1B2C3D\nkPa:228\nC:24\n", SubGhzIdentityCodeStatic);
    CHECK((a.flags & SUBGHZ_IDENTITY_FLAG_SERIAL) && a.hash == b.hash, "sensor values are not part of it");
    CHECK(!(a.flags & SUBGHZ_IDENTITY_FLAG_WEAK), "32-bit sensor ID is strong");

    a = id_of("ERT-SCM", "ERT-SCM\nID:12345678\nType:7\nUse:4321\n", SubGhzIdentityCodeStatic);
    b = id_of("ERT-SCM", "ERT-SCM\nID:12345678\nType:7\nUse:4399\n", SubGhzIdentityCodeStatic);
    CHECK(a.hash == b.hash && a.hash != 0, "meter ID, not its reading");

    a = id_of("Acurite-Tower", "Acurite-Tower\nId:3F\nCh:1\nC:21.5\n", SubGhzIdentityCodeUnknown);
    CHECK((a.flags & SUBGHZ_IDENTITY_FLAG_PRESENT) && (a.flags & SUBGHZ_IDENTITY_FLAG_WEAK),
          "short sensor ID is an identity, marked weak");

    // Strength is the value's, not its printed width: a zero-padded 8-bit ID
    // stays weak, and 17 significant bits (0x10000 and up) are strong
    a = id_of("Acurite-Tower", "Acurite-Tower\nId:0000003F\nCh:1\n", SubGhzIdentityCodeUnknown);
    CHECK((a.flags & SUBGHZ_IDENTITY_FLAG_PRESENT) && (a.flags & SUBGHZ_IDENTITY_FLAG_WEAK),
          "zero-padded short ID is still weak");
    a = id_of("X", "X\nId:0x0000FFFF\n", SubGhzIdentityCodeStatic);
    CHECK(a.flags & SUBGHZ_IDENTITY_FLAG_WEAK, "16 significant bits are weak");
    a = id_of("X", "X\nId:0x00010000\n", SubGhzIdentityCodeStatic);
    CHECK((a.flags & SUBGHZ_IDENTITY_FLAG_PRESENT) && !(a.flags & SUBGHZ_IDENTITY_FLAG_WEAK),
          "17 significant bits are strong");
    a = id_of("X", "X\nFix:0x00000ABC\n", SubGhzIdentityCodeRolling);
    CHECK((a.flags & SUBGHZ_IDENTITY_FLAG_FIX) && (a.flags & SUBGHZ_IDENTITY_FLAG_WEAK),
          "zero-padded short fixed part is weak");

    // Leading zeros do not make two identities
    a = id_of("X", "X\nId:0000ABCDE\n", SubGhzIdentityCodeStatic);
    b = id_of("X", "X\nId:abcde\n", SubGhzIdentityCodeStatic);
    CHECK(a.hash == b.hash && a.hash != 0, "value normalised");

    // Nothing to go by
    a = id_of("X", "X\nId:0000\n", SubGhzIdentityCodeStatic);
    CHECK(a.flags == 0, "all-zero ID is no identity");
    a = id_of("POCSAG", "POCSAG\nRate:1200\nMsg:hello\n", SubGhzIdentityCodeUnknown);
    CHECK(a.flags == 0, "no ID field, no identity");
    a = id_of("X", "X\nValid:1\nGrid:22\n", SubGhzIdentityCodeStatic);
    CHECK(a.flags == 0, "a label that only ends in 'id' is not an ID field");
    CHECK(!subghz_identity_compute(NULL, "Id:1234", SubGhzIdentityCodeStatic, &a) && a.flags == 0,
          "no protocol name");
    CHECK(!subghz_identity_compute("X", NULL, SubGhzIdentityCodeStatic, &a), "no text");

    printf("%d failures\n", failures);
    return failures ? 1 : 0;
}
