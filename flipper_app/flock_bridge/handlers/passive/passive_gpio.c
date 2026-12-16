/**
 * Passive listeners - inductive-loop measurement (FlockMsgTypeGpioLoopMeasure, 0x26)
 *
 * Measures the frequency of a 20-150 kHz logic-level signal on GPIO header
 * pin 16 (PC0) and sends one FlockMsgTypeLoopMeasurement (0x45) per window
 * until stopped. The signal is the oscillation of a buried vehicle-detector
 * loop, picked up by an external coil.
 *
 * REQUIRED EXTERNAL CIRCUIT (the Flipper cannot sense a loop's field itself)
 *
 *   pickup coil --||-- gain / comparator --[1 k]--> pin 16 (PC0)
 *                                    GND ---------> pin 18 (GND)
 *                                    3V3 <--------- pin 9  (3.3 V)
 *
 *   - Pickup coil: a few dozen turns (an air coil or a ferrite rod antenna),
 *     AC-coupled. A loop's stray field induces millivolts at best.
 *   - Comparator with hysteresis (or an amplifier followed by a Schmitt
 *     trigger), powered from the Flipper's 3.3 V, so its output is a clean
 *     0 / 3.3 V square wave. An open-collector comparator (LM393 type) works
 *     without an external pull-up: the pin's internal pull-up (about 40 k) is
 *     on while listening.
 *   - 1 k series resistor at the pin. PC0 is also the D0 output of the
 *     Wiegand probe; the resistor limits the current if that probe drives the
 *     pin while a comparator is attached.
 *   - NEVER more than 3.3 V on the pin, and never connect the coil or a loop
 *     directly to it.
 *
 * PASSIVE: the pin is an input for as long as the listener runs. This file
 * never configures it as an output and never writes it.
 *
 * WHY PC0, although the Wiegand probe (handlers/probes/access/wiegand.c) uses
 * it: at 150 kHz one interrupt per edge would cost the CPU 150,000 interrupts
 * a second, so the edges must be counted by a hardware counter. Every timer
 * with a counting input on the GPIO header is taken while this app runs -
 * TIM1 and TIM17 by the NFC poller (furi_hal_nfc_timer.c), TIM2 by the IR
 * receiver and the Sub-GHz radio, TIM16 by the speaker, LPTIM1 by the OS -
 * except LPTIM2, which the firmware uses only for PWM on PA4
 * (furi_hal_pwm.c; this app does not start it). LPTIM2 counts edges on its
 * Input1, and on the header that signal exists on PC0 only (alternate
 * function 14, STM32WB55 pin data: LPTIM2_IN1 on PB1 / PC0 / PD12; PC3 is
 * LPTIM2_ETR, a trigger, not a counting input). The pins no probe uses (PA4,
 * PA6, PA7, PB2, PB3) have no free counter behind them.
 *   The clash is handled by refusal, in both directions. Config messages
 * and probes are dispatched one at a time (app->dispatch_mutex) and the
 * Wiegand probe is synchronous, so the two can never start together:
 *  - the Wiegand probe refuses (error "busy") while this listener runs
 *    (flock_passive_gpio_is_listening());
 *  - this listener refuses ("busy") while PC0 is an output, i.e. while
 *    anything is driving it.
 * As a second line of defence the measurement thread still watches the pin:
 * should something re-configure it anyway, that window is discarded, the pin
 * is never touched while it is an output, and it is taken back as an input
 * once it has been released to analog.
 * The ext-radio UART (pins 13 / 14), the Ghost Car and MagSpoof pin (PC3) and
 * the iButton pin are not involved.
 *
 * METHOD
 *   LPTIM2 counts rising edges on PC0 in hardware (external count mode,
 *   sampled by the 64 MHz bus clock, 8-sample glitch filter = 125 ns): no
 *   interrupt at all, whatever the frequency. A small thread reads the
 *   16-bit counter at the end of every sub-window (25-100 ms) together with a
 *   microsecond timestamp (OS tick + SysTick phase), both inside one critical
 *   section. Sleep is inhibited while listening, because the counter and the
 *   tick stop in the MCU's stop mode.
 *   A window of `window_ms` consists of 4-20 sub-windows (loop_measure.c).
 *   frequency = all edges / measured time; `stable` = every sub-window agrees
 *   with that within 0.5 % (or 2 edges) and the result lies in 20-150 kHz.
 *
 * EXPECTED ERROR (by design; not measured - no hardware was attached)
 *   - Counting: +/-1 edge per window, i.e. +/-(1000 / window_ms) Hz:
 *     +/-2 Hz at the default 500 ms (100 ppm at 20 kHz, 13 ppm at 150 kHz),
 *     +/-10 Hz at 100 ms, +/-0.5 Hz at 2000 ms.
 *   - Time base: the CPU crystal (tens of ppm, not characterised here) and
 *     the latency between reading the counter and the timestamp (below a
 *     microsecond; both are read with interrupts masked).
 *   - A 16-bit counter read every <= 100 ms is unambiguous up to 655 kHz;
 *     above that the reported frequency is wrong. Outside 20-150 kHz the
 *     value is reported but never marked stable.
 *   A loop detector shifts by roughly 0.01 % to a few % when a vehicle is
 *   over it: resolving the small end of that needs the long windows.
 *
 * Replies:
 *   listening   measuring (a second enable only updates the window)
 *   busy        LPTIM2 is in use (PWM on PA4), or PC0 is being driven (a
 *               Wiegand replay in progress)
 *   hardware missing  the measurement thread could not be created
 *   stopped     answer to a stop; always succeeds
 * Stopping joins the thread, resets and unclocks LPTIM2 (there is no
 * interrupt to disable) and returns the pin to analog (high impedance).
 */

