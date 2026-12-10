/* Host tests for the protocol code (components/proto). Run: make -C test test */
#include "t.h"

int t_fail, t_checks;

int main(void)
{
    run_codec_tests();
    run_start_tests();
    run_record_tests();
    run_thin_tests();
    run_queue_tests();
    printf("\n%d checks, %d failed\n", t_checks, t_fail);
    return t_fail ? 1 : 0;
}
