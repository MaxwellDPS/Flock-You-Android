idf_component_register(
    SRCS "app_main.c" "transport.c" "txq.c" "control.c"
         "cap_wifi.c" "cap_ble.c" "cap_154.c"
         "spi_mods.c" "cap_cc1101.c" "cap_nrf24.c"
    INCLUDE_DIRS ".")
