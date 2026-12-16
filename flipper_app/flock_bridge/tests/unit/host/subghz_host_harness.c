/**
 * Host harness for tests/unit/test_subghz_activity.py and
 * test_subghz_profiles.py. Built with the system compiler from the firmware's
 * own sources (scanners/subghz/subghz_activity_stats.c, subghz_profiles.c)
 * and the stubs in stubs/. Reads commands on stdin, one per line:
 *
 *   N                       forget the noise memory
 *   B <threshold> <freq> <t>  open a window (threshold = profile value; the
 *                           effective one is derived from the noise memory)
 *   S <rssi> <t>            one reading
 *   E <t>                   close the window, print
 *                           "R avg peak duty count mean period window low high threshold"
 *                           or "R none"
 *   T <threshold> <valid> <floor>   print "T <effective threshold>"
 *   P <n> <offsets...>      print "P <period>"
 *   F <hz>                  print "F 0|1" (subghz_profile_frequency_supported)
 *   D                       print one line per probe type 0..11:
 *                           "D type none" or
 *                           "D type name mode preset custom dwell threshold ready f1,f2,..."
 */

#include "../../../scanners/subghz/subghz_activity_stats.h"
#include "../../../scanners/subghz/subghz_profiles.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

int main(void) {
    static SubGhzActivityWindow window;
    static SubGhzActivityNoise noise;
    uint32_t frequency = 0;
    char line[1024];

    subghz_activity_noise_reset(&noise);

    while (fgets(line, sizeof(line), stdin)) {
        char cmd = line[0];
        const char* args = line + 1;
        if (cmd == 'N') {
            subghz_activity_noise_reset(&noise);
        } else if (cmd == 'B') {
            int threshold;
            unsigned long freq, t;
            if (sscanf(args, "%d %lu %lu", &threshold, &freq, &t) != 3) return 2;
            int8_t floor_dbm = 0;
            bool valid = subghz_activity_noise_floor(&noise, &floor_dbm);
            frequency = (uint32_t)freq;
            subghz_activity_window_begin(
                &window,
                subghz_activity_effective_threshold((int8_t)threshold, valid, floor_dbm),
                (uint32_t)t);
        } else if (cmd == 'S') {
            int rssi;
            unsigned long t;
            if (sscanf(args, "%d %lu", &rssi, &t) != 2) return 2;
            subghz_activity_window_sample(&window, (int8_t)rssi, (uint32_t)t);
        } else if (cmd == 'E') {
            unsigned long t;
            if (sscanf(args, "%lu", &t) != 1) return 2;
            int threshold = window.threshold_dbm;
            SubGhzActivityResult r;
            if (subghz_activity_window_end(&window, (uint32_t)t, &r)) {
                subghz_activity_noise_update(&noise, frequency, &r);
                printf("R %d %d %u %u %u %u %u %d %d %d\n", r.rssi_avg, r.rssi_peak, r.duty_pct,
                    r.burst_count, r.burst_mean_ms, r.burst_period_ms, r.window_ms,
                    r.rssi_low, r.rssi_high, threshold);
            } else {
                printf("R none\n");
            }
        } else if (cmd == 'T') {
            int threshold, valid, floor_dbm;
            if (sscanf(args, "%d %d %d", &threshold, &valid, &floor_dbm) != 3) return 2;
            printf("T %d\n", subghz_activity_effective_threshold(
                (int8_t)threshold, valid != 0, (int8_t)floor_dbm));
        } else if (cmd == 'P') {
            uint16_t offsets[64];
            size_t count = 0;
            char* save = NULL;
            char* tok = strtok_r(line + 1, " \n", &save);
            size_t expected = tok ? (size_t)strtoul(tok, NULL, 10) : 0;
            while ((tok = strtok_r(NULL, " \n", &save)) && count < 64) {
                offsets[count++] = (uint16_t)strtoul(tok, NULL, 10);
            }
            if (count != expected) return 2;
            printf("P %u\n", subghz_activity_burst_period(offsets, count));
        } else if (cmd == 'F') {
            unsigned long hz;
            if (sscanf(args, "%lu", &hz) != 1) return 2;
            printf("F %d\n", subghz_profile_frequency_supported((uint32_t)hz) ? 1 : 0);
        } else if (cmd == 'D') {
            for (unsigned type = 0; type <= 11; type++) {
                const SubGhzProfile* p = subghz_profile_get((uint8_t)type);
                if (!p) {
                    printf("D %u none\n", type);
                    continue;
                }
                printf("D %u %s %d %d %d %u %d %d ", type, p->name, (int)p->mode, (int)p->preset,
                    p->preset_data ? 1 : 0, p->dwell_ms, p->activity_threshold_dbm,
                    subghz_profile_is_ready(p) ? 1 : 0);
                for (unsigned i = 0; i < p->frequency_count; i++) {
                    printf("%s%lu", i ? "," : "", (unsigned long)p->frequencies[i]);
                }
                printf("\n");
            }
            printf("D 255 %s\n", subghz_profile_get(0xFF) ? "present" : "none");
        } else if (cmd != '\n' && cmd != '#') {
            return 2;
        }
    }
    return 0;
}
