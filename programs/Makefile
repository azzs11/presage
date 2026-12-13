# Builds the self-checking test programs into ../build/programs.

CROSS ?= $(shell command -v riscv64-elf-gcc >/dev/null 2>&1 && echo riscv64-elf- || echo riscv64-unknown-elf-)
CC    := $(CROSS)gcc
ARCH  ?= rv32i_zicsr
OUT   ?= ../build/programs

CFLAGS := -march=$(ARCH) -mabi=ilp32 -nostdlib -nostartfiles -static \
          -Icommon -T common/link.ld -Wl,--no-warn-rwx-segments

SRCS := $(wildcard asm/*.S)
ELFS := $(patsubst asm/%.S,$(OUT)/%.elf,$(SRCS))
SELF := $(patsubst selftest/%.S,$(OUT)/selftest/%.elf,$(wildcard selftest/*.S))

all: $(ELFS) $(SELF)

$(OUT)/%.elf: asm/%.S common/test.h common/link.ld | $(OUT)
	$(CC) $(CFLAGS) $< -o $@

$(OUT)/selftest/%.elf: selftest/%.S common/test.h common/link.ld | $(OUT)/selftest
	$(CC) $(CFLAGS) $< -o $@

$(OUT) $(OUT)/selftest:
	mkdir -p $@

clean:
	rm -rf $(OUT)

.PHONY: all clean