#include "passive.h"
#include "loop_measure.h"
#include <furi.h>
#include <furi_hal.h>
#include <furi_hal_bus.h>
#include <furi_hal_gpio.h>
#include <furi_hal_power.h>
#include <furi_hal_resources.h>
#include <stm32wbxx_ll_gpio.h>
#include <stm32wbxx_ll_lptim.h>
#include <stm32wbxx_ll_rcc.h>

#define TAG "FlockPassiveGpio"

#define LOOP_PIN (&gpio_ext_pc0)
#define LOOP_TIMER LPTIM2
#define LOOP_TIMER_BUS FuriHalBusLPTIM2

#define LOOP_THREAD_STACK 2048
#define LOOP_FLAG_STOP 0x01
// Writing ARR is acknowledged within a few timer clock cycles
#define LOOP_ARR_WAIT_LOOPS 100000

// One app, one listener: file-local state. Start / stop run on the message
// dispatcher (one message at a time) or at shutdown.
static FuriThread* loop_thread = NULL;
static FlockBridgeApp* loop_app = NULL;
static volatile uint16_t loop_window_ms = FLOCK_LOOP_WINDOW_DEFAULT_MS;

// ----------------------------------------------------------------------------
// Pin
// ----------------------------------------------------------------------------

static uint32_t loop_pin_mode(void) {
    return LL_GPIO_GetPinMode(LOOP_PIN->port, LOOP_PIN->pin);
}

// Input to LPTIM2_IN1. "AltFunctionPushPull" only selects the alternate
// function; LPTIM2 Input1 is an input and the timer never drives the pin.
static void loop_pin_claim(void) {
    furi_hal_gpio_init_ex(
        LOOP_PIN, GpioModeAltFunctionPushPull, GpioPullUp, GpioSpeedLow, GpioAltFn14LPTIM2);
}

// ----------------------------------------------------------------------------
// Counter + timestamp
// ----------------------------------------------------------------------------

typedef struct {
    uint16_t count;
    uint32_t time_us; // wraps; only differences are used
} LoopSample;

