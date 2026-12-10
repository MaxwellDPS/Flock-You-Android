# Pure C protocol code. No REQUIRES on purpose: it must not depend on ESP-IDF.
idf_component_register(
    SRCS "sp_codec.c" "sp_start.c" "sp_records.c" "sp_thin.c" "sp_dot11.c" "sp_recq.c" "sp_radio.c"
    INCLUDE_DIRS "include")
