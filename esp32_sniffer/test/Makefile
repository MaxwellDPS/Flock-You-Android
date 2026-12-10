# Host tests for the sniffer's protocol code. Needs only a C compiler:
#   make -C esp32_sniffer/test test       run the tests
#   make -C esp32_sniffer/test vectors    rewrite vectors.txt
#   make -C esp32_sniffer/test SAN=1 test same, with sanitizers
CC ?= cc
CFLAGS ?= -std=c11 -O1 -g -Wall -Wextra -Werror
# make SAN=1 test: also build with the address and undefined-behaviour
# sanitizers (CI does). Off by default: AddressSanitizer binaries hang at
# start-up on some macOS versions.
ifeq ($(SAN),1)
CFLAGS += -fsanitize=address,undefined -fno-sanitize-recover=undefined
endif
PROTO := ../components/proto
SRC := $(wildcard $(PROTO)/*.c)
TESTS := host_tests.c test_codec.c test_start.c test_records.c test_thin_queue.c
BUILD := build

.PHONY: test vectors clean

test: $(BUILD)/host_tests $(BUILD)/gen_vectors
	$(BUILD)/host_tests
	$(BUILD)/gen_vectors > $(BUILD)/vectors.txt
	diff -u vectors.txt $(BUILD)/vectors.txt
	@echo "vectors.txt is up to date"
	python3 ../tools/check_rx_only.py

vectors: $(BUILD)/gen_vectors
	$(BUILD)/gen_vectors > vectors.txt

$(BUILD)/host_tests: $(TESTS) t.h $(SRC) $(wildcard $(PROTO)/include/*.h)
	@mkdir -p $(BUILD)
	$(CC) $(CFLAGS) -I$(PROTO)/include -o $@ $(TESTS) $(SRC)

$(BUILD)/gen_vectors: gen_vectors.c $(SRC) $(wildcard $(PROTO)/include/*.h)
	@mkdir -p $(BUILD)
	$(CC) $(CFLAGS) -I$(PROTO)/include -o $@ gen_vectors.c $(SRC)

clean:
	rm -rf $(BUILD)