static void loop_sample(LoopSample* sample) {
    FURI_CRITICAL_ENTER();

    // The counter is clocked asynchronously to this read: read until two
    // consecutive values agree (stm32wbxx_ll_lptim.h, LL_LPTIM_GetCounter)
    uint32_t count = LL_LPTIM_GetCounter(LOOP_TIMER);
    for (int i = 0; i < 4; i++) {
        uint32_t again = LL_LPTIM_GetCounter(LOOP_TIMER);
        if (again == count) break;
        count = again;
    }

    // Microseconds: the 1 kHz OS tick plus how far SysTick has counted down
    // within the current tick. The tick interrupt is masked here, so a
    // wrap that happened since the tick was last counted shows as pending.
    uint32_t reload = SysTick->LOAD + 1;
    uint32_t value = SysTick->VAL;
    uint32_t tick = furi_get_tick();
    if (SCB->ICSR & SCB_ICSR_PENDSTSET_Msk) {
        value = SysTick->VAL;
        tick++;
    }

    FURI_CRITICAL_EXIT();

    uint32_t phase_us = (uint32_t)(((uint64_t)(reload - value) * 1000U) / reload);
    sample->count = (uint16_t)count;
    sample->time_us = tick * 1000U + phase_us;
}

static bool loop_timer_start(void) {
    furi_hal_bus_enable(LOOP_TIMER_BUS);

    LL_RCC_SetLPTIMClockSource(LL_RCC_LPTIM2_CLKSOURCE_PCLK1);
    // Kernel clock stays internal (it samples the input); the counter
    // advances on the rising edges of Input1 = the pin.
    LL_LPTIM_SetClockSource(LOOP_TIMER, LL_LPTIM_CLK_SOURCE_INTERNAL);
    LL_LPTIM_ConfigClock(LOOP_TIMER, LL_LPTIM_CLK_FILTER_8, LL_LPTIM_CLK_POLARITY_RISING);
    LL_LPTIM_SetPrescaler(LOOP_TIMER, LL_LPTIM_PRESCALER_DIV1);
    LL_LPTIM_SetCounterMode(LOOP_TIMER, LL_LPTIM_COUNTER_MODE_EXTERNAL);
    LL_LPTIM_SetInput1Src(LOOP_TIMER, LL_LPTIM_INPUT1_SRC_GPIO);

    // ARR can only be written while the timer is enabled (same order as
    // furi_hal_pwm.c)
    LL_LPTIM_Enable(LOOP_TIMER);
    LL_LPTIM_ClearFlag_ARROK(LOOP_TIMER);
    LL_LPTIM_SetAutoReload(LOOP_TIMER, 0xFFFF);
    uint32_t guard = LOOP_ARR_WAIT_LOOPS;
    while (!LL_LPTIM_IsActiveFlag_ARROK(LOOP_TIMER) && --guard) {
    }
    if (guard == 0) {
        FURI_LOG_E(TAG, "LPTIM2 did not accept its reload value");
        furi_hal_bus_disable(LOOP_TIMER_BUS);
        return false;
    }
    LL_LPTIM_StartCounter(LOOP_TIMER, LL_LPTIM_OPERATING_MODE_CONTINUOUS);
    return true;
}

// ----------------------------------------------------------------------------
// Measurement thread
// ----------------------------------------------------------------------------

static void loop_send(FlockBridgeApp* app, const LoopResult* result) {
    FlockLoopMeasurement measurement = {
        .frequency_hz = result->frequency_hz,
        .edge_count = result->edge_count,
        .window_ms = result->window_ms,
        .stable = result->stable ? 1 : 0,
    };

    furi_mutex_acquire(app->mutex, FuriWaitForever);
    size_t len = flock_protocol_serialize_loop_measurement(
        &measurement, app->tx_buffer, sizeof(app->tx_buffer));
    if (len > 0) {
        flock_bridge_send_data(app, app->tx_buffer, len);
    }
    furi_mutex_release(app->mutex);
}

