/* Minimal test helpers for the host tests. */
#ifndef T_H
#define T_H

#include <stdio.h>
#include <string.h>

extern int t_fail, t_checks;

#define CHECK(cond)                                                        \
    do {                                                                   \
        t_checks++;                                                        \
        if (!(cond)) {                                                     \
            t_fail++;                                                      \
            printf("  FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);       \
        }                                                                  \
    } while (0)

#define CHECK_EQ(a, b)                                                     \
    do {                                                                   \
        long long _a = (long long)(a), _b = (long long)(b);                \
        t_checks++;                                                        \
        if (_a != _b) {                                                    \
            t_fail++;                                                      \
            printf("  FAIL %s:%d: %s = %lld, want %lld\n", __FILE__,       \
                   __LINE__, #a, _a, _b);                                  \
        }                                                                  \
    } while (0)

#define CHECK_MEM(a, b, n) CHECK(memcmp((a), (b), (n)) == 0)

#define RUN(fn)                                                            \
    do {                                                                   \
        int _before = t_fail;                                              \
        fn();                                                              \
        printf("%s %s\n", t_fail == _before ? "ok  " : "FAIL", #fn);       \
    } while (0)

void run_codec_tests(void);
void run_start_tests(void);
void run_record_tests(void);
void run_thin_tests(void);
void run_queue_tests(void);

#endif
