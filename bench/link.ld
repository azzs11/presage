OUTPUT_ARCH("riscv")
ENTRY(_start)

MEMORY { ram (rwx) : ORIGIN = 0x80000000, LENGTH = 64K }

SECTIONS
{
  .text.init : { *(.text.init) } > ram
  .text : { *(.text*) } > ram
  .tohost : { *(.tohost) } > ram
  .data : { *(.data*) *(.rodata*) *(.srodata*) *(.sdata*) } > ram
  .bss : {
    . = ALIGN(4);
    _bss_start = .;
    *(.bss*) *(.sbss*) *(COMMON)
    . = ALIGN(4);
    _bss_end = .;
  } > ram
  _end = .;
  _stack_top = ORIGIN(ram) + LENGTH(ram);
  ASSERT(_end + 4096 <= _stack_top, "less than 4 KiB left for the stack")
}
