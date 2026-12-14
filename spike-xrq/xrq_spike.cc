// Spike extension for Xrq. Enable with --extlib=<this library> and an ISA
// string ending in _xrq, for example rv32i_zicsr_xrq.
#include "extension.h"
#include "csrs.h"
#include <memory>

#include "xrq.h"

namespace {

struct reg_arg : public arg_t {
  enum which { rd, rs1, rs2 } field;
  explicit reg_arg(which f) : field(f) {}
  std::string to_string(insn_t insn) const override {
    switch (field) {
      case rd: return xpr_name[insn.rd()];
      case rs1: return xpr_name[insn.rs1()];
      default: return xpr_name[insn.rs2()];
    }
  }
};
reg_arg arg_rd(reg_arg::rd), arg_rs1(reg_arg::rs1), arg_rs2(reg_arg::rs2);

uint32_t rqshift(processor_t* p) {
  return (uint32_t)p->get_state()->csrmap.at(XRQ_RQSHIFT)->read();
}

uint32_t rs1(processor_t* p, insn_t insn) { return (uint32_t)p->get_state()->XPR[insn.rs1()]; }
uint32_t rs2(processor_t* p, insn_t insn) { return (uint32_t)p->get_state()->XPR[insn.rs2()]; }

// Write rd, sign-extended as RV32 values are held, and record it in the
// commit log the way Spike's own WRITE_REG does.
template <bool logged>
void write_rd(processor_t* p, insn_t insn, uint32_t value) {
  reg_t w = (reg_t)(sreg_t)(int32_t)value;
  if (logged) p->get_state()->log_reg_write[insn.rd() << 4] = {w, 0};
  p->get_state()->XPR.write(insn.rd(), w);
}

template <bool logged>
reg_t rq_mulh(processor_t* p, insn_t insn, reg_t pc) {
  write_rd<logged>(p, insn, xrq_mulh(rs1(p, insn), rs2(p, insn)));
  return pc + 4;
}

template <bool logged>
reg_t rq_rshr(processor_t* p, insn_t insn, reg_t pc) {
  write_rd<logged>(p, insn, xrq_rshr(rs1(p, insn), rs2(p, insn)));
  return pc + 4;
}

template <bool logged>
reg_t rq_mulsr(processor_t* p, insn_t insn, reg_t pc) {
  write_rd<logged>(p, insn, xrq_mulsr(rs1(p, insn), rs2(p, insn), rqshift(p)));
  return pc + 4;
}

template <bool logged>
reg_t rq_clip(processor_t* p, insn_t insn, reg_t pc) {
  write_rd<logged>(p, insn, xrq_clip(rs1(p, insn), rs2(p, insn)));
  return pc + 4;
}

insn_desc_t desc(uint32_t funct3, insn_func_t fast, insn_func_t logged) {
  return {XRQ_MATCH(funct3), XRQ_MASK, fast, fast, fast, fast, logged, logged, logged, logged};
}

#define XRQ_DESC(funct3, f) desc(funct3, f<false>, f<true>)

class xrq_t : public extension_t {
 public:
  const char* name() const override { return "rq"; }

  std::vector<insn_desc_t> get_instructions(const processor_t&) override {
    return {XRQ_DESC(0, rq_mulh), XRQ_DESC(1, rq_rshr), XRQ_DESC(2, rq_mulsr),
            XRQ_DESC(3, rq_clip)};
  }

  std::vector<disasm_insn_t*> get_disasms(const processor_t*) override {
    const char* names[] = {"rq.mulh", "rq.rshr", "rq.mulsr", "rq.clip"};
    std::vector<disasm_insn_t*> d;
    for (uint32_t f3 = 0; f3 < 4; f3++)
      d.push_back(new disasm_insn_t(names[f3], XRQ_MATCH(f3), XRQ_MASK,
                                    {&arg_rd, &arg_rs1, &arg_rs2}));
    return d;
  }

  std::vector<csr_t_p> get_csrs(processor_t& proc) const override {
    return {std::make_shared<basic_csr_t>(&proc, XRQ_RQSHIFT, 0)};
  }
};

}  // namespace

REGISTER_EXTENSION(rq, []() { static xrq_t ext; return &ext; })
