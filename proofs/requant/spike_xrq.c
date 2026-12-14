/* External entry points for the Spike extension's semantics (spike-xrq/xrq.h),
 * so the proofs can name them. */
#include "xrq.h"

uint32_t spike_rq_mulh(uint32_t a, uint32_t b) { return xrq_mulh(a, b); }
uint32_t spike_rq_rshr(uint32_t a, uint32_t b) { return xrq_rshr(a, b); }
uint32_t spike_rq_mulsr(uint32_t a, uint32_t b, uint32_t s) { return xrq_mulsr(a, b, s); }
uint32_t spike_rq_clip(uint32_t a, uint32_t b) { return xrq_clip(a, b); }
