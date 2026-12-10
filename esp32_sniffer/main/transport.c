/*
 * The serial port to the phone.
 *
 * Chips with a built-in USB Serial/JTAG controller use it (the board's "USB"
 * port). Boards whose only port is a USB-to-UART bridge use UART0 at 921600
 * baud; the build then has the ESP-IDF console switched off so nothing but
 * packets is written to that port.
 */
#include "sniffer.h"

#include "freertos/FreeRTOS.h"
#include "freertos/task.h"

#if CONFIG_SNIFFER_TRANSPORT_USB_SERIAL_JTAG

#include "driver/usb_serial_jtag.h"

void transport_init(void)
{
    usb_serial_jtag_driver_config_t cfg = {
        .tx_buffer_size = 8192,
        .rx_buffer_size = 2048,
    };
    ESP_ERROR_CHECK(usb_serial_jtag_driver_install(&cfg));
}

int transport_read(uint8_t *buf, size_t cap, uint32_t timeout_ms)
{
    int n = usb_serial_jtag_read_bytes(buf, cap, pdMS_TO_TICKS(timeout_ms));
    return n > 0 ? n : 0;
}

bool transport_write(const uint8_t *buf, size_t len)
{
    /* The driver copies into its ring buffer and returns what fitted. Keep
     * going while the host is taking data; give up after ~1 s of no progress
     * so a host that stopped reading cannot stall the writer for ever. */
    int stalled = 0;
    while (len > 0) {
        int n = usb_serial_jtag_write_bytes(buf, len, pdMS_TO_TICKS(100));
        if (n > 0) {
            buf += n;
            len -= (size_t)n;
            stalled = 0;
        } else if (++stalled >= 10 || !usb_serial_jtag_is_connected()) {
            return false;
        }
    }
    return true;
}

bool transport_connected(void)
{
    return usb_serial_jtag_is_connected();
}

#else /* UART0 through a USB-to-UART bridge */

#include "driver/uart.h"

#define DATA_UART UART_NUM_0
#define DATA_BAUD 921600

void transport_init(void)
{
    const uart_config_t cfg = {
        .baud_rate = DATA_BAUD,
        .data_bits = UART_DATA_8_BITS,
        .parity = UART_PARITY_DISABLE,
        .stop_bits = UART_STOP_BITS_1,
        .flow_ctrl = UART_HW_FLOWCTRL_DISABLE,
        .source_clk = UART_SCLK_DEFAULT,
    };
    ESP_ERROR_CHECK(uart_driver_install(DATA_UART, 4096, 8192, 0, NULL, 0));
    ESP_ERROR_CHECK(uart_param_config(DATA_UART, &cfg));
    /* UART0 keeps its default TX/RX pins (the ones wired to the bridge). */
}

int transport_read(uint8_t *buf, size_t cap, uint32_t timeout_ms)
{
    /* Wait for the first byte, then take whatever else has already arrived. */
    int n = uart_read_bytes(DATA_UART, buf, 1, pdMS_TO_TICKS(timeout_ms));
    if (n <= 0) {
        return 0;
    }
    if (cap > 1) {
        int more = uart_read_bytes(DATA_UART, buf + 1, cap - 1, 0);
        if (more > 0) {
            n += more;
        }
    }
    return n;
}

bool transport_write(const uint8_t *buf, size_t len)
{
    /* Blocks until copied into the driver's TX buffer; a UART always drains. */
    return uart_write_bytes(DATA_UART, buf, len) == (int)len;
}

bool transport_connected(void)
{
    return true; /* no way to know; the host watchdog covers it */
}

#endif
