/* Bare-metal start for the benchmark: stack at the top of the 64 KiB memory,
 * .bss cleared, then main(). main's return value r ends the run by writing
 * (r << 1) | 1 to tohost, as the test programs do: 0 is a pass. */
  .section .text.init
  .globl _start
_start:
  la t0, trap
  csrw mtvec, t0
  la sp, _stack_top
  la t0, _bss_start
  la t1, _bss_end
1:bgeu t0, t1, 2f
  sw zero, 0(t0)
  addi t0, t0, 4
  j 1b
2:call main
  slli a0, a0, 1
  ori a0, a0, 1
write_tohost:
  la t0, tohost
  sw a0, 0(t0)
  sw zero, 4(t0)
3:j 3b
  .align 2
trap:             /* any trap fails the run with code 999 */
  li a0, (999 << 1) | 1
  j write_tohost

  .section .tohost, "aw", @progbits
  .align 6
  .globl tohost
tohost: .dword 0
  .globl fromhost
fromhost: .dword 0