static int32_t loop_thread_func(void* context) {
    FlockBridgeApp* app = context;
    LoopSubWindow sub[LOOP_SUBWINDOWS_MAX];
    LoopSample previous;
    loop_sample(&previous);

    bool stop = false;
    while (!stop) {
        uint16_t window_ms = loop_window_ms;
        uint8_t count = loop_subwindow_count(window_ms);
        uint32_t sub_ms = window_ms / count;
        bool pin_lost = false;

        for (uint8_t i = 0; i < count; i++) {
            uint32_t flags = furi_thread_flags_wait(LOOP_FLAG_STOP, FuriFlagWaitAny, sub_ms);
            if (!(flags & FuriFlagError) && (flags & LOOP_FLAG_STOP)) {
                stop = true;
                break;
            }

            LoopSample now;
            loop_sample(&now);
            sub[i].edges = loop_counter_delta(previous.count, now.count);
            sub[i].duration_us = now.time_us - previous.time_us;
            previous = now;

            // A probe (Wiegand D0) re-configured the pin: what was counted is
            // not the loop. Leave the pin alone while it is an output; take
            // it back once the probe has released it to analog.
            uint32_t mode = loop_pin_mode();
            if (mode != LL_GPIO_MODE_ALTERNATE) {
                pin_lost = true;
                if (mode == LL_GPIO_MODE_ANALOG) {
                    FURI_LOG_I(TAG, "Loop pin released by a probe - listening again");
                    loop_pin_claim();
                }
            }
        }
        if (stop) break;

        if (pin_lost) {
            // Restart the window from a fresh sample; nothing is reported
            loop_sample(&previous);
            continue;
        }

        LoopResult result;
        loop_compute(sub, count, &result);
        loop_send(app, &result);
    }

    return 0;
}

// ----------------------------------------------------------------------------
// Start / stop
// ----------------------------------------------------------------------------

static void loop_stop(void) {
    if (!loop_thread) return;

    furi_thread_flags_set(furi_thread_get_id(loop_thread), LOOP_FLAG_STOP);
    furi_thread_join(loop_thread);
    furi_thread_free(loop_thread);
    loop_thread = NULL;
    loop_app = NULL;

    // Resets the timer and gates its clock
    furi_hal_bus_disable(LOOP_TIMER_BUS);

    // Back to analog (high impedance) - unless a probe holds the pin right
    // now, in which case it is the probe's to release
    if (loop_pin_mode() == LL_GPIO_MODE_ALTERNATE) {
        furi_hal_gpio_init(LOOP_PIN, GpioModeAnalog, GpioPullNo, GpioSpeedLow);
    }

    furi_hal_power_insomnia_exit();
    FURI_LOG_I(TAG, "Loop listener stopped");
}

bool flock_passive_gpio_is_listening(void) {
    return loop_thread != NULL;
}

uint8_t flock_passive_gpio_config(FlockBridgeApp* app, bool enable, uint16_t window_ms) {
    if (!enable) {
        loop_stop();
        return FlockPassiveStopped;
    }
    if (!app) return FlockPassiveHardwareMissing;

    if (loop_thread) {
        // Already listening: the new window applies from the next window on
        loop_window_ms = window_ms;
        return FlockPassiveListening;
    }

    if (furi_hal_bus_is_enabled(LOOP_TIMER_BUS)) {
        FURI_LOG_W(TAG, "Loop listener: LPTIM2 in use");
        return FlockPassiveBusy;
    }
    if (loop_pin_mode() == LL_GPIO_MODE_OUTPUT) {
        FURI_LOG_W(TAG, "Loop listener: PC0 is being driven");
        return FlockPassiveBusy;
    }

    loop_window_ms = window_ms;
    loop_app = app;

    // The counter and the OS tick both stop in the MCU's stop mode
    furi_hal_power_insomnia_enter();

    loop_pin_claim();
    if (!loop_timer_start()) {
        furi_hal_gpio_init(LOOP_PIN, GpioModeAnalog, GpioPullNo, GpioSpeedLow);
        furi_hal_power_insomnia_exit();
        loop_app = NULL;
        return FlockPassiveHardwareMissing;
    }

    loop_thread = furi_thread_alloc_ex("FlockLoop", LOOP_THREAD_STACK, loop_thread_func, app);
    if (!loop_thread) {
        furi_hal_bus_disable(LOOP_TIMER_BUS);
        furi_hal_gpio_init(LOOP_PIN, GpioModeAnalog, GpioPullNo, GpioSpeedLow);
        furi_hal_power_insomnia_exit();
        loop_app = NULL;
        return FlockPassiveHardwareMissing;
    }
    furi_thread_start(loop_thread);

    FURI_LOG_I(TAG, "Loop listener started on PC0, window %u ms", window_ms);
    return FlockPassiveListening;
}
